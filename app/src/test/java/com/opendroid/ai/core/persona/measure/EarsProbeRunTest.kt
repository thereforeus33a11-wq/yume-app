package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.life.ears.EarsProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

/** The ears probe as it runs: one clip a format, to every brain that hears, judged and let go. */
class EarsProbeRunTest {

    /** The number in the clip, as the fake voice was asked to say it. */
    private var said = 0

    private val voices = ArrayList<FloatArray>()
    private val clips = ArrayList<ByteArray>()

    private val voice: suspend (String) -> FloatArray? = { line ->
        said = EarsProbe.NUMBERS.first { EarsProbe.line(it) == line }
        FloatArray(1600) { 0.1f }.also { voices += it }
    }

    private val clip: suspend (FloatArray, EarsProbe.Format) -> ByteArray? = { _, format -> ByteArray(100) { format.ordinal.toByte() }.also { clips += it } }

    private fun audioOf(ask: FakeWire.Ask) = ask.messages[1].asJsonObject.getAsJsonArray("content")[1].asJsonObject.getAsJsonObject("input_audio")

    @Test
    fun `every brain gets each format's clip, and hears when it names the number`() = runBlocking {
        val wire = FakeWire { ask ->
            val format = audioOf(ask).get("format").asString
            when {
                ask.json.get("model").asString == "deaf-one" -> FakeWire.answer(listOf("I hear nothing."))
                format == "ogg" -> FakeWire.Reply(400, errorBody = """{"error":"Unsupported audio format ogg"}""")
                else -> FakeWire.answer(listOf("$said"))
            }
        }
        val records = ArrayList<EarsProbe.Record>()
        EarsProbeRun(wire, voice, clip, Random(5), clock = { 77L }).run(listOf("xiaomi-mimo-v2-6-flash", "deaf-one"), { null }, null, { it == "deaf-one" }) { records += it }
        assertEquals(6, records.size)
        val mimo = records.filter { it.model == "xiaomi-mimo-v2-6-flash" }
        assertEquals(listOf(EarsProbe.Result.HEARD, EarsProbe.Result.HEARD, EarsProbe.Result.HEARD), mimo.map { it.result })
        assertEquals("ogg turned down, opus heard", "opus", mimo.first { it.format == EarsProbe.Format.OGG_OPUS }.formatName)
        assertTrue(records.filter { it.model == "deaf-one" }.all { it.result == EarsProbe.Result.MISHEARD })
        assertTrue(records.all { it.clipBytes == 100 && it.atMillis == 77L && it.clipMillis == 100L })
        assertTrue("each finding says whether the list named it as hearing", records.all { it.listedHears == (it.model == "deaf-one") })
        assertTrue("the tokens Venice counted for the clip", records.filter { it.result == EarsProbe.Result.HEARD }.all { it.promptTokens == 25_000 })
        // The clip went as base64 of what was made, with the probe's one question and system line.
        val first = wire.asks.first()
        assertEquals(EarsProbe.SYSTEM, first.messages[0].asJsonObject.get("content").asString)
        assertEquals(EarsProbe.QUESTION, first.messages[1].asJsonObject.getAsJsonArray("content")[0].asJsonObject.get("text").asString)
        assertEquals(100, Base64.getDecoder().decode(audioOf(first).get("data").asString).size)
        assertEquals(EarsProbe.MAX_TOKENS, first.json.get("max_tokens").asInt)
        // Nothing of a clip is left in memory: its samples and its bytes are zeroed.
        assertEquals(3, voices.size)
        assertTrue(voices.all { v -> v.all { it == 0f } })
        assertTrue(clips.all { c -> c.all { it.toInt() == 0 } })
    }

    @Test
    fun `a brain that turns down her thinking switches is asked again without them, and judged on that answer`() = runBlocking {
        val wire = FakeWire { ask ->
            if (ask.json.has("reasoning_effort")) {
                FakeWire.Reply(400, errorBody = """{"error":"Unsupported value: 'reasoning_effort' does not support 'none' with this model"}""")
            } else {
                FakeWire.answer(listOf("$said"))
            }
        }
        val records = EarsProbeRun(wire, voice, clip, Random(7), { 1L })
            .run(listOf("xiaomi-mimo-v2-6-flash"), { """{"reasoning_effort":"none"}""" }, null) { }
        assertEquals(listOf(EarsProbe.Result.HEARD, EarsProbe.Result.HEARD, EarsProbe.Result.HEARD), records.map { it.result })
        assertEquals("ogg heard at once, never opus", "ogg", records.last().formatName)
        // Once it answered without the switches, the next formats go without them first.
        assertEquals(listOf(true, false, false, false), wire.asks.map { it.json.has("reasoning_effort") })
    }

    @Test
    fun `a clip turned down for its sound is asked once more without the switches, and only then called turned down`() = runBlocking {
        val wire = FakeWire { FakeWire.Reply(400, errorBody = """{"error":"input_audio is not supported for this model"}""") }
        val records = EarsProbeRun(wire, voice, clip, Random(8), { 1L })
            .run(listOf("glm-5-3-flash-uncensored"), { """{"reasoning_effort":"low"}""" }, null) { }
        assertTrue(records.all { it.result == EarsProbe.Result.REFUSED })
        assertEquals("both Ogg names tried", "opus", records.last().formatName)
        // Each name asked with the switches, then once without: WAV, FLAC, ogg, opus.
        assertEquals(listOf(true, false, true, false, true, false, true, false), wire.asks.map { it.json.has("reasoning_effort") })
    }

    @Test
    fun `without her voice or an encoder there is no clip, and nothing is sent`() = runBlocking {
        val wire = FakeWire { error("nothing should be sent") }
        val none = EarsProbeRun(wire, { null }, clip, Random(1), { 1L }).run(listOf("a-b"), { null }, null) { }
        assertTrue(none.all { it.result == EarsProbe.Result.NO_CLIP })
        val noOgg = EarsProbeRun(FakeWire { FakeWire.answer(listOf("$said")) }, voice, { s, f -> if (f == EarsProbe.Format.OGG_OPUS) null else clip(s, f) }, Random(2), { 1L })
            .run(listOf("a-b"), { null }, null) { }
        assertEquals(EarsProbe.Result.NO_CLIP, noOgg.first { it.format == EarsProbe.Format.OGG_OPUS }.result)
        assertEquals(0, wire.asks.size)
    }
}
