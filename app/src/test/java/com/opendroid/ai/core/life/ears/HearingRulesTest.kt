package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.voice.VoiceOut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the ears let go of: too short, too few words, the phone's own voice; and when he cuts her off. */
class HearingRulesTest {

    private fun spell(start: Long, end: Long?, text: String = "nee, kyou wa nani shiteta no", cut: Long? = null) =
        VoiceOut.Spell("id$start", text, start, end, cut)

    @Test
    fun `with the phone silent the whole segment is kept`() {
        assertEquals(1_000L..2_999L, HearingRules.cleanPart(1_000, 3_000, emptyList()))
    }

    @Test
    fun `what falls while the phone speaks, or within 1_5 s after, is cut away`() {
        // She spoke from 0 to 2 s: the ears take nothing until 3.5 s.
        assertEquals(3_500L..5_999L, HearingRules.cleanPart(1_000, 6_000, listOf(spell(0, 2_000))))
        assertNull(HearingRules.cleanPart(1_000, 3_400, listOf(spell(0, 2_000))))
        // Speech that began before she did keeps what came before her.
        assertEquals(0L..4_999L, HearingRules.cleanPart(0, 9_000, listOf(spell(5_000, 6_000))))
        // A line still being said takes everything after its start.
        assertEquals(0L..999L, HearingRules.cleanPart(0, 60_000, listOf(spell(1_000, null))))
    }

    @Test
    fun `the longest clean piece is kept when the phone spoke twice`() {
        val spells = listOf(spell(2_000, 3_000), spell(6_000, 7_000))
        // Before her first line (2 s), between the two (1.5 s), after the second (1.5 s): the first is longest.
        assertEquals(0L..1_999L, HearingRules.cleanPart(0, 10_000, spells))
        assertEquals(8_500L..11_999L, HearingRules.cleanPart(0, 12_000, spells))
    }

    @Test
    fun `a line he came in over is the phone until it really ended, with no tail`() {
        // He came in at 2 s; her voice trailed off at a word and ended at 4 s: until then it was in the room.
        val cut = spell(1_000, 4_000, cut = 2_000)
        assertEquals(4_000L..7_999L, HearingRules.cleanPart(1_500, 8_000, listOf(cut)))
        // Still playing (she holds the floor): all of it after its start is hers.
        assertEquals(0L..999L, HearingRules.cleanPart(0, 8_000, listOf(spell(1_000, null, cut = 2_000))))
        assertTrue(HearingRules.cutHerOff(2_100, 8_000, listOf(cut)))
        assertFalse(HearingRules.cutHerOff(9_000, 10_000, listOf(cut)))
        assertFalse(HearingRules.cutHerOff(2_100, 8_000, listOf(spell(1_000, 4_000))))
    }

    @Test
    fun `words are counted in English, Japanese and both mixed`() {
        assertEquals(0, HearingRules.words("  ...  "))
        assertEquals(1, HearingRules.words("Yume?"))
        assertEquals(4, HearingRules.words("yume, what's up?"))
        assertEquals(1, HearingRules.words("はい"))
        assertEquals(4, HearingRules.words("ゆめ、何してるの"))
        assertEquals(5, HearingRules.words("Yume, kawaii ne 本当に"))
        assertTrue(HearingRules.words("Yume?") < HearingRules.MIN_WORDS)
        assertTrue(HearingRules.words("yume, what are you doing") >= HearingRules.MIN_WORDS)
    }

    @Test
    fun `a transcript of a line the phone just said is the phone, and his own words are not`() {
        val said = listOf(spell(0, 3_000, text = "I read about egg magazine today, it stopped in 2014."))
        assertTrue(HearingRules.soundsLikeThePhone("I read about egg magazine today", 4_000, said))
        assertTrue(HearingRules.soundsLikeThePhone("it stopped in 2014", 10_000, said))
        assertFalse(HearingRules.soundsLikeThePhone("why did it stop, do you know", 4_000, said))
        // Long after the line, the same words are his.
        assertFalse(HearingRules.soundsLikeThePhone("it stopped in 2014", 40_000, said))
        assertFalse(HearingRules.soundsLikeThePhone("anything", 4_000, emptyList()))
        // Japanese is compared character by character.
        val ja = listOf(spell(0, 3_000, text = "別にいいけど、後で文句言わないでよね。"))
        assertTrue(HearingRules.soundsLikeThePhone("別にいいけど後で文句言わないでよね", 4_000, ja))
        assertFalse(HearingRules.soundsLikeThePhone("今日は何してたの", 4_000, ja))
    }

    @Test
    fun `of a line in her own voice only what left the speaker is the phone`() {
        // Her voice trailed off after "I read about egg": the rest was never in the room.
        val text = "I read about egg magazine today, it stopped in 2014."
        val cut = VoiceOut.Spell("her:1", text, 0, 1_200, 1_000, heardUntil = text.indexOf(" magazine"))
        assertTrue(HearingRules.soundsLikeThePhone("I read about egg", 2_000, listOf(cut)))
        assertFalse("his words, not her echo", HearingRules.soundsLikeThePhone("it stopped in 2014", 2_000, listOf(cut)))
        // A voice that cannot tell what was heard counts all of its line, as before.
        assertTrue(HearingRules.soundsLikeThePhone("it stopped in 2014", 2_000, listOf(VoiceOut.Spell("a", text, 0, 1_200, 1_000))))
    }

    @Test
    fun `talking over her cuts her off only with the echo cancelled, after 600 ms, once a line`() {
        val b = HearingRules.BargeIn()
        // No echo canceller: never.
        for (t in 0L..2_000L step 32) assertNull(b.step(t, playingSince = 0, speech = true, echoCancelled = false))
        b.reset()
        assertNull(b.step(1_000, 0, true, true))
        assertNull(b.step(1_500, 0, true, true))
        assertEquals(1_000L, b.step(1_600, 0, true, true))
        b.confirmed(0)
        assertNull(b.step(2_500, 0, true, true))
        // The next line of hers can be cut off again.
        assertEquals(2_400L, b.step(3_000, 2_400, true, true))
    }

    @Test
    fun `a voice over her that was not his is asked about again later, from when it came in`() {
        val b = HearingRules.BargeIn()
        assertNull(b.step(5_000, 4_000, true, true))
        assertEquals(5_000L, b.step(5_600, 4_000, true, true))
        b.vetoed(5_600)
        assertNull(b.step(5_900, 4_000, true, true))
        assertEquals(5_000L, b.step(6_200, 4_000, true, true))
        // Silence starts it over.
        assertNull(b.step(6_300, 4_000, false, true))
        assertNull(b.step(6_400, 4_000, true, true))
        assertEquals(6_400L, b.step(7_000, 4_000, true, true))
        // Speech that began before her line counts from the line's start.
        val c = HearingRules.BargeIn()
        assertNull(c.step(0, null, true, true))
        assertNull(c.step(1_000, 900, true, true))
        assertEquals(900L, c.step(1_500, 900, true, true))
    }

    @Test
    fun `nothing he said shows in a heard segment's string, nor how it sounded`() {
        val heard = Heard(0, 2_000, Voice.HIM, 0.7f, "SENTINEL words he said", "en", false)
        assertFalse(heard.toString().contains("SENTINEL"))
        assertEquals(Kind.SPEECH, heard.kind)
        val laugh = Heard(
            0, 1_500, Voice.UNSURE, null, null, null, false,
            HowItSounded(Tone.HAPPY, listOf(SoundEvent.LAUGHTER), Manner.ORDINARY, null, null, null, null, null, null, null, null),
            Kind.SOUND,
        )
        assertFalse(laugh.toString().lowercase().contains("laugh"))
        assertFalse(laugh.toString().lowercase().contains("happy"))
        assertTrue(laugh.toString().contains("SOUND"))
    }
}
