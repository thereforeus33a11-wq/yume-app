package com.opendroid.ai.core.persona.measure

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * One streamed chat completion read as it arrives (server-sent events: `data: {...}` lines,
 * ended by `data: [DONE]`), with the times each line came, counted at the end from the moment the
 * call was sent ([record]): the first token (of
 * the answer or of any thinking that streams), the first word of the answer, the last token
 * and the end. The usage Venice sends at the end (`stream_options.include_usage`) is read for
 * the tokens in and out and for `prompt_tokens_details.cached_tokens`.
 *
 * The answer's text is held in memory for the caller alone: a measure of speed drops it, the
 * listening round reads its lines' kinds and drops it. It is never logged or kept (I8).
 */
class StreamReader {

    private val text = StringBuilder()
    private var firstToken: Long? = null
    private var firstContent: Long? = null
    private var lastToken: Long? = null
    private var pieces = 0
    private var thinkingPieces = 0
    private var promptTokens: Int? = null
    private var completionTokens: Int? = null
    private var cachedTokens: Int? = null
    private var reasoningTokens: Int? = null
    private var finishReason: String? = null
    private var done = false
    private var error: String? = null
    private var logprobPieces = 0

    /** One line of the stream, arrived at [atNanos]. */
    fun line(raw: String, atNanos: Long) {
        val line = raw.trimEnd('\r')
        if (!line.startsWith("data:")) return
        val data = line.removePrefix("data:").trim()
        if (data.isEmpty()) return
        if (data == "[DONE]") {
            done = true
            return
        }
        val chunk = try {
            JsonParser.parseString(data).obj()
        } catch (e: Exception) {
            null
        } ?: return
        chunk.get("error")?.let { e ->
            // Its kind only: a message can quote what was sent.
            val kind = e.obj()?.let { it.text("type") ?: it.get("code")?.takeIf { c -> c.isJsonPrimitive }?.asString }
            error = kind?.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }?.take(40)?.ifEmpty { null } ?: "error"
        }
        val choice = chunk.get("choices")?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull().obj()
        val delta = choice?.get("delta").obj()
        val content = delta?.text("content")
        val thinking = delta?.text("reasoning_content") ?: delta?.text("reasoning")
        if (!thinking.isNullOrEmpty()) {
            thinkingPieces++
            if (firstToken == null) firstToken = atNanos
            lastToken = atNanos
        }
        if (!content.isNullOrEmpty()) {
            pieces++
            text.append(content)
            if (firstToken == null) firstToken = atNanos
            if (firstContent == null) firstContent = atNanos
            lastToken = atNanos
        }
        // Whether a piece came with token probabilities (D66): counted only, never kept.
        choice?.get("logprobs").obj()?.get("content")?.takeIf { it.isJsonArray && it.asJsonArray.size() > 0 }?.let { logprobPieces++ }
        choice?.text("finish_reason")?.let { finishReason = it }
        chunk.get("usage").obj()?.let { usage ->
            usage.int("prompt_tokens")?.let { promptTokens = it }
            usage.int("completion_tokens")?.let { completionTokens = it }
            usage.get("prompt_tokens_details").obj()?.int("cached_tokens")?.let { cachedTokens = it }
            // Some hosts put the count at the top of usage instead.
            if (cachedTokens == null) usage.int("cached_tokens")?.let { cachedTokens = it }
            usage.get("completion_tokens_details").obj()?.int("reasoning_tokens")?.let { reasoningTokens = it }
        }
    }

    /** What the stream came to: sent at [startNanos], ended at [endNanos]. */
    fun record(startNanos: Long, endNanos: Long): Record {
        fun millis(at: Long): Long = (at - startNanos) / 1_000_000
        return Record(
            content = text.toString(),
            firstTokenMillis = firstToken?.let { millis(it) },
            firstContentMillis = firstContent?.let { millis(it) },
            lastTokenMillis = lastToken?.let { millis(it) },
            endMillis = millis(endNanos),
            pieces = pieces,
            thinkingPieces = thinkingPieces,
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            cachedTokens = cachedTokens,
            reasoningTokens = reasoningTokens,
            finishReason = finishReason,
            done = done,
            error = error,
            logprobPieces = logprobPieces
        )
    }

    /** One streamed answer, its times in milliseconds from the start of the call. */
    class Record(
        /** The answer's text, in memory for the caller only. */
        val content: String,
        val firstTokenMillis: Long?,
        val firstContentMillis: Long?,
        val lastTokenMillis: Long?,
        val endMillis: Long,
        /** How many pieces of the answer came, and of thinking. */
        val pieces: Int,
        val thinkingPieces: Int,
        val promptTokens: Int?,
        val completionTokens: Int?,
        val cachedTokens: Int?,
        val reasoningTokens: Int?,
        val finishReason: String?,
        /** The stream ended with `[DONE]`. */
        val done: Boolean,
        /** An error the stream carried in its body, by kind; null where none. */
        val error: String?,
        /** How many pieces came with token probabilities; their numbers are not kept. */
        val logprobPieces: Int = 0
    )

    private fun JsonElement?.obj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.text(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.int(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
}
