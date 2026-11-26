package com.opendroid.ai.core.life.ears

/**
 * What of his speech is read again, and when (CONTINUOUS_PLAN Phase 1, "Changed, her ears").
 * Pure: the times of a stretch of his speech give the windows the recogniser reads.
 *
 * His speech is never cut into messages. While he talks it is one stretch ([HisStretch]), and
 * every [CHUNK_MILLIS] the newest 2 s of it is a chunk. At each chunk the recogniser reads the
 * trailing [TRAIL_MIN_MILLIS]-[TRAIL_MAX_MILLIS] again ([trailing]), reaching back over what it
 * read before, since SenseVoice reads a word better with what came before it. The whole stretch
 * is read once more, whole, at his next pause of [SETTLE_PAUSE_MILLIS] or more ([settled]): that
 * reading is settled. A stretch that goes on past [MAX_SETTLE_MILLIS] with no such pause has
 * its first part settled at the latest pause of his inside it ([cutAt]), and goes on.
 *
 * Reading 30 s again every 2 s would keep a big core busy all the time (SenseVoice is not a
 * streaming model), so only the trailing window is read at each chunk (D55 measures the cost).
 */
object Redecode {

    /** A chunk of his speech: the newest this long of it, read at its end. */
    const val CHUNK_MILLIS = 2_000L

    /** The trailing window read again at a chunk: this long, unless a pause of his lies 6-10 s back. */
    const val TRAIL_MILLIS = 8_000L

    /** The trailing window starts no later than this before the chunk's end... */
    const val TRAIL_MIN_MILLIS = 6_000L

    /** ...and no earlier than this. A stretch no longer than this is read whole. */
    const val TRAIL_MAX_MILLIS = 10_000L

    /** A pause of his this long settles the stretch: read whole, once. */
    const val SETTLE_PAUSE_MILLIS = 1_000L

    /** A stretch is read whole up to this long; past it its first part is settled. */
    const val MAX_SETTLE_MILLIS = 30_000L

    /** A long stretch's first part is cut at a pause of his no earlier than this into it. */
    const val MIN_SETTLE_CUT_MILLIS = 20_000L

    /** The VAD says "speech" until this much silence has gone by ([SherpaPipeline.MIN_SILENCE_SECONDS]). */
    const val VAD_HANG_MILLIS = 500L

    /** The VAD says "speech" this long after speech has begun (its least speech, 0.25 s). */
    const val ONSET_LAG_MILLIS = 250L

    /** What comes before the VAD's "speech" is kept with a stretch, so its first word is whole. */
    const val PREROLL_MILLIS = 400L

    /** A little quiet kept after his last word, so it is not clipped. */
    const val END_PAD_MILLIS = 150L

    /** A pause inside a stretch at least this long is a place a window may start or a cut may fall. */
    const val GAP_MIN_MILLIS = 200L

    /**
     * A stretch of his speech to read: [from] until [to]. [newFrom] is where the part not read
     * in an earlier window begins (the chunk's start); [settled] when this reading is final.
     */
    data class Window(val from: Long, val to: Long, val newFrom: Long, val settled: Boolean) {
        val millis: Long get() = to - from
    }

    /**
     * The window read again at a chunk that ran from [chunkFrom] until [at], in a stretch that
     * began at [stretchFrom], with his pauses in it so far ([gaps]). A stretch of up to
     * [TRAIL_MAX_MILLIS] is read whole. A longer one is read from the middle of his latest pause
     * that lies [TRAIL_MAX_MILLIS] to [TRAIL_MIN_MILLIS] back, so the window does not start
     * inside a word; without such a pause, from [TRAIL_MILLIS] back.
     */
    fun trailing(stretchFrom: Long, chunkFrom: Long, at: Long, gaps: List<LongRange>): Window {
        if (at - stretchFrom <= TRAIL_MAX_MILLIS) return Window(stretchFrom, at, chunkFrom, settled = false)
        val earliest = at - TRAIL_MAX_MILLIS
        val latest = at - TRAIL_MIN_MILLIS
        val pause = gaps.map { middle(it) }.filter { it in earliest..latest }.maxOrNull()
        return Window(pause ?: (at - TRAIL_MILLIS), at, chunkFrom, settled = false)
    }

    /**
     * The settled reading of a stretch's part from [from] until his last word ended at
     * [lastWordEnd], with [END_PAD_MILLIS] after it; [newFrom] is where the last chunk began.
     */
    fun settled(from: Long, lastWordEnd: Long, newFrom: Long): Window {
        val to = maxOf(from, lastWordEnd) + END_PAD_MILLIS
        return Window(from, to, newFrom.coerceIn(from, to), settled = true)
    }

    /**
     * Where the first part of a stretch that has gone on from [from] until [at] with no pause of
     * [SETTLE_PAUSE_MILLIS] is cut, to be settled: in the middle of his latest pause between
     * [MIN_SETTLE_CUT_MILLIS] in and [at]; without one, at [at] itself.
     */
    fun cutAt(from: Long, at: Long, gaps: List<LongRange>): Long =
        gaps.map { middle(it) }.filter { it in (from + MIN_SETTLE_CUT_MILLIS)..at }.maxOrNull() ?: at

    private fun middle(gap: LongRange): Long = (gap.first + gap.last) / 2
}
