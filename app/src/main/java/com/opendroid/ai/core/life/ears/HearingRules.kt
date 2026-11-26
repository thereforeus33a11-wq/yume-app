package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.voice.VoiceOut

/**
 * The rules her ears go by between hearing a sound and handing on words (OWN_LIFE_PLAN
 * phase 3, PRESENCE_PLAN §2). Pure, so that each is tested on its own.
 *
 *  - Speech under [MIN_SEGMENT_MILLIS] is let go of, and so are words under [MIN_WORDS].
 *  - The phone's own voice is not his: what falls while the phone speaks, or within
 *    [TAIL_MILLIS] after, is cut away ([cleanPart]), and a transcript that reads like a
 *    line the phone just said is dropped ([soundsLikeThePhone]).
 *  - His voice coming in over hers cuts her off ([BargeIn]), only where the phone cancels
 *    its own echo, since otherwise her voice would cut itself off.
 */
object HearingRules {

    /** The clock every time of the ears is on ([VoiceOut.clock]). */
    fun now(): Long = VoiceOut.clock()

    /** Shorter speech is let go of. */
    const val MIN_SEGMENT_MILLIS = 400L

    /** Fewer words are let go of. */
    const val MIN_WORDS = 2

    /** How long after the phone stops speaking the ears still take what they hear for the phone. */
    const val TAIL_MILLIS = 1_500L

    /** How long after a line a transcript is still compared with it. */
    const val ECHO_TEXT_MILLIS = 30_000L

    /** How much of a transcript's words must be in a line just said for it to be that line. */
    const val ECHO_TEXT_SHARE = 0.8

    /** How long he must talk over her before she is cut off. */
    const val BARGE_IN_MILLIS = 600L

    /**
     * How long the VAD takes to say speech has begun after it has: what he says over her is
     * his from this long before that.
     */
    const val ONSET_MILLIS = 350L

    /**
     * The longest stretch of [start]..[end] (a segment's times) that does not fall while
     * the phone spoke or within [TAIL_MILLIS] after, given what it said ([spells]). A line
     * his voice came in over is the phone until it really ended, with no tail: her voice
     * goes on past the moment he came in (it trails off at a word, or plays on), so what he
     * says over it on the loudspeaker is lost until Phase 2. Null when nothing of the
     * segment is left.
     */
    fun cleanPart(start: Long, end: Long, spells: List<VoiceOut.Spell>, tail: Long = TAIL_MILLIS): LongRange? {
        val windows = spells.map { s ->
            val after = if (s.cutByHimAt != null) 0L else tail
            s.startedAt until ((s.endedAt ?: Long.MAX_VALUE - after) + after)
        }.filter { !it.isEmpty() }.sortedBy { it.first }
        var pieces = listOf(start until end)
        for (w in windows) {
            pieces = pieces.flatMap { p ->
                if (w.last < p.first || w.first > p.last) listOf(p)
                else listOf(p.first until w.first, (w.last + 1) until (p.last + 1)).filter { !it.isEmpty() }
            }
        }
        return pieces.maxByOrNull { it.last - it.first }
    }

    /** True when the segment [start]..[end] is the speech that cut off one of [spells]. */
    fun cutHerOff(start: Long, end: Long, spells: List<VoiceOut.Spell>): Boolean =
        spells.any { s -> s.cutByHimAt.let { it != null && it in (start - ONSET_MILLIS)..end } }

    /**
     * True when [transcript] reads like one of the lines the phone said within
     * [ECHO_TEXT_MILLIS] before [heardAt]: [ECHO_TEXT_SHARE] of its words are in them. Of a
     * line in her own voice only what left the speaker counts ([VoiceOut.Spell.heardText]):
     * the words after the place her voice trailed off at were never in the room.
     */
    fun soundsLikeThePhone(transcript: String, heardAt: Long, spells: List<VoiceOut.Spell>): Boolean {
        val heard = tokens(transcript)
        if (heard.isEmpty()) return false
        val said = spells.filter { (it.endedAt ?: Long.MAX_VALUE) >= heardAt - ECHO_TEXT_MILLIS }
            .flatMap { tokens(it.heardText()) }.toHashSet()
        if (said.isEmpty()) return false
        val found = heard.count { it in said }
        return found >= heard.size * ECHO_TEXT_SHARE
    }

    /**
     * How many words [text] holds: a run of letters or digits is one, and a run of
     * Japanese, Chinese or Korean characters counts one for every two of them.
     */
    fun words(text: String): Int {
        var count = 0
        var latin = false
        var cjk = 0
        fun endCjk() {
            if (cjk > 0) count += (cjk + 1) / 2
            cjk = 0
        }
        for (ch in text) {
            when {
                isCjk(ch) -> {
                    latin = false
                    cjk++
                }
                ch.isLetterOrDigit() -> {
                    endCjk()
                    if (!latin) count++
                    latin = true
                }
                else -> {
                    endCjk()
                    latin = false
                }
            }
        }
        endCjk()
        return count
    }

    /** The words of [text], lowercased, for comparison: Latin words whole, CJK characters one by one. */
    internal fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        val word = StringBuilder()
        fun flush() {
            if (word.isNotEmpty()) out += word.toString()
            word.setLength(0)
        }
        for (ch in text.lowercase()) {
            when {
                isCjk(ch) -> {
                    flush()
                    if (ch !in KANA_MARKS) out += ch.toString()
                }
                ch.isLetterOrDigit() || ch == '\'' -> word.append(ch)
                else -> flush()
            }
        }
        flush()
        return out.map { it.trim('\'') }.filter { it.isNotEmpty() }
    }

    private fun isCjk(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
            block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
            block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS && ch in 'ｦ'..'ﾟ'
    }

    private val KANA_MARKS = setOf('ー', 'ｰ')

    /**
     * When his talking over her cuts her off. Fed every frame with whether the VAD hears
     * speech: once speech has gone on for [BARGE_IN_MILLIS] while a line is being said, on a
     * microphone that cancels the phone's echo, [step] gives the time that speech came in
     * (or the line started, if he was already talking). The caller then [confirmed] it (she
     * is cut off, once per line) or [vetoed] it (it was not his voice), after which it asks
     * again each [BARGE_IN_MILLIS] while the speech goes on, still from when it came in.
     */
    class BargeIn(private val needMillis: Long = BARGE_IN_MILLIS) {
        private var speechSince: Long? = null
        private var askAt: Long? = null
        private var firedFor: Long? = null

        fun step(now: Long, playingSince: Long?, speech: Boolean, echoCancelled: Boolean): Long? {
            if (!speech) {
                speechSince = null
                askAt = null
                return null
            }
            val since = speechSince ?: now.also { speechSince = it }
            if (playingSince == null || !echoCancelled || firedFor == playingSince) return null
            val from = maxOf(since, playingSince)
            if (now - from < needMillis) return null
            askAt?.let { if (now < it) return null }
            return from
        }

        /** She was cut off for the line that started at [playingSince]. */
        fun confirmed(playingSince: Long) {
            firedFor = playingSince
            askAt = null
        }

        /** The voice was not his: it is asked again after another [BARGE_IN_MILLIS] of speech. */
        fun vetoed(now: Long) {
            askAt = now + needMillis
        }

        fun reset() {
            speechSince = null
            askAt = null
            firedFor = null
        }
    }
}
