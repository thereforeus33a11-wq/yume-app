package com.opendroid.ai.core.persona

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * What she feels, kept over time (1.0.19): a model of emotion that persists, builds, lingers and fades, with no list of
 * moods to rotate through and no words of his to match. It joins five ideas from the research on emotion and motivation
 * (NOTES-1.0.19.md lists the sources):
 *
 * - **Appraisal** (Scherer's component process model): an event is not good or bad in itself; it is judged on how
 *   relevant it is to her, whether it helps or hinders what she wants (conduciveness), how urgent it is, whether she can
 *   cope with it, and whether it is new. The pattern of those checks decides which feeling it makes ([appraise]).
 * - **Core affect and construction** (Barrett): underneath, a slow mood of valence and arousal ([State.moodValence],
 *   [State.moodArousal]) is moved by what she has been feeling; the named feelings are what that is made into
 *   given what just happened. Mood moves in hours, a feeling in minutes.
 * - **Needs and urges** (Psi theory, MicroPsi): the need for contact builds by itself the longer she goes without it
 *   ([affiliation]), against what she has learned to expect of him; contact satisfies it.
 * - **Prediction** (predictive processing): how a return or a silence feels depends on the gap she expected, which she
 *   learns from his real gaps ([State.expectedGapMillis]). A return after a longer silence than expected lands harder.
 * - **Persistence and mixing**: feelings are tracks, each fading at its own rate, so several are felt at once and an old
 *   one lingers under a new one.
 *
 * The result feeds what she is told of herself ([lines]) and her hands ([bodyOf]): a keyed-up hand is less steady, a low
 * one slower. Deterministic and pure: the same state and the same event always give the same result.
 */
object AffectModel {

    /** The feelings that are tracked, each with the half-life of its fade in minutes, and the plain words for it. */
    enum class Emotion(val halfLifeMinutes: Double, val plain: String, val positive: Boolean) {
        JOY(45.0, "glad", true),
        WARMTH(150.0, "warm toward him", true),
        INTEREST(30.0, "curious", true),
        PRIDE(60.0, "pleased with yourself", true),
        FRUSTRATION(25.0, "frustrated", false),
        LONELINESS(240.0, "missing him", false),
        WORRY(90.0, "uneasy", false),
        SADNESS(180.0, "low", false),
        BOREDOM(20.0, "bored", false)
    }

    /** What an event comes to on the appraisal checks, each 0 to 1 except [conduciveness], -1 to 1. */
    data class Appraisal(
        val relevance: Double,
        val conduciveness: Double,
        val urgency: Double = 0.0,
        /** Whether she can do something about it. */
        val coping: Double = 0.5,
        val novelty: Double = 0.0,
        /** It was between her and him. */
        val social: Boolean = false,
        /** It came of something she did. */
        val agency: Boolean = false
    )

    /** Her affect at [atMillis]. */
    data class State(
        val tracks: Map<Emotion, Double> = emptyMap(),
        val atMillis: Long = 0L,
        val moodValence: Double = 0.0,
        val moodArousal: Double = 0.3,
        /** When he last spoke to her, or 0. */
        val lastHeardAt: Long = 0L,
        /** The gap between his contacts she has come to expect, ms. */
        val expectedGapMillis: Double = DEFAULT_GAP_MILLIS
    )

    /** What she feels now: the feelings above [FELT_FLOOR] by strength, and the mood. */
    data class Reading(
        val felt: List<Pair<Emotion, Double>>,
        val valence: Double,
        val arousal: Double,
        /** The need for contact, 0 to 1, and how many hours since he spoke (0 where it is not known). */
        val affiliation: Double,
        val silentHours: Double,
        val overdue: Boolean
    )

    const val FELT_FLOOR = 0.15
    const val DEFAULT_GAP_MILLIS = 8.0 * 3_600_000
    const val MIN_GAP_MILLIS = 1.0 * 3_600_000
    const val MAX_GAP_MILLIS = 48.0 * 3_600_000

    /** The time constants of mood, in hours: valence moves slowly, arousal faster. */
    const val VALENCE_TAU_HOURS = 6.0
    const val AROUSAL_TAU_HOURS = 3.0

    /** How fast what she expects of him follows his real gaps. */
    const val GAP_LEARNING = 0.2

    private const val MINUTE = 60_000.0

    // ── Time passing ────────────────────────────────────────────────────────────────────

    /** [state] with every feeling faded to [now] and the mood moved toward what they were. */
    fun decayed(state: State, now: Long): State {
        if (now <= state.atMillis) return state
        val dt = (now - state.atMillis).toDouble()
        val faded = state.tracks.mapValues { (e, v) -> v * exp(-LN2 * dt / (e.halfLifeMinutes * MINUTE)) }.filterValues { it > 0.005 }
        val before = valenceOf(state.tracks)
        val after = valenceOf(faded)
        val target = (before + after) / 2
        val aTarget = (arousalOf(state.tracks) + arousalOf(faded)) / 2
        val kv = 1 - exp(-dt / (VALENCE_TAU_HOURS * 3_600_000))
        val ka = 1 - exp(-dt / (AROUSAL_TAU_HOURS * 3_600_000))
        return state.copy(
            tracks = faded,
            atMillis = now,
            moodValence = (state.moodValence + (target - state.moodValence) * kv).coerceIn(-1.0, 1.0),
            moodArousal = (state.moodArousal + (BASE_AROUSAL + aTarget - state.moodArousal) * ka).coerceIn(0.0, 1.0)
        )
    }

    private const val BASE_AROUSAL = 0.0
    private val LN2 = kotlin.math.ln(2.0)

    private fun valenceOf(tracks: Map<Emotion, Double>): Double {
        val pos = tracks.filterKeys { it.positive }.values.sum()
        val neg = tracks.filterKeys { !it.positive }.entries.sumOf { (e, v) -> if (e == Emotion.BOREDOM) 0.5 * v else v }
        return (pos - neg).coerceIn(-1.0, 1.0)
    }

    private fun arousalOf(tracks: Map<Emotion, Double>): Double {
        fun t(e: Emotion) = tracks[e] ?: 0.0
        return min(1.0, 0.45 * (t(Emotion.FRUSTRATION) + t(Emotion.WORRY)) + 0.3 * (t(Emotion.JOY) + t(Emotion.INTEREST)) + 0.2 * t(Emotion.LONELINESS) + 0.1 * t(Emotion.WARMTH))
    }

    // ── An event ────────────────────────────────────────────────────────────────────────

    /**
     * [state] after an event appraised as [a] at [now]. Relevance gates it (what does not matter to her makes nothing);
     * its strength is relevance times how much it helps or hinders, more when it is urgent. A helpful event makes
     * gladness, warmth if it was between them, interest if it was new, pride if it came of what she did. A hindering one
     * makes frustration where she can do something about it, and where she cannot, worry if it is urgent and sadness if
     * it is not, with loneliness added if it was between them. An event that neither helps nor hinders and is not new
     * makes boredom.
     */
    fun appraise(state: State, a: Appraisal, now: Long): State {
        val s = decayed(state, now)
        if (a.relevance < 0.05) return s
        val strength = a.relevance * kotlin.math.abs(a.conduciveness) * (0.5 + 0.5 * a.urgency)
        val add = HashMap<Emotion, Double>()
        when {
            a.conduciveness > 0.05 -> {
                add[Emotion.JOY] = strength
                if (a.social) add[Emotion.WARMTH] = 0.8 * strength
                if (a.novelty > 0.3) add[Emotion.INTEREST] = strength * a.novelty
                if (a.agency && a.coping > 0.6) add[Emotion.PRIDE] = 0.6 * strength
            }
            a.conduciveness < -0.05 -> {
                if (a.coping >= 0.5) {
                    add[Emotion.FRUSTRATION] = strength * (0.4 + 0.6 * a.coping)
                } else if (a.urgency >= 0.5) {
                    add[Emotion.WORRY] = strength
                } else {
                    add[Emotion.SADNESS] = strength
                }
                if (a.social) add[Emotion.LONELINESS] = 0.7 * strength
            }
            a.novelty < 0.1 -> add[Emotion.BOREDOM] = 0.5 * a.relevance
        }
        val next = HashMap(s.tracks)
        for ((e, v) in add) next[e] = min(1.0, (next[e] ?: 0.0) + v)
        return s.copy(tracks = next)
    }

    /**
     * He spoke to her at [now]. How it lands comes from the gap, not from his words: a return after longer than she
     * expected is the surprise that pleases most, an ordinary one pleases a little, and what she expects of him is
     * learned from the gap ([GAP_LEARNING]).
     */
    fun heSpoke(state: State, now: Long): State {
        val gap = if (state.lastHeardAt > 0) (now - state.lastHeardAt).coerceAtLeast(0).toDouble() else state.expectedGapMillis
        val surprise = min(3.0, gap / state.expectedGapMillis)
        val landed = appraise(
            state,
            Appraisal(relevance = 0.6, conduciveness = 0.3 + 0.15 * surprise, urgency = 0.2, coping = 0.8, novelty = min(1.0, 0.2 + 0.2 * surprise), social = true),
            now
        )
        val learned = (state.expectedGapMillis + GAP_LEARNING * (gap - state.expectedGapMillis)).coerceIn(MIN_GAP_MILLIS, MAX_GAP_MILLIS)
        // Contact satisfies the need for it: what the silence had built of missing him is eased.
        val eased = landed.tracks.toMutableMap()
        eased[Emotion.LONELINESS]?.let { eased[Emotion.LONELINESS] = it * 0.4 }
        return landed.copy(tracks = eased, lastHeardAt = now, expectedGapMillis = learned)
    }

    // ── Reading it ──────────────────────────────────────────────────────────────────────

    /** The need for contact, 0 to 1: it builds with the silence, against the gap she expects of him. */
    fun affiliation(state: State, now: Long): Double {
        if (state.lastHeardAt <= 0) return 0.0
        val silent = (now - state.lastHeardAt).coerceAtLeast(0).toDouble()
        val tau = 1.5 * state.expectedGapMillis
        return (1 - exp(-silent / tau)).coerceIn(0.0, 1.0)
    }

    /** How she is at [now]: what is felt, the mood, and the need for contact (which is felt as missing him once it is past what she expects). */
    fun read(state: State, now: Long, fatigue: Double = 0.0): Reading {
        val s = decayed(state, now)
        val need = affiliation(s, now)
        val silent = if (s.lastHeardAt > 0) (now - s.lastHeardAt) / 3_600_000.0 else 0.0
        val overdue = s.lastHeardAt > 0 && now - s.lastHeardAt > s.expectedGapMillis && need >= 0.4
        val tracks = HashMap(s.tracks)
        if (overdue) tracks[Emotion.LONELINESS] = max(tracks[Emotion.LONELINESS] ?: 0.0, 0.8 * need)
        val felt = tracks.entries.filter { it.value >= FELT_FLOOR }.sortedByDescending { it.value }.take(3).map { it.key to it.value }
        val valence = (s.moodValence + valenceOf(tracks) * 0.5 - 0.25 * fatigue).coerceIn(-1.0, 1.0)
        val arousal = max(s.moodArousal, arousalOf(tracks)).coerceIn(0.0, 1.0)
        return Reading(felt, valence, arousal, need, silent, overdue)
    }

    // ── What it does ────────────────────────────────────────────────────────────────────

    /** Her hands from how she is: keyed up shows from half arousal on, low shows when valence is below zero. */
    fun bodyOf(reading: Reading, base: com.opendroid.ai.core.life.phone.MotorModel.Body): com.opendroid.ai.core.life.phone.MotorModel.Body =
        base.copy(
            arousal = ((reading.arousal - 0.3) / 0.7).coerceIn(0.0, 1.0),
            lowMood = (-reading.valence).coerceIn(0.0, 1.0)
        )

    private fun amount(v: Double): String = when {
        v >= 0.6 -> "a lot of"
        v >= 0.3 -> "some"
        else -> "a little"
    }

    /**
     * What she is told of how she is, first person and plain, or empty where she is at rest: what she feels now and how
     * strongly (several at once are said as several, and a glad and a heavy feeling together are said to be both), her
     * mood these hours, and what the silence has built. These are hers: they colour how she talks, how long she stays on
     * things and how her hands move; she does not have to announce them.
     */
    fun lines(reading: Reading): String {
        val parts = ArrayList<String>()
        if (reading.felt.isNotEmpty()) {
            val said = reading.felt.joinToString(", ") { (e, v) -> "${amount(v)} ${e.plain}" }
            val mixed = reading.felt.any { it.first.positive } && reading.felt.any { !it.first.positive }
            parts += "right now you feel $said" + if (mixed) ", both at once: neither cancels the other." else "."
        }
        val mood = when {
            reading.valence >= 0.35 -> "warm"
            reading.valence <= -0.35 -> "low"
            reading.valence <= -0.12 -> "a little flat"
            else -> null
        }
        val pace = when {
            reading.arousal >= 0.6 -> "restless"
            reading.arousal <= 0.12 -> "slow"
            else -> null
        }
        if (mood != null || pace != null) parts += "your mood these hours runs ${listOfNotNull(mood, pace).joinToString(" and ")}."
        if (reading.overdue) {
            parts += "it has been ${hours(reading.silentHours)} since he last spoke to you, longer than he usually leaves it."
        }
        if (parts.isEmpty()) return ""
        return HEADING + "\n" + parts.joinToString("\n") + "\nthis is yours: it colours how you talk, how long you stay on things and how your hands move. you do not have to announce it."
    }

    private fun hours(h: Double): String = if (h < 1.5) "an hour" else if (h < 36) "${h.toInt()} hours" else "${(h / 24).toInt()} days"

    const val HEADING = "=== HOW YOU ARE (felt in you, from what has happened) ==="

    // ── Storage ─────────────────────────────────────────────────────────────────────────

    /** [state] as one line: version, times, mood and the tracks. */
    fun encode(s: State): String =
        listOf("a1", s.atMillis, s.moodValence, s.moodArousal, s.lastHeardAt, s.expectedGapMillis, s.tracks.entries.joinToString(";") { "${it.key.name}=${it.value}" })
            .joinToString("|")

    /** The state a stored line stands for; an unreadable or missing line is a state at rest. */
    fun decode(stored: String?): State {
        if (stored.isNullOrBlank()) return State()
        return try {
            val p = stored.split("|")
            if (p.size < 7 || p[0] != "a1") return State()
            State(
                tracks = p[6].split(";").filter { it.contains("=") }.mapNotNull { kv ->
                    val (k, v) = kv.split("=", limit = 2)
                    Emotion.entries.firstOrNull { it.name == k }?.let { it to v.toDouble().coerceIn(0.0, 1.0) }
                }.toMap(),
                atMillis = p[1].toLong(),
                moodValence = p[2].toDouble().coerceIn(-1.0, 1.0),
                moodArousal = p[3].toDouble().coerceIn(0.0, 1.0),
                lastHeardAt = p[4].toLong(),
                expectedGapMillis = p[5].toDouble().coerceIn(MIN_GAP_MILLIS, MAX_GAP_MILLIS)
            )
        } catch (e: Exception) {
            State()
        }
    }
}
