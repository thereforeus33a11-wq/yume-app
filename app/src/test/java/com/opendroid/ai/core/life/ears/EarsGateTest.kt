package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.life.OutingRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When her ears are open, paused or closed (§1.1 and the gates of phase 3). */
class EarsGateTest {

    private val open = EarsGate.Input(switchedOn = true, awake = true, permitted = true, micHeld = true, nowMillis = 1_000)

    @Test
    fun `open only while every gate holds`() {
        assertEquals(EarsGate.Want.Open, EarsGate.decide(open))
        assertEquals(EarsGate.Want.Close(EarsGate.Closed.SWITCHED_OFF), EarsGate.decide(open.copy(switchedOn = false)))
        assertEquals(EarsGate.Want.Close(EarsGate.Closed.ASLEEP), EarsGate.decide(open.copy(awake = false)))
        assertEquals(EarsGate.Want.Close(EarsGate.Closed.NO_PERMISSION), EarsGate.decide(open.copy(permitted = false)))
        assertEquals(EarsGate.Want.Close(EarsGate.Closed.NEEDS_TAP), EarsGate.decide(open.copy(micHeld = false)))
        assertEquals(EarsGate.Want.Close(EarsGate.Closed.MUTED), EarsGate.decide(open.copy(mutedUntil = 2_000)))
        assertEquals(EarsGate.Want.Open, EarsGate.decide(open.copy(mutedUntil = 1_000)))
    }

    @Test
    fun `sleep and the switch clear what she overheard, the others do not`() {
        assertTrue(EarsGate.Closed.ASLEEP.clears)
        assertTrue(EarsGate.Closed.SWITCHED_OFF.clears)
        EarsGate.Closed.entries.filter { it != EarsGate.Closed.ASLEEP && it != EarsGate.Closed.SWITCHED_OFF }.forEach { assertFalse(it.name, it.clears) }
    }

    @Test
    fun `charger only closes them off the charger`() {
        assertEquals(EarsGate.Want.Close(EarsGate.Closed.NOT_CHARGING), EarsGate.decide(open.copy(onlyCharging = true, charging = false)))
        assertEquals(EarsGate.Want.Open, EarsGate.decide(open.copy(onlyCharging = true, charging = true)))
    }

    @Test
    fun `a call, a low battery off the charger and heat pause them`() {
        assertEquals(EarsGate.Want.Pause(EarsGate.Paused.CALL), EarsGate.decide(open.copy(inCall = true)))
        assertEquals(EarsGate.Want.Pause(EarsGate.Paused.BATTERY), EarsGate.decide(open.copy(batteryPercent = OutingRules.EARS_BATTERY_PERCENT - 1, charging = false)))
        assertEquals(EarsGate.Want.Open, EarsGate.decide(open.copy(batteryPercent = OutingRules.EARS_BATTERY_PERCENT, charging = false)))
        assertEquals(EarsGate.Want.Open, EarsGate.decide(open.copy(batteryPercent = 5, charging = true)))
        assertEquals(EarsGate.Want.Pause(EarsGate.Paused.HOT), EarsGate.decide(open.copy(thermalStatus = OutingRules.THERMAL_SEVERE)))
        // Sleep is stronger than a call: closed, not paused.
        assertEquals(EarsGate.Want.Close(EarsGate.Closed.ASLEEP), EarsGate.decide(open.copy(inCall = true, awake = false)))
    }

    @Test
    fun `the day's counts are words of the app's own, and read as counts`() {
        val day = EarsDay()
        day.bump(EarsDay.TO_HER, 9)
        day.bump(EarsDay.OVERHEARD, 5)
        day.bump(EarsDay.OTHERS_SECONDS, 360)
        day.bump(EarsDay.OPEN_MINUTES, 380)
        assertEquals("9 said to her, 5 overheard, others 6 min, not kept, 380 minutes open", EarsDay.text(day.flush()))
        assertTrue(day.flush().isEmpty())
        assertEquals(9, day.count(EarsDay.TO_HER))
        assertEquals("dropped: her voice", EarsDay.dropped(Dropped.HER_VOICE))
    }
}
