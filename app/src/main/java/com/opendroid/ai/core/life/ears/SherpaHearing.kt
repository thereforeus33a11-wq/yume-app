package com.opendroid.ai.core.life.ears

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.voice.VoiceOut
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her ears on sherpa-onnx (OWN_LIFE_PLAN phase 3, PRESENCE_PLAN §2, CONTINUOUS_PLAN Phase 1):
 * the microphone read at 16 kHz, Silero VAD on every frame, his voiceprint on each second of
 * his speech, and the recogniser on his speech ([SherpaPipeline]), with how it sounded
 * ([HowItSounded]) measured against his usual ([SoundUsual]). Beside the VAD a [SoundGate]
 * catches the sounds that are not speech (a laugh, a cough), for the recogniser to name. The
 * models are loaded when the ears open and let go of when they close.
 *
 * His speech is never cut into messages: it is one stretch ([HisStretch]) from the moment the
 * VAD hears him until his next pause of about a second. With her mind live
 * ([HearingEngine.Listener.continuous]) every 2 s of it is a chunk, and the trailing 6-10 s is
 * read again at each one; the stretch is read whole once, settled, at his pause ([Redecode]).
 * Without her mind only the settled stretch is handed on. Nothing of his is let go of for
 * coming faster than the phone can write it down: the readings wait ([DecodeQueue]).
 *
 * Where her voice comes out decides the rules ([HearingMode], watched with an
 * [AudioDeviceCallback]):
 *  - on the loudspeaker the microphone is read from the voice-communication source with
 *    Android's echo canceller and noise suppressor where the phone has them (else the
 *    voice-recognition source); what falls while she speaks, or just after, is cut away, and
 *    a transcript that reads like a line she just said is dropped ([VoiceOut], [HearingRules]).
 *    Where the echo canceller is on, his voice coming in over hers for
 *    [HearingRules.BARGE_IN_MILLIS] counts as over hers ([HearingEngine.Listener.overHer]);
 *    with his voice enrolled, only his voice does;
 *  - on earbuds her voice is in his ears: no tail is cut, there is no 600 ms rule, and his
 *    voice over hers counts as soon as his voiceprint's first look accepts it, 0.5 s in
 *    ([HisVoiceNow.earlyMillis]); the microphone is read from
 *    the voice-recognition source (or the unprocessed one), or, when he chose it, from the
 *    earbuds' own microphone over the call-style link ([earbudMic]).
 * Whether his voice is coming in now goes to whoever listens ([HearingEngine.Listener.hisSpeech]).
 *
 * Nothing it hears is written anywhere (I6): samples stay in memory and are zeroed once
 * done with, and what was heard goes only to the listener. The one thing kept is how he
 * usually sounds (a few numbers: level, pitch, pace), sealed with his voiceprint.
 *
 * The engine does not decide when the ears may be open (her own life and the open-mic
 * setting on, awake, the service holding the microphone type, the battery): whoever opens
 * it does.
 */
@Singleton
class SherpaHearing @Inject constructor(
    @ApplicationContext private val context: Context,
    private val models: EarsModelStore,
    private val prints: VoicePrintStore,
) : HearingEngine {

    /** Which recogniser to load the next time the ears open (`personaEarsModel`). */
    @Volatile var recognizer: EarsModels.Recognizer = EarsModels.Recognizer.SENSE_VOICE

    /**
     * Whether another voice than his is written down (`personaEarsOthersMayTalk`). With no
     * voice of his enrolled, every voice is, since nobody's can be told apart.
     */
    @Volatile var othersMayTalk: () -> Boolean = { false }

    /**
     * Whether his speech itself is kept with what is heard ([Heard.clip], and with her mind live
     * [HeardPiece.clip]), for a model of hers that hears (`personaChatHearsAudio`). Off: only
     * the words and how they sounded.
     */
    @Volatile var keepClips: Boolean = false

    /**
     * Whether, with Bluetooth earbuds in, he is heard through the earbuds' own microphone over
     * the call-style link (`personaEarsEarbudMic`), which puts her voice at call quality.
     * Off: the phone's own microphone hears him. A change takes effect at once.
     */
    var earbudMic: Boolean
        get() = wantEarbudMic
        set(value) {
            if (wantEarbudMic == value) return
            wantEarbudMic = value
            session?.reroute = true
        }

    @Volatile private var wantEarbudMic = false

    /** Whether the phone cancels its own echo on the microphone now: known once the ears are open. */
    @Volatile var echoCancelled: Boolean = false
        private set

    /** The rules the ears go by now ([HearingMode]); null while they are closed. */
    @Volatile var mode: HearingMode? = null
        private set

    private val lock = Any()
    @Volatile private var session: Session? = null

    override val isOpen: Boolean get() = session?.let { !it.closing } ?: false

    override fun open(listener: HearingEngine.Listener): HearingEngine.Closed? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return HearingEngine.Closed.NO_PERMISSION
        }
        val choice = recognizer
        if (!models.ready(choice)) return HearingEngine.Closed.NO_MODELS
        synchronized(lock) {
            // Already open: the newest listener is the one told from now on.
            session?.takeIf { !it.closing }?.let {
                it.listener = listener
                return null
            }
            val previous = session
            val s = Session(listener, choice, previous)
            session = s
            s.start()
        }
        return null
    }

    override fun pause() {
        session?.setPaused(true)
    }

    override fun resume() {
        session?.setPaused(false)
    }

    override fun close() {
        synchronized(lock) { session?.close() }
    }

    /** His voiceprint was saved or forgotten: an open session reads it again. */
    fun printChanged() {
        session?.reloadPrint = true
    }

    /**
     * Listens for one take of his enrolment, up to [maxMillis]: the speech heard until he
     * has read for [VoiceEnrolment.MIN_TAKE_MILLIS] and then paused for [TAKE_END_PAUSE_MILLIS].
     * While a take is under way the ears hand nothing else on. Opens the microphone for it
     * if the ears are closed, and closes it again after. Null when the microphone or the
     * models cannot be had. Nothing of the take is kept but what comes back.
     */
    suspend fun takeForEnrolment(maxMillis: Long = 15_000): SherpaPipeline.EnrolSample? {
        val quiet = object : HearingEngine.Listener {
            override fun heard(heard: Heard) = Unit
        }
        val opened = if (isOpen) false else {
            if (open(quiet) != null) return null
            true
        }
        try {
            val s = session ?: return null
            val take = Take()
            s.take = take
            val speech = withTimeoutOrNull(maxMillis) { take.done.await() } ?: s.endTake()
            s.take = null
            if (speech == null || speech.isEmpty()) return null
            return withContext(Dispatchers.IO) { s.enrol(speech) }
        } finally {
            session?.take = null
            // Closed again only if nobody opened the ears for her in the meantime.
            if (opened && session?.listener === quiet) close()
        }
    }

    /** His voiceprint's [voice] for the speech of run [run] until [until]. */
    private class RunVerdict(val run: Long, val until: Long, val voice: Voice)

    /** One take being collected by the capture thread. */
    private class Take {
        val parts = ArrayList<FloatArray>()
        var speechMillis = 0L
        var lastEnd = 0L
        val done = CompletableDeferred<FloatArray>()

        fun joined(): FloatArray {
            val out = FloatArray(parts.sumOf { it.size })
            var at = 0
            for (p in parts) {
                p.copyInto(out, at)
                at += p.size
                p.fill(0f)
            }
            parts.clear()
            return out
        }
    }

    /** One opening of the ears: the capture thread, the thread that writes words, the print thread, and the models. */
    private inner class Session(
        @Volatile var listener: HearingEngine.Listener,
        private val choice: EarsModels.Recognizer,
        private val previous: Session?,
    ) {
        @Volatile var closing = false
        @Volatile private var paused = false
        @Volatile var reloadPrint = true
        @Volatile var take: Take? = null
        // Where her voice comes out changed, or the earbuds' microphone was asked for or let go:
        // the microphone is opened anew for it.
        @Volatile var reroute = false
        @Volatile private var print: VoicePrint? = null
        // How he usually sounds, learned on as the ears hear him; the words thread's.
        @Volatile private var usual: SoundUsual? = null
        @Volatile private var usualKept = 0
        @Volatile private var pipeline: SherpaPipeline? = null
        private val gate = SoundGate()
        @Volatile private var silenced = false
        private val words: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "HerEars-words") }
        private val printThread: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "HerEars-print") }
        private val readings = DecodeQueue()
        // Up to where his voice was read for sound in the stretch being read; the words thread's.
        private val soundCursor = SoundCursor()
        private val stretch = HisStretch()
        private val pendingSounds = AtomicInteger()
        private val barge = HearingRules.BargeIn()
        private val main = Handler(Looper.getMainLooper())
        private var record: AudioRecord? = null
        private val effects = ArrayList<android.media.audiofx.AudioEffect>()
        private var linkedEarbudMic = false
        private val thread = Thread({ run() }, "HerEars-capture")

        // His speech now (capture thread): the run of the VAD's speech it is in, and his
        // voiceprint's verdict on the newest of it (set by the print thread, or by a barge-in's look).
        private val speechRun = SpeechRun()
        private val runVerdict = AtomicReference<RunVerdict?>(null)
        // The line of hers his voice was found over, by its start ([VoiceOut.playingSince]).
        private var overHerFor: Long? = null
        // The rules last asked for, which [mode] may fall short of (the earbuds' link would not come up).
        @Volatile private var asked: HearingMode? = null
        private var hisNow = false

        fun start() = thread.start()

        fun close() {
            closing = true
        }

        fun setPaused(p: Boolean) {
            paused = p
        }

        fun endTake(): FloatArray? {
            val t = take ?: return null
            return synchronized(t) { if (t.parts.isEmpty()) null else t.joined() }
        }

        fun enrol(speech: FloatArray): SherpaPipeline.EnrolSample? {
            val p = pipeline ?: return null
            return try {
                words.submit<SherpaPipeline.EnrolSample> { p.enrolTake(speech) }.get(30, TimeUnit.SECONDS)
            } catch (e: Exception) {
                // The ears closed under the take, or it took too long: no take.
                speech.fill(0f)
                null
            }
        }

        private fun run() {
            previous?.thread?.join()
            val am = context.getSystemService(AudioManager::class.java)
            var callback: AudioManager.AudioRecordingCallback? = null
            var devices: AudioDeviceCallback? = null
            try {
                val p = try {
                    SherpaPipeline.load(models.root, choice)
                } catch (t: Throwable) {
                    Log.e(TAG, "Her ears could not load their models: ${t.javaClass.simpleName}")
                    fail(HearingEngine.Closed.LOAD_FAILED)
                    return
                }
                pipeline = p
                if (closing) return
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                devices = watchOutputs(am)
                var rec = openRecord(am, modeNow(am)) ?: run {
                    fail(HearingEngine.Closed.MIC_UNAVAILABLE)
                    return
                }
                callback = watchSilencing(am, rec)
                val shorts = ShortArray(SherpaPipeline.WINDOW)
                val frame = FloatArray(SherpaPipeline.WINDOW)
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    fail(HearingEngine.Closed.MIC_UNAVAILABLE)
                    return
                }
                while (!closing) {
                    if (paused) {
                        rec.stop()
                        forget(p)
                        // Push-to-talk or an approval listen has the microphone; it is a few seconds.
                        while (paused && !closing) Thread.sleep(PAUSED_POLL_MILLIS)
                        if (closing) break
                        rec.startRecording()
                        continue
                    }
                    if (reroute) {
                        reroute = false
                        val next = modeNow(am)
                        if (next != asked) {
                            // What he said so far is read whole before the microphone changes.
                            for (e in stretch.end()) offer(p, e)
                            callback?.let { cb -> runCatching { am?.unregisterAudioRecordingCallback(cb) } }
                            closeRecord(am)
                            forget(p)
                            rec = openRecord(am, next) ?: run {
                                fail(HearingEngine.Closed.MIC_UNAVAILABLE)
                                return
                            }
                            callback = watchSilencing(am, rec)
                            rec.startRecording()
                            continue
                        }
                    }
                    if (reloadPrint) {
                        reloadPrint = false
                        val read = kotlinx.coroutines.runBlocking { prints.get() }
                        print = read
                        usual = read?.let { it.usual?.copy() ?: SoundUsual() }
                        usualKept = usual?.learned ?: 0
                    }
                    val n = rec.read(shorts, 0, shorts.size)
                    if (n < 0) {
                        Log.w(TAG, "The microphone stopped giving sound ($n)")
                        fail(HearingEngine.Closed.MIC_UNAVAILABLE)
                        return
                    }
                    if (n == 0) continue
                    val now = HearingRules.now()
                    if (silenced) {
                        // A call or another app holds the microphone: what comes is silence, and
                        // nothing of it is listened to.
                        forget(p)
                        continue
                    }
                    val chunk = if (n == frame.size) frame else FloatArray(n)
                    for (i in 0 until n) chunk[i] = shorts[i] / 32768f
                    val segments = p.feed(chunk, now)
                    val speech = p.speechNow()
                    val clip = gate.feed(chunk, now, speech)
                    val t = take
                    if (t != null) {
                        // His enrolment takes every segment of the VAD's: nothing else is listened to meanwhile.
                        for (s in segments) collect(t, s)
                        stretch.release()
                    } else {
                        // The VAD's own segments are not his speech's pieces: the stretch is ([HisStretch]).
                        for (s in segments) s.samples.fill(0f)
                        for (e in stretch.feed(chunk, now, speech)) offer(p, e)
                        judgeDue(p)
                    }
                    // Her low-rate sense of the room (only with his agreement for it): reduced to numbers here, the samples kept nowhere.
                    com.opendroid.ai.core.life.inner.InnerLife.current?.hear(chunk, n, speech, hisNow, now)
                    chunk.fill(0f)
                    shorts.fill(0)
                    voiceNow(p, now, speech)
                    clip?.let { handleSound(p, it) }
                    t?.let { checkTake(it, p, now) }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Her ears stopped: ${t.javaClass.simpleName}")
                fail(HearingEngine.Closed.MIC_UNAVAILABLE)
            } finally {
                devices?.let { d -> runCatching { am?.unregisterAudioDeviceCallback(d) } }
                main.removeCallbacksAndMessages(null)
                callback?.let { runCatching { am?.unregisterAudioRecordingCallback(it) } }
                closeRecord(am)
                stretch.release()
                readings.clear()
                // Not shutdownNow(): each second of his voice still waiting to be judged runs, sees
                // the ears closing, and zeroes its copy of his voice (I6).
                printThread.shutdown()
                words.shutdown()
                // The models are let go of only once nothing is using them: freed under a
                // reading still being written down, the native side would crash.
                val drained = runCatching {
                    words.awaitTermination(60, TimeUnit.SECONDS) && printThread.awaitTermination(10, TimeUnit.SECONDS)
                }.getOrDefault(false)
                if (drained) {
                    pipeline?.let { keepUsual(it.speakerModelId, force = true) }
                    pipeline?.release()
                } else {
                    Log.w(TAG, "Her ears' models were left loaded: a reading never finished")
                }
                pipeline = null
                print = null
                usual = null
                gate.reset()
                take?.done?.complete(FloatArray(0))
                echoCancelled = false
                mode = null
                if (hisNow) {
                    hisNow = false
                    runCatching { listener.hisSpeech(false) }
                }
                synchronized(lock) { if (session === this) session = null }
            }
        }

        // What the ears held of the moment is let go of: paused, silenced, or the microphone changed.
        private fun forget(p: SherpaPipeline) {
            p.reset()
            gate.reset()
            barge.reset()
            stretch.release()
            speechRun.reset()
            overHerFor = null
            if (hisNow) {
                hisNow = false
                if (!closing) listener.hisSpeech(false)
            }
        }

        /** The rules for where her voice comes out now. */
        private fun modeNow(am: AudioManager?): HearingMode {
            if (am == null) return HearingMode.LOUDSPEAKER
            return try {
                val connected = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
                val routed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    runCatching { am.getAudioDevicesForAttributes(HER_VOICE).map { it.type } }.getOrNull()
                } else {
                    null
                }
                val links = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.availableCommunicationDevices.map { it.type } else emptyList()
                HearingMode.of(HearingMode.outputOf(routed, connected), connected, wantEarbudMic, links)
            } catch (e: Exception) {
                HearingMode.LOUDSPEAKER
            }
        }

        /**
         * Watches where her voice comes out: earbuds in or out, and every few seconds in case
         * the output was switched without a device coming or going. A change reopens the microphone.
         */
        private fun watchOutputs(am: AudioManager?): AudioDeviceCallback? {
            if (am == null) return null
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = look()
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = look()

                fun look() {
                    if (!closing && modeNow(am) != asked) reroute = true
                }
            }
            am.registerAudioDeviceCallback(cb, main)
            val every = object : Runnable {
                override fun run() {
                    if (closing) return
                    cb.look()
                    main.postDelayed(this, OUTPUT_LOOK_MILLIS)
                }
            }
            main.postDelayed(every, OUTPUT_LOOK_MILLIS)
            return cb
        }

        @SuppressLint("MissingPermission")
        private fun openRecord(am: AudioManager?, wanted: HearingMode): AudioRecord? {
            val minBuffer = AudioRecord.getMinBufferSize(SherpaPipeline.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) return null
            // Two seconds of room, so a slow word does not lose sound while the next frame waits.
            val size = maxOf(minBuffer, SherpaPipeline.SAMPLE_RATE * 2 * 2)
            asked = wanted
            // The earbuds' own microphone needs their call-style link up first; without it, the phone's microphone.
            val m = if (wanted.earbudMic && !linkEarbudMic(am)) wanted.copy(earbudMic = false) else wanted
            val unprocessed = am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            echoCancelled = false
            for (source in m.sources(unprocessed)) {
                val rec = try {
                    AudioRecord(source, SherpaPipeline.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
                } catch (e: Exception) {
                    null
                } ?: continue
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    continue
                }
                if (m.cancelsEcho(source)) {
                    if (AcousticEchoCanceler.isAvailable()) {
                        AcousticEchoCanceler.create(rec.audioSessionId)?.let { aec ->
                            runCatching { aec.enabled = true }
                            effects += aec
                            echoCancelled = aec.enabled
                        }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        NoiseSuppressor.create(rec.audioSessionId)?.let { ns ->
                            runCatching { ns.enabled = true }
                            effects += ns
                        }
                    }
                }
                if (m.earbudMic) earbudInput(am)?.let { runCatching { rec.setPreferredDevice(it) } }
                record = rec
                mode = m
                Log.i(TAG, "Her ears: source=$source output=${m.output.name} earbud mic=${m.earbudMic} echo cancelled=$echoCancelled")
                if (!closing) listener.mode(m)
                return rec
            }
            unlinkEarbudMic(am)
            return null
        }

        private fun closeRecord(am: AudioManager?) {
            record?.let { r ->
                runCatching { r.stop() }
                r.release()
            }
            record = null
            effects.forEach { runCatching { it.release() } }
            effects.clear()
            echoCancelled = false
            unlinkEarbudMic(am)
        }

        /** Brings up the call-style link to the earbuds (Android 12 and up). True when it is up. */
        private fun linkEarbudMic(am: AudioManager?): Boolean {
            if (am == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
            return try {
                val link = am.availableCommunicationDevices.firstOrNull { it.type in HearingMode.CALL_LINK_TYPES } ?: return false
                am.setCommunicationDevice(link).also { linkedEarbudMic = it }
            } catch (e: Exception) {
                Log.w(TAG, "The earbuds' microphone could not be linked: ${e.javaClass.simpleName}")
                false
            }
        }

        private fun unlinkEarbudMic(am: AudioManager?) {
            if (!linkedEarbudMic) return
            linkedEarbudMic = false
            if (am != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { am.clearCommunicationDevice() }
        }

        /** The earbuds' microphone among the phone's inputs, for the recording to prefer. */
        private fun earbudInput(am: AudioManager?): AudioDeviceInfo? =
            am?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull { it.type in HearingMode.CALL_LINK_TYPES }

        /** Android silences this app's recording while a call or a privileged app holds the microphone (API 29+). */
        private fun watchSilencing(am: AudioManager?, rec: AudioRecord): AudioManager.AudioRecordingCallback? {
            if (am == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    val mine = configs.firstOrNull { it.clientAudioSessionId == rec.audioSessionId } ?: return
                    val now = mine.isClientSilenced
                    if (now != silenced) {
                        silenced = now
                        if (!closing) listener.silenced(now)
                    }
                }
            }
            am.registerAudioRecordingCallback(cb, main)
            return cb
        }

        /**
         * His speech now, every frame: his voiceprint's first look at a new run of speech (0.5 s
         * into it on earbuds, 0.8 s on the loudspeaker: [HisVoiceNow.earlyMillis]), his voice over
         * hers by the rule for where her voice comes out, and [HisVoiceNow] told to whoever
         * listens when it changes.
         */
        private fun voiceNow(p: SherpaPipeline, now: Long, speech: Boolean) {
            val current = print?.takeIf { it.modelId == p.speakerModelId }
            val m = mode ?: HearingMode.LOUDSPEAKER
            val early = HisVoiceNow.earlyMillis(m)
            if (speechRun.step(now, speech, early) && current != null) {
                // His voiceprint's first look at this run of speech: all of it so far.
                val samples = p.recent(early)
                val of = speechRun.id
                judge(p, current, samples) { v -> keepVerdict(of, now, v) }
            }
            val verdict = runVerdict.get()?.takeIf { it.run == speechRun.id }?.voice
            val playingSince = VoiceOut.playingSince()
            if (m.herVoiceInTheRoom) bargeIn(p, now) else overHerOnEarbuds(now, speech, playingSince, current != null, verdict)
            val overHer = speech && playingSince != null && overHerFor == playingSince
            val herInRoom = m.herVoiceInTheRoom && PiecePlan.herVoice(VoiceOut.since(now - m.tailMillis), m, now).any { now in it }
            val his = HisVoiceNow.of(speech, playingSince != null, herInRoom, current != null, verdict, overHer)
            if (his != hisNow) {
                hisNow = his
                if (!closing) listener.hisSpeech(his)
            }
        }

        private fun bargeIn(p: SherpaPipeline, now: Long) {
            val playingSince = VoiceOut.playingSince()
            val from = barge.step(now, playingSince, p.speechNow(), echoCancelled) ?: return
            if (playingSince == null) return
            if (p.overHerVoice(print, now - from)) {
                barge.confirmed(playingSince)
                overHerFor = playingSince
                // Its look was his voiceprint's on the newest of this run: his speech now, until a newer one says otherwise.
                keepVerdict(speechRun.id, now, Voice.HIM)
                VoiceOut.cutByHim(from - HearingRules.ONSET_MILLIS)
                if (!closing) listener.overHer()
            } else {
                barge.vetoed(now)
            }
        }

        /**
         * On earbuds his voice over hers counts as soon as his voiceprint's first look accepts it,
         * 0.5 s into it: no 600 ms rule. The first whole second of it then confirms or withdraws
         * that look ([judgeDue]), and his speech now with it ([HisVoiceNow]).
         */
        private fun overHerOnEarbuds(now: Long, speech: Boolean, playingSince: Long?, enrolled: Boolean, verdict: Voice?) {
            if (!speech || playingSince == null || !enrolled || verdict != Voice.HIM || overHerFor == playingSince) return
            overHerFor = playingSince
            VoiceOut.cutByHim(maxOf(speechRun.from ?: now, playingSince))
            if (!closing) listener.overHer()
        }

        /** His voiceprint on each second of the stretch heard whole, on the print thread, as it comes. */
        private fun judgeDue(p: SherpaPipeline) {
            val due = stretch.printsDue()
            val current = print?.takeIf { it.modelId == p.speakerModelId } ?: return
            for (d in due) {
                if (!d.prints.judgeable(d.index)) continue
                val samples = stretch.copy(d.range.first, d.range.last + 1)
                val of = speechRun.id
                val inRun = speechRun.from?.let { d.range.last >= it } == true
                judge(p, current, samples) { v ->
                    d.prints.judged(d.index, v)
                    if (inRun) keepVerdict(of, d.range.last + 1, v)
                }
            }
        }

        // His voiceprint said [voice] of run [run]'s speech until [until]: kept unless a verdict on newer speech is.
        private fun keepVerdict(run: Long, until: Long, voice: Voice) {
            val next = RunVerdict(run, until, voice)
            runVerdict.updateAndGet { old -> if (old != null && (old.run > run || old.run == run && old.until > until)) old else next }
        }

        // Judges [samples] on the print thread and zeroes them; [then] gets the verdict.
        private fun judge(p: SherpaPipeline, current: VoicePrint, samples: FloatArray, then: (Voice) -> Unit) {
            try {
                printThread.execute {
                    try {
                        if (!closing) p.judgeWindow(samples, current)?.let(then)
                    } catch (t: Throwable) {
                        Log.w(TAG, "A second of his voice could not be judged: ${t.javaClass.simpleName}")
                    } finally {
                        samples.fill(0f)
                    }
                }
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                samples.fill(0f)
            }
        }

        /**
         * A reading the stretch asks for: a trailing window only while her mind takes his speech
         * as it comes; a settled one always. It waits for the words thread; nothing is dropped.
         */
        private fun offer(p: SherpaPipeline, e: HisStretch.Event) {
            if (e is HisStretch.Event.Chunk && !listener.continuous) return
            readings.offer(DecodeQueue.Job(e.stretch, e.window, stretch.copy(e.window.from, e.window.to), e.prints))
            try {
                words.execute { readNext(p) }
            } catch (x: java.util.concurrent.RejectedExecutionException) {
                readings.clear()
            }
        }

        private fun readNext(p: SherpaPipeline) {
            val job = readings.take() ?: return
            if (closing) {
                job.samples.fill(0f)
                return
            }
            try {
                val w = job.window
                val spells = VoiceOut.since(w.from - HearingRules.ECHO_TEXT_MILLIS)
                val m = mode ?: HearingMode.LOUDSPEAKER
                val now = HearingRules.now()
                when {
                    listener.continuous -> {
                        // His voice itself is kept only for a brain of hers that hears, and each second of it once.
                        val soundFrom = soundCursor.from(job.stretch, w).takeIf { keepClips }
                        val piece = p.hearPiece(job, print, spells, m, now, transcribeOthers = othersMayTalk(), usual = usual, soundFrom = soundFrom)
                        soundCursor.read(job.stretch, w)
                        if (closing) piece.clip?.fill(0f) else listener.piece(piece)
                        if (w.settled) keepUsual(p.speakerModelId, force = false)
                    }
                    w.settled -> {
                        val overHer = HearingRules.cutHerOff(w.from, w.to, spells)
                        p.hearStretch(job, print, othersMayTalk(), spells, m, now, overHer, usual, keepClip = keepClips).forEach(::tell)
                        keepUsual(p.speakerModelId, force = false)
                    }
                    // A trailing reading her mind went away from: nobody takes it, and the settled one follows.
                    else -> job.samples.fill(0f)
                }
            } catch (t: Throwable) {
                job.samples.fill(0f)
                Log.w(TAG, "A stretch of his speech could not be written down: ${t.javaClass.simpleName}")
            }
        }

        private fun collect(t: Take, s: SherpaPipeline.Segment) {
            synchronized(t) {
                t.parts += s.samples.copyOf()
                t.speechMillis += s.millis
                t.lastEnd = s.endedAt
            }
            s.samples.fill(0f)
        }

        /**
         * A sound the gate cut out: named by the recogniser, or let go. Never during an
         * enrolment take. With her mind live it is named as well: his laugh or his cough is a
         * line of her stream ([HerEars]).
         */
        private fun handleSound(p: SherpaPipeline, clip: SoundGate.Clip) {
            if (take != null) {
                clip.samples.fill(0f)
                return
            }
            if (pendingSounds.get() >= MAX_PENDING_SOUNDS) {
                clip.samples.fill(0f)
                if (!closing) listener.dropped(Dropped.BUSY, clip.millis)
                return
            }
            pendingSounds.incrementAndGet()
            val transcribeOthers = othersMayTalk()
            val current = print
            val his = usual
            try {
                words.execute {
                    try {
                        if (closing) {
                            clip.samples.fill(0f)
                            return@execute
                        }
                        val spells = VoiceOut.since(clip.startedAt - HearingRules.ECHO_TEXT_MILLIS)
                        tell(p.hearSound(clip, current, transcribeOthers, if (mode?.herVoiceInTheRoom != false) spells else emptyList(), his))
                    } catch (t: Throwable) {
                        clip.samples.fill(0f)
                        Log.w(TAG, "A sound could not be named: ${t.javaClass.simpleName}")
                    } finally {
                        pendingSounds.decrementAndGet()
                    }
                }
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                clip.samples.fill(0f)
                pendingSounds.decrementAndGet()
            }
        }

        private fun tell(out: SherpaPipeline.Outcome) {
            if (closing) return
            when (out) {
                is SherpaPipeline.Outcome.Kept -> listener.heard(out.heard)
                is SherpaPipeline.Outcome.Let -> listener.dropped(out.why, out.millis)
            }
        }

        /**
         * Keeps how he usually sounds with his print, once it has learned [KEEP_USUAL_EVERY]
         * more stretches of his voice, or whatever it learned when the ears close ([force]).
         */
        private fun keepUsual(modelId: String, force: Boolean) {
            val u = usual ?: return
            val more = u.learned - usualKept
            if (more <= 0 || (!force && more < KEEP_USUAL_EVERY)) return
            val learnedWith = print ?: return
            usualKept = u.learned
            runCatching { kotlinx.coroutines.runBlocking { prints.keepUsual(modelId, u, of = learnedWith) } }
                .onFailure { Log.w(TAG, "How he usually sounds could not be kept: ${it.javaClass.simpleName}") }
        }

        private fun checkTake(t: Take, p: SherpaPipeline, now: Long) {
            val ready = synchronized(t) {
                t.speechMillis >= VoiceEnrolment.MIN_TAKE_MILLIS && !p.speechNow() && now - t.lastEnd >= TAKE_END_PAUSE_MILLIS
            }
            if (ready && !t.done.isCompleted) {
                val joined = synchronized(t) { t.joined() }
                t.done.complete(joined)
            }
        }

        private fun fail(why: HearingEngine.Closed) {
            val wasClosing = closing
            closing = true
            if (!wasClosing) listener.failed(why)
        }
    }

    companion object {
        private const val TAG = "HerEars"

        /**
         * Sounds that are not speech (a laugh, a cough) waiting to be named past this are let go
         * of (counted as [Dropped.BUSY]). His speech is never let go of for this: its readings
         * wait in a [DecodeQueue].
         */
        const val MAX_PENDING_SOUNDS = 3

        /** Where her voice comes out is looked at again this often, in case it changed with no device coming or going. */
        const val OUTPUT_LOOK_MILLIS = 3_000L

        /** Her voice's sound, as her own voice plays it, to ask the phone where it is sent. */
        private val HER_VOICE: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).build()

        /** A take of his enrolment ends this long after he stops reading. */
        const val TAKE_END_PAUSE_MILLIS = 1_200L

        /** How he usually sounds is kept again after this many more stretches of his voice. */
        const val KEEP_USUAL_EVERY = 25

        private const val PAUSED_POLL_MILLIS = 50L
    }
}
