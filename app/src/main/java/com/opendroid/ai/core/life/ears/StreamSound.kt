package com.opendroid.ai.core.life.ears

import com.opendroid.ai.data.models.LLMConfig

/**
 * His voice itself for her stream (CONTINUOUS_PLAN §2.3, decision 8): in which encoding a clip
 * of it goes to her brain. No encoder is made here: a clip is made by the ones the ears already
 * have ([EarsProbe.clip]), the WAV file his spoken message carried before her stream
 * ([HeardClip]) and the phone's own Ogg Opus encoder ([OpusClip]).
 *
 *  - Where her brain takes no sound, or his settings do not let his voice reach it
 *    ([HeardClip.reachesHer]), no clip is made: she reads the phone's transcript.
 *  - Ogg Opus, where the ears probe found that her brain heard a clip in it ([oggName]) and the
 *    phone can encode it: about an eighth of a WAV file's bytes, on Wi-Fi and on mobile data.
 *  - Otherwise a WAV file, as before her stream. Not on mobile data while he has "Slower on
 *    mobile data" on (decision 8): every beat sends again all the sound still in front of her,
 *    and a WAV file is too many bytes for his data plan. Then no clip is made.
 *
 * Pure, in memory only (I6): the bytes are the caller's, to hand on and zero.
 */
object StreamSound {

    /** One clip of his voice as her brain is sent it: [bytes], and the `input_audio` format word for them. */
    class Clip(val bytes: ByteArray, val format: String) {
        override fun toString(): String = "StreamSound.Clip($format, ${bytes.size} bytes)"
    }

    /** The format word of a WAV clip. */
    const val WAV = "wav"

    /** Why his voice stopped reaching her as sound, as her next beat is told it ([com.opendroid.ai.core.mind.SoundSink.soundOff]). */
    const val OFF_HIS_SETTINGS = "he has it switched off, or your brain as he has it set takes no sound"
    const val OFF_MOBILE_DATA = "he is on mobile data, and his voice as sound is too much to send there"
    const val OFF_NOT_MADE = "the phone could not make his voice ready for you"

    /**
     * The name under which the ears probe found that her brain, as [config] stands, heard an
     * Ogg Opus clip (`ogg` or `opus`), from its newest such finding; null where it found none.
     */
    fun oggName(config: LLMConfig): String? {
        val model = HeardClip.brainModel(config).trim().lowercase()
        if (model.isEmpty()) return null
        return EarsProbe.recorded(config)
            .firstOrNull { it.model == model && it.format == EarsProbe.Format.OGG_OPUS && it.result == EarsProbe.Result.HEARD }
            ?.formatName
    }

    /** Whether a WAV clip is held back: he is on mobile data and has "Slower on mobile data" on (decision 8). */
    fun wavHeld(config: LLMConfig, onMobileData: Boolean): Boolean = onMobileData && config.mindSlowOnMobileData

    /**
     * [samples] (16 kHz mono, -1..1: his voice) as the clip her brain is sent, or null where
     * his voice does not go to it as sound now. [opus] is the phone's Opus encoder ([OpusClip.ogg]):
     * null where the phone has none. [samples] stay the caller's.
     */
    fun clip(samples: FloatArray, config: LLMConfig, onMobileData: Boolean, opus: (ShortArray) -> ByteArray?): Clip? {
        if (samples.isEmpty() || !HeardClip.reachesHer(config)) return null
        oggName(config)?.let { name ->
            EarsProbe.clip(samples, EarsProbe.Format.OGG_OPUS, opus)?.let { return Clip(it, name) }
        }
        if (wavHeld(config, onMobileData)) return null
        return EarsProbe.clip(samples, EarsProbe.Format.WAV, opus)?.let { Clip(it, WAV) }
    }
}
