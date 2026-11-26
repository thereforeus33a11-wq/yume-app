package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.persona.TestThoughtsCipher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

/** His voiceprint: three takes, each checked; judged by cosine; kept sealed. */
class VoiceEnrolmentTest {

    @get:Rule
    val folder = TemporaryFolder()

    // Voices as directions: his near e0, another's near e1.
    private fun voice(main: Int, wobble: Float = 0.1f, seed: Int = 0) = FloatArray(16) { i ->
        (if (i == main) 1f else 0f) + wobble * (((i * 31 + seed * 17) % 7) - 3) / 3f
    }

    private val sentence get() = VoiceEnrolment.SENTENCES

    @Test
    fun `cosine, unit length and the mean direction`() {
        val a = floatArrayOf(3f, 4f)
        assertEquals(1f, VoiceMath.norm(VoiceMath.unit(a)), 1e-6f)
        assertEquals(1f, VoiceMath.cosine(a, floatArrayOf(6f, 8f)), 1e-6f)
        assertEquals(0f, VoiceMath.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 2f)), 1e-6f)
        assertEquals(-1f, VoiceMath.cosine(floatArrayOf(1f, 0f), floatArrayOf(-5f, 0f)), 1e-6f)
        assertEquals(0f, VoiceMath.cosine(floatArrayOf(0f, 0f), a), 0f)
        // A long and a short vector weigh the same in the mean.
        val m = VoiceMath.meanDirection(listOf(floatArrayOf(100f, 0f), floatArrayOf(0f, 1f)))
        assertTrue(abs(m[0] - m[1]) < 1e-6f)
    }

    @Test
    fun `three good takes make his print, and it tells his voice from another`() {
        val e = VoiceEnrolment("titanet-small-en")
        assertEquals(sentence[0], e.sentence)
        assertEquals(VoiceEnrolment.Take.Kept(sentence[1]), e.take(voice(0, seed = 1), 6_000, sentence[0]))
        assertEquals(VoiceEnrolment.Take.Kept(sentence[2]), e.take(voice(0, seed = 2), 6_000, sentence[1].lowercase()))
        assertNull(e.result())
        assertEquals(VoiceEnrolment.Take.Kept(null), e.take(voice(0, seed = 3), 6_000, sentence[2]))
        val print = e.result()!!
        assertEquals(3, print.takes)
        assertEquals("titanet-small-en", print.modelId)
        assertEquals(Voice.HIM, print.judge(voice(0, seed = 4)).first)
        assertEquals(Voice.OTHER, print.judge(voice(5, seed = 4)).first)
    }

    @Test
    fun `a take too short, not the sentence, or in another voice does not count`() {
        val e = VoiceEnrolment("m")
        assertEquals(VoiceEnrolment.Take.Again(VoiceEnrolment.TOO_LITTLE), e.take(voice(0), 1_500, sentence[0]))
        assertEquals(VoiceEnrolment.Take.Again(VoiceEnrolment.TOO_LITTLE), e.take(null, 6_000, sentence[0]))
        assertEquals(VoiceEnrolment.Take.Again(VoiceEnrolment.NOT_THE_SENTENCE), e.take(voice(0), 6_000, "the weather is nice today"))
        assertEquals(VoiceEnrolment.Take.Again(VoiceEnrolment.NOT_THE_SENTENCE), e.take(voice(0), 6_000, null))
        assertEquals(0, e.step)
        e.take(voice(0), 6_000, sentence[0])
        assertEquals(VoiceEnrolment.Take.Again(VoiceEnrolment.NOT_THE_SAME_VOICE), e.take(voice(7), 6_000, sentence[1]))
        assertEquals(1, e.step)
        e.restart()
        assertEquals(0, e.step)
        assertEquals(sentence[0], e.sentence)
    }

    @Test
    fun `most of the sentence is enough, as a recogniser writes it`() {
        assertEquals(1.0, VoiceEnrolment.sentenceShare(sentence[2], "Yume, tell me what you read about today and what you thought of it while you were reading."), 1e-9)
        assertTrue(VoiceEnrolment.sentenceShare(sentence[0], "the quick brown fox jumps over the lazy dog and the dog does not seem") >= VoiceEnrolment.MIN_SENTENCE_SHARE)
        assertTrue(VoiceEnrolment.sentenceShare(sentence[0], "ask not what your country can do for you") < VoiceEnrolment.MIN_SENTENCE_SHARE)
    }

    @Test
    fun `a print shows none of its numbers when printed, and has the default threshold`() {
        val print = VoicePrint("some-other-model", VoiceMath.unit(voice(0)), 3)
        assertEquals(VoicePrint.DEFAULT_THRESHOLD, print.threshold)
        assertFalse(print.toString().contains(print.vector[0].toString()))
    }

    /** A measure of a steady voice at [hz] with [amp], as a take would have. */
    private fun measure(hz: Double, amp: Double, millis: Int = 6_000): Acoustics.Measure {
        var phase = 0.0
        val x = FloatArray(millis * 16) {
            phase += 2 * Math.PI * hz / 16_000
            (amp * Math.sin(phase)).toFloat()
        }
        return Acoustics.measure(x)!!
    }

    @Test
    fun `his three takes begin how he usually sounds, kept with his print`() {
        val e = VoiceEnrolment("titanet-small-en")
        val levels = ArrayList<Float>()
        for ((i, hz) in listOf(110.0, 120.0, 130.0).withIndex()) {
            val m = measure(hz, 0.05)
            levels += m.levelDb
            e.take(voice(0, seed = i + 1), 6_000, sentence[i], m)
        }
        val usual = e.result()!!.usual!!
        assertTrue(usual.ready)
        assertEquals(3, usual.learned)
        assertEquals(levels.average().toFloat(), usual.levelDb, 0.01f)
        assertEquals(Acoustics.semitones(120f), usual.pitchSemitones!!, 0.2f)
        // His pace is what he read, in words of the sentences, over each take's speech.
        val wpm = usual.wordsPerMinute("en")!!
        val expected = sentence.map { HearingRules.words(it) * 60_000f / 6_000f }.average().toFloat()
        assertEquals(expected, wpm, expected * 0.05f)
        // Takes with no measures make a print with no usual; a restart forgets the measures.
        val bare = VoiceEnrolment("m")
        for (i in 0..2) bare.take(voice(0, seed = i + 1), 6_000, sentence[i])
        assertNull(bare.result()!!.usual)
        e.restart()
        for (i in 0..2) e.take(voice(0, seed = i + 1), 6_000, sentence[i])
        assertNull(e.result()!!.usual)
    }

    @Test
    fun `how he usually sounds is kept sealed with his print, and only with it`() = runBlocking {
        val dir = File(folder.root, "ears-usual")
        val store = VoicePrintStore({ dir }, TestThoughtsCipher())
        val u = SoundUsual(-31.5f, 3.2f, 5.5f, -14f, mapOf("en" to 162f, "ja" to 140f), 7)
        // Nothing to keep it with yet.
        assertFalse(store.keepUsual("titanet-small-en", u))
        assertTrue(store.save(VoicePrint("titanet-small-en", VoiceMath.unit(voice(0, seed = 9)), 3)))
        assertFalse(store.keepUsual("another-model", u))
        assertTrue(store.keepUsual("titanet-small-en", u))
        val back = VoicePrintStore({ dir }, TestThoughtsCipher()).get()!!.usual!!
        assertEquals(-31.5f, back.levelDb)
        assertEquals(3.2f, back.pitchSemitones)
        assertEquals(5.5f, back.pitchSpread)
        assertEquals(-14f, back.brightnessDb)
        assertEquals(162f, back.wordsPerMinute("en"))
        assertEquals(140f, back.wordsPerMinute("<|ja|>"))
        assertEquals(7, back.learned)
        assertFalse(File(dir, "voiceprint.sealed").readText().contains("162"))
        // What was kept is a copy: learning on after does not change it until it is kept again.
        u.learn(measure(120.0, 0.05), 20, "en", null)
        assertEquals(7, store.get()!!.usual!!.learned)
    }

    @Test
    fun `how he usually sounds is never kept over a voice he forgot or enrolled again`() = runBlocking {
        val dir = File(folder.root, "ears-race")
        val store = VoicePrintStore({ dir }, TestThoughtsCipher())
        val u = SoundUsual(-31.5f, 3.2f, 5.5f, -14f, mapOf("en" to 162f), 7)
        val first = VoicePrint("titanet-small-en", VoiceMath.unit(voice(0, seed = 9)), 3)
        assertTrue(store.save(first))
        // He enrolled again while the ears still held the first print: the new one stays as it is.
        val second = VoicePrint("titanet-small-en", VoiceMath.unit(voice(1, seed = 4)), 3)
        assertTrue(store.save(second))
        assertFalse(store.keepUsual("titanet-small-en", u, of = first))
        assertArrayEquals(second.vector, VoicePrintStore({ dir }, TestThoughtsCipher()).get()!!.vector, 0f)
        assertNull(store.get()!!.usual)
        // He forgot his voice: nothing brings it back.
        store.forget()
        assertFalse(store.keepUsual("titanet-small-en", u, of = second))
        assertNull(VoicePrintStore({ dir }, TestThoughtsCipher()).get())
        assertFalse(File(dir, "voiceprint.sealed").exists())
    }

    @Test
    fun `his print is kept sealed, read back the same, and forgotten`() = runBlocking {
        val dir = File(folder.root, "ears")
        val store = VoicePrintStore({ dir }, TestThoughtsCipher())
        assertNull(store.get())
        val print = VoicePrint("titanet-small-en", VoiceMath.unit(voice(0, seed = 9)), 3, 0.42f)
        assertTrue(store.save(print))
        val again = VoicePrintStore({ dir }, TestThoughtsCipher()).get()!!
        assertArrayEquals(print.vector, again.vector, 0f)
        assertEquals(print.modelId to print.takes, again.modelId to again.takes)
        assertEquals(0.42f, again.threshold)
        val onDisk = File(dir, "voiceprint.sealed").readText()
        assertFalse(onDisk.contains("titanet"))
        assertFalse(onDisk.contains(VoicePrintStore.encode(print.vector)))
        // Another key cannot open it: no print, not a wrong one.
        assertNull(VoicePrintStore({ dir }, TestThoughtsCipher(keyByte = 3)).get())
        store.forget()
        assertNull(store.get())
        assertFalse(File(dir, "voiceprint.sealed").exists())
    }
}
