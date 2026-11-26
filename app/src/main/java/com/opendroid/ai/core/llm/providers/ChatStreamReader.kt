package com.opendroid.ai.core.llm.providers

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Reads an OpenAI-style chat completion that arrives as server-sent events (`stream: true`),
 * one line at a time, as the lines come in. Pure: it is handed lines and hands back what
 * each one meant, so the provider can pass her words on the moment they are written.
 *
 * What an event can carry:
 *  - [Event.Text]: a piece of the reply (`choices[0].delta.content`), exactly as it came. A
 *    piece can end in the middle of a word, of a sentence or of a tag; whoever reads the
 *    reply looks at all of it so far, never at one piece alone.
 *  - [Event.Refusal]: the model declining (`delta.refusal`). It is never text of hers.
 *  - [Event.Finish]: why the reply ended (`finish_reason`).
 *  - [Event.Usage]: the token counts that `stream_options.include_usage` asks for, sent in a
 *    last event of their own, with how many of the prompt tokens came from the host's cache
 *    (`usage.prompt_tokens_details.cached_tokens`). Numbers only.
 *  - [Event.Done]: the end marker, `[DONE]`.
 *  - [Event.Error]: an event that is an error and not a piece of the reply.
 *
 * The model's reasoning, sent beside the reply (`reasoning_content`, `reasoning`), is not the
 * reply and is dropped unread. Reasoning a model writes inline, inside the reply, stays in
 * the text: it is recognised where every reply is checked as it streams
 * ([com.opendroid.ai.core.llm.LiveReplyFilter]) and where her voice reads it as it comes
 * (PersonaLiveSpeech, in her engine).
 *
 * The event format is read the way the standard has it: `data:` lines gather into one event
 * until a blank line, a line starting with `:` is a comment (a keep-alive), and `event:`,
 * `id:` and `retry:` lines say nothing about the reply (`event: error` excepted). A server
 * that leaves out the blank line between events is read all the same: a `data:` line that
 * comes after a whole event starts the next one.
 *
 * A server that ignores `stream` and answers with one JSON document is read whole at [finish].
 */
internal class ChatStreamReader {

    sealed class Event {
        data class Text(val text: String) : Event()
        data class Refusal(val text: String) : Event()
        data class Finish(val reason: String) : Event()
        data class Usage(val promptTokens: Int?, val completionTokens: Int?, val cachedTokens: Int?) : Event()
        data object Done : Event()
        data object Error : Event()
    }

    private val data = StringBuilder()
    private var dataLines = 0
    private var eventName = ""
    private val unframed = StringBuilder()
    private var sawEvents = false

    /** True once the stream said the reply was over: the end marker, or a reason for the end. */
    var ended: Boolean = false
        private set

    /** What [line], one line of the body without its line break, completes. */
    fun line(line: String): List<Event> {
        val text = line.removeSuffix("\r")
        if (text.isEmpty()) return dispatch()
        if (text.startsWith(":")) return emptyList()
        val field = text.substringBefore(':')
        val value = if (':' in text) text.substringAfter(':').removePrefix(" ") else ""
        return when (field) {
            "data" -> {
                sawEvents = true
                // A server that sends no blank line between events: what is gathered is
                // already a whole event, so this line starts the next one.
                val before = if (dataLines > 0 && isWhole(data.toString())) dispatch() else emptyList()
                if (dataLines > 0) data.append('\n')
                data.append(value)
                dataLines++
                before
            }
            "event" -> {
                sawEvents = true
                eventName = value.trim()
                emptyList()
            }
            "id", "retry" -> emptyList()
            else -> {
                // Before the first event, a body that is not an event stream at all.
                if (!sawEvents) unframed.append(text).append('\n')
                emptyList()
            }
        }
    }

    /**
     * What is left once the body has ended: an event still gathering, or, for a body that
     * was no event stream at all, the whole JSON answer.
     */
    fun finish(): List<Event> {
        val last = dispatch()
        if (sawEvents || unframed.isBlank()) return last
        val whole = parse(unframed.toString()) ?: return last
        unframed.setLength(0)
        if (isError(whole, "")) return last + Event.Error
        val events = last.toMutableList()
        val choice = firstChoice(whole)
        val message = choice?.objectOrNull("message")
        message?.stringOrNull("content")?.takeIf { it.isNotEmpty() }?.let { events += Event.Text(it) }
        message?.stringOrNull("refusal")?.takeIf { it.isNotBlank() }?.let { events += Event.Refusal(it) }
        finishReason(choice)?.let { events += Event.Finish(it) }
        usageOf(whole)?.let { events += it }
        // An answer in one piece is whole once it parses as one.
        if (choice != null) ended = true
        return events
    }

    private fun dispatch(): List<Event> {
        if (dataLines == 0) {
            eventName = ""
            return emptyList()
        }
        val payload = data.toString().trim()
        val name = eventName
        data.setLength(0)
        dataLines = 0
        eventName = ""
        if (payload == DONE) {
            ended = true
            return listOf(Event.Done)
        }
        // A keep-alive with nothing in it, or a line that is not JSON: no part of the reply.
        val event = parse(payload) ?: return if (name == "error") listOf(Event.Error) else emptyList()
        if (isError(event, name)) return listOf(Event.Error)
        val events = ArrayList<Event>(2)
        val choice = firstChoice(event)
        val delta = choice?.objectOrNull("delta")
        delta?.stringOrNull("content")?.takeIf { it.isNotEmpty() }?.let { events += Event.Text(it) }
        delta?.stringOrNull("refusal")?.takeIf { it.isNotEmpty() }?.let { events += Event.Refusal(it) }
        finishReason(choice)?.let {
            ended = true
            events += Event.Finish(it)
        }
        usageOf(event)?.let { events += it }
        return events
    }

    /** True for an event that is an error: so named, or one that carries an error and no reply. */
    private fun isError(event: JsonObject, name: String): Boolean =
        name == "error" || (event.get("error")?.let { !it.isJsonNull } == true && firstChoice(event) == null)

    private fun finishReason(choice: JsonObject?): String? =
        choice?.stringOrNull("finish_reason")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_REASON_CHARS }

    private fun usageOf(root: JsonObject): Event.Usage? {
        val usage = root.objectOrNull("usage") ?: return null
        val cached = usage.objectOrNull("prompt_tokens_details")?.count("cached_tokens")
        return Event.Usage(usage.count("prompt_tokens"), usage.count("completion_tokens"), cached)
    }

    private fun isWhole(gathered: String): Boolean {
        val text = gathered.trim()
        return text == DONE || parse(text) != null
    }

    private fun parse(json: String): JsonObject? = try {
        JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
    } catch (e: Exception) {
        null
    }

    private fun firstChoice(root: JsonObject): JsonObject? =
        root.get("choices")?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull()?.asObjectOrNull()

    private fun JsonElement.asObjectOrNull(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.objectOrNull(key: String): JsonObject? = get(key)?.asObjectOrNull()

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    /** A count, or null when there is none that can be read. */
    private fun JsonObject.count(key: String): Int? = get(key)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.let { runCatching { it.asInt }.getOrNull() }
        ?.takeIf { it >= 0 }

    private companion object {
        const val DONE = "[DONE]"

        /** A reason is one short word; anything longer is not one. */
        const val MAX_REASON_CHARS = 32
    }
}
