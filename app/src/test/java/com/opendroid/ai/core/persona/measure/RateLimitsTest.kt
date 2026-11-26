package com.opendroid.ai.core.persona.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The limits on his key: per model from GET /api_keys/rate_limits, and what is left from each answer's headers. */
class RateLimitsTest {

    @Test
    fun `the documented answer is read per model, numbers only`() {
        val json = """{"data":{"accessPermitted":true,"apiTier":{"id":"paid","isCharged":true},"balances":{"USD":12.5,"DIEM":0},
            "keyExpiration":null,"nextEpochBegins":"2026-11-22T00:00:00.000Z","rateLimits":[
            {"apiModelId":"xiaomi-mimo-v2-6-flash","rateLimits":[{"amount":500,"type":"RPM"},{"amount":2000000,"type":"TPM"},{"amount":100000,"type":"RPD"}]},
            {"apiModelId":"GLM-5-3-Flash-Uncensored","rateLimits":[{"amount":"50","type":"rpm"}]},
            {"apiModelId":"no-limits","rateLimits":[]},
            {"rateLimits":[{"amount":1,"type":"RPM"}]}
        ]}}"""
        val limits = RateLimits.parse(json)!!
        assertEquals(RateLimits.Limits(500, 2_000_000, 100_000), limits["xiaomi-mimo-v2-6-flash"])
        assertEquals(RateLimits.Limits(50, null, null), limits["glm-5-3-flash-uncensored"])
        assertTrue(limits.getValue("no-limits").empty)
        assertEquals(3, limits.size)
        assertNull(RateLimits.parse("oops"))
        assertNull(RateLimits.parse("""{"data":{"nothing":1}}"""))
        assertEquals("a list at the top is read too", 1, RateLimits.parse("""{"rateLimits":[{"apiModelId":"a-b","rateLimits":[{"amount":5,"type":"RPD"}]}]}""")!!.size)
    }

    @Test
    fun `each answer's headers say what is left of the limits`() {
        val headers = mapOf(
            "x-ratelimit-limit-requests" to "500",
            "x-ratelimit-remaining-requests" to "498",
            "x-ratelimit-limit-tokens" to "2000000",
            "x-ratelimit-remaining-tokens" to "1950000 "
        )
        assertEquals(RateLimits.Headers(500, 498, 2_000_000, 1_950_000), RateLimits.fromHeaders { headers[it] })
        assertNull(RateLimits.fromHeaders { null })
        assertEquals(RateLimits.Headers(null, 3, null, null), RateLimits.fromHeaders { if (it == "x-ratelimit-remaining-requests") "3" else "nope" })
    }
}
