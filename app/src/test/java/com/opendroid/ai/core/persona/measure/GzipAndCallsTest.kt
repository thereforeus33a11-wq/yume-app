package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.persona.BrainModels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a measure's call is built and read, and the check of gzip bodies (D48). */
class GzipAndCallsTest {

    private val mimo = "xiaomi-mimo-v2-6-flash"

    @Test
    fun `a call's body is built the way her replies' are, streamed, with the room the measure sets`() {
        val messages = listOf(MeasureCalls.message("system", "s"), MeasureCalls.message("user", "u"))
        val body = com.google.gson.JsonParser.parseString(
            MeasureCalls.body(mimo, messages, 60, 0.8f, BrainModels.replyOptions(mimo), """{"temperature":2,"max_tokens":9000,"top_p":0.9}""", "key-1").decodeToString()
        ).asJsonObject
        assertEquals(60, body.get("max_tokens").asInt)
        assertEquals("his provider options cannot change the measure's sampling", 0.8, body.get("temperature").asDouble, 1e-6)
        assertEquals(0.9, body.get("top_p").asDouble, 1e-6)
        assertEquals("none", body.get("reasoning_effort").asString)
        assertEquals("key-1", body.get("prompt_cache_key").asString)
        assertTrue(body.get("stream").asBoolean)
        assertFalse(body.has("max_completion_tokens"))
        val plain = com.google.gson.JsonParser.parseString(MeasureCalls.body(mimo, messages, 5, 0f, null, null, null).decodeToString()).asJsonObject
        assertTrue("no options of hers: thinking asked off all the same", plain.getAsJsonObject("venice_parameters").get("disable_thinking").asBoolean)
        assertFalse(plain.has("prompt_cache_key"))
        val bare = com.google.gson.JsonParser.parseString(MeasureCalls.body(mimo, messages, 5, 0f, BrainModels.replyOptions(mimo), null, null, thinkingSwitches = false).decodeToString()).asJsonObject
        assertFalse(bare.has("reasoning_effort"))
        assertFalse(bare.getAsJsonObject("venice_parameters").has("disable_thinking"))
        assertFalse(bare.getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        val audio = MeasureCalls.withAudio("q", "QUJD", "flac")
        assertEquals("""{"role":"user","content":[{"type":"text","text":"q"},{"type":"input_audio","input_audio":{"data":"QUJD","format":"flac"}}]}""", com.google.gson.Gson().toJson(audio))
    }

    @Test
    fun `a sent call reads into numbers, and a failure is said by its status`() = runBlocking {
        val wire = FakeWire { FakeWire.answer(listOf("a", "b", "c"), firstMillis = 300, everyMillis = 50, prompt = 100, cached = 64, completion = 3) }
        val sent = MeasureCalls.send(wire, MeasureCalls.body(mimo, emptyList(), 5, 0f, null, null, null))
        assertTrue(sent.call.ok)
        assertEquals(300L, sent.call.firstTokenMillis)
        assertEquals(400L, sent.call.lastTokenMillis)
        assertEquals(410L, sent.call.roundTripMillis)
        assertEquals(1L, sent.call.uploadMillis)
        assertEquals(64, sent.call.cachedTokens)
        assertEquals("abc", sent.record!!.content)
        for ((code, words) in listOf(0 to "no connection", 401 to "did not take the key", 402 to "balance", 429 to "too many requests", 404 to "does not offer", 422 to "would not take the request", 503 to "failed to answer")) {
            val failed = MeasureCalls.send(FakeWire { FakeWire.Reply(code, failure = if (code == 0) "SocketTimeoutException" else null) }, "{}".toByteArray())
            assertFalse(failed.call.ok)
            assertTrue(MeasureCalls.failureWords(failed), MeasureCalls.failureWords(failed).contains(words))
        }
        assertTrue(MeasureCalls.stopsTheRun(429) && MeasureCalls.stopsTheRun(401) && !MeasureCalls.stopsTheRun(500))
        val brokeOff = MeasureCalls.send(FakeWire { FakeWire.Reply(200, listOf(10L to """data: {"error":{"type":"overloaded"}}""")) }, "{}".toByteArray())
        assertFalse(brokeOff.call.ok)
        assertTrue(MeasureCalls.failureWords(brokeOff).contains("overloaded"))
    }

    @Test
    fun `gzip is accepted only when the compressed call answers like the plain one`() {
        assertEquals(GzipCheck.Verdict.ACCEPTED, GzipCheck.judge(plainOk = true, gzipOk = true, gzipCode = 200))
        assertEquals(GzipCheck.Verdict.REFUSED, GzipCheck.judge(plainOk = true, gzipOk = false, gzipCode = 400))
        assertEquals(GzipCheck.Verdict.REFUSED, GzipCheck.judge(plainOk = true, gzipOk = false, gzipCode = 415))
        assertEquals(GzipCheck.Verdict.UNKNOWN, GzipCheck.judge(plainOk = true, gzipOk = false, gzipCode = 0))
        assertEquals(GzipCheck.Verdict.UNKNOWN, GzipCheck.judge(plainOk = false, gzipOk = true, gzipCode = 200))
    }

    @Test
    fun `the check sends the same tiny call plain, then compressed, and works out what a beat's body saves`() = runBlocking {
        val wire = FakeWire { ask -> if (ask.gzip) FakeWire.Reply(415) else FakeWire.answer(listOf("ok")) }
        val outcome = GzipCheck.check(wire, mimo, "run", BrainModels.replyOptions(mimo), null)
        assertEquals(GzipCheck.Verdict.REFUSED, outcome.verdict)
        assertEquals(listOf(false, true), wire.asks.map { it.gzip })
        assertEquals(wire.asks[0].body, wire.asks[1].body)
        assertTrue(wire.asks[1].sentBytes < wire.asks[1].body.length)
        assertEquals(200, outcome.plainCode)
        assertEquals(415, outcome.gzipCode)
        assertTrue("a test text of plain words compresses well: ${outcome.ratio}", outcome.ratio < 0.5)
        assertTrue(outcome.beatBytes > 80_000)
        val accepted = FakeWire { FakeWire.answer(listOf("ok")) }
        assertEquals(GzipCheck.Verdict.ACCEPTED, GzipCheck.check(accepted, mimo, "run", null, null).verdict)
    }
}
