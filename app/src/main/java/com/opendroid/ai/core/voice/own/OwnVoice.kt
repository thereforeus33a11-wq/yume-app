package com.opendroid.ai.core.voice.own

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Her own voice, on the phone: the voice trained from her voice actress's recordings,
 * run by sherpa-onnx, with Japanese read by Open JTalk. Her English is read the way the
 * voice learned it: as katakana by a voice that knows Japanese phonemes only (every voice
 * of hers so far), as English by a bilingual one ([BilingualVoice]). Nothing she says
 * leaves the phone. The voice reproduces sound from her words and never chooses any.
 *
 * The voice's files ship inside the APK (assets/own_voice, added by the build from a
 * private folder that is never committed) and are read from it where they are: the model
 * and its tokens by sherpa-onnx through the asset manager, her tables and breaths as
 * streams. Only Open JTalk's dictionary is unpacked, once per build of the voice, into the
 * app's own storage, because Open JTalk reads it from files.
 *
 * She breathes as she talks ([Breathing]): her actress's own breaths, where her lungs would
 * need them, from own_voice/breaths when the build carries it; without it she pauses
 * between sentences and adds no breath.
 *
 * One line at a time: [say] blocks until the line has been heard to its end, or [stop]
 * cut it off. [say] makes a track of its own for each line: it is for the app's fixed
 * lines in her voice. Her own words go through her one live track ([HerVoiceOut]), which
 * uses this same loaded voice ([withParts]).
 */
class OwnVoice(private val context: Context) : VoiceSource {

    private class Engine(val tts: OfflineTts, val jtalk: OpenJTalk, val reader: LineReader, val breathing: Breathing?, val sounds: Nonverbal.Sounds? = null)

    private val lock = Any()
    // Held by a line from the moment it reads the engine until its sound is released, so
    // the engine is never freed under a sentence that is still being made.
    private val inUse = Any()
    @Volatile private var engine: Engine? = null
    @Volatile private var unusable = false
    // A load that failed for a reason that can pass (full storage, a damaged unpack) is
    // tried again from this time on (SystemClock.elapsedRealtime).
    @Volatile private var retryAt = 0L
    @Volatile private var released = false
    private val stopFlag = AtomicBoolean(false)
    @Volatile private var track: AudioTrack? = null

    private val home: File get() = File(context.noBackupFilesDir, HOME)

    /** Whether this build carries her voice at all. */
    fun isBundled(): Boolean = isBundled(context)

    /** Unpacks and loads the voice if that has not happened yet. False if it cannot be used. */
    fun prepare(): Boolean {
        engine?.let { return true }
        if (unusable || released || SystemClock.elapsedRealtime() < retryAt) return false
        synchronized(lock) {
            engine?.let { return true }
            if (unusable || released || SystemClock.elapsedRealtime() < retryAt) return false
            return try {
                if (!isBundled()) { unusable = true; VoiceHealth.failed(VoiceHealth.NOT_IN_BUILD); return false }
                // Another voice of hers in this process (the ears probe makes its own) unpacks
                // into the same folder: one at a time.
                synchronized(UNPACK_LOCK) { unpackIfNeeded() }
                // Read out of the APK by the asset manager: the model is stored there uncompressed.
                val tts = OfflineTts(
                    assetManager = context.assets,
                    config = OfflineTtsConfig(
                        model = OfflineTtsModelConfig(
                            vits = OfflineTtsVitsModelConfig(
                                model = "$ASSETS/$VOICE/model.onnx",
                                tokens = "$ASSETS/$VOICE/tokens.txt",
                            ),
                            numThreads = THREADS,
                        )
                    )
                )
                val jtalk = OpenJTalk.open(File(home, DICTIONARY).path)
                    ?: run { tts.release(); error("Open JTalk could not read its dictionary") }
                val dict = runCatching { context.assets.open("$ASSETS/$CMUDICT").use(CmuDict::load) }.getOrDefault(emptyMap())
                val breaths = BreathBank.load({ name -> asset("${BreathBank.DIR}/$name") ?: throw FileNotFoundException(name) }, tts.sampleRate())
// More breaths of each kind, from the clips of the owner's friend (used some of the time, at her words' level).
                val withMore = breaths?.let { b ->
                    Nonverbal.loadBreaths({ name -> context.assets.open("${Nonverbal.ASSET_DIR}/breaths/$name").use { it.readBytes() } }, tts.sampleRate())
                        ?.let(b::withExtras) ?: b
                }
                if (breaths == null) Log.i(TAG, "No breaths of hers in this build: pauses only")
                // Her laugh and sigh, from the cut sounds in the build (null if absent: she says what she typed).
                val sounds = Nonverbal.load({ name -> context.assets.open("${Nonverbal.ASSET_DIR}/${Nonverbal.DIR}/$name").use { it.readBytes() } }, tts.sampleRate())
                engine = Engine(tts, jtalk, lineReader(jtalk, dict), withMore?.let { Breathing(it, tts.sampleRate()) }, sounds)
                VoiceHealth.sounded()
                true
            } catch (e: Throwable) {
                // A broken or missing voice must not take the app's speech with it: the
                // phone's own voice says her lines instead.
                Log.e(TAG, "Her own voice could not be loaded", e)
                VoiceHealth.failed(VoiceHealth.couldNotLoad(e.javaClass.simpleName))
                if (e is LinkageError) {
                    // No native voice for this phone in this build: that does not pass.
                    unusable = true
                } else {
                    // Full storage, a damaged or half-done unpack, a load that failed once:
                    // what was unpacked goes, so it neither keeps taking the space nor is
                    // read again as it is, and the voice is tried again after a while.
                    synchronized(UNPACK_LOCK) { runCatching { home.deleteRecursively() } }
                    retryAt = SystemClock.elapsedRealtime() + RETRY_AFTER_MILLIS
                }
                false
            }
        }
    }

    /**
     * Says [normalized] (text already through the speech normalizer's persona pass) in her
     * voice. True when it was heard to its end; false when [stop] cut it off, [cancelled]
     * was already true, or it failed on the way; null when her voice cannot say it at all
     * (not loaded, or text Open JTalk cannot read), so that another voice can.
     */
    fun say(normalized: String, speed: Float = 1.0f, cancelled: () -> Boolean = { false }): Boolean? {
        if (!prepare()) return null
        synchronized(inUse) { return sayWith(engine ?: return null, normalized, speed, cancelled) }
    }

    /** A line made in her voice into memory: its samples (-1..1) and their rate. */
    class Rendered(val samples: FloatArray, val sampleRate: Int)

    /**
     * Makes [normalized] in her voice into memory, without playing it and without her breaths:
     * for the ears probe, which sends her voice reading a number to a model that hears. Never
     * written anywhere (I6). Null where her voice cannot say it (not loaded, or text Open JTalk
     * cannot read) or it failed.
     */
    fun render(normalized: String, speed: Float = 1.0f): Rendered? {
        if (!prepare()) return null
        synchronized(inUse) {
            val e = engine ?: return null
            if (released) return null
            val codepoints = e.reader.read(normalized)?.toTypedArray() ?: return null
            if (codepoints.isEmpty()) return null
            return try {
                val made = e.tts.generateWithConfig("", GenerationConfig(speed = speed.coerceIn(0.5f, 2.0f), sid = 0, phonemeCodepoints = codepoints))
                Rendered(made.samples, made.sampleRate)
            } catch (t: Throwable) {
                Log.e(TAG, "Her own voice failed to make a line into memory", t)
                null
            }
        }
    }

    /** Her voice's parts, as loaded, for her live track ([HerVoiceOut]). Only inside [withParts]. */
    private inner class Parts(private val e: Engine) : VoiceParts {
        override val sampleRate: Int get() = e.tts.sampleRate()

        override val speakers: Int get() = e.tts.numSpeakers()

        override val breathing: Breathing? get() = e.breathing

        override val sounds: Nonverbal.Sounds? get() = e.sounds

        override fun read(normalized: String): List<IntArray>? = e.reader.read(normalized)

        override fun make(codepoints: IntArray, speed: Float, sid: Int): FloatArray =
            e.tts.generateWithConfig("", GenerationConfig(speed = speed.coerceIn(0.5f, 2.0f), sid = sid, phonemeCodepoints = arrayOf(codepoints))).samples

        // As one call, the way [say] makes a line, piece by piece.
        override fun makeEach(pieces: List<IntArray>, speed: Float, sid: Int, each: (Int, FloatArray) -> Boolean) {
            if (pieces.isEmpty()) return
            var index = 0
            var failure: Throwable? = null
            // Called by name from the native side as invoke(float[]) returning Integer; see sayWith.
            val feed = object : (FloatArray) -> Int {
                override fun invoke(samples: FloatArray): Int = try {
                    if (each(index++, samples)) 1 else 0
                } catch (t: Throwable) {
                    failure = t
                    0
                }
            }
            val config = GenerationConfig(speed = speed.coerceIn(0.5f, 2.0f), sid = sid, phonemeCodepoints = pieces.toTypedArray())
            e.tts.generateWithConfigAndCallback("", config, feed)
            failure?.let { throw it }
        }
    }

    /**
     * Runs [block] with her voice's parts, loading the voice first if need be. Null where her
     * voice cannot be used. Holds the voice for the whole block, as a line of [say] does, so
     * it is never freed under it and never makes two things at once.
     */
    override fun <T> withParts(block: (VoiceParts) -> T): T? {
        if (!prepare()) return null
        synchronized(inUse) {
            val e = engine ?: return null
            if (released) return null
            return block(Parts(e))
        }
    }

    private fun sayWith(e: Engine, normalized: String, speed: Float, cancelled: () -> Boolean): Boolean? {
        stopFlag.set(false)
        // A stop between the caller's last look and the line above was undone by it. The
        // caller ends its line before it stops the voice, so the line is seen ended here.
        if (released || cancelled()) return false
        val codepoints = e.reader.read(normalized)?.toTypedArray() ?: return null
        if (codepoints.isEmpty()) return true
        val breath = e.breathing?.line(IntArray(codepoints.size) { codepoints[it].size })

        val rate = e.tts.sampleRate()
        val minBuffer = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val audio = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .build())
            .setBufferSizeInBytes(maxOf(minBuffer, rate * 4 / 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = audio
        var written = 0L
        fun play(samples: FloatArray) {
            var off = 0
            while (off < samples.size && !stopFlag.get()) {
                val n = audio.write(samples, off, samples.size - off, AudioTrack.WRITE_BLOCKING)
                if (n <= 0) break
                off += n
            }
            written += off
        }
        try {
            audio.play()
            val pace = speed.coerceIn(0.5f, 2.0f)
            val config = GenerationConfig(speed = pace, sid = 0, phonemeCodepoints = codepoints)
            // A breath of silence first, so a waking speaker does not swallow her first sound.
            play(FloatArray((rate * LEAD_IN_SECONDS).toInt()))
            val pause = FloatArray((rate * SENTENCE_PAUSE_SECONDS / pace).toInt())
            var first = true
            var failure: Throwable? = null
            // Each sentence plays as soon as it is made, while the next is being made, with a
            // short pause between sentences, as a person leaves, or with her breath where her
            // lungs would take one ([Breathing]). The native side calls this
            // by name as invoke(float[]) returning Integer: a lambda compiled the usual way
            // (invokedynamic) has only the erased invoke(Object), so nothing would be called
            // and nothing heard. An object declares it. Nothing is thrown back into native code.
            val feed = object : (FloatArray) -> Int {
                override fun invoke(samples: FloatArray): Int = try {
                    if (stopFlag.get()) {
                        0
                    } else {
                        if (breath != null) {
                            val (before, voice) = breath.next(samples, pace)
                            when (before) {
                                Breathing.Before.Air -> Unit
                                is Breathing.Before.Pause -> play(FloatArray((rate * before.seconds).toInt()))
                                is Breathing.Before.Breath -> {
                                    play(before.samples)
                                    play(FloatArray((rate * before.holdSeconds).toInt()))
                                }
                            }
                            play(voice)
                        } else {
                            if (!first) play(pause)
                            first = false
                            play(samples)
                        }
                        if (stopFlag.get()) 0 else 1
                    }
                } catch (t: Throwable) {
                    failure = t
                    0
                }
            }
            e.tts.generateWithConfigAndCallback("", config, feed)
            failure?.let { throw it }
            val voiced = written
            // A streaming track starts only once its buffer is full, so a line shorter than
            // the buffer would never be heard. Silence behind her line fills the buffer and
            // pushes the last of it through; what is left of the silence is cut off below.
            if (!stopFlag.get()) play(FloatArray(audio.bufferCapacityInFrames))
            // Let her line play out. A device that stops reporting progress does not hold
            // the line for ever: the wait is bounded by what is still to be heard.
            val unheard = (voiced - audio.playbackHeadPosition.toLong()).coerceAtLeast(0L)
            val deadline = System.currentTimeMillis() + unheard * 1000 / rate + 2_000
            while (!stopFlag.get() && audio.playbackHeadPosition.toLong() < voiced &&
                System.currentTimeMillis() < deadline) Thread.sleep(20)
            return !stopFlag.get()
        } catch (t: Throwable) {
            Log.e(TAG, "Her own voice failed on a line", t)
            return false
        } finally {
            breath?.ended()
            track = null
            runCatching { if (stopFlag.get()) { audio.pause(); audio.flush() } ; audio.stop() }
            audio.release()
        }
    }

    /** Cuts off whatever she is saying now, mid-word. */
    fun stop() {
        stopFlag.set(true)
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    fun release() {
        released = true
        stop()
        // A line being made holds the engine until the sentence under way is done (the
        // stop makes it the last), so it is freed after that, off the caller's thread.
        thread(name = "OwnVoiceRelease") {
            synchronized(inUse) {
                synchronized(lock) {
                    engine?.let { it.tts.release(); it.jtalk.close() }
                    engine = null
                }
            }
        }
    }

    /**
     * How this voice reads her lines, as its own files say ([BilingualVoice.choose]): a
     * voice that learned her English as English reads it so; every other voice, hers up
     * to now among them, reads English as katakana exactly as before.
     */
    private fun lineReader(jtalk: OpenJTalk, dict: Map<String, List<String>>): LineReader {
        val labels: (String) -> List<String>? = { jtalk.labels(it) }
        val katakana = LineReaders.katakana(KanaText { dict[it] }, labels)
        val choice = BilingualVoice.choose(
            config = asset("$VOICE/config.json")?.decodeToString(),
            table = asset(ENGLISH_TABLE),
            tokens = asset("$VOICE/tokens.txt")?.decodeToString(),
        )
        return when (choice) {
            is BilingualVoice.Reading.Katakana -> {
                if (choice.broken) Log.w(TAG, "Her English stays katakana: ${choice.why}")
                katakana
            }
            is BilingualVoice.Reading.English -> {
                Log.i(TAG, "Her English as English (${choice.table.name} ${choice.table.version}, ${choice.table.sha256.take(12)})")
                val mixed = MixedPhonemes(choice.table, EnglishPhonemes(choice.table) { dict[it] })
                val reported = java.util.Collections.synchronizedSet(HashSet<Int>())
                LineReaders.english(
                    mixed, choice.tokens, labels, fallback = katakana,
                    onDropped = { cps ->
                        val fresh = cps.filter { reported.add(it) }
                        if (fresh.isNotEmpty()) Log.w(TAG, "No token for ${fresh.map { "U+%04X".format(it) }}: left out")
                    },
                    onError = { Log.e(TAG, "Her English could not be read as English; read as katakana", it) },
                )
            }
        }
    }

    /** The file [path] of her voice in the APK (under [ASSETS]), or null where this build has none. */
    private fun asset(path: String): ByteArray? = runCatching { context.assets.open("$ASSETS/$path").use { it.readBytes() } }.getOrNull()

    /**
     * Copies Open JTalk's dictionary out of the APK once per build of the voice (the stamp
     * says which). What builds before this one copied out besides it (the model, its
     * tables, the breaths), which is read from the APK now, is deleted: kept, it would be a
     * second copy of her voice taking the phone's storage.
     */
    private fun unpackIfNeeded() {
        val stamp = context.assets.open("$ASSETS/$STAMP").use { it.readBytes().decodeToString().trim() }
        val mine = File(home, STAMP)
        if (!mine.exists() || mine.readText().trim() != stamp) {
            home.deleteRecursively()
            copyAssetDir("$ASSETS/$DICTIONARY", File(home, DICTIONARY))
            mine.writeText(stamp)
        }
        home.listFiles().orEmpty().filter { it.name != DICTIONARY && it.name != STAMP }.forEach { it.deleteRecursively() }
    }

    private fun copyAssetDir(from: String, to: File) {
        val children = context.assets.list(from) ?: emptyArray()
        if (children.isEmpty()) {
            to.parentFile?.mkdirs()
            val tmp = File(to.path + ".part")
            context.assets.open(from).use { input ->
                FileOutputStream(tmp).use { out ->
                    input.copyTo(out, 1 shl 16)
                    // On the disk before it takes its name: a power cut must not leave a
                    // short file under the right name, with a stamp that says all is well.
                    out.fd.sync()
                }
            }
            check(tmp.renameTo(to)) { "could not place $to" }
            return
        }
        to.mkdirs()
        for (child in children) copyAssetDir("$from/$child", File(to, child))
    }

    companion object {
        private const val TAG = "OwnVoice"

        /** Held while her voice's folder is unpacked or cleared, by any voice of hers in the process. */
        private val UNPACK_LOCK = Any()

        /** Whether this build carries her voice at all: its stamp is in the APK. */
        fun isBundled(context: Context): Boolean =
            runCatching { context.assets.list(ASSETS)?.contains(STAMP) == true }.getOrDefault(false)

        const val ASSETS = "own_voice"
        const val HOME = "own_voice"
        const val STAMP = "VERSION"
        /** The folder of the model and its tokens and config, under [ASSETS]. */
        const val VOICE = "voice"
        const val DICTIONARY = "open_jtalk_dic_utf_8-1.11"
        const val CMUDICT = "cmudict.dict"
        /** How her English is read (make_own_voice.sh ships it beside every voice). */
        const val ENGLISH_TABLE = "en_ipa_table.json"
        private const val THREADS = 2
        /** Silence before her first sound, in seconds. */
        const val LEAD_IN_SECONDS = 0.06f
        /** Pause between two sentences of one line, in seconds at normal speed. */
        const val SENTENCE_PAUSE_SECONDS = 0.22f
        /** How long a load that failed for a passing reason waits before it is tried again. */
        const val RETRY_AFTER_MILLIS = 10 * 60_000L
    }
}

/** The CMU Pronouncing Dictionary: word to its first ARPAbet pronunciation. */
object CmuDict {
    /** The dictionary read from [input] (the file in the APK); the caller closes it. */
    fun load(input: InputStream): Map<String, List<String>> {
        val map = HashMap<String, List<String>>(140_000)
        input.bufferedReader(Charsets.UTF_8).lineSequence().forEach { line ->
            parseLine(line)?.let { (w, p) -> map.putIfAbsent(w, p) }
        }
        return map
    }

    /** "word PH PH" to (word, phones); variants ("word(2)") and comments are skipped. */
    fun parseLine(line: String): Pair<String, List<String>>? {
        val body = line.substringBefore('#').trim()
        if (body.isEmpty()) return null
        val parts = body.split(' ').filter { it.isNotEmpty() }
        if (parts.size < 2 || '(' in parts[0]) return null
        return parts[0] to parts.drop(1)
    }
}
