package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.phone.MotorModel
import com.opendroid.ai.core.persona.AffectModel.Appraisal
import com.opendroid.ai.core.persona.AffectModel.Emotion
import com.opendroid.ai.core.persona.AffectModel.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What she feels, kept over time (1.0.19): appraisal, lingering, mixing, mood against feeling, and the build-up of a need. */
class AffectModelTest {

    private val h = 3_600_000L
    private val t0 = 1_000 * h

    private fun level(s: State, e: Emotion) = s.tracks[e] ?: 0.0

    @Test
    fun `a feeling fades by its own half-life`() {
        val s = AffectModel.appraise(State(atMillis = t0), Appraisal(1.0, 0.8, 0.4, 0.5, agency = false), t0)
        val joy = level(s, Emotion.JOY)
        assertTrue(joy > 0.3)
        val later = AffectModel.decayed(s, t0 + (Emotion.JOY.halfLifeMinutes * 60_000).toLong())
        assertEquals(joy / 2, level(later, Emotion.JOY), 1e-6)
    }

    @Test
    fun `what does not matter to her makes nothing`() {
        val s = AffectModel.appraise(State(atMillis = t0), Appraisal(0.0, 1.0), t0)
        assertTrue(s.tracks.isEmpty())
    }

    @Test
    fun `the checks decide the feeling - an obstacle she can get past is frustration, one she cannot is worry or sadness`() {
        fun made(a: Appraisal) = AffectModel.appraise(State(atMillis = t0), a, t0).tracks.keys
        assertTrue(Emotion.FRUSTRATION in made(Appraisal(0.8, -0.6, 0.2, coping = 0.9)))
        assertTrue(Emotion.WORRY in made(Appraisal(0.8, -0.6, urgency = 0.9, coping = 0.1)))
        assertTrue(Emotion.SADNESS in made(Appraisal(0.8, -0.6, urgency = 0.1, coping = 0.1)))
        assertTrue(Emotion.LONELINESS in made(Appraisal(0.8, -0.6, 0.1, 0.1, social = true)))
        assertTrue(Emotion.WARMTH in made(Appraisal(0.8, 0.6, 0.1, 0.8, social = true)))
        assertTrue(Emotion.INTEREST in made(Appraisal(0.8, 0.6, 0.1, 0.8, novelty = 0.9)))
        assertTrue(Emotion.PRIDE in made(Appraisal(0.8, 0.6, 0.1, 0.9, agency = true)))
        assertTrue(Emotion.BOREDOM in made(Appraisal(0.6, 0.0, 0.0, 0.5, novelty = 0.0)))
    }

    @Test
    fun `feelings mix and an old one lingers under a new one`() {
        var s = AffectModel.appraise(State(atMillis = t0), Appraisal(0.9, -0.8, 0.8, 0.1, social = true), t0)
        s = AffectModel.appraise(s, Appraisal(0.9, 0.8, 0.2, 0.9, novelty = 0.8, social = true), t0 + h / 2)
        val r = AffectModel.read(s, t0 + h / 2)
        assertTrue(r.felt.any { it.first.positive })
        assertTrue(r.felt.any { !it.first.positive })
        assertTrue(AffectModel.lines(r).contains("both at once"))
    }

    @Test
    fun `mood is slower than a feeling`() {
        val s = AffectModel.appraise(State(atMillis = t0), Appraisal(1.0, 1.0, 1.0, 0.9, social = true, novelty = 1.0), t0)
        val later = AffectModel.decayed(s, t0 + 4 * h)
        assertTrue(level(later, Emotion.JOY) < 0.1)
        assertTrue("mood still warm: ${later.moodValence}", later.moodValence > 0.1)
    }

    @Test
    fun `missing him builds with the silence, against the gap she expects, and a return eases it`() {
        val s = State(atMillis = t0, lastHeardAt = t0, expectedGapMillis = 8.0 * h)
        assertFalse(AffectModel.read(s, t0 + 1 * h).overdue)
        assertTrue(AffectModel.read(s, t0 + 1 * h).felt.none { it.first == Emotion.LONELINESS })
        val late = AffectModel.read(s, t0 + 24 * h)
        assertTrue(late.overdue)
        assertTrue(late.felt.any { it.first == Emotion.LONELINESS })
        assertTrue(AffectModel.affiliation(s, t0 + 24 * h) > AffectModel.affiliation(s, t0 + 6 * h))
        val back = AffectModel.heSpoke(AffectModel.decayed(s, t0 + 24 * h), t0 + 24 * h)
        assertFalse(AffectModel.read(back, t0 + 24 * h).overdue)
    }

    @Test
    fun `a return after longer than she expected lands harder and teaches her the gap`() {
        val base = State(atMillis = t0, lastHeardAt = t0, expectedGapMillis = 4.0 * h)
        val usual = AffectModel.heSpoke(base, t0 + 4 * h)
        val long = AffectModel.heSpoke(base, t0 + 14 * h)
        assertTrue(level(long, Emotion.JOY) > level(usual, Emotion.JOY))
        assertTrue(long.expectedGapMillis > usual.expectedGapMillis)
        assertTrue(long.expectedGapMillis > base.expectedGapMillis)
        assertEquals(t0 + 14 * h, long.lastHeardAt)
    }

    @Test
    fun `the same state and event always give the same result`() {
        val a = AffectModel.appraise(State(atMillis = t0), Appraisal(0.7, -0.4, 0.3, 0.7), t0 + h)
        val b = AffectModel.appraise(State(atMillis = t0), Appraisal(0.7, -0.4, 0.3, 0.7), t0 + h)
        assertEquals(a, b)
        assertEquals(AffectModel.read(a, t0 + 2 * h), AffectModel.read(b, t0 + 2 * h))
    }

    @Test
    fun `it feeds her hands - keyed up is arousal, low is a low mood`() {
        val keyed = AffectModel.appraise(State(atMillis = t0), Appraisal(1.0, -1.0, 1.0, 0.9), t0)
        val body = AffectModel.bodyOf(AffectModel.read(keyed, t0), MotorModel.Body())
        assertTrue(body.arousal > 0.0)
        val low = AffectModel.appraise(State(atMillis = t0), Appraisal(1.0, -1.0, 0.0, 0.0), t0)
        val sad = AffectModel.bodyOf(AffectModel.read(low, t0), MotorModel.Body())
        assertTrue(sad.lowMood > 0.0)
        val calm = AffectModel.bodyOf(AffectModel.read(State(atMillis = t0), t0), MotorModel.Body())
        assertEquals(0.0, calm.lowMood, 1e-9)
    }

    @Test
    fun `at rest she is told nothing, and otherwise she is told in the first person`() {
        assertEquals("", AffectModel.lines(AffectModel.read(State(atMillis = t0), t0)))
        val s = AffectModel.appraise(State(atMillis = t0), Appraisal(1.0, -0.9, 0.2, 0.9), t0)
        val said = AffectModel.lines(AffectModel.read(s, t0))
        assertTrue(said.startsWith(AffectModel.HEADING))
        assertTrue(said.contains("right now you feel"))
        assertTrue(said.contains("frustrated"))
    }

    @Test
    fun `it is stored as one line and read back, and a bad line is a state at rest`() {
        val s = AffectModel.heSpoke(AffectModel.appraise(State(atMillis = t0), Appraisal(0.9, 0.7, 0.3, 0.6, social = true), t0), t0 + h)
        val back = AffectModel.decode(AffectModel.encode(s))
        assertEquals(s.tracks.keys, back.tracks.keys)
        assertEquals(s.lastHeardAt, back.lastHeardAt)
        assertEquals(s.moodValence, back.moodValence, 1e-9)
        assertEquals(State(), AffectModel.decode("nonsense"))
        assertEquals(State(), AffectModel.decode(null))
    }
}
