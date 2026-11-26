package com.opendroid.ai.core.persona.measure

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * A Venice for the measure's tests: every streamed call is answered by [reply] on a clock of
 * the test's own ([now], in nanoseconds), which the lines of an answer move on as they come
 * and [pause] moves on as a wait would.
 */
class FakeWire(private val gets: (String) -> MeasureWire.Answer = { MeasureWire.Answer(404, "") }, private val reply: (Ask) -> Reply) : MeasureWire {

    /** One call as it was sent: its place, its body, whether it went compressed and how many bytes went, and the body read as JSON. */
    class Ask(val index: Int, val body: String, val gzip: Boolean, val startMillis: Long, val sentBytes: Int) {
        val json: JsonObject = JsonParser.parseString(body).asJsonObject
        val messages get() = json.getAsJsonArray("messages")
    }

    /** An answer: its status, its lines with the milliseconds after the start each comes at, and when it ends. */
    class Reply(
        val code: Int = 200,
        val lines: List<Pair<Long, String>> = emptyList(),
        val endMillis: Long = 0,
        val errorBody: String = "",
        val limits: RateLimits.Headers? = null,
        val failure: String? = null
    )

    var now = 0L
        private set
    val asks = ArrayList<Ask>()
    val pauses = ArrayList<Long>()

    val pause: suspend (Long) -> Unit = { millis ->
        pauses += millis
        now += millis * 1_000_000
    }

    override fun nanos(): Long = now

    override suspend fun get(path: String): MeasureWire.Answer = gets(path)

    override suspend fun stream(body: ByteArray, gzip: Boolean, line: (String, Long) -> Unit): MeasureWire.Streamed {
        // The wire compresses the body itself; what would go out is counted as it would be.
        val text = body.decodeToString()
        val sent = if (gzip) MeasureWire.gzip(body).size else body.size
        val start = now
        val ask = Ask(asks.size, text, gzip, start / 1_000_000, sent)
        asks += ask
        val r = reply(ask)
        if (r.code in 200..299) {
            for ((at, l) in r.lines) {
                now = start + at * 1_000_000
                line(l, now)
            }
        }
        now = start + maxOf(r.endMillis, r.lines.maxOfOrNull { it.first } ?: 0) * 1_000_000
        return MeasureWire.Streamed(r.code, start, start + 1_000_000, start + 2_000_000, now, sent, r.limits, r.errorBody, r.failure)
    }

    companion object {
        /** An SSE answer: [pieces] of text, the first at [firstMillis] and one every [everyMillis], then usage and [DONE]. */
        fun answer(
            pieces: List<String>,
            firstMillis: Long = 500,
            everyMillis: Long = 20,
            prompt: Int = 25_000,
            cached: Int? = 0,
            completion: Int = pieces.size,
            finish: String = "stop"
        ): Reply {
            val lines = ArrayList<Pair<Long, String>>()
            pieces.forEachIndexed { i, piece ->
                val escaped = piece.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                lines += (firstMillis + i * everyMillis) to """data: {"choices":[{"index":0,"delta":{"content":"$escaped"}}]}"""
                lines += (firstMillis + i * everyMillis) to ""
            }
            val last = firstMillis + (pieces.size - 1).coerceAtLeast(0) * everyMillis
            lines += last to """data: {"choices":[{"index":0,"delta":{},"finish_reason":"$finish"}]}"""
            val details = cached?.let { ""","prompt_tokens_details":{"cached_tokens":$it}""" }.orEmpty()
            lines += (last + 5) to """data: {"choices":[],"usage":{"prompt_tokens":$prompt,"completion_tokens":$completion$details}}"""
            lines += (last + 6) to "data: [DONE]"
            return Reply(200, lines, last + 10)
        }
    }
}
