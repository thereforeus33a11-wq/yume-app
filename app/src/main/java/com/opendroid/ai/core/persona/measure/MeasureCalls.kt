package com.opendroid.ai.core.persona.measure

import com.google.gson.Gson
import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras

/**
 * How one call of a measure is put together and sent: the body built the way her replies'
 * bodies are, streamed, and what came back read into numbers ([MeasureMaths.Call]).
 */
object MeasureCalls {

    private val GSON = Gson()

    /**
     * The body of one streamed call to [model]: [messages], at most [maxTokens], at
     * [temperature], with [options] (hers for this model: [com.opendroid.ai.core.persona.BrainModels.replyOptions])
     * laid over [providerOptions] (his for the provider) the way her replies get them
     * ([OpenAiCompatExtras.mergeExtraBody]): Venice's own system prompt off, and thinking asked
     * off where her options say nothing. Without [thinkingSwitches] (a model that turned them
     * down), her options and the thinking switches stay out. Streamed with usage, under
     * [cacheKey] where one is given (`prompt_cache_key`, top level).
     */
    fun body(
        model: String,
        messages: List<Map<String, Any>>,
        maxTokens: Int,
        temperature: Float,
        options: String?,
        providerOptions: String?,
        cacheKey: String?,
        thinkingSwitches: Boolean = true,
        /** Fields of a check's own, at the top level ([LogprobsCheck]). */
        extra: Map<String, Any> = emptyMap()
    ): ByteArray {
        val body = mutableMapOf<String, Any>("model" to model, "messages" to messages, "temperature" to temperature)
        if (thinkingSwitches) {
            OpenAiCompatExtras.mergeExtraBody(
                body, providerOptions, options,
                baseUrl = MeasureWire.BASE, requestKeepsOwnSampling = true, thinkingOff = options.isNullOrBlank()
            )
        } else {
            OpenAiCompatExtras.mergeExtraBody(body, providerOptions, null, baseUrl = MeasureWire.BASE)
        }
        // The measure sets the room itself, under the one name.
        body.remove("max_completion_tokens")
        body["max_tokens"] = maxTokens
        body["stream"] = true
        body["stream_options"] = mapOf("include_usage" to true)
        cacheKey?.let { body["prompt_cache_key"] = it }
        body.putAll(extra)
        return GSON.toJson(body).toByteArray(Charsets.UTF_8)
    }

    /** A message of [role] with plain [text]. */
    fun message(role: String, text: String): Map<String, Any> = mapOf("role" to role, "content" to text)

    /** A user message of [text] and one clip of sound ([base64], in the format named [format]). */
    fun withAudio(text: String, base64: String, format: String): Map<String, Any> = mapOf(
        "role" to "user",
        "content" to listOf(
            mapOf("type" to "text", "text" to text),
            mapOf("type" to "input_audio", "input_audio" to mapOf("data" to base64, "format" to format))
        )
    )

    /** One call sent: its numbers, what the stream came to (when it answered), and how the call went. */
    class Sent(val call: MeasureMaths.Call, val record: StreamReader.Record?, val streamed: MeasureWire.Streamed)

    /** Sends [body] through [wire] and reads the stream as it comes. */
    suspend fun send(wire: MeasureWire, body: ByteArray, gzip: Boolean = false): Sent {
        val reader = StreamReader()
        val streamed = wire.stream(body, gzip) { line, at -> reader.line(line, at) }
        val record = if (streamed.ok) reader.record(streamed.startNanos, streamed.endNanos) else null
        val answered = record != null && record.error == null && (record.done || record.finishReason != null) &&
            (record.pieces > 0 || record.thinkingPieces > 0 || record.completionTokens != null)
        val call = MeasureMaths.Call(
            code = streamed.code,
            ok = answered,
            firstTokenMillis = record?.firstTokenMillis,
            lastTokenMillis = record?.lastTokenMillis,
            roundTripMillis = (streamed.endNanos - streamed.startNanos) / 1_000_000,
            uploadMillis = streamed.bodySentNanos?.let { (it - streamed.startNanos) / 1_000_000 },
            bytesSent = streamed.bytesSent,
            promptTokens = record?.promptTokens,
            cachedTokens = record?.cachedTokens,
            completionTokens = record?.completionTokens,
            finishReason = record?.finishReason
        )
        return Sent(call, record, streamed)
    }

    /** Whether a failed call means the rest of a run should stop: his key, his balance or his limits. */
    fun stopsTheRun(code: Int): Boolean = code == 401 || code == 402 || code == 403 || code == 429

    /** Whether a failed call reads as the model turning down an option of the request. */
    fun turnsDownAnOption(code: Int): Boolean = code == 400 || code == 422

    /** Why a call gave no answer, in a few words for his screen: its status and what that means, never its text. */
    fun failureWords(sent: Sent): String {
        val code = sent.streamed.code
        return when {
            code == 0 -> "no connection to Venice" + (sent.streamed.failure?.let { " ($it)" } ?: "")
            code == 401 || code == 403 -> "Venice did not take the key (HTTP $code)"
            code == 402 -> "the Venice balance is used up (HTTP 402)"
            code == 429 -> "Venice said too many requests (HTTP 429)"
            code == 404 -> "Venice does not offer the model now (HTTP 404)"
            code == 400 || code == 422 -> "Venice would not take the request (HTTP $code)"
            code >= 500 -> "Venice failed to answer (HTTP $code)"
            code in 200..299 -> sent.record?.error?.let { "the stream broke off with an error ($it)" } ?: "the stream ended without an answer"
            else -> "HTTP $code"
        }
    }
}
