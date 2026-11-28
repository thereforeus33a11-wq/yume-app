package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.phone.MotorModel.Body
import com.opendroid.ai.core.life.phone.MotorModel.Noise
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot

/**
 * The motor model (1.0.19): it follows the laws it is built on, the same state always gives the same movement, an error
 * grows with fatigue and shrinks with practice, and nothing in it varies for show.
 */
class MotorModelTest {

    @org.junit.Before
    fun gripRight() { Grip.hand = Hand.RIGHT; Grip.folded = null; Grip.dominantBusy = false }

    @org.junit.After
    fun gripBack() { Grip.hand = Grip.DOMINANT; Grip.folded = null; Grip.dominantBusy = false }

    private val area = HumanMotion.Area(1080, 2520)
    private val small = Box(400, 1000, 400 + 115, 1000 + 115)   // about 7 mm

    private fun mean(body: Body, seeds: Int = 3_000, target: Box = small): Double {
        // One reach only (hurry 1 allows one submovement): the endpoint error of the first reach.
        val b = body.copy(hurry = 1.0)
        return (0 until seeds).map { seed ->
            val a = MotorModel.aim(area, target, MotorModel.rest(area), b, Noise.of(Random(seed.toLong())))
            hypot(a.dxMm, a.dyMm)
        }.average()
    }

    @Test
    fun `fitts - a longer reach and a narrower target each take longer`() {
        val b = Body()
        assertTrue(MotorModel.movementSeconds(60.0, 8.0, b) > MotorModel.movementSeconds(20.0, 8.0, b))
        assertTrue(MotorModel.movementSeconds(40.0, 4.0, b) > MotorModel.movementSeconds(40.0, 12.0, b))
        // and by the law's own form: index of difficulty log2(D/W + 1)
        val expected = (MotorModel.FITTS_A + MotorModel.FITTS_B * (Math.log(40.0 / 8.0 + 1) / Math.log(2.0)))
        assertEquals(expected, MotorModel.movementSeconds(40.0, 8.0, b), 1e-9)
    }

    @Test
    fun `the endpoint spread is signal dependent - a faster reach is less exact`() {
        val b = Body()
        assertTrue(MotorModel.endpointSd(600.0, b) > MotorModel.endpointSd(200.0, b))
        assertEquals(MotorModel.SD0_MM + MotorModel.SD_PER_SPEED * 200.0, MotorModel.endpointSd(200.0, b), 1e-9)
        // hurry shortens the movement, so raises its speed, so its spread
        val rested = MotorModel.movementSeconds(50.0, 8.0, Body())
        val rushed = MotorModel.movementSeconds(50.0, 8.0, Body(hurry = 1.0))
        assertTrue(rushed < rested)
        assertTrue(MotorModel.endpointSd(MotorModel.peakSpeed(50.0, rushed), Body(hurry = 1.0)) > MotorModel.endpointSd(MotorModel.peakSpeed(50.0, rested), Body()))
    }

    @Test
    fun `sleep pressure rises with the hours awake and starts higher after a short sleep (two-process model)`() {
        val h = 3_600_000L
        val rested = MotorModel.fatigue(0, 8 * h)
        assertTrue(MotorModel.fatigue(8 * h, 8 * h) > rested)
        assertTrue(MotorModel.fatigue(16 * h, 8 * h) > MotorModel.fatigue(8 * h, 8 * h))
        assertTrue(MotorModel.fatigue(8 * h, 4 * h) > MotorModel.fatigue(8 * h, 8 * h))
        for (awake in listOf(0L, 5 * h, 30 * h, 100 * h)) for (slept in listOf(0L, 3 * h, 8 * h, 12 * h)) {
            val f = MotorModel.fatigue(awake, slept)
            assertTrue("$f", f in 0.0..1.0)
        }
    }

    @Test
    fun `practice grows with what she has done in an app and saturates`() {
        assertEquals(0.0, MotorModel.familiarity(0), 1e-12)
        assertTrue(MotorModel.familiarity(50) > MotorModel.familiarity(10))
        assertTrue(MotorModel.familiarity(2_000) > 0.99)
        assertTrue(MotorModel.familiarity(100_000) <= 1.0)
    }

    @Test
    fun `the same state on the same screen gives the same movement`() {
        val body = Body(fatigue = 0.4, familiarity = 0.3, hurry = 0.2)
        val a = MotorModel.aim(area, small, MotorModel.rest(area), body, Noise.of(Random(11)))
        val b = MotorModel.aim(area, small, MotorModel.rest(area), body, Noise.of(Random(11)))
        assertEquals(a, b)
        val none1 = MotorModel.aim(area, small, MotorModel.rest(area), body, Noise.NONE)
        val none2 = MotorModel.aim(area, small, MotorModel.rest(area), body, Noise.NONE)
        assertEquals(none1, none2)
        val s1 = MotorModel.swipe(area, true, 60.0, body, Noise.NONE)
        val s2 = MotorModel.swipe(area, true, 60.0, body, Noise.NONE)
        assertEquals(s1, s2)
        val t1 = MotorModel.typing("hello there", Box(0, 1500, 1080, 2520), area, body, Noise.of(Random(5)))
        val t2 = MotorModel.typing("hello there", Box(0, 1500, 1080, 2520), area, body, Noise.of(Random(5)))
        assertEquals(t1, t2)
    }

    @Test
    fun `without motor noise a tap lands on a small target every time and the only offsets are the systematic ones`() {
        repeat(50) { i ->
            val target = Box(100 + i * 12, 600 + i * 20, 100 + i * 12 + 120, 600 + i * 20 + 120)
            val a = MotorModel.aim(area, target, MotorModel.rest(area), Body(), Noise.NONE)
            assertTrue("inside at $i", a.inside)
            assertEquals(1, a.submovements)
            // the pad lands a little low (parallax) and a reach stops a little short, nothing else
            assertTrue(a.dyMm > 0 || a.distMm * MotorModel.UNDERSHOOT > 0)
        }
    }

    @Test
    fun `error grows with fatigue`() {
        val rested = mean(Body(fatigue = 0.0))
        val tired = mean(Body(fatigue = 0.9))
        assertTrue("rested $rested tired $tired", tired > rested * 1.2)
    }

    @Test
    fun `error shrinks with familiarity`() {
        val new = mean(Body(familiarity = 0.0))
        val known = mean(Body(familiarity = 1.0))
        assertTrue("new $new known $known", known < new * 0.9)
    }

    @Test
    fun `a tired hand misses a small target more and takes longer to land`() {
        fun misses(f: Double) = (0 until 3_000).count { seed ->
            !MotorModel.aim(area, small, MotorModel.rest(area), Body(fatigue = f, hurry = 1.0), Noise.of(Random(seed.toLong()))).inside
        }
        assertTrue(misses(0.9) > misses(0.0))
        val seconds = { f: Double -> MotorModel.aim(area, small, MotorModel.rest(area), Body(fatigue = f), Noise.NONE).millis }
        assertTrue(seconds(0.9) > seconds(0.0))
    }

    @Test
    fun `a reach beyond the thumb's comfort needs the hand shifted, which costs time`() {
        val near = Box(700, 1900, 800, 2000)
        val far = Box(20, 80, 120, 180)
        assertFalse(MotorModel.needsRegrip(area, HumanMotion.Point(near.centerX, near.centerY)))
        assertTrue(MotorModel.needsRegrip(area, HumanMotion.Point(far.centerX, far.centerY)))
        val a = MotorModel.aim(area, far, MotorModel.rest(area), Body(), Noise.NONE)
        assertTrue(a.regrip)
        assertTrue(a.millis > (MotorModel.REGRIP_SECONDS * 1000).toLong())
    }

    @Test
    fun `the thumb cannot swipe up past its reach and the stroke is cut`() {
        val s = MotorModel.swipe(area, true, 140.0, Body(), Noise.NONE)
        assertTrue(s.reachLimited)
        assertTrue(s.actualMm < 140.0)
        val short = MotorModel.swipe(area, true, 40.0, Body(), Noise.NONE)
        assertFalse(short.reachLimited)
        assertEquals(40.0, short.actualMm, 1.0)
        // every point of every stroke is on the screen
        for (st in listOf(s, short)) for (p in st.touch.points) assertTrue("$p", p.x in 0f..area.width.toFloat() && p.y in 0f..area.height.toFloat())
    }

    @Test
    fun `a swipe follows the thumb's arc and its speed rises then falls (sigma lognormal)`() {
        val s = MotorModel.swipe(area, true, 55.0, Body(), Noise.NONE)
        val pts = s.touch.points
        val chord = hypot((pts.last().x - pts.first().x).toDouble(), (pts.last().y - pts.first().y).toDouble())
        val bent = pts.maxOf { p ->
            val a = pts.first(); val b = pts.last()
            kotlin.math.abs((b.x - a.x).toDouble() * (a.y - p.y) - (a.x - p.x).toDouble() * (b.y - a.y)) / chord
        }
        assertTrue("an arc, not a ruler line: $bent", bent > 0.5)
        val steps = s.touch.parts.map { it.length / it.durationMillis }
        val peak = steps.indices.maxByOrNull { steps[it] }!!
        assertTrue("peak speed in the middle parts", peak in 1 until steps.size - 1)
        assertTrue(steps.first() < steps[peak] && steps.last() < steps[peak])
        // the profile is a distribution function: 0 to 1 and never going back
        var last = 0.0
        for (i in 0..100) {
            val p = MotorModel.profile(i / 100.0)
            assertTrue(p >= last - 1e-12)
            last = p
        }
        assertEquals(0.0, MotorModel.profile(0.0), 1e-12)
        assertEquals(1.0, MotorModel.profile(1.0), 1e-12)
    }

    @Test
    fun `typing presses the real keys - without noise there is no typo, with a tired hand there are`() {
        val kb = Box(0, 1500, 1080, 2520)
        val text = "looking for a good place to eat tonight"
        val clean = MotorModel.typing(text, kb, area, Body(), Noise.NONE)
        assertEquals(text, clean.finalText)
        assertEquals(0, clean.typos)
        fun typos(f: Double, practice: Double) = (0 until 200).sumOf { MotorModel.typing(text, kb, area, Body(fatigue = f, familiarity = practice, hurry = 0.9), Noise.of(Random(it.toLong()))).typos }
        assertTrue(typos(0.9, 0.0) > typos(0.0, 0.0))
        assertTrue(typos(0.0, 1.0) < typos(0.0, 0.0))
    }

    @Test
    fun `a wrong key is noticed after a pause and backspaced, and the text comes out right where she fixed it`() {
        val kb = Box(0, 1500, 1080, 2520)
        val text = "hello there my friend"
        var fixed = 0
        var slower = 0
        for (seed in 0 until 300) {
            val b = Body(fatigue = 0.5, hurry = 0.4)
            val t = MotorModel.typing(text, kb, area, b, Noise.of(Random(seed.toLong())))
            if (t.typos > 0 && t.finalText == text) {
                fixed++
                assertTrue(t.corrections > 0)
                if (t.totalMillis > MotorModel.typing(text, kb, area, b, Noise.NONE).totalMillis) slower++
            }
        }
        assertTrue("fixed $fixed", fixed > 10)
        assertTrue("slower $slower of $fixed", slower >= fixed * 0.9)
    }

    @Test
    fun `reaction time follows Hick's law and her state`() {
        assertTrue(MotorModel.reactionSeconds(24, Body()) > MotorModel.reactionSeconds(3, Body()))
        assertTrue(MotorModel.reactionSeconds(8, Body(fatigue = 0.9)) > MotorModel.reactionSeconds(8, Body()))
        assertTrue(MotorModel.reactionSeconds(8, Body(familiarity = 1.0)) < MotorModel.reactionSeconds(8, Body()))
    }

    @Test
    fun `fewer corrections are afforded in a rush`() {
        assertTrue(MotorModel.corrections(Body(hurry = 0.0)) > MotorModel.corrections(Body(hurry = 1.0)))
        assertEquals(1, MotorModel.corrections(Body(hurry = 1.0)))
    }

    @Test
    fun `capitals go through shift and digits and marks through the symbols layer, each a press of its own`() {
        val area = HumanMotion.Area(1080, 2520, 2.75f)
        val kb = Box(0, 1500, 1080, 2520)
        val keys = MotorModel.Keys(kb)
        val t = MotorModel.typing("Hi 5!", kb, area, Body(), Noise.NONE)
        assertEquals("Hi 5!", t.finalText)
        assertEquals(0, t.typos)
        // shift, h, i, space, ?123, 5, ! : seven presses, every one placed on the keyboard.
        assertEquals(7, t.events.size)
        assertTrue(t.events.all { it.x != null && it.y != null })
        val shiftPress = t.events[0]
        assertEquals(keys.shift.first, shiftPress.x!!, 1.0)
        // The text is unchanged by the key that only changes the layer.
        assertEquals("", shiftPress.text)
        assertEquals("H", t.events[1].text)
        val layerPress = t.events[4]
        assertEquals(keys.layerKey.first, layerPress.x!!, 1.0)
        assertEquals("Hi ", layerPress.text)
        // The five is in the digit row of the symbols layer, above the letters.
        val five = t.events[5]
        assertEquals("Hi 5", five.text)
        assertTrue(five.y!! < keys.space.second)
        assertEquals(keys.place('5')!!.x, five.x!!, 1.0)
        assertEquals(MotorModel.Layer.SYMBOLS, keys.place('!')!!.layer)
    }

    @Test
    fun `every printable key has a layer, and what has none is typed another way`() {
        for (c in "abcxyzABCXYZ 09,.!?@#\$_&-+()/*\"':;") assertTrue(c.toString(), MotorModel.layerOf(c) != null)
        assertEquals(null, MotorModel.layerOf('\u00e9'))
        assertEquals(null, MotorModel.layerOf('~'))
        val kb = Box(0, 1500, 1080, 2520)
        val t = MotorModel.typing("a\u00e9", kb, HumanMotion.Area(1080, 2520, 2.75f), Body(), Noise.NONE)
        assertEquals("a\u00e9", t.finalText)
        assertEquals(null, t.events.last().x)
    }

    @Test
    fun `real typing with digits and capitals still makes and fixes her slips`() {
        val area = HumanMotion.Area(1080, 2520, 2.75f)
        val kb = Box(0, 1500, 1080, 2520)
        var fixed = 0
        for (seed in 0 until 300) {
            val t = MotorModel.typing("Meet at 7, ok?", kb, area, Body(fatigue = 0.5, hurry = 0.4), Noise.of(Random(seed.toLong())))
            if (t.typos > 0 && t.finalText == "Meet at 7, ok?") fixed++
        }
        assertTrue("fixed $fixed", fixed > 5)
    }
}
