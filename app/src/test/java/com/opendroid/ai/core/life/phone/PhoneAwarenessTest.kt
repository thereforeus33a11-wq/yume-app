package com.opendroid.ai.core.life.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What she is told of her hands and of where things are (1.0.19): read from her state and the screen's real size. */
class PhoneAwarenessTest {

    private val area = HumanMotion.Area(1080, 2520)

    @Test
    fun `her body is said as it is`() {
        val said = PhoneAwareness.bodyLines(MotorModel.Body(fatigue = 0.9, hurry = 0.5, familiarity = 0.0), area, 12, 3)
        assertTrue(said.contains("worn out"))
        assertTrue(said.contains("running short"))
        assertTrue(said.contains("new to your hands"))
        assertTrue(said.contains("12 min in"))
        assertTrue(said.contains("mm"))
        val rested = PhoneAwareness.bodyLines(MotorModel.Body(), area, 1, 500)
        assertTrue(rested.contains("rested") && rested.contains("your thumb knows this app"))
    }

    @Test
    fun `a place on the screen is said from its real position and the thumb's reach`() {
        assertEquals("lower right, in reach", PhoneAwareness.zone(Box(800, 2100, 1000, 2300), area))
        assertTrue(PhoneAwareness.zone(Box(20, 100, 200, 250), area).contains("upper left, needs a shift of your hand"))
        assertTrue(PhoneAwareness.zone(Box(440, 1200, 640, 1320), area).startsWith("middle"))
    }
}
