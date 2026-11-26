package com.opendroid.ai.core.life.ears

import android.content.Context
import com.opendroid.ai.core.voice.own.OwnVoice

/**
 * Her own voice for the ears probe ([EarsProbe]): a voice of hers made for the probe, which
 * reads the probe's number into memory at the ears' 16 kHz, and is let go when the probe is
 * done ([close]). The voice that speaks to him is not touched. Nothing is played and nothing
 * is written anywhere (I6).
 */
class EarsProbeVoice private constructor(private val context: Context) : EarsProbe.Voice {

    private var voice: OwnVoice? = null

    /** [line] in her voice, 16 kHz mono, in memory; null where her voice cannot say it. */
    override fun say(line: String): FloatArray? {
        val own = voice ?: OwnVoice(context).also { voice = it }
        val made = own.render(line) ?: return null
        return try {
            Resample.to(made.samples, made.sampleRate, HeardClip.SAMPLE_RATE)
        } finally {
            made.samples.fill(0f)
        }
    }

    /** Lets her probe voice go. */
    override fun close() {
        voice?.release()
        voice = null
    }

    companion object {
        /** Her voice for a probe, or null where this build carries none. */
        fun of(context: Context): EarsProbeVoice? = if (OwnVoice.isBundled(context)) EarsProbeVoice(context) else null
    }
}
