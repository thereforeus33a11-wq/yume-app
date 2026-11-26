package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SleepNightTest {

    private val hour = 3_600_000L
    // 01:30 Tokyo, a late night of hers.
    private val base = 1_795_000_000_000L - (1_795_000_000_000L % (24 * hour)) + 16 * hour + 30 * 60_000L
    private val day = SleepNight.Day(awakeMillis = 17 * hour, lastSleptMillis = 7 * hour, lastMeantMillis = 7 * hour, momentsToday = 12)

    @Test
    fun theSameNightReadAgainIsTheSameNight() {
        val a = SleepNight.at(base, base + 3 * hour, day)
        val b = SleepNight.at(base, base + 3 * hour, day)
        assertEquals(a, b)
    }

    @Test
    fun nightsDifferFromOneToTheNext() {
        val depths = (0 until 60).map { SleepNight.at(base + it * 24 * hour, base + it * 24 * hour + 3 * hour, day) }
        val kinds = depths.map {
            when {
                !it.everSlept -> "never"
                !it.asleep -> "awake"
                it.grogginess < 0.3 -> "light"
                it.grogginess < 0.65 -> "under"
                else -> "deep"
            }
        }.toSet()
        assertTrue("nights all alike: $kinds", kinds.size >= 3)
        val onsets = depths.map { it.minutesToFallAsleep }.toSet()
        assertTrue(onsets.size > 10)
    }

    @Test
    fun aRestlessDayAndALateCoffeeMakeWorseNightsOnTheWhole() {
        val calm = (0 until 80).sumOf { SleepNight.at(base + it * 24 * hour, base + it * 24 * hour + 4 * hour, day).minutesAsleep }
        val stirred = day.copy(feelingsLoad = 40.0, momentsToday = 40, awakeMillis = 9 * hour)
        val restless = (0 until 80).sumOf { SleepNight.at(base + it * 24 * hour, base + it * 24 * hour + 4 * hour, stirred).minutesAsleep }
        assertTrue("$calm vs $restless", restless < calm)
    }

    @Test
    fun herWakingComesOutOfTheNightAndStaysInBounds() {
        val meant = 7 * hour
        val wakes = (0 until 40).map {
            val at = base + it * 24 * hour
            SleepNight.wakesAt(at, at + meant, day, at + hour, at + 9 * hour) - at
        }
        assertTrue(wakes.all { it in hour..9 * hour })
        assertTrue("always the same: $wakes", wakes.toSet().size > 5)
    }

    @Test
    fun hisMessageAlwaysWakesHerWhateverTheDepth() {
        val bounds = PersonaOwnTime.Bounds(minGapMillis = 15 * 60_000L, maxPerDay = 24)
        repeat(30) {
            val at = base + it * 24 * hour
            val state = PersonaSleep.lieDown(PersonaOwnTime.State(on = true), PersonaSleep.Ask.For(7 * hour), "7h dont wake me", at, TimeZone.getTimeZone("UTC"), bounds, 0, day)
            val t = at + (1 + it % 6) * hour
            if (t >= state.sleepUntil) return@repeat
            assertTrue(!PersonaSleep.sleepsThrough(state, t))
            val woken = PersonaSleep.wokenByHim(state, t, TimeZone.getTimeZone("UTC"), bounds)
            assertTrue(!PersonaSleep.isMarked(woken))
            val line = PersonaSleep.wokenInStream(state, t, TimeZone.getTimeZone("UTC"), night = SleepNight.at(at, t, day))
            assertTrue(line, line.contains("his message"))
        }
    }

    @Test
    fun anOldSavedDontWakeMeNoLongerHoldsHimBack() {
        val old = PersonaOwnTime.State(on = true, asleepSince = base, sleepUntil = base + 8 * hour, sleepThrough = true)
        assertTrue(!PersonaSleep.sleepsThrough(old, base + hour))
    }

    @Test
    fun deepSleepTakesLongerToSurfaceThanLyingAwake() {
        val all = (0 until 60).map { SleepNight.at(base + it * 24 * hour, base + it * 24 * hour + 2 * hour, day) }
        all.filter { !it.asleep }.forEach { assertEquals(0L, SleepNight.surfacingMillis(it)) }
        all.filter { it.asleep }.forEach { assertTrue(SleepNight.surfacingMillis(it) in 1_500L..29_500L) }
        all.forEach { assertTrue(SleepNight.wokeLine(it, "his message").isNotBlank()) }
    }
}
