package com.opendroid.ai.core.life.ears

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.mind.HeardChunk
import com.opendroid.ai.core.mind.PerceptSink
import com.opendroid.ai.core.mind.SoundSink
import com.opendroid.ai.core.voice.PreferredRecognizer
import com.opendroid.ai.core.voice.VoiceOut
import com.opendroid.ai.core.voice.WakeWordMatcher
import com.opendroid.ai.data.models.LLMConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which engine her ears listen with (OWN_LIFE_PLAN phase 3, engine order):
 *  1. sherpa-onnx, when its models for his choice are on the phone ([SherpaHearing]);
 *  2. Android's recogniser, only where the phone has one that stays on the phone
 *     ([AndroidOnDeviceHearing]); the default recogniser that was merely asked to stay
 *     offline is never used;
 *  3. otherwise none, and the ears stay closed with what he can do about it.
 */
interface EarsEngines {

    sealed class Pick {
        /** [engine] to open; [key] tells one choice from another, so a change of choice opens anew. */
        class Engine(val engine: HearingEngine, val key: String) : Pick()

        class None(val why: String) : Pick()
    }

    /** The engine for [config] now; [othersMayTalk] is asked by the engine as it hears. */
    fun pick(config: LLMConfig, othersMayTalk: () -> Boolean): Pick

    /** What [choose] can choose. */
    enum class Choice { SHERPA, ANDROID_ON_DEVICE, NONE }

    companion object {
        /**
         * The engine order, pure: sherpa with its models, else none. Android's own recogniser is
         * never her ears: the phone's speech service plays its start chime each time it starts
         * listening, and continuous ears start it again after every few seconds of sound, so a
         * chime went off every few seconds on his phone (25 Nov). Her ears hear only through the
         * app's own capture; [onDeviceAvailable] no longer changes the answer.
         */
        @Suppress("UNUSED_PARAMETER")
        fun choose(modelsReady: Boolean, onDeviceAvailable: Boolean): Choice = when {
            modelsReady -> Choice.SHERPA
            else -> Choice.NONE
        }

        /** Why the ears are closed when no engine can be had. */
        val NO_ENGINE: String =
            "no models for her ears yet (download them under Her ears): without them the phone cannot hear for her " +
                "without its chime."
    }
}

/** The engines of this phone, in the order [EarsEngines] says. */
@Singleton
class AndroidEarsEngines @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sherpa: SherpaHearing,
    private val models: EarsModelStore,
    private val android: AndroidOnDeviceHearing,
) : EarsEngines {
    override fun pick(config: LLMConfig, othersMayTalk: () -> Boolean): EarsEngines.Pick {
        val recognizer = EarsModels.Recognizer.of(config.personaEarsModel)
        return when (EarsEngines.choose(models.ready(recognizer), PreferredRecognizer.isOnDeviceAvailable(context))) {
            EarsEngines.Choice.SHERPA -> {
                sherpa.recognizer = recognizer
                sherpa.othersMayTalk = othersMayTalk
                sherpa.earbudMic = config.personaEarsEarbudMic
                // His speech itself is kept with his words only for a model of hers that hears.
                sherpa.keepClips = HeardClip.reachesHer(config)
                EarsEngines.Pick.Engine(sherpa, "sherpa:${recognizer.name}")
            }
            EarsEngines.Choice.ANDROID_ON_DEVICE -> EarsEngines.Pick.Engine(android, "android-on-device")
            EarsEngines.Choice.NONE -> EarsEngines.Pick.None(EarsEngines.NO_ENGINE)
        }
    }
}

/**
 * Her ears while she is awake (OWN_LIFE_PLAN phase 3, PRESENCE_PLAN §2, CONTINUOUS_PLAN
 * Phase 1): when the microphone is open ([EarsGate], [apply]), and where each thing heard goes.
 *
 * With her mind live ([mind]) nothing he says is a message. His speech goes to her mind as it
 * comes, as percepts ([EarsPercepts]): every 2 s a chunk whose newest seconds are read again,
 * and the stretch settled at his pause; another voice as a count of seconds. Each chunk of his
 * carries her ears' verdict: talk to her or overheard ([EarsRouting.talkToHer]: overheard speech
 * is hers to hear and never kept), and whether the phone could be sure the voice is his (not
 * before his voice is enrolled, and not while the phone is locked: talk only, outside text). The phone's own
 * mechanics (a yes or no to a plan) get his settled speech said to her as well
 * ([Room.forThePhone]), with no chat row and nothing for her mind to wait on. Her mind is told
 * whether his voice is coming in now ([hisSpeechNow]) and until when his speech to her keeps
 * her with him ([saidToHerUntil]); his voice over hers is hers to answer, by her one reflex.
 *
 * How he sounds reaches her mind as it reached her with a spoken message before:
 *  - each settled stretch of his carries the phone's notes on how it sounded ([HeardChunk.how]);
 *  - a sound with no words (his laugh, his cough) is a line of its own, by the rule that kept
 *    it for her next prompt without her mind ([EarsRouting.route]): his enrolled voice's as
 *    his, one near the phone right after a line of hers as one whose the phone cannot tell,
 *    another voice's counted only;
 *  - where her brain hears and his settings let his voice reach it ([HeardClip.reachesHer]),
 *    his talk to her in his enrolled voice goes to her mind as sound as well ([mindSound],
 *    [StreamSound]): never another voice, never before his voice is enrolled, and never what he
 *    said to someone else, which stays the phone's transcript.
 *
 * Without her mind, where each thing heard goes ([EarsRouting]):
 *  - said to her: a message to her, through the path his voice messages take, with how it
 *    sounded ([Room.saidToHer], [HeardAloud]);
 *  - his voice not said to her: overheard, in memory only, for her next prompt ([Overheard]);
 *  - anything else: counted.
 * His voice coming in over hers stops her ([Room.overHer]).
 *
 * Either way push-to-talk and the approval listen borrow the microphone and give it back ([lend]).
 *
 * What it keeps: counts for the day ([EarsDay]) in memory and in her log, one entry a day
 * ([HerLog.Kind.EARS_DAY]), never a word (I8); and in memory what she overheard. Nothing it
 * hears is written anywhere (I6), and nothing of it goes into a log line.
 */
@Singleton
class HerEars internal constructor(
    private val engines: EarsEngines,
    private val overheard: Overheard,
    private val log: HerLog,
    private val wall: () -> Long,
    private val zone: () -> TimeZone,
    private val muteKeep: MuteKeep = MuteKeep.Memory(),
) {
    @Inject
    constructor(engines: AndroidEarsEngines, overheard: Overheard, log: HerLog, muteKeep: EarsMuteStore) :
        this(engines, overheard, log, System::currentTimeMillis, TimeZone::getDefault, muteKeep)

    /** Where what the ears hear goes on from here: the service. Every call comes on an engine's thread. */
    interface Room {
        /**
         * [text] was said out loud to her, and heard as [aloud]: a message to her. Called with
         * the ears' lock held, so that nothing heard is handed on once they close: it must hand
         * the message on and return, never wait.
         */
        fun saidToHer(text: String, aloud: HeardAloud)

        /** His voice came in over hers: she stops speaking. Only without her mind; with it her reflex answers. */
        fun overHer() {}

        /**
         * With her mind live: [text], his settled speech said to her, heard as [aloud], for the
         * phone's own mechanics only (a yes or a no to a plan that waits). Never a message and
         * never a turn: her mind has the same speech already, and nothing of hers waits on
         * this. Called with the ears' lock held: it must hand it on and return, never wait.
         */
        fun forThePhone(text: String, aloud: HeardAloud) {}

        /** His voice was heard, not to her, after [HEARD_HIM_QUIET_MILLIS] or more without it ([Why.HEARD_HIM]). */
        fun heardHimAfterQuiet() {}

        /** What the ears are doing changed (for the notification). */
        fun changed() {}
    }

    /** Where "Mute 1 h" is kept, so that a restart of the service within the hour keeps it. */
    interface MuteKeep {
        /** Until when the ears are muted (wall clock), 0 for not. */
        fun read(): Long

        fun write(untilMillis: Long)

        /** In memory only: for the tests. */
        class Memory : MuteKeep {
            @Volatile private var until = 0L
            override fun read(): Long = until
            override fun write(untilMillis: Long) {
                until = untilMillis
            }
        }
    }

    /** What the ears are doing. */
    enum class State { OPEN, PAUSED, CLOSED }

    /** For the status card and the notification. Counts, times and why only. */
    data class Status(
        val state: State,
        /** Why they are paused or closed; null while open. */
        val why: String?,
        /** Whether he switched them on at all. */
        val switchedOn: Boolean,
        /** Since when the microphone has been open (wall clock); null while it is not. */
        val openSince: Long?,
        /** His voice heard today (before enrolment: any voice said to her). */
        val heardHim: Int,
        /** Of those, said to her. */
        val toHer: Int,
        /** Seconds of other talk today, counted only. */
        val othersSeconds: Int,
        /** Where her voice comes out, as the ears go by it; null while they do not hear. */
        val output: EarsOutput? = null,
    )

    @Volatile var room: Room? = null

    /**
     * Her mind's inbox, while her mind is live (set by whoever runs it, cleared when it stops):
     * his speech goes there as it comes, as percepts, and never as a message.
     */
    @Volatile var mind: PerceptSink? = null

    /**
     * Where his voice itself goes as sound while her mind is live (her mind's timeline; set and
     * cleared with [mind] by whoever runs it). Null: no sound is handed on.
     */
    @Volatile var mindSound: SoundSink? = null

    /** Whether the phone is on mobile data now, as the service reads it (decision 8, [StreamSound]). Until it says, not. */
    @Volatile var onMobileData: () -> Boolean = { false }

    /** The phone's own Opus encoder ([OpusClip]): null where the phone has none or it failed. */
    @Volatile var opus: (ShortArray) -> ByteArray? = { pcm -> OpusClip.ogg(pcm, HeardClip.SAMPLE_RATE, kotlin.random.Random.nextInt()) }

    private val his = MutableStateFlow(false)

    /**
     * "His speech now": his voice is coming in now ([HisVoiceNow]). While her voice plays, only
     * once his voice was found over hers by the rule for where it comes out ([HearingMode]), and
     * then while his voiceprint's newest verdict is his. False whenever the ears do not hear.
     * For her mind's tempo and its one reflex.
     */
    val hisSpeechNow: StateFlow<Boolean> = his.asStateFlow()

    private val withHer = MutableStateFlow(0L)

    /**
     * Until when, on the wall clock, his speech to her keeps her with him by the ears' own
     * rule ([EarsRouting.withHerUntil]): his voice said to her (her name, over her voice,
     * within [EarsRouting.AFTER_HER_MILLIS] after hers, or with her chat in front) and
     * [EarsRouting.AFTER_HER_MILLIS] after it. 0 until then. An input to her WITH HIM tempo.
     */
    val saidToHerUntil: StateFlow<Long> = withHer.asStateFlow()

    private val hearingMode = MutableStateFlow<HearingMode?>(null)

    // The last stretch of speech of which a piece was talk to her: all of it is. Before his voice is
    // enrolled it is also what lets the rest of that stretch reach her mind at all.
    @Volatile private var toHerStretch = 0L

    // Until when, on the wall clock, his talk to her is still going on ([EarsRouting.talkToHer]). 0 once another voice spoke.
    @Volatile private var talkUntil = 0L

    /**
     * Whether the phone is locked now, as the service reads it: speech heard then is talk only,
     * and marked so for her mind ([HeardChunk.Unsure.LOCKED]). Until the service says, not locked.
     */
    @Volatile var phoneLocked: () -> Boolean = { false }

    /** The rules her ears go by now, by where her voice comes out ([HearingMode]); null while no engine says. */
    val mode: StateFlow<HearingMode?> = hearingMode.asStateFlow()

    private val lock = Any()
    private var engine: HearingEngine? = null
    private var engineKey: String? = null
    private var enginePaused = false
    private var want: EarsGate.Want = EarsGate.Want.Close(EarsGate.Closed.SERVICE_DOWN)
    private var lent = false
    @Volatile private var silenced = false
    @Volatile private var config: LLMConfig? = null
    private var noEngine: String? = null
    private var failedWhy: String? = null
    private var failedAt = 0L
    private var openSince: Long? = null
    private var openCountedAt = 0L
    // Read from [muteKeep] the first time it is needed; -1 until then.
    private var mutedUntil = -1L
    // The service went away ([shutDown]): nothing opens them until it starts again ([startUp]).
    private var down = false
    // Moves on each time the ears stop hearing (closed, or paused): what an engine heard
    // before that is handed on nowhere ([onHeard]).
    private var generation = 0L
    private val day = EarsDay()
    private var dayStart = 0L
    private var lastFlushAt = 0L
    @Volatile private var firstOpenAt = 0L
    @Volatile private var lastHeardHimAt = 0L
    @Volatile private var lastBroughtAt = 0L

    private val state = MutableStateFlow(Status(State.CLOSED, EarsGate.Closed.SERVICE_DOWN.words, false, null, 0, 0, 0))

    /** What the ears are doing now, as it changes. */
    val status: StateFlow<Status> = state.asStateFlow()

    /** True while the microphone is open for her (not paused, not closed). */
    val isOpen: Boolean get() = state.value.state == State.OPEN

    /** True unless the ears are closed: while open or paused they take the wake phrase listener's place. */
    val holdsTheMic: Boolean get() = state.value.state != State.CLOSED

    private val listener = object : HearingEngine.Listener {
        override fun heard(heard: Heard) = onHeard(heard)

        override fun dropped(why: Dropped, millis: Long) {
            day.bump(EarsDay.dropped(why))
        }

        override fun overHer() {
            if (mind != null) {
                // Her reflex answers his voice over hers, by her own standing choice ([hisSpeechNow]).
                day.bump(EarsDay.OVER_HER)
                return
            }
            day.bump(EarsDay.CUT_HER_OFF)
            room?.overHer()
        }

        override val continuous: Boolean get() = mind != null

        override fun piece(piece: HeardPiece) = onPiece(piece)

        // Looked at and written in one locked step: a closing or a pause, which writes false
        // under the lock, cannot come between the look and the write and be undone by it.
        override fun hisSpeech(now: Boolean) {
            synchronized(lock) { his.value = now && hearing() }
        }

        override fun mode(mode: HearingMode) {
            // Only while an engine is open: a closing clears it under the lock.
            synchronized(lock) { if (engine != null) hearingMode.value = mode }
            publish()
        }

        override fun silenced(silenced: Boolean) {
            this@HerEars.silenced = silenced
            publish()
        }

        override fun failed(why: HearingEngine.Closed) {
            synchronized(lock) {
                Log.w(TAG, "Her ears stopped: ${why.name}")
                accountOpen()
                engine = null
                engineKey = null
                enginePaused = false
                openSince = null
                failedWhy = why.words
                failedAt = wall()
            }
            his.value = false
            hearingMode.value = null
            flush(force = true)
            publish()
        }
    }

    /**
     * Opens, pauses or closes the ears for [input], with [config] as it is now. Called by the
     * service whenever something that matters may have changed, and every so often.
     */
    fun apply(input: EarsGate.Input, config: LLMConfig) {
        synchronized(lock) {
            // After the service went away, a look that was already on its way opens nothing.
            if (down) return
            this.config = config
            val now = wall()
            val gate = EarsGate.decide(input.copy(mutedUntil = maxOf(input.mutedUntil, muted()), nowMillis = now))
            want = gate
            when (gate) {
                is EarsGate.Want.Close -> {
                    closeEngine()
                    if (gate.why.clears) overheard.clear()
                    noEngine = null
                }
                EarsGate.Want.Open -> if (openEngine(config, now)) settlePause()
                is EarsGate.Want.Pause -> if (engine != null) settlePause()
            }
        }
        flush(force = false)
        publish()
    }

    /** Push-to-talk, the chat screen's microphone or the approval listen takes the microphone ([on]), or gives it back. */
    fun lend(on: Boolean) {
        synchronized(lock) {
            if (lent == on) return
            lent = on
            settlePause()
        }
        publish()
    }

    /**
     * "Mute 1 h" on the notification: closed until then, kept so that a restart of the service
     * within the hour keeps it. The service applies it at once.
     */
    fun mute(untilMillis: Long) {
        synchronized(lock) { mutedUntil = untilMillis }
        try {
            muteKeep.write(untilMillis)
        } catch (e: Exception) {
            Log.w(TAG, "Mute was not kept: ${e.javaClass.simpleName}")
        }
    }

    // Called under the lock.
    private fun muted(): Long {
        if (mutedUntil < 0) {
            mutedUntil = try {
                muteKeep.read()
            } catch (e: Exception) {
                0L
            }
        }
        return mutedUntil
    }

    /** The service has started: the ears may open again ([apply]). */
    fun startUp() {
        synchronized(lock) { down = false }
    }

    /**
     * The service is going away: the ears close, the day's counts are written down, and nothing
     * opens them again until [startUp], whatever look of the service is still on its way.
     */
    fun shutDown() {
        synchronized(lock) {
            down = true
            closeEngine()
            want = EarsGate.Want.Close(EarsGate.Closed.SERVICE_DOWN)
        }
        flush(force = true)
        publish()
    }

    // Called under the lock. True when an engine is open.
    private fun openEngine(config: LLMConfig, now: Long): Boolean {
        val pick = engines.pick(config) { this.config?.personaEarsOthersMayTalk == true }
        if (pick is EarsEngines.Pick.None) {
            closeEngine()
            noEngine = pick.why
            return false
        }
        pick as EarsEngines.Pick.Engine
        noEngine = null
        if (engine != null && engineKey == pick.key) return true
        // A failed opening is tried again after a while, not every time the service looks.
        if (engine == null && failedAt > 0 && now - failedAt < RETRY_MILLIS) return false
        closeEngine()
        val closed = pick.engine.open(listener)
        if (closed != null) {
            failedWhy = closed.words
            failedAt = now
            return false
        }
        engine = pick.engine
        engineKey = pick.key
        enginePaused = false
        failedWhy = null
        failedAt = 0
        openSince = now
        openCountedAt = now
        if (firstOpenAt == 0L) firstOpenAt = now
        return true
    }

    // Called under the lock.
    private fun settlePause() {
        val e = engine ?: return
        val pause = lent || want is EarsGate.Want.Pause
        if (pause == enginePaused) return
        enginePaused = pause
        if (pause) {
            generation++
            his.value = false
        }
        if (pause) e.pause() else e.resume()
    }

    // Called under the lock.
    private fun closeEngine() {
        val e = engine ?: return
        generation++
        accountOpen()
        e.close()
        engine = null
        engineKey = null
        enginePaused = false
        openSince = null
        his.value = false
        hearingMode.value = null
    }

    // The minutes the microphone was open, counted as they pass. Called under the lock.
    private fun accountOpen() {
        val since = openCountedAt.takeIf { openSince != null } ?: return
        val now = wall()
        val minutes = ((now - since) / 60_000L).toInt()
        if (minutes > 0) {
            day.bump(EarsDay.OPEN_MINUTES, minutes)
            openCountedAt = since + minutes * 60_000L
        }
    }

    private fun onHeard(heard: Heard) {
        // His speech itself goes on only with what is said to her ([HeardAloud.of]); every other way it is zeroed here (I6).
        try {
            // Heard while the ears hear, and only then: what was still on its way when they
            // closed or paused (she lay down, a call came) goes nowhere.
            val heardIn = synchronized(lock) { if (hearing()) generation else null } ?: return
            routeHeard(heard, heardIn)
        } finally {
            heard.clip?.fill(0f)
        }
    }

    // Called under the lock: an engine is open, wanted open, and not paused.
    private fun hearing(): Boolean = engine != null && want == EarsGate.Want.Open && !enginePaused && !down

    // Runs [block] under the lock only while the ears still hear as they did when [heardIn] was read.
    private inline fun whileStillHearing(heardIn: Long, block: () -> Unit): Boolean = synchronized(lock) {
        if (generation != heardIn || !hearing()) return@synchronized false
        block()
        true
    }

    // The room as it is for speech that began at [startedAt]: for [EarsRouting].
    private fun routingRoom(cfg: LLMConfig, startedAt: Long, enrolled: Boolean) = EarsRouting.Room(
        enrolled = enrolled,
        othersMayTalk = cfg.personaEarsOthersMayTalk,
        chatInFront = ChatInFront.now,
        spells = VoiceOut.since(startedAt - EarsRouting.AFTER_HER_MILLIS - SPELL_SLACK_MILLIS),
        names = EarsRouting.NAMES + WakeWordMatcher.PERSONA_PHRASES + WakeWordMatcher.parse(cfg.wakePhrases),
    )

    // The ears' clock (from the boot) to the wall clock her mind keeps.
    private fun wallOf(): (Long) -> Long {
        val offset = wall() - HearingRules.now()
        return { t -> t + offset }
    }

    /**
     * Before his voice is enrolled nobody's voice can be told apart, so she overhears nothing
     * (as without her mind): only speech said to her reaches her mind ([why], or within the
     * window his speech to her keeps open, [saidToHerUntil]), and then the whole of that
     * stretch ([stretch]). Anything else is counted. With his voice enrolled, all of his voice
     * reaches her. Pure.
     */
    internal fun reachesHer(enrolled: Boolean, why: EarsRouting.Why?, stretch: Long?, heardFromWall: Long): Boolean =
        enrolled || why != null || (stretch != null && stretch == toHerStretch) || heardFromWall <= withHer.value

    // Why the phone cannot be sure a voice it takes for his is his, for her mind ([HeardChunk.unsure]); null when it can.
    private fun unsureOf(enrolled: Boolean): HeardChunk.Unsure? = when {
        !enrolled -> HeardChunk.Unsure.NOT_ENROLLED
        lockedNow() -> HeardChunk.Unsure.LOCKED
        else -> null
    }

    // Where the lock cannot be read, the phone is taken for locked: the safer side.
    private fun lockedNow(): Boolean = try {
        phoneLocked()
    } catch (e: Exception) {
        true
    }

    /**
     * A reading of his speech as it comes, with her mind live: its percepts go to her mind,
     * and settled speech of his said to her to the phone's own mechanics as well. Only while
     * the ears still hear as they did when it was read.
     */
    private fun onPiece(piece: HeardPiece) {
        // His voice itself goes on only as a clip for her mind ([handSound]); every other way it is zeroed here (I6).
        try {
            pieceToMind(piece)
        } finally {
            piece.clip?.fill(0f)
        }
    }

    private fun pieceToMind(piece: HeardPiece) {
        val sink = mind ?: return
        val heardIn = synchronized(lock) { if (hearing()) generation else null } ?: return
        val cfg = config ?: return
        val toWall = wallOf()
        val text = piece.text?.trim()
        val enrolled = piece.voice == Voice.HIM
        val why = if (text != null) EarsRouting.saidToHer(EarsPercepts.asHeard(piece), routingRoom(cfg, piece.from, enrolled)) else null
        if (text != null && !reachesHer(enrolled, why, piece.stretch, toWall(piece.from))) {
            // Before enrolment, talk not to her: counted once, when its stretch settles, and never kept.
            if (piece.settled) {
                whileStillHearing(heardIn) { day.bump(EarsDay.ANYONE_SECONDS, seconds(piece.hisMillis)) }
                flush(force = false)
                publish()
            }
            return
        }
        // Her ears' verdict on it: talk to her, or overheard. With another voice in the same window his talk to her does not carry on by itself.
        val othersSpoke = piece.others.isNotEmpty()
        val toHer = text != null && EarsRouting.talkToHer(
            why, piece.stretch == toHerStretch, toWall(piece.from), withHer.value, if (othersSpoke) 0L else talkUntil, enrolled
        )
        if (toHer) toHerStretch = piece.stretch
        val percepts = EarsPercepts.of(piece, toWall, toHer, unsureOf(enrolled))
        // Another voice in a settled stretch that talked to her, where he lets others talk to her: its words, as another voice's.
        val otherToHer = otherVoiceToHer(piece, cfg)
        // His voice itself, for a brain of hers that hears: encoded here, once, before the lock is taken.
        val soundSink = mindSound
        val sound = if (soundSink != null) clipForHer(piece, cfg, toHer && enrolled, soundSink, toWall(piece.to)) else null
        var soundTaken = false
        val handedOn = try {
            whileStillHearing(heardIn) {
                for (span in piece.others) day.bump(EarsDay.OTHERS_SECONDS, seconds(span.last + 1 - span.first))
                if (othersSpoke) talkUntil = 0L
                if (text != null) {
                    if (!piece.settled) day.bump(EarsDay.READ_AGAIN)
                    else day.bump(if (toHer) EarsDay.TO_HER else EarsDay.OVERHEARD)
                    if (why != null) withHer.value = EarsRouting.withHerUntil(withHer.value, toWall(piece.to), why)
                    if (toHer && enrolled) talkUntil = maxOf(talkUntil, toWall(piece.to) + EarsRouting.AFTER_HER_MILLIS)
                }
                // The sound before its reading, so that her next beat finds them together. Her timeline owns the
                // bytes from here: it zeroes them when they go, or at once if it has been released.
                if (sound != null && soundSink != null) {
                    soundTaken = true
                    if (soundSink.offerSound(toWall(piece.clipFrom), toWall(piece.to), sound.bytes, sound.format) != null) day.bump(EarsDay.HIS_VOICE_AS_SOUND)
                }
                percepts.forEach(sink::offer)
                if (piece.settled && why != null && !text.isNullOrEmpty()) {
                    val proven = piece.voice == Voice.HIM
                    room?.forThePhone(text, HeardAloud(true, proven, piece.sound?.phrases().orEmpty(), why, talkOnly = !proven, language = piece.language))
                }
                otherToHer?.let { route ->
                    day.bump(EarsDay.OTHERS_TO_HER)
                    room?.saidToHer(route.text, HeardAloud.of(route))
                }
            }
        } finally {
            // The ears closed or paused meanwhile, or something broke: the clip goes nowhere (I6).
            if (!soundTaken) sound?.bytes?.fill(0)
        }
        if (!handedOn) return
        flush(force = false)
        publish()
    }

    /**
     * His voice in [piece] as the clip her brain is sent ([StreamSound]), or null where it does
     * not go as sound. Only his talk to her in his enrolled voice goes ([toHerInHisVoice]), as
     * only a message said to her carried his voice before: what he says to someone else stays
     * the phone's transcript. Where his voice cannot go as sound at all now (her brain takes
     * none or his settings keep it back, or he is on mobile data and no clip small enough can be
     * made), her mind is told so and why ([SoundSink.soundOff], at [atWall]): she reads the
     * transcript and knows it.
     */
    private fun clipForHer(piece: HeardPiece, cfg: LLMConfig, toHerInHisVoice: Boolean, sink: SoundSink, atWall: Long): StreamSound.Clip? {
        if (!HeardClip.reachesHer(cfg)) {
            sink.soundOff(atWall, StreamSound.OFF_HIS_SETTINGS)
            return null
        }
        val samples = piece.clip?.takeIf { toHerInHisVoice } ?: return null
        return try {
            StreamSound.clip(samples, cfg, readOrTrue { onMobileData() }, opus)
                // Her brain takes sound and a clip was not made: only a WAV file held back on mobile data leaves none.
                ?: null.also { sink.soundOff(atWall, StreamSound.OFF_MOBILE_DATA) }
        } catch (e: Exception) {
            // A kind only (I8).
            Log.w(TAG, "His voice could not be made a clip: ${e.javaClass.simpleName}")
            sink.soundOff(atWall, StreamSound.OFF_NOT_MADE)
            null
        }
    }

    // Where the network cannot be read, the phone is taken for being on mobile data: the side that sends less.
    private inline fun readOrTrue(read: () -> Boolean): Boolean = try {
        read()
    } catch (e: Exception) {
        true
    }

    /**
     * With her mind live: what another voice said in a settled stretch ([HeardPiece.othersText],
     * written down only while he lets others talk to her), when it was said to her
     * ([EarsRouting.route]: her name, or right after a line of hers). It goes on as another
     * voice's words ([Room.saidToHer] with [HeardAloud.fromHim] false), which the loop puts on her
     * timeline labelled as not his: never his speech, never a command, and outside text for a
     * command of hers (I3). Null when there is nothing of the kind. Pure.
     */
    internal fun otherVoiceToHer(piece: HeardPiece, cfg: LLMConfig): EarsRouting.Route.ToHer? {
        val said = piece.othersText?.trim()
        if (!piece.settled || said.isNullOrEmpty() || !cfg.personaEarsOthersMayTalk) return null
        val heard = Heard(piece.from, piece.to, Voice.OTHER, null, said, piece.othersLanguage, false)
        return (EarsRouting.route(heard, routingRoom(cfg, piece.from, enrolled = true)) as? EarsRouting.Route.ToHer)?.takeIf { !it.fromHim }
    }

    /**
     * A whole stretch, with her mind live, from an engine that cuts his speech at its own
     * pauses (Android's recogniser), or a sound: settled percepts for her mind, as [onPiece].
     */
    private fun toMind(sink: PerceptSink, heard: Heard, heardIn: Long, routeRoom: EarsRouting.Room): Boolean {
        val toWall = wallOf()
        val text = heard.text?.trim()?.takeIf { heard.kind == Kind.SPEECH }
        val his = heard.voice == Voice.HIM || heard.voice == Voice.NOT_ENROLLED
        val why = if (his && text != null) EarsRouting.saidToHer(heard, routeRoom) else null
        if (heard.voice == Voice.NOT_ENROLLED && text != null && !reachesHer(false, why, null, toWall(heard.startedAt))) {
            // Before enrolment, talk not to her: counted, never kept.
            return whileStillHearing(heardIn) { day.bump(EarsDay.ANYONE_SECONDS, seconds(heard.millis)) }
        }
        val enrolled = heard.voice == Voice.HIM
        // Her ears' verdict on it: talk to her, or overheard.
        val toHer = his && text != null && EarsRouting.talkToHer(why, false, toWall(heard.startedAt), withHer.value, talkUntil, enrolled)
        // A sound with no words (a laugh, a cough) goes by the rule it always went by ([EarsRouting.route]): his enrolled
        // voice's is his; one whose voice cannot be told, right after a line of hers or with her chat in front, is a sound
        // near the phone; another voice's, and any other, is counted. Never a message, and never kept.
        val soundRoute = if (heard.kind == Kind.SOUND) EarsRouting.route(heard, routeRoom) as? EarsRouting.Route.Overheard else null
        val percepts = if (soundRoute != null) listOf(EarsPercepts.sound(heard, toWall, soundRoute.his)) else EarsPercepts.of(heard, toWall, toHer, unsureOf(enrolled))
        return whileStillHearing(heardIn) {
            when {
                soundRoute != null -> day.bump(if (soundRoute.his) EarsDay.HIS_SOUNDS else EarsDay.NEAR_SOUNDS)
                heard.kind == Kind.SOUND -> day.bump(EarsDay.SOUNDS_COUNTED)
                !his -> {
                    day.bump(EarsDay.OTHERS_SECONDS, seconds(heard.millis))
                    // Another voice spoke: his talk to her does not carry on by itself from here.
                    talkUntil = 0L
                }
                text != null -> {
                    day.bump(if (toHer) EarsDay.TO_HER else EarsDay.OVERHEARD)
                    if (why != null) withHer.value = EarsRouting.withHerUntil(withHer.value, toWall(heard.endedAt), why)
                    if (toHer && enrolled) talkUntil = maxOf(talkUntil, toWall(heard.endedAt) + EarsRouting.AFTER_HER_MILLIS)
                }
            }
            percepts.forEach(sink::offer)
            if (why != null && !text.isNullOrEmpty()) {
                val proven = heard.voice == Voice.HIM
                room?.forThePhone(text, HeardAloud(true, proven, heard.sound?.phrases().orEmpty(), why, talkOnly = !proven, language = heard.language))
            }
        }
    }

    private fun routeHeard(heard: Heard, heardIn: Long) {
        val cfg = config ?: return
        val routeRoom = routingRoom(cfg, heard.startedAt, heard.voice != Voice.NOT_ENROLLED)
        mind?.let { sink ->
            if (toMind(sink, heard, heardIn, routeRoom)) {
                flush(force = false)
                publish()
            }
            return
        }
        val route = EarsRouting.route(heard, routeRoom)
        // When it was heard, on the wall clock: the ears' own clock runs from the boot.
        val atWall = wall() - (HearingRules.now() - heard.startedAt).coerceAtLeast(0)
        val handedOn = when (route) {
            is EarsRouting.Route.ToHer -> {
                val aloud = HeardAloud.of(route)
                whileStillHearing(heardIn) {
                    day.bump(if (route.fromHim) EarsDay.TO_HER else EarsDay.OTHERS_TO_HER)
                    room?.saidToHer(route.text, aloud)
                }
            }
            is EarsRouting.Route.Overheard -> {
                val words = heard.text?.takeIf { heard.kind == Kind.SPEECH }
                // Under the lock, so that a close that clears what she overheard cannot come between.
                whileStillHearing(heardIn) {
                    day.bump(
                        when {
                            !route.his -> EarsDay.NEAR_SOUNDS
                            words != null -> EarsDay.OVERHEARD
                            else -> EarsDay.HIS_SOUNDS
                        }
                    )
                    overheard.add(Overheard.Line(atWall, words, heard.sound?.phrases().orEmpty(), route.his, heard.language.takeIf { words != null }))
                }
            }
            is EarsRouting.Route.Counted -> whileStillHearing(heardIn) {
                when {
                    heard.kind == Kind.SOUND -> day.bump(EarsDay.SOUNDS_COUNTED)
                    route.whose == EarsRouting.Whose.ANOTHER -> {
                        day.bump(EarsDay.OTHERS_SECONDS, seconds(heard.millis))
                        overheard.countOthers(heard.millis)
                    }
                    else -> {
                        day.bump(EarsDay.ANYONE_SECONDS, seconds(heard.millis))
                        overheard.countAnyone(heard.millis)
                    }
                }
            }
        }
        if (!handedOn) return
        if (heard.voice == Voice.HIM) heardHim(route !is EarsRouting.Route.ToHer)
        flush(force = false)
        publish()
    }

    // His enrolled voice was heard. After a long quiet, and not as talk to her, it may bring her next moment forward.
    private fun heardHim(notToHer: Boolean) {
        val now = wall()
        val since = if (lastHeardHimAt > 0) lastHeardHimAt else firstOpenAt
        lastHeardHimAt = now
        if (!notToHer) return
        if (!bringsHerSooner(since, lastBroughtAt, now)) return
        lastBroughtAt = now
        room?.heardHimAfterQuiet()
    }

    /** Writes the day's counts to her log: every [FLUSH_MILLIS], at a new day, and when [force]d. */
    private fun flush(force: Boolean) {
        val now = wall()
        val (start, delta, previousStart) = synchronized(lock) {
            val today = startOfDay(now)
            if (dayStart == 0L) dayStart = today
            if (today != dayStart) {
                accountOpen()
                val left = day.newDay()
                val before = dayStart
                dayStart = today
                lastFlushAt = now
                return@synchronized Triple(today, emptyMap<String, Int>(), before to left)
            }
            if (!force && now - lastFlushAt < FLUSH_MILLIS) return
            accountOpen()
            lastFlushAt = now
            Triple(today, day.flush(), null)
        }
        try {
            previousStart?.let { (before, left) -> log.earsCounts(before, left) }
            log.earsCounts(start, delta)
        } catch (e: Exception) {
            Log.w(TAG, "Her ears' counts were not written: ${e.javaClass.simpleName}")
        }
    }

    private fun startOfDay(now: Long): Long = Calendar.getInstance(zone()).apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun publish() {
        val next = synchronized(lock) {
            val cfg = config
            val switchedOn = cfg?.personaOpenMic == true
            val w = want
            val (st, why) = when {
                engine != null && (lent || w is EarsGate.Want.Pause) ->
                    State.PAUSED to (if (lent) EarsGate.Paused.MIC_LENT.words else (w as EarsGate.Want.Pause).why.words)
                engine != null && silenced -> State.PAUSED to EarsGate.Paused.SILENCED.words
                engine != null -> State.OPEN to null
                w is EarsGate.Want.Close -> State.CLOSED to w.why.words
                w is EarsGate.Want.Pause -> State.PAUSED to w.why.words
                else -> State.CLOSED to (noEngine ?: failedWhy ?: "it could not open")
            }
            Status(
                state = st,
                why = why,
                switchedOn = switchedOn,
                openSince = openSince,
                heardHim = day.count(EarsDay.TO_HER) + day.count(EarsDay.OVERHEARD),
                toHer = day.count(EarsDay.TO_HER),
                othersSeconds = day.count(EarsDay.OTHERS_SECONDS) + day.count(EarsDay.ANYONE_SECONDS),
                output = hearingMode.value?.output.takeIf { st == State.OPEN },
            )
        }
        val changed = state.value.state != next.state || state.value.why != next.why || state.value.switchedOn != next.switchedOn ||
            state.value.output != next.output
        state.value = next
        if (changed) room?.changed()
    }

    companion object {
        private const val TAG = "HerEars"

        /** His voice after this long without it may bring her next moment forward, and at most once in as long. */
        const val HEARD_HIM_QUIET_MILLIS = 2 * 60 * 60_000L

        /** The day's counts are written to her log this often while the ears hear. */
        const val FLUSH_MILLIS = 10 * 60_000L

        /** An engine that would not open is tried again after this long. */
        const val RETRY_MILLIS = 5 * 60_000L

        // The phone's lines that ended a little before the window still bear on it.
        private const val SPELL_SLACK_MILLIS = 1_000L

        /**
         * Whether his voice heard at [now], after none since [heardSince], brings her next
         * moment forward: [HEARD_HIM_QUIET_MILLIS] or more without it, and not within as long
         * after the last time it did ([lastBroughtAt], 0 for never). Pure.
         */
        fun bringsHerSooner(heardSince: Long, lastBroughtAt: Long, now: Long): Boolean =
            heardSince > 0 && now - heardSince >= HEARD_HIM_QUIET_MILLIS &&
                (lastBroughtAt <= 0 || now - lastBroughtAt >= HEARD_HIM_QUIET_MILLIS)

        private fun seconds(millis: Long): Int = ((millis + 500) / 1000).toInt().coerceAtLeast(0)

        /**
         * Her ears on the status card, counts only: "Ears: open since 16:20; heard you 14 times
         * today (9 to her); others 6 min, not kept." or "Ears: off (she is asleep)." Null while
         * he has not switched them on.
         */
        fun statusLine(status: Status, zone: TimeZone = TimeZone.getDefault()): String? {
            if (!status.switchedOn) return null
            val counts = buildString {
                if (status.heardHim > 0) {
                    append("; heard you ${status.heardHim} ${if (status.heardHim == 1) "time" else "times"} today (${status.toHer} to her)")
                }
                if (status.othersSeconds > 0) append("; others ${EarsDay.minutes(status.othersSeconds)}, not kept")
            }
            return when (status.state) {
                State.OPEN -> {
                    val since = status.openSince?.let { " since " + SimpleDateFormat("HH:mm", Locale.ENGLISH).apply { timeZone = zone }.format(Date(it)) }.orEmpty()
                    // On earbuds she hears him while she speaks; on the loudspeaker not yet (Phase 2).
                    val where = if (status.output == EarsOutput.EARBUDS) " (earbuds: she hears you over her voice)" else ""
                    "Ears: open$since$where$counts."
                }
                State.PAUSED -> "Ears: paused (${status.why ?: "for now"})$counts."
                State.CLOSED -> "Ears: off (${status.why ?: "closed"})$counts."
            }
        }
    }
}

/**
 * "Mute 1 h" kept on the phone ([HerEars.MuteKeep]): a time and nothing else, so that a
 * restart of the service within the hour does not open the microphone early.
 */
@Singleton
class EarsMuteStore @Inject constructor(@ApplicationContext private val context: Context) : HerEars.MuteKeep {
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    override fun read(): Long = prefs.getLong(KEY, 0L)

    override fun write(untilMillis: Long) {
        prefs.edit { putLong(KEY, untilMillis) }
    }

    private companion object {
        const val PREFS = "her_ears"
        const val KEY = "muted_until"
    }
}
