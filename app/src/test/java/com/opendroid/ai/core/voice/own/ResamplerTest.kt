package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Her voice drawn from its own rate to the speaker's: her sound kept as it is (a tone comes
 * out the same tone, at the same level, with nothing added), nothing folding back, and
 * every frame where the time of its source says.
 */
class ResamplerTest {

    private fun tone(hz: Double, rate: Int, seconds: Double, amp: Double = 0.5) =
        FloatArray((rate * seconds).toInt()) { (amp * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun rms(x: FloatArray, from: Int, until: Int): Double =
        sqrt((from until until).sumOf { x[it].toDouble() * x[it] } / (until - from))

    @Test
    fun `at the same rate nothing is changed`() {
        val x = tone(440.0, 48_000, 0.1)
        val r = Resampler(48_000, 48_000)
        assertTrue(r.passthrough)
        assertArrayEquals(x, r.resample(x), 0f)
        assertEquals(1234, r.frameOf(1234))
    }

    @Test
    fun `her voice at 22050 comes out at 48000 the same tone, at the same level, with nothing added`() {
        val from = 22_050
        val to = 48_000
        val r = Resampler(from, to)
        for (hz in listOf(200.0, 1_000.0, 4_000.0, 9_000.0)) {
            val y = r.resample(tone(hz, from, 1.0))
            // Away from the edges, against the ideal tone at the output's own times.
            var err = 0.0
            var sig = 0.0
            for (i in 4_800 until y.size - 4_800) {
                val ideal = 0.5 * sin(2 * PI * hz * i / to)
                err += (y[i] - ideal) * (y[i] - ideal)
                sig += ideal * ideal
            }
            val snr = 10 * log10(sig / err)
            assertTrue("$hz Hz comes out $snr dB clean", snr > 60)
        }
    }

    @Test
    fun `a steady level stays exactly where it was`() {
        val y = Resampler(22_050, 48_000).resample(FloatArray(22_050) { 0.25f })
        for (i in 2_000 until y.size - 2_000) assertEquals(0.25f, y[i], 1e-4f)
    }

    @Test
    fun `what lies above the new rate's half does not fold back`() {
        // 12 kHz at 48 kHz, drawn down to 16 kHz (half: 8 kHz): it must be gone.
        val x = tone(12_000.0, 48_000, 1.0)
        val y = Resampler(48_000, 16_000).resample(x)
        val left = rms(y, 1_000, y.size - 1_000)
        val db = 20 * log10(left / (0.5 / sqrt(2.0)))
        assertTrue("12 kHz is $db dB down", db < -60)
    }

    @Test
    fun `every frame stands where its source's time says`() {
        val r = Resampler(22_050, 48_000)
        assertEquals(0, r.frameOf(0))
        assertEquals(48_000, r.frameOf(22_050))
        assertEquals(24_000, r.frameOf(11_025))
        // Every source sample's time has a frame: the length rounds up.
        assertEquals(48_000, r.lengthOf(22_050))
        assertEquals(3, r.lengthOf(1))
        assertEquals(r.lengthOf(1_000), r.resample(FloatArray(1_000)).size)
        // A click at one source sample comes out centred on that sample's frame.
        val x = FloatArray(2_000).also { it[1_000] = 1f }
        val y = r.resample(x)
        val peak = y.indices.maxByOrNull { y[it] }!!
        assertTrue("peak at $peak, expected near ${r.frameOf(1_000)}", abs(peak - r.frameOf(1_000)) <= 1)
    }

    @Test
    fun `pieces that meet at silence come out as the whole does`() {
        // A clause, its pause, and the next clause, drawn apart and drawn whole.
        val from = 22_050
        val r = Resampler(from, 48_000)
        val a = tone(300.0, from, 0.3).also { fadeEdges(it, from) }
        val gap = FloatArray(from / 5)
        val b = tone(500.0, from, 0.3).also { fadeEdges(it, from) }
        val whole = r.resample(a + gap + b)
        val apart = r.resample(a) + r.resample(gap) + r.resample(b)
        val n = minOf(whole.size, apart.size)
        // The lengths round per piece; what is heard does not move by more than a frame or two.
        assertTrue(abs(whole.size - apart.size) <= 3)
        var worst = 0f
        for (i in 0 until r.lengthOf(a.size) - 2) worst = maxOf(worst, abs(whole[i] - apart[i]))
        assertTrue("first piece differs by $worst", worst < 1e-3f)
        assertTrue(n > 0)
    }

    private fun fadeEdges(x: FloatArray, rate: Int) {
        val n = rate / 100
        for (i in 0 until n) {
            val g = (i.toFloat() / n)
            x[i] *= g
            x[x.size - 1 - i] *= g
        }
    }
}
