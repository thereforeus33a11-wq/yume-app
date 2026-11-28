package com.opendroid.ai.core.voice

import android.content.Context
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.holdsBackDetails
import com.opendroid.ai.core.util.CleartextGuard
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.opendroid.ai.core.mind.PerceptSink
import com.opendroid.ai.core.mind.SpokeAloud
import com.opendroid.ai.core.voice.own.HerVoice
import com.opendroid.ai.core.voice.own.HerVoiceAhead
import com.opendroid.ai.core.voice.own.HerVoiceLane
import com.opendroid.ai.core.voice.own.HerVoiceOut
import com.opendroid.ai.core.voice.own.SpokenResult
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Whether a line is spoken by an ElevenLabs voice. That voice is made on ElevenLabs'
 * servers, so every line spoken with it is sent to a third party as plain text.
 *
 * That is only acceptable under the one route policy that already lets a company read
 * what is said. Under any stricter policy a saved key is left unused and the phone's own
 * voice speaks.
 *
 * Under that policy, private mode still keeps the owner's details away from companies,
 * and most of what is spoken carries exactly those details: notifications read out, an
 * action's result, the approval prompt with the name of who a message goes to and what
 * it says. So while private mode is on, everything the phone itself says is spoken with
 * the phone's own voice. A line she wrote ([personaLine]) goes to ElevenLabs only when
 * the model that wrote it is itself a plain hosted one: that model was not given his
 * details, so her line cannot carry them. When her model runs on a private route she
 * sees everything, and what she says stays on the phone too.
 */
internal fun speaksThroughElevenLabs(config: LLMConfig, personaLine: Boolean = false): Boolean {
    if (config.elevenLabsApiKey.isEmpty() || config.routePolicy != RoutePolicy.ANY) return false
    if (!config.privateMode) return true
    return personaLine && config.holdsBackDetails(RouteClassifier.personaRoute(config))
}

/**
 * Says the app's lines aloud, and hers.
 *
 * Her own words ([speakHers]) go to her live voice ([HerVoiceOut]): one track for the
 * session, clause by clause, able to trail off at a word ([trailOff]) and to say how far
 * he heard. Where her own voice is switched off or cannot say a line, the line goes to the
 * queue below and is said there as it always was.
 *
 * The app's own lines keep one queue. Lines are
 * spoken in the order they were asked for and each one is said to its end: a prompt is not
 * cut off mid-word because a result came in behind it, and a clip that took longer to fetch
 * does not play over a later one. Only something the owner does clears what is waiting and
 * what is being said: Stop, the wake phrase, a new message of his ([stop]), or his answer to
 * the one prompt a line belongs to ([cancelUtterance]). A line of the queue and a run of her
 * words never sound at once: whichever came first has the speaker until it is done.
 *
 * Nothing is said while the microphone is open: the recogniser would write the phone's
 * own voice down as his words. Lines wait while the service holds them back
 * ([holdForMic] until [releaseMic]) and while any recogniser of the app is listening,
 * the chat screen's included ([OpenMicrophones]).
 *
 * Every line reports how it ended, exactly once and on the main thread:
 * [onCompletionListener] when it was said to the end or there was nothing to say,
 * [onInterruptedListener] when it was cut off, dropped before its turn, or refused by
 * the phone's speech engine.
 *
 * A line longer than the phone's own voice takes in one go is handed to it in pieces
 * ([SpeechPieces]) inside the same turn, and has ended when the last piece has.
 */
/** A line of the phone's that sat behind an open microphone this long is no longer said. A line of her mind's never waits for one. */
internal const val STALE_AFTER_MIC_MILLIS = 15_000L

/** Whether the phone's own speech engine may speak. It may not (1.0.21): no system voice ever speaks for her. A line her own voice cannot say is not spoken. Only a test sets it. */
internal object SystemVoice {
    @Volatile var allowed = false
}

class TextToSpeechEngine(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    client: OkHttpClient = OkHttpClient(),
    private val elevenLabsBaseUrl: String = "https://api.elevenlabs.io",
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Makes her live voice on the voice of hers this engine loaded; tests give their own. */
    private val herVoiceMaker: ((com.opendroid.ai.core.voice.own.OwnVoice) -> HerVoiceLane)? = null,
) : TextToSpeech.OnInitListener {

    // A clip that is slow to come holds up every line behind it; past this the phone's
    // own voice says the line instead. This client is not the app's shared one, so the
    // rule against plain http to a public host is put on it here: the platform no
    // longer refuses cleartext, and a redirect from https to http would carry the
    // spoken line and the key in the clear.
    private val client = client.newBuilder()
        .callTimeout(ELEVENLABS_CALL_SECONDS, TimeUnit.SECONDS)
        .addInterceptor(CleartextGuard)
        .addNetworkInterceptor(CleartextGuard)
        .build()

    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // Bumped by stop(). A line asked for under an older generation is never said.
    private val generation = AtomicLong()
    @Volatile private var inFlightCall: Call? = null

    // The player and the cached clip it plays are replaced and released together.
    private val playerLock = Any()
    private var mediaPlayer: MediaPlayer? = null
    private var currentClip: File? = null

    // Her own voice (core/voice/own): made on the first line of hers it could say, and
    // only in a build that carries it.
    private val ownVoiceLock = Any()
    @Volatile private var ownVoice: com.opendroid.ai.core.voice.own.OwnVoice? = null

    private fun ownVoice(): com.opendroid.ai.core.voice.own.OwnVoice =
        ownVoice ?: synchronized(ownVoiceLock) {
            ownVoice ?: com.opendroid.ai.core.voice.own.OwnVoice(context).also { ownVoice = it }
        }

    // Her optional voice pack (1.0.26): only when he got it and switched it on; her own voice otherwise, never the phone's.
    @Volatile private var packWanted = false
    @Volatile private var packVoice: com.opendroid.ai.core.voice.pack.SupertonicVoice? = null

    private fun herVoice(): com.opendroid.ai.core.voice.own.VoiceSource {
        val pack = packVoice ?: com.opendroid.ai.core.voice.pack.SupertonicVoice(context).also { packVoice = it }
        return com.opendroid.ai.core.voice.pack.PackOrOwn(pack, ownVoice()) { packWanted }
    }

    // Her live voice: made on her first words, on the same loaded voice as her fixed lines.
    private val herLaneLock = Any()
    @Volatile private var herLane: HerVoiceLane? = null

    private fun herLane(): HerVoiceLane =
        herLane ?: synchronized(herLaneLock) {
            herLane ?: (herVoiceMaker?.invoke(ownVoice()) ?: HerVoiceOut(context, herVoice()) { herSpeed() })
                .also { it.sink = herSink; herLane = it }
        }

    @Volatile private var herSink: PerceptSink = PerceptSink { }

    /**
     * Where she is told how each line of her live voice went ([SpokeAloud]): her mind. Set
     * it whenever; her voice is made with it, or told of it.
     */
    var perceptSink: PerceptSink
        get() = herSink
        set(value) {
            synchronized(herLaneLock) {
                herSink = value
                herLane?.sink = value
            }
        }

    /** Her own voice's speed as he set it, or null while he has her own voice switched off. */
    private suspend fun herSpeed(): Float? {
        val config = runCatching { settingsRepository.llmConfig.first() }.getOrNull() ?: return null
        packWanted = config.personaOwnVoice && config.personaVoicePack
        return if (config.personaOwnVoice) com.opendroid.ai.core.voice.own.VoiceDelivery.applied(com.opendroid.ai.data.models.SpeechTuning.herVoiceSpeed(config)) else null
    }

    /**
     * Her live voice, for her mind: what it says goes out through it, it trails off at a
     * word, and it says how far he heard.
     *
     * Each line holds the phone's speaker while it is said, as a line of the queue does: the
     * app's own lines (an approval prompt, a clip) wait for it and never sound over it, and one
     * of them being said when her line starts is cut for it ([stopPhoneLines]): her line never
     * waits for the phone's. A line still waiting for the
     * speaker when her voice is stopped or trails off ([stop], [trailOff], or its own
     * [HerVoice.stopNow] and [HerVoice.trailOff]) is never said: it comes back heard to 0, and
     * she is told so ([perceptSink]). It does not wait for the microphone: her ears listen
     * while she talks. Her mind numbers its lines from 1; this engine's own are below 0.
     *
     * Where her own voice is switched off, or cannot say a line (not in this build, will not
     * load, another script), the line is said by the queue's voices in its turn, as a line of
     * [speakHers] is: the phone's voice, or ElevenLabs where he set it up and it may hear her.
     * It comes back heard to its end, or heard to 0 when it was cut off or never said (those
     * voices cannot say how far he heard), and she is told how it went ([SpokeAloud]) as for
     * any line of hers. [HerVoice.speaking] is true while it is said; a stop or a trail-off of
     * hers cuts it. Its end is told to her mind only, not to [onCompletionListener].
     *
     * It is also [HerVoiceAhead]: her mind hands a `ready:` line to [HerVoiceAhead.prepare]
     * when it arms it, and [HerVoice.speak] with the same id, text and style is then said from
     * its first clause made ahead. Nothing is made ahead while her own voice is switched off.
     */
    val herVoice: HerVoice get() = held

    private val held = HeldVoice()

    /** A line of her mind's on the queue's voices: [ended] once it is over (true: said to its end). */
    private class MindLine(val utteranceId: String) {
        val ended = CompletableDeferred<Boolean>()
        @Volatile var trailed = false
    }

    private inner class HeldVoice : HerVoice, HerVoiceAhead {
        // Moved on by each stop or trail-off of her mind's own: a line asked for before it is not said.
        private val stops = AtomicLong()
        // Her mind's lines handed to the queue's voices, by utterance id.
        private val onQueue = ConcurrentHashMap<String, MindLine>()
        // Those of them the queue is saying now.
        val onAir = MutableStateFlow<Set<String>>(emptySet())

        // Her own voice's, or the queue's while it says a line of hers.
        override val speaking: StateFlow<Boolean> by lazy {
            combine(flow { emitAll(herLane().speaking) }, onAir) { own, queue -> own || queue.isNotEmpty() }
                .stateIn(scope, SharingStarted.Eagerly, false)
        }

        override fun heardUntil(): Pair<Long, Int>? = herLane?.heardUntil()

        override fun trailOff() {
            stops.incrementAndGet()
            herLane?.trailOff()
            // The queue's voices cannot fade at a word: a line of hers they are saying is cut.
            trailing()
            onQueue.keys.forEach { takeBack(it) }
        }

        override fun stopNow() {
            stops.incrementAndGet()
            herLane?.stopNow()
            onQueue.keys.forEach { takeBack(it) }
        }

        /** A trail-off is cutting what the queue says of hers: those lines trailed off. */
        fun trailing() {
            for (id in onAir.value) onQueue[id]?.trailed = true
        }

        override fun prepare(lineId: Long, text: String, style: Int, speed: Float?) {
            scope.launch {
                // Her own voice switched off: the queue's voices will say it, and make nothing ahead.
                val hers = herSpeed() ?: return@launch
                (herLane() as? HerVoiceAhead)?.prepare(lineId, text, style, speed ?: hers)
            }
        }

        override suspend fun speak(lineId: Long, text: String, style: Int): SpokenResult {
            val asked = stops.get()
            val since = generation.get()
            var stopped = false
            // Her line does not wait for one of the phone's: the phone's line being said is cut (it stays on its card and in
            // the chat), and hers takes the speaker now.
            stopPhoneLines(waitingToo = false)
            // Said by her own voice, which tells her mind itself; null where it was not.
            val own = floor.withLock {
                when {
                    stops.get() != asked || generation.get() != since -> { stopped = true; null }
                    herSpeed() == null -> null
                    else -> herLane().say(lineId, text, style)
                }
            }
            if (own != null) return own
            // Stopped while it waited for the speaker: never said. Otherwise her own voice is
            // switched off or cannot say it, and the queue's voices say it in its turn.
            val result = try {
                if (stopped) SpokenResult(lineId, 0, finished = false, trailedOff = false) else onTheQueue(lineId, text, asked, since)
            } catch (e: CancellationException) {
                tell(SpokenResult(lineId, 0, finished = false, trailedOff = false))
                throw e
            }
            tell(result)
            return result
        }

        private fun tell(result: SpokenResult) {
            runCatching { herSink.offer(SpokeAloud(System.currentTimeMillis(), result.lineId, result.heardUntilChar, result.finished, result.trailedOff)) }
        }

        // [text] said by the queue's voices as a line of hers, and waited for to its end.
        private suspend fun onTheQueue(lineId: Long, text: String, asked: Long, since: Long): SpokenResult {
            val line = MindLine(UUID.randomUUID().toString())
            onQueue[line.utteranceId] = line
            mindLines[line.utteranceId] = line.ended
            synchronized(turnLock) { waitingIds += line.utteranceId }
            try {
                if (stops.get() != asked) {
                    // A stop of hers came as it went to the queue: never said.
                    synchronized(turnLock) { waitingIds -= line.utteranceId }
                    return SpokenResult(lineId, 0, finished = false, trailedOff = false)
                }
                lines.trySend(Line(text, line.utteranceId, personaVoice = true, generation = since, mind = true))
                return if (line.ended.await()) {
                    SpokenResult(lineId, text.length, finished = true, trailedOff = false)
                } else {
                    SpokenResult(lineId, 0, finished = false, trailedOff = line.trailed)
                }
            } catch (e: CancellationException) {
                // Nobody waits for it any more: it is not said on.
                takeBack(line.utteranceId)
                throw e
            } finally {
                onQueue.remove(line.utteranceId)
                mindLines.remove(line.utteranceId)
                onAir.update { it - line.utteranceId }
            }
        }
    }

    // Her mind's lines on the queue: utterance id to its end, told to her mind only.
    private val mindLines = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    /** A line of the queue taken back on its own: cut if it is being said, dropped if it waits. */
    private fun takeBack(utteranceId: String) {
        val saying = synchronized(turnLock) {
            val now = turn?.takeIf { it.line.utteranceId == utteranceId }
            if (now == null && utteranceId in waitingIds) cancelledIds += utteranceId
            now
        } ?: return
        end(saying, saidToTheEnd = false)
        silenceTheQueue()
    }

    private class HerLine(
        val text: String,
        val utteranceId: String,
        val lineId: Long,
        val generation: Long,
        val queuedAt: Long = System.nanoTime()
    )

    private val herLines = Channel<HerLine>(Channel.UNLIMITED)
    // The ids of her lines from this path count down from -1: her mind numbers its own lines
    // from 1 on the same voice, so how one of these went is never taken for one of its lines.
    private val herLineIds = AtomicLong()
    // Her lines handed to her voice and not over yet: utterance id to line id.
    private val herSaying = ConcurrentHashMap<String, Long>()
    // A line of hers her voice could not say, handed to the queue: her lane waits for its end (true: said to it).
    private val handedOn = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    // The phone's speaker: a line of the queue, or a run of her words, at a time.
    private val floor = Mutex()

    // deleteOnExit never runs on Android, so clips from earlier processes are still here.
    // The queue waits for this so it cannot delete a clip that is about to play.
    private val staleClipCleanup = scope.launch { deleteCachedClips() }

    private class Line(
        val text: String,
        val utteranceId: String,
        val personaVoice: Boolean,
        val generation: Long,
        /** A line of her mind's ([herVoice]): while it is said, she is speaking. */
        val mind: Boolean = false,
        val queuedAt: Long = System.nanoTime()
    )

    /** The line whose turn it is, and how it ended once that is known: true for said to the end. */
    private class Turn(val line: Line, val ended: CompletableDeferred<Boolean> = CompletableDeferred()) {
        /** The ids of the pieces handed to the phone's own voice ahead of the last one. */
        @Volatile var earlierPieceIds: Set<String> = emptySet()

        /** One signal for each of those pieces that has been said. Closed when the line ends. */
        val pieceSaid = Channel<Unit>(Channel.UNLIMITED)
    }

    private val lines = Channel<Line>(Channel.UNLIMITED)

    // Which lines are waiting, which of those were cancelled, and whose turn it is.
    private val turnLock = Any()
    private val waitingIds = HashSet<String>()
    private val cancelledIds = HashSet<String>()
    private var turn: Turn? = null

    private val micOpen = MutableStateFlow(false)

    // Lines asked for before this time (System.nanoTime) sat behind a microphone that was
    // open too long, and are not said: set when the first of them finds the hold stale.
    @Volatile private var staleBefore = System.nanoTime()

    // The phone's own lines (not hers, not her mind's) asked for before this time (System.nanoTime) are not said:
    // moved on by [stopPhoneLines].
    @Volatile private var phoneLinesBefore = System.nanoTime() - 1

    /** Called on the main thread with the id speak() returned, when that utterance was said to its end. */
    var onCompletionListener: ((utteranceId: String) -> Unit)? = null

    /** Called on the main thread with the id speak() returned, when that utterance was cut off or never said. */
    var onInterruptedListener: ((utteranceId: String) -> Unit)? = null

    init {
        // 1.0.21: the phone's own speech engine (the assistant's voice) is never started for her: only her own voice speaks.
        tts = if (SystemVoice.allowed) TextToSpeech(context, this) else null
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = pieceEnded(utteranceId, said = true)

            // The engine could not say it. Nothing was heard, so the line was not said to
            // its end: a prompt nobody heard must not open a microphone for an answer.
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = pieceEnded(utteranceId, said = false)

            // The engine was stopped or flushed under this line.
            override fun onStop(utteranceId: String?, interrupted: Boolean) = pieceEnded(utteranceId, said = false)
        })
        scope.launch {
            staleClipCleanup.join()
            for (line in lines) sayInTurn(line)
        }
        scope.launch {
            staleClipCleanup.join()
            herLaneLoop()
        }
        // Her own voice is unpacked and loaded ahead of her first line, so that line is
        // not held up by it. Off the queue: nothing waits for this.
        scope.launch {
            val wanted = runCatching { settingsRepository.llmConfig.first().personaOwnVoice }.getOrDefault(false)
            if (wanted) ownVoice().let { if (it.isBundled()) it.prepare() }
        }
    }

    // Whether this engine's pitch or rate has been set from the app's own sliders.
    private var pitchTouched = false
    private var rateTouched = false

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale.getDefault())
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                isInitialized = true
            }
        }
    }

    /**
     * Queues [text] to be said after everything asked for before it, and returns
     * [utteranceId], which [onCompletionListener] or [onInterruptedListener] receives
     * when this utterance, and not some other one, has ended.
     *
     * [since] is the [speechGeneration] the line belongs to, by default the one now: a
     * line whose speech was stopped after that ([stop]) is never said. A reply of hers
     * that is said sentence by sentence while she writes it passes the generation from
     * its start, so a stop at any point drops every sentence of it that comes later.
     */
    fun speak(
        text: String,
        utteranceId: String = UUID.randomUUID().toString(),
        personaVoice: Boolean = false,
        since: Long? = null
    ): String {
        synchronized(turnLock) { waitingIds += utteranceId }
        lines.trySend(Line(text, utteranceId, personaVoice, since ?: generation.get()))
        return utteranceId
    }

    /** The speech generation now; [stop] moves it on. See [speak]'s since. */
    fun speechGeneration(): Long = generation.get()

    /**
     * Her own words, as her model wrote them, to be said in her live voice after everything
     * of hers asked for before it; returns [utteranceId], which [onCompletionListener] or
     * [onInterruptedListener] receives when this line has ended. [since] is as for [speak]:
     * a line whose speech was stopped after it is never said. Where her own voice is off or
     * cannot say the line, the queue says it, in order.
     */
    fun speakHers(text: String, utteranceId: String = UUID.randomUUID().toString(), since: Long? = null): String {
        synchronized(turnLock) { waitingIds += utteranceId }
        herLines.trySend(HerLine(text, utteranceId, -herLineIds.incrementAndGet(), since ?: generation.get()))
        return utteranceId
    }

    // Whether a line of hers is not to be said: taken back, or speech stopped after it was asked for.
    private fun herLineDropped(line: HerLine): Boolean = synchronized(turnLock) {
        waitingIds -= line.utteranceId
        cancelledIds.remove(line.utteranceId) || line.generation != generation.get() || line.queuedAt - staleBefore < 0
    }

    /**
     * Her lane. Each line of hers goes to her voice as soon as the one before it has been
     * read, so her next clause is made while she is still saying the last; each reports
     * its end in order. While any of her lines is with her voice, her lane has the speaker.
     */
    private suspend fun herLaneLoop() {
        val saying = ArrayDeque<Pair<HerLine, Deferred<SpokenResult?>>>()
        var holding = false
        suspend fun settle(all: Boolean) {
            while (saying.isNotEmpty()) {
                val (line, result) = saying.first()
                if (!all && !result.isCompleted) break
                val spoken = try {
                    result.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                saying.removeFirst()
                herSaying.remove(line.utteranceId)
                report(line.utteranceId, saidToTheEnd = spoken?.finished == true)
            }
            if (saying.isEmpty() && holding) {
                floor.unlock()
                holding = false
            }
        }
        try {
            while (true) {
                val line: HerLine? = if (saying.isEmpty()) herLines.receive() else select {
                    herLines.onReceive { it }
                    saying.first().second.onAwait { null }
                }
                settle(all = false)
                if (line == null) continue
                if (herLineDropped(line) || !awaitClosedMic()) {
                    report(line.utteranceId, saidToTheEnd = false)
                    continue
                }
                val speed = herSpeed()
                if (speed != null) {
                    if (!holding) {
                        floor.lock()
                        holding = true
                    }
                    // Stopped while it waited for the speaker.
                    val stopped = synchronized(turnLock) { cancelledIds.remove(line.utteranceId) || line.generation != generation.get() }
                    if (stopped) {
                        report(line.utteranceId, saidToTheEnd = false)
                        settle(all = false)
                        continue
                    }
                    herSaying[line.utteranceId] = line.lineId
                    val queued = herLane().enqueue(line.lineId, line.text, speed = speed)
                    if (queued.accepted.await()) {
                        saying.addLast(line to queued.result)
                        continue
                    }
                    herSaying.remove(line.utteranceId)
                }
                // Her own voice is switched off, or cannot say this line (not in this build,
                // another script): the queue's voices say it, after what of hers is under way.
                settle(all = true)
                handOn(line)
            }
        } finally {
            if (holding) floor.unlock()
        }
    }

    /** [line] said by the queue, as one of her lines, and waited for to its end: true when it was said to it. */
    private suspend fun handOn(line: HerLine): Boolean {
        val ended = CompletableDeferred<Boolean>()
        handedOn[line.utteranceId] = ended
        synchronized(turnLock) { waitingIds += line.utteranceId }
        lines.trySend(Line(line.text, line.utteranceId, personaVoice = true, generation = line.generation))
        return ended.await()
    }

    /**
     * The microphone is about to open. Lines asked for from now on, and the ones still
     * waiting, are held back until [releaseMic]; one that waits too long is dropped, since
     * it is in the chat and would only be stale. Whatever is being said at this moment is
     * the caller's to stop ([stop]) when the owner is about to speak.
     */
    fun holdForMic() {
        micOpen.value = true
    }

    /** The microphone has closed: a result or an error came back. */
    fun releaseMic() {
        micOpen.value = false
    }

    private suspend fun sayInTurn(line: Line) {
        val mine = synchronized(turnLock) {
            waitingIds -= line.utteranceId
            val dropped = cancelledIds.remove(line.utteranceId) || line.generation != generation.get() ||
                line.queuedAt - staleBefore < 0 || (isPhoneLine(line) && line.queuedAt - phoneLinesBefore < 0)
            if (dropped) null else Turn(line).also { turn = it }
        }
        if (mine == null) {
            report(line.utteranceId, saidToTheEnd = false)
            return
        }
        try {
            // A line of her mind's is hers: it is said as she wrote it, and never waits for a microphone the phone opened
            // (no turn of the phone's listening holds her voice). What that microphone hears of it on the loudspeaker is
            // not taken for his words (the service checks what it heard against her lines).
            if (!line.mind && !awaitClosedMic()) end(mine, saidToTheEnd = false)
            if (mine.ended.isCompleted) return
            floor.withLock { sayHeld(line, mine) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // One line that could not be said must not silence every line after it.
            end(mine, saidToTheEnd = false)
        } finally {
            // However the turn ended (a cancelled queue included), the phone is no longer saying it.
            VoiceOut.ended(line.utteranceId)
            if (line.mind) held.onAir.update { it - line.utteranceId }
            synchronized(turnLock) { if (turn === mine) turn = null }
        }
    }

    /** The turn of [line], with the speaker held: said, and waited for to its end. */
    private suspend fun sayHeld(line: Line, mine: Turn) {
        // Stopped while it waited for the speaker.
        if (mine.ended.isCompleted) return

        val config = settingsRepository.llmConfig.first()
        // What is shown in chat is not always what should be read aloud (markup, emoji,
        // the persona's typing habits). Only this spoken copy is changed.
        // [Line.personaVoice] is true only for a line the persona wrote.
        val spoken = SpeechTextNormalizer.normalize(line.text, personaVoice = line.personaVoice)
        if (spoken.isEmpty()) {
            // Nothing to say, but whoever waits for this utterance must still hear it end:
            // the Speaking state and the voice-approval gate are released by the listener.
            end(mine, saidToTheEnd = true)
            return
        }
        // From here the phone may be heard: her ears take nothing of this for his voice
        // until a little after it ends (VoiceOut, core/life/ears).
        VoiceOut.started(line.utteranceId, spoken)
        // A line of her mind's: she is speaking, until its turn is over (sayInTurn).
        if (line.mind) held.onAir.update { it + line.utteranceId }

        // A line of hers, in her own voice: made and played on the phone, so it goes
        // nowhere, whatever the route policy. Without that voice in this build, or if
        // it cannot load, the line goes on below as before.
        if (!config.personaOwnVoice) com.opendroid.ai.core.voice.own.VoiceHealth.failed(com.opendroid.ai.core.voice.own.VoiceHealth.SWITCHED_OFF)
        if (config.personaOwnVoice) {
            val voice = ownVoice()
            // Her romaji and her sounds are read by the Japanese voice itself, so the
            // English respellings of the lexicon are not applied for it.
            val ownText = SpeechTextNormalizer.normalize(line.text, personaVoice = line.personaVoice, lexicon = emptyMap())
            if (ownText.isNotEmpty() && voice.isBundled() && voice.prepare() && !mine.ended.isCompleted) {
                // Her own speed, set under her voice's switch; the phone voice's speed is for its own lines.
                val rate = com.opendroid.ai.data.models.SpeechTuning.herVoiceSpeed(config)
                // A stop after the look above is still seen by the voice.
                val said = voice.say(ownText, speed = rate) { mine.ended.isCompleted }
                // Null: her voice cannot read this line at all (another script); the
                // voices below say it instead of nobody.
                if (said != null) {
                    end(mine, saidToTheEnd = said)
                    return
                }
                com.opendroid.ai.core.voice.own.VoiceHealth.failed(com.opendroid.ai.core.voice.own.VoiceHealth.LINE_UNREADABLE)
            }
        }

        // What the turn waits for: a clip is one piece, the phone's own voice may get several.
        var pieces = listOf(spoken)
        var started = false
        if (speaksThroughElevenLabs(config, personaLine = line.personaVoice)) {
            started = try {
                startElevenLabsClip(
                    text = spoken,
                    apiKey = config.elevenLabsApiKey,
                    voiceId = config.elevenLabsVoiceId.ifEmpty { "21m00Tcm4TlvDq8ikWAM" }, // default Rachel voice
                    modelId = config.elevenLabsModelId.trim().ifEmpty { DEFAULT_ELEVENLABS_MODEL },
                    mine = mine
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Fallback to local TTS if ElevenLabs fails
                false
            }
        }
        if (!started && !mine.ended.isCompleted) {
            if (SystemVoice.allowed && isInitialized) {
                // The engine refuses a text over its limit and then says nothing at
                // all, so a long line goes to it in pieces.
                pieces = SpeechPieces.split(spoken, localPieceChars()).ifEmpty { listOf(spoken) }
                // The phone's own voice must be started on the main thread. Not after
                // stop(): a cancelled ElevenLabs fetch fails, and must not turn into
                // local speech.
                withContext(Dispatchers.Main) {
                    if (!mine.ended.isCompleted) {
                        applySpeechTuning(config.ttsPitch, config.ttsSpeechRate)
                        // Refused by the engine: nothing of it, or not all of it, will be heard.
                        if (!sayLocally(mine, pieces)) end(mine, saidToTheEnd = false)
                    }
                }
            } else {
                // The phone has no voice ready (no speech engine, or no voice data for its
                // language), so nothing is heard. Whoever waits for this utterance must
                // still hear it end, as for an empty line above: otherwise the Speaking
                // state never clears and a spoken approval never starts listening.
                end(mine, saidToTheEnd = true)
            }
        }
        // The next line waits here until this one has ended. An engine that never
        // reports the end must not silence the phone for good, so each piece has its
        // own time to be said in; a piece that ends starts the wait for the next.
        var waitingFor = 0
        while (!mine.ended.isCompleted) {
            val piece = pieces.getOrElse(waitingFor) { pieces.last() }
            if (withTimeoutOrNull(longestFor(piece)) { mine.pieceSaid.receiveCatching() } == null) {
                end(mine, saidToTheEnd = true)
            }
            waitingFor++
        }
    }

    /**
     * Waits while the microphone is open. False when the wait was so long that the line
     * is not worth saying any more. A listen that never reports its end does not hold the
     * queue for ever.
     */
    private suspend fun awaitClosedMic(): Boolean {
        if (!micOpen.value && !OpenMicrophones.open.value) return true
        val startedAt = System.nanoTime()
        val closed = withTimeoutOrNull(LONGEST_MIC_HOLD_MILLIS) {
            combine(micOpen, OpenMicrophones.open) { held, listening -> held || listening }.first { open -> !open }
        }
        if (closed == null) {
            micOpen.value = false
            OpenMicrophones.forgetAll()
        }
        val fresh = (System.nanoTime() - startedAt) / 1_000_000 <= STALE_AFTER_MIC_MILLIS
        // Every line asked for until now waited out the same hold, not only this first
        // one: a reply said sentence by sentence is dropped whole, not resumed halfway.
        if (!fresh) staleBefore = System.nanoTime()
        return fresh
    }

    /** Ends [mine] once, and reports it. A second ending of the same line is ignored. */
    private fun end(mine: Turn, saidToTheEnd: Boolean) {
        if (mine.ended.complete(saidToTheEnd)) {
            VoiceOut.ended(mine.line.utteranceId)
            mine.pieceSaid.close()
            report(mine.line.utteranceId, saidToTheEnd)
        }
    }

    /**
     * Hands the pieces of [mine]'s line to the phone's own voice, one behind the other.
     * False when the engine is gone or will not take one of them; what it had taken of
     * the line by then is silenced, since half a line is not the line.
     */
    private fun sayLocally(mine: Turn, pieces: List<String>): Boolean {
        val engine = tts ?: return false
        val ids = SpeechPieces.ids(mine.line.utteranceId, pieces.size)
        mine.earlierPieceIds = ids.dropLast(1).toSet()
        val taken = SpeechPieces.queue(pieces, ids) { text, flush, id ->
            val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(text, mode, null, id) == TextToSpeech.SUCCESS
        }
        if (!taken) engine.stop()
        return taken
    }

    /** The most the phone's own voice is given in one piece. */
    private fun localPieceChars(): Int = minOf(LOCAL_PIECE_CHARS, TextToSpeech.getMaxSpeechInputLength())

    private fun report(utteranceId: String, saidToTheEnd: Boolean) {
        handedOn.remove(utteranceId)?.complete(saidToTheEnd)
        // A line of her mind's: only her mind waits for it, and her voice tells her of it (HeldVoice).
        if (mindLines.remove(utteranceId)?.complete(saidToTheEnd) != null) return
        mainHandler.post {
            if (saidToTheEnd) onCompletionListener?.invoke(utteranceId) else onInterruptedListener?.invoke(utteranceId)
        }
    }

    /**
     * The phone's own voice reported the end of [utteranceId], one piece of the line
     * whose turn it is. The last piece carries the line's own id and ends the line; one
     * before it only lets the wait move on to the next. A piece that was not [said] ends
     * the line there. A report for anything else (a line whose turn is over) is ignored.
     */
    private fun pieceEnded(utteranceId: String?, said: Boolean) {
        val mine = synchronized(turnLock) { turn } ?: return
        val last = utteranceId == mine.line.utteranceId
        val earlier = utteranceId != null && utteranceId in mine.earlierPieceIds
        when {
            !last && !earlier -> Unit
            !said -> end(mine, saidToTheEnd = false)
            last -> end(mine, saidToTheEnd = true)
            else -> mine.pieceSaid.trySend(Unit)
        }
    }

    /**
     * Pitch and rate are left to the phone's own text-to-speech settings until the owner
     * moves a slider here. Once a value has been set on this engine it is kept in step,
     * so moving a slider back to 1.0 takes effect too.
     */
    private fun applySpeechTuning(pitch: Float, rate: Float) {
        val wantedPitch = com.opendroid.ai.data.models.SpeechTuning.clamp(pitch)
        val wantedRate = com.opendroid.ai.data.models.SpeechTuning.clamp(rate)
        if (wantedPitch != 1.0f || pitchTouched) {
            tts?.setPitch(wantedPitch)
            pitchTouched = true
        }
        if (wantedRate != 1.0f || rateTouched) {
            tts?.setSpeechRate(wantedRate)
            rateTouched = true
        }
    }

    /**
     * Fetches the clip for [text] and starts it. True when the clip is playing or the
     * line has ended meanwhile; false when the phone's own voice should say it instead.
     */
    private fun startElevenLabsClip(
        text: String,
        apiKey: String,
        voiceId: String,
        modelId: String,
        mine: Turn
    ): Boolean {
        val url = "$elevenLabsBaseUrl/v1/text-to-speech/$voiceId"
        val escapedText = text
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        val jsonPayload = """
            {
              "text": "$escapedText",
              "model_id": "${modelId.replace("\\", "").replace("\"", "")}",
              "voice_settings": {
                "stability": 0.5,
                "similarity_boost": 0.75
              }
            }
        """.trimIndent()

        val request = Request.Builder()
            .url(url)
            .addHeader("xi-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(jsonPayload.toRequestBody("application/json".toMediaType()))
            .build()

        if (mine.ended.isCompleted) return true
        val call = client.newCall(request)
        inFlightCall = call
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) return false

                val clip = File.createTempFile(CLIP_PREFIX, CLIP_SUFFIX, context.cacheDir)
                try {
                    FileOutputStream(clip).use { fos ->
                        response.body.byteStream().copyTo(fos)
                    }
                } catch (e: Exception) {
                    clip.delete()
                    throw e
                }

                synchronized(playerLock) {
                    // Stopped while the clip was on its way: it is never played.
                    if (mine.ended.isCompleted) {
                        clip.delete()
                        return true
                    }
                    releasePlayerLocked()
                    val player = MediaPlayer()
                    mediaPlayer = player
                    currentClip = clip
                    try {
                        player.setDataSource(clip.absolutePath)
                        player.prepare()
                        player.setOnCompletionListener { finishClip(player, mine) }
                        player.setOnErrorListener { _, _, _ ->
                            finishClip(player, mine)
                            true
                        }
                        player.start()
                    } catch (e: Exception) {
                        releasePlayerLocked()
                        throw e
                    }
                }
                return true
            }
        } finally {
            if (inFlightCall === call) inFlightCall = null
        }
    }

    private fun finishClip(player: MediaPlayer, mine: Turn) {
        synchronized(playerLock) {
            if (mediaPlayer === player) releasePlayerLocked()
        }
        end(mine, saidToTheEnd = true)
    }

    private fun releasePlayerLocked() {
        mediaPlayer?.release()
        mediaPlayer = null
        currentClip?.delete()
        currentClip = null
    }

    private fun deleteCachedClips() {
        context.cacheDir.listFiles { file ->
            file.name.startsWith(CLIP_PREFIX) && file.name.endsWith(CLIP_SUFFIX)
        }?.forEach { it.delete() }
    }

    /** Whatever is making sound now, or is about to: the phone's voice, a clip, a clip still being fetched. */
    private fun silence() {
        herLane?.stopNow()
        silenceTheQueue()
    }

    // What the queue's voices are saying, or about to: the phone's voice, a clip, a clip being fetched, a fixed line in her voice.
    private fun silenceTheQueue() {
        inFlightCall?.cancel()
        ownVoice?.stop()
        tts?.stop()
        synchronized(playerLock) { releasePlayerLocked() }
    }

    /**
     * The owner did something: Stop, the wake phrase, a new message. Speech in progress is
     * silenced, a clip still being fetched is dropped, and every line that was waiting is
     * dropped with it. Each of them reports that it was interrupted.
     */
    fun stop() {
        generation.incrementAndGet()
        // Ended first, so that a clip arriving at this moment finds its line over and is not played.
        synchronized(turnLock) { turn }?.let { end(it, saidToTheEnd = false) }
        silence()
    }

    /** A line of the phone's own: not a line of hers, and not one of her mind's. */
    private fun isPhoneLine(line: Line): Boolean = !line.mind && !line.personaVoice

    /**
     * The phone's own lines only (an approval prompt, a line read aloud for him): the one being said is cut, and with
     * [waitingToo] every one still waiting is dropped. Her voice, her mind's lines and her replies are left as they are:
     * while her mind runs, a message of his for the phone stops nothing of hers. Each line that this ends reports that it
     * was interrupted.
     */
    fun stopPhoneLines(waitingToo: Boolean = true) {
        val saying = synchronized(turnLock) {
            if (waitingToo) phoneLinesBefore = System.nanoTime()
            turn?.takeIf { isPhoneLine(it.line) }
        } ?: return
        end(saying, saidToTheEnd = false)
        // Only what the phone's own line uses: its voice, its clip and a clip being fetched for it, never her own voice.
        inFlightCall?.cancel()
        tts?.stop()
        synchronized(playerLock) { releasePlayerLocked() }
    }

    /**
     * His voice came in over hers and is taking the floor: her voice trails off at the end of
     * a word instead of being cut ([HerVoiceOut.trailOff]), and she is told where. As with
     * [stop], nothing waiting is said after it, and a line of the queue being said stops.
     */
    fun trailOff() {
        generation.incrementAndGet()
        held.trailing()
        synchronized(turnLock) { turn }?.let { end(it, saidToTheEnd = false) }
        silenceTheQueue()
        herLane?.trailOff()
    }

    /**
     * Takes back one utterance and leaves the rest of the queue alone: silenced if it is
     * being said, dropped if it is still waiting. For a prompt whose question the owner
     * has just answered another way (Approve or Reject on the card).
     */
    fun cancelUtterance(utteranceId: String) {
        if (herSaying.containsKey(utteranceId)) {
            herLane?.stopNow()
            return
        }
        val speaking = synchronized(turnLock) {
            val now = turn?.takeIf { it.line.utteranceId == utteranceId }
            if (now == null && utteranceId in waitingIds) cancelledIds += utteranceId
            now
        } ?: return
        end(speaking, saidToTheEnd = false)
        silence()
    }

    fun destroy() {
        generation.incrementAndGet()
        inFlightCall?.cancel()
        scope.cancel()
        // The queue is gone: a line of her mind's on it is never said, and her mind is not left waiting.
        mindLines.values.forEach { it.complete(false) }
        herLane?.release()
        ownVoice?.release()
        packVoice?.release()
        tts?.shutdown()
        tts = null
        synchronized(playerLock) { releasePlayerLocked() }
    }

    private companion object {
        /** The model this engine has always asked for; a setting can name another. */
        const val DEFAULT_ELEVENLABS_MODEL = "eleven_monolingual_v1"
        const val CLIP_PREFIX = "elevenlabs_"
        const val CLIP_SUFFIX = ".mp3"
        const val ELEVENLABS_CALL_SECONDS = 6L

        const val LONGEST_MIC_HOLD_MILLIS = 60_000L

        // Well under the engine's own limit, so that the time allowed for one piece
        // stays close to the time it takes to say.
        const val LOCAL_PIECE_CHARS = 1000

        /** The longest a piece of [spoken] length can take to say, with room to spare. */
        fun longestFor(spoken: String): Long = (10_000L + spoken.length * 150L).coerceAtMost(5 * 60_000L)
    }
}
