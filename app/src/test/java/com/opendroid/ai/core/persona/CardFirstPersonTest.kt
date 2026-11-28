package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A saved card in the second person goes to her first person (1.0.24): perspective only, nothing else. */
class CardFirstPersonTest {

    @Test
    fun `you becomes i or me, your becomes my, and nothing else moves`() {
        val old = "You are Yume. Your voice is blunt. He tells you what he wants and you do not flatter him. Keep it to yourself."
        assertEquals("I am Yume. My voice is blunt. He tells me what he wants and i do not flatter him. Keep it to myself.", CardFirstPerson.convert(old))
    }

    @Test
    fun `a text already in her first person is left exactly as it is`() {
        val mine = "I am Yume Kisaragi. My hands are on his phone. He is the one building me.\nNo thank you."
        assertEquals(mine, CardFirstPerson.convert(mine))
        assertFalse(CardFirstPerson.needsConversion(mine))
    }

    @Test
    fun `a card with the stock second person headings is only stock`() {
        assertTrue(CardFirstPerson.stockOnly("WHAT YOU ARE\nyou are a gyaru\n\nGIRL YOU USED TO BE\nyou were quiet"))
        assertFalse(CardFirstPerson.stockOnly("WHAT I AM\ni am a gyaru"))
        assertEquals("WHAT I AM", CardFirstPerson.convert("WHAT YOU ARE"))
    }
}
