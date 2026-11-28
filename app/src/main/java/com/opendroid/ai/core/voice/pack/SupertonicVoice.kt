package com.opendroid.ai.core.voice.pack

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.opendroid.ai.core.voice.own.BreathBank
import com.opendroid.ai.core.voice.own.Breathing
import com.opendroid.ai.core.voice.own.CmuDict
import com.opendroid.ai.core.voice.own.GyaruProsody
import com.opendroid.ai.core.voice.own.KanaText
import com.opendroid.ai.core.voice.own.Nonverbal
import com.opendroid.ai.core.voice.own.OwnVoice
import com.opendroid.ai.core.voice.own.Resampler
import com.opendroid.ai.core.voice.own.VoiceParts
import com.opendroid.ai.core.voice.own.VoiceSource
import java.io.File
import kotlin.math.pow

/**
 * Her expressive voice from the optional pack ([SupertonicPack]), as her live track uses a voice ([VoiceSource]): each
 * sentence is said in Japanese or English by what is written in it, in her own style ([HerSupertonicStyle]: the preset
 * nearest her, its pitch, pace and level moved toward the clips he gave), and a laugh or a sigh she typed is said as
 * one. The pace her affect sets reaches it as for her own voice (the speed of the line).
 *
 * Only used when the pack is on the phone and he switched it on; anything else (missing, broken, a load that fails)
 * gives null here and her own voice says the line ([PackOrOwn]).
 */
class SupertonicVoice(private val context: Context) : VoiceSource {

    private class Engine(
        val tts: OfflineTts,
        val style: HerSupertonicStyle.Params,
        val breathing: Breathing?,
        val kana: KanaText?,
        val sounds: Nonverbal.Sounds?,
        val gate: Nonverbal.Gate = Nonverbal.Gate(),
    )

    private val lock = Any()
    private val inUse = Any()
    @Volatile private var engine: Engine? = null
    @Volatile private var retryAt = 0L
    @Volatile private var released = false

    private val root: File get() = File(context.noBackupFilesDir, SupertonicPack.DIRECTORY)

    fun installed(): Boolean = SupertonicPack.ready(root)

    fun prepare(): Boolean {
        engine?.let { return true }
        if (released || SystemClock.elapsedRealtime() < retryAt || !installed()) return false
        synchronized(lock) {
            engine?.let { return true }
            return try {
                val style = HerSupertonicStyle.load(context, root) ?: error("her style is not in this build")
                val tts = OfflineTts(
                    assetManager = null,
                    config = OfflineTtsConfig(
                        model = OfflineTtsModelConfig(
                            supertonic = OfflineTtsSupertonicModelConfig(
                                durationPredictor = File(root, "duration_predictor.int8.onnx").path,
                                textEncoder = File(root, "text_encoder.int8.onnx").path,
                                vectorEstimator = File(root, "vector_estimator.int8.onnx").path,
                                vocoder = File(root, "vocoder.int8.onnx").path,
                                ttsJson = File(root, "tts.json").path,
                                unicodeIndexer = File(root, "unicode_indexer.bin").path,
                                voiceStyle = style.styleFile.path,
                            ),
                            numThreads = THREADS,
                        )
                    )
                )
                // Her breaths for this voice, cut from the clips he gave (assets/supertonic/breaths); none if missing.
                val bank = BreathBank.load({ name -> context.assets.open("${HerSupertonicStyle.ASSETS}/${BreathBank.DIR}/$name").use { it.readBytes() } }, tts.sampleRate())
                // Her accent: the same English-to-katakana reading as her own voice (its pronouncing dictionary).
                val kana = if (style.accentedEnglish) {
                    val dict = runCatching { context.assets.open("${OwnVoice.ASSETS}/${OwnVoice.CMUDICT}").use(CmuDict::load) }.getOrDefault(emptyMap())
                    KanaText { dict[it] }
                } else null
                // Her laugh and sigh, cut from the clips he gave (assets/supertonic/nonverbal): played where the line
                // has one, in place of the model's own expression tags (which it takes only now and then).
                val sounds = Nonverbal.load({ name -> context.assets.open("${Nonverbal.ASSET_DIR}/${Nonverbal.DIR}/$name").use { it.readBytes() } }, tts.sampleRate())
                engine = Engine(tts, style, bank?.let { Breathing(it, tts.sampleRate()) }, kana, sounds)
                true
            } catch (e: Throwable) {
                Log.w(TAG, "The voice pack could not be loaded; her own voice speaks: ${e.javaClass.simpleName}")
                retryAt = SystemClock.elapsedRealtime() + RETRY_AFTER_MILLIS
                false
            }
        }
    }

    override fun <T> withParts(block: (VoiceParts) -> T): T? {
        if (!prepare()) return null
        synchronized(inUse) {
            val e = engine ?: return null
            if (released) return null
            return block(Parts(e))
        }
    }

    fun release() {
        released = true
        synchronized(inUse) { engine?.tts?.release(); engine = null }
    }

    private inner class Parts(private val e: Engine) : VoiceParts {
        override val sampleRate: Int get() = e.tts.sampleRate()
        override val speakers: Int get() = 1
        override val breathing: Breathing? get() = e.breathing

        override fun read(normalized: String): List<IntArray>? {
            val tagged = SupertonicPack.tagged(normalized)
            val line = e.kana?.let { k -> SupertonicPack.accented(tagged) { GyaruProsody.apply(k.convert(it)) } } ?: tagged
            return SupertonicPack.sentences(line).takeIf { it.isNotEmpty() }
        }

        override fun make(codepoints: IntArray, speed: Float, sid: Int): FloatArray = say(e, SupertonicPack.text(codepoints), speed)

        override fun makeEach(pieces: List<IntArray>, speed: Float, sid: Int, each: (Int, FloatArray) -> Boolean) {
            for ((i, p) in pieces.withIndex()) if (!each(i, make(p, speed, 0))) return
        }
    }

    private fun say(e: Engine, text: String, speed: Float): FloatArray {
        val sounds = e.sounds
        if (sounds == null || !Nonverbal.has(text)) return speak(e, text, speed)
        // Not on every line: a typed laugh or sigh the gate holds back is left out of what is said.
        val sigh = Nonverbal.SIGH in text && e.gate.sigh()
        val laugh = Nonverbal.LAUGH in text && e.gate.laugh()
        val words = Nonverbal.strip(text)
        val body = if (words.any(Char::isLetterOrDigit)) speak(e, words, speed) else FloatArray(0)
        val out = Nonverbal.splice(body, sounds.sigh().takeIf { sigh }, sounds.laugh().takeIf { laugh }, e.tts.sampleRate(), fallbackRms = 0.08f * e.style.gain)
        return if (out.isEmpty()) FloatArray(e.tts.sampleRate() / 10) else out
    }

    private fun speak(e: Engine, text: String, speed: Float): FloatArray {
        val s = e.style
        // Pitch moves by drawing the sound a little faster than it was made, so it is made that much slower first.
        val k = 2.0.pow(s.pitchSemitones / 12.0).toFloat()
        val pace = (speed * s.speed / k).coerceIn(0.4f, 2.5f)
        val made = e.tts.generateWithConfig(
            text,
            GenerationConfig(sid = 0, speed = pace, numSteps = s.steps, extra = mapOf("lang" to SupertonicPack.languageOf(text)))
        ).samples
        val rate = e.tts.sampleRate()
        val shifted = if (k == 1f) made else Resampler((rate * k).toInt(), rate).resample(made)
        if (s.gain != 1f) for (i in shifted.indices) shifted[i] = (shifted[i] * s.gain).coerceIn(-1f, 1f)
        return shifted
    }

    companion object {
        private const val TAG = "SupertonicVoice"
        private const val THREADS = 4
        private const val RETRY_AFTER_MILLIS = 5 * 60_000L
    }
}

/**
 * The pack when it is on, on the phone and loads; her own voice otherwise. Never the phone's voice.
 */
class PackOrOwn(private val pack: VoiceSource, private val own: VoiceSource, private val wanted: () -> Boolean) : VoiceSource {
    override fun <T> withParts(block: (VoiceParts) -> T): T? {
        if (wanted()) pack.withParts(block)?.let { return it }
        return own.withParts(block)
    }
}
