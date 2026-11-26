package com.opendroid.ai.core.voice

/**
 * What the phone says out loud, and when: her lines in her own voice, and every other line
 * the phone's voices say. Her ears hear the room, the phone's speaker included, so a
 * stretch of speech that falls while the phone speaks, or just after, is the phone and not
 * him ([com.opendroid.ai.core.life.ears.HearingRules.cleanPart]); and a transcript that
 * reads like a line just said is the phone too
 * ([com.opendroid.ai.core.life.ears.HearingRules.soundsLikeThePhone]).
 *
 * [TextToSpeechEngine] says when each line starts and ends. Held in memory only, and only
 * for [KEEP_MILLIS]: the text of what was said is kept for that comparison and for nothing
 * else.
 */
object VoiceOut {

    /** One line said out loud. [endedAt] is null while it is still being said. */
    class Spell(
        val id: String,
        val text: String,
        val startedAt: Long,
        val endedAt: Long?,
        /** When his voice came in over it and cut it off, if it did. */
        val cutByHimAt: Long?,
        /**
         * Where each word of [text] ends, as it is heard, on [clock]: from her own voice,
         * exact at the edges of her clauses and estimated inside one. Empty where the voice
         * cannot tell (the phone's voice, a clip).
         */
        val marks: List<WordMark> = emptyList(),
        /**
         * How much of [text] he has heard: its characters before this, by the track's own
         * account of what left the speaker. Null where the voice cannot tell.
         */
        val heardUntil: Int? = null,
    ) {
        /** The part of [text] that was heard: all of it where the voice cannot tell. */
        fun heardText(): String = heardUntil?.let { text.take(it.coerceIn(0, text.length)) } ?: text

        internal fun with(
            endedAt: Long? = this.endedAt,
            cutByHimAt: Long? = this.cutByHimAt,
            marks: List<WordMark> = this.marks,
            heardUntil: Int? = this.heardUntil,
        ) = Spell(id, text, startedAt, endedAt, cutByHimAt, marks, heardUntil)
    }

    /** A word of a line ends at [charEnd] of its text, heard at [atMillis] on [clock]. */
    data class WordMark(val charEnd: Int, val atMillis: Long)

    /** The clock all of the ears' times are on: monotonic milliseconds. Replaced in tests. */
    @Volatile var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    private val lock = Any()
    private val spells = ArrayList<Spell>()

    /**
     * The phone has started to say [text], under [id]. [heardUntil] is 0 for a voice that
     * tells how much of its line was heard ([heard]); null for one that cannot.
     */
    fun started(id: String, text: String, heardUntil: Int? = null) = synchronized(lock) {
        val now = clock()
        prune(now)
        spells.removeAll { it.id == id }
        spells += Spell(id, text, now, null, null, heardUntil = heardUntil)
        if (spells.size > MAX_SPELLS) spells.removeAt(0)
    }

    /** The line under [id] has ended: said to its end, cut off, or never said. Unknown ids are ignored. */
    fun ended(id: String) = synchronized(lock) {
        val i = spells.indexOfFirst { it.id == id && it.endedAt == null }
        if (i >= 0) spells[i] = spells[i].with(endedAt = clock())
    }

    /**
     * More words of the line under [id] are on their way to the speaker, each ending when
     * [marks] says. Kept in order; a line that has ended, or is unknown, is left alone.
     */
    fun marked(id: String, marks: List<WordMark>) = synchronized(lock) {
        if (marks.isEmpty()) return@synchronized
        val i = spells.indexOfFirst { it.id == id && it.endedAt == null }
        if (i >= 0) spells[i] = spells[i].with(marks = (spells[i].marks + marks).sortedBy { it.atMillis })
    }

    /**
     * He has heard the line under [id] up to its character [until]. Only ever further on.
     * Unknown ids are ignored; an ended line keeps what was heard of it.
     */
    fun heard(id: String, until: Int) = synchronized(lock) {
        val i = spells.indexOfFirst { it.id == id }
        if (i >= 0) {
            val s = spells[i]
            if (s.heardUntil == null || until > s.heardUntil) spells[i] = s.with(heardUntil = until)
        }
    }

    /** His voice came in over the line being said, from [at] on. */
    fun cutByHim(at: Long) = synchronized(lock) {
        for (i in spells.indices) {
            val s = spells[i]
            if (s.endedAt == null && s.cutByHimAt == null) spells[i] = s.with(endedAt = null, cutByHimAt = maxOf(at, s.startedAt))
        }
    }

    /** True while a line is being said. */
    val playing: Boolean get() = playingSince() != null

    /** When the line being said started, or null when nothing is being said. */
    fun playingSince(): Long? = synchronized(lock) {
        val now = clock()
        spells.filter { it.endedAt == null && it.startedAt > now - LONGEST_LINE_MILLIS }.minOfOrNull { it.startedAt }
    }

    /** The lines said, or being said, that ended after [since]; oldest first. */
    fun since(since: Long): List<Spell> = synchronized(lock) {
        prune(clock())
        spells.filter { (it.endedAt ?: Long.MAX_VALUE) >= since }
    }

    /** Forgets everything (her ears closed, or a test). */
    fun clear() = synchronized(lock) { spells.clear() }

    private fun prune(now: Long) {
        // A line that never reported its end is let go of after a while, so the ears do not stay deaf.
        spells.removeAll { (it.endedAt ?: (it.startedAt + LONGEST_LINE_MILLIS)) < now - KEEP_MILLIS }
    }

    /** How long a said line is remembered after it ended. */
    const val KEEP_MILLIS = 60_000L

    /** A line still "being said" after this long is taken to have ended unreported. */
    const val LONGEST_LINE_MILLIS = 5 * 60_000L

    private const val MAX_SPELLS = 16
}
