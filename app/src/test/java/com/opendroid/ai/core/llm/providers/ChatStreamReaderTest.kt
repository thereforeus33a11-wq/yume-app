package com.opendroid.ai.core.llm.providers

import com.opendroid.ai.core.llm.LiveReplyFilter
import com.opendroid.ai.core.llm.providers.ChatStreamReader.Event
import com.opendroid.ai.core.persona.PersonaLiveSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reader of her brain's stream, against bodies in the shape the OpenAI-style hosts
 * send them (`app/src/test/resources/llm_stream`): what comes out is her words as she
 * wrote them, how the reply ended and the counts, and nothing else.
 */
class ChatStreamReaderTest {

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("llm_stream/$name")!!.use { it.readBytes().decodeToString() }

    /** Every event the body of [name] gives, read a line at a time as it would arrive, and the reader after it. */
    private fun read(name: String): Pair<List<Event>, ChatStreamReader> = readText(fixture(name))

    private fun readText(body: String): Pair<List<Event>, ChatStreamReader> {
        val reader = ChatStreamReader()
        // Lines as Okio hands them over: without "\n"; a "\r" before it is left for the reader.
        val events = body.split("\n").flatMap(reader::line) + reader.finish()
        return events to reader
    }

    private fun List<Event>.text(): String = filterIsInstance<Event.Text>().joinToString("") { it.text }

    @Test
    fun `pieces that split words and sentences come out as written, in order, with the reason, the counts and the end`() {
        val (events, reader) = read("split_words.sse")

        assertEquals("hey you. where were you? *pokes your cheek*\nmissed you", events.text())
        // Each piece as it came: nothing is joined or held back here.
        assertEquals(
            listOf("hey", " y", "ou. wh", "ere were", " you", "? *pok", "es your", " cheek*\nmiss", "ed you"),
            events.filterIsInstance<Event.Text>().map { it.text }
        )
        assertEquals(Event.Finish("stop"), events.filterIsInstance<Event.Finish>().single())
        assertEquals(Event.Usage(promptTokens = 25013, completionTokens = 41, cachedTokens = 24576), events.filterIsInstance<Event.Usage>().single())
        assertEquals(Event.Done, events.last())
        assertTrue(reader.ended)
        assertTrue(events.none { it is Event.Refusal || it is Event.Error })
    }

    @Test
    fun `reasoning sent beside the reply never comes out as text`() {
        val (events, reader) = read("reasoning_beside.sse")

        assertEquals("oh. you're back", events.text())
        assertFalse(events.text().contains("Keep it short"))
        // A usage block without cache details: the cached count is not known, not zero.
        assertEquals(Event.Usage(1200, 30, null), events.filterIsInstance<Event.Usage>().single())
        assertTrue(reader.ended)
    }

    @Test
    fun `reasoning written inline comes out as text, and is recognised mid-stream where the reply is checked and where her voice reads it`() {
        val (events, _) = read("reasoning_inline.sse")
        val pieces = events.filterIsInstance<Event.Text>().map { it.text }
        assertEquals("<think>he is back</think>mm. what now", pieces.joinToString(""))

        // The check every live reply goes through swallows the block, its split tags included.
        val filter = LiveReplyFilter(persona = true)
        val handedOn = pieces.joinToString("") { filter.take(it)!! } + filter.finish()!!
        assertEquals("mm. what now", handedOn)

        // Her voice, given the raw pieces as they stream, says nothing early once a tag shows.
        val said = mutableListOf<String>()
        val voice = PersonaLiveSpeech { said += it }
        var streamed = ""
        for (piece in pieces) {
            streamed += piece
            voice.onStreamed(streamed)
        }
        assertEquals(emptyList<String>(), said)
    }

    @Test
    fun `an error in the middle of the reply is an error, after the pieces that came before it`() {
        val (events, reader) = read("error_mid.sse")

        assertEquals(listOf(Event.Text("so i was "), Event.Text("thinking"), Event.Error), events)
        // No reason and no end marker: the reply never said it was over.
        assertFalse(reader.ended)
        // Named an error by its event, with any data, it is one too.
        assertEquals(listOf(Event.Error), readText("event: error\ndata: {\"message\":\"overloaded\"}\n\n").first)
        assertEquals(listOf(Event.Error), readText("event: error\ndata: overloaded\n\n").first)
    }

    @Test
    fun `a refusal at the start is a refusal and never text`() {
        val (events, reader) = read("refusal_start.sse")

        assertEquals("", events.text())
        assertEquals(
            listOf(Event.Refusal("I'm sorry, "), Event.Refusal("but I can't help with that.")),
            events.filterIsInstance<Event.Refusal>()
        )
        assertEquals(Event.Finish("stop"), events.filterIsInstance<Event.Finish>().single())
        assertTrue(reader.ended)
    }

    @Test
    fun `a stop by the host's filter is said as its reason`() {
        val (events, reader) = read("filtered.sse")

        assertEquals(listOf(Event.Finish("content_filter"), Event.Done), events)
        assertTrue(reader.ended)
    }

    @Test
    fun `a stream that stops without a reason or the end marker has not ended`() {
        val (events, reader) = read("broken_off.sse")

        assertEquals("wait, let me ", events.text())
        assertFalse(reader.ended)
        // A reason alone says the reply was over, even with the end marker lost.
        val (_, reasoned) = readText(fixture("broken_off.sse") + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n")
        assertTrue(reasoned.ended)
    }

    @Test
    fun `comments, event names, CRLF, an event over two lines and events with no blank line between them are read`() {
        val (events, reader) = read("keepalive.sse")

        assertEquals("mm, yes i heard", events.text())
        assertEquals(Event.Finish("length"), events.filterIsInstance<Event.Finish>().single())
        assertTrue(reader.ended)
    }

    @Test
    fun `a server that ignored the stream and answered in one piece is read whole at the end`() {
        val (events, reader) = read("whole_answer.json")

        assertEquals(
            listOf(Event.Text("in one piece"), Event.Finish("stop"), Event.Usage(10, 3, 0)),
            events
        )
        assertTrue(reader.ended)
        // One that is an error is an error.
        assertEquals(listOf(Event.Error), readText("""{"error":{"message":"no such model"}}""").first)
        // And one that is not JSON at all says nothing and has not ended.
        val (nothing, notEnded) = readText("<html>bad gateway</html>")
        assertEquals(emptyList<Event>(), nothing)
        assertFalse(notEnded.ended)
    }

    @Test
    fun `nothing that is not the model's own text comes out of an event`() {
        // Odd shapes: a counted reason too long to be a word, negative counts, a blank refusal,
        // a keep-alive data line, content that is not a string.
        val body = listOf(
            """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"${"x".repeat(40)}"}]}""",
            "",
            """data: {"choices":[{"delta":{"refusal":"   "}}]}""",
            "",
            """data: {"choices":[{"delta":{"content":["parts"]}}]}""",
            "",
            "data: ",
            "",
            """data: {"choices":[],"usage":{"prompt_tokens":-3,"completion_tokens":"many"}}""",
            ""
        ).joinToString("\n")
        val (events, reader) = readText(body)

        assertEquals(listOf(Event.Text("ok"), Event.Refusal("   "), Event.Usage(null, null, null)), events)
        assertFalse(reader.ended)
    }
}
