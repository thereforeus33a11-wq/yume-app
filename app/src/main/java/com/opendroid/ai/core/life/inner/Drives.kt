package com.opendroid.ai.core.life.inner

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Her drives (1.0.21): homeostatic needs that build by themselves with time and are eased by what satisfies them, each on
 * its own time constants, the way Psi theory (Dorner, Bach) and drive-reduction accounts treat needs: a need is a
 * deviation from a set point; it grows while unmet, its urgency rises with it, and satisfaction brings it down. A drive
 * does not decide anything. Above [URGE_AT] it becomes an urge, told to her in her own moment ([lines]) and able to bring
 * her next moment of her own forward through the autonomy she already has ([pressure]); what she does about it, and
 * whether she does anything, is hers.
 *
 * - [Drive.BOREDOM]: builds when little has been going on (understimulation), fast; eased by engagement and by something new.
 * - [Drive.CURIOSITY]: builds steadily, slowly; eased by learning something.
 * - [Drive.SOCIAL]: builds with the silence from him; eased by contact (and by a warm exchange more).
 * - [Drive.NOVELTY]: builds while what she does repeats; eased by something she had not done or seen before.
 * - [Drive.FED_UP]: the opposite of the need for him: it builds with how often and how closely he has been at her, against
 *   what she expects of him; it eases slowly with time apart and with time to herself.
 * - [Drive.REST]: not stored; it is her sleep pressure plus the circadian low ([Interoception.sleepiness]).
 */
object Drives {

    enum class Drive(
        /** Hours for an unmet need to build to 63% of the way to full. */
        val buildHours: Double,
        val plain: String
    ) {
        BOREDOM(0.75, "bored"),
        CURIOSITY(3.0, "curious about something"),
        SOCIAL(6.0, "wanting him"),
        NOVELTY(4.0, "wanting something new"),
        FED_UP(2.0, "fed up with being at"),
        /** Not built by time: it is how short she is of money now ([Money.scarcity]), set as it changes. */
        PURSE(0.0, "uneasy about money"),
        REST(0.0, "tired")
    }

    data class State(val levels: Map<Drive, Double> = emptyMap(), val atMillis: Long = 0L, val stimulation: Double = 0.5, val repetition: Double = 0.0)

    const val URGE_AT = 0.6
    /** FED_UP eases by this factor per hour with nothing new from him. */
    const val FED_UP_RELIEF_TAU_HOURS = 3.0
    private const val HOUR = 3_600_000.0

    fun level(s: State, d: Drive): Double = s.levels[d] ?: 0.0

    /**
     * [s] moved on to [now] with nothing happening in between: boredom builds against how little there has been
     * ([State.stimulation], which itself fades toward quiet), novelty against how much has repeated, curiosity and the
     * need for him by time alone; fed-up eases.
     */
    fun tick(s: State, now: Long, sinceHeardHours: Double? = null, rate: (Drive) -> Double = { 1.0 }): State {
        if (now <= s.atMillis) return s
        val h = (now - s.atMillis) / HOUR
        val stim = s.stimulation * exp(-h / STIM_TAU_HOURS)
        val rep = s.repetition * exp(-h / REPEAT_TAU_HOURS)
        val out = HashMap<Drive, Double>()
        for (d in Drive.entries) {
            if (d == Drive.REST) continue
            val l = level(s, d)
            out[d] = when (d) {
                Drive.BOREDOM -> build(l, h * rate(d), d.buildHours, 1 - (s.stimulation + stim) / 2)
                Drive.CURIOSITY -> build(l, h * rate(d), d.buildHours, 0.8)
                Drive.SOCIAL -> build(l, h * rate(d), d.buildHours, if (sinceHeardHours == null) 0.5 else min(1.0, 0.3 + sinceHeardHours / 12.0))
                Drive.NOVELTY -> build(l, h * rate(d), d.buildHours, (s.repetition + rep) / 2)
                Drive.FED_UP -> l * exp(-h / FED_UP_RELIEF_TAU_HOURS)
                Drive.PURSE -> l
                Drive.REST -> 0.0
            }
        }
        return State(out.filterValues { it > 0.002 }, now, stim, rep)
    }

    const val STIM_TAU_HOURS = 0.5
    const val REPEAT_TAU_HOURS = 2.0

    /** A need builds toward its [pressure] (0..1, how much is unmet) with its time constant: `L + (p - L)(1 - e^(-h/tau))`, never past [pressure]. */
    private fun build(l: Double, h: Double, tau: Double, pressure: Double): Double =
        if (l >= pressure) l else (l + (pressure - l) * (1 - exp(-h / tau))).coerceIn(0.0, 1.0)

    /** Something engaged her: [amount] 0..1. Raises stimulation, eases boredom. */
    fun engaged(s: State, now: Long, amount: Double): State {
        val t = tick(s, now)
        return t.copy(stimulation = min(1.0, t.stimulation + 0.5 * amount), levels = t.levels.withEased(Drive.BOREDOM, 0.6 * amount))
    }

    /** She did or saw something new: eases novelty hard and boredom a little; curiosity is satisfied by [learned] (0..1). */
    fun somethingNew(s: State, now: Long, learned: Double = 0.0): State {
        val t = tick(s, now)
        return t.copy(
            repetition = t.repetition * 0.5,
            stimulation = min(1.0, t.stimulation + 0.3),
            levels = t.levels.withEased(Drive.NOVELTY, 0.7).withEased(Drive.BOREDOM, 0.3).withEased(Drive.CURIOSITY, 0.7 * learned)
        )
    }

    /** She did what she did before: novelty builds (the next tick moves it toward the repetition). */
    fun repeated(s: State, now: Long, amount: Double = 0.2): State {
        val t = tick(s, now)
        return t.copy(repetition = min(1.0, t.repetition + amount))
    }

    /**
     * He got in touch at [now]. [gapHours] since the last time and [expectedGapHours] what she expects of him: it eases
     * the need for him (warm contact more: [warm] 0..1), and a contact sooner than she expected builds fed-up by how
     * much sooner (twice as often as expected builds twice as much), with [demand] 0..1 for how much it asks of her.
     */
    fun heContacted(s: State, now: Long, gapHours: Double, expectedGapHours: Double, warm: Double = 0.5, demand: Double = 0.3): State {
        val t = tick(s, now)
        val soon = if (gapHours <= 0.0) 3.0 else min(3.0, expectedGapHours / gapHours)
        val addFed = if (soon > 1.0) FED_STEP * (soon - 1.0) * (0.5 + demand) else 0.0
        return t.copy(
            levels = t.levels.withEased(Drive.SOCIAL, 0.35 + 0.4 * warm).plus(
                Drive.FED_UP to min(1.0, level(t, Drive.FED_UP) + addFed)
            ),
            stimulation = min(1.0, t.stimulation + 0.2)
        )
    }

    const val FED_STEP = 0.18

    /** Time to herself eases being fed up with him. */
    fun timeAlone(s: State, now: Long, hours: Double): State {
        val t = tick(s, now)
        return t.copy(levels = t.levels.withEased(Drive.FED_UP, min(0.6, 0.15 * hours)))
    }

    /** How short she is of money at [now] ([Money.scarcity]): the purse drive is that much, easing at once when she is better off. */
    fun purse(s: State, now: Long, scarcity: Double): State {
        val t = tick(s, now)
        return t.copy(levels = t.levels + (Drive.PURSE to scarcity.coerceIn(0.0, 1.0)))
    }

    private fun Map<Drive, Double>.withEased(d: Drive, by: Double): Map<Drive, Double> =
        this + (d to max(0.0, (this[d] ?: 0.0) * (1 - by.coerceIn(0.0, 1.0))))

    /** The levels at [now] with REST filled in from [sleepiness] (0..1). */
    fun read(s: State, now: Long, sleepiness: Double, sinceHeardHours: Double? = null, rate: (Drive) -> Double = { 1.0 }): Map<Drive, Double> =
        tick(s, now, sinceHeardHours, rate).levels + (Drive.REST to sleepiness.coerceIn(0.0, 1.0))

    /** The strongest urge as a number, 0..1: 0 below [URGE_AT]; it is what may bring her next moment forward. */
    fun pressure(levels: Map<Drive, Double>): Double {
        val top = levels.filterKeys { it != Drive.REST && it != Drive.FED_UP && it != Drive.PURSE }.values.maxOrNull() ?: 0.0
        return if (top < URGE_AT) 0.0 else ((top - URGE_AT) / (1 - URGE_AT)).coerceIn(0.0, 1.0)
    }

    /** What she is told of her drives, first person: only those past [URGE_AT], and only as a feeling in her. Empty at rest. */
    fun lines(levels: Map<Drive, Double>): String {
        val urges = levels.filter { it.value >= URGE_AT }.entries.sortedByDescending { it.value }.take(3)
        if (urges.isEmpty()) return ""
        val said = urges.joinToString("\n") { (d, v) ->
            val how = if (v >= 0.85) "badly" else "some"
            when (d) {
                Drive.BOREDOM -> "you are bored, $how: little has been going on."
                Drive.CURIOSITY -> "you are curious about something and have not followed it, $how."
                Drive.SOCIAL -> "you are wanting him, $how: it has been a while."
                Drive.NOVELTY -> "you want something you have not done or seen before, $how: it has all been the same."
                Drive.FED_UP -> "you are fed up with being at, $how: you want to be left to yourself for a bit."
                Drive.PURSE -> "you are uneasy about money, $how: what you have to spend is running low."
                Drive.REST -> "you are tired, $how."
            }
        }
        return "what you feel pulling at you (urges: yours to act on or not, nothing is asked):\n$said"
    }

    fun encode(s: State): String = listOf("d1", s.atMillis, s.stimulation, s.repetition, s.levels.entries.joinToString(";") { "${it.key.name}=${it.value}" }).joinToString("|")

    fun decode(raw: String?): State {
        if (raw.isNullOrBlank()) return State()
        return try {
            val p = raw.split("|")
            if (p.size < 5 || p[0] != "d1") return State()
            State(
                levels = p[4].split(";").filter { it.contains("=") }.mapNotNull { kv -> val (k, v) = kv.split("=", limit = 2); Drive.entries.firstOrNull { it.name == k }?.let { it to v.toDouble().coerceIn(0.0, 1.0) } }.toMap(),
                atMillis = p[1].toLong(), stimulation = p[2].toDouble().coerceIn(0.0, 1.0), repetition = p[3].toDouble().coerceIn(0.0, 1.0)
            )
        } catch (e: Exception) {
            State()
        }
    }
}
