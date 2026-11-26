package com.opendroid.ai.core.life.ears

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Sound from one sample rate to another, in memory: a windowed-sinc low-pass, so that what
 * lies above the new rate's half is taken out before it could fold back as noise, then the
 * samples read off at the new rate. Used for her own voice's clip in the ears probe (her
 * voice's rate to the ears' 16 kHz) and for the recording he picks for the listening round.
 * Nothing is written anywhere (I6).
 */
object Resample {

    /** Zero crossings of the sinc on each side of a sample, at the cut-off. */
    const val HALF_TAPS = 16

    /** How far below the lower rate's half the cut-off sits, so the filter has room to fall. */
    const val CUTOFF = 0.95

    /** The length [samples] has at [toRate]: rounded to the nearest sample. */
    fun lengthAt(samples: Int, fromRate: Int, toRate: Int): Int =
        ((samples.toLong() * toRate + fromRate / 2) / fromRate).toInt()

    /** [samples] at [fromRate] as they are at [toRate]. [samples] are the caller's and are not changed. */
    fun to(samples: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        require(fromRate > 0 && toRate > 0) { "sample rates must be positive" }
        if (fromRate == toRate) return samples.copyOf()
        if (samples.isEmpty()) return FloatArray(0)
        val outLength = lengthAt(samples.size, fromRate, toRate)
        val step = fromRate.toDouble() / toRate
        // The cut-off as a share of the source's half rate: below the lower of the two halves.
        val cutoff = min(1.0, toRate.toDouble() / fromRate) * CUTOFF
        val halfWidth = HALF_TAPS / cutoff
        val out = FloatArray(outLength)
        for (i in 0 until outLength) {
            val center = i * step
            val first = ceil(center - halfWidth).toInt().coerceAtLeast(0)
            val last = floor(center + halfWidth).toInt().coerceAtMost(samples.size - 1)
            var sum = 0.0
            var weights = 0.0
            for (j in first..last) {
                val x = j - center
                val w = cutoff * sinc(cutoff * x) * hann(x / halfWidth)
                sum += samples[j] * w
                weights += w
            }
            // Divided by the weights that fell inside the sound, so the edges keep their level.
            out[i] = if (weights != 0.0) (sum / weights).toFloat() else 0f
        }
        return out
    }

    private fun sinc(x: Double): Double = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)

    /** The Hann window over -1..1, zero outside it. */
    private fun hann(t: Double): Double = if (t <= -1.0 || t >= 1.0) 0.0 else 0.5 * (1.0 + cos(PI * t))
}
