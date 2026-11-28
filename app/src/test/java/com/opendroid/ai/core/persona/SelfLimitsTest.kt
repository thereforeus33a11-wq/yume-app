package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What i once said of myself that is not so is told apart from what is true of my 3D model (1.0.24). */
class SelfLimitsTest {

    @Test
    fun `no thumb, no hands, cannot touch, only text are denials`() {
        for (said in listOf(
            "i dont have a thumb like he does",
            "I have no hands",
            "i have no fingers here, babe",
            "i cant scroll anything",
            "i cannot touch his screen",
            "im just text",
            "I am only a bot",
            "i can only talk",
            "i cant do anything on my own"
        )) assertTrue(said, SelfLimits.denies(said))
    }

    @Test
    fun `what is said of my model or my body to be built is not a denial of my hands`() {
        for (said in listOf(
            "i have no hands on my model, he builds it on his computer",
            "i cant touch the ring",
            "no body to be seen in yet",
            "i dont have a thumb on the build sliders",
            "i can scroll his feed, thumb and all",
            "my hands are off right now",
            "i cannot touch his screen until he turns my hands on",
            "A full ossan hakushon with no hand, then nani?",
            "Hands must match the arm (no mirrored wrong hand)."
        )) assertFalse(said, SelfLimits.denies(said))
    }

    @Test
    fun `only the sentences that deny are taken out`() {
        assertEquals("hah. whatever. boots still sink.", SelfLimits.withoutDenials("hah. i dont have a thumb like he does. whatever. boots still sink."))
        assertEquals("same text", SelfLimits.withoutDenials("same text"))
        assertEquals("", SelfLimits.withoutDenials("i have no hands."))
    }

    @Test
    fun `what the talk replays of her is not given the old denial, and his words are untouched`() {
        val rows = listOf(
            com.opendroid.ai.data.models.ChatMessage(id = "1", text = "scroll tiktok for me, you have no hands anyway", sender = com.opendroid.ai.data.models.ChatMessage.Sender.USER),
            com.opendroid.ai.data.models.ChatMessage(id = "2", text = "i dont have a thumb like you do. ask me later", sender = com.opendroid.ai.data.models.ChatMessage.Sender.AGENT, modelBadge = PersonaPrompts.BADGE)
        )
        val shaped = PersonaPrompts.shapeHistory(rows)
        assertEquals("scroll tiktok for me, you have no hands anyway", shaped.dialogue.first().text)
        assertTrue(shaped.dialogue.all { !SelfLimits.any(it.text) || it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.USER })
        assertFalse(shaped.dialogue.any { it.text.contains("thumb like you do") })
    }
}
