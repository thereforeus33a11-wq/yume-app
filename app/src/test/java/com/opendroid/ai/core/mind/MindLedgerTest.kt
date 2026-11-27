package com.opendroid.ai.core.mind

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The ledger of her beats: talk and her own time apart, over a rolling day, numbers only, kept across restarts. */
class MindLedgerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val day = MindLedger.DAY_MILLIS

    @Test
    fun `talk and her own time are counted apart over the last 24 hours`() {
        var now = 10 * day
        val ledger = MindLedger { now }
        ledger.record(MindLedger.Beat(now - day - 1, own = false, usd = 5.0))
        ledger.record(MindLedger.Beat(now - 1_000, own = false, usd = 1.25))
        ledger.record(MindLedger.Beat(now - 500, own = true, usd = 0.5))
        assertEquals(1.25, ledger.spentUsd(own = false), 1e-9)
        assertEquals(0.5, ledger.spentUsd(own = true), 1e-9)
        now += day
        assertEquals(0.0, ledger.spentUsd(own = false), 1e-9)
    }

    @Test
    fun `the status card's talk line is the sum his talk cap is held against, and says so once it is spent`() {
        val now = 10 * day
        val ledger = MindLedger { now }
        // Talk of the last 24 hours, and beside it what is not in the sum: talk older than a day, and her own time.
        ledger.record(MindLedger.Beat(now - day - 1, own = false, usd = 5.0))
        ledger.record(MindLedger.Beat(now - 3_600_000, own = false, usd = 0.5))
        ledger.record(MindLedger.Beat(now - 1_000, own = false, usd = 0.34))
        ledger.record(MindLedger.Beat(now - 500, own = true, usd = 1.75))
        val spent = ledger.spentUsd(own = false, now = now)
        assertEquals(0.84, spent, 1e-9)
        assertEquals("My talk with him in 24 h: about $0.84 of my $3.00 a day.", MindLedger.talkLine(spent, Governor.DEFAULT_TALK_USD))
        assertEquals("My talk with him in 24 h: about $0.84 of my $5.00 a day.", MindLedger.talkLine(spent, 5.0))
        assertEquals("My talk with him in 24 h: about $0.00 of my $3.00 a day.", MindLedger.talkLine(MindLedger { now }.spentUsd(own = false, now = now), 3.0))

        // It is the number her governor is given, and what is left by its count is the cap less the number shown.
        fun decided(talk: Double, cap: Double) = Governor.decide(
            Governor.Input(
                now, talkUsd24h = talk, ownUsd24h = 0.0, ownRoomAgainAt = null,
                cache = Governor.CacheStats(beats = 10, promptTokens = 250_000, cachedTokens = 230_000), rate = Governor.RateState(),
                onMobileData = false, withHim = true, settings = Governor.Settings(talkUsdPerDay = cap)
            )
        )
        assertEquals(3.0 - 0.84, decided(spent, 3.0).talkUsdLeft, 1e-9)
        val mind = java.io.File("src/main/java/com/opendroid/ai/core/mind/HerMind.kt").readText()
        assertTrue(mind.contains("talkUsd24h = ledger.spentUsd(own = false, now = t),"))

        // "Spent" stands in the line exactly where the governor slows her for it, to the cent on either side of the cap.
        val spentWords = " Spent: i still hear every word, but think every 3-4 seconds until the day's spend falls back under it."
        for ((talk, cap) in listOf(2.99 to 3.0, 2.999 to 3.0, 3.0 to 3.0, 3.01 to 3.0, 0.84 to 1.0, 1.0 to 1.0, 4.99 to 5.0, 12.5 to 12.0)) {
            val slowed = decided(talk, cap).slowedBecause == Governor.Slowed.BUDGET
            assertEquals("$talk of $cap", slowed, MindLedger.talkLine(talk, cap).endsWith(spentWords))
            assertEquals("$talk of $cap", !slowed, MindLedger.talkLine(talk, cap).endsWith(" a day."))
        }
        assertEquals("My talk with him in 24 h: about $3.01 of my $3.00 a day.$spentWords", MindLedger.talkLine(3.01, 3.0))
        // "every 3-4 seconds": spent, her listening beats come every 3.5 s.
        assertEquals(3_500L, decided(3.01, 3.0).pace.listeningEveryMillis)
        assertEquals(Tempo.FULL_PACE_MILLIS, decided(0.84, 3.0).pace.listeningEveryMillis)
    }

    @Test
    fun `room comes back when enough of the day's spend has fallen out of it`() {
        val now = 10 * day
        val ledger = MindLedger { now }
        ledger.record(MindLedger.Beat(now - 10_000, own = true, usd = 1.0))
        ledger.record(MindLedger.Beat(now - 5_000, own = true, usd = 1.0))
        assertEquals(now, ledger.roomAgainAt(own = true, cap = 3.0))
        // At $2 of a $2 cap: room once the first beat leaves the day.
        assertEquals(now - 10_000 + day, ledger.roomAgainAt(own = true, cap = 2.0))
        assertEquals(now - 5_000 + day, ledger.roomAgainAt(own = true, cap = 1.0))
    }

    @Test
    fun `the cache is read over the beats that said`() {
        val ledger = MindLedger { 0L }
        ledger.record(MindLedger.Beat(1, own = false, usd = 0.0, promptTokens = 1_000, cachedTokens = 900))
        ledger.record(MindLedger.Beat(2, own = false, usd = 0.0))
        ledger.record(MindLedger.Beat(3, own = false, usd = 0.0, promptTokens = 1_000, cachedTokens = 100))
        assertEquals(Governor.CacheStats(2, 2_000, 1_000), ledger.cacheStats())
    }

    @Test
    fun `it is kept across restarts in one file of numbers`() = runTest {
        val file = File(folder.root, "persona/mind_ledger.json")
        val now = 3 * day
        MindLedger({ file }, { now }, backgroundScope).record(MindLedger.Beat(now - 1, own = false, usd = 0.75, promptTokens = 20_000, cachedTokens = 19_000, completionTokens = 60))
        advanceTimeBy(MindLedger.WRITE_AFTER_MILLIS + 1)
        assertTrue(file.isFile)
        val again = MindLedger({ file }, { now }, backgroundScope)
        again.open()
        assertEquals(0.75, again.spentUsd(own = false), 1e-9)
        val stored = file.readText()
        assertFalse(stored.contains("text"))
    }

    @Test
    fun `a beat is counted at once, and the file is written later, once for all the beats in between`() = runTest {
        val file = File(folder.root, "persona/mind_ledger.json")
        val now = 3 * day
        val ledger = MindLedger({ file }, { now }, backgroundScope)
        repeat(20) { ledger.record(MindLedger.Beat(now - 1_000 + it, own = false, usd = 0.01)) }
        runCurrent()
        // Counted in memory at once; nothing written on the thread that recorded them.
        assertEquals(0.2, ledger.spentUsd(own = false), 1e-9)
        assertFalse(file.isFile)
        advanceTimeBy(MindLedger.WRITE_AFTER_MILLIS + 1)
        assertEquals(0.2, MindLedger({ file }, { now }, backgroundScope).spentUsd(own = false), 1e-9)
        // A beat after that waits for its own write, or for her mind to stop.
        ledger.record(MindLedger.Beat(now, own = true, usd = 0.5))
        runCurrent()
        assertEquals(0.0, MindLedger({ file }, { now }, backgroundScope).spentUsd(own = true), 1e-9)
        ledger.flushSoon()
        runCurrent()
        assertEquals(0.5, MindLedger({ file }, { now }, backgroundScope).spentUsd(own = true), 1e-9)
    }

    @Test
    fun `a file that cannot be read counts no spend and is not written over`() = runTest {
        val file = File(folder.root, "persona/mind_ledger.json")
        file.parentFile!!.mkdirs()
        file.writeText("not json")
        val ledger = MindLedger({ file }, { 0L }, backgroundScope)
        ledger.record(MindLedger.Beat(0, own = false, usd = 1.0))
        ledger.flushSoon()
        advanceTimeBy(MindLedger.WRITE_AFTER_MILLIS + 1)
        assertEquals("not json", file.readText())
        // This run's beats still count.
        assertEquals(1.0, ledger.spentUsd(own = false, now = 0), 1e-9)
    }
}
