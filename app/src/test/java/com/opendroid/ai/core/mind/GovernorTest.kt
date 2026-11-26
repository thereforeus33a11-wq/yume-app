package com.opendroid.ai.core.mind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The governor's pure rules (decisions 3 and 8): budgets, the cache, the rate limits and mobile data slow her beats, and she is told why. */
class GovernorTest {

    private val now = 50_000_000L
    private val warm = Governor.CacheStats(beats = 10, promptTokens = 250_000, cachedTokens = 230_000)
    private val cold = Governor.CacheStats(beats = 10, promptTokens = 250_000, cachedTokens = 20_000)

    private fun input(
        talk: Double = 0.0,
        own: Double = 0.0,
        cache: Governor.CacheStats = warm,
        rate: Governor.RateState = Governor.RateState(),
        mobile: Boolean = false,
        withHim: Boolean = true,
        settings: Governor.Settings = Governor.Settings(),
        ownWasSlowed: Boolean = false
    ) = Governor.Input(
        now, talk, own, ownRoomAgainAt = now + 3_600_000, cache = cache, rate = rate, onMobileData = mobile, withHim = withHim, settings = settings,
        ownWasSlowed = ownWasSlowed
    )

    @Test
    fun `within budget, on Wi-Fi, with the cache holding, full pace`() {
        val d = Governor.decide(input())
        assertEquals(Tempo.FULL_PACE_MILLIS, d.pace.listeningEveryMillis)
        assertFalse(d.pace.cuesOnly)
        assertNull(d.slowedBecause)
        assertEquals(Tempo.ALONE_DEFAULT_MILLIS, d.pace.aloneDefaultMillis)
        assertEquals(Governor.WINDOW_TOKENS_WITH_HIM_WARM, d.windowTokenLimit)
        assertEquals(Governor.WINDOW_TOKENS, Governor.decide(input(withHim = false)).windowTokenLimit)
        assertEquals(3.0, d.talkUsdLeft, 1e-9)
        assertEquals(2.0, d.ownUsdLeft, 1e-9)
    }

    @Test
    fun `on mobile data beats are every 3 s, unless he turned that off`() {
        val d = Governor.decide(input(mobile = true))
        assertEquals(Governor.MOBILE_LISTENING_MILLIS, d.pace.listeningEveryMillis)
        assertEquals(Governor.Slowed.MOBILE, d.slowedBecause)
        val off = Governor.decide(input(mobile = true, settings = Governor.Settings(slowOnMobileData = false)))
        assertEquals(Tempo.FULL_PACE_MILLIS, off.pace.listeningEveryMillis)
        assertNull(off.slowedBecause)
    }

    @Test
    fun `once today's talk budget is spent, listening slows to 3-4 s and the floor's cues only`() {
        val d = Governor.decide(input(talk = 3.01))
        assertEquals(Governor.SLOW_LISTENING_MILLIS, d.pace.listeningEveryMillis)
        assertTrue(d.pace.cuesOnly)
        assertEquals(Governor.Slowed.BUDGET, d.slowedBecause)
        assertEquals(0.0, d.talkUsdLeft, 1e-9)
        // His own number.
        assertNull(Governor.decide(input(talk = 3.01, settings = Governor.Settings(talkUsdPerDay = 5.0))).slowedBecause)
    }

    @Test
    fun `a cache that is not holding slows her, folds the window sooner and keeps ALONE at 10 min`() {
        val d = Governor.decide(input(cache = cold))
        assertEquals(Governor.SLOW_LISTENING_MILLIS, d.pace.listeningEveryMillis)
        assertEquals(Governor.Slowed.CACHE, d.slowedBecause)
        assertEquals(Governor.WINDOW_TOKENS_COLD, d.windowTokenLimit)
        assertEquals(Tempo.ALONE_COLD_DEFAULT_MILLIS, d.pace.aloneDefaultMillis)
        // Too few beats to tell: not slowed, but ALONE stays at 10 min until the cache is seen holding.
        val unknown = Governor.decide(input(cache = Governor.CacheStats(beats = 2, promptTokens = 50_000, cachedTokens = 0)))
        assertNull(unknown.slowedBecause)
        assertEquals(Tempo.ALONE_COLD_DEFAULT_MILLIS, unknown.pace.aloneDefaultMillis)
    }

    @Test
    fun `a tight rate limit, or a beat turned down for its rate, slows her the most`() {
        val tight = Governor.decide(input(rate = Governor.RateState(limitRequests = 100, remainingRequests = 10)))
        assertEquals(Governor.SLOWEST_LISTENING_MILLIS, tight.pace.listeningEveryMillis)
        assertEquals(Governor.Slowed.RATE, tight.slowedBecause)
        val tokens = Governor.decide(input(rate = Governor.RateState(limitTokens = 1_000_000, remainingTokens = 100_000)))
        assertEquals(Governor.Slowed.RATE, tokens.slowedBecause)
        val roomy = Governor.decide(input(rate = Governor.RateState(limitRequests = 100, remainingRequests = 80)))
        assertNull(roomy.slowedBecause)
        val limited = Governor.decide(input(talk = 9.0, rate = Governor.RateState(lastLimitedAt = now - 10_000)))
        assertEquals(Governor.Slowed.LIMITED, limited.slowedBecause)
        assertEquals(Governor.SLOWEST_LISTENING_MILLIS, limited.pace.listeningEveryMillis)
        assertNull(Governor.decide(input(rate = Governor.RateState(lastLimitedAt = now - 120_000))).slowedBecause)
    }

    @Test
    fun `her own-time budget spent, her own beats are slowed and never stopped, until the day's spend has eased`() {
        val d = Governor.decide(input(own = 2.5))
        assertTrue(d.ownSlowed)
        assertTrue(d.pace.ownSlowed)
        // About when it eases, for what she is told.
        assertEquals(now + 3_600_000, d.ownSlowedUntil)
        val under = Governor.decide(input(own = 1.0))
        assertFalse(under.ownSlowed)
        assertFalse(under.pace.ownSlowed)
        assertNull(under.ownSlowedUntil)
        // Once slowed she stays so until the spend is back under nine tenths of it: not let go and slowed again with every beat at its edge.
        assertTrue(Governor.decide(input(own = 1.9, ownWasSlowed = true)).ownSlowed)
        assertFalse(Governor.decide(input(own = 1.9)).ownSlowed)
        assertFalse(Governor.decide(input(own = 1.79, ownWasSlowed = true)).ownSlowed)
        // Her talk with him has its own budget: nothing of it is slowed by this.
        assertNull(d.slowedBecause)
        assertEquals(Tempo.FULL_PACE_MILLIS, d.pace.listeningEveryMillis)
    }

    @Test
    fun `a beat is priced by its fresh, cached and written tokens at its model's prices`() {
        val usage = MindUsage(promptTokens = 28_000, cachedTokens = 26_000, completionTokens = 60)
        // MiMo-V2.6-Flash: $0.175 in, $0.00375 cached, $0.35 out per million.
        val expected = (2_000 * 0.175 + 26_000 * 0.00375 + 60 * 0.35) / 1_000_000.0
        assertEquals(expected, Governor.usd("xiaomi-mimo-v2-6-flash", usage), 1e-12)
        // A model the catalog does not name: her encrypted model's price, no cache.
        assertEquals((28_000 * 0.375 + 60 * 1.5) / 1_000_000.0, Governor.usd("some-model", usage), 1e-12)
        // A host that claims more cached than sent is not believed.
        assertEquals((60 * 0.35 + 1_000 * 0.00375) / 1_000_000.0, Governor.usd("xiaomi-mimo-v2-6-flash", MindUsage(1_000, 5_000, 60)), 1e-12)
    }
}
