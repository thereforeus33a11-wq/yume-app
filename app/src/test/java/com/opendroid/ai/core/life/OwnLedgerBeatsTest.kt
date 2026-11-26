package com.opendroid.ai.core.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her own-time ledger with the beats of her stream (CONTINUOUS_PLAN Phase 1, decision 3): a beat
 * of her own time is its own purpose ([OwnPurpose.BEAT]), counted and priced, never held against
 * his number of calls, and shown against her own-time dollars a day. Beats of talk are not in it (I10).
 */
class OwnLedgerBeatsTest {

    private val now = 10 * 86_400_000L

    @Test
    fun `her beats of her own time are counted, priced, and shown against her dollars a day, not against his number`() {
        val beat = OwnLedger.Call(now - 60_000L, OwnPurpose.BEAT, model = "xiaomi-mimo-v2-6-flash", promptTokens = 20_000, completionTokens = 40, cachedTokens = 19_000)
        val calls = List(10) { beat.copy(at = now - (it + 1) * 300_000L) } + OwnLedger.Call(now - 1_000L, OwnPurpose.MOMENT)
        val summary = OwnLedger.summaryOf(calls, 150, now)
        // His number counts the moment only.
        assertEquals(1, summary.used)
        assertEquals(10, summary.byPurpose[OwnPurpose.BEAT])
        assertTrue(summary.beatsUsd > 0.0)
        val line = summary.beatsLine(2.0)!!
        assertTrue(line, line.startsWith("Beats of her own time in 24 h: 10, about $"))
        assertTrue(line.contains("of her $2.00 a day."))
        assertFalse(line.contains("Spent"))
        // Spent: she slows and does not stop, and the line says so.
        assertTrue(summary.beatsLine(summary.beatsUsd / 2)!!.endsWith(" Spent: she thinks about once an hour until the day's spend eases."))
        // No beats, no line.
        assertNull(OwnLedger.summaryOf(listOf(OwnLedger.Call(now - 1_000L, OwnPurpose.MOMENT)), 150, now).beatsLine(2.0))
    }
}
