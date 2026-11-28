package com.opendroid.ai.core.voice.own

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How her own voice is delivered from how she feels (1.0.25): the same voice, the same words, a different pace.
 *
 * Her voice is one speaker (her voice actress's, in Japanese and in English), and it never picks her words, so what
 * affect can change without making anything up is how she says them: keyed up and glad she is quicker, low or tired
 * she is slower and her pauses open up (a pause is [OwnVoice.SENTENCE_PAUSE_SECONDS] over the pace). Laughs and
 * sighs are her own written ones ("haha", "www", "haa"), said by that voice at that pace. The range is narrow on
 * purpose: past it a VITS voice stops sounding like her.
 */
object VoiceDelivery {

    /** The share of her normal pace she speaks at, never outside [MIN_FACTOR]..[MAX_FACTOR]. */
    fun paceFactor(arousal: Double, valence: Double): Float {
        val keyedUp = (arousal - 0.3) / 0.7                  // -0.43..1 around her resting arousal
        val glad = valence.coerceIn(-1.0, 1.0)
        val raw = 1.0 + 0.12 * keyedUp + 0.05 * glad - 0.06 * (if (glad < 0) -glad else 0.0)
        // Steps of a fiftieth, so a line made ahead and the same line said a moment later ask for the same pace.
        val stepped = (raw * 50.0).roundToInt() / 50.0
        return stepped.toFloat().coerceIn(MIN_FACTOR, MAX_FACTOR)
    }

    const val MIN_FACTOR = 0.86f
    const val MAX_FACTOR = 1.14f

    /** Where how she feels comes from, as (arousal, valence): set once at start; null reads as her normal pace. */
    @Volatile
    var source: (() -> Pair<Double, Double>)? = null

    /** The factor for now. */
    fun pace(): Float = runCatching { source?.invoke()?.let { (arousal, valence) -> paceFactor(arousal, valence) } }.getOrNull() ?: 1f

    /** [base] (the speed he set) delivered as she feels, inside the bounds of the voice. */
    fun applied(base: Float, factor: Float = pace()): Float =
        if (abs(factor - 1f) < 1e-6f) base else (base * factor).coerceIn(0.5f, 2.0f)
}
