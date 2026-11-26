package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.mind.HeardChunk
import com.opendroid.ai.core.mind.OtherVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What her ears hand her mind ([EarsPercepts]): his speech as chunks of the timeline, another voice as a count, on the wall clock. */
class EarsPerceptsTest {

    private val offset = 1_800_000_000_000L
    private val wall = { t: Long -> t + offset }

    private fun piece(text: String?, settled: Boolean = false, others: List<LongRange> = emptyList(), overHer: Boolean = false) =
        HeardPiece(stretch = 1, from = 2_000, to = 10_000, newFrom = 8_000, text = text, language = "en", settled = settled, overHer = overHer, voice = Voice.HIM, others = others, hisMillis = 6_000)

    @Test
    fun `a trailing reading is the new 2 s chunk, with the words of the whole window read again`() {
        val p = EarsPercepts.of(piece(" and then we went "), wall).single() as HeardChunk
        assertEquals(HeardChunk(8_000 + offset, 10_000 + offset, "and then we went", settled = false, overHerVoice = false, sinceMillis = 2_000 + offset), p)
    }

    @Test
    fun `a settled reading is the stretch read whole`() {
        val p = EarsPercepts.of(piece("and then we went home", settled = true, overHer = true), wall).single() as HeardChunk
        assertEquals(2_000 + offset, p.atMillis)
        assertEquals(2_000 + offset, p.sinceMillis)
        assertEquals(10_000 + offset, p.endMillis)
        assertTrue(p.settled)
        assertTrue(p.overHerVoice)
    }

    @Test
    fun `his voice with no words made out still reaches her, as an empty transcript`() {
        val p = EarsPercepts.of(piece(""), wall).single() as HeardChunk
        assertEquals("", p.text)
    }

    @Test
    fun `another voice is when and how long, never its words, and nothing of his when none was his`() {
        val out = EarsPercepts.of(piece(null, others = listOf(3_000L until 4_000L, 6_000L until 7_000L)), wall)
        assertEquals(listOf(OtherVoice(3_000 + offset, 4_000 + offset), OtherVoice(6_000 + offset, 7_000 + offset)), out)
    }

    private val laughing = HowItSounded.judge(null, Tone.HAPPY, listOf(SoundEvent.LAUGHTER), words = 4, language = "en", usual = null, pauseBeforeMillis = 6_000)

    @Test
    fun `a settled stretch carries the phone's notes on how it sounded, a reading still coming carries none`() {
        val settled = HeardPiece(1, 2_000, 10_000, 8_000, "and then we went home", "en", settled = true, overHer = false, voice = Voice.HIM, others = emptyList(), hisMillis = 8_000, sound = laughing)
        val chunk = EarsPercepts.of(settled, wall).single() as HeardChunk
        assertEquals(listOf("laughing", "the phone guessed it sounded happy", "after a long pause"), chunk.how)
        // The phone listened and nothing stood out: told as that, not as nothing taken.
        val plain = HowItSounded.judge(null, Tone.NEUTRAL, emptyList(), words = 4, language = "en", usual = null)
        val ordinary = EarsPercepts.of(HeardPiece(1, 2_000, 10_000, 8_000, "ok", "en", true, false, Voice.HIM, emptyList(), 8_000, sound = plain), wall).single() as HeardChunk
        assertEquals(emptyList<String>(), ordinary.how)
        assertEquals(null, (EarsPercepts.of(piece("and then", settled = true), wall).single() as HeardChunk).how)
        assertEquals(null, (EarsPercepts.of(piece("and then"), wall).single() as HeardChunk).how)
        // A whole stretch from an engine that measures (or one that does not) goes the same way.
        val heard = Heard(1_000, 3_000, Voice.HIM, 0.7f, "hi yume", "en", overHer = false, sound = laughing)
        assertEquals(chunk.how, (EarsPercepts.of(heard, wall).single() as HeardChunk).how)
    }

    @Test
    fun `a sound with no words is a line for her timeline, never talk to her, and says whose it was`() {
        val laugh = Heard(1_000, 2_400, Voice.HIM, 0.6f, null, null, overHer = false, sound = HowItSounded.judge(null, null, listOf(SoundEvent.LAUGHTER), 0, null, null), kind = Kind.SOUND)
        val his = EarsPercepts.sound(laugh, wall, his = true)
        assertEquals(HeardChunk.NoWords.HIS, his.noWords)
        assertEquals(listOf("laughing"), his.how)
        assertEquals("", his.text)
        assertEquals(false, his.toHer)
        assertEquals(1_000 + offset, his.atMillis)
        assertEquals(2_400 + offset, his.endMillis)
        assertEquals(HeardChunk.NoWords.NEAR, EarsPercepts.sound(laugh, wall, his = false).noWords)
        // His laugh that the VAD took for speech: a settled stretch of his enrolled voice with no words and a sound named in it is told the same way.
        val named = HowItSounded.judge(null, null, listOf(SoundEvent.LAUGHTER), 0, null, null)
        val stretch = EarsPercepts.of(HeardPiece(1, 2_000, 3_400, 2_000, "", null, true, false, Voice.HIM, emptyList(), 1_400, sound = named), wall).single() as HeardChunk
        assertEquals(HeardChunk.NoWords.HIS, stretch.noWords)
        assertEquals(listOf("laughing"), stretch.how)
        // Not before his voice is enrolled, and not for a stretch with words in it or one the recogniser named nothing in.
        assertEquals(null, (EarsPercepts.of(HeardPiece(1, 2_000, 3_400, 2_000, "", null, true, false, Voice.NOT_ENROLLED, emptyList(), 1_400, sound = named), wall).single() as HeardChunk).noWords)
        assertEquals(null, (EarsPercepts.of(HeardPiece(1, 2_000, 3_400, 2_000, "ha ha", "en", true, false, Voice.HIM, emptyList(), 1_400, sound = named), wall).single() as HeardChunk).noWords)
        val whisper = HowItSounded(null, emptyList(), Manner.WHISPER, null, null, null, null, null, null, null, null)
        assertEquals(null, (EarsPercepts.of(HeardPiece(1, 2_000, 3_400, 2_000, "", null, true, false, Voice.HIM, emptyList(), 1_400, sound = whisper), wall).single() as HeardChunk).noWords)
    }

    @Test
    fun `a whole stretch from an engine that cuts at its own pauses is settled`() {
        val heard = Heard(1_000, 3_000, Voice.HIM, 0.7f, " hi yume ", "en", overHer = false)
        assertEquals(listOf(HeardChunk(1_000 + offset, 3_000 + offset, "hi yume", true, false, 1_000 + offset)), EarsPercepts.of(heard, wall))
        val before = Heard(1_000, 3_000, Voice.NOT_ENROLLED, null, "hello", "en", overHer = false)
        assertTrue((EarsPercepts.of(before, wall).single() as HeardChunk).settled)
        val other = Heard(1_000, 3_000, Voice.OTHER, 0.1f, null, null, overHer = false)
        assertEquals(listOf(OtherVoice(1_000 + offset, 3_000 + offset)), EarsPercepts.of(other, wall))
        val laugh = Heard(1_000, 2_000, Voice.HIM, 0.6f, null, null, overHer = false, kind = Kind.SOUND)
        assertTrue(EarsPercepts.of(laugh, wall).isEmpty())
    }
}
