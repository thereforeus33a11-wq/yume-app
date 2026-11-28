package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDeliveryTest {

    @Test
    fun `resting she speaks at her normal pace`() {
        assertEquals(1f, VoiceDelivery.paceFactor(0.3, 0.0), 0.0001f)
    }

    @Test
    fun `keyed up and glad is quicker and low is slower, inside the bounds`() {
        val hyped = VoiceDelivery.paceFactor(1.0, 1.0)
        val low = VoiceDelivery.paceFactor(0.0, -1.0)
        assertTrue(hyped > 1.08f && hyped <= VoiceDelivery.MAX_FACTOR)
        assertTrue(low < 0.94f && low >= VoiceDelivery.MIN_FACTOR)
    }

    @Test
    fun `the same feeling gives the same pace so a line made ahead matches the line said`() {
        assertEquals(VoiceDelivery.paceFactor(0.62, 0.31), VoiceDelivery.paceFactor(0.62, 0.31), 0f)
        assertEquals(VoiceDelivery.paceFactor(0.601, 0.2), VoiceDelivery.paceFactor(0.604, 0.2), 0f)
    }

    @Test
    fun `without a source she is at her pace and the speed he set stands`() {
        VoiceDelivery.source = null
        assertEquals(1f, VoiceDelivery.pace(), 0f)
        assertEquals(1.1f, VoiceDelivery.applied(1.1f), 0f)
        assertEquals(0.88f, VoiceDelivery.applied(1.0f, 0.88f), 0.0001f)
    }
}
