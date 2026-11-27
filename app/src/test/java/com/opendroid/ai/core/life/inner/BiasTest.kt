package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.life.inner.Bias.Lean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ways her choices lean with how she feels: each is a plain function of her state, in the direction the research says. */
class BiasTest {

    private val calm = Bias.Mind()

    @Test
    fun `the same state always gives the same lean`() {
        val m = Bias.Mind(valence = -0.3, arousal = 0.7, fatigue = 0.4, boredom = 0.5, fedUp = 0.6, social = 0.2)
        repeat(5) {
            assertEquals(Bias.leans(m), Bias.leans(m.copy()))
            assertEquals(Bias.temperature(m), Bias.temperature(m.copy()), 0f)
            assertEquals(Bias.typingMillis(40, m), Bias.typingMillis(40, m.copy()))
            assertEquals(Bias.walksAway(m, 6, 4.0, 0.1, 0.0), Bias.walksAway(m.copy(), 6, 4.0, 0.1, 0.0))
        }
    }

    @Test
    fun `how she feels colours how a thing looks, and strong cases move least`() {
        assertTrue(Bias.infused(0.0, -0.8) < 0.0)
        assertTrue(Bias.infused(0.0, 0.8) > 0.0)
        assertEquals(0.3, Bias.infused(0.3, 0.0), 1e-9)
        assertTrue(Math.abs(Bias.infused(0.9, -0.8) - 0.9) < Math.abs(Bias.infused(0.0, -0.8) - 0.0))
        assertTrue(Bias.infused(1.0, -1.0) in -1.0..1.0)
    }

    @Test
    fun `a loss weighs more than the same gain, and more when she is anxious or low`() {
        assertTrue(Bias.lossWeight(calm) > 1.5)
        assertTrue(Bias.worth(gain = 1.0, loss = 1.0, m = calm) < 0.0)
        val anxiousAndLow = calm.copy(valence = -0.7, big5 = Traits.Big5(0.7, 0.4, 0.7, 0.55, 0.9))
        assertTrue(Bias.lossWeight(anxiousAndLow) > Bias.lossWeight(calm))
        val easyAndWarm = calm.copy(valence = 0.7, big5 = Traits.Big5(0.7, 0.4, 0.7, 0.55, 0.2))
        assertTrue(Bias.lossWeight(easyAndWarm) < Bias.lossWeight(calm))
    }

    @Test
    fun `what is now beats what is later, more when she is keyed up or drained`() {
        val later = 1.0
        assertTrue(Bias.prefersNow(now = 0.9, later = later, hoursAway = 24.0, m = calm))
        assertFalse(Bias.prefersNow(now = 0.3, later = later, hoursAway = 1.0, m = calm))
        val drained = calm.copy(arousal = 0.9, fatigue = 0.9)
        assertTrue(Bias.beta(drained) < Bias.beta(calm))
        // A thing worth a bit less now than later is taken now by the drained one and waited for by the calm one.
        assertTrue(Bias.prefersNow(now = 0.55, later = later, hoursAway = 2.0, m = drained))
        assertFalse(Bias.prefersNow(now = 0.55, later = later, hoursAway = 2.0, m = calm.copy(arousal = 0.0, big5 = Traits.Big5(0.7, 1.0, 0.7, 0.55, 0.55))))
        assertTrue(Bias.prefersNow(0.5, 0.5, 0.0, calm))
    }

    @Test
    fun `control drains with arousal and tiredness`() {
        assertTrue(Bias.impulsivity(calm.copy(arousal = 0.9, fatigue = 0.9)) > Bias.impulsivity(calm))
        assertTrue(Bias.impulsivity(calm.copy(arousal = 1.0, fatigue = 1.0)) <= 1.0)
    }

    @Test
    fun `fed up she digs in, and faster than fed up grows`() {
        assertEquals(0.0, Bias.contrary(calm), 1e-9)
        assertTrue(Bias.contrary(calm.copy(fedUp = 0.9)) > Bias.contrary(calm.copy(fedUp = 0.5)))
        assertTrue(Bias.contrary(calm.copy(fedUp = 0.9)) >= 0.35)
        assertTrue(Bias.contrary(calm.copy(fedUp = 0.3)) < 0.35)
        // The warmer by nature, the less she digs in.
        val warm = calm.copy(fedUp = 0.8, big5 = Traits.Big5(0.7, 0.4, 0.7, 0.95, 0.55))
        val cold = calm.copy(fedUp = 0.8, big5 = Traits.Big5(0.7, 0.4, 0.7, 0.1, 0.55))
        assertTrue(Bias.contrary(warm) < Bias.contrary(cold))
    }

    @Test
    fun `what she is into pulls harder when she is keyed up or bored`() {
        assertEquals(0.0, Bias.tempted(0.0, calm.copy(arousal = 1.0)), 1e-9)
        assertTrue(Bias.tempted(0.8, calm.copy(arousal = 0.9, boredom = 0.9)) > Bias.tempted(0.8, calm))
    }

    @Test
    fun `she goes on while it holds her and puts it down when she is bored, fed up or spent`() {
        val into = 0.9
        val bored = calm.copy(boredom = 0.9, fedUp = 0.5, fatigue = 0.5)
        // Not in the first steps, whatever she feels.
        assertFalse(Bias.walksAway(bored, steps = 1, minutesIn = 30.0, interest = 0.0, progress = 0.0))
        assertTrue(Bias.walksAway(bored, steps = 6, minutesIn = 5.0, interest = 0.0, progress = 0.0))
        // The same feelings, but it holds her: she stays.
        assertFalse(Bias.walksAway(bored, steps = 6, minutesIn = 5.0, interest = into, progress = 1.0))
        // At ease she never wants out, however long it takes.
        assertFalse(Bias.walksAway(calm, steps = 40, minutesIn = 120.0, interest = 0.0, progress = 0.0))
        // The more orderly, the longer she keeps at it.
        val orderly = bored.copy(big5 = Traits.Big5(0.7, 1.0, 0.7, 0.55, 0.55))
        assertTrue(Bias.patience(orderly) > Bias.patience(bored))
        // Waiting makes it more likely, never less.
        val mild = calm.copy(boredom = 0.5, fedUp = 0.3)
        val early = Bias.walksAway(mild, 5, 1.0, 0.0, 0.0)
        val late = Bias.walksAway(mild, 5, 40.0, 0.0, 0.0)
        assertTrue(!early || late)
        assertTrue(late)
    }

    @Test
    fun `how she answers him follows how fed up, spent, keen and keyed up she is`() {
        assertEquals(emptyList<Lean>(), Bias.leans(calm))
        assertTrue(Lean.LEAVE_ON_READ in Bias.leans(calm.copy(fedUp = 0.9, fatigue = 0.5)))
        // Missing him cancels it.
        assertFalse(Lean.LEAVE_ON_READ in Bias.leans(calm.copy(fedUp = 0.9, fatigue = 0.5, social = 0.9, closeness = 0.9)))
        assertTrue(Lean.PIECES in Bias.leans(calm.copy(arousal = 0.9)))
        assertTrue(Lean.MORE_AFTER in Bias.leans(calm.copy(social = 0.8, arousal = 0.7, valence = 0.5)))
        assertFalse(Lean.MORE_AFTER in Bias.leans(calm.copy(social = 0.8, arousal = 0.7, valence = 0.5, fedUp = 0.8)))
        assertTrue(Lean.TRAIL_OFF in Bias.leans(calm.copy(fatigue = 0.8)))
        assertTrue(Lean.TRAIL_OFF in Bias.leans(calm.copy(valence = -0.6, arousal = 0.1)))
        assertTrue(Lean.DIGS_IN in Bias.leans(calm.copy(fedUp = 0.9)))
        // A fixed order, so the same state is always told the same way.
        val order = Lean.entries
        val all = Bias.leans(calm.copy(fedUp = 0.9, fatigue = 0.8, arousal = 0.9, social = 0.0))
        assertEquals(all.sortedBy { order.indexOf(it) }, all)
    }

    @Test
    fun `a line takes her as long as her state says, quicker keyed up and slower tired`() {
        val quick = Bias.typingMillis(60, calm.copy(arousal = 1.0))
        val slow = Bias.typingMillis(60, calm.copy(arousal = 0.0, fatigue = 1.0))
        assertTrue(quick < slow)
        assertTrue(Bias.typingMillis(10, calm) < Bias.typingMillis(100, calm))
        assertTrue(Bias.typingMillis(5_000, calm) <= Bias.MAX_TYPING_MILLIS)
        assertTrue(Bias.typingMillis(0, calm) >= Bias.MIN_TYPING_MILLIS)
    }

    @Test
    fun `her temperature stays inside her band, steadier calm and looser keyed up or tired`() {
        for (a in listOf(0.0, 0.3, 0.6, 1.0)) for (f in listOf(0.0, 0.5, 1.0)) for (c in listOf(0.0, 1.0)) {
            val t = Bias.temperature(calm.copy(arousal = a, fatigue = f, closeness = c))
            assertTrue("$a $f $c: $t", t in Bias.TEMP_LOW..Bias.TEMP_HIGH)
        }
        assertTrue(Bias.temperature(calm.copy(arousal = 0.9)) > Bias.temperature(calm.copy(arousal = 0.1)))
        assertTrue(Bias.temperature(calm.copy(fatigue = 0.9)) > Bias.temperature(calm))
        assertTrue(Bias.TEMP_REST in Bias.TEMP_LOW..Bias.TEMP_HIGH)
    }

    @Test
    fun `stubborn she says it again and wanting it said now she does not wait, otherwise what she held back stays held`() {
        val appraisal = InnerSpeech.Appraisal(mood = 0.0, goal = 0.0, relationship = 0.0, redundancy = 0.8, intensity = 0.2)
        val repeat = InnerSpeech.Verdict(InnerSpeech.Act.WITHHOLD, appraisal, 0.2, "you had just said nearly this")
        assertEquals(InnerSpeech.Act.SEND, InnerSpeech.leaned(repeat, calm.copy(fedUp = 0.9)).act)
        assertEquals(InnerSpeech.Act.WITHHOLD, InnerSpeech.leaned(repeat, calm).act)

        val busy = InnerSpeech.Verdict(InnerSpeech.Act.WITHHOLD, appraisal.copy(goal = 0.8, redundancy = 0.0), 0.2, "you are in the middle of something and it can wait")
        assertEquals(InnerSpeech.Act.SEND, InnerSpeech.leaned(busy, calm.copy(social = 0.8, arousal = 0.7)).act)
        assertEquals(InnerSpeech.Act.WITHHOLD, InnerSpeech.leaned(busy, calm.copy(social = 0.0, arousal = 0.0, big5 = Traits.Big5(0.7, 1.0, 0.7, 0.55, 0.55))).act)

        // Only a hold is changed: a line she sends, says again or blurts is left as it was.
        for (act in listOf(InnerSpeech.Act.SEND, InnerSpeech.Act.REVISE, InnerSpeech.Act.BLURT)) {
            val v = InnerSpeech.Verdict(act, appraisal, 0.2, "x")
            assertEquals(v, InnerSpeech.leaned(v, calm.copy(fedUp = 1.0, social = 1.0)))
        }
    }
}
