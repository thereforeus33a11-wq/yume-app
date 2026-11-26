package com.opendroid.ai.core.llm.providers

import android.util.Log
import com.google.gson.Gson
import com.opendroid.ai.core.llm.*
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.ProviderErrorDetail
import com.opendroid.ai.core.llm.error.toSafeProviderException
import com.opendroid.ai.core.util.UrlUtils
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CustomOpenAIProvider @Inject constructor(
    private val client: OkHttpClient,
    private val settingsRepository: SettingsRepository,
    private val streamId: HerStreamId
) : LLMProvider {

    /** For a provider made without the app around it: her stream id then lives as long as this run. */
    internal constructor(client: OkHttpClient, settingsRepository: SettingsRepository) :
        this(client, settingsRepository, HerStreamId.forThisRun())

    override val name: String = "Custom OpenAI Compatible"
    override val availableModels: List<String> = listOf("custom-model")

    /**
     * In the clear, her words are handed on while the model writes them: a stream of
     * server-sent events, read as it comes ([streamComplete]). The encrypted route answers
     * in one piece ([streamsLiveFor]).
     */
    override val streamsLive: Boolean = true

    /**
     * False for a model served from an attested enclave. That route keeps reading the whole
     * reply before any of it is shown: Venice does not document streaming end to end
     * encrypted, and a piece that could not be opened must fail the whole reply before a
     * word of it reaches her voice (see [completeEncrypted]).
     */
    override suspend fun streamsLiveFor(request: LLMRequest): Boolean = !VeniceE2ee.isE2eeModel(modelOf(request))

    private val gson = Gson()
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    /** Enclave keys that passed attestation in the last few minutes; see [AttestedKeyCache]. */
    internal val attestedKeys = AttestedKeyCache()

    /**
     * The connections to her brain, kept warm between her calls. A call to the same host
     * finds the connection of the last one still open (over HTTP/2 at a host that speaks
     * it, which Venice does), so it starts without a new connection and handshake: that is
     * a few hundred milliseconds less before her first word, on every beat of hers. Her own
     * pool, so the app's other traffic (her reading, his apps' fetches) never pushes it out.
     * An idle connection is kept [KEEP_WARM_MINUTES], which covers the pauses of a talk and
     * of her near him; nothing is sent to keep it open, so a phone left alone pays nothing.
     */
    private val brainConnections = ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_WARM_MINUTES, TimeUnit.MINUTES)

    /** The client every call to her brain goes out on: the app's client, her timeouts, her warm connections. */
    internal fun brainClient(config: com.opendroid.ai.data.models.LLMConfig): OkHttpClient =
        OpenAiCompatExtras.httpClientFor(client, config, brainConnections)

    /** Where a request goes, with what key, for which model; worked out the same way for both kinds of call. */
    private class Route(
        val config: com.opendroid.ai.data.models.LLMConfig,
        val apiKey: String,
        val baseUrl: String,
        val model: String,
        /** The one address the encrypted exchange is spoken at, for a model served from an enclave; else null. */
        val pinnedUrl: HttpUrl?
    )

    private suspend fun routeOf(request: LLMRequest): Route {
        val config = settingsRepository.llmConfig.first()
        // A request that came through the gate carries the key it may be sent with, which
        // can be none. Only a request made without the gate falls back to the stored key,
        // and then only for the host that key was typed for.
        val apiKey = request.providerConfig?.apiKey
            ?: config.apiKeyFor(name, config.customEndpoints[name].orEmpty())
        val baseUrl = request.providerConfig?.endpoint?.takeIf { it.isNotBlank() }
            ?.let { UrlUtils.formatBaseUrl(it, "https://api.openai.com/v1") }
            ?: UrlUtils.formatBaseUrl(config.customEndpoints[name] ?: "", "https://api.openai.com/v1")
        val selectedModel = modelOf(request)

        // A model served from an attested enclave is spoken to end to end encrypted, and
        // only at the one address that speaks this protocol. An e2ee- model id anywhere
        // else is refused here, before anything is sent: it is never sent in the clear.
        // The refusal names the address and the id, which are what has to change; it is
        // not about the route policy, which may well allow a hosted model.
        val pinnedUrl = if (VeniceE2ee.isE2eeModel(selectedModel)) {
            VeniceE2ee.pinnedBaseUrl(baseUrl)?.takeIf { VeniceE2ee.isPlainModelId(selectedModel) }
                ?: throw LLMErrorMapper.encryptedModelAtOtherAddress(name, selectedModel)
        } else {
            null
        }
        return Route(config, apiKey, baseUrl, selectedModel, pinnedUrl)
    }

    /**
     * Whether her hidden thinking is asked to be off: only where it means something, and
     * not of a model that has turned the switches down before in this run.
     */
    private fun asksThinkingOff(request: LLMRequest, route: Route): Boolean =
        request.thinkingOff && OpenAiCompatExtras.isVeniceHost(route.baseUrl) && !thinkingOffRefusedBy(route.baseUrl, route.model)

    /**
     * Sends with the switches of [OpenAiCompatExtras.thinkingOffDefaults] where [asksThinkingOff]
     * says so, and once more without them when the host turns the request down as one it
     * will not take. Only an answer to that second asking says it was the switches, and only
     * then are they left off for this model from now on. [encrypted]: a failure from before
     * the request went out (the enclave's proof of what it is) was not an answer to the
     * switches, which were never sent.
     */
    private suspend fun <T> withThinkingSwitches(
        request: LLMRequest,
        route: Route,
        encrypted: Boolean,
        send: suspend (thinkingOff: Boolean) -> T
    ): T {
        if (!asksThinkingOff(request, route)) return send(false)
        val first = try {
            return send(true)
        } catch (e: LLMException) {
            if (!turnsDownAnOption(e)) throw e
            if (encrypted && !e.requestSent) throw e
            e
        }
        val again = try {
            send(false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LLMErrorMapper.afterSending(LLMErrorMapper.afterEarlierAttempt(LLMErrorMapper.fromThrowable(name, route.model, e)))
        }
        thinkingOffRefused += refusalKey(route.baseUrl, route.model)
        Log.w(TAG, "The model turned down the switches that keep its thinking hidden (HTTP ${first.status}); asked again without them, and they are left off for it until the app restarts")
        return again
    }

    override suspend fun complete(request: LLMRequest): LLMResponse {
        val route = routeOf(request)
        val startTime = System.currentTimeMillis()
        val pinnedUrl = route.pinnedUrl
        return withThinkingSwitches(request, route, encrypted = pinnedUrl != null) { thinkingOff ->
            if (pinnedUrl != null) {
                completeEncrypted(request, route.config, route.apiKey, pinnedUrl, route.model, startTime, thinkingOff)
            } else {
                completePlain(request, route, startTime, thinkingOff)
            }
        }
    }

    /**
     * The models, by address, that turned down the switches of
     * [OpenAiCompatExtras.thinkingOffDefaults] in this run: a request of hers to one of
     * them goes without the switches until the app starts again. Kept in memory only.
     */
    private val thinkingOffRefused: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun refusalKey(baseUrl: String, model: String) = baseUrl.trim().trimEnd('/').lowercase() + "\n" + model.trim().lowercase()

    internal fun thinkingOffRefusedBy(baseUrl: String, model: String): Boolean = refusalKey(baseUrl, model) in thinkingOffRefused

    /**
     * The request for a model that is not served from an enclave, in the clear, at the
     * route's address. [stream] asks for the reply as server-sent events, with the token
     * counts in a last event of their own. A request of hers to Venice carries her stream
     * id for the day, and, on a call of her own time with text alone, the longer cache he may
     * have chosen ([OpenAiCompatExtras.promptCacheFields], [OpenAiCompatExtras.keepsLonger]).
     */
    private fun plainRequest(request: LLMRequest, route: Route, thinkingOff: Boolean, stream: Boolean): Request {
        val body = mutableMapOf<String, Any>(
            "model" to route.model,
            "messages" to request.messages.toOpenAIMessages(request.systemPrompt),
            "temperature" to request.temperature,
            "max_tokens" to request.maxTokens
        )
        if (stream) {
            body["stream"] = true
            body["stream_options"] = mapOf("include_usage" to true)
        }
        if (request.responseFormat == ResponseFormat.JSON) {
            body["response_format"] = mapOf("type" to "json_object")
        }
        if (request.persona && OpenAiCompatExtras.isVeniceHost(route.baseUrl)) {
            body += OpenAiCompatExtras.promptCacheFields(
                route.baseUrl,
                persona = true,
                streamId = streamId.at(System.currentTimeMillis()),
                extended = OpenAiCompatExtras.keepsLonger(request, chosen = route.config.personaPromptCacheExtended)
            )
        }
        OpenAiCompatExtras.mergeExtraBody(
            body,
            route.config.extraBodyParams[name], request.extraBodyOverride,
            baseUrl = route.baseUrl, requestKeepsOwnSampling = request.keepsOwnSampling,
            thinkingOff = thinkingOff
        )
        return Request.Builder()
            .url("${route.baseUrl}/chat/completions")
            // A server on his own machine may ask for no key; then none is sent.
            .bearer(route.apiKey)
            .apply { if (stream) header("Accept", "text/event-stream") }
            .post(gson.toJson(body).toRequestBody(mediaType))
            .build()
    }

    /** Asks a model that is not served from an enclave, in the clear, and waits for the whole reply. */
    private suspend fun completePlain(
        request: LLMRequest,
        route: Route,
        startTime: Long,
        thinkingOff: Boolean
    ): LLMResponse {
        return withContext(Dispatchers.IO) {
            val httpRequest = plainRequest(request, route, thinkingOff, stream = false)
            brainClient(route.config).cancellable(httpRequest) { response ->
                if (!response.isSuccessful) {
                    throw response.toSafeProviderException(
                        provider = ProviderErrorDetail.Provider.CUSTOM_OPENAI,
                        request = request,
                        knownSecrets = listOf(route.apiKey)
                    )
                }
                val responseBody = response.body.string()
                if (responseBody.isBlank()) {
                    throw IOException("Empty response body from Custom OpenAI provider")
                }
                val completion = ProviderResponseParser.openAiChatCompletion(responseBody, name, route.model)

                LLMResponse(
                    content = completion.content,
                    tokensUsed = completion.tokensUsed,
                    model = route.model,
                    provider = name,
                    latencyMs = System.currentTimeMillis() - startTime,
                    finishReason = completion.finishReason,
                    refused = completion.refused,
                    promptTokens = completion.promptTokens,
                    completionTokens = completion.completionTokens,
                    cachedPromptTokens = completion.cachedPromptTokens
                )
            }
        }
    }

    /**
     * Sends [request] encrypted to the enclave that runs [model] and decrypts the reply.
     *
     * This fails closed, both ways. If the enclave cannot be attested the request is not
     * sent. If any part of the reply comes back readable, or cannot be opened with this
     * request's key, the reply is thrown away and the request fails. Both are reported as
     * what they are, a failed check of the encryption, and never as a lost connection:
     * "can't reach the server" would send the owner looking for a network fault, or back
     * to a model that is not encrypted. Nothing is ever repeated in the clear, and nothing
     * about the prompt, the reply or the keys is logged: failures are reported by kind only.
     *
     * The enclave's key is asked for once and then used for a few minutes
     * ([AttestedKeyCache]). When a request sent to a remembered key is turned down as
     * unusable, the key is forgotten, the enclave is asked to prove itself again and the
     * request is sent once more, encrypted to the key that then checks out. Whichever key
     * an exchange failed with is forgotten, the fresh one included: nothing is kept for a
     * key that failed any check, and the next request asks the enclave again.
     */
    private suspend fun completeEncrypted(
        request: LLMRequest,
        config: com.opendroid.ai.data.models.LLMConfig,
        apiKey: String,
        baseUrl: HttpUrl,
        model: String,
        startTime: Long,
        thinkingOff: Boolean = false
    ): LLMResponse = withContext(Dispatchers.IO) {
        val http = brainClient(config)
        suspend fun exchange(modelKey: String): LLMResponse = try {
            exchangeEncrypted(http, request, config, apiKey, baseUrl, model, modelKey, startTime, thinkingOff)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Whatever went wrong, the next request asks the enclave afresh.
            attestedKeys.forget(baseUrl, model)
            // An answer with a status came back, so the request had gone out. Whoever
            // tries again has to know that: see LLMErrorMapper.afterEarlierAttempt.
            throw if (e is LLMException && e.status != null) LLMErrorMapper.afterSending(e) else e
        }

        val remembered = attestedKeys.get(baseUrl, model)
            ?: return@withContext exchange(attest(http, request, apiKey, baseUrl, model))
        try {
            return@withContext exchange(remembered)
        } catch (e: LLMException) {
            // Only "this request is unusable" can mean the enclave has another key by now.
            if (e.status != HTTP_BAD_REQUEST) throw e
        }
        // By now the request has gone out once, encrypted to the key proved earlier.
        // "Nothing was sent" would be untrue: what is true is that nothing more was. And
        // whatever else fails from here on is marked as having failed after it went out.
        try {
            val freshKey = try {
                attest(http, request, apiKey, baseUrl, model)
            } catch (e: LLMException) {
                if (e.error != LLMError.EncryptionCheckFailed) throw e
                throw LLMErrorMapper.encryptionCheckFailed(name, model, earlierAttemptSent = true)
            }
            exchange(freshKey)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LLMErrorMapper.afterSending(LLMErrorMapper.fromThrowable(name, model, e))
        }
    }

    /**
     * Asks the enclave to prove what it is, and takes its key only if the proof holds.
     * The key is remembered for a few minutes once it has passed.
     */
    private suspend fun attest(
        http: OkHttpClient,
        request: LLMRequest,
        apiKey: String,
        baseUrl: HttpUrl,
        model: String
    ): String {
        val nonce = VeniceE2ee.newNonceHex()
        val attestationUrl = baseUrl.newBuilder()
            .addPathSegments("tee/attestation")
            .addQueryParameter("model", model)
            .addQueryParameter("nonce", nonce)
            .build()
        val attestationRequest = Request.Builder().url(attestationUrl).bearer(apiKey).get().build()
        val key = http.cancellable(attestationRequest) { response ->
            if (!response.isSuccessful) {
                throw response.toSafeProviderException(
                    provider = ProviderErrorDetail.Provider.CUSTOM_OPENAI,
                    request = request,
                    knownSecrets = listOf(apiKey)
                )
            }
            val attestation = response.body.string()
            try {
                VeniceE2ee.modelKeyFromAttestation(attestation, nonce, model)
            } catch (e: IOException) {
                // Not sent: without a key that checks out the provider could read it.
                // The message is one of the fixed sentences in VeniceE2ee and TdxQuote.
                Log.w(TAG, "Encrypted request not sent: ${e.message}")
                throw LLMErrorMapper.encryptionCheckFailed(name, model)
            }
        }
        attestedKeys.put(baseUrl, model, key)
        return key
    }

    private suspend fun exchangeEncrypted(
        http: OkHttpClient,
        request: LLMRequest,
        config: com.opendroid.ai.data.models.LLMConfig,
        apiKey: String,
        baseUrl: HttpUrl,
        model: String,
        modelKey: String,
        startTime: Long,
        thinkingOff: Boolean
    ): LLMResponse {
        // A fresh key for this one exchange; the reply is encrypted back to it.
        val keys = VeniceE2ee.generateKeyPair()
        val folded = VeniceE2eeMessages.fold(request.systemPrompt, request.messages, persona = request.persona, beat = request.beat)
        val asked = mutableMapOf<String, Any>(
            "temperature" to request.temperature,
            "max_tokens" to request.maxTokens
        )
        OpenAiCompatExtras.mergeExtraBody(
            asked,
            config.extraBodyParams[name], request.extraBodyOverride,
            baseUrl = baseUrl.toString(), requestKeepsOwnSampling = request.keepsOwnSampling,
            thinkingOff = thinkingOff
        )
        // Built from a short list of harmless options, never from [asked] as it stands:
        // nothing in Settings or in the request can add tools, a response format, plain
        // messages or a switch that turns the encryption off.
        val body = VeniceE2eeMessages.requestBody(model, asked, VeniceE2eeMessages.sealedMessages(folded, modelKey))

        val httpRequest = Request.Builder()
            .url(baseUrl.newBuilder().addPathSegments("chat/completions").build())
            .bearer(apiKey)
            .header("X-Venice-TEE-Client-Pub-Key", keys.publicKeyHex)
            .header("X-Venice-TEE-Model-Pub-Key", modelKey)
            .header("X-Venice-TEE-Signing-Algo", "ecdsa")
            .post(gson.toJson(body).toRequestBody(mediaType))
            .build()

        // Cancelling ends the call, which also breaks off a reply that is still streaming in.
        return http.cancellable(httpRequest) { response ->
            if (!response.isSuccessful) {
                throw response.toSafeProviderException(
                    provider = ProviderErrorDetail.Provider.CUSTOM_OPENAI,
                    request = request,
                    knownSecrets = listOf(apiKey)
                )
            }
            val reply = try {
                VeniceE2eeMessages.readReply(response.body.source(), keys.privateKey)
            } catch (e: E2eeProtocolException) {
                // A piece arrived readable or would not open. What was read so far is
                // dropped with it: a reply that was not private is not shown as hers.
                Log.w(TAG, "Encrypted reply discarded: ${e.message}")
                throw LLMErrorMapper.encryptionCheckFailed(name, model, replyDiscarded = true)
            } catch (e: ReplyBrokeOffException) {
                // The pieces that did arrive are dropped with it. Shown as her reply they
                // would pass for a finished one, and a command at their end would be run.
                Log.w(TAG, "Encrypted reply dropped: ${e.message}")
                throw LLMErrorMapper.replyBrokeOff(name, model)
            }
            // Reasoning written inline comes off before the transcript's marks are looked
            // for. Her mark is taken from the start of what she said, and reasoning in
            // front of it would hide it; and a line of his the model quotes while it thinks
            // is not his next turn, so the reply must not be cut there.
            val answer = OpenAiCompatExtras.stripReasoning(reply.text)
            val unfolded = VeniceE2eeMessages.unfold(answer, folded.marked)
            val content = unfolded.text
            if (content.length != answer.length) Log.d(TAG, "Encrypted reply: the transcript's marks were taken off")
            if (content.isBlank()) {
                // The limit was spent before any answer was written: said as that.
                if (FinishReason.isLength(reply.finishReason)) throw LLMErrorMapper.replyLimitReached(name, model)
                // In a moment of her own an answer with nothing in it may be hers: whether
                // it is, is decided where every reply is checked (WrappedLLMProvider).
                if (!request.ownMoment && !request.silenceIsAnAnswer) {
                    throw IOException("Empty response body from the encrypted route")
                }
            }
            LLMResponse(
                content = content,
                tokensUsed = 0,
                model = model,
                provider = name,
                latencyMs = System.currentTimeMillis() - startTime,
                // The counts travel beside the encrypted pieces in the clear: the relay's
                // word, used for the estimate of what her own calls cost and nothing else.
                promptTokens = reply.promptTokens,
                completionTokens = reply.completionTokens,
                cachedPromptTokens = reply.cachedPromptTokens,
                // The length limit that stopped the model inside a line it made up for him
                // did not cut her reply, which had ended before that line. Told as cut off,
                // her reply would be marked as broken and a command at its end not run.
                finishReason = if (unfolded.endedAtHisMark && FinishReason.isLength(reply.finishReason)) {
                    FinishReason.STOP
                } else {
                    reply.finishReason
                }
            )
        }
    }

    /**
     * Her reply as the model writes it. In the clear the request asks for a stream
     * (`stream: true`, with `stream_options.include_usage`) and each piece of the reply is
     * handed on the moment it arrives, so her voice can start on her first sentence
     * (PersonaLiveSpeech, in her engine) while she writes the rest.
     *
     * What is handed on is the model's text and nothing else ([ChatStreamReader]). How the
     * reply ended and the token counts, the cached ones among them, are noted on the
     * request's [ReplyOutcome] when the stream is through.
     *
     * It fails rather than hand on less than it seems:
     *  - a refusal by the model, or a stop by the host's filter, is the host declining. For
     *    a request of hers it ends the stream at once as [LLMError.ProviderRefused], and her
     *    line is never what it said. For any other request a refusal is shown as the stock
     *    assistant's answer, as [complete] shows it;
     *  - an event that is an error, and a stream that stops before it said the reply was
     *    over (no end marker and no reason), have broken off on the way: what came until
     *    then is not a whole reply, and a command at its end must not run.
     * Whatever was handed on before such a failure has been shown already; the failure
     * still reaches the caller, which marks the reply as broken off.
     *
     * Every reply is checked as it streams, whoever wrote it, where her replies are handed
     * on ([com.opendroid.ai.core.llm.WrappedLLMProvider], [com.opendroid.ai.core.llm.LiveReplyFilter]):
     * the start of a reply is held until it shows whether it is a stock refusal or her line.
     *
     * The encrypted route answers in one piece ([streamsLiveFor]): the whole reply is read,
     * opened and checked, and then handed on in one piece.
     */
    override fun streamComplete(request: LLMRequest): Flow<String> = flow {
        val route = routeOf(request)
        val startTime = System.currentTimeMillis()
        val pinnedUrl = route.pinnedUrl
        if (pinnedUrl != null) {
            val response = withThinkingSwitches(request, route, encrypted = true) { thinkingOff ->
                completeEncrypted(request, route.config, route.apiKey, pinnedUrl, route.model, startTime, thinkingOff)
            }
            // The host declining is never her line, here as anywhere.
            if (request.persona && (response.refused || FinishReason.isFilter(response.finishReason))) {
                throw LLMErrorMapper.providerRefused(name, route.model)
            }
            request.outcome?.noteFrom(response)
            if (response.content.isNotEmpty()) emit(response.content)
            return@flow
        }
        val opened = withThinkingSwitches(request, route, encrypted = false) { thinkingOff ->
            openStream(request, route, thinkingOff)
        }
        handOnStream(opened, request, route.model, startTime)
    }

    /** Sends the streaming request and waits for the head of the answer: a refusal of the request is thrown here. */
    private suspend fun openStream(request: LLMRequest, route: Route, thinkingOff: Boolean): OpenedCall {
        // Built off the caller's thread: her prompt, with pictures or sound on it, is large.
        val httpRequest = withContext(Dispatchers.IO) { plainRequest(request, route, thinkingOff, stream = true) }
        val opened = brainClient(route.config).opened(httpRequest)
        if (opened.response.isSuccessful) {
            // What the host says is left of the limits on the key: numbers only, for her governor.
            request.outcome?.let { outcome ->
                com.opendroid.ai.core.persona.measure.RateLimits.fromHeaders { opened.response.header(it) }?.let { limits ->
                    outcome.limitRequests = limits.limitRequests
                    outcome.remainingRequests = limits.remainingRequests
                    outcome.limitTokens = limits.limitTokens
                    outcome.remainingTokens = limits.remainingTokens
                }
            }
            return opened
        }
        try {
            throw withContext(Dispatchers.IO) {
                opened.response.toSafeProviderException(
                    provider = ProviderErrorDetail.Provider.CUSTOM_OPENAI,
                    request = request,
                    knownSecrets = listOf(route.apiKey)
                )
            }
        } finally {
            opened.response.close()
        }
    }

    /** Reads [opened] as it arrives and hands on her words; see [streamComplete]. */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<String>.handOnStream(
        opened: OpenedCall,
        request: LLMRequest,
        model: String,
        startTime: Long
    ) {
        val reader = ChatStreamReader()
        var finishReason: String? = null
        var usage: ChatStreamReader.Event.Usage? = null
        var pieces = 0
        var firstPieceAt = -1L
        suspend fun handOn(text: String) {
            if (pieces++ == 0) firstPieceAt = System.currentTimeMillis()
            emit(text)
        }
        // False once nothing more of the stream is wanted.
        suspend fun take(event: ChatStreamReader.Event): Boolean {
            when (event) {
                is ChatStreamReader.Event.Text -> handOn(event.text)
                // The model declining is never her line. To anyone else it is the stock
                // assistant's answer, as it would be shown from one piece.
                is ChatStreamReader.Event.Refusal -> when {
                    !request.persona -> handOn(event.text)
                    event.text.isNotBlank() -> throw LLMErrorMapper.providerRefused(name, model)
                }
                is ChatStreamReader.Event.Finish -> {
                    if (request.persona && FinishReason.isFilter(event.reason)) throw LLMErrorMapper.providerRefused(name, model)
                    finishReason = event.reason
                }
                is ChatStreamReader.Event.Usage -> usage = event
                ChatStreamReader.Event.Done -> return false
                ChatStreamReader.Event.Error -> throw LLMErrorMapper.replyBrokeOff(name, model)
            }
            return true
        }
        opened.readLines { line -> reader.line(line).all { take(it) } }
        reader.finish().forEach { take(it) }
        if (!reader.ended) throw LLMErrorMapper.replyBrokeOff(name, model)
        request.outcome?.let { outcome ->
            outcome.finishReason = finishReason
            outcome.promptTokens = usage?.promptTokens
            outcome.completionTokens = usage?.completionTokens
            outcome.cachedPromptTokens = usage?.cachedTokens
        }
        // Counts and times only (I8): never a word of the reply.
        val now = System.currentTimeMillis()
        Log.d(
            TAG,
            "Stream: first piece after ${if (firstPieceAt < 0) -1 else firstPieceAt - startTime} ms, whole after ${now - startTime} ms, " +
                "$pieces pieces, prompt ${usage?.promptTokens ?: -1} tokens of which ${usage?.cachedTokens ?: -1} cached, out ${usage?.completionTokens ?: -1}"
        )
    }

    override suspend fun isAvailable(): Boolean {
        // Available if the user configured it, or fallback checks pass
        return true
    }

    internal companion object {
        private const val TAG = "CustomOpenAIProvider"

        /** The model a request without one is sent to. */
        private const val DEFAULT_MODEL = "gpt-4o"

        /** Idle connections to her brain kept open: one per host she is spoken to at, and one spare. */
        private const val MAX_IDLE_CONNECTIONS = 2

        /** How long an idle connection to her brain is kept warm. */
        internal const val KEEP_WARM_MINUTES = 5L

        private fun modelOf(request: LLMRequest): String = request.model?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_UNPROCESSABLE = 422

        /**
         * Whether [failure] reads as the host turning down something in the request: a 400
         * or a 422, or another answer in the 400s whose error names a parameter. Not a key
         * that is refused, a limit that was hit or a model that is not there.
         */
        internal fun turnsDownAnOption(failure: LLMException): Boolean {
            val status = failure.status ?: return false
            if (status == HTTP_BAD_REQUEST || status == HTTP_UNPROCESSABLE) return true
            if (status !in 400..499) return false
            return listOfNotNull(failure.detail?.vendorType, failure.detail?.vendorCode).any { it.contains("param", ignoreCase = true) }
        }
    }
}
