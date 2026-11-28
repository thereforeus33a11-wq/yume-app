package com.opendroid.ai.core.life.inner

import kotlin.math.abs

/**
 * What i really said, kept with how i felt when i said it, so that my own words come back to me when i feel the same
 * (1.0.24). Few-shot of my own voice by state, not invented: a line is stored only as i wrote it, and the ones put in
 * front of me are the ones i said nearest to how i feel now. Nothing here writes a word, picks by a word or holds a phrase.
 */
object OwnLines {

    /** [arousal] 0..1 and [valence] -1..1 are how i felt as i said [text]. */
    data class Line(val text: String, val arousal: Double, val valence: Double, val at: Long)

    const val KEEP = 60
    const val MIN_CHARS = 4
    const val MAX_CHARS = 200

    /** A line of mine that is a command, a go: line or a thought is not my voice to him: it is not kept. */
    private fun isTalk(text: String): Boolean {
        val t = text.trim()
        if (t.length < MIN_CHARS || t.length > MAX_CHARS) return false
        if (t.startsWith(">>") || t.startsWith("<<") || t.contains("\n>>") || t.contains("\n<<")) return false
        if (Regex("""^(?:go|say|cut|note|sleep|next|feel|stance|do|look|text|hush)\s*:""", RegexOption.IGNORE_CASE).containsMatchIn(t)) return false
        return true
    }

    /** [lines] with [text] added as i said it, the oldest let go past [KEEP]; the same words twice stay once, at the newer time. */
    fun kept(lines: List<Line>, text: String, arousal: Double, valence: Double, now: Long): List<Line> {
        val t = text.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" / ")
        if (!isTalk(t)) return lines
        val without = lines.filterNot { it.text == t }
        return (without + Line(t, arousal.coerceIn(0.0, 1.0), valence.coerceIn(-1.0, 1.0), now)).takeLast(KEEP)
    }

    /**
     * Up to [n] of my lines said nearest to how i feel now, nearest first, each from a different place in my own history
     * (no two with the same first word), and never the newest line of all, which i have just said.
     */
    fun nearest(lines: List<Line>, arousal: Double, valence: Double, n: Int = 3): List<String> {
        if (lines.size < 2) return emptyList()
        val newest = lines.maxByOrNull { it.at }
        val picked = ArrayList<Line>()
        val firsts = HashSet<String>()
        for (l in lines.filter { it !== newest }.sortedWith(compareBy<Line> { abs(it.arousal - arousal) + abs(it.valence - valence) / 2 }.thenByDescending { it.at })) {
            val first = l.text.substringBefore(' ').lowercase()
            if (!firsts.add(first)) continue
            picked += l
            if (picked.size == n) break
        }
        return picked.map { it.text }
    }

    fun encode(lines: List<Line>): String = lines.joinToString("\n") {
        listOf("l1", java.net.URLEncoder.encode(it.text, "UTF-8"), it.arousal, it.valence, it.at).joinToString("|")
    }

    fun decode(raw: String?): List<Line> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<Line>()
        for (line in raw.lines()) try {
            val p = line.split("|")
            if (p.size < 5 || p[0] != "l1") continue
            out += Line(java.net.URLDecoder.decode(p[1], "UTF-8"), p[2].toDouble(), p[3].toDouble(), p[4].toLong())
        } catch (e: Exception) {
            // an unreadable line is left out
        }
        return out.takeLast(KEEP)
    }
}
