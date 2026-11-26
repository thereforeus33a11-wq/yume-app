package com.opendroid.ai.core.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Her clock (ALIVE 1.7, CONTINUOUS_PLAN Phase 1): how a wanted time becomes the phone's alarm,
 * what a broadcast to its receiver is, and the backstop's pace while her stream runs. D46 checks
 * on the phone that the alarm wakes her overnight in Doze.
 */
class HerClockTest {

    private val now = 1_800_000_000_000L

    @Test
    fun `a wanted time is an exact alarm where the app may set one, an inexact one where not, and none is taken off`() {
        assertEquals(HerClock.How.Exact(now + 600_000L), HerClock.How.of(now + 600_000L, now, exactAllowed = true))
        assertEquals(HerClock.How.Inexact(now + 600_000L), HerClock.How.of(now + 600_000L, now, exactAllowed = false))
        assertEquals(HerClock.How.Off, HerClock.How.of(null, now, exactAllowed = true))
        // A time that has passed rings at once, never in the past.
        assertEquals(HerClock.How.Exact(now), HerClock.How.of(now - 5_000L, now, exactAllowed = true))
    }

    @Test
    fun `its receiver knows its ring from a change of the phone's time, and nothing else`() {
        assertEquals(HerClockReceiver.Ring.RING, HerClockReceiver.Ring.of(HerClock.ACTION_RING))
        assertEquals(HerClockReceiver.Ring.TIME_CHANGED, HerClockReceiver.Ring.of(android.content.Intent.ACTION_TIME_CHANGED))
        assertEquals(HerClockReceiver.Ring.TIME_CHANGED, HerClockReceiver.Ring.of(android.content.Intent.ACTION_TIMEZONE_CHANGED))
        assertEquals(HerClockReceiver.Ring.NONE, HerClockReceiver.Ring.of("android.intent.action.BOOT_COMPLETED"))
        assertEquals(HerClockReceiver.Ring.NONE, HerClockReceiver.Ring.of(null))
    }

    @Test
    fun `while her stream runs the backstop looks in every half hour, sooner for her sleep`() {
        assertEquals(now + OwnTimeWorker.BACKSTOP_MILLIS, OwnTimeWorker.backstopAt(now, null))
        assertEquals(now + 10 * 60_000L, OwnTimeWorker.backstopAt(now, now + 10 * 60_000L))
        assertEquals(now + OwnTimeWorker.BACKSTOP_MILLIS, OwnTimeWorker.backstopAt(now, now + 8 * 3_600_000L))
        // A sleep time that has passed is due now, not in the past.
        assertEquals(now, OwnTimeWorker.backstopAt(now, now - 60_000L))
    }

    @Test
    fun `while her stream runs the work is never further off than the backstop's pace and never taken off, otherwise the stored time stands`() {
        // Her old "when he writes", or no time yet, says nothing: the backstop still looks in.
        assertEquals(now + OwnTimeWorker.BACKSTOP_MILLIS, OwnTimeWorker.armAt(null, streamRuns = true, nowMillis = now))
        assertEquals(now + OwnTimeWorker.BACKSTOP_MILLIS, OwnTimeWorker.armAt(now + 5 * 3_600_000L, streamRuns = true, nowMillis = now))
        // Her sleep's own time, when sooner, is kept.
        assertEquals(now + 20 * 60_000L, OwnTimeWorker.armAt(now + 20 * 60_000L, streamRuns = true, nowMillis = now))
        // Without her stream the stored time is the alarm, and none takes it off.
        assertEquals(now + 5 * 3_600_000L, OwnTimeWorker.armAt(now + 5 * 3_600_000L, streamRuns = false, nowMillis = now))
        assertEquals(null, OwnTimeWorker.armAt(null, streamRuns = false, nowMillis = now))
    }
}
