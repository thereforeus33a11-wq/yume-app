package com.opendroid.ai.core.mind

import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.life.ears.HeardClip
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.ReplyOutcome
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.RetryPolicy
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.replyProviderName
import com.opendroid.ai.data.models.selectedModelFor
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one line between her body and her mind (CONTINUOUS_PLAN §3.7): whatever brain she runs on
 * is reached through this, so that her mind on hardware he controls (Way 3) later replaces only
 * the link. Every word of hers comes back through it, from her one model.
 */
interface MindLink {

    /**
     * Streams one beat: [onPiece] is handed her text the moment each piece arrives, and the
     * numbers come back when the stream is through. Cancelling ends the call at once. A failure
     * is a [MindLinkException].
     */
    suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): Result

    /** The brain the link reaches now, as her "you, now" block names it. */
    suspend fun brain(): SelfModel.Brain

    /**
     * Whether her brain could take his voice as sound on its route now. Her mind counts her as
     * hearing only when her ears also hand it his voice as sound ([LiveTimeline.soundFed]): a
     * brain that could hear, given the phone's transcript, reads a transcript and is told so.
     */
    suspend fun hears(): Boolean

    /** What a beat came back with: its numbers, and the text without reasoning the host put in front of it, where it did. */
    data class Result(val usage: MindUsage, val withoutReasoning: String? = null, val model: String = "")
}

/** A beat that did not come back, by kind only: never with a word of the prompt or of hers (I8). */
class MindLinkException(val kind: Kind, val status: Int? = null, cause: Throwable? = null) : Exception("Her beat did not come back: $kind${status?.let { " ($it)" } ?: ""}", cause) {
    enum class Kind {
        /** The host turned it down for going too fast (429). */
        RATE_LIMITED,

        /** The host or the model declined: never her line. */
        REFUSED,

        /** The phone's own rules refused to send it (a route he does not allow, no key, no address). */
        NOT_SENT,

        /** Nothing came back: no network, a timeout, a stream that broke off. */
        UNREACHED,
        OTHER
    }
}

/**
 * Her brain on Venice (Way 1), through the one gate every prompt of hers passes: the provider her
 * replies are written by, with her model, her options, her route's rules and her key
 * ([PersonaEngine.chatProvider], [com.opendroid.ai.core.llm.WrappedLLMProvider]). In the clear the
 * reply streams as server-sent events (Phase 0's client, with her stream id as the cache key); on
 * the encrypted route it answers in one piece.
 *
 * Every beat runs with her hidden thinking off: her `<<` lines are her thinking, in her stream.
 * A beat of her own time runs under [OwnPurpose.BEAT], so that it goes on her own-time key where
 * he gave her one and is counted in her own-time ledger; a beat of talk is his, and is not (I10).
 */
@Singleton
class VeniceMindLink @Inject constructor(
    private val engine: PersonaEngine,
    private val settingsRepository: SettingsRepository,
    private val ownLedger: OwnLedger
) : MindLink {

    override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): MindLink.Result {
        val config = settingsRepository.llmConfig.first()
        val provider = engine.chatProvider(config)
        val outcome = ReplyOutcome()
        val asked = requestFor(request, config).copy(outcome = outcome)
        try {
            if (request.own) {
                withContext(ownLedger.call(OwnPurpose.BEAT)) { provider.streamComplete(asked).collect { onPiece(it) } }
            } else {
                provider.streamComplete(asked).collect { onPiece(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MindLinkException) {
            throw e
        } catch (e: LLMException) {
            throw MindLinkException(kindOf(e), e.status, e)
        } catch (e: Exception) {
            throw MindLinkException(MindLinkException.Kind.UNREACHED, null, e)
        }
        return MindLink.Result(
            usage = MindUsage(
                promptTokens = outcome.promptTokens,
                cachedTokens = outcome.cachedPromptTokens,
                completionTokens = outcome.completionTokens,
                finishReason = outcome.finishReason,
                limitRequests = outcome.limitRequests,
                remainingRequests = outcome.remainingRequests,
                limitTokens = outcome.limitTokens,
                remainingTokens = outcome.remainingTokens
            ),
            withoutReasoning = outcome.withoutReasoning,
            model = modelOf(config)
        )
    }

    override suspend fun brain(): SelfModel.Brain = brainOf(settingsRepository.llmConfig.first())

    override suspend fun hears(): Boolean = HeardClip.reachesHer(settingsRepository.llmConfig.first())

    companion object {
        /**
         * The request of one beat, marked as hers: her model and her typed options, her hidden
         * thinking off, its room kept as the beat asks ([BeatPrompt.roomFor]) whatever options were
         * typed, and nothing to retry: a beat that fails is told as one, and the next beat comes.
         * Only a beat of her own time may be kept cached longer, where he chose that (decision 7).
         */
        fun requestFor(request: BeatPrompt.Request, config: LLMConfig): LLMRequest = LLMRequest(
            systemPrompt = request.systemPrompt,
            messages = request.messages,
            temperature = PersonaEngine.herTemperature(),
            maxTokens = request.maxTokens,
            responseFormat = ResponseFormat.TEXT,
            retryPolicy = RetryPolicy.NONE,
            modelOverride = config.personaChatModel.trim().ifEmpty { null },
            extraBodyOverride = config.personaChatExtraBody.trim().ifEmpty { null },
            persona = true,
            keepsOwnSampling = true,
            thinkingOff = true,
            // Nobody waits on a beat: a beat she leaves empty is hers, and no line of it is taken for his.
            ownMoment = true,
            // A beat while she is with him carries his live talk: never cached longer than the host's default (decision 7).
            withHim = !request.own,
            // Its "user" side is the world, never him: written out as text, it is her stream so far.
            beat = true
        )

        fun modelOf(config: LLMConfig): String {
            val provider = config.replyProviderName()
            return config.personaChatModel.trim().ifEmpty { if (ProviderCatalog.isKnown(provider)) config.selectedModelFor(provider) else "" }
        }

        /**
         * Her brain as her "you, now" block names it: the name of what she runs on, where it runs and
         * who can read it, in words said to her. The route's own label ([RoutePrivacy.label]) is his,
         * for his settings ("on your own network" is his network), so she gets her own words for it.
         * Venice is named only where the route is Venice's (its encrypted route and its Private tier);
         * elsewhere it is the service her brain runs on.
         */
        fun brainOf(config: LLMConfig): SelfModel.Brain {
            val route = RouteClassifier.personaRoute(config)
            return SelfModel.Brain(model = modelOf(config).ifEmpty { CHOSEN_BY_HIM }, route = routeWords(route), whoCanRead = whoCanRead(route))
        }

        /** Who can read what is sent to her brain on [route], as she is told it. */
        fun whoCanRead(route: RoutePrivacy): String = when (route) {
            RoutePrivacy.ON_DEVICE -> "it runs on this phone: nobody else reads it"
            RoutePrivacy.OWN_NETWORK -> "it runs on his own network: nobody else reads it"
            RoutePrivacy.ENCRYPTED -> "end to end encrypted to a sealed enclave: Venice cannot read it"
            RoutePrivacy.PRIVATE_TIER -> "Venice reads what is sent to answer it and says it keeps nothing; nobody else can read it"
            RoutePrivacy.HOSTED -> "the service it runs on can read what is sent"
        }

        /** Where her brain runs, as she is told it. */
        fun routeWords(route: RoutePrivacy): String = when (route) {
            RoutePrivacy.ON_DEVICE -> "on this phone"
            RoutePrivacy.OWN_NETWORK -> "on his own network"
            RoutePrivacy.ENCRYPTED -> "at Venice, end to end encrypted"
            RoutePrivacy.PRIVATE_TIER -> "at Venice, on its private tier"
            RoutePrivacy.HOSTED -> "at a hosted service"
        }

        /** What her brain is called where his settings name none: the one he set for her, as she is told it. */
        const val CHOSEN_BY_HIM = "the one he set for you"

        fun kindOf(e: LLMException): MindLinkException.Kind = when {
            e.status == 429 || e.error == LLMError.RateLimited -> MindLinkException.Kind.RATE_LIMITED
            e.error == LLMError.ProviderRefused -> MindLinkException.Kind.REFUSED
            e.status == null && !e.requestSent -> MindLinkException.Kind.NOT_SENT
            e.status == null -> MindLinkException.Kind.UNREACHED
            else -> MindLinkException.Kind.OTHER
        }
    }
}
