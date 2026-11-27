package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.persona.AffectModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyTest {

    @Test
    fun `her purse is what is left of the day's budget, and nothing where there is none`() {
        assertEquals(0.5, Money.fraction(1.5, 3.0)!!, 1e-9)
        assertEquals(0.0, Money.fraction(-1.0, 3.0)!!, 1e-9)
        assertEquals(1.0, Money.fraction(9.0, 3.0)!!, 1e-9)
        assertNull(Money.fraction(null, 3.0))
        assertNull(Money.fraction(1.0, 0.0))
    }

    @Test
    fun `being short is felt only below the line and deepens to one`() {
        assertEquals(0.0, Money.scarcity(0.5), 0.0)
        assertEquals(0.0, Money.scarcity(Money.SHORT_BELOW), 0.0)
        assertEquals(0.5, Money.scarcity(Money.SHORT_BELOW / 2), 1e-9)
        assertEquals(1.0, Money.scarcity(0.0), 0.0)
    }

    @Test
    fun `a comfortable purse that barely moves feels nothing`() {
        assertTrue(Money.appraisals(0.9, 0.9).isEmpty())
        assertTrue(Money.appraisals(0.91, 0.9).isEmpty())
        assertTrue(Money.appraisals(null, 0.9).isEmpty())
    }

    @Test
    fun `spending stings more when she is low than when she is comfortable`() {
        val rich = Money.appraisals(0.9, 0.8).first()
        val poor = Money.appraisals(0.3, 0.2).first()
        assertTrue(rich.conduciveness < 0 && poor.conduciveness < rich.conduciveness)
        assertTrue(poor.urgency > rich.urgency)
        assertTrue(rich.agency)
    }

    @Test
    fun `getting more when she was low is a bigger relief than when she was fine`() {
        val fromLow = Money.appraisals(0.05, 0.6).single()
        val fromFine = Money.appraisals(0.55, 1.0).single()
        assertTrue(fromLow.conduciveness > 0)
        assertTrue(fromLow.conduciveness >= fromFine.conduciveness)
    }

    @Test
    fun `being short is a standing worry she can only partly cope with`() {
        val worry = Money.appraisals(0.1, 0.1).last()
        assertTrue(worry.conduciveness < 0)
        assertTrue(worry.coping < 0.5)
        assertTrue(worry.urgency > 0.5)
        // Through the affect model it comes out as worry, not as frustration.
        val s = AffectModel.appraise(AffectModel.State(), worry, 1L)
        assertTrue(s.tracks.containsKey(AffectModel.Emotion.WORRY))
    }

    @Test
    fun `the purse drive follows scarcity at once and does not bring her moment forward`() {
        val s = Drives.purse(Drives.State(), 1_000L, 0.8)
        assertEquals(0.8, Drives.level(s, Drives.Drive.PURSE), 1e-9)
        val lvl = Drives.read(s, 1_000L, 0.0)
        assertTrue(Drives.lines(lvl).contains("uneasy about money"))
        assertEquals(0.0, Drives.pressure(lvl), 0.0)
        val eased = Drives.purse(s, 2_000L, 0.0)
        assertEquals(0.0, Drives.level(eased, Drives.Drive.PURSE), 0.0)
        // A stored state with the new drive reads back.
        assertEquals(0.8, Drives.level(Drives.decode(Drives.encode(s)), Drives.Drive.PURSE), 1e-9)
    }

    @Test
    fun `her inner life feels a fall of her purse once, as an appraisal, and a short purse as a drive`() {
        var now = 1_000_000L
        val l = InnerLife(null) { now }
        l.money(0.9)
        assertTrue(l.bodyFeelings(now).isEmpty())
        now += InnerLife.FELT_EVERY_MILLIS + 1
        l.money(0.1)
        val felt = l.bodyFeelings(now)
        assertTrue(felt.any { it.conduciveness < 0 && it.agency })
        assertTrue(l.driveLevels(now)[Drives.Drive.PURSE]!! > 0.6)
        // The same purse again is not a new event.
        now += InnerLife.FELT_EVERY_MILLIS + 1
        assertTrue(l.bodyFeelings(now).none { it.agency })
    }
}
