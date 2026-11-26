package com.opendroid.ai.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordMatcherTest {

    @Test
    fun `stock phrases still wake the app`() {
        val phrases = WakeWordMatcher.resolve("", personaEnabled = false)
        assertEquals(WakeWordMatcher.STOCK_PHRASES, phrases)
        assertTrue(WakeWordMatcher.matches("hey OpenDroid what time is it", phrases))
        assertTrue(WakeWordMatcher.matches("Open  Droid", phrases))
        assertFalse(WakeWordMatcher.matches("open the door", phrases))
    }

    @Test
    fun `persona phrases are added in front of the stock ones`() {
        val phrases = WakeWordMatcher.resolve("  ", personaEnabled = true)
        assertTrue(WakeWordMatcher.matches("Hey Yume", phrases))
        assertTrue(WakeWordMatcher.matches("ok yumi", phrases))
        assertTrue(WakeWordMatcher.matches("opendroid", phrases))
    }

    @Test
    fun `the bare name inside ordinary speech does not wake it`() {
        val phrases = WakeWordMatcher.resolve("", personaEnabled = true)
        assertFalse(WakeWordMatcher.matches("you may want to sit down", phrases))
        assertFalse(WakeWordMatcher.matches("it is between you and me", phrases))
        // Someone else talking, or a message being read aloud, must not wake it either.
        assertFalse(WakeWordMatcher.matches("hey, you may want to call me back", phrases))
        assertFalse(WakeWordMatcher.matches("hey you me and sam should meet", phrases))
        assertFalse(WakeWordMatcher.matches("hey u may be right", phrases))
    }

    @Test
    fun `a phrase counts only where it stands as whole words`() {
        val phrases = listOf("hey yume", "you may")
        assertTrue(WakeWordMatcher.matches("hey yume", phrases))
        assertTrue(WakeWordMatcher.matches("so, hey yume, lights", phrases))
        assertTrue(WakeWordMatcher.matches("Hey Yume!", phrases))
        // The same letters inside longer words are someone else's sentence.
        assertFalse(WakeWordMatcher.matches("they yumeko called", phrases))
        assertFalse(WakeWordMatcher.matches("hey yumeko", phrases))
        assertFalse(WakeWordMatcher.matches("thank you maybe later", phrases))
        assertTrue(WakeWordMatcher.matches("thank you. you may go", phrases))
        // A later whole occurrence still counts after an earlier partial one.
        assertTrue(WakeWordMatcher.matches("hey yumeko said hey yume", phrases))
        assertFalse(WakeWordMatcher.matches("openDroidish", WakeWordMatcher.STOCK_PHRASES))
        assertFalse(WakeWordMatcher.matches("reopendroid", WakeWordMatcher.STOCK_PHRASES))
    }

    @Test
    fun `his own phrases are added to the built-in ones, never put in their place`() {
        val phrases = WakeWordMatcher.resolve("Computer, hey  jarvis;\nok", personaEnabled = true)
        assertEquals(WakeWordMatcher.PERSONA_PHRASES + WakeWordMatcher.STOCK_PHRASES + listOf("computer", "hey jarvis"), phrases)
        assertTrue(WakeWordMatcher.matches("Hey Jarvis lights", phrases))
        // Adding a spelling cannot leave the phone deaf to her name.
        assertTrue(WakeWordMatcher.matches("hey yume", phrases))
        assertTrue(WakeWordMatcher.matches("opendroid", phrases))

        val stock = WakeWordMatcher.resolve("computer", personaEnabled = false)
        assertEquals(WakeWordMatcher.STOCK_PHRASES + "computer", stock)
        // One he enters that is already built in is not listed twice.
        assertEquals(
            WakeWordMatcher.PERSONA_PHRASES + WakeWordMatcher.STOCK_PHRASES,
            WakeWordMatcher.resolve("Hey Yume, opendroid", personaEnabled = true)
        )
    }

    @Test
    fun `a phrase of his own needs two words or at least five letters`() {
        assertEquals(
            listOf("you may", "yumei", "hey yu", "computer"),
            WakeWordMatcher.parse("yum, ok, you may, yume, yumei, hey yu, a b, computer, 12345, ,")
                .filterNot { it == "a b" }
        )
        // Two words pass however short; one word needs five letters, and digits are not letters.
        assertTrue(WakeWordMatcher.parse("a b").isNotEmpty())
        assertTrue(WakeWordMatcher.parse("yume").isEmpty())
        assertTrue(WakeWordMatcher.parse("12345").isEmpty())
        assertEquals(5, WakeWordMatcher.MIN_SINGLE_WORD_LETTERS)
        // "yum" can therefore never be heard in "yummy".
        assertFalse(WakeWordMatcher.matches("that was yummy", WakeWordMatcher.resolve("yum", personaEnabled = true)))
    }

    @Test
    fun `blank input never matches`() {
        assertFalse(WakeWordMatcher.matches("", WakeWordMatcher.STOCK_PHRASES))
        assertFalse(WakeWordMatcher.matches("hello", emptyList()))
    }
}
