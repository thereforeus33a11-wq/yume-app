package com.opendroid.ai.core.voice.own

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Her voice from its own rate (Piper's, 22.05 kHz for every voice of hers so far) to the
 * rate the phone's speaker runs at (usually 48 kHz), on the phone, so that her track can
 * take the platform's fast path, which only a track at the output's own rate gets.
 *
 * A Kaiser-windowed sinc, as good as or better than the mixer's own resampler that played
 * her voice until now: flat to about 10 kHz at her rate, with what would fold back held
 * some 80 dB down. The kernel is tabled once for [PHASES] positions between two source
 * samples and read between the two nearest, so a sample costs a few dozen multiplications.
 *
 * Each piece of her line (a clause, a breath, a pause) is drawn on its own, with silence
 * before and after it: her clauses end in their own pause and her breaths fade in and out,
 * so a piece meets the next at silence and drawing them apart changes nothing heard.
 * Output frame i stands at source time i * from / to, exactly ([frameOf]).
 */
class Resampler(val fromRate: Int, val toRate: Int) {

    init {
        require(fromRate > 0 && toRate > 0) { "sample rates must be positive" }
    }

    /** True when there is nothing to do: the rates are the same. */
    val passthrough: Boolean = fromRate == toRate

    // The cut-off as a share of the source's half rate: the lower of the two halves.
    private val cutoff = min(1.0, toRate.toDouble() / fromRate) * CUTOFF
    // How far the kernel reaches on each side, in source samples.
    private val halfWidth = HALF_TAPS / cutoff
    private val reach = ceil(halfWidth).toInt()
    private val taps = 2 * reach
    // Row p holds the weights for an output that falls p / PHASES of the way past a source
    // sample, for the source samples from reach - 1 before it to reach after it. Each row
    // sums to one, so a steady level stays exactly where it was.
    private val table: Array<FloatArray> = Array(PHASES + 1) { p ->
        val frac = p.toDouble() / PHASES
        val row = DoubleArray(taps) { k ->
            val x = (k - reach + 1) - frac
            kernel(x)
        }
        val sum = row.sum()
        FloatArray(taps) { (row[it] / sum).toFloat() }
    }

    /** The output length of [samples] source samples: every source sample's time has a frame. */
    fun lengthOf(samples: Int): Int =
        if (passthrough) samples else ((samples.toLong() * toRate + fromRate - 1) / fromRate).toInt()

    /** The output frame at the time of source sample [sample]. */
    fun frameOf(sample: Int): Int =
        if (passthrough) sample else ((sample.toLong() * toRate + fromRate / 2) / fromRate).toInt()

    /** [input] at [toRate], with silence taken before and after it. [input] is not changed. */
    fun resample(input: FloatArray): FloatArray {
        if (passthrough) return input.copyOf()
        val n = lengthOf(input.size)
        val out = FloatArray(n)
        for (i in 0 until n) {
            // Exact: the source position of output i is i * from / to.
            val num = i.toLong() * fromRate
            val base = (num / toRate).toInt()
            val rem = (num % toRate).toDouble() / toRate
            val pos = rem * PHASES
            val p = floor(pos).toInt().coerceAtMost(PHASES - 1)
            val t = (pos - p).toFloat()
            val a = table[p]
            val b = table[p + 1]
            var sum = 0f
            val first = base - reach + 1
            val kFrom = maxOf(0, -first)
            val kUntil = minOf(taps, input.size - first)
            for (k in kFrom until kUntil) {
                val w = a[k] + (b[k] - a[k]) * t
                sum += input[first + k] * w
            }
            out[i] = sum
        }
        return out
    }

    private fun kernel(x: Double): Double {
        if (abs(x) >= halfWidth) return 0.0
        val s = if (x == 0.0) 1.0 else sin(PI * cutoff * x) / (PI * cutoff * x)
        val r = x / halfWidth
        return cutoff * s * besselI0(BETA * sqrt(1 - r * r)) / I0_BETA
    }

    companion object {
        /** Zero crossings of the sinc on each side, at the cut-off. */
        const val HALF_TAPS = 32

        /** The cut-off, as a share of the lower half rate. */
        const val CUTOFF = 1.0

        /** Positions tabled between two source samples. */
        const val PHASES = 512

        /** The Kaiser window's shape: about 80 dB held down. */
        const val BETA = 8.0

        private val I0_BETA = besselI0(BETA)

        /** The modified Bessel function of the first kind, order zero, by its series. */
        private fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            val half = x / 2
            var k = 1
            while (term > 1e-12 * sum) {
                term *= (half / k) * (half / k)
                sum += term
                k++
            }
            return sum
        }
    }
}
