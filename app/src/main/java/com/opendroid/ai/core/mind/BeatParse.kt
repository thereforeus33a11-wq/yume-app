package com.opendroid.ai.core.mind

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaPrompts

/**
 * What she wrote in a beat (CONTINUOUS_PLAN §2.5), sorted by where each line goes. The marks of
 * her stream are read here; every other line is read exactly as a moment of her own is
 * ([PersonaOwnTime.parse]): her `<<` thoughts and unmarked lines are hers alone, `note:`,
 * `feel:`, `next:`, `sleep:`, `go:` and `wonder:` go where they go today, and a `>>` line is her
 * one command, by the rule of [com.opendroid.ai.core.persona.PersonaActions]. Nothing she wrote
 * is dropped for not fitting: a marked line the app can do nothing with stays a thought of hers.
 *
 * [Stream] reads a beat while it is still being written, so that its first word acts at once:
 * each line as it ends, and the words of a `say:`, a `cut: now` or a `change:` clause by clause,
 * for her voice to start on.
 */
object BeatParse {

    /**
     * The one small noise a stance names (§2.5), or none: her own noises, as her library page on her
     * sound has them (kisaragi-sound, "The noises") and her card's words for listening ("un = yeah,
     * fuun = and i care why, hee~ = oh really"). None of them can play yet; a stance keeps it.
     */
    enum class Sound(val word: String) {
        UN("un"), MM("mm"), TCH("tch"), FUUN("fuun"), HEE("hee~"), HAH("hah?"), PFFT("pfft"), HEH("heh"), HAA("haa"), LAUGH("a laugh"), NONE("none");

        companion object {
            /** The words she may write for each, beside [word]: without its mark, or as she would say her laugh. */
            private val ALSO = mapOf("hee" to HEE, "hah" to HAH, "laugh" to LAUGH, "her laugh" to LAUGH, "my laugh" to LAUGH)

            fun of(text: String): Sound? {
                val t = text.trim().trimEnd('.', '!').trim().lowercase()
                return entries.firstOrNull { it.word == t } ?: ALSO[t]
            }

            /** The list she is offered after `mm:`, in the order of [entries]. */
            val OFFERED: String get() = entries.joinToString(" / ") { it.word }

            /** Every word that names a noise (not `none`), as she may write it: for reading a beat for its kinds. */
            val NAMED: Set<String> get() = entries.filter { it != NONE }.map { it.word }.toSet() + ALSO.keys
        }
    }

    /** What `attend:` names (§2.7, part 3). */
    enum class Attention(val word: String) {
        HIM("him"), ROOM("the room"), SCREEN("the screen"), READING("my reading"), NOTHING("nothing");

        companion object {
            fun of(text: String): Attention? {
                val t = text.trim().trimEnd('.').lowercase().removePrefix("on ")
                return entries.firstOrNull { it.word == t || it.word.removePrefix("the ").removePrefix("my ") == t }
            }
        }
    }

    sealed class Act {
        object Hush : Act()
        data class Stance(val how: String, val sound: Sound?) : Act()

        /** `ready: <words>`; [words] null for `ready: none`. */
        data class Ready(val words: String?) : Act()
        data class Cut(val atBreath: Boolean, val words: String) : Act()
        data class Heard(val text: String) : Act()
        object GoOn : Act()
        object Stop : Act()
        object Yield : Act()
        object Hold : Act()
        data class Change(val words: String) : Act()
        data class Say(val words: String) : Act()
        data class Attend(val what: Attention) : Act()
        data class Recall(val words: String) : Act()
        data class TalkedOver(val choice: TalkedOverChoice) : Act()

        /** `want:`, `project:`, `doing:`, `expect:` and `read:`: kept as her thoughts, under their mark. */
        data class Drive(val mark: String, val text: String) : Act()

        /** Whether this act puts words in her voice. */
        val speaks: Boolean get() = this is Say || this is Cut || this is Change || (this is Ready && words != null)
    }

    /** One beat of hers, read. */
    data class Beat(
        val acts: List<Act>,
        /** Every other line, read as a moment of her own is. Its [PersonaOwnTime.Moment.said] is always empty: her `say:` lines are [Act.Say]. */
        val moment: PersonaOwnTime.Moment,
        val cutOff: Boolean,
        /** Lines of hers that were not kept: she was with a kid, and they read as sexual (§1.4). */
        val kidLinesDropped: Int = 0,
        /** The beat as it stays in her window: what she wrote, without the lines that were not kept. */
        val kept: String = ""
    ) {
        val hush: Boolean get() = acts.any { it is Act.Hush }
        val ready: Act.Ready? get() = acts.lastOrNull { it is Act.Ready } as Act.Ready?
        val cut: Act.Cut? get() = acts.lastOrNull { it is Act.Cut } as Act.Cut?
        val stance: Act.Stance? get() = acts.lastOrNull { it is Act.Stance } as Act.Stance?
        val heard: List<String> get() = acts.filterIsInstance<Act.Heard>().map { it.text }
        val says: List<String> get() = acts.filterIsInstance<Act.Say>().map { it.words }
        val talkedOver: TalkedOverChoice? get() = (acts.lastOrNull { it is Act.TalkedOver } as Act.TalkedOver?)?.choice
        val attend: Attention? get() = (acts.lastOrNull { it is Act.Attend } as Act.Attend?)?.what
        val recalls: List<String> get() = acts.filterIsInstance<Act.Recall>().map { it.words }
        val drives: List<Act.Drive> get() = acts.filterIsInstance<Act.Drive>()
        val holds: Boolean get() = acts.any { it is Act.Hold }

        /** She let the beat pass: nothing but silence. */
        val passed: Boolean get() = acts.all { it is Act.Hush } && moment.passed
    }

    private const val HUSH = "hush"
    private const val STANCE = "stance:"
    private const val MM = "mm:"
    private const val READY = "ready:"
    private const val CUT = "cut:"
    private const val HEARD = "heard:"
    private const val CHANGE = "change:"
    private const val SAY = "say:"
    private const val ATTEND = "attend:"
    private const val RECALL = "recall:"
    private const val TALKED_OVER = "when talked over:"
    val DRIVES: List<String> = listOf("want:", "project:", "doing:", "expect:", "read:")

    private val LEAD = Regex("""^(?:[-*•]+\s*|\d+[.)]\s+)""")
    private val NAME_LABEL = Regex("""^(?:yume kisaragi|yume|kisaragi|you|assistant)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val QUOTES = charArrayOf('"', '\'', '“', '”', '「', '」', '`')
    private val BARE_WORDS = Regex("""^(go on|stop|yield|hold)\s*[.!…]*$""", RegexOption.IGNORE_CASE)

    /** [raw] without a list dash, a name label or quotation marks around it, so that a mark behind them still counts. */
    internal fun bare(raw: String): String {
        var line = raw.trim().replace(LEAD, "").trim()
        val label = NAME_LABEL.find(line)
        if (label != null) {
            val rest = line.substring(label.range.last + 1).trimStart()
            if (opensWithMark(rest.trimStart(*QUOTES))) line = rest
        }
        return line.trimStart(*QUOTES).trim()
    }

    private fun opensWithMark(line: String): Boolean {
        val lower = line.lowercase()
        return lower.startsWith(HUSH) || listOf(STANCE, MM, READY, CUT, HEARD, CHANGE, SAY, ATTEND, RECALL, TALKED_OVER).any { lower.startsWith(it) } ||
            DRIVES.any { lower.startsWith(it) } || BARE_WORDS.matches(lower)
    }

    private fun after(line: String, mark: String): String = line.substring(mark.length).trim()

    private fun words(text: String): String = text.trim().trimStart(*QUOTES).trimEnd(*QUOTES).trim()

    /**
     * The act of one line of hers, or null when the line is not one of her stream's marks (it is
     * then read as a moment's line is). [rest] receives what follows `hush` on the same line,
     * a thought of hers.
     */
    fun line(raw: String, rest: ((String) -> Unit)? = null): Act? {
        val line = bare(raw)
        if (line.isEmpty()) return null
        val lower = line.lowercase()
        when {
            lower.startsWith(HUSH) && (lower.length == HUSH.length || !lower[HUSH.length].isLetterOrDigit()) -> {
                val after = line.substring(HUSH.length).trimStart(' ', '.', ',', ';', ':', '!', '…', '—', '-').trim()
                if (after.isNotEmpty()) rest?.invoke(after)
                return Act.Hush
            }
            lower.startsWith(STANCE) || lower.startsWith(MM) -> {
                val body = if (lower.startsWith(STANCE)) after(line, STANCE) else line
                val parts = body.split('|')
                var how = ""
                var sound: Sound? = null
                for (part in parts) {
                    val p = part.trim()
                    if (p.lowercase().startsWith(MM)) sound = Sound.of(after(p, MM)) ?: sound else if (how.isEmpty()) how = p
                }
                return Act.Stance(how, sound)
            }
            lower.startsWith(READY) -> {
                val w = words(after(line, READY))
                return Act.Ready(w.takeUnless { it.isEmpty() || it.trimEnd('.').equals("none", ignoreCase = true) })
            }
            lower.startsWith(CUT) -> {
                val body = after(line, CUT)
                val bar = body.indexOf('|')
                val time = (if (bar >= 0) body.substring(0, bar) else body).trim().lowercase()
                val w = words(if (bar >= 0) body.substring(bar + 1) else "")
                val atBreath = time.startsWith("at his breath") || time.startsWith("at a breath") || time.startsWith("at breath")
                // A cut with no time the grammar names is a cut now; one with no words is nothing to say.
                if (w.isEmpty()) {
                    return if (bar < 0 && !time.startsWith("now") && !atBreath && time.isNotEmpty()) Act.Cut(false, words(body)) else null
                }
                return Act.Cut(atBreath, w)
            }
            lower.startsWith(HEARD) -> return Act.Heard(words(after(line, HEARD)))
            lower.startsWith(CHANGE) -> return words(after(line, CHANGE)).takeIf { it.isNotEmpty() }?.let { Act.Change(it) }
            lower.startsWith(SAY) -> return words(after(line, SAY)).takeIf { it.isNotEmpty() }?.let { Act.Say(PersonaPrompts.cleanReply(it)) }
            lower.startsWith(ATTEND) -> return Attention.of(after(line, ATTEND))?.let { Act.Attend(it) }
            lower.startsWith(RECALL) -> return after(line, RECALL).takeIf { it.isNotEmpty() }?.let { Act.Recall(it) }
            lower.startsWith(TALKED_OVER) -> return TalkedOverChoice.parse(after(line, TALKED_OVER))?.let { Act.TalkedOver(it) }
        }
        DRIVES.firstOrNull { lower.startsWith(it) }?.let { mark ->
            return after(line, mark).takeIf { it.isNotEmpty() }?.let { Act.Drive(mark.trimEnd(':'), it) }
        }
        BARE_WORDS.find(lower)?.let { match ->
            return when (match.groupValues[1].lowercase()) {
                "go on" -> Act.GoOn
                "stop" -> Act.Stop
                "yield" -> Act.Yield
                else -> Act.Hold
            }
        }
        return null
    }

    /**
     * Whether [raw], a line of hers with its [act], is a line to say that is not kept: a kid was
     * in front of her ([kid]) and it reads as sexual (§1.4, §2.11). Such a line is never said or
     * written to him, never rewritten, and counted. Her stream checks each line to say by this
     * before a word of it reaches her voice or the chat, and [parse] by the same rule.
     */
    fun notKeptToSay(raw: String, act: Act?, kid: Boolean): Boolean = kid && act?.speaks == true && KidGuard.sexual(raw)

    /**
     * Whether [raw], a line of hers with its [act], is not kept at all when a kid was in front of
     * her ([kid]): a line to say ([notKeptToSay]), or a `want:`, `project:`, `doing:`, `expect:` or
     * `read:` line, which is kept as her thought and so is checked as a thought is (§1.4, I11),
     * that reads as sexual. Her other marks are acts or his words, and are not checked here.
     */
    fun notKeptNearKid(raw: String, act: Act?, kid: Boolean): Boolean =
        notKeptToSay(raw, act, kid) || (kid && act is Act.Drive && KidGuard.sexual(raw))

    /**
     * Reads a whole beat. [cutOff]: it ran into the room it was given, so its last line may be
     * half a line: a ready or a cut there is not armed, and other half lines are read as a
     * moment reads them. [life] and [kid] are as for [PersonaOwnTime.parse]: with [kid], a line
     * to say or a drive line that reads as sexual is dropped ([notKeptNearKid]), the other lines
     * are read by the moment's rule, and [Beat.kept] is her beat without them.
     */
    fun parse(text: String, cutOff: Boolean = false, life: Set<OutingKind.Kind>? = null, kid: Boolean = false): Beat {
        val lines = text.lines()
        val lastWritten = lines.indexOfLast { it.isNotBlank() }
        val acts = ArrayList<Act>()
        val others = ArrayList<String>()
        val kept = ArrayList<String>()
        var dropped = 0
        var half = false
        for ((index, raw) in lines.withIndex()) {
            if (raw.isBlank()) {
                kept += raw
                continue
            }
            val halfLine = cutOff && index == lastWritten
            var after: String? = null
            val act = line(raw) { after = it }
            if (act == null) {
                others += raw
                // The moment's reading drops it, and counts it; her window does not keep it either.
                if (!(kid && PersonaOwnTime.notKeptNearKid(raw))) kept += raw
                continue
            }
            if (notKeptNearKid(raw, act, kid)) {
                dropped++
                continue
            }
            if (halfLine && (act is Act.Ready || act is Act.Cut || act is Act.Change)) {
                // Half a line to say is not said; it stays hers as a thought.
                half = true
                others += raw
                kept += raw
                continue
            }
            acts += act
            val rest = after
            rest?.let { others += it }
            // A thought after hush that is not kept goes, and the hush stays.
            kept += if (rest != null && kid && PersonaOwnTime.notKeptNearKid(rest)) "hush" else raw
        }
        // The moment's own reading keeps a half last line as a thought, whatever its mark.
        val momentCutOff = cutOff && others.isNotEmpty() && (half || lastIsOther(lines, lastWritten))
        val moment = PersonaOwnTime.parse(others.joinToString("\n"), cutOff = momentCutOff, life = life, kid = kid)
        return Beat(acts, moment, cutOff, dropped + moment.kidLinesDropped, kept = if (kid) kept.joinToString("\n").trim() else text)
    }

    private fun lastIsOther(lines: List<String>, lastWritten: Int): Boolean =
        lastWritten >= 0 && line(lines[lastWritten]) == null

    /** What a beat read while it streams hands on at once. */
    sealed class Early {
        /** A whole line, with its act (null: not one of her stream's marks). */
        data class Line(val index: Int, val text: String, val act: Act?) : Early()

        /** Words of a `say:`, `cut: now` or `change:` line to speak now, clause by clause; [last] ends the line. */
        data class Clause(val index: Int, val kind: Speaking, val text: String, val last: Boolean) : Early()
    }

    enum class Speaking { SAY, CUT_NOW, CHANGE }

    /** Reads a beat while it streams in. Not thread-safe: one per beat. */
    class Stream {
        private val current = StringBuilder()
        private var index = 0
        private var kind: Speaking? = null
        private var bodyStart = -1
        private var spoken = 0
        private val all = StringBuilder()

        /** Everything fed so far. */
        val text: String get() = all.toString()

        /** The line the stream ended in the middle of when it ran into her room ([finish] with `cutOff`): never handed on. */
        var half: Early.Line? = null
            private set

        fun feed(piece: String): List<Early> {
            all.append(piece)
            val out = ArrayList<Early>()
            for (ch in piece) {
                if (ch == '\n') {
                    endLine(out)
                } else {
                    current.append(ch)
                    afterChar(out)
                }
            }
            return out
        }

        /**
         * The stream has ended: the last line ends here. With [cutOff] it ran into the room it
         * was given, so a line it ended in the middle of is half a line: it is not handed on
         * (a ready or a cut there is not armed, and no last clause of it is said) but kept as
         * [half]. Clauses of it already handed on were whole, and stay said.
         */
        fun finish(cutOff: Boolean = false): List<Early> {
            val out = ArrayList<Early>()
            if (current.isNotBlank()) {
                if (cutOff) {
                    val raw = current.toString()
                    half = Early.Line(index, raw, line(raw))
                    current.setLength(0)
                    kind = null
                    bodyStart = -1
                    spoken = 0
                } else {
                    endLine(out)
                }
            } else {
                current.setLength(0)
            }
            return out
        }

        private fun afterChar(out: MutableList<Early>) {
            if (kind == null && bodyStart < 0) detect()
            val k = kind ?: return
            // A clause ends at its punctuation once what follows it is known to be a space.
            val len = current.length
            if (len < 2) return
            val last = current[len - 1]
            val before = current[len - 2]
            val endsClause = (last.isWhitespace() && before in CLAUSE_ENDS) || last in CJK_ENDS
            if (!endsClause) return
            val upTo = if (last.isWhitespace()) len - 1 else len
            val clause = current.substring(bodyStart + spoken, upTo).trim().trimStart(*QUOTES).trim()
            if (clause.length >= MIN_CLAUSE_CHARS) {
                out += Early.Clause(index, k, clause, last = false)
                spoken = upTo - bodyStart
            }
        }

        /** Whether the line so far opens a line to speak, and where its words begin. */
        private fun detect() {
            val raw = current.toString()
            val lead = raw.length - raw.trimStart().length
            val bareLine = bare(raw)
            val offset = raw.indexOf(bareLine.take(4)).takeIf { it >= 0 } ?: lead
            val lower = bareLine.lowercase()
            when {
                lower.startsWith(SAY) -> start(Speaking.SAY, offset + SAY.length)
                lower.startsWith(CHANGE) -> start(Speaking.CHANGE, offset + CHANGE.length)
                lower.startsWith(CUT) -> {
                    val bar = raw.indexOf('|', offset)
                    if (bar < 0) return
                    val time = raw.substring(offset + CUT.length, bar).trim().lowercase()
                    if (time.startsWith("now")) start(Speaking.CUT_NOW, bar + 1) else bodyStart = Int.MAX_VALUE
                }
                // Long enough to know it is no line to speak.
                bareLine.length > 16 -> bodyStart = Int.MAX_VALUE
            }
        }

        private fun start(k: Speaking, at: Int) {
            kind = k
            bodyStart = at
            spoken = 0
        }

        private fun endLine(out: MutableList<Early>) {
            val raw = current.toString()
            val k = kind
            if (k != null && bodyStart in 0..raw.length) {
                val rest = raw.substring((bodyStart + spoken).coerceAtMost(raw.length)).trim().trimEnd(*QUOTES).trim()
                if (rest.isNotEmpty() || spoken > 0) out += Early.Clause(index, k, rest, last = true)
            }
            if (raw.isNotBlank()) out += Early.Line(index, raw, line(raw))
            index++
            current.setLength(0)
            kind = null
            bodyStart = -1
            spoken = 0
        }

        private companion object {
            val CLAUSE_ENDS = setOf('.', '!', '?', ';', ',', '…', '—', ':')
            val CJK_ENDS = setOf('。', '！', '？', '、')
            const val MIN_CLAUSE_CHARS = 6
        }
    }
}
