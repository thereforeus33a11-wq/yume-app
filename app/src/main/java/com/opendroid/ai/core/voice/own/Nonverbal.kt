package com.opendroid.ai.core.voice.own

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Her laugh and her sigh (1.0.26, in her own voice too from 1.0.27): short sounds cut from the clips of a friend of
 * the owner's, who agreed to their use (voice-analysis/cut_nonverbal.py; assets/supertonic/nonverbal, 44.1 kHz float
 * samples, two of each). A laugh she typed at the end of a line, or a sigh at its start, is played as the real sound in
 * place of the typed one, at a level taken from her own words around it, and not on every line ([Gate]).
 */
object Nonverbal {

    const val ASSET_DIR = "supertonic"
    const val DIR = "nonverbal"
    const val RATE = 44_100
    const val LAUGH = "<laugh>"
    const val SIGH = "<sigh>"

    /** Two takes of each, so a second laugh is not the first one again. */
    class Sounds(val laughs: List<FloatArray>, val sighs: List<FloatArray>) {
        constructor(laugh: FloatArray, sigh: FloatArray) : this(listOf(laugh), listOf(sigh))
        fun laugh(random: Random = Random.Default): FloatArray = laughs[random.nextInt(laughs.size)]
        fun sigh(random: Random = Random.Default): FloatArray = sighs[random.nextInt(sighs.size)]
    }

    // ── What she typed ───────────────────────────────────────────────────────────────

    private val LAUGH_END = Regex("""(?i)(?:\s|^)(?:a?ha(?:ha)+|he(?:he)+|hihi+|ww+|kusa)[\s.!?~]*$""")
    private val SIGH_START = Regex("""(?i)^\s*(?:haa+|hah+\.\.\.|ha+\.\.\.|sigh|はぁ+|はあ+)(?=[\s.,…]|$)[\s.,…]*""")

    /** A laugh typed at the end of [text]. */
    fun typedLaugh(text: String): Boolean = LAUGH_END.containsMatchIn(text)

    /** A sigh typed at the start of [text]. */
    fun typedSigh(text: String): Boolean = SIGH_START.find(text)?.let { it.range.first == 0 && it.value.isNotBlank() } == true

    /** [text] without the typed laugh at its end and/or the typed sigh at its start. */
    fun without(text: String, sigh: Boolean, laugh: Boolean): String {
        var t = text
        if (laugh) LAUGH_END.find(t)?.let { m -> t = t.substring(0, m.range.first).trimEnd() }
        if (sigh) SIGH_START.find(t)?.let { m -> if (m.range.first == 0) t = t.substring(m.range.last + 1).trimStart() }
        return t.trim()
    }

    fun has(text: String): Boolean = LAUGH in text || SIGH in text

    /** The model's expression tags off a line (the pack's way of carrying them). */
    fun strip(text: String): String = text.replace(LAUGH, " ").replace(SIGH, " ").replace(Regex("\\s+"), " ").trim()

    // ── Not on every line ────────────────────────────────────────────────────────────

    /**
     * Decides whether a typed laugh or sigh is played as the sound: some of the time, and not twice within a while of
     * the same kind, so it stays a thing she does now and then. Otherwise the typed one is said as before.
     */
    class Gate(
        private val random: Random = Random.Default,
        private val clock: () -> Long = System::currentTimeMillis,
        private val chance: Float = CHANCE,
        private val coolMillis: Long = COOL_MILLIS,
    ) {
        private var lastLaugh = Long.MIN_VALUE / 2
        private var lastSigh = Long.MIN_VALUE / 2

        @Synchronized fun laugh(): Boolean = allow(lastLaugh) { lastLaugh = it }
        @Synchronized fun sigh(): Boolean = allow(lastSigh) { lastSigh = it }

        private inline fun allow(last: Long, set: (Long) -> Unit): Boolean {
            val now = clock()
            if (now - last < coolMillis || random.nextFloat() >= chance) return false
            set(now)
            return true
        }

        companion object {
            const val CHANCE = 0.65f
            const val COOL_MILLIS = 30_000L
        }
    }

    // ── The sounds ───────────────────────────────────────────────────────────────────

    /** Every sound by name through [read], at [sampleRate]; null when any is missing (the typed ones are then said). */
    fun load(read: (String) -> ByteArray, sampleRate: Int): Sounds? = runCatching {
        val draw = if (sampleRate == RATE) null else Resampler(RATE, sampleRate)
        fun one(name: String): FloatArray {
            val bytes = read("$name.f32")
            require(bytes.size >= 4 && bytes.size % 4 == 0)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val raw = FloatArray(buf.remaining()).also { buf.get(it) }
            require(raw.all { it.isFinite() })
            return draw?.resample(raw) ?: raw
        }
        Sounds(listOf(one("laugh"), one("laugh2")), listOf(one("sigh"), one("sigh2")))
    }.getOrNull()

    /** The friend's breaths (assets/supertonic/breaths, one file per kind, 44.1 kHz) at [sampleRate]; null if any is missing. */
    fun loadBreaths(read: (String) -> ByteArray, sampleRate: Int): Map<Breathing.Kind, FloatArray>? = runCatching {
        val draw = if (sampleRate == RATE) null else Resampler(RATE, sampleRate)
        Breathing.Kind.entries.associateWith { kind ->
            val bytes = read("${kind.asset}.f32")
            require(bytes.size >= 4 && bytes.size % 4 == 0)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val raw = FloatArray(buf.remaining()).also { buf.get(it) }
            require(raw.all { it.isFinite() })
            draw?.resample(raw) ?: raw
        }
    }.getOrNull()

    /** [x] set to the level [wantRms] (of its loud part). */
    fun level(x: FloatArray, wantRms: Float): FloatArray {
        val k = wantRms / max(rms(x), 1e-6f)
        return FloatArray(x.size) { (x[it] * k).coerceIn(-1f, 1f) }
    }

    /** [body] with the sigh before it and the laugh after it, each under the level of her words. */
    fun splice(body: FloatArray, sigh: FloatArray?, laugh: FloatArray?, rate: Int, fallbackRms: Float): FloatArray {
        val speech = rms(body).takeIf { it > 1e-4f } ?: fallbackRms
        val gap = FloatArray((GAP_SECONDS * rate).toInt())
        val parts = ArrayList<FloatArray>()
        if (sigh != null) { parts += level(sigh, speech * SIGH_LEVEL); if (body.isNotEmpty()) parts += gap }
        if (body.isNotEmpty()) parts += body
        if (laugh != null) { if (body.isNotEmpty()) parts += gap; parts += level(laugh, speech * LAUGH_LEVEL) }
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { p.copyInto(out, at); at += p.size }
        return out
    }

    /** The level of the loud part (samples above a tenth of the peak), so pauses do not pull it down. */
    fun rms(x: FloatArray): Float {
        if (x.isEmpty()) return 0f
        var peak = 0f
        for (v in x) peak = max(peak, abs(v))
        val floor = peak * 0.1f
        var sum = 0.0; var n = 0
        for (v in x) if (abs(v) >= floor) { sum += v * v; n++ }
        return if (n == 0) 0f else sqrt(sum / n).toFloat()
    }

    private const val GAP_SECONDS = 0.08f
    const val LAUGH_LEVEL = 0.8f
    const val SIGH_LEVEL = 0.6f
}
