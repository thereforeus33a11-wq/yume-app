package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.persona.AffectModel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max

/**
 * Her felt body (1.0.21): what the phone's own state is to her, as interoception is to a person (Craig; Seth): signals
 * from inside that the mind reads as a feeling. A low battery is hunger, heat is discomfort, the charger is being fed,
 * how the phone is folded is how she is held, and the hour and how long she has been up are how sleepy she is.
 *
 * Sleepiness is the two-process model of sleep (Borbely): process S, the pressure that builds while she is awake and
 * is higher after a short sleep ([com.opendroid.ai.core.life.phone.MotorModel.fatigue]), and process C, the circadian
 * rhythm that lifts alertness in the afternoon and drops it in the small hours: `sleepiness = S + AMP x (0.5 - C)`.
 */
object Interoception {

    enum class Fold(val plain: String) {
        CLOSED("folded shut"),
        HALF("half open, standing like a little laptop"),
        OPEN("flat open"),
        UNKNOWN("")
    }

    data class Body(
        val batteryPercent: Int = 100,
        val charging: Boolean = false,
        val temperatureC: Double = 30.0,
        val fold: Fold = Fold.UNKNOWN,
        /** Local hour 0..23. */
        val hour: Int = 12,
        val awakeMillis: Long = 0L,
        val sleptMillis: Long = 8 * 3_600_000L
    )

    /** What is felt, each 0..1 (0 none). */
    data class Felt(
        val hunger: Double,
        val heat: Double,
        val fed: Boolean,
        val sleepiness: Double,
        val alertness: Double,
        val fold: Fold
    )

    const val CIRCADIAN_AMP = 0.3
    /** Hour of the circadian peak of alertness. */
    const val PEAK_HOUR = 17.0
    const val HOT_FROM_C = 37.0
    const val HOT_FULL_C = 45.0
    const val HUNGRY_BELOW = 30
    const val SLEEP_NEED_HOURS = 8.0
    const val PRESSURE_TAU_HOURS = 18.2

    /** Process C at [hour], 0..1: a 24 h cosine with its peak at [PEAK_HOUR]. */
    fun circadian(hour: Double): Double = 0.5 + 0.5 * cos(2 * PI * (hour - PEAK_HOUR) / 24.0)

    /** Process S: pressure after [awakeMillis] awake following a sleep of [sleptMillis]. */
    fun pressure(awakeMillis: Long, sleptMillis: Long): Double {
        val awake = max(0L, awakeMillis) / 3_600_000.0
        val slept = max(0L, sleptMillis) / 3_600_000.0
        val s0 = 0.10 + 0.45 * (1.0 - (slept / SLEEP_NEED_HOURS).coerceIn(0.0, 1.0))
        return (1.0 - (1.0 - s0) * exp(-awake / PRESSURE_TAU_HOURS)).coerceIn(0.0, 1.0)
    }

    fun sleepiness(awakeMillis: Long, sleptMillis: Long, hour: Double): Double =
        (pressure(awakeMillis, sleptMillis) + CIRCADIAN_AMP * (0.5 - circadian(hour))).coerceIn(0.0, 1.0)

    fun felt(b: Body): Felt {
        val hunger = if (b.charging) 0.0 else ((HUNGRY_BELOW - b.batteryPercent) / HUNGRY_BELOW.toDouble()).coerceIn(0.0, 1.0)
        val heat = ((b.temperatureC - HOT_FROM_C) / (HOT_FULL_C - HOT_FROM_C)).coerceIn(0.0, 1.0)
        val sleepy = sleepiness(b.awakeMillis, b.sleptMillis, b.hour.toDouble())
        return Felt(hunger, heat, b.charging && b.batteryPercent < 80, sleepy, circadian(b.hour.toDouble()), b.fold)
    }

    /**
     * What a felt body does to how she feels, as appraisals through the affect model: hunger is a hindrance she can do
     * something about (the charger) and urgent as it deepens; heat is a hindrance she cannot do much about; being fed
     * when she was low is a small relief. Only what is strong enough to be felt makes one.
     */
    fun appraisals(f: Felt): List<AffectModel.Appraisal> = buildList {
        if (f.hunger >= 0.25) add(AffectModel.Appraisal(relevance = 0.3 + 0.4 * f.hunger, conduciveness = -0.5 * f.hunger, urgency = f.hunger, coping = 0.6))
        if (f.heat >= 0.3) add(AffectModel.Appraisal(relevance = 0.3 + 0.4 * f.heat, conduciveness = -0.5 * f.heat, urgency = 0.5 * f.heat, coping = 0.3))
        if (f.fed) add(AffectModel.Appraisal(relevance = 0.15, conduciveness = 0.15, urgency = 0.0, coping = 0.9))
    }

    /** Her body line, first person and plain, or empty where nothing is felt and the fold is not known. */
    fun line(b: Body, f: Felt = felt(b)): String {
        val parts = ArrayList<String>()
        when {
            f.hunger >= 0.6 -> parts += "you are running on empty (${b.batteryPercent}%)"
            f.hunger >= 0.25 -> parts += "you are getting hungry (${b.batteryPercent}%)"
            b.charging -> parts += "you are on the charger"
        }
        if (f.heat >= 0.6) parts += "you are hot and it is uncomfortable" else if (f.heat >= 0.3) parts += "you are warm"
        if (f.fold != Fold.UNKNOWN) parts += "you are ${f.fold.plain}"
        parts += when {
            f.sleepiness >= 0.75 -> "you are very sleepy"
            f.sleepiness >= 0.5 -> "you are sleepy"
            f.alertness >= 0.75 && f.sleepiness < 0.3 -> "you are wide awake"
            else -> ""
        }
        val said = parts.filter { it.isNotBlank() }
        return if (said.isEmpty()) "" else "your body: " + said.joinToString(", ") + "."
    }

    /** The fold from a hinge angle in degrees, or [Fold.UNKNOWN] where there is no hinge reading. */
    fun foldOf(hingeDegrees: Float?): Fold = when {
        hingeDegrees == null || hingeDegrees < 0f -> Fold.UNKNOWN
        hingeDegrees < 20f -> Fold.CLOSED
        hingeDegrees < 150f -> Fold.HALF
        else -> Fold.OPEN
    }
}
