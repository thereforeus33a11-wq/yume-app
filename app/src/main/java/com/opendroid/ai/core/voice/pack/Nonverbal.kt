package com.opendroid.ai.core.voice.pack

import com.opendroid.ai.core.voice.own.Breathing
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Her laugh and her sigh for the voice pack (1.0.26): short sounds cut from the clips he gave
 * (voice-analysis/cut_nonverbal.py; assets/supertonic/nonverbal, laugh.f32 and sigh.f32, 44.1 kHz float samples).
 * A sentence of hers that ends in a laugh, or starts with a sigh ([SupertonicPack.tagged]), gets the real sound there,
 * at a level set from her words around it.
 */
object Nonverbal {

    const val DIR = "nonverbal"
    const val RATE = 44_100
    const val LAUGH = "<laugh>"
    const val SIGH = "<sigh>"

    class Sounds(val laugh: FloatArray, val sigh: FloatArray)

    fun has(text: String): Boolean = LAUGH in text || SIGH in text

    fun strip(text: String): String = text.replace(LAUGH, " ").replace(SIGH, " ").replace(Regex("\\s+"), " ").trim()

    /** Both sounds by name through [read], at [sampleRate]; null when either is missing (the tags are then left to the model). */
    fun load(read: (String) -> ByteArray, sampleRate: Int): Sounds? = runCatching {
        fun one(name: String): FloatArray {
            val bytes = read("$name.f32")
            require(bytes.size >= 4 && bytes.size % 4 == 0)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val raw = FloatArray(buf.remaining()).also { buf.get(it) }
            require(raw.all { it.isFinite() })
            return if (sampleRate == RATE) raw else Breathing.resample(raw, RATE / sampleRate.toFloat())
        }
        Sounds(one("laugh"), one("sigh"))
    }.getOrNull()

    /** [body] with the sigh before it and the laugh after it, each a little under the level of her words. */
    fun splice(body: FloatArray, sounds: Sounds, sigh: Boolean, laugh: Boolean, rate: Int, gain: Float): FloatArray {
        val speech = rms(body).takeIf { it > 1e-4f } ?: (0.08f * gain)
        val gap = FloatArray((GAP_SECONDS * rate).toInt())
        val parts = ArrayList<FloatArray>()
        if (sigh) { parts += level(sounds.sigh, speech * SIGH_LEVEL); if (body.isNotEmpty()) parts += gap }
        if (body.isNotEmpty()) parts += body
        if (laugh) { if (body.isNotEmpty()) parts += gap; parts += level(sounds.laugh, speech * LAUGH_LEVEL) }
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { p.copyInto(out, at); at += p.size }
        return out
    }

    private fun level(x: FloatArray, wantRms: Float): FloatArray {
        val have = max(rms(x), 1e-6f)
        val k = wantRms / have
        return FloatArray(x.size) { (x[it] * k).coerceIn(-1f, 1f) }
    }

    /** The level of the loud part (frames above a tenth of the peak), so pauses do not pull it down. */
    fun rms(x: FloatArray): Float {
        if (x.isEmpty()) return 0f
        var peak = 0f
        for (v in x) peak = max(peak, kotlin.math.abs(v))
        val floor = peak * 0.1f
        var sum = 0.0; var n = 0
        for (v in x) if (kotlin.math.abs(v) >= floor) { sum += v * v; n++ }
        return if (n == 0) 0f else sqrt(sum / n).toFloat()
    }

    private const val GAP_SECONDS = 0.08f
    private const val LAUGH_LEVEL = 0.8f
    private const val SIGH_LEVEL = 0.6f
}
