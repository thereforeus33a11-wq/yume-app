package com.opendroid.ai.core.life.ears

import javax.inject.Inject
import javax.inject.Singleton

/**
 * What her ears overheard and were not told to her, for her next prompt (OWN_LIFE_PLAN
 * phase 3b): his voice not said to her, his laughs and coughs, and before his voice is
 * enrolled a sound near the phone that came right after her line. A ring in memory only
 * (I6): at most [KEEP_MILLIS] old, [MAX_LINES] lines and [MAX_CHARS] characters of his
 * words, the oldest let go first. Beside the lines, what was only counted since she last
 * heard of it: how long other voices talked near the phone, and before enrolment how long
 * anyone did, with no words.
 *
 * Her next prompt takes it once ([take]); a prompt built again for the same turn within
 * [REBUILD_MILLIS] (a second try without a picture) is given the same again. It is cleared
 * when she lies down to sleep and when her ears are switched off ([clear]).
 */
@Singleton
class Overheard internal constructor(
    /** The wall clock, by which lines are shown and grow old. */
    private val clock: () -> Long,
) {
    @Inject
    constructor() : this(System::currentTimeMillis)

    /**
     * One thing overheard. [text] is his words as the phone made them out, null for a sound
     * (a laugh: [how] says which). [his] is false for a sound near the phone whose voice could
     * not be told (his is not enrolled). [atMillis] is on the wall clock. [language] is the
     * recogniser's tag for the language of the words ([Heard.language]), null without words.
     */
    class Line(val atMillis: Long, val text: String?, val how: List<String>, val his: Boolean, val language: String? = null) {
        // Words overheard must never end up in a log by way of toString.
        override fun toString(): String = "Overheard.Line(words=${text != null}, ${how.size} notes)"
    }

    /** What her prompt is told: the lines, oldest first, and what was counted since [sinceMillis]. */
    class Taken(
        val lines: List<Line>,
        /** How long other voices than his talked near the phone, in milliseconds. */
        val othersMillis: Long,
        /** How long anyone talked near the phone, not to her, before his voice was enrolled. */
        val anyoneMillis: Long,
        /** Since when the counts run: the last time she was told, or when the ears opened. */
        val sinceMillis: Long,
    ) {
        val isEmpty: Boolean get() = lines.isEmpty() && othersMillis < MIN_COUNTED_MILLIS && anyoneMillis < MIN_COUNTED_MILLIS

        override fun toString(): String = "Overheard.Taken(${lines.size} lines)"
    }

    private val lock = Any()
    private val lines = ArrayList<Line>()
    private var othersMillis = 0L
    private var anyoneMillis = 0L
    private var since = 0L
    private var shown: Taken? = null
    private var shownAt = 0L

    /** Keeps [line], and lets the oldest go past the bounds. */
    fun add(line: Line) = synchronized(lock) {
        if (since == 0L) since = line.atMillis
        lines += line
        prune(clock())
    }

    /** Another voice talked near the phone for [millis] and was counted only. */
    fun countOthers(millis: Long) = synchronized(lock) {
        if (since == 0L) since = clock()
        othersMillis += millis.coerceAtLeast(0)
    }

    /** Someone talked near the phone, not to her, before his voice was enrolled, for [millis]. */
    fun countAnyone(millis: Long) = synchronized(lock) {
        if (since == 0L) since = clock()
        anyoneMillis += millis.coerceAtLeast(0)
    }

    /**
     * What her next prompt is told, once; null when there is nothing. A prompt built again
     * within [REBUILD_MILLIS] gets the same, with anything heard since.
     */
    fun take(): Taken? = synchronized(lock) {
        val now = clock()
        prune(now)
        val again = shown?.takeIf { now - shownAt <= REBUILD_MILLIS }
        val fresh = Taken(lines.toList(), othersMillis, anyoneMillis, if (since == 0L) now else since)
        val out = if (again == null) fresh else Taken(again.lines + fresh.lines, again.othersMillis + fresh.othersMillis, again.anyoneMillis + fresh.anyoneMillis, again.sinceMillis)
        lines.clear()
        othersMillis = 0
        anyoneMillis = 0
        since = now
        if (out.isEmpty) {
            shown = null
            return null
        }
        shown = out
        if (again == null) shownAt = now
        out
    }

    /**
     * What [take] would hand her next prompt now, without taking it: nothing is cleared and the
     * time of what was last shown does not move. For a try of her brain on his tap, which must
     * not use up what her next real prompt is told.
     */
    fun peek(): Taken? = synchronized(lock) {
        val now = clock()
        prune(now)
        val again = shown?.takeIf { now - shownAt <= REBUILD_MILLIS }
        val fresh = Taken(lines.toList(), othersMillis, anyoneMillis, if (since == 0L) now else since)
        val out = if (again == null) fresh else Taken(again.lines + fresh.lines, again.othersMillis + fresh.othersMillis, again.anyoneMillis + fresh.anyoneMillis, again.sinceMillis)
        out.takeUnless { it.isEmpty }
    }

    /** How many lines are held now, for a test or the status card. */
    fun size(): Int = synchronized(lock) {
        prune(clock())
        lines.size
    }

    /** Forgets everything: she lay down to sleep, or her ears were switched off. */
    fun clear() = synchronized(lock) {
        lines.clear()
        othersMillis = 0
        anyoneMillis = 0
        since = 0
        shown = null
        shownAt = 0
    }

    private fun prune(now: Long) {
        lines.removeAll { now - it.atMillis > KEEP_MILLIS }
        while (lines.size > MAX_LINES) lines.removeAt(0)
        while (lines.sumOf { it.text?.length ?: 0 } > MAX_CHARS && lines.isNotEmpty()) lines.removeAt(0)
    }

    companion object {
        /** A line older than this is let go of. */
        const val KEEP_MILLIS = 20 * 60_000L

        /** At most this many lines are held. */
        const val MAX_LINES = 40

        /** At most this many characters of his words are held. */
        const val MAX_CHARS = 2_000

        /** A prompt built again this soon for the same turn is told the same. */
        const val REBUILD_MILLIS = 90_000L

        /** Talk counted for less than this is not worth telling her. */
        const val MIN_COUNTED_MILLIS = 3_000L
    }
}
