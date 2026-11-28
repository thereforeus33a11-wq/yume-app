package com.opendroid.ai.core.life.phone

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Her hold (1.0.25): one dominant hand, either hand possible, and the fold of the phone changes the hold. */
class GripTest {

    @Before @After
    fun reset() { Grip.hand = Grip.DOMINANT; Grip.folded = null; Grip.dominantBusy = false }

    @Test
    fun `she leans on the dominant hand and swaps when it is busy or tired`() {
        assertEquals(Grip.DOMINANT, Grip.choose(dominantBusy = false, fatigue = 0.1))
        assertEquals(Grip.DOMINANT.other, Grip.choose(dominantBusy = true, fatigue = 0.1))
        assertEquals(Grip.DOMINANT.other, Grip.choose(dominantBusy = false, fatigue = Grip.TIRED_SWAP))
        Grip.dominantBusy = true
        Grip.settle(0.0)
        assertEquals(Grip.DOMINANT.other, Grip.hand)
        Grip.dominantBusy = false
        Grip.settle(0.0)
        assertEquals(Grip.DOMINANT, Grip.hand)
    }

    @Test
    fun `a shut phone is one hand and an open one is held with two, the far half by the other thumb`() {
        assertFalse(Grip.twoHanded(true))
        assertFalse(Grip.twoHanded(null))
        assertTrue(Grip.twoHanded(false))
        assertEquals(Hand.LEFT, Grip.forTarget(0.9, holding = Hand.LEFT, twoHanded = false))
        assertEquals(Hand.RIGHT, Grip.forTarget(0.9, holding = Hand.LEFT, twoHanded = true))
        assertEquals(Hand.LEFT, Grip.forTarget(0.1, holding = Hand.RIGHT, twoHanded = true))
    }

    @Test
    fun `the motor model pivots from the hand that holds the phone`() {
        val area = HumanMotion.Area(1080, 2520)
        val l = MotorModel.pivot(area, Hand.LEFT)
        val r = MotorModel.pivot(area, Hand.RIGHT)
        assertTrue(l.x < r.x)
    }

    @Test
    fun `her line says which hand`() {
        assertTrue(Grip.line(Hand.LEFT).contains("left hand"))
        assertTrue(Grip.line(Hand.RIGHT).contains("right hand"))
    }
}
