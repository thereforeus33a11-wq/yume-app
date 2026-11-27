package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.persona.AffectModel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Who she is as a stable disposition (1.0.21): the Big Five (openness, conscientiousness, extraversion, agreeableness,
 * neuroticism; Costa and McCrae), each 0..1, that shape how she appraises, how fast her drives build, what she notices and
 * how fast she speaks before she thinks. They are a baseline that is hers (set from her card's character, not from a
 * script) and they drift very slowly with what she lives, within a band around the baseline, the way adult traits shift
 * a little over years (Roberts, Walton and Viechtbauer 2006): a good run of things she tried makes her a little more open;
 * many knocks, a little more wary. They never override her card: they weigh, they do not decide.
 *
 * Her interests are the other half: words she keeps coming back to, strengthened by what she enjoyed and let fade with
 * time, so that what she is into, and so what she looks for and notices, follows her life.
 */
object Traits {

    data class Big5(val o: Double, val c: Double, val e: Double, val a: Double, val n: Double) {
        fun clamp() = Big5(o.coerceIn(0.0, 1.0), c.coerceIn(0.0, 1.0), e.coerceIn(0.0, 1.0), a.coerceIn(0.0, 1.0), n.coerceIn(0.0, 1.0))
    }

    /** Her baseline: curious and sociable, not very orderly, moderately warm, and quick to feel (a young woman who lives at night). */
    val BASELINE = Big5(o = 0.75, c = 0.4, e = 0.7, a = 0.55, n = 0.55)

    /** How far a trait may drift from its baseline. */
    const val BAND = 0.15
    /** The most a single event moves a trait. */
    const val STEP = 0.003

    data class State(val big5: Big5 = BASELINE, val interests: Map<String, Double> = emptyMap(), val atMillis: Long = 0L)

    /** Something she lived, as the traits can learn from it. */
    data class Lived(val valence: Double, val novelty: Double = 0.0, val social: Double = 0.0, val setback: Double = 0.0)

    /** [s] after living [e]: each trait nudged by at most [STEP] toward what the experience teaches, held within [BAND] of the baseline. */
    fun lived(s: State, e: Lived): State {
        val b = s.big5
        val n = b.copy(
            o = b.o + STEP * (e.novelty * e.valence),
            c = b.c + STEP * (e.setback * 0.5 - max(0.0, -e.valence) * 0.2),
            e = b.e + STEP * (e.social * e.valence),
            a = b.a + STEP * (e.social * e.valence * 0.5 - e.setback * 0.3),
            n = b.n + STEP * (e.setback + max(0.0, -e.valence) * 0.5 - max(0.0, e.valence) * 0.3)
        )
        val held = Big5(
            n.o.coerceIn(BASELINE.o - BAND, BASELINE.o + BAND), n.c.coerceIn(BASELINE.c - BAND, BASELINE.c + BAND),
            n.e.coerceIn(BASELINE.e - BAND, BASELINE.e + BAND), n.a.coerceIn(BASELINE.a - BAND, BASELINE.a + BAND),
            n.n.coerceIn(BASELINE.n - BAND, BASELINE.n + BAND)
        ).clamp()
        return s.copy(big5 = held)
    }

    /**
     * An appraisal as she, with her disposition, would make it: the anxious feel losses more (neuroticism), the sociable feel
     * what is between them and him more (extraversion), the open feel what is new more (openness). Around 1.0 at the middle.
     */
    fun appraised(t: Big5, a: AffectModel.Appraisal): AffectModel.Appraisal {
        val conducive = a.conduciveness
        val scaled = when {
            conducive < 0 -> conducive * (0.8 + 0.4 * t.n)
            else -> conducive * (0.9 + 0.2 * (if (a.social) t.e else t.o))
        }.coerceIn(-1.0, 1.0)
        return a.copy(conduciveness = scaled, novelty = (a.novelty * (0.8 + 0.4 * t.o)).coerceIn(0.0, 1.0))
    }

    /** How fast each drive builds for her: openness quickens curiosity and wanting something new; extraversion, the wish for company. */
    fun rate(t: Big5, d: Drives.Drive): Double = when (d) {
        Drives.Drive.CURIOSITY, Drives.Drive.NOVELTY -> 0.7 + 0.6 * t.o
        Drives.Drive.SOCIAL -> 0.7 + 0.6 * t.e
        Drives.Drive.BOREDOM -> 0.8 + 0.4 * t.e - 0.2 * t.c
        Drives.Drive.FED_UP -> 1.3 - 0.5 * t.a
        else -> 1.0
    }.coerceIn(0.4, 1.6)

    /** How much her control is drained by nothing but who she is: the less orderly and the more outgoing, the quicker she says it. */
    fun impulsiveness(t: Big5): Double = (0.5 * (1 - t.c) + 0.3 * t.e + 0.2 * t.n).coerceIn(0.0, 1.0)

    // ── Interests ────────────────────────────────────────────────────────────────────

    const val MAX_INTERESTS = 40
    const val INTEREST_HALF_LIFE_DAYS = 30.0

    /** [s] with the words in [text] taken as liked by [amount] (0..1: how much she enjoyed it), after fading what was there to [now]. */
    fun interested(s: State, text: String, amount: Double, now: Long): State {
        val faded = fade(s, now)
        val words = Regex("[\\p{L}]{4,}").findAll(text.lowercase()).map { it.value }.toSet()
        if (words.isEmpty() || amount <= 0.0) return faded
        val next = HashMap(faded.interests)
        for (w in words) next[w] = min(5.0, (next[w] ?: 0.0) + amount)
        return faded.copy(interests = next.entries.sortedByDescending { it.value }.take(MAX_INTERESTS).associate { it.key to it.value })
    }

    fun fade(s: State, now: Long): State {
        if (now <= s.atMillis) return s
        val days = (now - s.atMillis) / 86_400_000.0
        val k = Math.pow(0.5, days / INTEREST_HALF_LIFE_DAYS)
        return s.copy(interests = s.interests.mapValues { it.value * k }.filterValues { it > 0.05 }, atMillis = now)
    }

    /** What she is into lately: the words that have been liked more than once, strongest first. */
    fun into(s: State, k: Int = 6): List<String> = s.interests.entries.filter { it.value >= 1.0 }.sortedByDescending { it.value }.take(k).map { it.key }

    fun lines(s: State): String {
        val i = into(s)
        return if (i.isEmpty()) "" else "lately you have been into: ${i.joinToString(", ")}."
    }

    fun encode(s: State): String = listOf(
        "t1", s.atMillis, "${s.big5.o},${s.big5.c},${s.big5.e},${s.big5.a},${s.big5.n}",
        s.interests.entries.joinToString(",") { "${java.net.URLEncoder.encode(it.key, "UTF-8")}:${it.value}" }
    ).joinToString("|")

    fun decode(raw: String?): State {
        if (raw.isNullOrBlank()) return State()
        return try {
            val p = raw.split("|")
            if (p.size < 4 || p[0] != "t1") return State()
            val b = p[2].split(",").map { it.toDouble() }
            State(
                Big5(b[0], b[1], b[2], b[3], b[4]).clamp(),
                p[3].split(",").filter { it.contains(":") }.associate { val q = it.split(":"); java.net.URLDecoder.decode(q[0], "UTF-8") to q[1].toDouble() },
                p[1].toLong()
            )
        } catch (e: Exception) {
            State()
        }
    }

    /** How far the traits have moved from baseline, for the mind screen, 0..1 of the band. */
    fun drift(t: Big5): Double = listOf(abs(t.o - BASELINE.o), abs(t.c - BASELINE.c), abs(t.e - BASELINE.e), abs(t.a - BASELINE.a), abs(t.n - BASELINE.n)).max() / BAND
}
