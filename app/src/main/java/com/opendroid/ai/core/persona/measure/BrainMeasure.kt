package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.life.ears.EarsProbe
import com.opendroid.ai.core.persona.BrainChoice
import com.opendroid.ai.core.persona.BrainModels
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.LLMConfig

/**
 * "Measure her brain", under "Try her brain": her real speed and cache hits on each brain she
 * could have, the limits on his key, whether Venice takes compressed bodies, whether a brain
 * hears a clip of her voice, and how a brain listens to a recording of his in beats: as sound
 * where it hears, as the phone's transcript where it cannot. All of it on his tap, on his
 * Venice key, through the route each model would take as her brain ([BrainChoice]), and in
 * numbers only (I8): nothing she or a model writes is shown, logged or kept, and no sound or
 * word of his is written anywhere (I6).
 *
 * The rules of who may be measured and with what are here; the measures are [SpeedRun],
 * [GzipCheck], [EarsProbeRun] and [ListeningRound].
 */
object BrainMeasure {

    /** Why [model] cannot be measured as [config] stands, in his words; null when it can. */
    fun whyNot(config: LLMConfig, model: String): String? {
        if (BrainModels.encrypted(model)) {
            return "Not measured here: the encrypted route is not streamed yet, so a measure of it would not be her speed."
        }
        return BrainChoice.whyNot(config, model)
    }

    /** Her reply options on [model], as "Use this one" would set them ([BrainModels.replyOptions]); null for none of its own. */
    fun options(model: String): String? = BrainModels.replyOptions(model).ifBlank { null }

    /** His options for the provider her brain goes through. */
    fun providerOptions(config: LLMConfig): String? = config.extraBodyParams[HerBrain.PROVIDER]?.ifBlank { null }

    /** How her thinking is asked on [model] in a measure, in a few words for his screen. */
    fun thinkingWords(model: String, switchesTurnedDown: Boolean): String = when {
        switchesTurnedDown -> "it turned down the thinking switches, so it was measured without them"
        else -> BrainModels.thinkingLine(model)
    }

    /** How the listening round gives his recording to a brain. */
    enum class Ears(val words: String) {
        SOUND("as sound"),
        TRANSCRIPT("as the phone's transcript")
    }

    /**
     * How the listening round gives his recording to [model] as [config] stands: as sound where
     * it takes sound as her brain ([BrainModels.senses]: Venice lists it as hearing, and he trusts
     * Venice's Private tier for her), or where the ears probe found it heard a WAV clip of her
     * voice while he trusts that tier (Venice's list can leave sound out of a model that hears,
     * D39; the round sends WAV); else as the phone's rolling transcript of it ([TalkWords]), as
     * her brain would get his talk.
     */
    fun listensBy(config: LLMConfig, model: String): Ears {
        val senses = BrainModels.senses(model, config)
        return when {
            senses.hears -> Ears.SOUND
            !senses.untrusted && !BrainModels.encrypted(model) && EarsProbe.heardIn(config, model, EarsProbe.Format.WAV) -> Ears.SOUND
            else -> Ears.TRANSCRIPT
        }
    }

    /**
     * Why the listening round cannot play his recording to [model] as [config] stands; null
     * when it can. A brain that gets it as a transcript ([listensBy]) gets one only where the
     * phone can write his recording down: [wordsReady], her ears' models on the phone.
     */
    fun whyNotListen(config: LLMConfig, model: String, wordsReady: Boolean): String? {
        whyNot(config, model)?.let { return it }
        if (listensBy(config, model) == Ears.TRANSCRIPT && !wordsReady) {
            return "Not played: it gets your recording as the phone's transcript, and the phone writes one only with her ears' models. " +
                "Download them under \"$EARS_SETTINGS\" in her settings first."
        }
        return null
    }

    /** Why a brain gets his recording as a transcript, in a few words; null where it gets the sound. */
    fun whyTranscript(config: LLMConfig, model: String): String? {
        if (listensBy(config, model) == Ears.SOUND) return null
        val senses = BrainModels.senses(model, config)
        return if (senses.untrusted && senses.modelHears) {
            "your voice goes to a Private-tier model only while you trust that tier for her"
        } else {
            "Venice does not list it as taking sound, and the ears probe has not found it hears a WAV clip"
        }
    }

    /** Where her ears' models are downloaded, as her settings name it. */
    const val EARS_SETTINGS = "Her ears"
}
