package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.persona.BrainModels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The speed and cache measure: twenty calls the size of a listening beat, one in flight and
 * no closer than every 2 s, a window that grows append-only under one cache key, thinking off
 * as her replies ask it, and a run that stops on his key's limits.
 */
class SpeedRunTest {

    private val mimo = "xiaomi-mimo-v2-6-flash"

    @Test
    fun `twenty calls go one at a time, each the last one's messages and one more pair, under one cache key`() = runBlocking {
        val wire = FakeWire { ask -> FakeWire.answer(List(60) { "w " }, firstMillis = 400, everyMillis = 15, cached = if (ask.index == 0) 0 else 24_000) }
        val seen = ArrayList<Int>()
        val outcome = SpeedRun(wire, wire.pause).run(mimo, "run1", BrainModels.replyOptions(mimo), null) { i, _ -> seen += i }
        assertEquals(SpeedRun.CALLS, wire.asks.size)
        assertEquals((0 until SpeedRun.CALLS).toList(), seen)
        assertNull(outcome.stoppedBecause)
        assertFalse(outcome.switchesTurnedDown)
        val keys = wire.asks.map { it.json.get("prompt_cache_key").asString }.toSet()
        assertEquals(setOf("measure-run1-$mimo"), keys)
        wire.asks.zipWithNext { a, b ->
            // Append-only: every message of a call is the start of the next call's, which adds one pair.
            assertEquals(a.messages.size() + 2, b.messages.size())
            for (i in 0 until a.messages.size() - 1) assertEquals(a.messages[i], b.messages[i])
            assertEquals(a.messages.last(), b.messages[a.messages.size() - 1])
            // No closer than every 2 s, start to start.
            assertTrue(b.startMillis - a.startMillis >= MeasureMaths.BEAT_MILLIS)
        }
        for (ask in wire.asks) {
            assertEquals(mimo, ask.json.get("model").asString)
            assertEquals(SpeedRun.MAX_TOKENS, ask.json.get("max_tokens").asInt)
            assertTrue(ask.json.get("stream").asBoolean)
            assertTrue(ask.json.getAsJsonObject("stream_options").get("include_usage").asBoolean)
            assertEquals("none", ask.json.get("reasoning_effort").asString)
            assertTrue(ask.json.getAsJsonObject("venice_parameters").get("disable_thinking").asBoolean)
            assertFalse(ask.json.getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        }
        val summary = MeasureMaths.summarize(outcome.calls, MeasureModels.prices(mimo, null))
        assertEquals(0, summary.cachedFirst)
        assertEquals(SpeedRun.CALLS - 1, summary.warmCallsWithHit)
        assertEquals(400.0, summary.firstTokenMedian!!, 0.0)
    }

    @Test
    fun `a brain that turns down her thinking switches at the first call is measured without them`() = runBlocking {
        val wire = FakeWire { ask ->
            if (ask.json.has("reasoning_effort")) FakeWire.Reply(400, errorBody = """{"error":"unknown parameter reasoning_effort"}""") else FakeWire.answer(listOf("ok"))
        }
        val outcome = SpeedRun(wire, wire.pause).run("glm-5-3-flash-uncensored", "r", BrainModels.replyOptions("glm-5-3-flash-uncensored"), null) { _, _ -> }
        assertTrue(outcome.switchesTurnedDown)
        assertEquals("the refused first try is not counted", SpeedRun.CALLS, outcome.calls.size)
        assertTrue(outcome.calls.all { it.ok })
        assertEquals(SpeedRun.CALLS + 1, wire.asks.size)
        assertFalse(wire.asks.last().json.getAsJsonObject("venice_parameters").has("disable_thinking"))
    }

    @Test
    fun `a run stops on his key's limits, and after three failures in a row`() = runBlocking {
        val limited = FakeWire { ask -> if (ask.index == 3) FakeWire.Reply(429) else FakeWire.answer(listOf("ok")) }
        val outcome = SpeedRun(limited, limited.pause).run(mimo, "r", null, null) { _, _ -> }
        assertEquals(4, outcome.calls.size)
        assertTrue(outcome.stoppedBecause!!.contains("call 4"))
        assertTrue(outcome.stoppedBecause!!.contains("429"))
        val broken = FakeWire { FakeWire.Reply(500) }
        val failed = SpeedRun(broken, broken.pause).run(mimo, "r", null, null) { _, _ -> }
        assertEquals(3, failed.calls.size)
    }

    @Test
    fun `the prefix is a test text of about 25,000 tokens that names its run and holds nothing of anyone`() {
        val prefix = SpeedRun.prefix("abc123", SpeedRun.PREFIX_TOKENS)
        val tokens = SpeedRun.approxTokens(prefix)
        assertTrue("$tokens", tokens in SpeedRun.PREFIX_TOKENS..SpeedRun.PREFIX_TOKENS + 30)
        // About five characters a token, as plain English words take.
        assertTrue("${prefix.length}", prefix.length in 100_000..160_000)
        assertTrue(prefix.startsWith("Test text for a measure of speed, run abc123."))
        assertEquals("the same run gives the same text", prefix, SpeedRun.prefix("abc123", SpeedRun.PREFIX_TOKENS))
        assertFalse("another run meets no cache of this one", prefix.substring(0, 200) == SpeedRun.prefix("zzz999", SpeedRun.PREFIX_TOKENS).substring(0, 200))
        assertFalse(prefix.contains("Yume", ignoreCase = true))
        val messages = SpeedRun.messages(prefix, 2)
        assertEquals(listOf("system", "user", "assistant", "user", "assistant", "user"), messages.map { it["role"] })
        assertEquals(SpeedRun.ask(2), messages.last()["content"])
    }
}
