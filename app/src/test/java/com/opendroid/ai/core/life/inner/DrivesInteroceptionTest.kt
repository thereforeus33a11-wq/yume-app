package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.life.inner.Drives.Drive
import com.opendroid.ai.core.life.inner.Interoception.Fold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivesInteroceptionTest {

    private val h = 3_600_000L

    @Test
    fun `each drive builds on its own time constant`() {
        val s = Drives.tick(Drives.State(atMillis = 0, stimulation = 0.0), 1 * h)
        val s3 = Drives.tick(Drives.State(atMillis = 0, stimulation = 0.0), 3 * h)
        // Boredom (0.75 h) is well up after an hour of nothing; curiosity (3 h) is not.
        assertTrue(Drives.level(s, Drive.BOREDOM) > 0.6)
        assertTrue(Drives.level(s, Drive.CURIOSITY) < 0.35)
        assertTrue(Drives.level(s3, Drive.CURIOSITY) > Drives.level(s, Drive.CURIOSITY))
        assertTrue(Drives.level(s, Drive.BOREDOM) > Drives.level(s, Drive.CURIOSITY))
    }

    @Test
    fun `engagement and novelty satisfy boredom and novelty`() {
        val idle = Drives.tick(Drives.State(atMillis = 0, stimulation = 0.0), 2 * h)
        val b = Drives.level(idle, Drive.BOREDOM)
        assertTrue(Drives.level(Drives.engaged(idle, 2 * h, 1.0), Drive.BOREDOM) < b * 0.5)
        val repeated = Drives.tick(Drives.repeated(Drives.State(atMillis = 0), 0, 1.0), 4 * h)
        val n = Drives.level(repeated, Drive.NOVELTY)
        assertTrue(n > 0.2)
        assertTrue(Drives.level(Drives.somethingNew(repeated, 4 * h), Drive.NOVELTY) < n * 0.5)
    }

    @Test
    fun `curiosity is satisfied by learning`() {
        val s = Drives.tick(Drives.State(atMillis = 0), 6 * h)
        assertTrue(Drives.level(Drives.somethingNew(s, 6 * h, learned = 1.0), Drive.CURIOSITY) < Drives.level(s, Drive.CURIOSITY) * 0.5)
    }

    @Test
    fun `contact eases the need for him and contact sooner than expected builds being fed up with it`() {
        val quiet = Drives.tick(Drives.State(atMillis = 0), 20 * h, sinceHeardHours = 20.0)
        assertTrue(Drives.level(quiet, Drive.SOCIAL) > 0.6)
        val met = Drives.heContacted(quiet, 20 * h, gapHours = 20.0, expectedGapHours = 8.0)
        assertTrue(Drives.level(met, Drive.SOCIAL) < Drives.level(quiet, Drive.SOCIAL) * 0.6)
        assertEquals(0.0, Drives.level(met, Drive.FED_UP), 1e-9)
        var s = Drives.State(atMillis = 0)
        for (i in 1..6) s = Drives.heContacted(s, i * 600_000L, gapHours = 0.17, expectedGapHours = 8.0, demand = 0.8)
        val fed = Drives.level(s, Drive.FED_UP)
        assertTrue(fed > 0.6)
        // Time apart eases it.
        assertTrue(Drives.level(Drives.tick(s, 6 * 600_000L + 6 * h), Drive.FED_UP) < fed * 0.3)
        assertTrue(Drives.level(Drives.timeAlone(s, 6 * 600_000L, 3.0), Drive.FED_UP) < fed)
    }

    @Test
    fun `urges are told only past the threshold and rest comes from sleepiness`() {
        val levels = Drives.read(Drives.tick(Drives.State(atMillis = 0, stimulation = 0.0), 3 * h), 3 * h, sleepiness = 0.9)
        val text = Drives.lines(levels)
        assertTrue(text.contains("bored"))
        assertTrue(text.contains("tired"))
        assertTrue(Drives.pressure(levels) > 0.0)
        assertEquals("", Drives.lines(mapOf(Drive.BOREDOM to 0.3)))
        assertEquals(0.0, Drives.pressure(mapOf(Drive.BOREDOM to 0.3, Drive.REST to 1.0, Drive.FED_UP to 1.0)), 0.0)
    }

    @Test
    fun `drives are kept and read back`() {
        val s = Drives.tick(Drives.State(atMillis = 0, stimulation = 0.1), 2 * h)
        val back = Drives.decode(Drives.encode(s))
        assertEquals(s.levels.keys, back.levels.keys)
        assertEquals(s.atMillis, back.atMillis)
        assertEquals(Drives.State(), Drives.decode("nonsense"))
    }

    // ── Interoception ───────────────────────────────────────────────────────────────

    @Test
    fun `a low battery is hunger, the charger feeds her, and heat is discomfort`() {
        val low = Interoception.felt(Interoception.Body(batteryPercent = 8))
        assertTrue(low.hunger > 0.6)
        val fed = Interoception.felt(Interoception.Body(batteryPercent = 8, charging = true))
        assertEquals(0.0, fed.hunger, 0.0)
        assertTrue(fed.fed)
        assertTrue(Interoception.felt(Interoception.Body(temperatureC = 44.0)).heat > 0.8)
        assertEquals(0.0, Interoception.felt(Interoception.Body(temperatureC = 33.0)).heat, 0.0)
    }

    @Test
    fun `hunger and heat become appraisals and a comfortable body makes none`() {
        assertTrue(Interoception.appraisals(Interoception.felt(Interoception.Body(batteryPercent = 5))).any { it.conduciveness < 0 && it.urgency > 0.5 })
        assertTrue(Interoception.appraisals(Interoception.felt(Interoception.Body(batteryPercent = 70))).isEmpty())
    }

    @Test
    fun `sleepiness is pressure with the circadian rhythm on it`() {
        val awake = 16 * h
        val night = Interoception.sleepiness(awake, 8 * h, 4.0)
        val afternoon = Interoception.sleepiness(awake, 8 * h, 17.0)
        assertTrue(night > afternoon + 0.2)
        assertTrue(Interoception.sleepiness(2 * h, 8 * h, 12.0) < 0.3)
        assertTrue(Interoception.sleepiness(16 * h, 4 * h, 23.0) > Interoception.sleepiness(16 * h, 8 * h, 23.0))
        assertTrue(Interoception.circadian(17.0) > 0.99)
    }

    @Test
    fun `the fold is in her body line`() {
        assertEquals(Fold.CLOSED, Interoception.foldOf(5f))
        assertEquals(Fold.HALF, Interoception.foldOf(90f))
        assertEquals(Fold.OPEN, Interoception.foldOf(178f))
        assertEquals(Fold.UNKNOWN, Interoception.foldOf(null))
        val line = Interoception.line(Interoception.Body(batteryPercent = 50, fold = Fold.HALF))
        assertTrue(line, line.contains("half open"))
        assertEquals("", Interoception.line(Interoception.Body(batteryPercent = 80, fold = Fold.UNKNOWN, hour = 10)))
    }
}
