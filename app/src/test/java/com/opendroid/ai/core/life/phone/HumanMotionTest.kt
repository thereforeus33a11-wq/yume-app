package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.phone.MotorModel.Body
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** How her finger moves, as [HumanMotion] turns the motor model into touches: safety first, then the model's consequences. */
class HumanMotionTest {

    @org.junit.Before
    fun gripRight() { Grip.hand = Hand.RIGHT; Grip.folded = null; Grip.dominantBusy = false }

    @org.junit.After
    fun gripBack() { Grip.hand = Grip.DOMINANT; Grip.folded = null; Grip.dominantBusy = false }

    private val area = HumanMotion.Area(1080, 2520)
    private fun motion(seed: Long = 7) = HumanMotion(Random(seed))

    @Test
    fun `a press never comes down on a control kept off, at any body and any noise`() {
        val target = Box(300, 1000, 780, 1300)
        val like = Box(560, 1220, 700, 1290)
        val bodies = listOf(Body(), Body(fatigue = 1.0), Body(hurry = 1.0), Body(fatigue = 0.5, arousal = 1.0, lowMood = 1.0), Body(familiarity = 1.0))
        var pressed = 0
        for (seed in 0 until 400) for (b in bodies) {
            val p = motion(seed.toLong()).press(area, target, b, listOf(like)) ?: continue
            pressed++
            val margin = HumanMotion.KEEP_OFF_DP * area.pxPerDp
            val x = p.touch.start.x
            val y = p.touch.start.y
            val on = x >= like.left - margin && x <= like.right + margin && y >= like.top - margin && y <= like.bottom + margin
            assertFalse("seed $seed $b at $x,$y", on)
        }
        assertEquals(400 * bodies.size, pressed)
    }

    @Test
    fun `a blocked spot is never pressed, a miss on dead space may be`() {
        val target = Box(300, 1000, 480, 1120)
        val other = Box(500, 1000, 700, 1120)
        for (seed in 0 until 300) {
            val p = motion(seed.toLong()).press(area, target, Body(fatigue = 1.0, hurry = 1.0), emptyList(), blocked = { x, y -> other.contains(x, y) })
            if (p != null) assertFalse(other.contains(p.touch.start.x.toDouble(), p.touch.start.y.toDouble()))
        }
        // where every spot of the target is blocked, nothing is pressed
        assertNull(motion().press(area, target, Body(), emptyList(), blocked = { _, _ -> true }))
    }

    @Test
    fun `without noise the same body makes the same scroll every time`() {
        val m = HumanMotion(noise = MotorModel.Noise.NONE)
        val a = m.scroll(area, true, HisApps.Shape.FEED, Body(fatigue = 0.3))
        val b = m.scroll(area, true, HisApps.Shape.FEED, Body(fatigue = 0.3))
        assertEquals(a, b)
    }

    @Test
    fun `a scroll is what the model says - one stroke on the thumb's arc, short of a page turn it reports short`() {
        val m = HumanMotion(noise = MotorModel.Noise.NONE)
        val feed = m.scroll(area, true, HisApps.Shape.FEED, Body())
        assertEquals(1, feed.touches.size)
        assertTrue(feed.strokes.single().actualMm > 40)
        assertTrue(feed.quirks.isEmpty())
        // a bit is short on purpose: it is not a failure
        val bit = m.scroll(area, true, HisApps.Shape.FEED, Body(), bit = true)
        assertTrue(bit.strokes.single().actualMm < feed.strokes.single().actualMm)
        // down the screen and up it are opposite strokes
        val up = m.scroll(area, false, HisApps.Shape.FEED, Body())
        assertTrue(up.touches.single().end.y > up.touches.single().start.y)
        assertTrue(feed.touches.single().end.y < feed.touches.single().start.y)
    }

    @Test
    fun `she picks among more things more slowly and a rested practised hand is quicker to choose`() {
        val m = HumanMotion(noise = MotorModel.Noise.NONE)
        assertTrue(m.lead(Body(), 24).waitMillis > m.lead(Body(), 3).waitMillis)
        assertTrue(m.lead(Body(fatigue = 1.0), 8).waitMillis > m.lead(Body(familiarity = 1.0), 8).waitMillis)
    }

    @Test
    fun `reading takes longer when tired and less in a hurry, and longer for Japanese`() {
        val m = HumanMotion(noise = MotorModel.Noise.NONE)
        assertTrue(m.reading(120, 0.0, Body(fatigue = 1.0)) > m.reading(120, 0.0, Body()))
        assertTrue(m.reading(120, 0.0, Body(hurry = 1.0)) < m.reading(120, 0.0, Body()))
        assertTrue(m.reading(120, 1.0, Body()) > m.reading(120, 0.0, Body()))
    }

    @Test
    fun `a tap has a plan with a choice, then a press that records how it came`() {
        val plan = motion().tap(area, Box(300, 1000, 780, 1300), Body())
        assertNotNull(plan)
        assertNotNull(plan!!.aim)
        assertEquals(1, plan.touches.size)
        assertTrue(plan.waitMillis > 0)
    }

    @Test
    fun `a touch never starts where the phone starts its assistant or its shade`() {
        fun swipe(x: Float, y: Float) = HumanMotion.Touch(listOf(HumanMotion.Part(listOf(HumanMotion.Point(x, y), HumanMotion.Point(x, y - 600f)), 200)))
        val corner = swipe(40f, 2500f)
        assertTrue(HumanMotion.startsOnGestureEdge(corner, 1080, 2520))
        val moved = HumanMotion.clearOfGestureEdges(corner, 1080, 2520)
        assertTrue(!HumanMotion.startsOnGestureEdge(moved, 1080, 2520))
        assertEquals(corner.parts[0].points[1].y - corner.start.y, moved.parts[0].points[1].y - moved.start.y, 0.01f)
        val top = swipe(500f, 3f)
        assertTrue(!HumanMotion.startsOnGestureEdge(HumanMotion.clearOfGestureEdges(top, 1080, 2520), 1080, 2520))
        val ordinary = swipe(540f, 1800f)
        assertEquals(ordinary, HumanMotion.clearOfGestureEdges(ordinary, 1080, 2520))
    }
}
