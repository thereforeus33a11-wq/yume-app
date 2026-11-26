package com.opendroid.ai.core.llm

import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class ToolDefinition(
    val name: String,
    val description: String,
    val parameters: String // JSON Schema string representing parameters
)

@Serializable
sealed class StreamChunk {
    @Serializable
    data class Content(val text: String) : StreamChunk()
    @Serializable
    data class ToolCall(val name: String, val arguments: String) : StreamChunk()
}

interface AIProvider {
    suspend fun generate(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition> = emptyList()
    ): Flow<StreamChunk>
}

interface LLMProvider : AIProvider {
    val name: String
    val availableModels: List<String>
    suspend fun complete(request: LLMRequest): LLMResponse
    fun streamComplete(request: LLMRequest): Flow<String>
    suspend fun isAvailable(): Boolean

    /**
     * True when [streamComplete] hands text on while the model is still writing: the models
     * on the phone, and her brain in the clear (the compatible provider). The other hosted
     * providers answer in one piece and only replay it word by word; for those
     * [WrappedLLMProvider] asks for the whole reply instead, so that it can be checked
     * (a refusal, reasoning text, a reply that was cut off) before any of it is shown. A
     * reply that streams live is checked as it comes ([LiveReplyFilter]).
     */
    val streamsLive: Boolean get() = false

    /**
     * Whether [streamComplete] hands text on while the model writes for this request in
     * particular. As [streamsLive], unless a provider streams for some routes and not for
     * others: the compatible provider streams in the clear and answers in one piece on its
     * encrypted route. [request] carries the model it is for where that is known.
     */
    suspend fun streamsLiveFor(request: LLMRequest): Boolean = streamsLive

    override suspend fun generate(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>
    ): Flow<StreamChunk> {
        val systemPrompt = "You are an autonomous AI agent for Android."
        val request = LLMRequest(
            systemPrompt = systemPrompt,
            messages = messages,
            tools = tools.map { Tool(it.name, it.description, it.parameters) }
        )
        return kotlinx.coroutines.flow.flow {
            streamComplete(request).collect { text ->
                emit(StreamChunk.Content(text))
            }
        }
    }
}

/**
 * Ephemeral provider configuration captured with a resolved request. It is
 * deliberately excluded from serialization and renders only as redacted text.
 */
class ProviderRequestConfig(
    val apiKey: String,
    val endpoint: String
) {
    override fun toString(): String = "<redacted provider configuration>"
}

@Serializable
data class LLMRequest(
    val systemPrompt: String,
    val messages: List<ChatMessage>,
    /**
     * Resolved by [WrappedLLMProvider] from the provider/model pairing. Direct
     * provider callers may leave it null and receive the catalog default.
     */
    val model: String? = null,
    val temperature: Float = 0.7f,
    val maxTokens: Int = 2000,
    val responseFormat: ResponseFormat = ResponseFormat.JSON,
    val tools: List<Tool>? = null,
    val retryPolicy: RetryPolicy = RetryPolicy.DEFAULT,
    /**
     * Marks the request for [PlanningRequestRewriter]. Only [buildPlanningRequest] sets it; prompt
     * text never decides this, because prompts can embed text written by third parties.
     */
    @Transient
    val purpose: RequestPurpose = RequestPurpose.GENERAL,
    /** What a [RequestPurpose.PLANNING] request hands the rewriter as its memory context. */
    @Transient
    val memoryContext: String = "",
    @Transient
    val providerConfig: ProviderRequestConfig? = null,
    /**
     * Sends this request to another model of the same provider than the one selected in
     * Settings. Set only by the persona's own calls, so that one model can plan device
     * actions and another can write her replies.
     */
    @Transient
    val modelOverride: String? = null,
    /** Extra request options for this request, laid over the provider's own (see [modelOverride]). */
    @Transient
    val extraBodyOverride: String? = null,
    /**
     * True for a request the persona makes for herself: her reply, her notebook, her line
     * about a result. Her prompt is never cut to fit a model, and an answer that is the
     * model's host refusing is an error, never her line. Set only where [modelOverride] is.
     */
    @Transient
    val persona: Boolean = false,
    /**
     * True when [temperature] and [maxTokens] were chosen for this call and are not to be
     * replaced by [extraBodyOverride]: her notebook pass and her sleep pass ask
     * for a low temperature and a short answer so that what comes back can be checked.
     */
    @Transient
    val keepsOwnSampling: Boolean = false,
    /**
     * True for a call in the persona's own voice (her reply, a moment of her own) for which
     * the owner typed no options of hers. At Venice such a call asks the model to write
     * its answer without thinking it through in secret first, and to send no thinking
     * back ([com.opendroid.ai.core.llm.providers.OpenAiCompatExtras.mergeExtraBody]),
     * under whatever options the owner typed for the provider. Set only where [persona] is.
     */
    @Transient
    val thinkingOff: Boolean = false,
    /** Filled in when the reply ends, for a caller that reads it as a stream. See [ReplyOutcome]. */
    @Transient
    val outcome: ReplyOutcome? = null,
    /**
     * True for a moment of the persona's own: a request that nobody's message started and
     * that nobody waits on for a reply. Two things follow for what comes back. An answer
     * the model ended by itself with nothing in it is an answer, not a failure: she let
     * the moment pass. And it is not her side of a talk, so a line of it that begins like
     * a line of his is hers and is not cut off as his next turn. Set only where [persona] is.
     */
    @Transient
    val ownMoment: Boolean = false,
    /**
     * True for a beat of her stream while she is with him (CONTINUOUS_PLAN §2.4): his live talk is
     * in its prompt. It is an [ownMoment] in how its answer is read, but not her own time: its
     * prompt is never asked to stay cached longer than the host's default (his decision 7,
     * "default while they talk"; [com.opendroid.ai.core.llm.providers.OpenAiCompatExtras.keepsLonger]).
     */
    @Transient
    val withHim: Boolean = false,
    /**
     * True for a beat of her stream (CONTINUOUS_PLAN §2.4), with him or alone: its "user" side is the
     * world as the phone saw it, never him. Where the earlier messages have to be written out as text
     * ([com.opendroid.ai.core.llm.providers.VeniceE2eeMessages.fold]) they are her stream so far, not a
     * conversation, and the world's side is not marked as his. Set only where [persona] is.
     */
    @Transient
    val beat: Boolean = false,
    /**
     * True for a call of hers that something came to her for (his message, the words for
     * something the phone sends, a pass over her notebook, a picture of herself): an answer the
     * model ended by itself with nothing in it is her letting it pass, never a failure, and it
     * is not asked again (HER_PRINCIPLES, "Nothing obliges her to answer or react"). Unlike
     * [ownMoment] it asks nothing of the host's cache and does not mean her own time. A refusal
     * by the host and a length cut stay errors. Set only where [persona] is.
     */
    @Transient
    val silenceIsAnAnswer: Boolean = false
)

/**
 * How a reply ended. A caller of [LLMProvider.streamComplete] only ever receives text, so
 * it puts one of these on its request and reads it once the stream is through.
 *
 * For a provider that answers in one piece [WrappedLLMProvider] fills it in from the
 * response. A provider that hands text on while the model writes ([LLMProvider.streamsLive])
 * notes the reason itself when its stream ends.
 */
class ReplyOutcome {
    /** The provider's own word for why the reply stopped, or null when it gave none. */
    @Volatile var finishReason: String? = null

    /**
     * Set when a reply that was handed on while the model wrote it turned out to open with
     * reasoning that could only be recognised later: a closing reasoning tag with no
     * opening one. This is the reply without it, possibly empty. A caller that kept the
     * pieces as they came puts this in their place.
     */
    @Volatile var withoutReasoning: String? = null

    /** True when the reply stopped at the length limit and not because it was finished. */
    val cutOff: Boolean get() = FinishReason.isLength(finishReason)

    /** The prompt tokens the provider counted (`usage.prompt_tokens`), or null when it did not say. */
    @Volatile var promptTokens: Int? = null

    /** The completion tokens the provider counted (`usage.completion_tokens`), or null when it did not say. */
    @Volatile var completionTokens: Int? = null

    /**
     * How many of [promptTokens] the host read from its prompt cache
     * (`usage.prompt_tokens_details.cached_tokens`), or null when it did not say. A count only.
     */
    @Volatile var cachedPromptTokens: Int? = null

    /**
     * What the host's `x-ratelimit-*` headers said of the limits on the key and what is left of
     * them, on a reply that streamed; null where it sent none. Numbers only: her governor
     * slows her beats before the limits are reached (CONTINUOUS_PLAN §2.4).
     */
    @Volatile var limitRequests: Long? = null
    @Volatile var remainingRequests: Long? = null
    @Volatile var limitTokens: Long? = null
    @Volatile var remainingTokens: Long? = null

    /** Notes what [response] says of how it ended and what it counted. */
    fun noteFrom(response: LLMResponse) {
        finishReason = response.finishReason
        promptTokens = response.promptTokens
        completionTokens = response.completionTokens
        cachedPromptTokens = response.cachedPromptTokens
    }

    /** Forgets what an attempt noted, before the next one starts. */
    fun clear() {
        finishReason = null
        withoutReasoning = null
        promptTokens = null
        completionTokens = null
        cachedPromptTokens = null
        limitRequests = null
        remainingRequests = null
        limitTokens = null
        remainingTokens = null
    }
}

/** The reasons a provider gives for the end of a reply, in the words the OpenAI-style APIs use. */
object FinishReason {
    const val STOP = "stop"
    const val LENGTH = "length"
    const val CONTENT_FILTER = "content_filter"

    fun isLength(reason: String?): Boolean = reason.equals(LENGTH, ignoreCase = true)

    fun isFilter(reason: String?): Boolean = reason.equals(CONTENT_FILTER, ignoreCase = true)
}

enum class ResponseFormat {
    JSON, TEXT
}

enum class RequestPurpose {
    GENERAL,
    PLANNING,

    /**
     * Planning an instruction that another model on this phone wrote. Rewritten like
     * [PLANNING], with the planner told that it is a tool. See [buildPlanningRequest].
     */
    PLANNING_TOOL
}

enum class RetryPolicy {
    DEFAULT,
    NONE
}

@Serializable
data class Tool(
    val name: String,
    val description: String,
    val parameters: String // JSON Schema string representing parameters
)

@Serializable
data class LLMResponse(
    val content: String,
    val tokensUsed: Int,
    val model: String,
    val provider: String,
    val latencyMs: Long,
    /** Why the reply stopped ([FinishReason]), where the provider says. */
    val finishReason: String? = null,
    /** True when [content] is the provider's own refusal text and not an answer. */
    val refused: Boolean = false,
    /** The prompt tokens the provider counted (`usage.prompt_tokens`); null where it does not say. */
    val promptTokens: Int? = null,
    /** The completion tokens the provider counted (`usage.completion_tokens`); null where it does not say. */
    val completionTokens: Int? = null,
    /**
     * How many of [promptTokens] the host read from its prompt cache
     * (`usage.prompt_tokens_details.cached_tokens`); null where it does not say. A count only.
     */
    val cachedPromptTokens: Int? = null
)

fun List<ChatMessage>.toOpenAIMessages(systemPrompt: String): List<Map<String, Any>> {
    val messagesList = mutableListOf<Map<String, Any>>()
    messagesList.add(mapOf("role" to "system", "content" to systemPrompt))
    this.forEach { msg ->
        val role = if (msg.sender == ChatMessage.Sender.USER) "user" else "assistant"
        val pictures = listOfNotNull(msg.imageBase64) + msg.moreImagesBase64
        if ((pictures.isNotEmpty() || msg.audioBase64 != null || msg.audioClips.isNotEmpty()) && role == "user") {
            val parts = mutableListOf<Map<String, Any>>(mapOf("type" to "text", "text" to msg.text))
            pictures.forEach { picture ->
                parts += mapOf("type" to "image_url", "image_url" to mapOf("url" to "data:image/jpeg;base64,$picture"))
            }
            // His voice as sound, for a model that hears: Venice's input_audio part (base64, wav).
            msg.audioBase64?.let { clip ->
                parts += mapOf("type" to "input_audio", "input_audio" to mapOf("data" to clip, "format" to "wav"))
            }
            // Stretches of his voice in her stream, each as its own part in the format it was encoded in once.
            msg.audioClips.forEach { clip ->
                parts += mapOf("type" to "input_audio", "input_audio" to mapOf("data" to clip.base64, "format" to clip.format))
            }
            messagesList.add(mapOf("role" to role, "content" to parts))
        } else {
            messagesList.add(mapOf("role" to role, "content" to msg.text))
        }
    }
    return messagesList
}
