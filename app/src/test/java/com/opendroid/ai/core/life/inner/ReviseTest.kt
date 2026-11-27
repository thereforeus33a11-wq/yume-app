package com.opendroid.ai.core.life.inner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviseTest {

    @Test
    fun `the page gives her her own draft and her own reason, and no wording of what to say`() {
        val page = InnerSpeech.revisePage("  hey. you there  ", "it came out stronger or flatter than you are", answering = false)
        assertTrue(page.contains("hey. you there"))
        assertTrue(page.contains("it came out stronger or flatter than you are"))
        assertTrue(page.contains("on your own, to say to him"))
        assertTrue(InnerSpeech.revisePage("x", "y", answering = true).contains("in answer to him"))
        // Nothing in the system text or the page says what the line should be about.
        assertFalse((InnerSpeech.REVISE_SYSTEM + page).contains("polite"))
        assertTrue(InnerSpeech.REVISE_SYSTEM.contains("the line only"))
    }

    @Test
    fun `what she writes again is what she sends, and only a failed answer falls back to the draft`() {
        assertEquals("ok fine", InnerSpeech.readRevision("  ok fine \n", cutOff = false, draft = "ORIGINAL"))
        assertEquals("ORIGINAL", InnerSpeech.readRevision("", cutOff = false, draft = "ORIGINAL"))
        assertEquals("ORIGINAL", InnerSpeech.readRevision(null, cutOff = false, draft = "ORIGINAL"))
        assertEquals("ORIGINAL", InnerSpeech.readRevision("half a li", cutOff = true, draft = "ORIGINAL"))
        // No judgement of what the line says: whatever she wrote goes.
        assertEquals("anything at all", InnerSpeech.readRevision("anything at all", cutOff = false, draft = "ORIGINAL"))
    }
}
