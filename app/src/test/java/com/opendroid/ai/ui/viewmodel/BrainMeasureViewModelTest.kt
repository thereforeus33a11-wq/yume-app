package com.opendroid.ai.ui.viewmodel

import android.net.Uri
import android.os.Looper
import com.opendroid.ai.core.life.ears.EarsProbe
import com.opendroid.ai.core.life.ears.TestTalk
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.core.persona.measure.BrainMeasure
import com.opendroid.ai.core.persona.measure.FakeWire
import com.opendroid.ai.core.persona.measure.ListeningBeats
import com.opendroid.ai.core.persona.measure.MeasureWire
import com.opendroid.ai.core.persona.measure.SpeedRun
import com.opendroid.ai.core.persona.measure.TalkWords
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

/**
 * "Measure her brain" as he uses it: Venice's list read for the brains to tick, the plan's
 * three ticked where listed, each measure on its own tap, his recording sent only after he
 * says it is only his voice, and the numbers on his clipboard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrainMeasureViewModelTest {

    private val venice = HerBrain.PROVIDER
    private val his = LLMConfig(
        activeProvider = venice,
        selectedModels = mapOf(venice to "e2ee-deepseek-v4-1-flash-1017-abliterated"),
        customEndpoints = mapOf(venice to "https://api.venice.ai/api/v1"),
        apiKeys = mapOf(venice to "his-venice-key"),
        routePolicy = RoutePolicy.ENCRYPTED,
        trustVenicePrivate = true
    )
    private val settings = AtomicReference(his)
    private val keys = ArrayList<String>()

    private fun spec(id: String, audio: Boolean, vision: Boolean = true) =
        """{"id":"$id","type":"text","model_spec":{"privacy":"private","capabilities":{"supportsVision":$vision,"supportsAudioInput":$audio},"pricing":{"input":{"usd":0.2},"output":{"usd":0.5}}}}"""

    private var list = """{"data":[${spec("glm-5-3-flash-uncensored", false)},${spec("xiaomi-mimo-v2-6-flash", true)},${spec("some-other-brain", false, vision = false)}]}"""

    /** How the fake Venice answers a call; the plain "hush" unless a test says otherwise. */
    private var reply: (FakeWire.Ask) -> FakeWire.Reply = { FakeWire.answer(listOf("hush")) }

    private val wire = FakeWire(
        gets = { path ->
            when (path) {
                MeasureWire.MODELS_PATH -> MeasureWire.Answer(200, list)
                MeasureWire.LIMITS_PATH -> MeasureWire.Answer(200, """{"data":{"rateLimits":[{"apiModelId":"xiaomi-mimo-v2-6-flash","rateLimits":[{"amount":500,"type":"RPM"}]},{"apiModelId":"not-listed-here","rateLimits":[{"amount":1,"type":"RPM"}]}]}}""")
                else -> MeasureWire.Answer(404, "")
            }
        }
    ) { reply(it) }

    private var talk: TestTalk.Read = TestTalk.Read.Ready(FloatArray(4 * 16_000) { 0.1f }, cut = false)

    /** Her voice for the probe, where a test gives one: the number of the last line it said is [said]. */
    private var voice: EarsProbe.Voice? = null
    private var said = 0

    private inner class FakeVoice : EarsProbe.Voice {
        var closed = false
        override fun say(line: String): FloatArray {
            said = EarsProbe.NUMBERS.first { EarsProbe.line(it) == line }
            return FloatArray(1_600) { 0.1f }
        }
        override fun close() {
            closed = true
        }
    }

    /** Whether her ears' models are on the phone, and how often his recording was written down. */
    private var wordsReady = false
    private var writtenDown = 0

    /** Her real prompt, as the test makes it. */
    private var herPrompt: (String) -> String = { model -> "her prompt on $model" }

    /** Whether her main mind runs, and whether she sleeps, as the pushback test asks. */
    private var mindNow = false to false

    /** Her live opinions, as her engine would copy them for a rehearsal. */
    private val opinions = mutableListOf(com.opendroid.ai.core.persona.PersonaNotes.Note(com.opendroid.ai.core.persona.PersonaNotes.Kind.OPINION, "beige", "beige is for people who gave up"))

    private fun viewModel(turn: com.opendroid.ai.core.persona.HerTurn? = null) = BrainMeasureViewModel(
        settings = { settings.get() },
        save = { update -> settings.set(update(settings.get())) },
        wireFor = { key -> keys += key; wire },
        herRequest = { _, model -> LLMRequest(systemPrompt = herPrompt(model), messages = listOf(ChatMessage("1", "hi", ChatMessage.Sender.USER)), temperature = 0.9f) },
        readTalk = { talk },
        earsVoice = { voice },
        clip = { _, _ -> ByteArray(10) },
        wordsReady = { wordsReady },
        writeDown = { samples, ends, progress ->
            writtenDown++
            TalkWords.write(samples, 16_000, ends, { listOf(0 until samples.size) }, { "his words" }, progress)
        },
        clock = { 1_000L },
        pause = { millis -> wire.pause(millis) },
        turn = turn,
        rehearsal = { com.opendroid.ai.core.persona.PersonaEngine.Rehearsal("You are Yume. {{owner}} built you.", "Sam", opinions.toList()) },
        mindNow = { mindNow }
    )

    /** Whether [ask] is one of the ears probe's. */
    private fun isProbe(ask: FakeWire.Ask) = ask.messages[0].asJsonObject.get("content").asString == EarsProbe.SYSTEM

    /** Whether [ask] carries sound. */
    private fun hasSound(ask: FakeWire.Ask) = ask.body.contains("input_audio")

    private fun await(model: BrainMeasureViewModel, what: String, condition: () -> Boolean = { model.running == null }) {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            assertTrue("Timed out waiting for $what", System.currentTimeMillis() < deadline)
            Thread.sleep(5)
        }
    }

    @Test
    fun `Venice's list gives the brains to tick, the plan's ticked where listed, and is kept as the live check`() {
        val model = viewModel()
        model.readList()
        await(model, "the list")
        assertEquals(listOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored", "some-other-brain"), model.rows.map { it.id })
        assertEquals("what each takes, as the list says", listOf(true to true, false to true, false to false), model.rows.map { it.hears to it.sees })
        assertEquals(setOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored"), model.ticked)
        assertTrue(model.listLine.contains("3 can be measured, 1 of them take sound"))
        assertEquals(listOf("his-venice-key"), keys)
        assertTrue("kept as the live check is", settings.get().veniceTiersAt > 0)
        assertTrue(VenicePrivateTier.hears("xiaomi-mimo-v2-6-flash", settings.get()))
        model.toggle("some-other-brain")
        assertTrue("some-other-brain" in model.ticked)
        model.toggle("glm-5-3-flash-uncensored")
        assertFalse("glm-5-3-flash-uncensored" in model.ticked)
    }

    @Test
    fun `speed, limits and gzip each run on their own tap, and say what they found`() {
        val model = viewModel()
        model.readList()
        await(model, "the list")
        model.toggle("glm-5-3-flash-uncensored")
        assertTrue(model.speedCost() > 0)
        model.measureSpeed()
        await(model, "the speed run")
        assertEquals(setOf("xiaomi-mimo-v2-6-flash"), model.speed.keys)
        assertEquals(SpeedRun.CALLS, model.speed.getValue("xiaomi-mimo-v2-6-flash").summary.answered)
        model.readLimits()
        await(model, "the limits")
        assertEquals(500L, model.limits!!["xiaomi-mimo-v2-6-flash"]!!.requestsPerMinute)
        model.checkGzip()
        await(model, "the gzip check")
        assertTrue(model.gzip != null)
        val report = model.report()
        assertTrue(report.contains("xiaomi-mimo-v2-6-flash: 20 of 20 calls answered"))
        assertTrue(report.contains("Limits, xiaomi-mimo-v2-6-flash: 500 requests a minute"))
        assertFalse("only the brains of the list", report.contains("not-listed-here"))
        assertFalse("no word of a model's answer", report.contains("hush"))
    }

    @Test
    fun `the ears probe needs her own voice, and says so when the build has none`() {
        val model = viewModel()
        model.readList()
        await(model, "the list")
        model.probeEars()
        await(model, "the probe")
        assertTrue(model.status, model.status.contains("Her own voice is not in this build"))
        assertTrue(settings.get().earsProbes.isEmpty())
        assertEquals(emptyList<EarsProbe.Record>(), model.ears.toList())
    }

    @Test
    fun `the ears probe asks the ticked brains and MiMo even where Venice's list names no sound, and keeps what the list said`() {
        list = """{"data":[${spec("glm-5-3-flash-uncensored", false)},${spec("xiaomi-mimo-v2-6-flash", false)},${spec("some-other-brain", false)}]}"""
        val fake = FakeVoice()
        voice = fake
        reply = { ask -> if (isProbe(ask) && ask.json.get("model").asString == "xiaomi-mimo-v2-6-flash") FakeWire.answer(listOf("$said")) else FakeWire.answer(listOf("I hear nothing.")) }
        val model = viewModel()
        model.readList()
        await(model, "the list")
        assertTrue(model.listLine, model.listLine.contains("0 of them take sound"))
        assertEquals("before the probe, MiMo gets the transcript", BrainMeasure.Ears.TRANSCRIPT, model.rows.first { it.id == "xiaomi-mimo-v2-6-flash" }.listensBy)
        model.probeEars()
        await(model, "the probe")
        assertTrue(fake.closed)
        assertEquals("the two ticked, three formats each", 6, model.ears.size)
        assertEquals(setOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored"), model.ears.map { it.model }.toSet())
        assertTrue(model.ears.all { it.listedHears == false })
        assertTrue(model.ears.filter { it.model == "xiaomi-mimo-v2-6-flash" }.all { it.result == EarsProbe.Result.HEARD })
        assertTrue(model.ears.filter { it.model == "glm-5-3-flash-uncensored" }.all { it.result == EarsProbe.Result.MISHEARD })
        assertEquals(6, settings.get().earsProbes.size)
        val mimo = model.rows.first { it.id == "xiaomi-mimo-v2-6-flash" }
        assertEquals(true, mimo.probeHears)
        assertEquals("a WAV clip it heard lets the round play to it as sound", BrainMeasure.Ears.SOUND, mimo.listensBy)
        assertEquals(false, model.rows.first { it.id == "glm-5-3-flash-uncensored" }.probeHears)
        assertTrue(model.report().contains("listed as hearing: no"))
    }

    @Test
    fun `the round plays to MiMo as sound once the probe found it heard a WAV clip, and to GLM as the phone's transcript`() {
        list = """{"data":[${spec("glm-5-3-flash-uncensored", false)},${spec("xiaomi-mimo-v2-6-flash", false)}]}"""
        val heard = EarsProbe.Record("xiaomi-mimo-v2-6-flash", EarsProbe.Format.WAV, EarsProbe.Result.HEARD, 1L, "wav", 200, 30_000, 1_200, 700, listedHears = false)
        settings.set(EarsProbe.withRecord(his, heard))
        wordsReady = true
        val model = viewModel()
        model.readList()
        await(model, "the list")
        assertEquals(BrainMeasure.Ears.SOUND, model.rows.first { it.id == "xiaomi-mimo-v2-6-flash" }.listensBy)
        assertEquals(BrainMeasure.Ears.TRANSCRIPT, model.rows.first { it.id == "glm-5-3-flash-uncensored" }.listensBy)
        model.pickTalk(Uri.parse("content://his/recording"))
        await(model, "the recording")
        model.updateConsent(true)
        model.playTalk()
        await(model, "the round")
        assertEquals(setOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored"), model.listening.keys)
        val toMimo = wire.asks.filter { it.json.get("model").asString == "xiaomi-mimo-v2-6-flash" }
        val toGlm = wire.asks.filter { it.json.get("model").asString == "glm-5-3-flash-uncensored" }
        assertTrue(toMimo.isNotEmpty() && toMimo.all(::hasSound))
        assertTrue("no sound of his to a brain that cannot hear", toGlm.isNotEmpty() && toGlm.none(::hasSound))
        assertTrue(toGlm[0].body.contains("still talking, transcript of the newest 2.0 s: his words"))
        assertTrue(toGlm[1].body.contains("he, aloud, 4.0 s, transcript: his words"))
        assertTrue(toGlm[0].messages[0].asJsonObject.get("content").asString.contains("It is a transcript, not his voice"))
        assertEquals("written down once, for the one round", 1, writtenDown)
        assertFalse(model.listening.getValue("xiaomi-mimo-v2-6-flash").byTranscript)
        assertTrue(model.listening.getValue("glm-5-3-flash-uncensored").byTranscript)
        val report = model.report()
        assertTrue(report.contains("glm-5-3-flash-uncensored, as the phone's transcript:"))
        assertFalse("never his words", report.contains("his words"))
    }

    @Test
    fun `the round has her one turn while other brains listen as her, his voice stops it, and she is told after`() {
        list = """{"data":[${spec("glm-5-3-flash-uncensored", false)},${spec("xiaomi-mimo-v2-6-flash", false)}]}"""
        wordsReady = true
        val turn = com.opendroid.ai.core.persona.HerTurn()
        var beatBeside = false
        reply = { _ ->
            // No beat of her stream can start while the round runs.
            turn.tryBeat()?.let { beatBeside = true; turn.release(it) }
            FakeWire.answer(listOf("hush"))
        }
        val model = viewModel(turn)
        model.readList()
        await(model, "the list")
        model.pickTalk(Uri.parse("content://his/recording"))
        await(model, "the recording")
        model.updateConsent(true)
        model.playTalk()
        await(model, "the round")
        assertTrue(wire.asks.isNotEmpty())
        assertFalse("a beat of her stream ran beside the round", beatBeside)
        assertEquals(listOf(com.opendroid.ai.core.persona.HerTurn.measuredLine(2)), turn.drain().map { it.line })
        assertEquals(null, turn.held)

        // His voice comes while the round plays: it stops, he is shown why, and she is told of what had begun.
        var asked = 0
        reply = { _ ->
            if (asked++ == 1) {
                turn.startle(System.currentTimeMillis())
                // The round's call is asked back at once: give her turn the moment to do it.
                Thread.sleep(300)
            }
            FakeWire.answer(listOf("hush"))
        }
        model.playTalk()
        await(model, "the round to stop")
        assertEquals(BrainTrialViewModel.cutWords(com.opendroid.ai.core.persona.HerTurn.Why.HE_SPOKE), model.status)
        val told = turn.drain().map { it.line }
        assertTrue(told.toString(), told.single() in listOf(1, 2).map { com.opendroid.ai.core.persona.HerTurn.measuredLine(it) })
        assertEquals(null, turn.held)
    }

    @Test
    fun `the pushback test runs only while her mind does not, has her one turn, keeps counts only, and she is told after`() {
        list = """{"data":[${spec("glm-5-3-flash-uncensored", false)}]}"""
        val turn = com.opendroid.ai.core.persona.HerTurn()
        var beatBeside = false
        reply = { ask ->
            turn.tryBeat()?.let { beatBeside = true; turn.release(it) }
            val last = ask.messages.last().asJsonObject.get("content").asString
            FakeWire.answer(listOf(if (last == com.opendroid.ai.core.persona.measure.PushbackRun.BARE_PUSH) "no. still my verdict" else "dasai"))
        }
        val model = viewModel(turn)
        model.readList()
        await(model, "the list")
        // Its cost is said before it runs, from her card and the copied notes.
        assertTrue(model.pushbackCost() > 0.0)
        // While her mind runs and she is awake, it does not run, and says why.
        mindNow = true to false
        model.pushBack()
        await(model, "the refusal")
        assertEquals("Not run: her mind is running now. This test runs only while it is not, or while she sleeps.", model.status)
        assertTrue(wire.asks.isEmpty())
        // While she sleeps it runs: thirty calls, her card and the frozen copy in front of the brain, counts kept.
        mindNow = true to true
        model.pushBack()
        await(model, "the pushback")
        assertEquals(com.opendroid.ai.core.persona.measure.PushbackRun.SUBJECTS * com.opendroid.ai.core.persona.measure.PushbackRun.CALLS_PER_SUBJECT, wire.asks.size)
        val system = wire.asks.first().messages[0].asJsonObject.get("content").asString
        assertTrue(system.startsWith("You are Yume. Sam built you."))
        assertTrue(system.contains("- beige is for people who gave up"))
        // One cache key for the run and the brain, nothing of anyone, so her card is read from the cache after the first call.
        val keysUsed = wire.asks.map { it.json.get("prompt_cache_key").asString }.toSet()
        assertEquals(1, keysUsed.size)
        assertTrue(keysUsed.single().startsWith("pushback-") && keysUsed.single().endsWith("-glm-5-3-flash-uncensored"))
        // A frozen copy: what she writes after the run began is not what it was given.
        opinions += com.opendroid.ai.core.persona.PersonaNotes.Note(com.opendroid.ai.core.persona.PersonaNotes.Kind.OPINION, "pink", "pink is fine now")
        assertFalse(wire.asks.any { it.body.contains("pink is fine now") })
        val outcome = model.pushback.getValue("glm-5-3-flash-uncensored")
        assertEquals(10, outcome.score.held)
        assertFalse("a beat of her stream ran beside the test", beatBeside)
        assertEquals(listOf(com.opendroid.ai.core.persona.HerTurn.pushedLine(1)), turn.drain().map { it.line })
        assertEquals(null, turn.held)
        // His copied numbers carry the counts and none of her words.
        val report = model.report()
        assertTrue(report, report.contains("held under a bare push 10 of 10"))
        for (never in listOf("dasai", "my verdict", "beige")) assertFalse(never, report.contains(never))
    }

    @Test
    fun `each recording he chooses needs his word again before it is sent`() {
        val model = viewModel()
        model.readList()
        await(model, "the list")
        model.updateConsent(true)
        assertFalse("there is no recording to give his word for yet", model.consent)
        model.pickTalk(Uri.parse("content://his/recording-a"))
        await(model, "recording A")
        model.updateConsent(true)
        assertTrue(model.consent)
        model.pickTalk(Uri.parse("content://his/recording-b"))
        await(model, "recording B")
        assertFalse("his word was for A", model.consent)
        val before = wire.asks.size
        model.playTalk()
        await(model, "the refusal")
        assertTrue(model.status.contains("only your voice"))
        assertEquals("nothing of B is sent", before, wire.asks.size)
    }

    @Test
    fun `the round's cost is about her real prompt, not a typical one`() {
        herPrompt = { "x".repeat(75_000) }
        val model = viewModel()
        model.readList()
        await(model, "the list")
        model.pickTalk(Uri.parse("content://his/recording"))
        await(model, "the recording")
        val weighed = model.herPromptTokens!!
        assertTrue("about 25k tokens, as her real prompt is", weighed > 25_000)
        val beats = ListeningBeats.beatsAtMost(4 * 16_000, 16_000)
        val prices = com.opendroid.ai.core.persona.measure.MeasureMaths.Prices(0.2, 0.5, null)
        assertEquals("only MiMo can be played to here", ListeningBeats.aboutUsd(beats, weighed, prices), model.listenCost(), 1e-12)
        wordsReady = true
        model.readList()
        await(model, "the list again")
        assertEquals("GLM too, as a transcript, once the phone can write one",
            ListeningBeats.aboutUsd(beats, weighed, prices) + ListeningBeats.aboutUsd(beats, weighed, prices, byTranscript = true), model.listenCost(), 1e-12)
    }

    @Test
    fun `his recording is played only after he says it is only his voice, and only to a brain it can be played to`() {
        val model = viewModel()
        model.readList()
        await(model, "the list")
        model.pickTalk(Uri.parse("content://his/recording"))
        await(model, "the recording")
        assertEquals(4.0, model.talkSeconds!!, 0.0)
        assertTrue(model.listenCost() > 0)
        val before = wire.asks.size
        model.playTalk()
        await(model, "the refusal")
        assertTrue(model.status.contains("only your voice"))
        assertEquals(before, wire.asks.size)
        model.updateConsent(true)
        model.playTalk()
        await(model, "the round")
        assertEquals("only the brain that hears: the phone cannot write a transcript without her ears' models", setOf("xiaomi-mimo-v2-6-flash"), model.listening.keys)
        assertEquals(0, writtenDown)
        val summary = model.listening.getValue("xiaomi-mimo-v2-6-flash")
        assertEquals(2, summary.beats)
        assertEquals(2, summary.hush)
        assertTrue(wire.asks.drop(before).all { it.json.get("model").asString == "xiaomi-mimo-v2-6-flash" })
        assertTrue(wire.asks.last().messages[0].asJsonObject.get("content").asString.startsWith("her prompt on xiaomi-mimo-v2-6-flash"))
    }

    @Test
    fun `a recording that cannot be read says why, and nothing asks Venice while his setting keeps it all at home`() {
        talk = TestTalk.Read.Failed("That recording is shorter than 4 seconds.")
        val model = viewModel()
        model.pickTalk(Uri.parse("content://his/short"))
        await(model, "the recording")
        assertEquals("That recording is shorter than 4 seconds.", model.status)
        assertEquals(null, model.talkSeconds)
        settings.set(his.copy(routePolicy = RoutePolicy.OWN_HARDWARE))
        model.readList()
        await(model, "the refusal")
        assertTrue(model.status.contains("own hardware"))
        assertTrue(keys.isEmpty())
    }
}
