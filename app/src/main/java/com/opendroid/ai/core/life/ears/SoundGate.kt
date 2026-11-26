package com.opendroid.ai.core.life.ears

import kotlin.math.min

/**
 * Sounds that are not speech: a laugh, a cough, crying, a sneeze, applause, music. Silero VAD
 * is made to let these go (on recorded laughter it found speech in three clips of six), so
 * beside it the ears keep this gate: a stretch of sound well over the room's noise, while
 * the VAD hears no speech, is cut out as a [Clip] for the recogniser to name
 * ([SherpaPipeline.hearSound]). Speech always wins: a clip the VAD takes for speech, while
 * it lasts or just after, is let go, since the speech path hears it.
 *
 * The noise floor follows the quietest of what comes in: down at once, up slowly
 * ([FLOOR_RISE_DB_PER_SECOND]), so a voice does not lift it. Pure and single-threaded (the
 * capture thread); the samples it holds are zeroed when let go of.
 */
class SoundGate(
    private val sampleRate: Int = SherpaPipeline.SAMPLE_RATE,
) {
    /** A stretch of sound that was not speech, on the clock the frames were fed on. */
    class Clip(val startedAt: Long, val endedAt: Long, val samples: FloatArray) {
        val millis: Long get() = endedAt - startedAt
    }

    private var floor: Float? = null
    private val pre = FloatArray(PRE_ROLL_MILLIS.toInt() * sampleRate / 1000)
    private var preAt = 0
    private var preFilled = 0

    private var open: Buffer? = null
    private var held: Buffer? = null
    private var heldUntil = 0L
    private var lastLoudAt = 0L

    private class Buffer(capacity: Int, val startedAt: Long) {
        val samples = FloatArray(capacity)
        var size = 0
        var endedAt = startedAt

        /** How much of it was over the floor. */
        var loudMillis = 0L

        fun add(frame: FloatArray): Boolean {
            val n = min(frame.size, samples.size - size)
            frame.copyInto(samples, size, 0, n)
            size += n
            return n == frame.size
        }

        fun clip(): Clip = Clip(startedAt, endedAt, samples.copyOf(size)).also { wipe() }

        fun wipe() {
            samples.fill(0f)
            size = 0
        }
    }

    /** The noise floor now, in dB against full scale; null before the first frame. */
    val floorDb: Float? get() = floor

    /**
     * Feeds one frame that ended at [endAt], and whether the VAD hears speech now ([speech]).
     * Returns a clip once one has ended and was not speech, else null.
     */
    fun feed(frame: FloatArray, endAt: Long, speech: Boolean): Clip? {
        val frameMillis = frame.size * 1000L / sampleRate
        val db = Acoustics.levelDb(frame)
        val f = floor
        floor = when {
            f == null -> db
            db < f -> f + (db - f) * FLOOR_FALL
            else -> f + FLOOR_RISE_DB_PER_SECOND * frameMillis / 1000f
        }
        val loud = db >= (f ?: db) + OVER_FLOOR_DB && db >= MIN_DB

        if (speech) {
            // The speech path has it, and what was gathered is part of it.
            open?.wipe()
            open = null
            held?.wipe()
            held = null
            remember(frame)
            return null
        }

        var out: Clip? = null
        held?.let { h ->
            if (endAt >= heldUntil) {
                out = if (h.loudMillis >= MIN_LOUD_MILLIS) h.clip() else null.also { h.wipe() }
                held = null
            }
        }

        val o = open
        if (o == null) {
            if (loud && held == null) {
                val b = Buffer(MAX_CLIP_MILLIS.toInt() * sampleRate / 1000 + pre.size + frame.size, endAt - frameMillis - preRollMillis())
                b.add(preRoll())
                b.add(frame)
                b.endedAt = endAt
                b.loudMillis = frameMillis
                open = b
                lastLoudAt = endAt
            }
        } else {
            val fits = o.add(frame)
            o.endedAt = endAt
            if (loud) {
                lastLoudAt = endAt
                o.loudMillis += frameMillis
            }
            val quiet = endAt - lastLoudAt >= END_QUIET_MILLIS
            if (quiet || !fits || endAt - o.startedAt >= MAX_CLIP_MILLIS) {
                open = null
                held = o
                heldUntil = endAt + HOLD_MILLIS
            }
        }
        remember(frame)
        return out
    }

    /** Forgets everything (the ears paused or closed). */
    fun reset() {
        open?.wipe()
        held?.wipe()
        open = null
        held = null
        floor = null
        pre.fill(0f)
        preAt = 0
        preFilled = 0
    }

    private fun remember(frame: FloatArray) {
        for (x in frame) {
            pre[preAt] = x
            preAt = (preAt + 1) % pre.size
        }
        preFilled = min(pre.size, preFilled + frame.size)
    }

    private fun preRollMillis(): Long = preFilled * 1000L / sampleRate

    private fun preRoll(): FloatArray {
        val out = FloatArray(preFilled)
        val from = (preAt - preFilled + pre.size) % pre.size
        for (i in 0 until preFilled) out[i] = pre[(from + i) % pre.size]
        return out
    }

    companion object {
        /** How far over the noise floor a frame must be to be a sound. */
        const val OVER_FLOOR_DB = 15f

        /** Nothing quieter is a sound, however quiet the room. */
        const val MIN_DB = -55f

        const val FLOOR_FALL = 0.5f
        const val FLOOR_RISE_DB_PER_SECOND = 0.5f

        /** A clip ends after this much quiet. */
        const val END_QUIET_MILLIS = 400L

        /** Clips with less loud sound than this are let go. */
        const val MIN_LOUD_MILLIS = 250L

        /** A clip is cut here at the latest. */
        const val MAX_CLIP_MILLIS = 4_000L

        /** What came just before the first loud frame belongs to the sound. */
        const val PRE_ROLL_MILLIS = 100L

        /** A finished clip waits this long, and is let go if the VAD takes it for speech meanwhile. */
        const val HOLD_MILLIS = 300L
    }
}
