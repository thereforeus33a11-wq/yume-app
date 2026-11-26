package com.opendroid.ai.core.persona.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D66: does her brain's service return token probabilities? A yes or a no, and nothing kept. */
class LogprobsCheckTest {

    @Test
    fun `a stream whose pieces carry token probabilities says yes, one without says no, and none are kept`() {
        val with = StreamReader()
        with.line("""data: {"choices":[{"delta":{"content":"ok"},"logprobs":{"content":[{"token":"ok","logprob":-0.01}]}}]}""", 1L)
        with.line("data: [DONE]", 2L)
        val record = with.record(0L, 3L)
        assertEquals(1, record.logprobPieces)
        assertEquals(LogprobsCheck.Verdict.YES, LogprobsCheck.judge(answered = true, pieces = record.logprobPieces, code = 200))
        val without = StreamReader()
        without.line("""data: {"choices":[{"delta":{"content":"ok"},"logprobs":null}]}""", 1L)
        assertEquals(0, without.record(0L, 2L).logprobPieces)
        assertEquals(LogprobsCheck.Verdict.NO, LogprobsCheck.judge(true, 0, 200))
        assertEquals(LogprobsCheck.Verdict.REFUSED, LogprobsCheck.judge(false, 0, 400))
        assertEquals(LogprobsCheck.Verdict.UNKNOWN, LogprobsCheck.judge(false, 0, 0))
        // The call asks for them, and carries nothing of anyone.
        val body = String(LogprobsCheck.body("m", null, null))
        assertTrue(body.contains("\"logprobs\":true"))
        assertTrue(body.contains("\"top_logprobs\":1"))
        assertTrue(MeasureReport.logprobsLine(LogprobsCheck.Outcome("m", LogprobsCheck.Verdict.YES, 200)).endsWith("none kept."))
    }
}
