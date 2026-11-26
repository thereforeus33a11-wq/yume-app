package com.opendroid.ai.core.voice.own

/**
 * The sizes of her one voice track: at the phone's own output rate, a buffer of about
 * [BUFFER_MILLIS], written in blocks of [BLOCK_MIN_MILLIS]-[BLOCK_MAX_MILLIS], each a whole
 * number of the output's bursts (what the platform's fast path moves at a time). A small
 * buffer is what lets her voice stop at a word: what is in it is past changing. Pure.
 */
object TrackSizing {

    const val BUFFER_MILLIS = 60
    const val BUFFER_MIN_MILLIS = 40
    const val BUFFER_MAX_MILLIS = 80
    const val BLOCK_MIN_MILLIS = 10
    const val BLOCK_MAX_MILLIS = 20

    /** The rate a phone that does not say runs at. */
    const val DEFAULT_RATE = 48_000

    /**
     * [rate] (frames a second), [burstFrames] (one burst of the output), [blockFrames] (one
     * write), [bufferFrames] (what the track holds and plays from), [capacityFrames] (what
     * it is built with: at least the platform's minimum).
     */
    data class Sizes(val rate: Int, val burstFrames: Int, val blockFrames: Int, val bufferFrames: Int, val capacityFrames: Int)

    /**
     * The sizes for an output at [rate] moving [burst] frames at a time (null or nonsense
     * where the phone does not say), whose smallest buffer is [minBufferFrames].
     */
    fun of(rate: Int?, burst: Int?, minBufferFrames: Int): Sizes {
        val r = rate?.takeIf { it in 8_000..384_000 } ?: DEFAULT_RATE
        val b = burst?.takeIf { it in 16..(r / 25) } ?: (r / 200)
        fun frames(ms: Int) = r * ms / 1000
        // A block of whole bursts: the fewest that make 10 ms, or one burst if that is longer.
        var block = b * ((frames(BLOCK_MIN_MILLIS) + b - 1) / b)
        if (block > frames(BLOCK_MAX_MILLIS)) block = maxOf(b, frames(BLOCK_MAX_MILLIS) / b * b)
        // A buffer of whole bursts near 60 ms, within 40-80 ms, and at least two blocks.
        var buffer = b * ((frames(BUFFER_MILLIS) + b - 1) / b)
        if (buffer > frames(BUFFER_MAX_MILLIS)) buffer = maxOf(b, frames(BUFFER_MAX_MILLIS) / b * b)
        if (buffer < frames(BUFFER_MIN_MILLIS)) buffer = b * ((frames(BUFFER_MIN_MILLIS) + b - 1) / b)
        buffer = maxOf(buffer, 2 * block)
        return Sizes(r, b, block, buffer, maxOf(buffer, minBufferFrames))
    }
}

/** Where blocks of her voice are written: the track. Returns frames taken, or below 0 for an error. */
fun interface FrameSink {
    fun write(frames: FloatArray, offset: Int, count: Int): Int
}

/**
 * Her one live track, as her voice drives it ([HerVoiceOut]): the phone's own
 * ([AndroidLiveOutput]), or one a test plays by hand.
 */
interface LiveTrack {
    fun play()

    /**
     * Writes [count] frames of [frames] from [offset], waiting for room. A track paused or
     * flushed meanwhile may take fewer. Returns frames taken, or below 0 for an error.
     */
    fun write(frames: FloatArray, offset: Int, count: Int): Int

    /** Stops taking frames to the speaker; what is written stays until [flush]. */
    fun pause()

    /** Drops what was written and not yet heard; the track counts its frames from 0 again. */
    fun flush()

    fun release()

    /** The track's own timestamp (a frame that left the speaker, at a moment of the monotonic clock), or null while it has none. */
    fun timestamp(): PlaybackTruth.Stamp?

    /** The frames the track says it has played since it was last flushed. */
    fun head(): Long
}

/** Where her live track comes from: the phone's output, its sizes, and a track at them. */
interface LiveOutput {
    val sizes: TrackSizing.Sizes

    /** A new track at [sizes]. Throws where the phone will not make one. */
    fun open(): LiveTrack
}

/**
 * Writes her voice to the track in blocks of at most [blockFrames], so that nothing is
 * handed over far ahead of being heard and a stop is seen between two blocks. A sink that
 * takes part of a block is given the rest. Pure.
 */
class BlockWriter(val blockFrames: Int, private val sink: FrameSink) {

    init {
        require(blockFrames > 0) { "a block holds at least one frame" }
    }

    /**
     * Writes [count] frames of [frames] from [offset], block by block, until all are taken,
     * [stop] says to stop, or the sink fails or takes nothing. Returns the frames taken.
     */
    fun write(frames: FloatArray, offset: Int = 0, count: Int = frames.size - offset, stop: () -> Boolean = { false }): Int {
        var done = 0
        while (done < count && !stop()) {
            val n = sink.write(frames, offset + done, minOf(blockFrames, count - done))
            if (n <= 0) break
            done += n
        }
        return done
    }
}

/**
 * How far he has heard her track: playback truth, from the track's own timestamp (the frame
 * that left the speaker at a moment of the monotonic clock), carried forward to now at the
 * track's rate while it plays. Where the platform gives no timestamp yet (the first moments
 * of a track) the frame the track says it has played stands in. Never past what was
 * written, and never back: a later reading that says less does not unsay what was heard.
 * Pure: the readings are given to it.
 */
class PlaybackTruth(val rate: Int) {

    /** The track's timestamp: [frames] had been heard at [nanos] (System.nanoTime's clock). */
    data class Stamp(val frames: Long, val nanos: Long)

    private var heard = 0L

    /**
     * The frames heard at [nowNanos], given the track's [stamp] (null where it has none),
     * the frame it says it has played ([head]), whether it is [playing], and the frames
     * [written] to it.
     */
    fun heard(stamp: Stamp?, head: Long, playing: Boolean, written: Long, nowNanos: Long): Long {
        val raw = if (stamp != null && stamp.frames in 0..written) {
            if (playing) stamp.frames + (nowNanos - stamp.nanos).coerceAtLeast(0) * rate / 1_000_000_000L else stamp.frames
        } else {
            head
        }
        heard = raw.coerceIn(heard, maxOf(heard, written))
        return heard
    }

    /** What was heard at the last reading. */
    fun last(): Long = heard

    /** When frame [frame] is heard (or was), in nanoseconds, when [heardNow] frames are heard at [nowNanos]. */
    fun nanosOf(frame: Long, heardNow: Long, nowNanos: Long): Long = nowNanos + (frame - heardNow) * 1_000_000_000L / rate

    /** The track was emptied: it counts from 0 again. */
    fun reset() {
        heard = 0
    }
}
