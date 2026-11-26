package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** Her voice's clip and his recording, brought to the ears' 16 kHz: the length, the level and the pitch kept, and what cannot fit taken out. */
class ResampleTest {

    private fun tone(hz: Double, rate: Int, seconds: Double, level: Double = 0.5) =
        FloatArray((rate * seconds).toInt()) { (level * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun crossings(x: FloatArray, from: Int, to: Int): Int = (from + 1 until to).count { (x[it - 1] < 0f) != (x[it] < 0f) }

    private fun rms(x: FloatArray, from: Int, to: Int): Double = sqrt((from until to).sumOf { x[it].toDouble() * x[it] } / (to - from))

    @Test
    fun `the length goes with the rate, and the same rate is a copy`() {
        assertEquals(16_000, Resample.lengthAt(22_050, 22_050, 16_000))
        assertEquals(16_000, Resample.to(FloatArray(48_000), 48_000, 16_000).size)
        assertEquals(48_000, Resample.to(FloatArray(16_000), 16_000, 48_000).size)
        val x = floatArrayOf(0.1f, 0.2f, 0.3f)
        val same = Resample.to(x, 16_000, 16_000)
        assertArrayEquals(x, same, 0f)
        assertTrue("a copy, not the caller's array", same !== x)
        assertEquals(0, Resample.to(FloatArray(0), 22_050, 16_000).size)
    }

    @Test
    fun `a steady level and a tone keep their level and their pitch`() {
        val dc = Resample.to(FloatArray(22_050) { 0.5f }, 22_050, 16_000)
        for (i in 100 until dc.size - 100) assertEquals(0.5f, dc[i], 1e-3f)
        val voice = Resample.to(tone(1_000.0, 22_050, 1.0), 22_050, 16_000)
        // 1 kHz crosses zero 2,000 times a second; the middle half second is looked at.
        assertTrue(abs(crossings(voice, 4_000, 12_000) - 1_000) <= 2)
        assertEquals(0.5 / sqrt(2.0), rms(voice, 4_000, 12_000), 0.01)
        val up = Resample.to(tone(440.0, 16_000, 1.0), 16_000, 48_000)
        assertTrue(abs(crossings(up, 12_000, 36_000) - 440) <= 2)
    }

    @Test
    fun `what lies above the new rate's half is taken out, not folded back`() {
        val high = Resample.to(tone(10_000.0, 48_000, 1.0), 48_000, 16_000)
        assertTrue("a 10 kHz tone has no place at 16 kHz: ${rms(high, 2_000, 14_000)}", rms(high, 2_000, 14_000) < 0.01)
        val kept = Resample.to(tone(6_000.0, 48_000, 1.0), 48_000, 16_000)
        assertTrue("6 kHz fits under 8 kHz", abs(rms(kept, 2_000, 14_000) - 0.5 / sqrt(2.0)) < 0.03)
    }
}
