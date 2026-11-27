package com.opendroid.ai.core.life.inner

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A low-rate sense of the sound around her (1.0.21), made on the phone from the same microphone stream her ears already
 * have (only while her open mic is on and he has agreed to this sense), once a second: how loud it is, whether a voice
 * is in it, whether it is music, whether it is quiet, and, when it is his voice, how keyed up he sounds from pitch and energy
 * against how he usually sounds (prosody as the carrier of arousal; Scherer 2003, Banse and Scherer 1996).
 *
 * It keeps no audio: each frame is reduced to a few numbers and let go. Words come only through the transcription
 * her ears already do. The classes are coarse by design (a heuristic on loudness, periodicity and steadiness), meant to
 * tell a room from a voice from a song, not to name sounds.
 */
class AudioScene(private val sampleRate: Int = 16_000, private val windowMillis: Long = WINDOW_MILLIS) {

    enum class Kind(val plain: String) { SILENCE("silence"), QUIET("quiet"), VOICE("a voice"), MUSIC("music"), NOISE("noise") }

    data class Scene(
        val atMillis: Long,
        val kind: Kind,
        val loudnessDb: Double,
        /** Rise above the ambient level, in dB, when it began (0 when it did not). */
        val onsetDb: Double,
        val pitchHz: Double,
        val hisVoice: Boolean,
        /** His vocal arousal / tension, 0..1, or 0 where it is not his voice. */
        val tension: Double
    )

    private val sub = FloatArray(SUB)
    private var subFill = 0
    private var samples = 0
    private var voiced = 0
    private var subframes = 0
    private var sumSq = 0.0
    private val pitches = ArrayList<Double>()
    private var periodicitySum = 0.0
    private var windowStart = -1L
    private var vadHits = 0
    private var vadFrames = 0
    private var hisHits = 0

    /** How loud it has been lately, dB: the ambient she has got used to. */
    var ambientDb = -60.0
        private set
    private var musicRun = 0

    // How he usually sounds: pitch and energy, learned only from his voice.
    private var usualPitch = 0.0
    private var usualDb = 0.0
    private var usualSpread = 0.0
    private var learned = 0

    /** Feeds [n] samples of [chunk] (-1..1) heard at [atMillis]; returns the scene when a window of sound is complete. */
    fun feed(chunk: FloatArray, n: Int, atMillis: Long, vadSpeech: Boolean, hisVoice: Boolean): Scene? {
        if (windowStart < 0) windowStart = atMillis
        // Frames come in whatever size the microphone gives; they are gathered into subframes of SUB samples (about 64 ms).
        var i = 0
        while (i < n) {
            val take = min(SUB - subFill, n - i)
            System.arraycopy(chunk, i, sub, subFill, take)
            subFill += take
            i += take
            if (subFill == SUB) { analyseSub(sub, 0); subFill = 0 }
        }
        for (k in 0 until n) sumSq += chunk[k].toDouble() * chunk[k]
        samples += n
        vadFrames++
        if (vadSpeech) vadHits++
        if (hisVoice) hisHits++
        if (atMillis - windowStart < windowMillis) return null
        val scene = closeWindow(atMillis)
        reset(atMillis)
        return scene
    }

    private fun reset(at: Long) {
        samples = 0; voiced = 0; subframes = 0; sumSq = 0.0; pitches.clear(); periodicitySum = 0.0
        vadHits = 0; vadFrames = 0; hisHits = 0; windowStart = at
    }

    private fun analyseSub(c: FloatArray, from: Int) {
        subframes++
        var e = 0.0
        for (k in 0 until SUB) e += c[from + k].toDouble() * c[from + k]
        val rms = sqrt(e / SUB)
        if (db(rms) < SILENCE_DB + 8) return
        // Normalised autocorrelation over the lags of a human voice (60..400 Hz).
        val minLag = sampleRate / 400
        val maxLag = min(sampleRate / 60, SUB / 2)
        var best = 0.0
        var zero = 0.0
        for (k in 0 until SUB - maxLag) zero += c[from + k].toDouble() * c[from + k]
        if (zero <= 1e-9) return
        val r = DoubleArray(maxLag + 1)
        for (lag in minLag..maxLag) {
            var s = 0.0
            var m = 0.0
            for (k in 0 until SUB - maxLag) { s += c[from + k].toDouble() * c[from + k + lag]; m += c[from + k + lag].toDouble() * c[from + k + lag] }
            r[lag] = s / sqrt(zero * max(m, 1e-9))
            if (r[lag] > best) best = r[lag]
        }
        // The shortest period that is nearly as good as the best: a multiple of the period is not its pitch.
        var bestLag = 0
        for (lag in minLag..maxLag) if (r[lag] >= 0.93 * best && best > 0) { bestLag = lag; break }
        periodicitySum += best
        if (best >= VOICED_R && bestLag > 0) { voiced++; pitches += sampleRate.toDouble() / bestLag }
    }

    private fun closeWindow(at: Long): Scene {
        val rms = if (samples > 0) sqrt(sumSq / samples) else 0.0
        val loud = db(rms)
        val voicedShare = if (subframes > 0) voiced.toDouble() / subframes else 0.0
        val meanPeriod = if (subframes > 0) periodicitySum / subframes else 0.0
        val vadShare = if (vadFrames > 0) vadHits.toDouble() / vadFrames else 0.0
        val his = hisHits > vadFrames / 2 && vadShare > 0.3
        val pitch = if (pitches.isEmpty()) 0.0 else pitches.sorted()[pitches.size / 2]
        val spread = if (pitches.size < 2) 0.0 else sqrt(pitches.sumOf { (it - pitch) * (it - pitch) } / pitches.size)
        val onset = max(0.0, loud - ambientDb)
        val kind = when {
            loud < SILENCE_DB -> Kind.SILENCE
            vadShare >= 0.3 || (voicedShare >= 0.4 && meanPeriod < 0.8 && pitch in 70.0..350.0 && vadFrames > 0 && vadShare > 0.15) -> Kind.VOICE
            loud >= QUIET_DB && meanPeriod >= MUSIC_PERIOD && voicedShare >= 0.5 && vadShare < 0.15 -> Kind.MUSIC
            loud < QUIET_DB -> Kind.QUIET
            else -> Kind.NOISE
        }
        musicRun = if (kind == Kind.MUSIC) musicRun + 1 else 0
        var tension = 0.0
        if (kind == Kind.VOICE && his) {
            tension = tensionOf(pitch, loud, spread)
            if (learned < LEARN_CAP) {
                // He is learned only from his own voice.
                usualPitch = if (learned == 0) pitch else usualPitch + (pitch - usualPitch) / (learned + 1)
                usualDb = if (learned == 0) loud else usualDb + (loud - usualDb) / (learned + 1)
                usualSpread = if (learned == 0) spread else usualSpread + (spread - usualSpread) / (learned + 1)
                learned++
            }
        }
        // The ambient follows what has been going on slowly: quick to fall, slow to rise, so a sudden loud thing is an onset.
        ambientDb = if (loud < ambientDb) ambientDb + 0.5 * (loud - ambientDb) else ambientDb + 0.1 * (loud - ambientDb)
        return Scene(at, kind, loud, if (onset >= 6) onset else 0.0, pitch, his && kind == Kind.VOICE, tension)
    }

    /**
     * How keyed up a voice sounds, 0..1, against how he usually sounds: higher pitch, louder and more variable pitch than
     * his usual are tension. With little learned of him, only the absolute loudness and the pitch spread count, and less.
     */
    fun tensionOf(pitch: Double, loudDb: Double, spread: Double): Double {
        if (pitch <= 0) return 0.0
        val confidence = min(1.0, learned / 10.0)
        val zPitch = if (learned > 0 && usualPitch > 0) ((pitch - usualPitch) / (0.2 * usualPitch)).coerceIn(-2.0, 3.0) else 0.0
        val zLoud = if (learned > 0) ((loudDb - usualDb) / 8.0).coerceIn(-2.0, 3.0) else 0.0
        val zSpread = ((spread - max(usualSpread, 10.0)) / 25.0).coerceIn(-1.0, 3.0)
        val raw = 0.35 * max(0.0, zPitch) + 0.4 * max(0.0, zLoud) + 0.25 * max(0.0, zSpread)
        return (raw * (0.4 + 0.6 * confidence)).coerceIn(0.0, 1.0)
    }

    val learnedFrames: Int get() = learned

    /** A scene as a percept for the gate. [words] is what her ears wrote down of it, if anything (their path, not this one's). */
    fun percept(s: Scene, words: String = ""): Attention.Percept {
        val key = "hear:${s.kind.name.lowercase()}" + if (s.hisVoice) ":his" else ""
        val sal = when (s.kind) {
            Kind.SILENCE -> 0.05
            Kind.QUIET -> 0.1
            else -> min(1.0, 0.15 + s.onsetDb / 30.0 + (if (s.kind == Kind.VOICE) 0.25 else 0.0))
        }
        return Attention.Percept(Attention.Sense.HEARING, key, sal, words, hisVoice = s.hisVoice, valence = -0.5 * s.tension, arousal = s.tension)
    }

    private fun db(rms: Double): Double = if (rms <= 1e-6) -120.0 else 20 * log10(rms)

    companion object {
        const val WINDOW_MILLIS = 1_000L
        const val SUB = 1024
        const val SILENCE_DB = -55.0
        const val QUIET_DB = -42.0
        const val VOICED_R = 0.45
        const val MUSIC_PERIOD = 0.55
        const val LEARN_CAP = 600

        /** The windows of sound she can still recall, newest last. */
        const val MEMORY = 8
    }
}

/** A short rolling memory of what she heard (the same idea as the vision memory): a few moments, oldest dropped. */
class AuditoryMemory(private val size: Int = AudioScene.MEMORY) {
    data class Moment(val atMillis: Long, val text: String)
    private val moments = ArrayDeque<Moment>()
    private var last: String? = null

    /** Keeps [text] unless it is the same as the last (a steady sound is one moment, not many). */
    @Synchronized fun note(atMillis: Long, text: String) {
        if (text == last) return
        last = text
        moments.addLast(Moment(atMillis, text))
        while (moments.size > size) moments.removeFirst()
    }

    @Synchronized fun recent(): List<Moment> = moments.toList()
}
