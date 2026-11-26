package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No turns, no pauses, no waiting (HER_PRINCIPLES): she hears while she speaks and thinks while he
 * talks, speaks over him, cuts in, drops a line of hers for a new one, and acts while talking,
 * whenever she writes it. Each test here fails if a wait comes back: a say: held for his pause, a
 * line of hers that waits behind one she dropped, her talking over him faded by the reflex as if he
 * had talked over her, a ready line of hers said twice at one pause.
 */
class HerMindFlowTest {

    /** Earbuds in with her session: her voice is in his ears, so both of them run at once (HearingMode). */
    private val earbuds = BodyFacts(
        screenOnUnlocked = true, chatInFront = true, earbudsWithSession = true, hearsOverHerVoice = true,
        body = SelfModel.Body(earbuds = SelfModel.Earbuds.BLUETOOTH)
    )

    /** A piece of his speech, as her ears hand it on while he talks. */
    private fun MindRig.piece(from: Long, words: String) =
        mind.sink.offer(HeardChunk(from, now(), words, settled = false, overHerVoice = voice.speaking.value, sinceMillis = from))

    @Test
    fun `he talks and she talks over him on earbuds - she speaks over him, cuts in, drops a line for a new one and acts while talking, and nothing of hers waits`() = runTest {
        val rig = MindRig(this, BASE, body = earbuds)
        rig.link.firstTokenMillis = 300
        var step = 0
        rig.link.answer = { request ->
            val world = request.messages.last().text
            when {
                step == 0 && world.contains("alpha") -> { step++; "say: oi. since when" }
                step == 1 && world.contains("beta") -> { step++; "cut: now | hah? no way" }
                step == 2 && world.contains("gamma") -> { step++; "say: so listen, this one goes on and on about the station and the rain and the last train home" }
                step == 3 && world.contains("delta") -> { step++; "change: no. forget it, show me\n>> turn on the flashlight" }
                step == 4 && world.contains("turn on the flashlight") -> { step++; "say: see. done" }
                else -> "hush"
            }
        }
        var flashlightAt = -1L
        rig.self.onAct = { act -> if (act is MindAct.Command) flashlightAt = rig.now() }
        rig.start()
        val heFrom = rig.now()
        rig.run {
            rig.his.value = true
            for (word in listOf("alpha", "beta", "gamma", "delta")) {
                val from = rig.now()
                delay(2_000)
                rig.piece(from, word)
            }
            // What came of her command reaches her while he still talks and her voice still plays.
            delay(1_000)
            rig.mind.sink.offer(ActResult(rig.now(), "turn on the flashlight", ok = true, summary = "a plan was made from it: it runs"))
            delay(2_000)
            rig.his.value = false
            rig.mind.sink.offer(HeardChunk(heFrom, rig.now(), "alpha beta gamma delta", settled = true, overHerVoice = false, sinceMillis = heFrom))
        }
        val heUntil = heFrom + 11_000
        advanceTimeBy(16_000)

        // Every line she wrote went out as she wrote it, in order, the dropped one as far as it got.
        val spoken = rig.voice.spoken
        assertEquals("oi. since when", spoken[0])
        assertEquals("hah? no way", spoken[1])
        assertTrue(spoken.toString(), spoken.any { it.startsWith("so listen,") })
        assertTrue(spoken.toString(), spoken.contains("no. forget it,"))
        assertTrue(spoken.toString(), spoken.contains("show me"))
        assertTrue(spoken.toString(), spoken.contains("see. done"))
        // She spoke over him: each line began while he was talking, within her brain's own time of the piece it answered.
        for (i in 0 until spoken.indexOf("see. done")) assertTrue("${spoken[i]} at ${rig.voice.spokenAt[i] - heFrom}", rig.voice.spokenAt[i] in heFrom..heUntil)
        assertTrue(rig.voice.spokenAt[0] - (heFrom + 2_000) < 1_000)
        assertTrue(rig.voice.spokenAt[1] - (heFrom + 4_000) < 1_000)
        assertEquals(1, rig.mind.counts.cutsSaid.get())
        // She dropped her long line for the new words herself: it faded at a word once, by her own change, and the new
        // words followed at once; the reflex did not fade a line she began over him.
        assertEquals(1, rig.voice.trailOffs)
        assertEquals(0, rig.mind.counts.trailOffs.get())
        val dropped = spoken.indexOfFirst { it.startsWith("so listen,") }
        assertTrue(rig.voice.results.any { it.trailedOff })
        assertTrue(spoken.indexOf("no. forget it,") > dropped)
        // She acted while talking, with his talk and her voice still going.
        assertEquals(MindAct.Command("turn on the flashlight"), rig.self.acts.single())
        assertTrue(flashlightAt in heFrom..heUntil)
        // What came of it was in front of her at once, in the beat after the one in flight, while he still talked.
        val resultBeat = rig.link.worlds().indexOfFirst { it.contains("turn on the flashlight") && it.contains("a plan was made") }
        assertTrue(resultBeat > 0)
        assertTrue(rig.link.startedAt[resultBeat] - (heFrom + 9_000) <= 1_000)
        // Nothing of hers was held, dropped for having waited, or put off for his pause.
        val told = rig.link.allWorlds()
        for (gone in listOf("was not said", "waits", "held", "your voice faded at a word: he talked over you")) assertFalse(gone, told.contains(gone))
        assertEquals(0, rig.mind.counts.readySaid.get() + rig.mind.counts.readyNotSaid.get())
        // One beat in flight, always.
        assertEquals(1, rig.link.maxInFlight)
    }

    @Test
    fun `a say while he talks goes out the moment she writes it, not at his pause`() = runTest {
        val rig = MindRig(this, BASE)
        rig.link.firstTokenMillis = 300
        rig.link.answer = { request -> if (request.messages.last().text.contains("first")) "say: mm. go on" else "hush" }
        rig.start()
        val from = rig.now()
        rig.run {
            rig.his.value = true
            delay(2_000)
            rig.piece(from, "first")
            delay(6_000)
            rig.his.value = false
        }
        advanceTimeBy(4_000)
        // He is still talking: her line is out already, over him.
        assertTrue(rig.his.value)
        assertEquals(listOf("mm. go on"), rig.voice.spoken)
        assertTrue(rig.voice.spokenAt.single() - (from + 2_000) < 1_000)
        assertTrue(rig.self.herLines.single().aloud)
    }

    @Test
    fun `change drops a line of hers that waits its turn in her voice, and the new words do not wait behind it`() = runTest {
        val rig = MindRig(this, BASE)
        rig.link.firstTokenMillis = 200
        var n = 0
        rig.link.answer = { request ->
            when {
                request.messages.last().text.contains("he typed: \"one\"") && n == 0 -> { n++; "say: first, the long one about the station and the rain and the train.\nsay: second, the one after it about the cats at the konbini door." }
                request.messages.last().text.contains("he typed: \"two\"") && n == 1 -> { n++; "change: never mind. look" }
                else -> "hush"
            }
        }
        rig.start()
        rig.mind.sink.offer(Typed(rig.now(), "one"))
        advanceTimeBy(1_500)
        assertTrue(rig.voice.spoken.isNotEmpty())
        rig.mind.sink.offer(Typed(rig.now(), "two"))
        advanceTimeBy(8_000)
        // The line being said faded at a word, the one queued behind it was never said, and her new words came next.
        assertEquals(1, rig.voice.trailOffs)
        assertFalse(rig.voice.spoken.toString(), rig.voice.spoken.any { it.contains("cats") })
        assertTrue(rig.voice.spoken.toString(), rig.voice.spoken.containsAll(listOf("never mind.", "look")))
    }

    @Test
    fun `a ready line written after he stopped is for his next pause, and one said at his pause is said once`() = runTest {
        val rig = MindRig(this, BASE)
        rig.link.firstTokenMillis = 300
        var phase = 1
        var readies = 0
        rig.link.answer = { request ->
            val listening = request.maxTokens == BeatPrompt.LISTENING_TOKENS
            when {
                // While he talks the first time, each listening beat writes a newer ready line.
                phase == 1 && listening -> "ready: reply ${++readies}"
                // In the silence after, one beat writes a ready line for later.
                phase == 1 && rig.voice.spoken.isNotEmpty() -> { phase = 2; "ready: the later one" }
                else -> "hush"
            }
        }
        rig.start()
        rig.run { rig.talk(4) }
        advanceTimeBy(12_000)
        // At his pause one ready line is said, the newest she wrote while he talked, once.
        assertEquals(listOf("reply $readies"), rig.voice.spoken)
        // The one she wrote after he had stopped waits for his next pause, as she wrote it: not said in this silence.
        assertEquals(2, phase)
        advanceTimeBy(20_000)
        assertEquals(1, rig.voice.spoken.size)
        rig.run { rig.talk(2) }
        advanceTimeBy(6_000)
        assertEquals(listOf("reply $readies", "the later one"), rig.voice.spoken)
    }

    @Test
    fun `a line she began over him is hers to go on with, and a line he began talking over is the reflex's`() = runTest {
        val rig = MindRig(this, BASE)
        rig.link.firstTokenMillis = 300
        rig.link.answer = { request -> if (request.messages.last().text.contains("alpha")) "say: no no no, listen, the station closes at midnight on sundays" else "hush" }
        rig.start()
        val from = rig.now()
        rig.run {
            rig.his.value = true
            delay(2_000)
            rig.piece(from, "alpha")
            delay(4_000)
            rig.his.value = false
        }
        advanceTimeBy(10_000)
        // She began over him and he went on: nothing faded her voice, and her line was said to its end.
        assertEquals(0, rig.voice.trailOffs)
        assertTrue(rig.voice.results.isNotEmpty() && rig.voice.results.all { it.finished })
        assertEquals(0, rig.mind.counts.trailOffs.get())
    }

    @Test
    fun `no approval wait unless he switches it on - what she starts runs as it comes, in a fresh install and in settings saved before`() {
        assertEquals(com.opendroid.ai.data.models.PersonaRein.EVERYTHING, com.opendroid.ai.data.models.LLMConfig().personaRein)
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        assertEquals(com.opendroid.ai.data.models.PersonaRein.EVERYTHING, json.decodeFromString<com.opendroid.ai.data.models.LLMConfig>("{}").personaRein)
        assertEquals(com.opendroid.ai.data.models.PersonaRein.EVERYTHING, MindSettings().rein)
        // A choice of his stays his: asking first, where he set it, is kept.
        assertEquals(com.opendroid.ai.data.models.PersonaRein.ASK, json.decodeFromString<com.opendroid.ai.data.models.LLMConfig>("{\"personaRein\":\"ASK\"}").personaRein)
    }
}
