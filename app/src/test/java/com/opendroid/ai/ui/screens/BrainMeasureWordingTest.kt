package com.opendroid.ai.ui.screens

import com.opendroid.ai.core.life.ears.EarsProbe
import com.opendroid.ai.core.persona.measure.BrainMeasure
import com.opendroid.ai.core.persona.measure.ListeningBeats
import com.opendroid.ai.core.persona.measure.MeasureMaths
import com.opendroid.ai.core.persona.measure.SpeedRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What "Measure her brain" says, held against what the code does. */
class BrainMeasureWordingTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `the screen says it shows numbers only, on his tap and key, on each brain's own route`() {
        assertTrue(BRAIN_MEASURE_HINT.startsWith("Numbers only"))
        assertTrue(BRAIN_MEASURE_HINT.contains("on your Venice key, through the route the model would take as her brain, one measure at a time"))
        val measure = source("core/persona/measure/BrainMeasure.kt")
        assertTrue(measure.contains("return BrainChoice.whyNot(config, model)"))
        val viewModel = source("ui/viewmodel/BrainMeasureViewModel.kt")
        assertTrue(viewModel.contains("if (running != null) return"))
        assertTrue(BRAIN_MEASURE_HINT.contains("except what the ears probe found, which is kept as numbers"))
        assertTrue(viewModel.contains("save { EarsProbe.withRecord(it, record) }"))
        assertEquals("the ears probe is the one measure that is kept", 1, Regex("""EarsProbe\.withRecord""").findAll(viewModel).count())
    }

    @Test
    fun `the list hint says where the brains come from and why an encrypted one is not measured`() {
        assertTrue(BRAIN_MEASURE_LIST_HINT.contains("Venice's own list, read now"))
        assertTrue(source("ui/viewmodel/BrainMeasureViewModel.kt").contains("wire.get(MeasureWire.MODELS_PATH)"))
        assertTrue(BRAIN_MEASURE_LIST_HINT.contains("Encrypted brains are not measured here: that route is not streamed yet."))
    }

    @Test
    fun `the speed hint gives the measure's own numbers`() {
        assertTrue(BRAIN_MEASURE_SPEED_HINT.startsWith("${SpeedRun.CALLS} calls"))
        assertEquals(20, SpeedRun.CALLS)
        assertEquals(25_000, SpeedRun.PREFIX_TOKENS)
        assertTrue(BRAIN_MEASURE_SPEED_HINT.contains("about 25,000 tokens in, at most ${SpeedRun.MAX_TOKENS} out"))
        assertEquals(60, SpeedRun.MAX_TOKENS)
        assertTrue(BRAIN_MEASURE_SPEED_HINT.contains("no closer than every 2 s"))
        assertEquals(2_000L, MeasureMaths.BEAT_MILLIS)
        assertTrue(BRAIN_MEASURE_SPEED_HINT.contains("holds nothing of yours or hers"))
    }

    @Test
    fun `the ears and listening hints say what goes, what is kept, and whose voice it may be`() {
        assertTrue(BRAIN_MEASURE_EARS_HINT.contains("as WAV, FLAC and Ogg Opus"))
        assertEquals(listOf("WAV", "FLAC", "Ogg Opus"), EarsProbe.Format.entries.map { it.label })
        assertTrue(BRAIN_MEASURE_EARS_HINT.contains("the clip and the answer are not"))
        assertTrue(BRAIN_MEASURE_LISTEN_HINT.contains("to each ticked brain, as 2-second stretches"))
        assertEquals(2.0, ListeningBeats.CHUNK_SECONDS, 0.0)
        assertTrue(BRAIN_MEASURE_LISTEN_HINT.contains("Only your voice may be in it: no one else, and never a child."))
        assertTrue(BRAIN_MEASURE_LISTEN_HINT.contains("no microphone is opened"))
        assertTrue(BRAIN_MEASURE_CONSENT.startsWith("Only my voice is in this recording"))
        val viewModel = source("ui/viewmodel/BrainMeasureViewModel.kt")
        val play = viewModel.substringAfter("fun playTalk()").substringBefore("    /** Every number on the screen")
        assertTrue(play.indexOf("!consent ->") in 0 until play.indexOf("venice()"))
        assertTrue(play.contains("BrainMeasure.whyNotListen(config, it.id, ready) == null"))
    }

    @Test
    fun `the ears probe asks whatever the list says of a brain's ears, and says it keeps what the list said`() {
        assertTrue(BRAIN_MEASURE_EARS_HINT.contains("each ticked brain, and each one Venice or this build lists as taking sound, is asked"))
        assertTrue(BRAIN_MEASURE_EARS_HINT.contains("whatever Venice's list says of its ears"))
        assertTrue(BRAIN_MEASURE_EARS_HINT.contains("whether the list said it hears"))
        val viewModel = source("ui/viewmodel/BrainMeasureViewModel.kt")
        val probe = viewModel.substringAfter("fun probeEars()").substringBefore("    /** His recording, chosen")
        assertTrue(probe.contains("MeasureModels.earsProbeTargets(MeasureModels.measurable(listed), ticked)"))
        assertTrue(probe.contains("{ id -> listed.firstOrNull { it.id == id }?.hears }"))
    }

    @Test
    fun `a brain that cannot hear gets the phone's transcript, and the screen says how each one listens`() {
        assertTrue(BRAIN_MEASURE_LISTEN_HINT.contains("as sound to a brain that hears (Venice lists it so, or the ears probe found it heard a WAV clip"))
        assertTrue(BRAIN_MEASURE_LISTEN_HINT.contains("otherwise as a transcript that the phone writes with her ears' own models, which she is told it is"))
        assertTrue(ListeningBeats.TRANSCRIPT_RULES.contains("It is a transcript, not his voice"))
        assertTrue(BRAIN_MEASURE_LISTEN_HINT.contains("It and its transcript are kept in memory, never written anywhere"))
        assertTrue(BRAIN_MEASURE_CONSENT.contains("it, or the phone's transcript of it, may be sent"))
        assertEquals("Her ears", BrainMeasure.EARS_SETTINGS)
        assertEquals(EARS_TITLE, BrainMeasure.EARS_SETTINGS)
        assertEquals("listens to your recording as sound", brainListens(BrainMeasure.Ears.SOUND))
        assertEquals("gets your recording as the phone's transcript", brainListens(BrainMeasure.Ears.TRANSCRIPT))
    }

    @Test
    fun `a row says what the list says the brain takes, never more`() {
        assertEquals("text only", brainTakes(hears = false, sees = false))
        assertEquals("text and pictures", brainTakes(hears = false, sees = true))
        assertEquals("takes sound", brainTakes(hears = true, sees = false))
        assertEquals("takes sound and pictures", brainTakes(hears = true, sees = true))
        assertTrue(source("ui/screens/BrainMeasureScreen.kt").contains("brainTakes(row.hears, row.sees)"))
    }

    @Test
    fun `his word is for the recording chosen, and the round's cost is an estimate on her real prompt`() {
        val viewModel = source("ui/viewmodel/BrainMeasureViewModel.kt")
        val forget = viewModel.substringAfter("private fun forgetTalk()").substringBefore("    /** Weighs her side")
        assertTrue(forget.contains("consent = false"))
        assertTrue(viewModel.substringAfter("fun pickTalk(uri: Uri)").substringBefore("launchTask(Task.TALK)").contains("forgetTalk()"))
        assertTrue(listenCostLine(0.1234, 25_400).startsWith("About 12.34¢ on your key, if nothing is read from the cache: her prompt is about 25,400 tokens now"))
        assertEquals("About 0.50¢ on your key, if nothing is read from the cache.", listenCostLine(0.005, null))
        assertFalse(source("ui/screens/BrainMeasureScreen.kt").contains("At most \${MeasureMaths.cents(viewModel.listenCost())}"))
    }

    @Test
    fun `Try her brain opens it, and the route leads to it`() {
        val trial = source("ui/screens/BrainTrialScreen.kt")
        assertTrue(trial.contains("OutlinedButton(onClick = onMeasure, enabled = !viewModel.running) { Text(BRAIN_MEASURE_OPEN) }"))
        assertTrue(BRAIN_TRIAL_MEASURE_HINT.contains("in numbers only"))
        val navigation = source("ui/Navigation.kt")
        assertTrue(navigation.contains("composable(OpenDroidRoutes.BRAIN_MEASURE)"))
        assertTrue(navigation.contains("onMeasure = { navController.navigate(OpenDroidRoutes.BRAIN_MEASURE) }"))
        assertTrue(navigation.contains("onNavigateBack = { navController.leave(OpenDroidRoutes.BRAIN_MEASURE) }"))
        // His tap only: nothing else in the app starts a measure.
        val starts = File("src/main/java/com/opendroid/ai").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.path.replace('\\', '/').contains("core/persona/measure/") && Regex("""SpeedRun\(|ListeningRound\(|EarsProbeRun\(|GzipCheck\.check\(""").containsMatchIn(it.readText()) }
            .map { it.relativeTo(File("src/main/java/com/opendroid/ai")).path.replace('\\', '/') }
            .toSet()
        assertEquals(setOf("ui/viewmodel/BrainMeasureViewModel.kt"), starts)
    }

    @Test
    fun `the screen shows numbers, never a word she or a model wrote`() {
        val screen = source("ui/screens/BrainMeasureScreen.kt")
        val readsText = Regex("""(?<!android)\.content\b|\.record\b""")
        assertFalse(readsText.containsMatchIn(screen))
        val viewModel = source("ui/viewmodel/BrainMeasureViewModel.kt")
        assertFalse(readsText.containsMatchIn(viewModel))
        assertFalse("no file name of his is shown", viewModel.contains("DISPLAY_NAME") || viewModel.contains("lastPathSegment"))
    }
}
