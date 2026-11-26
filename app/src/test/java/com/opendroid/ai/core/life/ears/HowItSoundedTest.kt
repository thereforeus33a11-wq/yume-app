package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/** How a stretch of speech sounded: the phone's measures, the recogniser's tags, his usual, and the words for her. */
class HowItSoundedTest {

    private val rate = 16_000

    /** A voice-like sound: a pitch [hz] (it may glide to [toHz]) with its first harmonics, at [amp]. */
    private fun voiced(millis: Int, hz: Double, amp: Double = 0.1, toHz: Double = hz): FloatArray {
        val n = millis * rate / 1000
        var phase = 0.0
        return FloatArray(n) { i ->
            // A glide even in semitones, so its percentiles are easy to know.
            val f = hz * (toHz / hz).pow(i.toDouble() / n)
            phase += 2 * PI * f / rate
            (amp * (sin(phase) + 0.5 * sin(2 * phase) + 0.25 * sin(3 * phase)) / 1.75).toFloat()
        }
    }

    private fun noise(millis: Int, amp: Double, seed: Long = 1): FloatArray {
        val r = Random(seed)
        return FloatArray(millis * rate / 1000) { (r.nextGaussian() * amp).toFloat() }
    }

    private fun silence(millis: Int) = noise(millis, 0.0001, seed = 9)

    @Test
    fun `a steady voice has its pitch, is all voiced, has no pauses, and is flat`() {
        val m = Acoustics.measure(voiced(2_000, 150.0))!!
        assertEquals(150f, m.pitchHz!!, 3f)
        assertEquals(Acoustics.semitones(150f), m.pitchSemitones!!, 0.2f)
        assertTrue(m.voicedShare > 0.9f)
        assertTrue(m.pitchSpread!! < 0.5f)
        assertEquals(0, m.pauses)
        assertTrue("level ${m.levelDb}", m.levelDb in -28f..-25f)
        assertEquals(0f, m.clippedShare)
        assertEquals(Manner.ORDINARY, Manner.of(m, null, null, null))
        val how = HowItSounded.judge(m, null, emptyList(), 0, "en", null)
        assertEquals(listOf("flat"), how.phrases())
    }

    @Test
    fun `a glide of an octave moves about ten semitones from its 10th to its 90th percentile`() {
        val m = Acoustics.measure(voiced(2_000, 120.0, toHz = 240.0))!!
        assertEquals(9.6f, m.pitchSpread!!, 1.2f)
        assertEquals(Acoustics.semitones(170f), m.pitchSemitones!!, 1f)
    }

    @Test
    fun `a whisper is hardly voiced at all`() {
        val m = Acoustics.measure(silence(200) + noise(1_500, 0.03) + silence(200))!!
        assertTrue("voiced ${m.voicedShare}", m.voicedShare < Manner.WHISPER_VOICED_SHARE)
        assertEquals(Manner.WHISPER, Manner.of(m, null, null, null))
        // Even against his usual, a whisper is a whisper.
        assertEquals(Manner.WHISPER, Manner.of(m, 12f, 5f, 5f))
        assertEquals("whispering", HowItSounded.judge(m, null, emptyList(), 0, null, null).phrases().first())
    }

    @Test
    fun `pauses inside the speech are found and taken off the time words had`() {
        val m = Acoustics.measure(voiced(800, 140.0) + silence(500) + voiced(800, 140.0) + silence(400) + voiced(800, 140.0))!!
        assertEquals(2, m.pauses)
        assertEquals(500.0, m.longestPauseMillis.toDouble(), 60.0)
        assertEquals(2_400.0, m.speechMillis.toDouble(), 120.0)
        // A pause shorter than 300 ms is not one.
        assertEquals(0, Acoustics.measure(voiced(800, 140.0) + silence(150) + voiced(800, 140.0))!!.pauses)
    }

    @Test
    fun `clipping into the phone is shouting at any distance, with no usual`() {
        val loud = FloatArray(16_000) { if ((it / 40) % 2 == 0) 1f else -1f }
        val m = Acoustics.measure(loud)!!
        assertTrue(m.clippedShare > 0.9f)
        assertEquals(Manner.SHOUT, Manner.of(m, null, null, null))
        assertNull(Acoustics.measure(FloatArray(100)))
    }

    @Test
    fun `a loud recording is not shouting without clipping the microphone, and a laugh is not a whisper`() {
        // About -9 dB, under full scale throughout: loud, but no clipping.
        val m = Acoustics.measure(voiced(1_500, 150.0, amp = 0.75))!!
        assertTrue("level ${m.levelDb}", m.levelDb > Manner.SHOUT_ABSOLUTE_DB)
        assertEquals(0f, m.clippedShare)
        assertEquals(Manner.ORDINARY, Manner.of(m, null, null, null))
        // Breathy laughter measures like a whisper; with the laugh named it is not called one.
        val breathy = Acoustics.measure(noise(1_500, 0.03))!!
        assertEquals(Manner.WHISPER, Manner.of(breathy, null, null, null))
        assertEquals(Manner.ORDINARY, Manner.WHISPER.breathyWith(listOf(SoundEvent.LAUGHTER)))
        assertEquals(Manner.WHISPER, Manner.WHISPER.breathyWith(listOf(SoundEvent.MUSIC)))
        assertEquals(Manner.SHOUT, Manner.SHOUT.breathyWith(listOf(SoundEvent.LAUGHTER)))
        assertEquals(listOf("laughing"), HowItSounded.judge(breathy, null, listOf(SoundEvent.LAUGHTER), 0, null, null).phrases())
        assertEquals(listOf("laughing"), HowItSounded.ofAnother(listOf(SoundEvent.LAUGHTER), breathy).phrases())
    }

    @Test
    fun `the recogniser's tags are read, and its unknowns are nothing`() {
        assertEquals(Tone.HAPPY, Tone.of("<|HAPPY|>"))
        assertEquals(Tone.ANGRY, Tone.of("ANGRY"))
        assertEquals(Tone.NEUTRAL, Tone.of("<|NEUTRAL|>"))
        assertNull(Tone.of("<|EMO_UNKNOWN|>"))
        assertNull(Tone.of("<|OTHER|>"))
        assertNull(Tone.of(""))
        assertNull(Tone.of(null))
        assertEquals(SoundEvent.LAUGHTER, SoundEvent.of("<|Laughter|>"))
        assertEquals(SoundEvent.MUSIC, SoundEvent.of("<|BGM|>"))
        assertEquals(SoundEvent.CRYING, SoundEvent.of("<|Cry|>"))
        assertEquals(SoundEvent.COUGH, SoundEvent.of("<|Cough|>"))
        assertEquals(SoundEvent.SINGING, SoundEvent.of("<|Sing|>"))
        assertNull(SoundEvent.of("<|Speech|>"))
        assertNull(SoundEvent.of("<|Breath|>"))
        assertNull(SoundEvent.of("<|Event_UNK|>"))
        assertTrue(SoundEvent.LAUGHTER.vocal)
        assertFalse(SoundEvent.MUSIC.vocal)
    }

    @Test
    fun `against his usual he shouts, raises his voice or talks quietly`() {
        val m = Acoustics.measure(voiced(1_500, 150.0))!!
        assertEquals(Manner.SHOUT, Manner.of(m, 11f, 0f, 0f))
        assertEquals(Manner.SHOUT, Manner.of(m, 7f, 3.5f, 2.5f))
        assertEquals(Manner.RAISED, Manner.of(m, 7f, 3.5f, 0f))
        assertEquals(Manner.RAISED, Manner.of(m, 6.5f, null, null))
        assertEquals(Manner.RAISED, Manner.of(m, 1f, 5f, 4f))
        assertEquals(Manner.ORDINARY, Manner.of(m, 3f, 1f, 1f))
        assertEquals(Manner.SOFT, Manner.of(m, -9f, 0f, 0f))
    }

    @Test
    fun `his usual starts as the mean of his takes and then moves only a little, never for a shout`() {
        val u = SoundUsual()
        assertFalse(u.ready)
        for ((level, hz) in listOf(-30f to 120.0, -28f to 125.0, -26f to 130.0)) {
            u.learn(at(level, hz), 12, "en", null)
        }
        assertTrue(u.ready)
        assertEquals(-28f, u.levelDb, 0.01f)
        assertEquals(Acoustics.semitones(125f), u.pitchSemitones!!, 0.3f)
        assertNotNull(u.wordsPerMinute("<|en|>"))
        assertEquals(u.wordsPerMinute("en"), u.wordsPerMinute("<|en|>"))
        assertNull(u.wordsPerMinute("ja"))
        // A stretch 20 dB louder moves it by the step, of at most 8 dB.
        u.learn(at(-8f, 125.0), 12, "en", null)
        assertEquals(-28f + SoundUsual.STEP * SoundUsual.MAX_LEVEL_STEP_DB, u.levelDb, 0.01f)
        // A shout, a whisper or a laugh teach nothing.
        val before = u.levelDb to u.learned
        val m = at(-8f, 125.0)
        for (how in listOf(
            HowItSounded(null, emptyList(), Manner.SHOUT, m, null, null, null, null, null, null, null),
            HowItSounded(null, emptyList(), Manner.WHISPER, m, null, null, null, null, null, null, null),
            HowItSounded(null, listOf(SoundEvent.LAUGHTER), Manner.ORDINARY, m, null, null, null, null, null, null, null),
        )) u.learn(m, 12, "en", how)
        assertEquals(before, u.levelDb to u.learned)
        // Too short to tell teaches nothing either.
        u.learn(Acoustics.measure(voiced(600, 125.0))!!, 2, "en", null)
        assertEquals(before.second, u.learned)
        // A copy learns on its own.
        val c = u.copy()
        c.learn(at(-20f, 125.0), 12, "en", null)
        assertEquals(before.second, u.learned)
        assertEquals(before.second + 1, c.learned)
    }

    /** A measure of a steady voice at [level] dB and [hz]. */
    private fun at(level: Float, hz: Double): Acoustics.Measure {
        // The sound's RMS is 0.4629 of its amplitude (three harmonics, over 1.75).
        val amp = 10.0.pow(level / 20.0) / 0.46291
        return Acoustics.measure(voiced(3_000, hz, amp))!!
    }

    @Test
    fun `against his usual he was louder, higher and faster, and the words say so`() {
        val u = SoundUsual()
        repeat(3) { u.learn(at(-30f, 120.0), 10, "en", null) }
        val usualWpm = u.wordsPerMinute("en")!!
        val m = at(-25f, 150.0)
        // As many words in the same time would be his usual pace; 14 is faster.
        val how = HowItSounded.judge(m, Tone.HAPPY, emptyList(), 14, "<|en|>", u)
        assertEquals(5f, how.louderByDb!!, 0.5f)
        assertEquals(Acoustics.semitones(150f) - Acoustics.semitones(120f), how.higherBySemitones!!, 0.4f)
        assertEquals(1.4f, how.rateVsUsual!!, 0.05f)
        assertEquals(usualWpm * 1.4f, how.wordsPerMinute!!, 1f)
        val p = how.phrases()
        assertTrue(p.toString(), p.contains("the phone guessed it sounded happy"))
        assertTrue(p.toString(), p.contains("louder than he usually talks"))
        assertTrue(p.toString(), p.contains("higher-pitched than usual"))
        assertTrue(p.toString(), p.contains("faster than he usually talks"))
        // Japanese has a usual of its own: none yet, so no pace against it.
        assertNull(HowItSounded.judge(m, null, emptyList(), 14, "ja", u).rateVsUsual)
    }

    @Test
    fun `nothing that stood out is no words, and a neutral tone is not mentioned`() {
        val u = SoundUsual()
        repeat(3) { u.learn(at(-30f, 120.0), 10, "en", null) }
        val how = HowItSounded.judge(at(-30f, 120.0), Tone.NEUTRAL, emptyList(), 10, "en", u, pauseBeforeMillis = 900, afterHerMillis = 700)
        // A steady tone is flat against nothing, but against his usual (as flat) it is as usual.
        assertTrue(how.phrases().toString(), how.ordinary)
    }

    @Test
    fun `a laugh, a pause before, the time after her line, and hesitation are told`() {
        val m = Acoustics.measure(voiced(800, 140.0) + silence(500) + voiced(800, 140.0) + silence(400) + voiced(800, 140.0, toHz = 200.0))!!
        val how = HowItSounded.judge(m, null, listOf(SoundEvent.LAUGHTER), 6, "en", null, pauseBeforeMillis = 3_200, afterHerMillis = 4_000)
        val p = how.phrases()
        assertEquals("laughing", p.first())
        assertTrue(p.toString(), p.contains("with a couple of stops"))
        assertTrue(p.toString(), p.contains("after a pause"))
        assertTrue(p.toString(), p.contains("a moment after your line ended"))
        // Said as a person in the room would notice it: a long wait is long, never so many seconds.
        val later = HowItSounded.judge(m, null, emptyList(), 6, "en", null, pauseBeforeMillis = 9_000, afterHerMillis = 12_000).phrases()
        assertTrue(later.toString(), later.contains("after a long pause"))
        assertTrue(later.toString(), later.contains("a while after your line ended"))
        assertFalse(later.joinToString().contains(" s "))
        // What he said and how it sounded stay out of a log line.
        assertFalse(how.toString().contains("laugh"))
        assertFalse(m.toString().contains(m.levelDb.toString()))
    }

    @Test
    fun `another voice is told only by the sounds named and a whisper or a shout`() {
        val loud = Acoustics.measure(FloatArray(16_000) { if ((it / 40) % 2 == 0) 1f else -1f })!!
        val other = HowItSounded.ofAnother(listOf(SoundEvent.LAUGHTER), loud)
        assertEquals(listOf("laughing", "shouting"), other.phrases())
        assertNull(other.tone)
        assertNull(other.measure)
        assertNull(other.wordsPerMinute)
        val plain = HowItSounded.ofAnother(emptyList(), Acoustics.measure(voiced(1_500, 150.0))!!)
        // Flat or not, how another voice moves is not hers to be told.
        assertTrue(plain.ordinary)
        assertTrue(HowItSounded.ofAnother(listOf(SoundEvent.MUSIC), null).phrases() == listOf("music in the background"))
    }

    @Test
    fun `pace without a usual is only the plain extremes, and only with enough words`() {
        assertNull(SoundUsual.wordsPerMinute(2, 5_000))
        assertNull(SoundUsual.wordsPerMinute(10, 1_000))
        assertEquals(120f, SoundUsual.wordsPerMinute(6, 3_000)!!, 0.01f)
        val m = Acoustics.measure(voiced(2_000, 150.0, toHz = 220.0))!!
        val fast = HowItSounded.judge(m, null, emptyList(), 9, "en", null)
        assertTrue(fast.phrases().toString(), fast.phrases().contains("fast"))
        val slow = HowItSounded.judge(m, null, emptyList(), 3, "en", null)
        assertTrue(slow.phrases().toString(), slow.phrases().contains("slow"))
    }

    @Test
    fun `semitones and back`() {
        assertEquals(0f, Acoustics.semitones(100f), 1e-4f)
        assertEquals(12f, Acoustics.semitones(200f), 1e-4f)
        assertEquals(150f, Acoustics.hzOf(Acoustics.semitones(150f)), 1e-2f)
        assertEquals((12 * ln(1.5) / ln(2.0)).toFloat(), Acoustics.semitones(150f), 1e-4f)
        assertTrue(abs(Acoustics.levelDb(FloatArray(10) { 0.5f }) - (-6.02f)) < 0.05f)
    }
}
