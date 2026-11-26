package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.life.ears.EarsProbe
import com.opendroid.ai.core.persona.BrainChoice
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Who may be measured and with what: the route each brain would take as hers, his voice only
 * to a brain that takes sound while he trusts its tier for her, and out of every measure
 * numbers only, with nothing logged.
 */
class BrainMeasureTest {

    private val venice = HerBrain.PROVIDER
    private val his = LLMConfig(
        activeProvider = venice,
        selectedModels = mapOf(venice to "e2ee-deepseek-v4-1-flash-1017-abliterated"),
        customEndpoints = mapOf(venice to "https://api.venice.ai/api/v1"),
        apiKeys = mapOf(venice to "his-venice-key"),
        routePolicy = RoutePolicy.ENCRYPTED,
        trustVenicePrivate = true
    )
    private val mimo = "xiaomi-mimo-v2-6-flash"
    private val glm = "glm-5-3-flash-uncensored"

    @Test
    fun `a brain is measured on the route it would take as hers, and an encrypted one not yet`() {
        assertNull(BrainMeasure.whyNot(his, mimo))
        assertTrue(BrainMeasure.whyNot(his, "e2ee-deepseek-v4-1-flash-1017-abliterated")!!.contains("not streamed yet"))
        val untrusted = his.copy(trustVenicePrivate = false)
        assertEquals(BrainChoice.whyNot(untrusted, mimo), BrainMeasure.whyNot(untrusted, mimo))
        assertTrue(BrainMeasure.whyNot(untrusted, mimo)!!.contains(BrainChoice.TRUST_SWITCH))
        assertTrue(BrainMeasure.whyNot(his.copy(apiKeys = emptyMap()), mimo)!!.contains("Venice key"))
        assertTrue(BrainMeasure.whyNot(his.copy(routePolicy = RoutePolicy.OWN_HARDWARE), mimo) != null)
    }

    @Test
    fun `his voice goes as sound only to a brain that takes sound as hers, and every other gets the phone's transcript`() {
        assertEquals(BrainMeasure.Ears.SOUND, BrainMeasure.listensBy(his, mimo))
        assertNull(BrainMeasure.whyNotListen(his, mimo, wordsReady = false))
        assertNull(BrainMeasure.whyTranscript(his, mimo))
        // A brain that cannot hear is played to as well, as a transcript, where the phone can write one.
        assertEquals(BrainMeasure.Ears.TRANSCRIPT, BrainMeasure.listensBy(his, glm))
        assertNull(BrainMeasure.whyNotListen(his, glm, wordsReady = true))
        assertTrue(BrainMeasure.whyNotListen(his, glm, wordsReady = false)!!.contains("Download them under \"${BrainMeasure.EARS_SETTINGS}\""))
        assertTrue(BrainMeasure.whyTranscript(his, glm)!!.contains("does not list it as taking sound"))
        // Untrusted, his voice does not go to the Private tier as sound: his words do, as her brain would get his talk.
        val untrusted = his.copy(routePolicy = RoutePolicy.ANY, trustVenicePrivate = false)
        assertEquals(BrainMeasure.Ears.TRANSCRIPT, BrainMeasure.listensBy(untrusted, mimo))
        assertTrue(BrainMeasure.whyTranscript(untrusted, mimo)!!.contains("only while you trust that tier"))
        // Venice's live list wins over the build's copy: a model it lists without sound gets the transcript...
        val deafNow = his.copy(veniceTiers = mapOf(mimo to "private;vision;img=10"), veniceTiersAt = 1L)
        assertEquals(BrainMeasure.Ears.TRANSCRIPT, BrainMeasure.listensBy(deafNow, mimo))
        // ...until the ears probe finds it heard a WAV clip of her voice (D39), which counts while he trusts the tier.
        val wavHeard = EarsProbe.Record(mimo, EarsProbe.Format.WAV, EarsProbe.Result.HEARD, 1L, "wav", 200, 30_000, 1_200, 700, listedHears = false)
        val probed = EarsProbe.withRecord(deafNow, wavHeard)
        assertEquals(BrainMeasure.Ears.SOUND, BrainMeasure.listensBy(probed, mimo))
        assertEquals(BrainMeasure.Ears.TRANSCRIPT, BrainMeasure.listensBy(probed.copy(routePolicy = RoutePolicy.ANY, trustVenicePrivate = false), mimo))
        val flacOnly = EarsProbe.withRecord(deafNow, wavHeard.copy(format = EarsProbe.Format.FLAC, formatName = "flac"))
        assertEquals("the round sends WAV", BrainMeasure.Ears.TRANSCRIPT, BrainMeasure.listensBy(flacOnly, mimo))
        assertEquals(BrainMeasure.whyNot(his, "e2ee-deepseek-v4-1-flash-1017-abliterated"), BrainMeasure.whyNotListen(his, "e2ee-deepseek-v4-1-flash-1017-abliterated", true))
    }

    @Test
    fun `her options are the ones Use this one would set, and the provider's are his`() {
        assertEquals("""{"reasoning_effort":"none","venice_parameters":{"disable_thinking":true,"strip_thinking_response":true}}""", BrainMeasure.options(mimo))
        assertTrue(BrainMeasure.options(glm)!!.contains("\"low\""))
        assertNull(BrainMeasure.options("a-model-nobody-knows"))
        assertNull(BrainMeasure.providerOptions(his))
        assertEquals("""{"top_p":0.9}""", BrainMeasure.providerOptions(his.copy(extraBodyParams = mapOf(venice to """{"top_p":0.9}"""))))
        assertTrue(BrainMeasure.thinkingWords(glm, false).contains("cannot be turned off"))
        assertTrue(BrainMeasure.thinkingWords(mimo, true).contains("turned down"))
    }

    @Test
    fun `the report is numbers and model ids, never a word anyone wrote`() {
        val calls = List(20) { i -> MeasureMaths.Call(200, true, 500L + i, 1_500L + i, 1_800L, 90, 180_000, 25_000, if (i == 0) 0 else 24_000, 60, "length") }
        val ears = EarsProbe.Record(mimo, EarsProbe.Format.FLAC, EarsProbe.Result.HEARD, 1L, "flac", 200, 30_000, 1_200, 700, listedHears = false)
        val outcome = ListeningRound.Outcome(
            mimo,
            listOf(
                ListeningRound.Beat(0, 0, 2_000, 2_000, 0, calls[1], BeatLines.read("ready: SENTINEL-WORDS\nheard: SENTINEL-HEARD"), false),
                ListeningRound.Beat(1, 2_000, 3_200, 3_200, 0, calls[2], BeatLines.read("say: SENTINEL-SAY"), true)
            ),
            0,
            null
        )
        val text = MeasureReport.text(
            stamp = "2026-11-21 10:00",
            listed = 64, measurable = 40, hearing = 2,
            speed = listOf(MeasureReport.Speed(mimo, MeasureMaths.summarize(calls, MeasureModels.prices(mimo, null)), BrainMeasure.thinkingWords(mimo, false), null)),
            limits = mapOf(mimo to RateLimits.Limits(500, 2_000_000, 100_000)),
            headers = RateLimits.Headers(500, 480, 2_000_000, 1_900_000),
            gzip = GzipCheck.Outcome(GzipCheck.Verdict.ACCEPTED, 200, 200, 180_000, 40_000),
            ears = listOf(ears),
            listening = mapOf(mimo to ListeningSummary.of(outcome, null)),
            talkSeconds = 2.0
        )
        assertFalse(text, text.contains("SENTINEL"))
        for (part in listOf("Venice's list: 64 text models", "$mimo: 20 of 20 calls answered", "first token 0.5 s", "cached: first call 0", "19 of 19 warm calls hit",
            "500 requests a minute", "2000000 tokens a minute", "100000 requests a day", "Gzip bodies: ACCEPTED", "Ears, $mimo, FLAC as \"flac\": HEARD, HTTP 200, listed as hearing: no",
            "Listening round on a recording of 2.0 s", "$mimo, as sound: 1 of 1 beats answered", "ready 1 at 2 s", "open floor: SAY")) {
            assertTrue(part, text.contains(part))
        }
    }

    @Test
    fun `nothing in the measure logs, writes a file or keeps a word`() {
        val measure = File("src/main/java/com/opendroid/ai/core/persona/measure").listFiles()!!.filter { it.extension == "kt" }
        assertTrue(measure.size >= 12)
        for (file in measure) {
            val text = file.readText()
            for (forbidden in listOf("Log.", "FileOutputStream", "writeBytes", "writeText", "SharedPreferences", "updateConfig")) {
                assertFalse("${file.name}: $forbidden", text.contains(forbidden))
            }
        }
        // The probe's clip and his recording are only ever in memory.
        for (path in listOf("core/life/ears/EarsProbe.kt", "core/life/ears/FlacClip.kt", "core/life/ears/OggOpus.kt", "core/life/ears/OpusClip.kt", "core/life/ears/EarsProbeVoice.kt", "core/life/ears/Resample.kt")) {
            val text = File("src/main/java/com/opendroid/ai/$path").readText()
            assertFalse(path, text.contains("FileOutputStream") || text.contains("writeBytes") || text.contains("File("))
        }
    }
}
