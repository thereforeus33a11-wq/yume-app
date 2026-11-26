package com.opendroid.ai.core.mind

/**
 * What her mind has counted of itself since it started ([HerMind.Counts]), as the numbers stood
 * at one moment: a copy that nothing changes afterwards, for her log ([logLine]) and for his
 * status card. Numbers only (I8): counts, a clock time and durations, never a word of his or
 * hers and nothing that was heard.
 *
 * Each number is read once, one after the other, while her mind may be in the middle of a beat:
 * two of them can be a beat apart, and none is ever half written.
 */
data class MindCounts(
    /** When her mind was started ([HerMind.start]); 0 for a mind that was never started. */
    val sinceMillis: Long = 0,
    /** Beats begun: every call of her stream, the ones that fold her window among them. */
    val beats: Int = 0,
    /** Of them, listening beats: begun on a new piece of his speech while he was still talking and she was not. */
    val listening: Int = 0,
    /** Beats that did not go through, or whose answer broke off. */
    val failed: Int = 0,
    /** Times she folded her window, a piece or all of it. */
    val compactions: Int = 0,
    /** Times the older sound of his voice was let go of after a beat. */
    val smallCompactions: Int = 0,
    /** Lines she had ready at his pause that went to her voice. */
    val readySaid: Int = 0,
    /** Lines she had ready at his pause that did not: he had kept talking, or they went to the chat instead. */
    val readyNotSaid: Int = 0,
    /** Cut-ins of hers that went to her voice. */
    val cutsSaid: Int = 0,
    /** Cut-ins of hers that did not: he had kept talking, or they went to the chat instead. */
    val cutsNotSaid: Int = 0,
    /** Times the app's one reflex faded her voice at a word because he talked over her. */
    val trailOffs: Int = 0,
    /** Lines of hers of which he heard at least a part. */
    val linesAloud: Int = 0,
    /** Lines of hers written to him in the chat. */
    val linesToChat: Int = 0,
    /** Times his voice or a message of his woke her. */
    val wokenByHim: Int = 0,
    /** Times her sleep was looked at. */
    val sleepLooks: Int = 0,
    /** The longest time between the starts of two beats in a row that both began while he was talking. */
    val maxGapWhileHeTalksMillis: Long = 0
) {
    /**
     * The one line of her log these numbers make, at [nowMillis]: how long her mind has run, then
     * each count under a fixed label. Nothing else is ever put into it.
     */
    fun logLine(nowMillis: Long, stopped: Boolean): String {
        val seconds = (nowMillis - sinceMillis).coerceAtLeast(0) / 1_000
        return "Her mind's counts, ${if (stopped) "stopped after" else "running"} $seconds s: " +
            "beats $beats, listening $listening, longest gap while he talks $maxGapWhileHeTalksMillis ms, " +
            "failed $failed, compactions $compactions, small compactions $smallCompactions, " +
            "ready said $readySaid, ready not said $readyNotSaid, cuts said $cutsSaid, cuts not said $cutsNotSaid, " +
            "trail-offs $trailOffs, lines aloud $linesAloud, lines to chat $linesToChat, " +
            "woken by him $wokenByHim, sleep looks $sleepLooks"
    }
}
