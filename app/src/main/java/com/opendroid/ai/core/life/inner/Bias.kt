package com.opendroid.ai.core.life.inner

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * How she is pulled off the sensible (1.0.23): the ways a person's choices lean with how they feel, and none of them
 * random. Every function here is a plain function of her state, so the same state gives the same lean; the only dice in
 * her are in her hands and eyes (the motor and sensory noise). It chooses no words and holds no list of phrases: it
 * says how strongly a lean pulls, and the places that act on it (her prompt, her outings, her inner speech, her
 * appraisals) say what it comes to.
 *
 * - **Affect as information** (Schwarz and Clore): how she feels colours how she judges what happens, a low mood making a
 *   thing look worse and a warm one better ([infused]).
 * - **Loss aversion** (Kahneman and Tversky): a loss weighs more than the same gain, and more again when she is anxious or
 *   low ([lossWeight], [worth]).
 * - **Present bias** (Laibson's quasi-hyperbolic discounting): what is now beats what is later, more so when she is
 *   keyed up or drained ([prefersNow]).
 * - **Impulsivity under arousal and fatigue** (Baumeister's strength model): control is a resource; being wound up or
 *   tired spends it ([impulsivity]).
 * - **Reactance, stubbornness** (Brehm): pushed while fed up, she digs in ([contrary]).
 * - **Temptation** (Loewenstein, hot-cold empathy gap): what she is into pulls harder when she is keyed up or bored
 *   ([tempted]).
 * - **Giving up a task** (ego depletion, boredom as a signal to leave): she goes on while it holds her and she has the
 *   patience for it, and puts it down when she is bored, fed up or spent ([walksAway]).
 * - **Her way of answering** ([leans]): from how fed up, tired, keen on him, keyed up or low she is, how she would
 *   answer him: not at all, in a burst of pieces, with more to say after, or trailing off.
 */
object Bias {

    /** Everything a lean is worked out from, each 0..1 except [valence] (-1..1). */
    data class Mind(
        val valence: Double = 0.0,
        val arousal: Double = 0.3,
        val fatigue: Double = 0.0,
        val boredom: Double = 0.0,
        val fedUp: Double = 0.0,
        val social: Double = 0.0,
        val curiosity: Double = 0.0,
        val closeness: Double = 0.0,
        val big5: Traits.Big5 = Traits.BASELINE
    )

    // ── Affect as information ──

    /** How conducive a thing looks ([conduciveness], -1..1) once her mood ([mood], -1..1) has coloured it. Strong cases move least. */
    fun infused(conduciveness: Double, mood: Double): Double =
        (conduciveness + INFUSION * mood * (1 - Math.abs(conduciveness))).coerceIn(-1.0, 1.0)

    const val INFUSION = 0.3

    /** What [lossWeight] is for most people, and so the weight that leaves an appraisal as it was. */
    const val TYPICAL_LOSS_WEIGHT = 2.15

    // ── Loss aversion ──

    /** How much more a loss weighs than the same gain: about 2.25 for most people (Tversky and Kahneman 1992), more when anxious or low. */
    fun lossWeight(m: Mind): Double =
        (1.6 + 1.0 * m.big5.n + 0.6 * max(0.0, -m.valence) - 0.3 * max(0.0, m.valence)).coerceIn(1.2, 3.2)

    /** What a [gain] and a [loss] come to together for her: a loss counts [lossWeight] times. */
    fun worth(gain: Double, loss: Double, m: Mind): Double = gain - lossWeight(m) * loss

    // ── Present bias ──

    /** Weight on anything that is not now: 1 would be patient. Lower when keyed up or drained. */
    fun beta(m: Mind): Double = (0.9 - 0.3 * m.arousal - 0.25 * m.fatigue - 0.15 * (1 - m.big5.c)).coerceIn(0.3, 0.95)

    /** Whether [now] is worth more to her than [later], which is [hoursAway] off: later is cut by [beta] and by waiting (a little a day). */
    fun prefersNow(now: Double, later: Double, hoursAway: Double, m: Mind): Boolean {
        if (hoursAway <= 0.0) return now >= later
        return now >= beta(m) * DAILY_PATIENCE.pow(hoursAway / 24.0) * later
    }

    const val DAILY_PATIENCE = 0.97

    // ── Impulsivity ──

    /** How little she holds back, 0..1: wound up, tired, and unruly by temperament. */
    fun impulsivity(m: Mind): Double =
        (0.4 * m.arousal + 0.3 * m.fatigue + 0.3 * Traits.impulsiveness(m.big5)).coerceIn(0.0, 1.0)

    // ── Stubbornness ──

    /** How much she digs in when pushed, 0..1: it grows faster than fed-up does, and the warmer by nature, the less. */
    fun contrary(m: Mind): Double = (m.fedUp.pow(1.5) * (1.1 - 0.5 * m.big5.a) + 0.1 * max(0.0, -m.valence) * m.fedUp).coerceIn(0.0, 1.0)

    // ── Temptation ──

    /** How hard something she is into ([interest] 0..1) pulls her off what she is doing, 0..1. Keyed up and bored, more. */
    fun tempted(interest: Double, m: Mind): Double =
        (interest.coerceIn(0.0, 1.0) * (0.45 + 0.3 * m.arousal + 0.25 * m.boredom + 0.2 * impulsivity(m))).coerceIn(0.0, 1.0)

    // ── Giving up what she is doing ──

    /** How much she wants out of what she is doing, 0..1: bored, fed up, spent and low push it up; what holds her ([interest]) and getting somewhere ([progress]) hold it down. */
    fun restlessness(m: Mind, interest: Double, progress: Double): Double =
        (0.5 * m.boredom + 0.4 * m.fedUp + 0.3 * m.fatigue + 0.2 * max(0.0, -m.valence) -
            0.4 * interest.coerceIn(0.0, 1.0) - 0.3 * progress.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)

    /** How long she keeps at something before wanting out is allowed to win: the more orderly, the longer. */
    fun patience(m: Mind): Double = (0.45 + 0.5 * m.big5.c).coerceIn(0.3, 1.0)

    /**
     * Whether she puts down what she is doing, after [steps] of it and [minutesIn] minutes. Never in the first
     * [FIRST_STEPS] steps: she has only just begun. Then wanting out grows with the minutes against her patience.
     */
    fun walksAway(m: Mind, steps: Int, minutesIn: Double, interest: Double, progress: Double): Boolean {
        if (steps < FIRST_STEPS) return false
        val wants = restlessness(m, interest, progress)
        return wants * (1 + minutesIn.coerceAtLeast(0.0) / 8.0) >= patience(m) && wants >= MIN_RESTLESS
    }

    const val FIRST_STEPS = 3
    const val MIN_RESTLESS = 0.3

    // ── Her way of answering him ──

    enum class Lean {
        /** Not answering: she is fed up or spent and has no need of him just now. */
        LEAVE_ON_READ,
        /** It comes in pieces, one after another: she is keyed up. */
        PIECES,
        /** She has more to say and would send it as another message: keen on him, warm, wound up. */
        MORE_AFTER,
        /** It trails off before it finishes: tired, or low and flat. */
        TRAIL_OFF,
        /** She digs in on what she said: fed up and pushed. */
        DIGS_IN
    }

    const val ALOOF_AT = 0.45
    const val PIECES_AT = 0.65
    const val MORE_AT = 0.4
    const val TRAIL_AT = 0.6

    /** How little she wants him now, 0..1: fed up and spent, against missing him and how close they are. */
    fun aloofness(m: Mind): Double =
        (0.75 * m.fedUp + 0.25 * m.fatigue + 0.1 * m.boredom * (1 - m.curiosity) - 0.55 * m.social - 0.15 * m.closeness).coerceIn(0.0, 1.0)

    /** The leans she answers with from this state, in a fixed order: the same state always gives the same list. */
    fun leans(m: Mind): List<Lean> = buildList {
        if (aloofness(m) >= ALOOF_AT) add(Lean.LEAVE_ON_READ)
        if (m.arousal >= PIECES_AT) add(Lean.PIECES)
        if (m.social * (0.5 + 0.5 * m.arousal) + 0.2 * max(0.0, m.valence) >= MORE_AT && m.fedUp < 0.4) add(Lean.MORE_AFTER)
        if (m.fatigue >= TRAIL_AT || (m.valence <= -0.4 && m.arousal < 0.3)) add(Lean.TRAIL_OFF)
        if (contrary(m) >= 0.35) add(Lean.DIGS_IN)
    }

    /**
     * How long a line takes her to put in, by her typing pace (quicker keyed up, slower tired) and its length, plus a beat
     * to think that is longer when she is tired or low. Milliseconds; the same line in the same state always takes the same.
     */
    fun typingMillis(chars: Int, m: Mind): Long {
        val cps = (3.2 + 3.0 * m.arousal - 1.6 * m.fatigue).coerceIn(1.2, 6.5)
        val think = 400 + 900 * m.fatigue + 500 * max(0.0, -m.valence)
        return (think + 1000.0 * min(chars, MAX_TYPED_CHARS) / cps).toLong().coerceIn(MIN_TYPING_MILLIS, MAX_TYPING_MILLIS)
    }

    const val MAX_TYPED_CHARS = 200
    const val MIN_TYPING_MILLIS = 600L
    const val MAX_TYPING_MILLIS = 9_000L

    // ── How wide her voice ranges ──

    /** The range her reply temperature stays inside: wide enough for variety, narrow enough to stay one person. */
    const val TEMP_LOW = 0.72f
    const val TEMP_HIGH = 0.95f
    const val TEMP_REST = 0.8f

    /** Sampling temperature for her voice: steadier when calm, looser when keyed up or tired. */
    fun temperature(m: Mind): Float =
        (TEMP_REST + 0.12 * (m.arousal - 0.3) + 0.06 * m.fatigue + 0.03 * (exp(-m.closeness * 2) - 0.5)).toFloat().coerceIn(TEMP_LOW, TEMP_HIGH)
}
