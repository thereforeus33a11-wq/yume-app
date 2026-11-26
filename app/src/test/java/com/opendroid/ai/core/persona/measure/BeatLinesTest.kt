package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.persona.measure.BeatLines.Act
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A listening beat read for the kinds of its lines, in the grammar of §2.5, and nothing of what they say. */
class BeatLinesTest {

    @Test
    fun `each line of the grammar is told apart, in order`() {
        val read = BeatLines.read(
            """
            stance: leaning in, amused | mm: a laugh
            heard: and then the train just stopped in the middle of nowhere
            << he always tells it this way
            """.trimIndent()
        )
        assertEquals(listOf(Act.STANCE, Act.HEARD, Act.THOUGHT), read.acts)
        assertEquals(Act.STANCE, read.first)
        assertTrue(read.heardInPlace)
        assertTrue(read.soundArmed)
    }

    @Test
    fun `hush, ready, ready none and the cuts`() {
        assertEquals(listOf(Act.HUSH), BeatLines.read("hush").acts)
        assertEquals(listOf(Act.HUSH, Act.THOUGHT), BeatLines.read("hush << not yet").acts)
        assertEquals(listOf(Act.HUSH), BeatLines.read("Hush.").acts)
        assertEquals("hush in a sentence is not the act", listOf(Act.OTHER), BeatLines.read("hushed voices everywhere").acts)
        assertEquals(listOf(Act.READY, Act.HEARD), BeatLines.read("ready: wait, the whole night?\nheard: we waited all night").acts)
        assertEquals(listOf(Act.READY_NONE), BeatLines.read("ready: none").acts)
        assertEquals(listOf(Act.READY_NONE), BeatLines.read("ready:").acts)
        assertEquals(listOf(Act.CUT_NOW), BeatLines.read("cut: now | no way!").acts)
        assertEquals(listOf(Act.CUT_AT_BREATH), BeatLines.read("cut: at his breath | that was me").acts)
        assertEquals(listOf(Act.CUT_UNTIMED), BeatLines.read("cut: hey").acts)
        assertEquals(listOf(Act.SAY), BeatLines.read("say: welcome back").acts)
    }

    @Test
    fun `bullets, quotes and her name in front of a line are looked past, blank lines are not lines`() {
        val read = BeatLines.read("- \"hush\"\n\n* Yume: heard: something\n1. << a thought")
        assertEquals(listOf(Act.HUSH, Act.HEARD, Act.THOUGHT), read.acts)
        assertTrue(read.heardInPlace)
        assertEquals(listOf(1), read.places(Act.HEARD))
        assertEquals(1, read.count(Act.THOUGHT))
    }

    @Test
    fun `a stance arms a sound only with one of the list, not none`() {
        assertFalse(BeatLines.read("stance: quiet | mm: none").soundArmed)
        assertTrue(BeatLines.read("stance: curious | mm: hee~").soundArmed)
        // The quiet girl's crisp hai is not one of her noises.
        assertFalse(BeatLines.read("stance: polite | mm: hai").soundArmed)
        assertTrue(BeatLines.read("mm: un").soundArmed)
        assertFalse(BeatLines.read("stance: listening").soundArmed)
        assertFalse(BeatLines.read("stance: x | mm: a whole sentence of words").soundArmed)
    }

    @Test
    fun `a beat that starts outside the grammar says so, and an empty one has no lines`() {
        val read = BeatLines.read("Oh wow, really?\nheard: it rained")
        assertEquals(Act.OTHER, read.first)
        assertFalse(read.heardInPlace)
        assertEquals(null, BeatLines.read("  \n ").first)
    }
}
