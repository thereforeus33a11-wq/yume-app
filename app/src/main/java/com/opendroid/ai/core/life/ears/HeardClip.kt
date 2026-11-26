package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.replyProviderName
import com.opendroid.ai.data.models.selectedModelFor
import java.util.Base64

/**
 * A short clip of his speech as a model of hers that hears is sent it (Venice's
 * `input_audio` part: base64, `wav`): 16-bit PCM, 16 kHz, mono, with the RIFF header and
 * nothing else in it. Made in memory and never written anywhere (I6); the bytes it is made
 * of are zeroed once the base64 is made.
 */
object HeardClip {

    /** The longest stretch of his speech that goes as sound. Longer speech goes as words only. */
    const val MAX_MILLIS = 30_000L

    /**
     * Whether a clip of his voice reaches her model as sound as [config] stands: her model is
     * set to take sound, its route carries more than text (the encrypted exchange carries text
     * only), its provider has a place for it (not one inside the app), and Venice does not list
     * the model as taking no sound.
     */
    fun reachesHer(config: LLMConfig): Boolean {
        if (!config.personaChatHearsAudio || RouteClassifier.personaRoute(config) == RoutePrivacy.ENCRYPTED) return false
        val provider = config.replyProviderName()
        if (ProviderCatalog.isOnDevice(provider)) return false
        if (RouteClassifier.hostOf(RouteClassifier.endpointOf(config, provider)) != VenicePrivateTier.HOST) return true
        return VenicePrivateTier.caps(brainModel(config), config)?.audio != false
    }

    /** The model her words are written by, as [config] stands; empty where it names none. */
    fun brainModel(config: LLMConfig): String {
        val provider = config.replyProviderName()
        return config.personaChatModel.trim().ifEmpty { if (ProviderCatalog.isKnown(provider)) config.selectedModelFor(provider) else "" }
    }

    /** The ears' sample rate. */
    const val SAMPLE_RATE = 16_000

    /** [samples] (16 kHz mono, -1..1) as a WAV file in base64. [samples] are the caller's. */
    fun wav(samples: FloatArray): String {
        val bytes = wavBytes(samples)
        return try {
            Base64.getEncoder().encodeToString(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** [samples] as the bytes of a WAV file. */
    internal fun wavBytes(samples: FloatArray): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArray(HEADER_BYTES + dataBytes)
        fun ascii(at: Int, text: String) = text.forEachIndexed { i, c -> out[at + i] = c.code.toByte() }
        fun int32(at: Int, value: Int) {
            out[at] = (value and 0xff).toByte()
            out[at + 1] = ((value shr 8) and 0xff).toByte()
            out[at + 2] = ((value shr 16) and 0xff).toByte()
            out[at + 3] = ((value shr 24) and 0xff).toByte()
        }
        fun int16(at: Int, value: Int) {
            out[at] = (value and 0xff).toByte()
            out[at + 1] = ((value shr 8) and 0xff).toByte()
        }
        ascii(0, "RIFF")
        int32(4, 36 + dataBytes)
        ascii(8, "WAVE")
        ascii(12, "fmt ")
        int32(16, 16)
        int16(20, 1)
        int16(22, 1)
        int32(24, SAMPLE_RATE)
        int32(28, SAMPLE_RATE * 2)
        int16(32, 2)
        int16(34, 16)
        ascii(36, "data")
        int32(40, dataBytes)
        var at = HEADER_BYTES
        for (sample in samples) {
            val v = (sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt()
            int16(at, v)
            at += 2
        }
        return out
    }

    private const val HEADER_BYTES = 44
}
