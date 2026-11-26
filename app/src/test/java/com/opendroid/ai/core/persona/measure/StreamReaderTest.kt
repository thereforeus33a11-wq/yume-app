package com.opendroid.ai.core.persona.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A streamed answer read as it comes: its times, its counts and its cache hits. */
class StreamReaderTest {

    private fun ms(v: Long) = v * 1_000_000

    @Test
    fun `the first token, the first word, the last token and the end are timed from the send`() {
        val r = StreamReader()
        val start = ms(1_000)
        r.line(": keep-alive", start + ms(50))
        r.line("""data: {"choices":[{"delta":{"role":"assistant"}}]}""", start + ms(300))
        r.line("""data: {"choices":[{"delta":{"reasoning_content":"hmm"}}]}""", start + ms(400))
        r.line("", start + ms(400))
        r.line("""data: {"choices":[{"delta":{"content":"hu"}}]}""", start + ms(700))
        r.line("""data: {"choices":[{"delta":{"content":"sh"}}]}""", start + ms(720))
        r.line("""data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""", start + ms(721))
        r.line("""data: {"choices":[],"usage":{"prompt_tokens":25012,"completion_tokens":3,"prompt_tokens_details":{"cached_tokens":24576},"completion_tokens_details":{"reasoning_tokens":1}}}""", start + ms(730))
        r.line("data: [DONE]", start + ms(731))
        val rec = r.record(start, start + ms(740))
        assertEquals("hush", rec.content)
        assertEquals(400L, rec.firstTokenMillis)
        assertEquals(700L, rec.firstContentMillis)
        assertEquals(720L, rec.lastTokenMillis)
        assertEquals(740L, rec.endMillis)
        assertEquals(2, rec.pieces)
        assertEquals(1, rec.thinkingPieces)
        assertEquals(25_012, rec.promptTokens)
        assertEquals(3, rec.completionTokens)
        assertEquals(24_576, rec.cachedTokens)
        assertEquals(1, rec.reasoningTokens)
        assertEquals("stop", rec.finishReason)
        assertTrue(rec.done)
        assertNull(rec.error)
    }

    @Test
    fun `cached tokens counted at the top of usage are read too, and a stream with no usage says none`() {
        val r = StreamReader()
        r.line("""data: {"choices":[{"delta":{"content":"a"}}],"usage":{"prompt_tokens":10,"completion_tokens":1,"cached_tokens":8}}""", 5)
        assertEquals(8, r.record(0, 10).cachedTokens)
        val none = StreamReader()
        none.line("""data: {"choices":[{"delta":{"content":"a"}}]}""", 5)
        val rec = none.record(0, 10)
        assertNull(rec.promptTokens)
        assertNull(rec.cachedTokens)
        assertFalse(rec.done)
    }

    @Test
    fun `an error in the stream is kept by its kind only, and lines that are not data are passed over`() {
        val r = StreamReader()
        r.line("event: message", 1)
        r.line("data: not json", 2)
        r.line("""data: {"error":{"type":"rate_limit_exceeded","message":"he said something private"}}""", 3)
        val rec = r.record(0, 4)
        assertEquals("rate_limit_exceeded", rec.error)
        assertEquals("", rec.content)
        val odd = StreamReader()
        odd.line("""data: {"error":{"type":"a kind with words: \"quoted\" and more"}}""", 1)
        assertEquals("akindwithwordsquotedandmore", odd.record(0, 2).error)
    }
}
