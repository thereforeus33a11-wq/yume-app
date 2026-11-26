package com.opendroid.ai.core.llm

import android.util.Log
import com.opendroid.ai.actions.ActionDispatcher
import com.opendroid.ai.core.life.OwnCall
import com.opendroid.ai.data.models.personaOwnTimeKey
import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.core.agent.DeviceStateProvider
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.SecretRegistry
import com.opendroid.ai.core.llm.providers.*
import com.opendroid.ai.core.llm.providers.HybridOnDeviceProvider
import com.opendroid.ai.core.llm.providers.LiteRTLMProvider
import com.opendroid.ai.core.util.UrlUtils
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlin.math.min
import kotlin.random.Random
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class LLMProviderFactory @Inject constructor(
    private val claudeProvider: Provider<ClaudeProvider>,
    private val openAIProvider: Provider<OpenAIProvider>,
    private val geminiProvider: Provider<GeminiProvider>,
    private val mistralProvider: Provider<MistralProvider>,
    private val groqProvider: Provider<GroqProvider>,
    private val ollamaProvider: Provider<OllamaProvider>,
    private val openRouterProvider: Provider<OpenRouterProvider>,
    private val togetherAIProvider: Provider<TogetherAIProvider>,
    private val cohereProvider: Provider<CohereProvider>,
    private val deepSeekProvider: Provider<DeepSeekProvider>,
    private val copilotProvider: Provider<CopilotProvider>,
    private val opencodeGoProvider: Provider<OpencodeGoProvider>,
    private val customOpenAIProvider: Provider<CustomOpenAIProvider>,
    private val gemmaProvider: Provider<GemmaProvider>,
    private val liteRTLMProvider: Provider<LiteRTLMProvider>,
    private val hybridOnDeviceProvider: Provider<HybridOnDeviceProvider>,
    private val settingsRepository: SettingsRepository,
    private val onDeviceLatencyTracker: OnDeviceLatencyTracker,
    private val actionDispatcher: dagger.Lazy<ActionDispatcher>,
    private val intentClassifier: dagger.Lazy<IntentClassifier>,
    private val deviceStateProvider: DeviceStateProvider
) {

    private val planningRequestRewriter = PlanningRequestRewriter(
        classifyComplexity = { intentClassifier.get().classifyComplexity(it) },
        registeredActions = { actionDispatcher.get().getAllRegisteredActions() },
        deviceState = { deviceStateProvider.getFullStateString(withholdLocation) }
    )

    // Whether the main route held details back as of the last provider lookup. The
    // rewriter cannot suspend to read settings, and every planning call resolves its
    // provider just before it is sent. On a private route the planner may know where he is.
    // Readable from outside so that a test can see which way a lookup settled it.
    @Volatile internal var withholdLocation = true
        private set

    fun getProviderByName(name: String): LLMProvider {
        val rawProvider = rawProvider(name) ?: return UnknownProvider(name)
        return WrappedLLMProvider(
            delegate = rawProvider,
            configProvider = { settingsRepository.llmConfig.first() },
            requestRewriter = planningRequestRewriter::rewrite,
            tieKey = { provider, endpoint, key ->
                settingsRepository.updateConfig { it.withKeyTiedTo(provider, endpoint, key) }
            }
        )
    }

    /**
     * [name] as [getProviderByName] gives it, but judged at its gate with [config] in place of
     * the saved settings: a request goes, or is refused, exactly as it would if [config] were
     * saved. For a try of another model for her replies, on his tap ("Try her brain"), with the
     * settings her replies would have on it. Nothing is written: a key tied to no host stays
     * so, which only a request made with the saved settings changes.
     */
    fun providerFor(name: String, config: LLMConfig): LLMProvider {
        val rawProvider = rawProvider(name) ?: return UnknownProvider(name)
        return WrappedLLMProvider(
            delegate = rawProvider,
            configProvider = { config },
            requestRewriter = planningRequestRewriter::rewrite
        )
    }

    private fun rawProvider(name: String): LLMProvider? {
        return when (name) {
            "Anthropic Claude" -> claudeProvider.get()
            "OpenAI" -> openAIProvider.get()
            "Google Gemini" -> geminiProvider.get()
            "Mistral AI" -> mistralProvider.get()
            "Groq" -> groqProvider.get()
            "Ollama" -> ollamaProvider.get()
            "OpenRouter" -> openRouterProvider.get()
            "Together AI" -> togetherAIProvider.get()
            "Cohere" -> cohereProvider.get()
            "DeepSeek" -> deepSeekProvider.get()
            "Copilot API" -> copilotProvider.get()
            "Opencode-Go" -> opencodeGoProvider.get()
            "Custom OpenAI Compatible" -> customOpenAIProvider.get()
            // Hybrid on-device: both old and new names map here
            "On-Device AI",
            "Gemma 4 (On-device)" -> hybridOnDeviceProvider.get()
            // Direct backend access (for advanced users / testing)
            "LiteRT-LM (On-device)" -> liteRTLMProvider.get()
            else -> {
                // A name this build doesn't know, such as a provider renamed or removed
                // without a ProviderCatalog alias. Never substitute another vendor (#82).
                Log.w(TAG, "Unknown LLM provider persisted; refusing to route it to another vendor.")
                null
            }
        }
    }

    suspend fun getActiveProvider(): LLMProvider {
        val config = settingsRepository.llmConfig.first()
        withholdLocation = config.holdsBackDetails(RouteClassifier.mainRoute(config))
        return getProviderByName(ProviderCatalog.canonicalName(config.activeProvider))
    }

    /**
     * Returns the active planner followed only by explicitly configured,
     * available fallbacks. Risk is evaluated before any alternate provider is
     * contacted; high-impact plans never cross a provider boundary silently. A
     * fallback whose route the policy refuses, or whose route is less private than
     * the active provider's, is left out: a retry never widens who can read a plan.
     */
    suspend fun getPlanningProviders(actionNames: Collection<String>): List<LLMProvider> {
        val config = settingsRepository.llmConfig.first()
        withholdLocation = config.holdsBackDetails(RouteClassifier.mainRoute(config))
        val activeName = ProviderCatalog.canonicalName(config.activeProvider)
        val active = getProviderByName(activeName)
        val risk = ActionSchema.highestRisk(actionNames)
        val fallbackNames = ProviderSelectionPolicy.keepingRoutePrivate(
            config,
            ProviderSelectionPolicy.explicitFallbacks(
                activeProvider = activeName,
                configuredFallbacks = config.fallbackProviders,
                risk = risk
            )
        )

        val availableFallbacks = fallbackNames.mapNotNull { providerName ->
            if (!isConfigured(config, providerName)) return@mapNotNull null
            val provider = getProviderByName(providerName)
            provider.takeIf { runCatching { it.isAvailable() }.getOrDefault(false) }
        }
        return listOf(active) + availableFallbacks
    }

    suspend fun recordPlanningLatency(response: LLMResponse): LatencyBudgetResult? =
        runCatching { onDeviceLatencyTracker.recordPlanning(response) }.getOrNull()

    private fun isConfigured(config: LLMConfig, providerName: String): Boolean {
        val provider = ProviderCatalog.canonicalName(providerName)
        if (ProviderCatalog.isOnDevice(provider)) return true
        return when (provider) {
            "Ollama" -> config.ollamaUrl.isNotBlank()
            "Copilot API" -> config.copilotUrl.isNotBlank()
            "Custom OpenAI Compatible" ->
                config.customEndpoints[provider].orEmpty().isNotBlank() &&
                    (config.apiKeyFor(provider, config.customEndpoints[provider].orEmpty()).isNotBlank() ||
                        apiKeyIsOptional(provider, config.customEndpoints[provider].orEmpty()))
            else ->
                !ProviderCatalog.requiresApiKey(provider) || config.apiKeys[provider].orEmpty().isNotBlank()
        }
    }

    private companion object {
        const val TAG = "LLMProviderFactory"
    }
}

/**
 * Stands in for a saved provider name this build doesn't know. Every call fails with
 * LLMError.ProviderUnrecognized before any network access, so no prompt reaches a
 * vendor the user didn't choose. Not wrapped: [WrappedLLMProvider] resolves the
 * provider's default model, which an unknown name doesn't have.
 */
private class UnknownProvider(override val name: String) : LLMProvider {
    override val availableModels: List<String> = emptyList()

    override suspend fun complete(request: LLMRequest): LLMResponse =
        throw LLMErrorMapper.providerUnrecognized(name, request.model.orEmpty())

    override fun streamComplete(request: LLMRequest): Flow<String> = flow {
        throw LLMErrorMapper.providerUnrecognized(name, request.model.orEmpty())
    }

    override suspend fun isAvailable(): Boolean = false
}

data class RetryRuntime(
    val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    val delayMillis: suspend (Long) -> Unit = { delay(it) },
    val jitterMillis: (Long) -> Long = { upperBound ->
        if (upperBound <= 0L) 0L else Random.nextLong(upperBound + 1L)
    }
)

class WrappedLLMProvider(
    private val delegate: LLMProvider,
    private val configProvider: suspend () -> LLMConfig,
    private val requestRewriter: (LLMRequest) -> LLMRequest = { it },
    private val retryRuntime: RetryRuntime = RetryRuntime(),
    /** Stores that the key of a provider belongs to the host of an address ([LLMConfig.withKeyTiedTo]). */
    private val tieKey: suspend (provider: String, endpoint: String, key: String) -> Unit = { _, _, _ -> }
) : LLMProvider {
    override val name: String get() = delegate.name
    override val availableModels: List<String> get() = delegate.availableModels

    override val streamsLive: Boolean get() = delegate.streamsLive

    /** As the provider says for [request], with the model it would go to filled in as [streamComplete] would. */
    override suspend fun streamsLiveFor(request: LLMRequest): Boolean {
        if (!request.model.isNullOrBlank()) return delegate.streamsLiveFor(request)
        val override = request.modelOverride?.trim()?.takeIf { it.isNotEmpty() }
        val model = override ?: configProvider().selectedModelFor(ProviderCatalog.canonicalName(name))
        return delegate.streamsLiveFor(request.copy(model = model))
    }

    override suspend fun complete(request: LLMRequest): LLMResponse {
        // A call of hers on her own is marked by the coroutine it runs in; any other call
        // (her replies to him, his commands) is never recorded.
        val own = currentCoroutineContext()[OwnCall]
        val resolved = resolveRequest(request)
        val registrations = registerSecrets(resolved)
        return try {
            executeWithRetry(resolved) { checkedReply(delegate.complete(it), it) }.also { response ->
                own?.record(resolved.model.orEmpty(), response.promptTokens, response.completionTokens, ok = true, cachedTokens = response.cachedPromptTokens)
                noteKeyAnswered(resolved)
            }
        } catch (failure: Throwable) {
            // Past resolveRequest the request was on its way: a failure is counted as a call
            // that failed, so that a run of them cannot go past his number unseen.
            own?.record(resolved.model.orEmpty(), null, null, ok = false)
            throw failure
        } finally {
            registrations.asReversed().forEach(AutoCloseable::close)
        }
    }

    /**
     * A key that is tied to no host yet (saved before hosts were noted, or typed before
     * the provider had an address) is tied to the host that has just answered a request
     * made with it. From then on it is that host's key, and is not handed to the next
     * address the provider is pointed at. Only an answer ties it: a mistyped address
     * that nothing answers at leaves the key free for the address he corrects it to.
     */
    private suspend fun noteKeyAnswered(resolved: LLMRequest) {
        val sent = resolved.providerConfig ?: return
        if (sent.apiKey.isBlank() || sent.endpoint.isBlank()) return
        val provider = ProviderCatalog.canonicalName(name)
        try {
            if (configProvider().keyIsUntied(provider)) tieKey(provider, sent.endpoint, sent.apiKey)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (e: Exception) {
            // The reply is there: failing to note the host must not cost it.
            Log.w(TAG, "The host a key belongs to could not be noted")
        }
    }

    override fun streamComplete(request: LLMRequest): Flow<String> = flow {
        val own = currentCoroutineContext()[OwnCall]
        val resolved = resolveRequest(request)
        val registrations = registerSecrets(resolved)
        var recorded = false
        fun record(ok: Boolean, promptTokens: Int? = null, completionTokens: Int? = null, cachedTokens: Int? = null) {
            if (recorded) return
            recorded = true
            own?.record(resolved.model.orEmpty(), promptTokens, completionTokens, ok, cachedTokens)
        }
        try {
            if (delegate.streamsLiveFor(resolved)) {
                // How the reply ended is noted by the provider when its stream is through, and
                // read here; a caller that asked for nothing of it is given an outcome to fill.
                val outcome = resolved.outcome ?: ReplyOutcome()
                emitLive(if (resolved.outcome == null) resolved.copy(outcome = outcome) else resolved)
                record(ok = true, outcome.promptTokens, outcome.completionTokens, outcome.cachedPromptTokens)
                noteKeyAnswered(resolved)
            } else {
                // The provider answers in one piece. The whole reply is asked for and
                // checked first, so a refusal, reasoning text or an empty answer never
                // shows up as the start of a reply, and then it is handed on word by word.
                val reply = executeWithRetry(resolved) { checkedReply(delegate.complete(it), it) }
                record(ok = true, reply.promptTokens, reply.completionTokens, reply.cachedPromptTokens)
                noteKeyAnswered(resolved)
                val words = reply.content.split(" ")
                for ((index, word) in words.withIndex()) {
                    val piece = if (index == words.lastIndex) word else "$word "
                    if (piece.isNotEmpty()) emit(piece)
                    retryRuntime.delayMillis(REPLAY_PAUSE_MILLIS)
                }
            }
        } catch (failure: Throwable) {
            record(ok = false)
            throw failure
        } finally {
            registrations.asReversed().forEach(AutoCloseable::close)
        }
    }

    /**
     * What every finished reply goes through, whichever provider wrote it: reasoning text
     * is taken off, an empty answer is a failure and not a reply (the one exception is
     * [mayBeEmpty]), and for a request of the persona's own a refusal by the model or its
     * host is an error instead of her line.
     * How the reply ended is noted for a caller that only reads text ([LLMRequest.outcome]).
     */
    private fun checkedReply(response: LLMResponse, request: LLMRequest): LLMResponse {
        val model = request.model.orEmpty()
        if (request.persona && (response.refused || FinishReason.isFilter(response.finishReason))) {
            throw LLMErrorMapper.providerRefused(name, model)
        }
        val content = OpenAiCompatExtras.stripReasoning(response.content)
        if (request.persona && AssistantRefusal.opens(content)) {
            throw LLMErrorMapper.providerRefused(name, model)
        }
        // Nothing but reasoning, or nothing at all: there is no reply to show. Where the
        // model stopped at its length limit that is the reason, and it is said as that:
        // "unreadable" would send him looking for a fault that is not there. In a moment
        // of her own an answer the model ended by itself with nothing in it is hers.
        if (content.isBlank() && !mayBeEmpty(request, response.finishReason)) {
            throw if (FinishReason.isLength(response.finishReason)) {
                LLMErrorMapper.replyLimitReached(name, model)
            } else {
                LLMErrorMapper.malformed(name, model)
            }
        }
        request.outcome?.noteFrom(response)
        return if (content == response.content) response else response.copy(content = content)
    }

    /**
     * Whether an answer with nothing in it is still an answer. In a moment of the persona's
     * own ([LLMRequest.ownMoment]), and in any call of hers where silence is an answer
     * ([LLMRequest.silenceIsAnAnswer]: she let it pass), and only when the model ended it by
     * itself: one that ran into the length limit before a word was written (its reasoning used
     * the room up) never got to answer at all.
     */
    private fun mayBeEmpty(request: LLMRequest, finishReason: String?): Boolean =
        (request.ownMoment || request.silenceIsAnAnswer) && !FinishReason.isLength(finishReason)

    /** Hands on a reply from a provider that streams while the model writes. See [LiveReplyFilter]. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<String>.emitLive(resolved: LLMRequest) {
        var attempt = 1
        var emitted = false
        // A failure thrown by our own collector (e.g. a Room write per chunk) is not the provider's.
        var collectorFailure: Throwable? = null
        val startedAt = retryRuntime.nowMillis()
        // Everything handed on, to look at once more when the reply is whole.
        val handedOn = StringBuilder()
        suspend fun handOn(text: String?) {
            if (text == null) throw LLMErrorMapper.providerRefused(name, resolved.model.orEmpty())
            if (text.isEmpty()) return
            emitted = true
            handedOn.append(text)
            try {
                emit(text)
            } catch (throwable: Throwable) {
                collectorFailure = throwable
                throw throwable
            }
        }
        while (true) {
            try {
                // What an attempt that failed noted about its ending is not this one's.
                resolved.outcome?.clear()
                val filter = LiveReplyFilter(persona = resolved.persona)
                delegate.streamComplete(resolved).collect { chunk ->
                    if (chunk.isNotEmpty()) handOn(filter.take(chunk))
                }
                handOn(filter.finish())
                if (!emitted && !mayBeEmpty(resolved, resolved.outcome?.finishReason)) {
                    // The provider that stopped the reply at its limit has noted so.
                    throw if (FinishReason.isLength(resolved.outcome?.finishReason)) {
                        LLMErrorMapper.replyLimitReached(name, resolved.model.orEmpty())
                    } else {
                        LLMErrorMapper.malformed(name, resolved.model.orEmpty(), transient = true)
                    }
                }
                // A closing reasoning tag with no opening one can only be seen for what it
                // is now that the reply is whole. What went before it has been handed on
                // already and cannot be taken back here, so the caller is told what the
                // reply is without it.
                val whole = handedOn.toString()
                val withoutReasoning = OpenAiCompatExtras.stripReasoning(whole)
                if (withoutReasoning != whole) resolved.outcome?.withoutReasoning = withoutReasoning
                break
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                if (throwable === collectorFailure) throw throwable
                val failure = LLMErrorMapper.fromThrowable(name, resolved.model.orEmpty(), throwable)
                val delayMillis = proposedDelayMillis(failure, attempt)
                if (emitted || !shouldRetry(resolved, failure, attempt, startedAt, delayMillis)) throw failure
                retryRuntime.delayMillis(delayMillis)
                attempt++
            }
        }
    }

    override suspend fun isAvailable(): Boolean = delegate.isAvailable()

    private suspend fun resolveRequest(request: LLMRequest): LLMRequest {
        val config = configProvider()
        val provider = ProviderCatalog.canonicalName(name)
        val override = request.modelOverride?.trim()?.takeIf { it.isNotEmpty() }
        val model = override ?: config.selectedModelFor(provider)
        // The model named for her replies was typed for one provider. Sent to another, the
        // id would be unknown there, or answered by whatever that provider puts in its
        // place, with nobody told. So it goes nowhere until he has looked.
        if (override != null && request.persona) {
            val typedFor = config.personaChatModelProvider.trim()
            if (typedFor.isNotEmpty() && ProviderCatalog.canonicalName(typedFor) != provider) {
                throw LLMErrorMapper.replyModelForOtherProvider(provider, model)
            }
        }
        val endpoint = when (provider) {
            "Custom OpenAI Compatible" -> config.customEndpoints[provider].orEmpty().trim()
            "Copilot API" -> config.copilotUrl.trim()
            "Ollama" -> config.ollamaUrl.trim()
            else -> config.customEndpoints[provider].orEmpty().trim()
        }
        // These providers are reached at an address he types. Without one there is no
        // route to judge yet and nothing was sent, so this is said as what it is, and not
        // as the provider having rejected the request or the policy having forbidden it.
        // It comes before the key: with no address there is no host a key could belong to
        // or be missing for, and "belongs to another address" would name an address that
        // does not exist.
        if (provider in setOf("Custom OpenAI Compatible", "Copilot API", "Ollama") && endpoint.isBlank()) {
            throw LLMErrorMapper.addressMissing(provider, model)
        }
        // The key goes only to the host it was typed for. Where the provider has since
        // been pointed at another machine, that machine gets no key, and if it needs one
        // he is told to enter it for this address. A call of hers on her own to Venice goes
        // with her own-time key where he gave her one: never to another host, never his call.
        val apiKey = config.apiKeyFor(provider, endpoint).let { his ->
            val own = config.personaOwnTimeKey.trim()
            if (own.isNotEmpty() && currentCoroutineContext()[OwnCall] != null && RouteClassifier.hostOf(endpoint) == OWN_TIME_KEY_HOST) own else his
        }

        if (ProviderCatalog.requiresApiKey(provider) &&
            !apiKeyIsOptional(provider, endpoint) &&
            apiKey.isBlank()
        ) {
            throw if (config.apiKeys[provider].orEmpty().isNotBlank()) {
                LLMErrorMapper.keyForOtherAddress(provider, model)
            } else {
                LLMErrorMapper.authMissing(provider, model)
            }
        }
        // An e2ee- model on the provider that does encrypt, but not at the one address the
        // encrypted exchange is spoken at (a typing mistake, a missing https://), or with
        // options written after the id. Such a route counts as hosted, so the policy below
        // would refuse it as well, with the advice to pick an e2ee- model, which he has, or
        // to loosen the policy. What is wrong is the address or the id, and that is what he
        // is told: that it lacks https where that is the mistake, else where an e2ee- model
        // is spoken to. Nothing is sent either way.
        if (provider == "Custom OpenAI Compatible" && VeniceE2ee.isE2eeModel(model) &&
            (VeniceE2ee.pinnedBaseUrl(UrlUtils.formatBaseUrl(endpoint)) == null || !VeniceE2ee.isPlainModelId(model))
        ) {
            throw if (RouteClassifier.isCleartext(endpoint) && !RouteClassifier.cleartextStaysHis(endpoint)) {
                LLMErrorMapper.plainHttpRefused(provider, model)
            } else {
                LLMErrorMapper.encryptedModelAtOtherAddress(provider, model)
            }
        }
        // The one gate every prompt passes on its way out. A route the owner's policy does
        // not allow is refused here, before anything is built or sent. Of the refusals
        // that can apply together with it, this comes first: the callers that stay quiet
        // about a route the policy forbids must hear that one.
        if (!config.routePolicy.allows(RouteClassifier.classify(config, provider, model, endpoint))) {
            throw LLMErrorMapper.privateRouteRequired(provider, model)
        }
        // Plain http is for a model on his own machine. To any other host the prompt and
        // the key would cross the network readable by everyone on the way. The refusal has
        // an error of its own: nothing was sent, so "the provider rejected it" would be untrue.
        if (RouteClassifier.isCleartext(endpoint) && !RouteClassifier.cleartextStaysHis(endpoint)) {
            throw LLMErrorMapper.plainHttpRefused(provider, model)
        }
        // An e2ee- model id promises encryption that only the compatible provider performs.
        // Any other provider would post the same prompt in plain text under that name.
        if (VeniceE2ee.isE2eeModel(model) && provider != "Custom OpenAI Compatible") {
            throw LLMErrorMapper.encryptedModelOnPlainProvider(provider, model)
        }

        return requestRewriter(request).copy(
            model = model,
            providerConfig = ProviderRequestConfig(apiKey = apiKey, endpoint = endpoint)
        )
    }

    private suspend fun <T> executeWithRetry(
        request: LLMRequest,
        operation: suspend (LLMRequest) -> T
    ): T {
        var attempt = 1
        val startedAt = retryRuntime.nowMillis()
        // Whether an attempt before this one had left the phone. What a later attempt
        // reports must be true of the request as a whole: "nothing was sent" is not, once
        // the same message has gone out and been turned down.
        var sentBefore = false
        while (true) {
            try {
                return operation(request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                val thisAttempt = LLMErrorMapper.fromThrowable(name, request.model.orEmpty(), throwable)
                val failure = if (sentBefore) LLMErrorMapper.afterEarlierAttempt(thisAttempt) else thisAttempt
                if (failure.requestSent) sentBefore = true
                val delayMillis = proposedDelayMillis(failure, attempt)
                if (!shouldRetry(request, failure, attempt, startedAt, delayMillis)) throw failure
                retryRuntime.delayMillis(delayMillis)
                attempt++
            }
        }
    }

    private fun shouldRetry(
        request: LLMRequest,
        failure: com.opendroid.ai.core.llm.error.LLMException,
        attempt: Int,
        startedAt: Long,
        proposedDelay: Long
    ): Boolean {
        if (request.retryPolicy == RetryPolicy.NONE || !failure.retryable || attempt >= MAX_ATTEMPTS) {
            return false
        }
        val elapsed = (retryRuntime.nowMillis() - startedAt).coerceAtLeast(0L)
        if (elapsed >= RETRY_WINDOW_MILLIS) return false
        return proposedDelay <= RETRY_WINDOW_MILLIS - elapsed
    }

    private fun proposedDelayMillis(
        failure: com.opendroid.ai.core.llm.error.LLMException,
        attempt: Int
    ): Long {
        failure.retryAfterMillis?.let { retryAfter ->
            val jitter = retryRuntime.jitterMillis(250L).coerceIn(0L, 250L)
            // Saturate: a wrapped negative delay would pass the retry window and retry at once.
            return if (retryAfter > Long.MAX_VALUE - jitter) Long.MAX_VALUE else retryAfter + jitter
        }
        val exponentialCap = min(500L shl (attempt - 1), 4_000L)
        return 250L + retryRuntime.jitterMillis(exponentialCap).coerceIn(0L, exponentialCap)
    }

    private fun registerSecrets(request: LLMRequest): List<AutoCloseable> = buildList {
        request.providerConfig?.apiKey?.takeIf(String::isNotBlank)?.let {
            add(SecretRegistry.register(it))
        }
        request.providerConfig?.endpoint?.takeIf(String::isNotBlank)?.let {
            add(SecretRegistry.register(it))
        }
    }

    private companion object {
        const val TAG = "WrappedLLMProvider"

        /** The one host her own-time key is ever sent to. */
        const val OWN_TIME_KEY_HOST = "api.venice.ai"
        const val MAX_ATTEMPTS = 3
        const val RETRY_WINDOW_MILLIS = 30_000L

        // A reply that is already there is only being shown: a short pause per word keeps
        // the bubble filling in, without making him wait seconds for speech to start.
        const val REPLAY_PAUSE_MILLIS = 20L
    }
}

/**
 * A model server on the owner's own machine (llama.cpp, LM Studio, Ollama's /v1 address)
 * asks for no key, so none is demanded for the compatible provider at a loopback or
 * private address. Anywhere else a missing key is still a set-up error.
 */
internal fun apiKeyIsOptional(provider: String, endpoint: String): Boolean =
    ProviderCatalog.canonicalName(provider) == "Custom OpenAI Compatible" &&
        endpoint.isNotBlank() &&
        RouteClassifier.hostKind(endpoint) != RouteClassifier.HostKind.PUBLIC
