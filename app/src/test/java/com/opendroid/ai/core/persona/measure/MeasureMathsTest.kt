package com.opendroid.ai.core.persona.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The measure's arithmetic: medians, tokens a second, cache shares, prices and her cadence. */
class MeasureMathsTest {

    private val mimo = MeasureMaths.Prices(0.175, 0.35, 0.00375)

    private fun call(
        ok: Boolean = true, first: Long? = 600, last: Long? = 1_600, trip: Long = 1_800, prompt: Int? = 25_000,
        cached: Int? = 24_000, out: Int? = 60, finish: String? = "length", code: Int = 200
    ) = MeasureMaths.Call(code, ok, first, last, trip, 120, 180_000, prompt, cached, out, finish)

    @Test
    fun `percentiles are read between the nearest ranks`() {
        assertNull(MeasureMaths.median(emptyList()))
        assertEquals(3.0, MeasureMaths.median(listOf(5.0, 1.0, 3.0))!!, 0.0)
        assertEquals(2.5, MeasureMaths.median(listOf(4.0, 1.0, 2.0, 3.0))!!, 0.0)
        assertEquals(9.1, MeasureMaths.percentile((1..10).map { it.toDouble() }, 90.0)!!, 1e-9)
        assertEquals(7.0, MeasureMaths.percentile(listOf(7.0), 90.0)!!, 0.0)
        assertEquals(10.0, MeasureMaths.percentile((1..10).map { it.toDouble() }, 100.0)!!, 0.0)
    }

    @Test
    fun `tokens a second count the tokens after the first over the time they took`() {
        assertEquals(59.0, MeasureMaths.tokensPerSecond(60, 600, 1_600)!!, 1e-9)
        assertNull(MeasureMaths.tokensPerSecond(1, 600, 1_600))
        assertNull(MeasureMaths.tokensPerSecond(60, 600, 600))
        assertNull(MeasureMaths.tokensPerSecond(null, 600, 1_600))
        assertNull(MeasureMaths.tokensPerSecond(60, null, 1_600))
    }

    @Test
    fun `a call costs its uncached tokens in, its cached tokens at the cache price, and its tokens out`() {
        // 1,000 uncached at $0.175/M, 24,000 cached at $0.00375/M, 60 out at $0.35/M.
        assertEquals((1_000 * 0.175 + 24_000 * 0.00375 + 60 * 0.35) / 1e6, MeasureMaths.usd(25_000, 24_000, 60, mimo), 1e-15)
        assertEquals("no cache price: cached tokens cost as input", (25_060 * 1.0) / 1e6, MeasureMaths.usd(25_000, 24_940, 60, MeasureMaths.Prices(1.0, 1.0, null)), 1e-15)
        assertEquals("never more cached than the prompt", MeasureMaths.usd(10, 10, 0, mimo), MeasureMaths.usd(10, 99, 0, mimo), 0.0)
        // Twenty calls of a listening beat on MiMo with nothing cached: under 9 cents.
        assertEquals(20 * (25_000 * 0.175 + 60 * 0.35) / 1e6, MeasureMaths.worstUsd(20, 25_000, 60, mimo), 1e-12)
    }

    @Test
    fun `her beat comes at most every 2 s, and no faster than one round trip`() {
        assertEquals(2_000.0, MeasureMaths.beatMillis(1_200.0), 0.0)
        assertEquals(3_100.0, MeasureMaths.beatMillis(3_100.0), 0.0)
    }

    @Test
    fun `a run is summed up on its warm calls, and the first call says whether the prefix was new`() {
        val calls = listOf(
            call(first = 2_000, last = 3_000, trip = 3_500, cached = 0),
            call(first = 500, last = 1_500, trip = 1_700, cached = 24_000),
            call(first = 700, last = 1_700, trip = 1_900, cached = 24_500),
            call(ok = false, first = null, last = null, trip = 300, prompt = null, cached = null, out = null, finish = null, code = 500),
            call(first = 600, last = 1_600, trip = 2_100, cached = 0, finish = "stop")
        )
        val s = MeasureMaths.summarize(calls, mimo)
        assertEquals(5, s.calls)
        assertEquals(4, s.answered)
        assertEquals(3, s.warmCalls)
        assertEquals(2, s.warmCallsWithHit)
        assertEquals(0, s.cachedFirst)
        assertEquals(listOf(0, 24_000, 24_500, null, 0), s.cachedPerCall)
        assertEquals(48_500.0 / 75_000, s.warmCacheShare!!, 1e-12)
        assertEquals("the cold call's 2 s is not in the median", 600.0, s.firstTokenMedian!!, 0.0)
        assertEquals(1_900.0, s.roundTripMedian!!, 0.0)
        assertEquals(2_100.0, s.roundTripMax!!, 0.0)
        assertEquals(59.0, s.tokensPerSecondMedian!!, 1e-9)
        assertEquals(3, s.lengthStops)
        assertEquals(2_000.0, s.beatMillis!!, 0.0)
        val expected = listOf(0, 24_000, 24_500, 0).sumOf { MeasureMaths.usd(25_000, it, 60, mimo) }
        assertEquals(expected, s.usd!!, 1e-15)
        assertNull("no prices, no cost", MeasureMaths.summarize(calls, null).usd)
    }

    @Test
    fun `one call is timed on itself, and none says nothing`() {
        val one = MeasureMaths.summarize(listOf(call(first = 900, trip = 2_500, cached = 0)), mimo)
        assertEquals(900.0, one.firstTokenMedian!!, 0.0)
        assertEquals(2_500.0, one.beatMillis!!, 0.0)
        assertNull(one.warmCacheShare)
        val none = MeasureMaths.summarize(emptyList(), mimo)
        assertNull(none.roundTripMedian)
        assertNull(none.beatMillis)
        assertNull(none.usd)
        assertEquals("–", MeasureMaths.seconds(null))
        assertEquals("1.9 s", MeasureMaths.seconds(1_890.0))
        assertEquals("65 %", MeasureMaths.percent(0.646))
        assertEquals("0.53¢", MeasureMaths.cents(0.0053))
    }
}
