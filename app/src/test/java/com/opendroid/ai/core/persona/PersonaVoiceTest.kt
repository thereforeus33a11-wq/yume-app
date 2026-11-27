package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Her own voice said again at the end of her prompt (1.0.19): her card's sections, word for word, and nothing of anything else. */
class PersonaVoiceTest {

    private val card = """
I am someone, {{owner}} is the other.

FIVE THINGS THAT GO WRONG FIRST
All lowercase. Short lines.

EVERY REPLY
Read what he is doing first.

HOW I TYPE
No apostrophes. My laugh is www.

HARD LIMITS, MY WAY
A rule that is not about voice.

NEVER OUT OF MY MOUTH
Customer service words.

LAST LOOK BEFORE I SEND
sound like a helper? say it like me.
""".trim()

    @Test
    fun `the sections are cut by their own headings`() {
        val heads = PersonaVoice.sections(card).map { it.first }
        assertEquals(listOf("FIVE THINGS THAT GO WRONG FIRST", "EVERY REPLY", "HOW I TYPE", "HARD LIMITS, MY WAY", "NEVER OUT OF MY MOUTH", "LAST LOOK BEFORE I SEND"), heads)
    }

    @Test
    fun `only her voice sections come back, word for word, under their own headings`() {
        val said = PersonaVoice.reminder(card, "Gunnar")
        assertTrue(said.startsWith(PersonaVoice.HEADING))
        for (piece in listOf("All lowercase. Short lines.", "No apostrophes. My laugh is www.", "Customer service words.", "sound like a helper? say it like me.")) assertTrue(piece, piece in said)
        assertTrue("HOW I TYPE" in said && "LAST LOOK BEFORE I SEND" in said)
        assertFalse("A rule that is not about voice." in said)
        assertFalse("Read what he is doing first." in said)
    }

    @Test
    fun `a card with none of those sections gives nothing, and a card with a page of them is kept whole or not at all`() {
        assertEquals("", PersonaVoice.reminder("just a line\n\nEVERY REPLY\nx", "Gunnar"))
        val big = "HOW I TYPE\n" + "x".repeat(PersonaVoice.MAX_CHARS) + "\n\nYOUR GRAMMAR\nshort"
        val said = PersonaVoice.reminder(big, "Gunnar")
        // the first section does not fit and is left out whole, never cut
        assertFalse(said.contains("xxxx"))
    }
}
