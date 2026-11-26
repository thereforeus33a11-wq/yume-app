package com.opendroid.ai.core.persona.measure

/**
 * What kinds of line a listening beat of hers holds, in the beat grammar of CONTINUOUS_PLAN
 * §2.5 (while he is talking): `hush`, `stance: ... | mm: ...`, `ready: <words>` or
 * `ready: none`, `cut: now | <words>` or `cut: at his breath | <words>`, `heard: ...`, and
 * `<<` thoughts; `say:` belongs to the open floor. Only the kinds and their order are read
 * ([Read]): nothing of what a line says is kept (I8), only whether a stance armed a sound,
 * which is one of a closed list.
 *
 * This reads the beats of the listening round behind "Measure her brain" only. Her beats in
 * her own stream are Phase 1's, on the same grammar.
 */
object BeatLines {

    enum class Act {
        HUSH,
        STANCE,
        READY,
        READY_NONE,
        CUT_NOW,
        CUT_AT_BREATH,

        /** A cut with no time the grammar names. */
        CUT_UNTIMED,
        HEARD,
        THOUGHT,
        SAY,

        /** A line outside the grammar. */
        OTHER
    }

    /** The kinds of line a listening beat may open with: its act line. */
    val ACT_LINES = setOf(Act.HUSH, Act.STANCE, Act.READY, Act.READY_NONE, Act.CUT_NOW, Act.CUT_AT_BREATH, Act.CUT_UNTIMED)

    /** A beat's lines by kind, in order, and whether a stance in it armed a sound. */
    class Read(val acts: List<Act>, val soundArmed: Boolean) {
        /** The kind of its first line: by the grammar, its act line. */
        val first: Act? get() = acts.firstOrNull()

        /** It opens with an act line, as the grammar asks. */
        val opensWithAct: Boolean get() = first in ACT_LINES

        /** Its `heard:` line came right after its act line, where the grammar puts it. */
        val heardInPlace: Boolean get() = opensWithAct && acts.getOrNull(1) == Act.HEARD

        fun count(act: Act): Int = acts.count { it == act }

        /** Where in the beat (0 the first line) each line of [act] stood. */
        fun places(act: Act): List<Int> = acts.indices.filter { acts[it] == act }
    }

    private val LEAD = Regex("""^(?:[-*•]+\s*|\d+[.)]\s+)""")
    private val QUOTES = charArrayOf('"', '\'', '“', '”', '「', '」', '`')
    private val NAME_LABEL = Regex("""^(?:yume kisaragi|yume|kisaragi|assistant)\s*:\s*""", RegexOption.IGNORE_CASE)
    // Her noises, as her stream offers them ([com.opendroid.ai.core.mind.BeatParse.Sound]).
    private val SOUNDS: Set<String> = com.opendroid.ai.core.mind.BeatParse.Sound.NAMED

    /** The kinds of line [text] holds; blank lines are not lines. */
    fun read(text: String): Read {
        val acts = ArrayList<Act>()
        var armed = false
        for (raw in text.lines()) {
            val line = bare(raw)
            if (line.isEmpty()) continue
            val lower = line.lowercase()
            when {
                lower.startsWith("<<") || lower.startsWith("<") && lower.length == 1 -> acts += Act.THOUGHT
                lower == "hush" || HUSH.matches(lower) -> {
                    acts += Act.HUSH
                    if (lower.contains("<<")) acts += Act.THOUGHT
                }
                lower.startsWith("stance:") || lower.startsWith("mm:") -> {
                    acts += Act.STANCE
                    if (armsASound(lower)) armed = true
                }
                lower.startsWith("ready:") -> acts += if (valueOf(lower, "ready:").let { it.isEmpty() || it == "none" }) Act.READY_NONE else Act.READY
                lower.startsWith("cut:") -> {
                    val value = valueOf(lower, "cut:")
                    acts += when {
                        value.startsWith("now") -> Act.CUT_NOW
                        value.startsWith("at his breath") || value.startsWith("at a breath") || value.startsWith("at breath") -> Act.CUT_AT_BREATH
                        else -> Act.CUT_UNTIMED
                    }
                }
                lower.startsWith("heard:") -> acts += Act.HEARD
                lower.startsWith("say:") -> acts += Act.SAY
                else -> acts += Act.OTHER
            }
        }
        return Read(acts, armed)
    }

    private val HUSH = Regex("""^hush\b[\s.,;:!…—-]*(<<.*)?$""")

    private fun bare(raw: String): String {
        var line = raw.trim().replace(LEAD, "").trim().trimStart(*QUOTES).trimEnd(*QUOTES).trim()
        line = line.replace(NAME_LABEL, "").trim().trimStart(*QUOTES).trim()
        return line
    }

    private fun valueOf(lower: String, mark: String): String = lower.removePrefix(mark).trim().trimEnd('.', '!', '?').trim()

    /** Whether a stance line names a sound of the closed list for now (not `none`). */
    private fun armsASound(lower: String): Boolean {
        val at = lower.indexOf("mm:")
        if (at < 0) return false
        val value = lower.substring(at + 3).substringBefore('|').trim().trimEnd('.', '!').trim()
        return value in SOUNDS
    }
}
