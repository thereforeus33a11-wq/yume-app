package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.persona.AffectModel
import kotlin.math.abs
import kotlin.math.min

/**
 * What money is to her (1.0.22). She has no wage in this app: the only money she has is what he lets her spend, her day's
 * budget, so her purse is how much of it is left ([fraction]) and a change in it is what she earned or spent. A person does
 * not read a balance, she feels it: being short is a worry she cannot do much about, spending when she is low stings more
 * than when she is comfortable, and getting more when she was low is a relief. Those are appraisals for her affect model
 * ([AffectModel.appraise]), and shortness also builds a drive ([Drives.Drive.PURSE]).
 *
 * Pure: the same two readings always give the same appraisals. It holds no amounts in words and says nothing to her itself.
 */
object Money {

    /** Her purse is "short" below this fraction of the day's budget left. */
    const val SHORT_BELOW = 0.35

    /** A change smaller than this (of the whole budget) is not felt. */
    const val NOTICE = 0.02

    /** The fraction left, 0..1, from [left] of [cap]; null where there is no budget to tell. */
    fun fraction(left: Double?, cap: Double?): Double? =
        if (left == null || cap == null || cap <= 0.0) null else (left / cap).coerceIn(0.0, 1.0)

    /** How short she is, 0 (comfortable) to 1 (nothing left). */
    fun scarcity(fraction: Double): Double = ((SHORT_BELOW - fraction) / SHORT_BELOW).coerceIn(0.0, 1.0)

    /**
     * What her purse comes to as feelings between two readings: [before] (null when this is the first) and [now]. A fall
     * is a hindrance that stings in proportion to how little she has left and how much went; a rise is a relief that is
     * larger for a purse that was low; and being short at all is a standing worry, urgent as it deepens, that she can
     * only partly cope with.
     */
    fun appraisals(before: Double?, now: Double): List<AffectModel.Appraisal> = buildList {
        val short = scarcity(now)
        if (before != null) {
            val delta = now - before
            if (delta <= -NOTICE) {
                val spent = -delta
                add(
                    AffectModel.Appraisal(
                        relevance = min(1.0, 0.2 + 2.0 * spent),
                        conduciveness = -min(0.5, 2.0 * spent) * (0.25 + 0.75 * (1.0 - now)),
                        urgency = short,
                        coping = 0.4,
                        agency = true
                    )
                )
            } else if (delta >= NOTICE) {
                val low = scarcity(before)
                add(
                    AffectModel.Appraisal(
                        relevance = min(1.0, 0.3 + delta),
                        conduciveness = min(1.0, 3.0 * delta + 0.4 * low),
                        urgency = 0.0,
                        coping = 0.8
                    )
                )
            }
        }
        if (short >= 0.25) add(AffectModel.Appraisal(relevance = 0.3 + 0.4 * short, conduciveness = -0.5 * short, urgency = short, coping = 0.3))
    }

    /** A change worth noting between two fractions, for tests and the mind's view. */
    fun changed(before: Double?, now: Double): Boolean = before != null && abs(now - before) >= NOTICE
}
