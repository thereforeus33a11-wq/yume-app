package com.opendroid.ai.core.life.inner

import kotlin.math.max
import kotlin.math.min

/**
 * Her way of talking as state that conditions what she writes (1.0.21), not lines that are sent. It holds three things:
 *
 * - her **register**, worked out from how she is (the speech-accommodation and style-shift research: Giles; Labov; Biber's
 *   register variation): tiredness shortens and loosens it, closeness to him loosens it and lets her own slang through,
 *   being keyed up speeds and sharpens it, a low mood quietens it;
 * - her **code-switching**, the share of her own other-language words that fits the moment (more with someone close, more
 *   when she is excited or tired, as bilinguals do: Grosjean), told as a leaning, never as words to insert;
 * - her **own phrases**, learned from what she has actually said: a short run of words she has used again and again over
 *   more than one day becomes hers, and one she is wearing out is flagged, so that she neither loses her voice nor says
 *   the same thing twice.
 *
 * It also measures how much a draft reads like writing (a document: lists, headings, markup, very long) rather than like
 * talking, by the shape of the text alone, so she can notice when she has slipped into assistant-style prose. Nothing here
 * looks for particular words or phrases, and it adds no wording of its own to what she says.
 */
object Idiolect {

    data class Register(
        /** 0 loose .. 1 careful. */
        val formality: Double,
        /** 0 short .. 1 long. */
        val length: Double,
        /** 0 flat .. 1 quick and sharp. */
        val pace: Double,
        /** 0..1: how much of her other language comes through. */
        val codeSwitch: Double
    )

    /** What she knows of how close they are, 0..1 (warmth built over time, from his contact and how it felt). */
    fun register(arousal: Double, valence: Double, fatigue: Double, closeness: Double, openness: Double = 0.7): Register {
        val c = closeness.coerceIn(0.0, 1.0)
        return Register(
            formality = (0.7 - 0.5 * c - 0.2 * fatigue).coerceIn(0.0, 1.0),
            length = (0.55 - 0.35 * fatigue - 0.15 * max(0.0, -valence) + 0.1 * arousal).coerceIn(0.05, 1.0),
            pace = (0.3 + 0.6 * arousal - 0.2 * fatigue).coerceIn(0.0, 1.0),
            codeSwitch = (0.25 + 0.4 * c + 0.2 * arousal + 0.15 * fatigue * c + 0.1 * (openness - 0.5)).coerceIn(0.0, 1.0)
        )
    }

    // ── Her own phrases ──────────────────────────────────────────────────────────────

    data class Phrase(val text: String, val uses: Int, val days: Set<Long>, val lastAt: Long, val recent: Int)

    const val PET_MIN_USES = 3
    const val PET_MIN_DAYS = 2
    const val WORN_RECENT = 3
    const val MAX_PHRASES = 80
    private const val DAY = 86_400_000L

    private fun grams(text: String): Set<String> {
        val w = Regex("[\\p{L}']+").findAll(text.lowercase()).map { it.value }.toList()
        val out = LinkedHashSet<String>()
        for (n in 2..3) for (i in 0..(w.size - n)) out += w.subList(i, i + n).joinToString(" ")
        return out
    }

    /** [phrases] after she said [text] at [now]: the runs of two or three words in it are counted (recent uses fade with each other line). */
    fun said(phrases: Map<String, Phrase>, text: String, now: Long): Map<String, Phrase> {
        val g = grams(text)
        val out = HashMap<String, Phrase>()
        for ((k, p) in phrases) out[k] = if (k in g) p else if (p.recent > 0 && now - p.lastAt > 6 * 3_600_000L) p.copy(recent = p.recent - 1) else p
        for (k in g) {
            val old = out[k]
            out[k] = if (old == null) Phrase(k, 1, setOf(now / DAY), now, 1) else old.copy(uses = old.uses + 1, days = old.days + now / DAY, lastAt = now, recent = old.recent + 1)
        }
        return out.values.sortedWith(compareByDescending<Phrase> { it.uses }.thenByDescending { it.lastAt }).take(MAX_PHRASES).associateBy { it.text }
    }

    /** Hers: said often enough over enough days. */
    fun pets(phrases: Map<String, Phrase>): List<Phrase> =
        phrases.values.filter { it.uses >= PET_MIN_USES && it.days.size >= PET_MIN_DAYS }.sortedByDescending { it.uses }.take(6)

    /** Being worn out: said several times lately. */
    fun worn(phrases: Map<String, Phrase>): List<Phrase> = phrases.values.filter { it.recent >= WORN_RECENT }.sortedByDescending { it.recent }.take(4)

    // ── Writing or talking ──────────────────────────────────────────────────────────

    /** How much [text] reads like a document, 0..1, from its shape: line starts that are bullets or numbers, headings and markup, bare length. */
    fun writingLike(text: String): Double {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return 0.0
        val list = lines.count { Regex("^\\s*([-*•]|\\d+[.)])\\s").containsMatchIn(it) }.toDouble() / lines.size
        val markup = min(1.0, (text.count { it == '*' || it == '#' || it == '`' } / 6.0))
        val long = min(1.0, max(0.0, (text.length - 400) / 800.0))
        val blocks = min(1.0, (lines.size - 3).coerceAtLeast(0) / 6.0)
        return min(1.0, 0.4 * list + 0.25 * markup + 0.2 * long + 0.15 * blocks)
    }

    // ── What she is told ────────────────────────────────────────────────────────────

    /** Her voice as it is right now, first person, as a leaning she can ignore. Empty when nothing stands out. */
    fun lines(r: Register, phrases: Map<String, Phrase>): String {
        val parts = ArrayList<String>()
        if (r.length < 0.3) parts += "you are keeping it short right now"
        else if (r.length > 0.7) parts += "you have room to go on a bit"
        if (r.formality < 0.25) parts += "you are loose with him: no polish" else if (r.formality > 0.65) parts += "you are a little careful with how you put things"
        if (r.pace > 0.7) parts += "your words come quick"
        if (r.codeSwitch > 0.6) parts += "your other language slips in more than usual" else if (r.codeSwitch < 0.3) parts += "you are mostly in plain English"
        pets(phrases).take(3).takeIf { it.isNotEmpty() }?.let { parts += "your own ways of putting it lately: " + it.joinToString(", ") { p -> "\"${p.text}\"" } }
        worn(phrases).takeIf { it.isNotEmpty() }?.let { parts += "you have said " + it.joinToString(", ") { p -> "\"${p.text}\"" } + " a lot lately: let it rest a bit" }
        if (parts.isEmpty()) return ""
        return "how you are talking right now (yours, not rules): " + parts.joinToString("; ") + "."
    }

    fun encode(phrases: Map<String, Phrase>): String = phrases.values.joinToString("\n") {
        listOf("p1", java.net.URLEncoder.encode(it.text, "UTF-8"), it.uses, it.days.joinToString(","), it.lastAt, it.recent).joinToString("|")
    }

    fun decode(raw: String?): Map<String, Phrase> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = HashMap<String, Phrase>()
        for (line in raw.lines()) try {
            val p = line.split("|")
            if (p.size < 6 || p[0] != "p1") continue
            val t = java.net.URLDecoder.decode(p[1], "UTF-8")
            out[t] = Phrase(t, p[2].toInt(), p[3].split(",").filter { it.isNotEmpty() }.map { it.toLong() }.toSet(), p[4].toLong(), p[5].toInt())
        } catch (e: Exception) {
            // an unreadable line is left out
        }
        return out
    }
}
