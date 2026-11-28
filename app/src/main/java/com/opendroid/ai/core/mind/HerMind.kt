package com.opendroid.ai.core.mind

import android.util.Log
import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.persona.HerTurn
import com.opendroid.ai.core.voice.own.HerVoice
import com.opendroid.ai.core.voice.own.HerVoiceAhead
import com.opendroid.ai.core.voice.own.SpokenResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Her mind as one loop of beats (CONTINUOUS_PLAN §2.4): one actor, one inbox of percepts, one
 * generation of her stream in flight at a time (I14).
 *
 * Everything that happens reaches her through [sink]: his speech as it is heard, what her voice
 * actually got out, his typed messages, the phone, the results of her acts. Nothing here gathers
 * his speech into a message: each piece goes onto her timeline the moment it comes, and her next
 * beat takes everything new ([LiveTimeline.take]). Her beats start by the rules of [Tempo]: with
 * him they follow what happens, and the next starts the moment the last has ended, one in flight
 * (I14), so the only gap is her brain's own answer over the network (slower only when the
 * [Governor] says, for his money or the host's limits, and she is told). A beat that comes back
 * after more of his speech arrived is still hers and is kept as she wrote it.
 *
 * What she writes acts the moment it is written ([BeatParse.Stream]): a `say:`, a `cut: now` or a
 * `change:` is handed to her voice clause by clause as it streams, over him if he is talking, the
 * way a person talks over someone; a `ready:` is her own way to hold words for his pause, said the
 * moment he stops, until she replaces or clears it; `hold` keeps the floor; `change:` and `stop`
 * drop a line of hers that is still going. Her voice is [HerVoice]; the one reflex ([reflex]) only
 * ever fades it, at a word, when he talks over her and she wrote that her voice yields when talked
 * over, and she is told every time; a line she began over him is hers to go on with. No word
 * reaches her voice that her one model did not write.
 *
 * Nothing cuts a beat of hers short (HER_PRINCIPLES, "Nothing obliges her to answer or react"):
 * when he writes, talks or says her name while a beat is in flight, it reaches her the way it would
 * reach a person busy with a thought: at once, on her timeline, and her next beat comes as soon as
 * this one ends, with it in front of her. Whether she breaks off, finishes first or lets it be is
 * hers, written in that beat. A touch of his, the phone asking him something and every other event
 * of the phone's are only events, brought forward at their own rate. Nothing of the phone's waits
 * on her after a wake phrase of his: it listens for him at once. Only a fold of her window gives
 * way, to his voice, a message of his or her name in his voice ([foldGivesWay]): nothing of it is
 * folded, all of it stays in front of her, and she is told. Her side of her window holds only what
 * she wrote: the app writes no line there, not for a fold that gave way and not for a beat that did
 * not go through ([BeatPrompt.Window.Pair.unanswered]).
 *
 * Only one of her exists at any moment: a beat runs only with her turn ([HerTurn]), which every
 * other call of her model as her takes too (a step of an outing, her reply about his screen, her
 * notebook pass, a moment the old way). While one of those has it no beat starts, and her mind
 * never waits for it: her timeline goes on taking everything, and his voice or a message of his
 * asks her turn back from a call that gives way to him ([HerTurn.startle]); what she is busy with
 * of her own (a step of her outing had the old way, a pass) ends by itself and his words reach her
 * right after. While she is out on an outing of her own her stream goes on: its beats and the steps
 * of her outing take turns at her brain, never two at once. What ran outside her stream is told to
 * her at her next beat.
 *
 * Privacy: the timeline and the window are in memory only, and [stop] releases and zeroes them
 * (I6). Nothing here logs a word of hers or his (I8): [counts] holds numbers only, and they are
 * all that goes to her log ([logCounts]): at most every [COUNTS_LOG_EVERY_MILLIS] while her mind
 * runs, and once when it stops.
 */
class HerMind(
    private val link: MindLink,
    private val voice: HerVoice,
    val timeline: LiveTimeline,
    private val hisSpeechNow: StateFlow<Boolean>,
    private val self: MindSelf,
    private val body: MindBody,
    private val ledger: MindLedger,
    private val settings: suspend () -> MindSettings,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = TimeZone::getDefault,
    /** Wakes the phone for her next beat of her own time while it dozes ([MindAlarm]). */
    private val alarm: MindAlarm = MindAlarm.NONE,
    /** Her one turn: a beat has it while it runs, and no beat starts while another call of hers has it. */
    private val turn: HerTurn = HerTurn(),
    /** Where the line of her counts goes ([MindCounts.logLine]): her log. Numbers only (I8). */
    private val countsLog: (String) -> Unit = { Log.i(TAG, it) }
) {

    /**
     * Counts of what her mind did, for her log, his status card and tests. Numbers only (I8).
     * Her mind alone sets them ([start], and then her loop); anything else reads a copy ([snapshot]).
     */
    class Counts {
        /** When her mind was started ([start]); 0 until then. */
        val sinceMillis = AtomicLong()
        val beats = AtomicInteger()
        val listening = AtomicInteger()
        val failed = AtomicInteger()
        val compactions = AtomicInteger()
        val smallCompactions = AtomicInteger()
        val readySaid = AtomicInteger()
        val readyNotSaid = AtomicInteger()
        val cutsSaid = AtomicInteger()
        val cutsNotSaid = AtomicInteger()
        val trailOffs = AtomicInteger()
        val linesAloud = AtomicInteger()
        val linesToChat = AtomicInteger()
        val wokenByHim = AtomicInteger()
        val sleepLooks = AtomicInteger()
        val maxGapWhileHeTalksMillis = AtomicLong()

        /**
         * These numbers as they stand now, each read once: a copy that nothing changes afterwards.
         * Safe from any thread while her mind runs, his screen's among them: it waits for nothing
         * and hands out nothing of her mind but numbers.
         */
        fun snapshot(): MindCounts = MindCounts(
            sinceMillis = sinceMillis.get(),
            beats = beats.get(),
            listening = listening.get(),
            failed = failed.get(),
            compactions = compactions.get(),
            smallCompactions = smallCompactions.get(),
            readySaid = readySaid.get(),
            readyNotSaid = readyNotSaid.get(),
            cutsSaid = cutsSaid.get(),
            cutsNotSaid = cutsNotSaid.get(),
            trailOffs = trailOffs.get(),
            linesAloud = linesAloud.get(),
            linesToChat = linesToChat.get(),
            wokenByHim = wokenByHim.get(),
            sleepLooks = sleepLooks.get(),
            maxGapWhileHeTalksMillis = maxGapWhileHeTalksMillis.get()
        )
    }

    val counts = Counts()

    private val inbox = Channel<Percept>(Channel.UNLIMITED)
    private val control = Channel<Signal>(Channel.UNLIMITED)

    /** Stopped: nothing more is taken in, and she is not started again. */
    @Volatile private var stopped = false

    /** [stop] has been called: it runs once. */
    @Volatile private var stopAsked = false

    /** Where every percept of hers goes in. It never refuses one while her mind runs; once it is stopped, it keeps none. */
    val sink: PerceptSink = PerceptSink { if (!stopped) inbox.trySend(it) }

    private sealed class Signal {
        class His(val talking: Boolean, val at: Long) : Signal()
        class Her(val speaking: Boolean, val at: Long) : Signal()
        class Early(val beat: Long, val early: BeatParse.Early) : Signal()
        class Done(val beat: Long, val outcome: Outcome, val cut: Boolean) : Signal()
        class Spoken(val utterance: Utterance, val result: SpokenResult?, val failed: Boolean = false) : Signal()
        class Slept(val nextAt: Long?) : Signal()

        /** A look he asked for is over: what it came to, or null when it broke off. */
        class Looked(val seen: com.opendroid.ai.core.mind.Looked?) : Signal()

        /** What the phone handed her of his screen when he called her up ([hand]). */
        class Handed(val looked: com.opendroid.ai.core.mind.Looked) : Signal()

        /** He showed her something: a picture he sent, or a picture of his screen for what he asked ([show]). */
        class Shown(val lines: List<String>, val pictures: List<String>, val typed: String?, val at: Long) : Signal()
        class PhoneTook(val text: String, val at: Long) : Signal()

        /** Her turn changed hands, or she went out or came back. */
        object Turn : Signal()

        /** A line about something that ran outside her stream was told to her turn ([HerTurn.toldChanges]). */
        object Told : Signal()

        /** A step of her outing, to be thought in a beat of her stream ([HerTurn.stepInStream]). */
        class Step(val step: HerTurn.Step) : Signal()
    }

    /** What a beat came back with, filled in by the beat as it runs and read by the loop once it has ended. */
    private class Outcome {
        @Volatile var text: String = ""
        @Volatile var result: MindLink.Result? = null
        @Volatile var failure: MindLinkException? = null

        /** The line the beat ran out of room in the middle of, or that its stream broke off in: not handed on or done, and she is told. */
        @Volatile var half: BeatParse.Early.Line? = null
    }

    /** One clause of a line of hers, for her voice. */
    private class Utterance(val voiceId: Long, val line: SpokenLine, val text: String)

    /** A line of hers being spoken, clause by clause. */
    private class SpokenLine(val key: Long, val atMillis: Long, val onOwn: Boolean) {
        val clauses = ArrayList<Utterance>()
        val results = HashMap<Long, SpokenResult>()
        val skipped = HashSet<Long>()
        var ended = false
        var cut = false
        var trailedOff = false
        var reported = false

        /** Her voice could not say it from here on (it failed on a clause): these words go to him in the chat, and she is told. */
        var unsaid: StringBuilder? = null
    }

    /** A line written to him in the chat, gathered clause by clause. */
    private class WrittenLine(val atMillis: Long) {
        val text = StringBuilder()
    }

    /** A line of hers waiting for the moment she chose for it (his pause, his breath): armed by the beat that started at [armedAt]. */
    private class Armed(
        val words: String,
        val armedAt: Long,
        val atBreath: Boolean,
        val what: String = if (atBreath) "cut-in" else "ready line",
        /** The id her voice is given it under: a ready line is handed over ahead under it ([armReady]), and said under it. */
        val voiceId: Long? = null
    )

    private class Running(
        val id: Long,
        val why: Tempo.Why,
        val state: Tempo.State,
        val startedAt: Long,
        val world: String,
        val delta: LiveTimeline.Delta?,
        val compaction: Compaction.Large,
        val foldRange: IntRange,
        val foldFrom: Long,
        val foldTo: Long,
        /** A kid was in front of her lately: each line of hers to say is checked whole before a word of it goes out (§1.4). */
        val kid: Boolean,
        /** It began while he was talking: a line of hers it starts while he still talks is her talking over him. */
        val heTalking: Boolean = false,
        /** The step of her outing it carries: what is in front of her out there rode on it, and what she wrote answers it. */
        val step: HerTurn.Step? = null,
        /** A whole fold on the clock alone, under the limit ([Compaction.clockOnly]): nothing from her leaves her window as it is. */
        val clockOnly: Boolean = false
    ) {
        var job: Job? = null

        /** With [kid]: the clauses of a line to say, held until the line has ended and been checked. */
        val kidHeld = HashMap<Int, MutableList<BeatParse.Early.Clause>>()
        var spoke = false

        /** It took her name in his voice ([PhoneKinds.SAID_HER_NAME]) that had come since the beat before it: should it get no answer, it still stands. */
        var tookCall = false

        /** It took his voice said to her (not only speech of his to someone else): should it get no answer, his words to her still wait. */
        var tookToHer = false

        /** A fold of her window that gave way to him ([foldGivesWay]): nothing of it is folded. */
        var cut = false

        /** A picture of a look at his asking rode on this beat: it was in front of her in it, and in no other. */
        var pictured = false

        /** A picture he sent, or of his screen for what he asked, rode on this beat: it was in front of her in it, and in no other. */
        var shownPictured = false

        /** What a fold gave way to, as her next beat is told it ("his voice came", "he wrote"); null while nothing did. */
        var cutBy: String? = null

        /** His voice ([stirredByVoice]) or a message of his reached her asleep, and brought this beat: it has woken her ([stirFor]). */
        var stirred = false
        var stirredByVoice = false

        /** ...or his call with his side button did ([PhoneKinds.CALLED_UP]). */
        var stirredByCall = false

        val speakingLines = HashMap<Int, SpokenLine>()
        val writtenLines = HashMap<Int, WrittenLine>()
        val staleLines = HashSet<Int>()
    }

    private var scope: CoroutineScope? = null
    private var loop: Job? = null

    /** The loop's own scope: her beats run in it, so that they end with it. */
    private var beats: CoroutineScope? = null
    private val voiceQueue = Channel<Utterance>(Channel.UNLIMITED)
    private val cancelledLines: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val ids = AtomicLong()

    // ── Actor state: touched only by the loop ──
    private var prefix: String? = null
    private var prefixDay: Long = -1
    private var herPrompt: HerPrompt? = null
    private var told: SelfModel? = null
    private val window = BeatPrompt.Window()
    private var beat: Running? = null

    /** Her turn as her beat has it, from before the beat is built until what she wrote in it is put away. */
    @Volatile private var beatHold: HerTurn.Hold? = null

    /** A beat was due while another call of hers had her turn: it is tried again when her turn changes hands. */
    private var turnBusy = false

    /** Since when a beat that is due has waited for her turn, and for what: told to her in that beat when it was long. */
    private var turnWaitSince: Long? = null
    private var turnWaitFor: HerTurn.Holder? = null

    /** When her turn last changed hands, as her mind saw it. */
    private var turnChangedAt: Long? = null

    /** When his voice or a message of his last came: what asks her turn back from another call of hers. */
    private var hisWordsAt: Long? = null

    /** She was out on an outing of her own when her mind last looked. */
    private var wasOut = false

    /** A step of her outing waits for her next beat, which comes at once: out there is her thinking, in her one stream. */
    private var pendingStep: HerTurn.Step? = null

    // A line of hers ran out of the room of its beat: her next beat is due at once, with the room to speak in ([roomOutLine]).
    private var carryOnDue = false

    /** How her stream takes the steps of her outings while it runs ([HerTurn.streamTakesSteps]). */
    private val takesSteps: (HerTurn.Step) -> Boolean = { step -> !stopped && control.trySend(Signal.Step(step)).isSuccess }

    /** She is back from an outing: her next beat of her own time comes at once. */
    private var backFromOuting = false
    private var lastBeatStartAt: Long? = null
    private var startedAt: Long? = null
    private var heardSinceBeat = false

    /** What came of a command or a look of hers since her last beat began: in front of her at once. */
    private var resultSinceBeat = false

    /** Her last beat began while he or she was speaking: once both are quiet, what settled is new to her. */
    private var lastBeatInSpeech = false

    /** Since when both of them speak at once, while they do. */
    private var bothSince: Long? = null

    /** The line of hers being said began while he was talking: she talks over him, and the reflex leaves it to her until he next stops. */
    private var herLineOverHim = false

    // His voice said to her since her last beat, not only speech of his to someone else or a sound the phone cannot place.
    private var heardToHerSinceBeat = false
    private var typedSinceBeat = false
    // He said her name to her as his wake phrase since her last beat.
    private var calledSinceBeat = false
    // His voice or a message of his reached her asleep since her last beat ([stirFor]), and whether it was his voice.
    private var stirredSinceBeat = false
    private var stirredByVoice = false
    private var stirredByCall = false
    private var eventSinceBeat: String? = null
    private val eventBroughtAt = HashMap<String, Long>()
    private var heLastAt: Long? = null
    private var hisSpeech = false
    private var hisSpeechEndedAt: Long? = null
    private var herSpeaking = false
    private var herSpeechEndedAt: Long? = null
    private var overSince: Long? = null
    private var reflexFired = false
    private var standing = Standing()
    private var holdStands = false
    private var ready: Armed? = null
    private var cutAtBreath: Armed? = null
    private var attend: BeatParse.Attention? = null
    private var lastLargeAt: Long? = null
    private var compactionHeldUntil: Long = Long.MIN_VALUE / 2
    private var prefixHears: Boolean? = null
    // The rules the start of her stream was made with, when they were last read, and his switch for her own time then.
    private var prefixRules: String? = null
    private var rulesReadAt = Long.MIN_VALUE / 2
    private var prefixOwnTimeOn: Boolean? = null
    private var asleepUntil: Long? = null
    private var awakeSince: Long? = null

    /** While she sleeps: when her sleep next needs a look (her sleep pass, her waking). Null while she is awake. */
    private var sleepLookAt: Long? = null

    /** A look at her sleep that is still going on (her sleep pass is a call of her model): one at a time. */
    private var sleepLook: Job? = null
    private var bodyFacts = BodyFacts()
    private var bodyReadAt: Long = Long.MIN_VALUE / 2
    private var hears = false
    private var decision: Governor.Decision? = null
    private var toldSlowed: Governor.Slowed? = null

    // ── A look at his asking ([com.opendroid.ai.core.life.eyes.HisLook]) ──

    /** What her stream is told about looking, as things were set when it was last read ([lookReadAt]). */
    private var lookNow: StreamLook? = null
    private var lookReadAt: Long = Long.MIN_VALUE / 2

    /** What her rules were last read with: her own life, her use of the phone, and the line about looking. Changed, they are read again at once. */
    private var prefixKey: List<Any?>? = null

    /** A look he asked for is being taken, beside her beats: one at a time. */
    private var lookJob: Job? = null

    /** What her look came to is on her timeline for her next beat, which comes at once; its pictures ride on that beat and no other. Memory only (I6). */
    private var lookWaiting = false
    private var lookPictures: List<String> = emptyList()

    /**
     * What he showed her (a picture he sent, a picture of his screen for what he asked, his screen when he called her up
     * with his side button) is on her timeline for her next beat,
     * which comes at once while she is awake; its pictures ride on that beat and no other, and are let go unseen after
     * [SHOWN_KEEP_MILLIS] where no beat came for them. Memory only (I6).
     */
    private var shownWaiting = false
    private var shownPictures: List<String> = emptyList()
    private var shownAt = 0L

    /** His words to her that her last look went with: one look for each time he asks. */
    private var lookedForAt: Long? = null

    /** His newest words to her came in a voice the phone could not be sure is his: no look goes on them. */
    private var toHerLastUnsure = false

    // ── What moved in the start of her stream, as she was last told it ([StreamChanges]) ──

    /** The start of her stream has been built at least once by this mind. */
    private var startBuilt = false

    /** Why the start of her stream is to be made again at her next beat, or null while it stands. */
    private var rebuildWhy: StreamChanges.Rebuilt? = null

    /** The hour of her clock (Tokyo's) she was last told. */
    private var toldTokyoHour: Long? = null

    /** Her feelings as she was last told them: in the start of her stream, or in a change line since. Null until they could be read. */
    private var toldFeelings: Map<String, FeltNow>? = null

    /** The mark of her notes when the start of her stream was built, or when she last changed them herself in a beat. */
    private var notesMark: Long? = null

    /** The pages of her own files in front of her, by label: null for one in the start of her stream, else when it was given in a beat. */
    private val shownPages = HashMap<String, Long?>()

    /** His newest words to her, the newest first (two at most), and her own last line: what a page of her files is picked by. Memory only. */
    private val hisNewest = ArrayDeque<String>()
    private var herNewest: String? = null

    /** He said or wrote something to her since her files were last asked for a page that fits. */
    private var talkSincePage = false

    // Her notes a beat put in front of her (beside those of the start), by when that beat began: what is in front of
    // her now. A piece fold takes those its stretch brought up back out, so they can come up again with their subject.
    private val notesShownInBeats = HashMap<String, Long>()

    // Every note a beat brought up since the start: a note line under one of their keys replaces it, folded or not.
    private val notesReplaceable = HashSet<String>()

    // The notes the last beat that brought any up brought up: none of them comes up again in the next such beat.
    private var notesInLastBeat: Set<String> = emptySet()

    /** When it was last kept that her stream runs ([MindSelf.streamAlive]). */
    private var aliveKeptAt: Long = Long.MIN_VALUE / 2

    /** [stop] has kept that her stream ended: from then on nothing says that it runs. Both under [endLock]. */
    private val endLock = Any()
    private var ended = false

    /** She has been told that her own time is slowed (his cap for it is spent), and not yet that it is back. */
    private var toldOwnSlowed = false

    /** Her governor's last decision on her own time, for his status card ([ownSlowedNow]). */
    @Volatile private var ownSlowedSeen = false

    /** Whether her governor slows her own time now, as it last decided: what his status card says of it. Safe from any thread. */
    val ownSlowedNow: Boolean get() = ownSlowedSeen
    private var rate = Governor.RateState()
    private var failuresInRow = 0

    /** He has been shown that her brain is not answering ([MindSelf.beatFailed]), and not yet that it answers again. */
    private var shownFailed = false
    /** The longest a beat waits for her to surface from deep sleep once he woke her ([MindSelf.surfacingMillis]). */
    private val MAX_SURFACING_MILLIS = 45_000L
    private var notBefore: Long = Long.MIN_VALUE / 2
    /** When he last spoke or wrote to her: what makes a line of hers an answer. His speech not to her never does. */
    private var toHerLastAt: Long? = null

    /** A settled stretch of his talk to her, waiting to become his row; [given] once a beat of hers has taken it. */
    private class PendingRow(val chunk: HeardChunk) {
        var given = false
    }

    private val pendingRows = ArrayList<PendingRow>()

    /** A `heard:` line of hers, with the stretch of his talk to her that its beat was given. */
    private class HeardNote(val from: Long, val to: Long, val text: String, val over: Boolean)

    private val heardNotes = ArrayList<HeardNote>()

    /** The words given to her lately of a voice the phone could not be sure is his: outside text for a command of hers (I3). */
    private val unsureGiven = ArrayDeque<Pair<Long, HeardChunk>>()

    /** What he said that the phone took as a command for itself, lately: the phone's own row stands for it, so her stream writes none. */
    private val tookByPhone = ArrayDeque<Pair<Long, String>>()
    private val spokenOnOwn = ArrayDeque<Long>()
    private var current = MindSettings()
    private var lastHeardBeatAt: Long? = null

    /** When her counts last went to her log, or her loop began. */
    private var countsLoggedAt: Long = 0
    private var alarmAt: Long? = null
    private var alarmSet = false

    /** The tail of her own time as she was last told it, line by line: only what changed is told again. */
    private var toldTail: List<String> = emptyList()

    /** What the app said was about to stop her voice, and when ([voiceStops]): written from any thread. */
    @Volatile private var voiceStopWhy: Pair<Long, VoiceStop>? = null

    /** When her own stop, yield or change line last had her voice trail off. */
    private var ownTrailAt: Long? = null

    /**
     * Starts her mind in [scope]: the loop, her voice's queue, and the watchers of his speech and
     * her voice. A mind is started once; after [stop], a new one is made ([HerMindFactory]).
     */
    fun start(scope: CoroutineScope): Job {
        check(!stopped) { "A stopped mind is not started again" }
        this.scope = scope
        counts.sinceMillis.set(now())
        timeline.reopen(by = this)
        val job = scope.launch {
            beats = this
            launch { hisSpeechNow.collect { control.trySend(Signal.His(it, now())) } }
            launch { voice.speaking.collect { control.trySend(Signal.Her(it, now())) } }
            launch { turn.changes.collect { control.trySend(Signal.Turn) } }
            launch { turn.toldChanges.collect { control.trySend(Signal.Told) } }
            // The steps of her outings are beats of this stream from now on, until it stops.
            turn.streamTakesSteps(takesSteps)
            launch { speakQueue() }
            run()
        }
        // Once the loop and every beat and watcher in it have ended, whatever ended them, nothing of his or hers stays held.
        job.invokeOnCompletion { forget() }
        loop = job
        return job
    }

    /**
     * Ends her mind: nothing more is taken in, her voice is stopped, the timeline's sound and
     * lines are zeroed and let go at once (I6), and the loop is cancelled with the beat in
     * flight; once they have ended, everything else it held is let go ([forget]). The timeline
     * may then be handed to a new mind ([HerMindFactory.create]): it is the new mind's from its
     * start, and nothing this one does after that lets it go. A second stop does nothing: it
     * would stop a voice the new mind may be speaking with. With [why], when and why it stops is
     * kept ([MindSelf.streamEnded]) and told to the stream that starts after it.
     */
    fun stop(why: StreamEnd? = null) {
        if (stopAsked) return
        stopAsked = true
        stopped = true
        // When and why her stream stops is kept, for the stream that starts after it to be told (I13). A time and a fixed
        // reason only. Under the lock its loop keeps "it runs" under, so that nothing of this mind is written after it.
        synchronized(endLock) {
            ended = true
            if (why != null) {
                try {
                    self.streamEnded(now(), why)
                } catch (e: Exception) {
                    Log.w(TAG, "Why her stream stopped was not kept: ${e.javaClass.simpleName}")
                }
            }
        }
        // A stopped mind wakes the phone for nothing more. Taken off here, before a new mind can set its own.
        try {
            alarm.set(null)
        } catch (e: Exception) {
            Log.w(TAG, "Her clock was not taken off: ${e.javaClass.simpleName}")
        }
        voice.stopNow()
        timeline.release(by = this)
        val running = loop
        if (running == null) forget() else running.cancel()
    }

    /**
     * Lets go of everything her mind held: what waits in its channels, his words and hers in its
     * buffers, her window and her timeline. Runs once nothing else touches them: when the loop,
     * with her beats, her voice's queue and the watchers in it, has ended (or at a stop before any start).
     */
    private fun forget() {
        stopped = true
        // A step of her outing that no beat of this mind will carry, or that the beat in flight carried, gets no answer from it.
        turn.streamLetsGoOfSteps(takesSteps)
        pendingStep?.noAnswer()
        pendingStep = null
        carryOnDue = false
        beat?.step?.noAnswer()
        // Her turn is given back however her mind ended: nothing else of hers waits behind a mind that is gone.
        endTurn()
        inbox.cancel()
        control.cancel()
        voiceQueue.cancel()
        voiceLines.clear()
        cancelledLines.clear()
        beat = null
        sleepLook = null
        ready = null
        readySaidAtPause = null
        readySaidWords = null
        cutAtBreath = null
        pendingRows.clear()
        heardNotes.clear()
        unsureGiven.clear()
        tookByPhone.clear()
        hisNewest.clear()
        herNewest = null
        notesShownInBeats.clear()
        notesReplaceable.clear()
        notesInLastBeat = emptySet()
        lookPictures = emptyList()
        lookWaiting = false
        shownPictures = emptyList()
        shownWaiting = false
        lookJob = null
        shownPages.clear()
        toldFeelings = null
        prefix = null
        herPrompt = null
        told = null
        // Its own clips only (their ids are never reused); the timeline itself is let go only while
        // this mind still holds it: a newer mind may have started on it since this one was stopped.
        timeline.dropSound(window.clear().map { it.id })
        timeline.release(by = this)
        ledger.flushSoon()
    }

    private suspend fun run() {
        val began = now()
        startedAt = began
        countsLoggedAt = began
        // The ledger's file is read once, off this loop.
        guarded("read the ledger of her beats") { ledger.open() }
        current = settings()
        standing = guarded("read her standing choices") { self.standing() } ?: Standing()
        // A stream ran on this phone before this one: she is told that it stopped, when and why, in her first beat (I13).
        guarded("read when her stream last ran") { self.lastStream() }?.let {
            timeline.tell(began, restartLine(it, began))
            if (!it.stops.isEmpty) guarded("keep what she was told of her stop") { self.stopsTold() }
        }
        keepAlive(began)
        wasOut = turn.outNow() != null
        try {
            while (true) {
                val t = now()
                refreshBody(t)
                logCounts(t)
                val wakeAt = plan(t)
                val wait = wakeAt?.let { (it - t).coerceAtLeast(0) }
                select<Unit> {
                    inbox.onReceive { onPercept(it) }
                    control.onReceive { onSignal(it) }
                    if (wait != null) onTimeout(wait) { onTime() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Counts only: what failed is a kind, never a word (I8).
            Log.w(TAG, "Her mind stopped: ${e.javaClass.simpleName}")
            throw e
        } finally {
            // Her loop is over, and it alone counts: these are her mind's last numbers.
            logCounts(now(), stopped = true)
            // What he said to her that is not in the chat yet is written before her mind lets go of it:
            // the chat is the record of the talk, whenever her mind stops.
            withContext(NonCancellable) { writeRows { true } }
        }
    }

    /**
     * Her counts go to her log ([countsLog]) as one line of numbers ([MindCounts.logLine]): while
     * her mind runs, when her loop comes round and the last line is at least
     * [COUNTS_LOG_EVERY_MILLIS] old; and once more when it stops. Never a word of his or hers (I8).
     */
    private fun logCounts(t: Long, stopped: Boolean = false) {
        if (!stopped && t - countsLoggedAt < COUNTS_LOG_EVERY_MILLIS) return
        countsLoggedAt = t
        countsLog(counts.snapshot().logLine(t, stopped))
    }

    // ── Planning ──

    private fun tempoFacts(t: Long): Tempo.Facts = Tempo.Facts(
        now = t,
        asleep = asleepUntil?.let { it > t } == true,
        heLastAt = heLastAt,
        hisSpeechNow = hisSpeech,
        hisSpeechEndedAt = hisSpeechEndedAt,
        herSpeaking = herSpeaking || lineGoing(),
        herSpeechEndedAt = herSpeechEndedAt,
        heardSinceBeat = heardSinceBeat,
        resultSinceBeat = resultSinceBeat,
        overlapSince = bothSince,
        lastBeatInSpeech = lastBeatInSpeech,
        typedSinceBeat = typedSinceBeat,
        eventSinceBeat = eventSinceBeat,
        eventLastBroughtAt = eventSinceBeat?.let { eventBroughtAt[it] },
        chatInFront = bodyFacts.chatInFront,
        sessionOpen = bodyFacts.sessionOpen,
        earbudsWithSession = bodyFacts.earbudsWithSession,
        screenOnUnlocked = bodyFacts.screenOnUnlocked,
        openOnStand = bodyFacts.openOnStand,
        lastBeatStartAt = lastBeatStartAt,
        startedAt = startedAt,
        chosenGapMillis = standing.chosenGapMillis,
        untilHeWrites = standing.untilHeWrites,
        attendsReading = attend == BeatParse.Attention.READING,
        pace = decision?.pace ?: Tempo.Pace(),
        calledSinceBeat = calledSinceBeat,
        stirredSinceBeat = stirredSinceBeat
    )

    /** What is due next: the earliest of her next beat, an armed line's moment, the reflex, and a fresh look at her body. */
    private fun plan(t: Long): Long? {
        val times = ArrayList<Long>()
        // While another call of hers has her turn nothing is due: her mind looks again when her turn changes hands.
        val due = if (beat == null && !turnBusy) beatDueAt(t) else null
        due?.let { times += it }
        armAlarm(t, due)
        readyAt()?.let { times += it }
        breathAt()?.let { times += it }
        overSince?.takeIf { !reflexFired }?.let { times += it + REFLEX_MILLIS }
        asleepUntil?.takeIf { it > t }?.let { times += it }
        sleepLookAt?.takeIf { sleepLook == null }?.let { times += it }
        if (beat == null) foldSilenceAt(t)?.let { times += it }
        times += bodyReadAt + BODY_EVERY_MILLIS
        return times.minOrNull()
    }

    /**
     * Sets the phone's alarm ([alarm]) for her next beat of her own time, or for her waking, when
     * it is far enough off that a dozing phone might sleep through it; takes it off otherwise.
     * While he is with her the phone is awake for him and her mind's own timer is enough.
     */
    private fun armAlarm(t: Long, due: Long?) {
        val state = Tempo.state(tempoFacts(t))
        val wanted = when {
            // Asleep, the phone is woken for what her sleep needs next: her pass, or her waking.
            state == Tempo.State.ASLEEP -> listOfNotNull(asleepUntil, sleepLookAt).minOrNull()
            state == Tempo.State.WITH_HIM -> null
            due == null -> null
            else -> due
        }?.takeIf { it - t >= ALARM_AFTER_MILLIS }
        if (alarmSet && wanted == alarmAt) return
        alarmSet = true
        alarmAt = wanted
        try {
            alarm.set(wanted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Her clock was not set: ${e.javaClass.simpleName}")
        }
    }

    private fun beatDueAt(t: Long): Long? {
        val facts = tempoFacts(t)
        val next = Tempo.next(facts)
        // Asleep, only his voice or a message of his that reached her sleep brings a beat, at once.
        if (next.state == Tempo.State.ASLEEP) return if (next.why == Tempo.Why.STIRRED) maxOf(t, notBefore) else null
        // What her look came to, or what he showed her, is in front of her at once: the picture is not held.
        if (lookWaiting || shownWaiting) return maxOf(t, notBefore)
        // A step of her outing is in front of her at once: she is out there, thinking.
        if (pendingStep != null) return maxOf(t, notBefore)
        // A line of hers ran out of room: the beat after it comes at once.
        if (carryOnDue) return maxOf(t, notBefore)
        // Her own time switched off: she thinks only while he is with her.
        if (!current.ownTimeOn && next.state != Tempo.State.WITH_HIM) return null
        // Out on an outing of her own, her stream goes on: its beats and her outing's steps take turns at her brain.
        isOut()
        val compaction = compactionDue(t, next.state)
        val due = when {
            compaction != Compaction.Large.NONE -> t
            // Back from an outing: her stream takes up her own time at once, where her budget for it has room; past his
            // cap for it she is slowed, and her next beat comes at her slowed pace.
            backFromOuting && next.state != Tempo.State.WITH_HIM && !facts.pace.ownSlowed -> t
            else -> next.atMillis ?: return null
        }
        return maxOf(due, notBefore)
    }

    private fun silenceMillis(t: Long): Long? {
        if (hisSpeech || herSpeaking) return null
        val from = listOfNotNull(hisSpeechEndedAt, herSpeechEndedAt).maxOrNull() ?: return null
        return t - from
    }

    private fun windowLimit(): Int = decision?.windowTokenLimit ?: Governor.WINDOW_TOKENS

    private fun compactionDue(t: Long, state: Tempo.State): Compaction.Large = if (t < compactionHeldUntil) Compaction.Large.NONE else Compaction.large(
        Compaction.Facts(
            now = t,
            tokens = window.tokens,
            limit = windowLimit(),
            state = state,
            hisSpeechNow = hisSpeech,
            herSpeaking = herSpeaking,
            silenceMillis = silenceMillis(t) ?: if (state != Tempo.State.WITH_HIM) Long.MAX_VALUE else null,
            lastLargeAt = lastLargeAt ?: window.all.firstOrNull()?.atMillis,
            pairs = window.size
        )
    )

    /**
     * While he is with her and her window is past its limit, a fold waits for an open silence
     * ([Compaction.large]): when that silence will have lasted long enough, so that her mind
     * looks again then. Without it a fold would wait for whatever beat came next, and with her
     * silence beats thinned out (the cache not holding, his talk budget spent) her window would
     * grow past its limit for as long as he kept talking with short pauses.
     */
    private fun foldSilenceAt(t: Long): Long? {
        if (hisSpeech || herSpeaking || t < compactionHeldUntil) return null
        if (window.tokens < (decision?.windowTokenLimit ?: Governor.WINDOW_TOKENS)) return null
        val from = listOfNotNull(hisSpeechEndedAt, herSpeechEndedAt).maxOrNull() ?: return null
        val silence = if (window.size > Compaction.KEEP_NEWEST_PAIRS + 1) Compaction.PIECE_SILENCE_MILLIS else Compaction.WHOLE_SILENCE_MILLIS
        return (from + silence).takeIf { it > t }
    }

    // The pause of his at which a ready line of hers was last said, and its words: one is said at each pause, and one armed by
    // a beat that was still on its way then is for his next pause, and she is told so ([readyHeldLine]).
    private var readySaidAtPause: Long? = null
    private var readySaidWords: String? = null

    private fun readyAt(): Long? {
        val r = ready ?: return null
        if (hisSpeech || herSpeaking) return null
        // Said the moment he stops, as she last left it: nothing waits for a newer beat of hers still being written. That
        // beat can still replace it (ready:), clear it (ready: none) or drop it while it is said (stop, change:).
        val ended = hisSpeechEndedAt ?: return null
        // Written after he had stopped, it is for his next pause, as she wrote it: he has to talk and stop again first.
        if (ended < r.armedAt) return null
        // A ready line was said at this pause already: this one, armed by a beat still on its way then, waits for his next.
        if (readySaidAtPause == ended) return null
        return ended + READY_SILENCE_MILLIS
    }

    private fun breathAt(): Long? {
        if (cutAtBreath == null || hisSpeech || herSpeaking) return null
        val ended = hisSpeechEndedAt ?: return null
        return ended + BREATH_MILLIS
    }

    private suspend fun refreshBody(t: Long) {
        if (t - bodyReadAt < BODY_EVERY_MILLIS) return
        bodyReadAt = t
        if (t - aliveKeptAt >= ALIVE_EVERY_MILLIS) keepAlive(t)
        current = settings()
        bodyFacts = try {
            body.now()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Her body could not be read: ${e.javaClass.simpleName}")
            bodyFacts
        }
        // What a look needs is read now and then: it follows his settings and the phone's grants, not the moment.
        if (t - lookReadAt >= BODY_EVERY_MILLIS) {
            lookReadAt = t
            lookNow = try {
                self.look()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "What a look needs could not be read: ${e.javaClass.simpleName}")
                lookNow
            }
        }
        readSleep(t)
        decide(t)
    }

    /** Keeps that her stream runs at [t] ([MindSelf.streamAlive]): a time only, and nothing once it has been stopped. */
    private fun keepAlive(t: Long) {
        aliveKeptAt = t
        synchronized(endLock) {
            if (ended) return
            try {
                self.streamAlive(t)
            } catch (e: Exception) {
                Log.w(TAG, "That her stream runs was not kept: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * What a new stream is told first: that her stream starts again, when the last one stopped on
     * his clock and why (or about when it broke off, where nothing said why), and what that means
     * for what she has: everything that was in front of her is gone, and her stores are as she kept them.
     */
    private fun restartLine(last: LastStream, t: Long): String {
        val ended = last.endedAtMillis
        // What the phone kept of how it stopped says it best where it kept anything: a sleep of his Stop, a restart, the stop Android gave.
        val kept = StopsTold.whenAndWhy(last, last.stops, t, ::dayClock) { com.opendroid.ai.core.persona.PersonaPrompts.age(it) }
        val whenAndWhy = if (kept != null) {
            kept
        } else if (ended != null && last.why != null) {
            "it stopped ${dayClock(ended)} on his clock, ${com.opendroid.ai.core.persona.PersonaPrompts.age(t - ended)}: ${last.why.words}."
        } else {
            "it broke off some time after ${dayClock(last.aliveAtMillis)} on his clock, and i do not know why: " +
                "the phone may have put the app away, or i was updated or fell over."
        }
        val meanwhile = StopsTold.meanwhile(last.stops)?.let { " $it" } ?: ""
        return "$STREAM_AGAIN $whenAndWhy$meanwhile $FRONT_GONE"
    }

    private fun dayClock(millis: Long): String =
        java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.US).apply { timeZone = zone() }.format(java.util.Date(millis)).lowercase(java.util.Locale.US)

    /**
     * Reads whether she sleeps. While she does, her sleep is looked at when it next needs it
     * ([lookAtSleep]), at once the first time; once she is awake again (she woke at her time, or
     * the backstop of her own time found her waking due), her stream goes on from when she woke.
     */
    private suspend fun readSleep(t: Long) {
        // As last read: she was in a sleep, whether or not its time had passed by now.
        val was = asleepUntil != null
        asleepUntil = guarded("read her sleep") { self.asleepUntil(t) }
        val asleep = asleepUntil?.let { it > t } == true
        when {
            asleep && sleepLookAt == null -> sleepLookAt = t
            !asleep -> {
                sleepLookAt = null
                if (was) {
                    awakeSince = guarded("read when she woke") { self.awakeSince() } ?: t
                    // She slept: her sleep pass may have gone over her notes and her feelings, and hours have passed.
                    // The start of her stream is made again from them as they stand, and she is told.
                    rebuildWhy = rebuildWhy ?: StreamChanges.Rebuilt.WOKE
                }
            }
        }
    }

    /**
     * What her sleep needs is asked for at the time it named ([MindSelf.sleepRing]): her waking,
     * or her sleep pass. It runs beside her loop, never in it: her pass is a call of her model
     * that takes a while, it is no beat of her stream (none runs while she sleeps), and a
     * message of his must still be able to wake her meanwhile.
     */
    private fun lookAtSleep(t: Long) {
        val at = sleepLookAt ?: return
        if (at > t || sleepLook != null) return
        counts.sleepLooks.incrementAndGet()
        sleepLook = checkNotNull(beats).launch {
            val next = guarded("look at her sleep") { self.sleepRing(t) }
            control.trySend(Signal.Slept(next))
        }
    }

    private suspend fun onSlept(nextAt: Long?) {
        sleepLook = null
        // What her sleep pass came to waits on her timeline for her first beat awake, however long she sleeps on.
        tellOfOutside()
        val t = now()
        sleepLookAt = null
        readSleep(t)
        // Still asleep: the next look is when her sleep says (when it could not say, at her waking), and never at once again.
        if (sleepLookAt != null) sleepLookAt = maxOf(nextAt ?: asleepUntil ?: 0L, t + SLEEP_LOOK_AGAIN_MILLIS)
    }

    /**
     * His voice or a message of his ([byVoice]) reaches her asleep (the app tells him: "your
     * message wakes her"). It is put on her timeline as it comes, with a line that says where
     * she is and what reached her, and it wakes her at once ([wakeTo]), however she lay down.
     * How deep she was shapes only how she wakes: from deep sleep the beat it brings comes after
     * the moment it takes her to surface ([MindSelf.surfacingMillis]).
     */
    private suspend fun stirFor(t: Long, at: Long, byVoice: Boolean, byCall: Boolean = false) {
        if (!asleepAt(t) || stirredSinceBeat) return
        stirredSinceBeat = true
        stirredByVoice = byVoice
        stirredByCall = byCall
        // His words reach her sleep: a call that gives way in her sleep (her sleep pass while her mind runs) gives her turn
        // back now, so the beat they bring is not held behind it, however long ago he last spoke before she slept.
        hisWordsAt = t
        turn.startle(t)
        val reachedHer = guarded("tell her what reached her sleep") { if (byCall) self.stirredByCall(t) else self.stirred(t, byVoice) }
        timeline.tell(minOf(t, at), reachedHer ?: com.opendroid.ai.core.persona.PersonaSleep.stirredPlain(byVoice, byCall))
        val surfacing = guarded("read how deep she is") { self.surfacingMillis(t) } ?: 0L
        // The message itself wakes her, matching what the app shows him. A later sleep: line can put her down again.
        wakeTo(t, byVoice, byCall)
        if (surfacing > 0) notBefore = maxOf(notBefore, t + surfacing.coerceAtMost(MAX_SURFACING_MILLIS))
    }

    /** She woke to what reached her sleep, and she is told so, with how she comes to ([MindSelf.wokenByHim]). */
    private suspend fun wakeTo(t: Long, byVoice: Boolean, byCall: Boolean = false) {
        if (!asleepAt(t)) return
        val line = guarded("wake her to him") { if (byCall) self.wokenByHisCall(t) else self.wokenByHim(t, byVoice) }
        readSleep(t)
        if (asleepAt(t)) return
        counts.wokenByHim.incrementAndGet()
        line?.let { timeline.tell(t, it) }
    }

    private fun decide(t: Long) {
        val g = current.governor
        val state = Tempo.state(tempoFacts(t))
        decision = Governor.decide(
            Governor.Input(
                now = t,
                talkUsd24h = ledger.spentUsd(own = false, now = t),
                ownUsd24h = ledger.spentUsd(own = true, now = t),
                ownRoomAgainAt = ledger.roomAgainAt(own = true, cap = g.ownUsdPerDay * Governor.OWN_EASED_SHARE, now = t),
                cache = ledger.cacheStats(),
                rate = rate,
                onMobileData = bodyFacts.onMobileData,
                withHim = state == Tempo.State.WITH_HIM,
                settings = g,
                ownWasSlowed = decision?.ownSlowed == true
            )
        )
        val slowed = decision?.slowedBecause
        if (slowed != toldSlowed) {
            // She is told when the governor slows her, and when it lets her go again (I13).
            timeline.tell(t, slowedLine(slowed))
            toldSlowed = slowed
            // Told by that line: the same fact of "you, now" is not told a second time as a change.
            told = told?.let { it.copy(budget = it.budget.copy(slowedBecause = slowed?.words)) }
        }
        // Past his cap for her own time she slows and does not stop: told at once, with when it eases, and when it lifts.
        val ownSlowedUntil = decision?.ownSlowedUntil
        ownSlowedSeen = ownSlowedUntil != null
        if (!current.ownTimeOn) {
            // With time of her own switched off she does not think alone at all: there is no pace of her own to slow or to
            // give back, and the line for his switch said what is true. Switched on while the cap is spent, she is told then.
            toldOwnSlowed = false
        } else if ((ownSlowedUntil != null) != toldOwnSlowed) {
            timeline.tell(t, if (ownSlowedUntil != null) ownSlowedLine(ownSlowedUntil) else OWN_PACE_BACK)
            toldOwnSlowed = ownSlowedUntil != null
            // Told by that line: the same fact of "you, now" is not told a second time as a change.
            told = told?.let { it.copy(budget = it.budget.copy(ownSlowed = toldOwnSlowed)) }
        }
    }

    /** What she is told the moment her own-time budget is spent: how she is slowed, and about when it eases. */
    private fun ownSlowedLine(easesAt: Long): String =
        "$OWN_SLOWED it eases around ${clockTime(easesAt)} on his clock."

    private fun clockTime(millis: Long): String =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).apply { timeZone = zone() }.format(java.util.Date(millis))

    // ── Percepts and signals ──

    private suspend fun onPercept(p: Percept) {
        val t = now()
        // Asleep, what he says or writes to her, her name in his voice, and his call with his side button on his unlocked
        // phone reach her sleep, as a buzz reaches someone asleep, and wake her ("dont wake me" included). Nothing
        // else does, and the side button held behind his lock screen is nobody's call.
        if ((p is HeardChunk && p.toHer) || p is Typed || (p is PhoneEvent && (p.kind == PhoneKinds.SAID_HER_NAME || p.kind == PhoneKinds.CALLED_UP))) {
            val byCall = p is PhoneEvent && p.kind == PhoneKinds.CALLED_UP
            stirFor(t, p.atMillis, byVoice = p !is Typed && !byCall, byCall = byCall)
        }
        // How a line of hers went is put on her timeline with what stopped it, where that is known (I13).
        timeline.offer(if (p is SpokeAloud) withStopWhy(p, t) else p)
        // His voice, a message of his, or her name in his voice: a call that gives way to him gives her turn back; what she
        // is busy with of her own ends by itself, and her next beat takes his words right after. Not while she sleeps on.
        if ((p is HeardChunk || p is Typed || (p is PhoneEvent && p.kind == PhoneKinds.SAID_HER_NAME)) && !asleepAt(t)) {
            hisWordsAt = t
            turn.startle(t)
        }
        when (p) {
            is HeardChunk -> {
                heLastAt = maxOf(heLastAt ?: p.endMillis, p.endMillis)
                heardSinceBeat = true
                if (p.toHer && p.noWords != HeardChunk.NoWords.NEAR) heardToHerSinceBeat = true
                if (p.toHer) {
                    if (p.endMillis >= (toHerLastAt ?: p.endMillis)) toHerLastUnsure = p.unsure != null
                    toHerLastAt = maxOf(toHerLastAt ?: p.endMillis, p.endMillis)
                    // A settled stretch of his talk to her becomes his row, unless the phone took it as a command (its own row stands for it).
                    if (p.settled && p.text.isNotBlank()) noteHis(p.text)
                    if (p.settled && p.text.isNotBlank() && !takenByPhone(p.text, t)) pendingRows += PendingRow(p)
                    // His voice is back, to her: "when he writes" is over, as for a message of his.
                    if (standing.untilHeWrites) saveStanding(standing.copy(untilHeWrites = false))
                }
                // A settled stretch that came without his voice being told as coming in (push-to-talk through the
                // phone's recogniser, or speech kept while her mind was started again) ends where it ended: that is
                // her cue for a beat, as his pause is.
                if (p.settled && !hisSpeech) hisSpeechEndedAt = maxOf(hisSpeechEndedAt ?: p.endMillis, p.endMillis)
            }
            is Typed -> {
                noteHis(p.text)
                typedSinceBeat = true
                heLastAt = maxOf(heLastAt ?: p.atMillis, p.atMillis)
                if (p.atMillis >= (toHerLastAt ?: p.atMillis)) toHerLastUnsure = false
                toHerLastAt = maxOf(toHerLastAt ?: p.atMillis, p.atMillis)
                // He wrote: "when he writes" is over.
                if (standing.untilHeWrites) saveStanding(standing.copy(untilHeWrites = false))
            }
            // A notification that came in is on her timeline for her next beat, whenever that comes: it brings none forward.
            is PhoneEvent -> if (!PhoneKinds.isNotification(p.kind)) {
                eventSinceBeat = p.kind
                bodyReadAt = Long.MIN_VALUE / 2
                // Her name in his voice, said to her: it reaches her at once, as a message of his does. He is with her.
                if (p.kind == PhoneKinds.SAID_HER_NAME) {
                    calledSinceBeat = true
                    heLastAt = maxOf(heLastAt ?: p.atMillis, p.atMillis)
                    toHerLastAt = maxOf(toHerLastAt ?: p.atMillis, p.atMillis)
                }
            }
            is ActResult -> {
                eventSinceBeat = "result"
                resultSinceBeat = true
            }
            is Seen -> {
                eventSinceBeat = "seen"
                resultSinceBeat = true
            }
            // A notification on his phone is on her timeline for her next beat, whenever that comes: something she may take
            // up or let pass, and it brings no beat of hers forward.
            is Notified -> Unit
            // Her clock rang, or the phone's time changed: her body and her sleep are read again before anything is planned.
            is Clock -> bodyReadAt = Long.MIN_VALUE / 2
            is OtherVoice, is SpokeAloud -> Unit
        }
        // Nothing cuts a beat of hers: what came is in front of her in her next beat. Only a fold of her window gives way to him.
        val running = beat ?: return
        if (p is Typed) foldGivesWay(running, FOLD_FOR_TYPED)
        if (p is PhoneEvent && p.kind == PhoneKinds.SAID_HER_NAME) foldGivesWay(running, FOLD_FOR_HER_NAME)
    }

    /**
     * What is about to stop her voice, where the app knows it ([why]: his stop, a command he gives
     * the phone, the wake phrase, his microphone): told to her with the line it stops. Called
     * before her voice is stopped; safe from any thread.
     */
    fun voiceStops(why: VoiceStop, atMillis: Long) {
        if (!stopped) voiceStopWhy = atMillis to why
    }

    /** [p] with why her voice stopped or trailed off in it, where her mind was told or did it itself. */
    private fun withStopWhy(p: SpokeAloud, t: Long): SpokeAloud {
        if (p.finished || p.why != null) return p
        if (p.trailedOff) return if (ownTrailAt?.let { t - it in 0..STOP_WHY_MILLIS } == true) p.copy(why = VoiceStop.HER_OWN) else p
        val told = voiceStopWhy ?: return p
        return if (t - told.first in -STOP_WHY_MILLIS..STOP_WHY_MILLIS) p.copy(why = told.second) else p
    }

    /**
     * A fold of her window ([Compaction]) is the one beat that gives way: it takes seconds in which no
     * other beat can run (I14), and his voice, a message of his or her name in his voice comes first.
     * Nothing of it is folded, all of her window stays in front of her as it was, her next beat (for
     * him) starts the moment this one has ended, and she is told [by] what ([putAway]). Any other beat
     * runs to its end.
     */
    private fun foldGivesWay(running: Running, by: String) {
        if (running.compaction == Compaction.Large.NONE || running.cut) return
        running.cut = true
        running.cutBy = by
        running.job?.cancel()
    }

    private suspend fun onSignal(s: Signal) {
        when (s) {
            is Signal.His -> onHis(s.talking, s.at)
            is Signal.Her -> onHer(s.speaking, s.at)
            is Signal.Early -> onEarly(s.beat, s.early)
            is Signal.Done -> onDone(s)
            is Signal.Spoken -> onSpoken(s.utterance, s.result, s.failed)
            is Signal.Slept -> onSlept(s.nextAt)
            is Signal.Looked -> onLooked(s.seen)
            is Signal.Handed -> onHanded(s.looked)
            is Signal.Shown -> onShown(s.lines, s.pictures, s.typed, s.at)
            is Signal.PhoneTook -> onPhoneTook(s.text, s.at)
            is Signal.Turn -> onTurn()
            is Signal.Told -> tellOfOutside()
            is Signal.Step -> {
                // One step at a time comes from her outing: one that was still waiting is let go first.
                pendingStep?.noAnswer()
                pendingStep = s.step
            }
        }
    }

    /**
     * Her turn changed hands, or she went out or came back: a beat that waited for her turn is
     * tried again, and her coming back brings her next beat of her own time.
     */
    private fun onTurn() {
        turnBusy = false
        turnChangedAt = now()
        // What the call that had her turn told her stream is on her timeline from now, however long until her next beat.
        tellOfOutside()
        isOut()
    }

    /** Whether she is out on an outing of her own now. Seen to have come back, her next beat of her own time comes at once. */
    private fun isOut(): Boolean {
        val out = turn.outNow() != null
        if (wasOut && !out) backFromOuting = true
        wasOut = out
        return out
    }

    /** Whether she sleeps at [t], as her sleep was last read. */
    private fun asleepAt(t: Long): Boolean = asleepUntil?.let { it > t } == true

    /** Gives her turn back, once the beat that had it is over. */
    private fun endTurn() {
        beatHold?.let(turn::release)
        beatHold = null
    }

    /**
     * What ran outside her stream, and her going out and coming back: onto her timeline, where it waits for
     * her next beat. Taken as it is told and whenever her turn changes hands, so that nothing told while her
     * mind runs is let go for having waited (a night of sleep has no beats).
     */
    private fun tellOfOutside() {
        turn.drain().forEach { timeline.tell(it.atMillis, it.line) }
    }

    /**
     * The phone took what he just said as a command for itself ([text], as its transcript read
     * it). The command path keeps its own row of it, which its plan hangs on, so her stream
     * writes no second row of the same stretch. Safe from any thread.
     */
    fun phoneTook(text: String, atMillis: Long) {
        if (!stopped) control.trySend(Signal.PhoneTook(text, atMillis))
    }

    private fun onPhoneTook(text: String, at: Long) {
        val said = text.trim()
        val waiting = pendingRows.lastOrNull { it.chunk.text.trim() == said }
        if (waiting != null) {
            pendingRows.remove(waiting)
            return
        }
        // Its stretch has not reached her yet: remembered for a short while, so that it makes no row when it does.
        tookByPhone.addLast(at to said)
        while (tookByPhone.size > MAX_TOOK_BY_PHONE) tookByPhone.removeFirst()
    }

    private fun takenByPhone(text: String, t: Long): Boolean {
        while (tookByPhone.isNotEmpty() && t - tookByPhone.first().first > TOOK_BY_PHONE_MILLIS) tookByPhone.removeFirst()
        val said = text.trim()
        val match = tookByPhone.firstOrNull { it.second == said } ?: return false
        tookByPhone.remove(match)
        return true
    }

    private fun onHis(talking: Boolean, at: Long) {
        if (talking == hisSpeech) return
        hisSpeech = talking
        if (talking) {
            heLastAt = maxOf(heLastAt ?: at, at)
            if (!asleepAt(at)) {
                hisWordsAt = maxOf(hisWordsAt ?: at, at)
                turn.startle(at)
            }
            if (herSpeaking) {
                // He talks over a line of hers: what her voice does then is the reflex's, as she has it.
                overSince = at
                bothSince = at
            }
            // A fold of her window gives way to his voice; any other beat runs to its end, and her next one has him.
            beat?.let { foldGivesWay(it, FOLD_FOR_HIS_VOICE) }
        } else {
            hisSpeechEndedAt = at
            overSince = null
            bothSince = null
            reflexFired = false
            // He stopped: a line of hers that went on over him is no longer over him.
            herLineOverHim = false
        }
    }

    private fun onHer(speaking: Boolean, at: Long) {
        if (speaking == herSpeaking) return
        herSpeaking = speaking
        if (speaking) {
            if (hisSpeech) {
                bothSince = at
                // A line she began over him is hers to go on with: the reflex counts only his voice coming over hers.
                if (!herLineOverHim) overSince = at
            }
        } else {
            herSpeechEndedAt = at
            overSince = null
            bothSince = null
            reflexFired = false
        }
    }

    private suspend fun onTime() {
        val t = now()
        reflex(t)
        fireArmed(t)
        lookAtSleep(t)
        if (beat == null && (beatDueAt(t) ?: Long.MAX_VALUE) <= t) startBeat(t)
    }

    // ── The reflex ──

    /**
     * The one reflex (§2.6), and only where she wrote it herself (`when talked over:`): nothing in
     * the app chooses for her, so until she writes one her voice goes on when he talks over her, and
     * her overlap beat is where she decides in the moment. His voice has run over hers for
     * [REFLEX_MILLIS], longer than a "yeah" or an "mm" of his takes, so a word of his under it trips
     * nothing. With "yield" her voice trails off at a word; with "finish the clause" she finishes the
     * clause she is in and goes no further; with "hold", or while a `hold` of hers stands, nothing is
     * done to her voice. She is told what happened, as a fact of her voice.
     */
    private fun reflex(t: Long) {
        val since = overSince ?: return
        if (reflexFired || t - since < REFLEX_MILLIS) return
        reflexFired = true
        if (holdStands || herLineOverHim) return
        when (choice() ?: return) {
            TalkedOverChoice.YIELD -> {
                voice.trailOff()
                cancelQueued()
                counts.trailOffs.incrementAndGet()
                timeline.tell(t, "my voice faded at a word: he talked over me")
            }
            TalkedOverChoice.FINISH_THE_CLAUSE -> {
                cancelQueued()
                timeline.tell(t, "he talked over me: i finished the clause i was in and went no further")
            }
            TalkedOverChoice.HOLD -> Unit
        }
    }

    /** What her voice does when he talks over her, as she last wrote it; null until she has written one. */
    private fun choice(): TalkedOverChoice? = standing.talkedOver

    private fun cancelQueued() {
        // Every line queued so far stops at the clause her voice is in.
        voiceLines.values.forEach { line -> if (!line.reported) cancelLine(line) }
    }

    private fun cancelLine(line: SpokenLine) {
        line.cut = true
        cancelledLines += line.key
    }

    /** A line of hers is still going: being said, or handed to her voice and waiting its turn there. */
    private fun lineGoing(): Boolean = voiceLines.values.any { !it.reported && !it.cut }

    // ── Armed lines ──

    private fun fireArmed(t: Long) {
        val r = ready
        val readyMoment = readyAt()
        // Her ready line is said at his pause as she last left it: nothing of the app's throws it away for having waited.
        if (r != null && readyMoment != null && t >= readyMoment) {
            ready = null
            readySaidAtPause = hisSpeechEndedAt
            readySaidWords = r.words
            if (sayArmed(r, t)) counts.readySaid.incrementAndGet() else counts.readyNotSaid.incrementAndGet()
        }
        val c = cutAtBreath
        val breath = breathAt()
        if (c != null && breath != null && t >= breath) {
            cutAtBreath = null
            if (sayArmed(c, t)) counts.cutsSaid.incrementAndGet() else counts.cutsNotSaid.incrementAndGet()
        }
    }

    /**
     * A ready line or a cut at his breath whose moment has come. It is said aloud as an answer when
     * he was talking to her; when he was not (overheard speech), it is her speaking up on her own
     * and goes by decision 5 like any `say:` ([wayFor]). Where aloud does not fit, her words go to
     * him in the chat and she is told. True when it was said aloud.
     */
    private fun sayArmed(armed: Armed, t: Long): Boolean = when (wayFor(t)) {
        Way.CHAT -> {
            writeLine(WrittenLine(t).also { it.text.append(armed.words) })
            timeline.tell(t, "my ${armed.what} went to him in the chat, not aloud: ${notAloudWhy(t)}")
            false
        }
        Way.ANSWER -> {
            speakLine(armed.words, t, onOwn = false, voiceId = armed.voiceId)
            true
        }
        Way.ON_OWN -> {
            speakLine(armed.words, t, onOwn = true, voiceId = armed.voiceId)
            true
        }
    }

    /**
     * Arms a line of hers for his pause, and hands it to her voice at once so that its first
     * clause is made ahead where her voice can ([HerVoiceAhead]): said under the same id, she
     * starts on it the moment he stops (CONTINUOUS_PLAN §2.4, "ready: its first clause is
     * synthesized and held"). Her voice makes nothing audible of it until it is said.
     */
    private fun armReady(words: String, armedAt: Long, what: String = "ready line"): Armed {
        val id = ids.incrementAndGet()
        try {
            (voice as? HerVoiceAhead)?.prepare(id, words)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Her voice could not make a ready line ahead: ${e.javaClass.simpleName}")
        }
        return Armed(words, armedAt, atBreath = false, what = what, voiceId = id)
    }

    // ── Beats ──

    private suspend fun startBeat(t: Long) {
        // Only one of her: a beat runs only with her turn, and never waits for it here. While another call of
        // hers has it (a step of an outing, a reply outside her stream, her notebook pass) no beat starts.
        val hold = turn.tryBeat()
        if (hold == null) {
            turnBusy = true
            if (turnWaitSince == null) turnWaitSince = t
            turnWaitFor = turn.held?.holder ?: turnWaitFor
            // His words are waiting: a call that gives way to him gives her turn back, at once or after its short while (a
            // call that serves him only for words that came after it began). What she is busy with of her own ends by itself.
            if (typedSinceBeat || heardSinceBeat || calledSinceBeat) hisWordsAt?.let { turn.startle(it) }
            return
        }
        beatHold = hold
        tellOfOutside()
        // A beat that had to wait for something of hers outside her stream is told so, when the wait was long enough to notice.
        val waitedSince = turnWaitSince
        val waitedFor = turnWaitFor
        turnWaitSince = null
        turnWaitFor = null
        // Only a beat that starts as her turn comes free waited for it: one that comes later was simply not due before.
        val startsAsFreed = turnChangedAt?.let { t - it <= TOLD_WAIT_MILLIS } == true
        if (waitedSince != null && waitedFor != null && waitedFor != HerTurn.Holder.BEAT && startsAsFreed && t - waitedSince >= TOLD_WAIT_MILLIS) {
            timeline.tell(t, HerTurn.waitedLine(waitedFor, t - waitedSince))
        }
        if (t - bodyReadAt >= BODY_AT_BEAT_MILLIS) {
            bodyReadAt = Long.MIN_VALUE / 2
            refreshBody(t)
        } else if (asleepUntil?.let { it <= t } == true) {
            // Her time to wake came since her sleep was last read: it is read again first, so that the beat she
            // wakes into is the one that knows she slept.
            readSleep(t)
        }
        val facts = tempoFacts(t)
        val next = Tempo.next(facts)
        val state = next.state
        val compaction = compactionDue(t, state)
        decide(t)
        // She hears him only when her brain takes sound on its route and her ears really hand her his voice as
        // sound: a brain that could hear, given only the phone's transcript, is told it reads a transcript.
        hears = timeline.soundFed && try {
            link.hears()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        val running: Running
        val request: BeatPrompt.Request
        // A beat in which the floor is open, not one of her short listening beats: her stores are looked at for what moved.
        val open = compaction == Compaction.Large.NONE && next.why != Tempo.Why.LISTENING && next.why != Tempo.Why.OVERLAP
        if (open) notesChangedOutside()
        val pfx = prefixFor(t) ?: run {
            notBefore = t + PROMPT_RETRY_MILLIS
            endTurn()
            return
        }
        // Whether a kid was in front of her is asked at every beat; where it cannot be told, her lines are checked.
        val kid = guarded("tell whether a kid was in front of her") { self.kidInFront(t) } ?: true
        if (compaction != Compaction.Large.NONE) {
            val stamp = LiveTimeline.Stamp(zone())
            val pairs = window.all
            val range = if (compaction == Compaction.Large.PIECE) window.pieceRange() else pairs.indices
            if (range.isEmpty()) {
                lastLargeAt = t
                compactionHeldUntil = t + COMPACTION_RETRY_MILLIS
                endTurn()
                return
            }
            // Nothing of the world is left in it to fold (her own folds, or thinned where she wrote nothing): no ask comes for it.
            if (window.keptAlready(range)) {
                lastLargeAt = t
                compactionHeldUntil = t + COMPACTION_RETRY_MILLIS
                endTurn()
                return
            }
            val from = pairs[range.first].atMillis
            val to = pairs.getOrNull(range.last + 1)?.atMillis ?: t
            // On the clock alone, under the limit, nothing has to make room: the ask says so, and nothing from her leaves it as it is.
            val clockOnly = compaction == Compaction.Large.WHOLE && Compaction.clockOnly(window.tokens, windowLimit())
            val ask = when {
                compaction == Compaction.Large.PIECE -> Compaction.pieceAsk(stamp.at(from), stamp.at(to))
                clockOnly -> Compaction.clockAsk(stamp.at(from))
                else -> Compaction.wholeAsk(stamp.at(from))
            }
            running = Running(ids.incrementAndGet(), next.why ?: Tempo.Why.SILENCE, state, t, "${stamp.at(t)} $ask", null, compaction, range, from, to, kid, clockOnly = clockOnly)
            request = BeatPrompt.request(
                pfx, window, running.world, emptyList(),
                maxTokens = if (compaction == Compaction.Large.PIECE) BeatPrompt.PIECE_TOKENS else BeatPrompt.WHOLE_TOKENS,
                own = state != Tempo.State.WITH_HIM
            )
        } else {
            val model = selfModel(t)
            val changes = told?.let { SelfModel.changes(it, model, zone()) }.orEmpty() + ownTailChanges(state, t) + startChanges(t, open)
            told = model
            val delta = timeline.take(t, hears)
            // What her look came to is in this beat: a beat with room to speak, whatever he is doing, and its pictures ride on it and on no other.
            // A step of her outing rides on this beat, whatever made it due: what is in front of her out there comes after what
            // reached her meanwhile, and goes with this beat only (her window keeps a short line in its place).
            val step = pendingStep
            pendingStep = null
            // The beat right after a line of hers ran out of room has the room to speak in, whatever brought it.
            val carryOn = carryOnDue
            carryOnDue = false
            val lookPics = lookPictures
            // What he showed her rides on this beat, unless it waited past its while for one (she slept through him): then it is
            // let go unseen. The beat his call brought to her sleep takes it, however long that beat was in coming.
            val shownPics = if (shownPictures.isNotEmpty() && t - shownAt > SHOWN_KEEP_MILLIS && !stirredSinceBeat) {
                timeline.tell(t, SHOWN_LET_GO)
                emptyList()
            } else {
                shownPictures
            }
            val pictures = lookPics + shownPics + step?.pictures.orEmpty()
            val looked = lookWaiting || shownWaiting
            lookPictures = emptyList()
            lookWaiting = false
            shownPictures = emptyList()
            shownWaiting = false
            val why = if (looked) Tempo.Why.EVENT else next.why ?: Tempo.Why.EVENT
            val world = BeatPrompt.newestWorld(delta, changes)
            running = Running(
                ids.incrementAndGet(), why, state, t, if (step != null) world + "\n" + STEP_KEPT else world, delta, compaction, IntRange.EMPTY, 0, 0,
                kid || step?.kid == true, heTalking = hisSpeech, step = step
            )
            running.pictured = lookPics.isNotEmpty()
            running.shownPictured = shownPics.isNotEmpty()
            running.stirred = why == Tempo.Why.STIRRED
            running.stirredByVoice = stirredByVoice
            running.stirredByCall = stirredByCall
            stirredSinceBeat = false
            request = BeatPrompt.request(
                pfx, window, if (step != null) world + "\n\n" + step.text else world, delta.sounds,
                maxTokens = if (step != null || carryOn) maxOf(BeatPrompt.roomFor(why), BeatPrompt.SPEAKING_TOKENS) else BeatPrompt.roomFor(why),
                // A beat that his message brought in her sleep is his, not her own time.
                own = state != Tempo.State.WITH_HIM && !running.stirred,
                pictures = pictures
            )
            // Every settled stretch of his talk to her that had reached her mind by now is in this beat or an earlier one.
            pendingRows.forEach { it.given = true }
            // Words of a voice the phone could not be sure is his are outside text for a command of hers, for a while (I3).
            for (piece in delta.unsure) {
                // A settled stretch holds the words of the readings that led up to it.
                if (piece.settled) unsureGiven.removeAll { (_, old) -> !old.settled && old.sinceMillis >= piece.sinceMillis && old.endMillis <= piece.endMillis }
                unsureGiven.addLast(t to piece)
            }
            while (unsureGiven.size > MAX_UNSURE_GIVEN) unsureGiven.removeFirst()
            heardSinceBeat = false
            resultSinceBeat = false
            running.tookToHer = heardToHerSinceBeat
            heardToHerSinceBeat = false
            typedSinceBeat = false
            running.tookCall = calledSinceBeat
            calledSinceBeat = false
            eventSinceBeat?.let { if (next.why == Tempo.Why.EVENT) eventBroughtAt[it] = t }
            eventSinceBeat = null
            if (why == Tempo.Why.LISTENING) counts.listening.incrementAndGet()
            // The longest gap between her beats while he talks is counted (N8, D56): numbers only.
            if (hisSpeech) {
                lastHeardBeatAt?.let { prev -> counts.maxGapWhileHeTalksMillis.accumulateAndGet(t - prev) { a, b -> maxOf(a, b) } }
                lastHeardBeatAt = t
            } else {
                lastHeardBeatAt = null
            }
        }
        if (state != Tempo.State.WITH_HIM) backFromOuting = false
        counts.beats.incrementAndGet()
        lastBeatStartAt = t
        beat = running
        // When her last beat began is kept with her stream's record, for a stream that starts after this one breaks off.
        try {
            self.beatStarted(t)
        } catch (e: Exception) {
            Log.w(TAG, "When her beat began was not kept: ${e.javaClass.simpleName}")
        }
        lastBeatInSpeech = hisSpeech || herSpeaking || lineGoing()
        val id = running.id
        val outcome = Outcome()
        val job = checkNotNull(beats).launch { runBeat(id, request, outcome) }
        // The end of a beat is reported however it ends, also when it is cancelled before it ever ran (her
        // mind stopping), so that the next beat is never kept waiting for one that will not come (I14).
        job.invokeOnCompletion { cause -> control.trySend(Signal.Done(id, outcome, cut = cause != null)) }
        running.job = job
    }

    private suspend fun runBeat(id: Long, request: BeatPrompt.Request, outcome: Outcome) {
        val stream = BeatParse.Stream()
        try {
            outcome.result = link.beat(request) { piece ->
                val early = stream.feed(piece)
                outcome.text = stream.text
                early.forEach { control.trySend(Signal.Early(id, it)) }
            }
            // A line it ran out of room in the middle of is half a line: nothing of it is armed, and no half clause of it is said.
            stream.finish(cutOff = outcome.result?.usage?.cutOff == true).forEach { control.trySend(Signal.Early(id, it)) }
            outcome.half = stream.half
        } catch (e: CancellationException) {
            throw e
        } catch (e: MindLinkException) {
            outcome.failure = e
            brokeOff(stream, outcome)
        } catch (e: Exception) {
            outcome.failure = MindLinkException(MindLinkException.Kind.OTHER, null, e)
            brokeOff(stream, outcome)
        } finally {
            outcome.text = stream.text
        }
    }

    /**
     * A beat whose stream broke off partway ended where it broke: a line it was in the middle of
     * is half a line, as one that ran out of room is. Nothing of it is handed on, and it is read
     * as cut off: a ready or a cut there is not armed, a command is not run, and a note, next,
     * sleep or go line there stays a thought.
     */
    private fun brokeOff(stream: BeatParse.Stream, outcome: Outcome) {
        stream.finish(cutOff = true)
        outcome.half = stream.half
    }

    /**
     * In a beat of her own time (NEAR or ALONE), the facts her blank page used to give her about
     * a moment of her own ([MindSelf.ownTail]): all of them the first time, then only the lines
     * that changed, so that her window is not filled with the same facts beat after beat.
     */
    private suspend fun ownTailChanges(state: Tempo.State, t: Long): List<String> {
        if (state != Tempo.State.NEAR && state != Tempo.State.ALONE) return emptyList()
        val tail = guarded("read the facts of her own time") { self.ownTail(t) } ?: return emptyList()
        // A line is new when more than its numbers changed: an age that moved on is not told again.
        val keys = tail.map(::tailKey)
        val fresh = tail.filterIndexed { i, _ -> keys[i] !in toldTail }
        toldTail = keys
        return fresh.map { "my own time: " + LiveTimeline.clean(it) }
    }

    private fun tailKey(line: String): String = line.replace(DIGITS, "#")

    /**
     * The start of her stream: kept from beat to beat, so that the host keeps it cached, and made
     * again from her stores when a new day begins on his clock, how she hears him changes, she
     * folded her whole window, she woke, or her notes changed where her stream did not see
     * ([rebuildWhy]). She is told each time it is made again, and why. What moves in it between
     * those times is told to her as change lines ([startChanges]).
     */
    private suspend fun prefixFor(t: Long): String? {
        val day = dayOf(t)
        val held = prefix
        // What the rules of her stream say follows his settings, what her own time offers and what a look comes to: read
        // again now and then, and at once where his switches for her own life, her actions or a look read otherwise; the
        // start is made again when the rules would read otherwise, so that they stay true. His switch for time of her own is
        // among them: her rules and "you, now" both say what it means, and she is told the switch at once.
        val key = listOf(current.ownLife, current.actions, current.ownTimeOn, current.notificationShowsWords, lookNow?.rule)
        val rulesAgain = if (held != null && (t - rulesReadAt >= BODY_EVERY_MILLIS || key != prefixKey)) rulesNow(t) else null
        val why = when {
            rebuildWhy != null -> rebuildWhy
            held == null -> null
            day != prefixDay -> StreamChanges.Rebuilt.NEW_DAY
            prefixHears != hears -> StreamChanges.Rebuilt.HEARS
            rulesAgain != null && rulesAgain != prefixRules -> StreamChanges.Rebuilt.SETTINGS
            else -> {
                prefixKey = key
                return held
            }
        }
        val prompt = guarded("build her prompt") { self.prompt(t) } ?: return null
        herPrompt = prompt
        awakeSince = guarded("read when she woke") { self.awakeSince() }
        val model = selfModel(t)
        told = model
        val rules = rulesAgain ?: rulesNow(t)
        val built = BeatPrompt.stablePrefix(
            herPrompt = prompt.text,
            talk = prompt.talk,
            rules = rules,
            self = model,
            atMillis = t,
            zone = zone()
        )
        prefix = built
        prefixDay = day
        prefixHears = hears
        prefixRules = rules
        prefixKey = key
        rebuildWhy = null
        // What the start shows is what she has been told: its pages, her feelings as they stand, her notes as they are.
        shownPages.values.removeAll { it == null }
        prompt.shownPages.forEach { shownPages[it] = null }
        toldFeelings = guarded("read how she feels") { self.feelings(t) }?.let(StreamChanges::byWords)
        notesMark = guarded("read the mark of her notes") { self.notesMark() }
        // Made again, not made for the first time: she is told, and why, once (I13). His switch for time of her own is
        // told in its own words, which say what changed; any other change of the rules by the line for a new start.
        val ownTimeWas = prefixOwnTimeOn
        val ownTimeSwitched = ownTimeWas != null && ownTimeWas != current.ownTimeOn
        if (ownTimeSwitched) {
            // Switched on while the day's spend for her own time is past his cap, her gap is not hers to choose yet: the line
            // says so, beside the line of her slowing (with when it eases), and never "at the gap you choose".
            val line = when {
                !current.ownTimeOn -> OWN_TIME_SWITCHED_OFF
                decision?.ownSlowed == true -> OWN_TIME_SWITCHED_ON_SLOWED
                else -> OWN_TIME_SWITCHED_ON
            }
            timeline.tell(t, line)
        }
        if (startBuilt && why != null && !(ownTimeSwitched && why == StreamChanges.Rebuilt.SETTINGS)) timeline.tell(t, StreamChanges.rebuiltLine(why))
        prefixOwnTimeOn = current.ownTimeOn
        startBuilt = true
        return built
    }

    /** The rules of her stream as his settings, her own time and a look stand at [t] ([BeatPrompt.rules]). */
    private suspend fun rulesNow(t: Long): String {
        rulesReadAt = t
        val marks = guarded("read what her own time offers") { self.ownMarks(t) }
        return BeatPrompt.rules(
            hearsSound = hears,
            ownLife = current.ownLife,
            actions = current.actions,
            ownTimeOn = current.ownTimeOn,
            keepsHeard = current.keepsHeard,
            rein = current.rein,
            own = marks,
            lookFact = lookNow?.rule,
            notificationShowsWords = current.notificationShowsWords,
            voice = guarded("read her own voice") { self.voice() }.orEmpty()
        )
    }

    /** Her notes changed where her stream did not see (her notebook pass, her sleep, an outing): the start of her stream is made again from them. */
    private suspend fun notesChangedOutside() {
        val was = notesMark ?: return
        val mark = guarded("read the mark of her notes") { self.notesMark() } ?: return
        if (mark != was) rebuildWhy = rebuildWhy ?: StreamChanges.Rebuilt.NOTES
    }

    /**
     * What moved in the start of her stream since she was last told, for the world of the beat
     * that starts at [t]: her clock when it is due, and, in a beat with the floor [open], how her
     * feelings stand now and a page of her files that fits what he said since.
     */
    private suspend fun startChanges(t: Long, open: Boolean): List<String> {
        val out = ArrayList<String>()
        if (StreamChanges.clockDue(toldTokyoHour, lastBeatStartAt, t)) {
            out += StreamChanges.clockLine(t, zone())
            toldTokyoHour = StreamChanges.tokyoHour(t)
        }
        // 1.0.19: one plain fact, once on this phone, when her hands on his screen are first connected.
        guarded("read the news of her hands") { self.handsNews(t) }?.let { out += it }
        if (!open) return out
        guarded("read how she feels") { self.feelings(t) }?.let { read ->
            val now = StreamChanges.byWords(read)
            // The clock is all the app adds: a feeling is reported as it fades, never set (BIO_EMOTIONS).
            toldFeelings?.let { out += StreamChanges.feelingLines(it, now, t) }
            toldFeelings = now
        }
        if (talkSincePage) {
            talkSincePage = false
            // Her own notes on what is being said come first, ahead of a page of her files: newer than any page.
            val shownNotes = herPrompt?.shownNotes.orEmpty() + notesShownInBeats.keys
            val notes = guarded("pick her notes") { self.notesFor(hisNewest.toList(), herNewest, shownNotes, notesInLastBeat) }
            notesInLastBeat = notes?.keys.orEmpty()
            notes?.let {
                it.keys.forEach { key -> notesShownInBeats[key] = t }
                notesReplaceable += it.keys
                out += it.text
            }
            guarded("pick a page of her files") { self.pageFor(hisNewest.toList(), herNewest, shownPages.keys.toSet()) }?.let { page ->
                shownPages[page.label] = t
                out += StreamChanges.pageLines(page)
            }
        }
        return out
    }

    /** Something he said or wrote to her: the newest two are what a page of her files is picked by. */
    private fun noteHis(text: String) {
        hisNewest.addFirst(text)
        while (hisNewest.size > 2) hisNewest.removeLast()
        talkSincePage = true
    }

    /**
     * She set or let go feelings in a beat herself ([felt]): they are hers as she wrote them, and
     * are not told back to her as a change. Her other feelings stay as she was last told them.
     */
    private suspend fun ownFeelings(felt: List<com.opendroid.ai.core.persona.PersonaMood.Felt>, t: Long) {
        val told = toldFeelings ?: return
        val now = guarded("read how she feels") { self.feelings(t) }?.let(StreamChanges::byWords) ?: return
        val next = LinkedHashMap(told)
        for (one in felt) {
            val stands = now[one.words]
            if (stands != null) next[one.words] = stands else next.remove(one.words)
        }
        toldFeelings = next
    }

    private fun dayOf(t: Long): Long {
        val z = zone()
        return (t + z.getOffset(t)) / MindLedger.DAY_MILLIS
    }

    private suspend fun selfModel(t: Long): SelfModel {
        val brain = try {
            link.brain()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SelfModel.Brain(SelfModel.BRAIN_NOT_KNOWN, "", SelfModel.READERS_NOT_KNOWN)
        }
        val d = decision
        // 1.0.22: her purse, which she feels as a person feels money: the lower of what is left of her day's talk and own-time budgets.
        com.opendroid.ai.core.life.inner.InnerLife.current?.money(
            listOfNotNull(
                com.opendroid.ai.core.life.inner.Money.fraction(d?.talkUsdLeft, current.governor.talkUsdPerDay),
                if (current.ownTimeOn) com.opendroid.ai.core.life.inner.Money.fraction(d?.ownUsdLeft, current.governor.ownUsdPerDay) else null
            ).minOrNull()
        )
        return SelfModel(
            body = bodyFacts.body,
            senses = SelfModel.Senses(
                hearing = when {
                    bodyFacts.earsWaitForHim -> SelfModel.Hearing.WAIT_FOR_HIM
                    !bodyFacts.earsOpen -> SelfModel.Hearing.CLOSED
                    hears -> SelfModel.Hearing.SOUND
                    else -> SelfModel.Hearing.TRANSCRIPT
                },
                // Her ears say whether he is heard over her voice where they say it; otherwise her earbuds do.
                overHerVoice = bodyFacts.hearsOverHerVoice ?: (bodyFacts.body.earbuds != null && bodyFacts.body.earbuds != SelfModel.Earbuds.NONE),
                look = lookNow?.sight
            ),
            brain = brain,
            budget = SelfModel.Budget(
                talkUsdLeft = d?.talkUsdLeft,
                talkUsdCap = current.governor.talkUsdPerDay,
                ownUsdLeft = d?.ownUsdLeft,
                ownUsdCap = current.governor.ownUsdPerDay,
                slowedBecause = d?.slowedBecause?.words,
                ownSlowed = d?.ownSlowed == true,
                ownTimeOn = current.ownTimeOn
            ),
            awakeSinceMillis = awakeSince,
            talkedOver = SelfModel.TalkedOver(choice()),
            health = bodyFacts.health
        )
    }

    // ── What streams in ──

    private suspend fun onEarly(id: Long, early: BeatParse.Early) {
        val running = beat?.takeIf { it.id == id } ?: return
        // A compaction is never said: it is her folding her own window.
        if (running.compaction != Compaction.Large.NONE) return
        val t = now()
        // In a beat his message brought in her sleep, a line to say wakes her before a word of it goes out.
        if (running.stirred && asleepAt(t) && (early is BeatParse.Early.Clause || (early is BeatParse.Early.Line && early.act?.speaks == true))) {
            wakeTo(t, running.stirredByVoice, running.stirredByCall)
        }
        if (running.kid) {
            when (early) {
                // A kid was in front of her: no word of a line to say goes out before the whole line is checked.
                is BeatParse.Early.Clause -> {
                    running.kidHeld.getOrPut(early.index) { ArrayList() } += early
                    return
                }
                is BeatParse.Early.Line -> {
                    val held = running.kidHeld.remove(early.index).orEmpty()
                    if (BeatParse.notKeptToSay(early.text, early.act, kid = true)) {
                        // Not kept (§1.4): nothing of it is said or written; it is counted and she is told at the beat's end.
                        running.staleLines += early.index
                        return
                    }
                    held.forEach { onClause(running, it, t) }
                }
            }
        }
        when (early) {
            is BeatParse.Early.Clause -> onClause(running, early, t)
            is BeatParse.Early.Line -> onLine(running, early, t)
        }
    }

    private fun onClause(running: Running, clause: BeatParse.Early.Clause, t: Long) {
        if (clause.index in running.staleLines) return
        when (clause.kind) {
            BeatParse.Speaking.CUT_NOW -> {
                val i = clause.index
                running.writtenLines[i]?.let { written ->
                    appendWritten(running, i, written, clause)
                    return
                }
                running.speakingLines[i]?.let { line ->
                    queueClause(running, clause, t, onOwn = line.onOwn)
                    return
                }
                // The first words of her cut-in: they go out as she writes them, however long he talked meanwhile. To cut in on him while he is not talking to her is to speak up on her own (decision 5).
                when (wayFor(t)) {
                    Way.CHAT -> {
                        counts.cutsNotSaid.incrementAndGet()
                        timeline.tell(t, "my cut-in went to him in the chat, not aloud: ${notAloudWhy(t)}")
                        val written = WrittenLine(t)
                        running.writtenLines[i] = written
                        appendWritten(running, i, written, clause)
                    }
                    Way.ANSWER -> {
                        counts.cutsSaid.incrementAndGet()
                        queueClause(running, clause, t, onOwn = false)
                    }
                    Way.ON_OWN -> {
                        counts.cutsSaid.incrementAndGet()
                        queueClause(running, clause, t, onOwn = true)
                    }
                }
            }
            BeatParse.Speaking.CHANGE -> {
                // A line of hers still going, said or waiting its turn in her voice: she drops it for the new words.
                if (running.speakingLines[clause.index] == null && (herSpeaking || lineGoing())) {
                    // She changes course: what she was saying fades at a word, and the new words follow.
                    ownTrailAt = t
                    voice.trailOff()
                    cancelQueued()
                }
                queueClause(running, clause, t, onOwn = false)
            }
            BeatParse.Speaking.SAY -> {
                val i = clause.index
                running.writtenLines[i]?.let { written ->
                    appendWritten(running, i, written, clause)
                    return
                }
                running.speakingLines[i]?.let { line ->
                    queueClause(running, clause, t, onOwn = line.onOwn)
                    return
                }
                // The first words of the line: where it goes is decided once, here, and it goes now, over him if he is talking.
                when (wayFor(t)) {
                    Way.CHAT -> {
                        // Near him or with him, a line she meant to say and that is written instead is told, with the one thing that held it (I13).
                        notAloud(t, heSpokeFirst(t))?.takeUnless { it.alone }?.let { timeline.tell(t, "my line went to him in the chat, not aloud: ${it.words}") }
                        val written = WrittenLine(t)
                        running.writtenLines[i] = written
                        appendWritten(running, i, written, clause)
                    }
                    Way.ANSWER -> queueClause(running, clause, t, onOwn = false)
                    Way.ON_OWN -> queueClause(running, clause, t, onOwn = true)
                }
            }
        }
    }

    private fun appendWritten(running: Running, index: Int, written: WrittenLine, clause: BeatParse.Early.Clause) {
        if (written.text.isNotEmpty() && clause.text.isNotEmpty()) written.text.append(' ')
        written.text.append(clause.text)
        if (clause.last) {
            writeLine(written)
            running.writtenLines.remove(index)
            running.staleLines += index
        }
    }

    private fun queueClause(running: Running, clause: BeatParse.Early.Clause, t: Long, onOwn: Boolean) {
        val line = running.speakingLines.getOrPut(clause.index) {
            // She begins to speak while he talks, in a beat that began while he talked: she talks over him, as she chose.
            if (running.heTalking && hisSpeech && !herSpeaking && !lineGoing()) herLineOverHim = true
            SpokenLine(ids.incrementAndGet(), t, onOwn).also { voiceLines[it.key] = it }
        }
        val unsaid = line.unsaid
        if (unsaid != null) {
            // Her voice failed on this line: what follows of it goes to him in the chat with the clause it failed on.
            if (clause.text.isNotBlank()) unsaid.append(' ').append(clause.text)
        } else if (clause.text.isNotBlank() && !line.cut) {
            val u = Utterance(ids.incrementAndGet(), line, clause.text)
            line.clauses += u
            timeline.noteLine(u.voiceId, u.text)
            running.spoke = true
            voiceQueue.trySend(u)
        }
        if (clause.last) {
            line.ended = true
            maybeReport(line)
        }
    }

    private suspend fun onLine(running: Running, early: BeatParse.Early.Line, t: Long) {
        val act = early.act ?: return
        when (act) {
            // A hold of hers stands until she writes another way for her voice to go when he talks over her.
            is BeatParse.Act.Hold -> holdStands = true
            is BeatParse.Act.GoOn, is BeatParse.Act.Change -> holdStands = false
            is BeatParse.Act.Ready -> {
                // The newest beat wins: a ready line replaces the last, and ready: none clears it.
                ready = act.words?.let { armReady(it, running.startedAt) }
                // Written for a pause of his at which her ready line before it was said already, while this beat was on its
                // way: it is for his next pause, and she is told so at once, with what was said and what is held.
                val pause = hisSpeechEndedAt
                val said = readySaidWords
                if (act.words != null && pause != null && said != null && readySaidAtPause == pause && running.startedAt < pause) {
                    timeline.tell(t, readyHeldLine(said, act.words))
                }
            }
            is BeatParse.Act.Cut -> if (act.atBreath) cutAtBreath = Armed(act.words, running.startedAt, atBreath = true)
            is BeatParse.Act.Stop, is BeatParse.Act.Yield -> {
                holdStands = false
                if (herSpeaking || lineGoing()) {
                    ownTrailAt = t
                    voice.trailOff()
                    cancelQueued()
                }
            }
            is BeatParse.Act.TalkedOver -> {
                holdStands = false
                saveStanding(standing.copy(talkedOver = act.choice))
            }
            is BeatParse.Act.Attend -> attend = act.what
            else -> Unit
        }
    }

    private suspend fun onDone(done: Signal.Done) {
        val running = beat?.takeIf { it.id == done.beat } ?: return
        beat = null
        try {
            putAway(running, done)
        } finally {
            // What she wrote in the beat is put away: her turn is free for her next beat, or for another call of hers.
            endTurn()
        }
    }

    private suspend fun putAway(running: Running, done: Signal.Done) {
        val t = now()
        val outcome = done.outcome
        val result = outcome.result
        val failure = outcome.failure
        // Only her mind stopping cancels a beat, and a fold of her window that gave way to him: nothing else cuts one short.
        val cut = done.cut || running.cut
        result?.let { noteUsage(running, it, t) }
        val written = (result?.withoutReasoning ?: outcome.text).trim()
        if (failure != null) {
            onFailure(failure, t, partway = written.isNotEmpty(), brokeInALine = outcome.half != null)
            // The picture of her look went with this beat and with no other: it is gone, and she is told that she did not get it.
            if (running.pictured && written.isEmpty()) timeline.tell(t, LOOK_LOST)
            if (running.shownPictured && written.isEmpty()) timeline.tell(t, SHOWN_LOST)
            // What he wrote or said in it is still unanswered: her next beat comes as soon as the
            // wait after a failure allows, not at the pace of a silence.
            if (running.why == Tempo.Why.TYPED) typedSinceBeat = true
            if (running.delta?.hisSpans?.isNotEmpty() == true) heardSinceBeat = true
            if (running.tookToHer) heardToHerSinceBeat = true
            if (running.tookCall) calledSinceBeat = true
            if (running.stirred) stirredSinceBeat = true
            // He is with her and her brain did not answer: he is shown why, once until her beats come back.
            // 1.0.28: also when he wrote or spoke to her from anywhere else, so that a turn of his never goes unanswered without a word.
            val hisTurn = running.state == Tempo.State.WITH_HIM || running.why == Tempo.Why.TYPED || running.tookToHer || running.tookCall
            if (hisTurn && !shownFailed) {
                shownFailed = true
                guarded("show him her beat failed") { self.beatFailed(failure) }
            }
        } else if (!cut) {
            failuresInRow = 0
            com.opendroid.ai.core.alive.HerHealth.ok(com.opendroid.ai.core.alive.HerHealth.Part.BRAIN, "my last beat came back")
            if (shownFailed) {
                shownFailed = false
                guarded("show him her beats are back") { self.beatsBack() }
            }
        }
        if (running.compaction != Compaction.Large.NONE) {
            // A fold that gave way to him folded nothing, and she is told (I13).
            if (running.cut) timeline.tell(t, foldGaveWayLine(running.cutBy))
            // A fold that broke off partway keeps the lines she finished in it, and not the one it broke off in.
            val finished = if (failure != null && outcome.half != null) written.lines().dropLast(1).joinToString("\n").trim() else written
            // What she keeps of her window keeps no line that was not kept for a kid either (§1.4).
            foldWindow(running, if (running.kid) BeatParse.parse(finished, kid = true).kept else finished, failed = failure != null, t = t)
            return
        }
        // Lines still being said when the beat ended are said as far as they got.
        running.speakingLines.values.forEach { line ->
            if (!line.ended) {
                line.ended = true
                maybeReport(line)
            }
        }
        // A line still being written to him goes to the chat as far as it got, unless her mind stopped
        // under it: then it stays hers in the window, and nothing more of it is sent.
        if (!cut) running.writtenLines.values.forEach { if (it.text.isNotBlank()) writeLine(it) }
        val half = outcome.half
        // What of a half last line went out before the room ran out: whole clauses of it, said or written.
        val halfWentOut = half != null && (running.speakingLines[half.index]?.clauses?.isNotEmpty() == true || running.writtenLines[half.index]?.text?.isNotBlank() == true)
        val parsed = BeatParse.parse(written, cutOff = cut || half != null, life = if (current.ownLife) lifeKinds() else null, kid = running.kid)
        // Her window keeps her beat as she wrote it, without the lines that were not kept for a kid (§1.4), and
        // nothing else: the app writes no line on her side. A beat that did not go through, or that was cut off before
        // her first line, has no turn of hers: its world is given again as the start of the world after it.
        val her = parsed.kept
        val wroteNothing = (failure != null || cut) && her.isBlank()
        if (parsed.kidLinesDropped > 0) timeline.tell(t, KidGuard.NOT_KEPT)
        val delta = running.delta
        window.add(
            BeatPrompt.Window.Pair(
                atMillis = running.startedAt,
                world = running.world,
                sounds = delta?.sounds.orEmpty(),
                her = if (wroteNothing) "" else her,
                heard = parsed.heard,
                hisSpans = delta?.hisSpans.orEmpty(),
                unanswered = wroteNothing
            )
        )
        // Her heard: lines are her memory of the talk to her that this beat was given (decision 6): kept for his rows
        // only where she heard his voice herself; of a transcript the row is the transcript, and of overheard speech nothing is kept.
        if (delta != null && hears && delta.toHerSpans.isNotEmpty()) {
            val from = delta.toHerSpans.minOf { it.first }
            val to = delta.toHerSpans.maxOf { it.last }
            parsed.heard.forEach { heardNotes += HeardNote(from, to, it, delta.overHerVoice) }
        }
        // A beat whose stream broke off is told as one ([onFailure]); this is a beat that ran out of room. Her next beat comes
        // at once, with the room to speak in, so that she can carry on from where it stopped, or not: a line that runs long is hers.
        if (!cut && failure == null && half != null && half.act?.speaks == true) {
            timeline.tell(t, roomOutLine(half.text, halfWentOut))
            carryOnDue = true
        }
        // What she wrote in a beat that carried a step of her outing answers that step, as far as it got: the host of her
        // outings carries out her do: line, and what she sees next comes in a later beat.
        // A beat his voice, his message or a call brought carries her step beside him: with no do: line in it she is still
        // out there, on the same page ([com.opendroid.ai.core.life.OutingStep.Next.StillThere]).
        running.step?.let { step ->
            if (failure != null && written.isBlank()) step.noAnswer() else step.answer(written, cutOff = half != null || failure != null, aside = running.why in STEP_ASIDE)
        }
        // A beat his message brought in her sleep: it has woken her already ([stirFor]); should she still be marked asleep,
        // she wakes now, unless a sleep: line in it puts her down again.
        if (running.stirred && !cut && failure == null && asleepAt(t) && parsed.moment.sleep == null) {
            wakeTo(t, running.stirredByVoice, running.stirredByCall)
        }
        applyKept(parsed, t, own = running.state != Tempo.State.WITH_HIM && !running.stirred, beatAt = running.startedAt, outThere = running.step)
        smallCompaction(running, t)
    }

    private fun lifeKinds(): Set<com.opendroid.ai.core.life.OutingKind.Kind> = com.opendroid.ai.core.life.OutingKind.Kind.entries.toSet()

    private fun noteUsage(running: Running, result: MindLink.Result, t: Long) {
        val usage = result.usage
        rate = rate.copy(
            limitRequests = usage.limitRequests ?: rate.limitRequests,
            remainingRequests = usage.remainingRequests ?: rate.remainingRequests,
            limitTokens = usage.limitTokens ?: rate.limitTokens,
            remainingTokens = usage.remainingTokens ?: rate.remainingTokens
        )
        val own = running.state != Tempo.State.WITH_HIM
        ledger.record(
            MindLedger.Beat(
                at = t,
                own = own,
                usd = Governor.usd(result.model, usage),
                promptTokens = usage.promptTokens,
                cachedTokens = usage.cachedTokens,
                completionTokens = usage.completionTokens
            )
        )
        decide(t)
    }

    /**
     * A beat failed. [partway]: it wrote something before it broke off; [brokeInALine]: it broke
     * off in the middle of a line, which went no further and was not acted on.
     */
    private fun onFailure(failure: MindLinkException, t: Long, partway: Boolean = false, brokeInALine: Boolean = false) {
        counts.failed.incrementAndGet()
        failuresInRow++
        notBefore = t + (FAILURE_BACKOFF_MILLIS shl (failuresInRow - 1).coerceIn(0, 5)).coerceAtMost(MAX_BACKOFF_MILLIS)
        if (failure.kind == MindLinkException.Kind.RATE_LIMITED) rate = rate.copy(lastLimitedAt = t)
        val why = when (failure.kind) {
            MindLinkException.Kind.RATE_LIMITED -> "the service my brain runs on said too many beats came too fast"
            MindLinkException.Kind.REFUSED -> "the service my brain runs on declined it"
            MindLinkException.Kind.NOT_SENT -> "the phone did not send it: his settings for the service my brain runs on do not let it through (a route he does not allow, or no access or address set)"
            MindLinkException.Kind.UNREACHED -> if (partway) "the connection to my brain dropped" else "nothing reached my brain: the network, or a stream that broke off"
            MindLinkException.Kind.OTHER -> "something failed on the way"
        }
        timeline.tell(
            t,
            when {
                !partway -> "my last beat did not go through: $why"
                !brokeInALine -> "my last beat broke off partway: $why; every line i finished in it stands"
                else -> "my last beat broke off partway: $why; every line i finished in it stands, and the line it broke off in went no further and was not acted on"
            }
        )
        // Shown to him too, in the Mind tab and Settings, with the service's status where it gave one (1.0.28): never only in her stream.
        com.opendroid.ai.core.alive.HerHealth.fail(com.opendroid.ai.core.alive.HerHealth.Part.BRAIN, "my last beat did not go through: $why" + (failure.status?.let { " (status $it)" } ?: ""))
        decide(t)
    }

    private suspend fun applyKept(parsed: BeatParse.Beat, t: Long, own: Boolean, beatAt: Long = t, outThere: HerTurn.Step? = null) {
        val moment = parsed.moment
        if (moment.thoughts.isNotEmpty() || moment.notes.isNotEmpty() || moment.feelings.isNotEmpty() || moment.wonders.isNotEmpty() ||
            parsed.drives.isNotEmpty() || parsed.kidLinesDropped > 0
        ) {
            guarded("keep") { self.keep(Kept(t, moment, parsed.drives, herPrompt?.shownNotes.orEmpty() + notesReplaceable, parsed.kidLinesDropped)) }
            // What she changed herself in this beat is in front of her as she wrote it: no change is told of it, and her
            // own note is no reason to make the start of her stream again.
            if (moment.feelings.isNotEmpty()) ownFeelings(moment.feelings, t)
            if (moment.notes.isNotEmpty() && notesMark != null) notesMark = guarded("read the mark of her notes") { self.notesMark() } ?: notesMark
        }
        parsed.recalls.forEach { words ->
            val found = guarded("recall") { self.recall(words, t) }.orEmpty()
            timeline.tell(t, if (found.isEmpty()) "i tried to recall \"${LiveTimeline.quoted(words)}\": nothing of my notes or thoughts came up" else "i recall: " + found.joinToString(" / "))
        }
        // Time of her own is off: a gap she names is kept for when it is on again, and she is told (I13).
        if (moment.wish != null && !current.ownTimeOn) timeline.tell(t, NEXT_OWN_TIME_OFF)
        if (moment.wishText != null) {
            val next = Tempo.afterWish(standing, moment.wish, t, zone())
            if (next != null) {
                saveStanding(next)
                // A gap she named outside the bounds is moved to the nearest one inside them: she is told (I13).
                gapMovedLine(Tempo.askedMillis(moment.wish, t, zone()))?.let { timeline.tell(t, it) }
            } else {
                timeline.tell(t, "my next: line named no gap i can read; my gap stays as it was")
            }
        }
        moment.command?.let { command ->
            // A look is no command for the phone's planner: where she can use the phone, it is taken through the camera at his asking.
            val lookAt = if (current.actions) com.opendroid.ai.core.life.eyes.HisLook.parse(command) else null
            // In a beat out on her outing it is carried out as anywhere in her stream. What is in front of her out there is
            // other people's words: they go with it as words from outside, so a command that repeats them waits for his yes (I3).
            val outside = unsureOutside(t) + outThere?.text?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            if (lookAt != null) lookAtHisAsking(lookAt, command, beatAt, t) else guarded("act") { self.act(MindAct.Command(command, own, outside = outside.distinct())) }
        }
        // A note line of hers that would change a fixed point of hers stays among her thoughts, and she is told why, once.
        moment.fixedKept.forEach { (line, point) -> timeline.tell(t, com.opendroid.ai.core.persona.PersonaFixedPoints.toldLine(line, point)) }
        // Nothing she tried to start vanishes: a command line that is not carried out is handed on with why, and she is told.
        moment.unrun.forEach { line ->
            guarded("act") { self.act(MindAct.NotRun(line.command, line.reason)) }
            timeline.tell(t, "my command \"${LiveTimeline.quoted(line.command)}\" was not run: " + notRunWhy(line.reason))
        }
        // A go: line the app cannot start does not vanish without a word: it stays among her thoughts, and she is told (I13).
        moment.outing?.let { go -> if (go.runs) guarded("act") { self.act(MindAct.Go(go)) } else timeline.tell(t, goNotReadLine(go.words)) }
        moment.sleep?.let { ask ->
            // Time of her own is off: she cannot lie down from her stream, so nothing is done, and she is told (I13).
            if (!current.ownTimeOn) return@let timeline.tell(t, SLEEP_OWN_TIME_OFF)
            guarded("act") { self.act(MindAct.Sleep(ask, moment.sleepText.orEmpty())) }
            // Lying down: her sleep is looked at from here on (a line the app could not read leaves her awake).
            readSleep(t)
        }
        // A sleep: line that names no time the app can read leaves her awake, and she is told.
        if (moment.sleepNotRead) timeline.tell(t, sleepNotReadLine(moment.sleepText.orEmpty()))
    }

    private fun wrote(words: String): String = if (words.isBlank()) "" else " (i wrote: ${LiveTimeline.quoted(words)})"

    /** What she is told of a `go:` line the app cannot start, with what it reads. (With her own life off a go: line is a thought like any other.) */
    private fun goNotReadLine(words: String): String =
        "my go: line${wrote(words)} started nothing; it stays among my thoughts."

    /** What she is told of a `sleep:` line the app cannot read. */
    private fun sleepNotReadLine(words: String): String =
        "my sleep: line${wrote(words)} named no time the phone could read: i am still awake."

    /**
     * What she is told when the gap she named with `next:` is outside what a gap can be, or null when it is inside: the plain
     * fact of when her next beat of her own time comes. The bounds are in her rules already; nothing here says her line was
     * changed, or where else to go.
     */
    private fun gapMovedLine(askedMillis: Long?): String? = when {
        askedMillis == null -> null
        askedMillis > Tempo.MAX_GAP_MILLIS -> GAP_LONGEST
        askedMillis < Tempo.MIN_GAP_MILLIS -> GAP_SHORTEST
        else -> null
    }

    /**
     * She wrote `>> look` in the beat that started at [beatAt]. It is a look at his asking when he
     * spoke or wrote to her shortly before that beat, in a voice the phone is sure is his, and no
     * look went with those words yet: then one picture is taken through the app's one look path
     * ([MindSelf.lookForHim]), beside her beats, and what it came to is in her next beat
     * ([onLooked]). Otherwise no picture is taken, the chat keeps why, and she is told.
     */
    private suspend fun lookAtHisAsking(at: com.opendroid.ai.core.life.OutingKind.LookAt, command: String, beatAt: Long, t: Long) {
        val asked = toHerLastAt
        val whyNot = when {
            lookJob != null || lookWaiting -> LOOK_ON_ITS_WAY
            asked == null || beatAt - asked > REPLY_WINDOW_MILLIS -> LOOK_NOT_ASKED + if (current.ownLife) "; on my own it is go: look" else ""
            toHerLastUnsure -> com.opendroid.ai.core.life.eyes.HisLook.NOT_HIS_ASKING
            lookedForAt == asked -> LOOK_HAD
            else -> null
        }
        if (whyNot != null) {
            timeline.tell(t, com.opendroid.ai.core.life.eyes.HisLook.streamNotTaken(whyNot))
            guarded("keep that no look was taken") { self.lookNotTaken(command, whyNot) }
            return
        }
        lookedForAt = asked
        lookJob = checkNotNull(beats).launch {
            val seen = guarded("look at his asking") { self.lookForHim(at, command) }
            control.trySend(Signal.Looked(seen))
        }
    }

    /**
     * Her look is over: what it came to goes onto her timeline, its pictures are held for her
     * next beat only, and that beat comes at once. A look that broke off is told as one.
     */
    private fun onLooked(seen: Looked?) {
        lookJob = null
        val t = now()
        val looked = seen ?: Looked(listOf(com.opendroid.ai.core.life.eyes.HisLook.streamNotTaken("the camera broke off")))
        looked.lines.forEach { timeline.tell(t, it) }
        lookPictures = looked.pictures
        lookWaiting = true
    }

    /**
     * The phone hands her what it was given of his screen when he called her up (his side button):
     * its lines go onto her timeline, and a picture that passed her ages check is something he
     * showed her, held as one he sent is ([show]): it rides on her next beat only, which comes at
     * once while she is awake, and one that waits past its while (she slept through him) is let go
     * unseen and she is told. In memory only (I6).
     */
    fun hand(looked: Looked) {
        if (!stopped) control.trySend(Signal.Handed(looked))
    }

    private fun onHanded(looked: Looked) {
        val t = now()
        looked.lines.forEach { timeline.tell(t, it) }
        if (looked.pictures.isNotEmpty()) {
            shownPictures = shownPictures + looked.pictures
            shownAt = t
        }
        shownWaiting = true
    }

    /**
     * He showed her something (a picture he sent, a picture of his screen for what he asked): its [lines] go onto her
     * timeline, and its [pictures] are held for her next beat only, which comes at once while she is awake. Nothing of it
     * is kept: after that beat the pictures are gone (I6). [typed]: his words with it, onto her timeline as typed with
     * them, so that they are in the same beat. Safe from any thread; false once her mind has stopped.
     */
    fun show(lines: List<String>, pictures: List<String>, typed: String?, atMillis: Long): Boolean =
        !stopped && control.trySend(Signal.Shown(lines, pictures, typed, atMillis)).isSuccess

    private suspend fun onShown(lines: List<String>, pictures: List<String>, typed: String?, at: Long) {
        lines.forEach { timeline.tell(at, it) }
        if (pictures.isNotEmpty()) {
            shownPictures = shownPictures + pictures
            shownAt = at
        }
        shownWaiting = true
        // His words with it are taken here, in the same turn of her loop, so that the beat that takes the picture takes them too.
        typed?.let { onPercept(Typed(at, it)) }
    }

    private fun notRunWhy(reason: com.opendroid.ai.core.persona.PersonaActionRows.NotRun): String = notRunWords(reason)

    private suspend fun <T> guarded(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Her stream could not $what: ${e.javaClass.simpleName}")
        null
    }

    private suspend fun saveStanding(next: Standing) {
        standing = next
        guarded("keep her standing choices") { self.saveStanding(next) }
    }

    // ── Compaction ──

    private suspend fun smallCompaction(running: Running, t: Long) {
        val yielded = running.why == Tempo.Why.CUE
        val drops = Compaction.smallDrops(window.audioSeconds(), yielded)
        if (drops.isNotEmpty()) {
            timeline.dropSound(window.dropSound(drops).map { it.id })
            counts.smallCompactions.incrementAndGet()
        }
        // His rows: every settled stretch of his talk to her that a beat of hers has taken.
        writeRows { it.given }
        // Her heard: lines that no stretch of his talk to her took up (it was overheard, or never settled) are let go.
        heardNotes.removeAll { t - it.to > HEARD_NOTE_KEEP_MILLIS }
    }

    /**
     * Writes his rows in the chat (CONTINUOUS_PLAN "Changed, the chat"): each settled stretch of
     * his talk to her among those [due] becomes one row, stamped at the start of that stretch, so
     * that the chat reads in the order things were said whenever a row is written. Overheard
     * speech and other voices never get here.
     */
    private suspend fun writeRows(due: (PendingRow) -> Boolean) {
        val rows = takeRows(due)
        if (rows.isNotEmpty()) guarded("write his rows") { self.hisRows(rows) }
    }

    private fun takeRows(due: (PendingRow) -> Boolean): List<HisRow> {
        val taken = pendingRows.filter(due).sortedBy { it.chunk.sinceMillis }
        if (taken.isEmpty()) return emptyList()
        pendingRows.removeAll(taken.toSet())
        return taken.mapNotNull { rowOf(it.chunk) }
    }

    /**
     * His row of one settled stretch: her own `heard:` lines of it where she heard his voice
     * herself and he counts them as her memories (decision 6); otherwise, and for any stretch she
     * wrote no such line of, the phone's settled transcript, marked as one.
     */
    private fun rowOf(chunk: HeardChunk): HisRow? {
        val notes = heardNotes.filter { it.from < chunk.endMillis && it.to > chunk.sinceMillis }
        heardNotes.removeAll(notes.toSet())
        val hers = if (current.keepsHeard) notes.joinToString(" ") { it.text.trim() }.trim() else ""
        val text = hers.ifEmpty { chunk.text.trim() }
        if (text.isEmpty()) return null
        return HisRow(chunk.sinceMillis, text, chunk.overHerVoice || (hers.isNotEmpty() && notes.any { it.over }), fromTranscript = hers.isEmpty())
    }

    /**
     * His rows that are due before a line of hers that began at [lineAt] is put in the chat: the
     * settled stretches of his talk to her from before it, so that his words stand above her
     * answer. While she hears his voice herself, only those a beat of hers has taken (her memory
     * of their last seconds comes with that beat).
     */
    private fun rowsBefore(lineAt: Long): List<HisRow> = takeRows { it.chunk.sinceMillis < lineAt && (!hears || it.given) }

    /**
     * What a fold beat of hers comes to. [written] is what she finished in it; [failed]: her brain was not reached for
     * it, or the call broke off.
     */
    private suspend fun foldWindow(running: Running, writtenRaw: String, failed: Boolean, t: Long) {
        // What i once said of myself that is not so is not folded into what i keep ([SelfLimits]).
        val written = com.opendroid.ai.core.persona.SelfLimits.withoutDenials(writtenRaw)
        if (running.cut) {
            // It gave way to him: nothing was folded or thinned, all of it is in front of her as it was, and she was told.
            lastLargeAt = t
            compactionHeldUntil = t + COMPACTION_RETRY_MILLIS
            return
        }
        if (failed && written.isBlank()) {
            // Her brain was not reached, or broke off before a whole line: a delay of the world, not her silence. Nothing
            // is folded or thinned, all of it is in front of her as it was, and the fold may come again after the wait, as
            // any beat that did not go through: the ask never reached her. She was told the beat did not go through.
            compactionHeldUntil = t + COMPACTION_RETRY_MILLIS
            return
        }
        lastLargeAt = t
        if (written.isBlank()) {
            // On the clock alone, under the limit: nothing had to make room, and it stays in front of her as it is. The
            // clock's fold comes again in its hour.
            if (running.clockOnly) return
            // Nothing from her: that is hers, and the ask does not come again for this stretch. It is thinned without her
            // instead, oldest first and only as far as makes room: what reached her in it goes, except his own words to her,
            // every line she wrote in it stays, and she is told plainly.
            val gone: List<LiveTimeline.Sound>
            val to: Long
            if (running.compaction == Compaction.Large.WHOLE) {
                val target = (windowLimit() * Compaction.THIN_TO_PART).toInt()
                val sounds = ArrayList<LiveTimeline.Sound>()
                var last = -1
                for (i in 0 until window.size) {
                    if (window.tokens <= target) break
                    sounds += window.thin(i..i)
                    last = i
                }
                if (last < 0) {
                    compactionHeldUntil = t + COMPACTION_RETRY_MILLIS
                    return
                }
                gone = sounds
                to = window.all.getOrNull(last + 1)?.atMillis ?: running.foldTo
            } else {
                gone = window.thin(running.foldRange)
                to = running.foldTo
            }
            timeline.dropSound(gone.map { it.id })
            // What its beats brought up of her pages and her notes is no longer in front of her as it was: it can come
            // up again with its subject, as after a fold.
            freeShownIn(running.foldFrom, to)
            timeline.tell(t, thinnedLine(running.foldFrom, to, zone()))
            compactionHeldUntil = t + COMPACTION_RETRY_MILLIS
            return
        }
        counts.compactions.incrementAndGet()
        writeRows { it.given }
        val gone = if (running.compaction == Compaction.Large.WHOLE) {
            val sounds = window.clear()
            window.add(
                BeatPrompt.Window.Pair(
                    atMillis = running.foldFrom,
                    world = "${LiveTimeline.Stamp(zone()).at(running.foldFrom)} to ${LiveTimeline.Stamp(zone()).at(running.foldTo)}: $WHOLE_FOLDED",
                    sounds = emptyList(),
                    her = written,
                    heard = emptyList(),
                    folded = true
                )
            )
            // The stable start is made again from her stores at a whole compaction, and she is told.
            rebuildWhy = StreamChanges.Rebuilt.FOLD
            // The pages she was given in her beats went with the window she folded.
            shownPages.values.removeAll { it != null }
            // So did the notes her beats brought up: those in the new start are what is in front of her now.
            notesShownInBeats.clear()
            notesReplaceable.clear()
            sounds
        } else {
            freeShownIn(running.foldFrom, running.foldTo)
            window.fold(running.foldRange, running.foldFrom, running.foldTo, written, zone())
        }
        timeline.dropSound(gone.map { it.id })
    }

    /**
     * A page of her files given in a stretch of her window from [from] until [until] that she folded, or that was
     * thinned, is no longer in front of her as it was: it can be given again. So can a note of hers brought up there:
     * what she thought comes back when its subject does.
     */
    private fun freeShownIn(from: Long, until: Long) {
        shownPages.values.removeAll { it != null && it >= from && it < until }
        notesShownInBeats.values.removeAll { it >= from && it < until }
    }

    // ── Her voice ──

    private val voiceLines = ConcurrentHashMap<Long, SpokenLine>()

    private suspend fun speakQueue() {
        for (u in voiceQueue) {
            if (u.line.key in cancelledLines) {
                control.trySend(Signal.Spoken(u, null))
                continue
            }
            var failed = false
            val result = try {
                voice.speak(u.voiceId, u.text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Her voice could not speak a line: ${e.javaClass.simpleName}")
                failed = true
                // Nothing more of this line is tried aloud: what is left of it goes to him in the chat ([onSpoken]).
                cancelledLines += u.line.key
                null
            }
            control.trySend(Signal.Spoken(u, result, failed))
        }
    }

    private fun onSpoken(u: Utterance, result: SpokenResult?, failed: Boolean = false) {
        val line = u.line
        if (result != null) {
            line.results[u.voiceId] = result
            if (result.trailedOff) line.trailedOff = true
            if (!result.finished) cancelLine(line)
        } else {
            line.skipped += u.voiceId
            // Her voice failed on it, and nothing had stopped the line before: her words do not vanish. This clause and
            // every clause of the line after it go to him in the chat, and she is told ([maybeReport]).
            if (failed && !line.cut && line.unsaid == null) {
                val from = line.clauses.indexOf(u)
                line.unsaid = StringBuilder(line.clauses.drop(from.coerceAtLeast(0)).joinToString(" ") { it.text })
            }
            cancelLine(line)
        }
        maybeReport(line)
    }

    /** Once every clause of a line has been spoken or skipped, it goes to the chat as what he heard of it. */
    private fun maybeReport(line: SpokenLine) {
        if (line.reported || !line.ended) return
        if (line.clauses.any { it.voiceId !in line.results && it.voiceId !in line.skipped }) return
        line.reported = true
        voiceLines.remove(line.key)
        val heard = buildString {
            for (u in line.clauses) {
                val r = line.results[u.voiceId] ?: break
                val part = u.text.take(r.heardUntilChar.coerceIn(0, u.text.length)).trim()
                if (part.isNotEmpty()) {
                    if (isNotEmpty()) append(' ')
                    append(part)
                }
                if (!r.finished) break
            }
        }
        if (heard.isNotEmpty()) {
            herNewest = heard
            counts.linesAloud.incrementAndGet()
            val his = rowsBefore(line.atMillis)
            scope?.launch {
                if (his.isNotEmpty()) guarded("write his rows") { self.hisRows(his) }
                guarded("write her line") { self.herLine(HerLine(line.atMillis, heard, aloud = true, trailedOff = line.trailedOff)) }
            }
        }
        // What her voice could not say of it goes to him in the chat, after what he heard, and she is told which words.
        val unsaid = line.unsaid?.toString()?.trim().orEmpty()
        if (unsaid.isNotEmpty()) {
            val t = now()
            writeLine(WrittenLine(maxOf(t, line.atMillis + 1)).also { it.text.append(unsaid) })
            timeline.tell(t, "my voice could not say \"${LiveTimeline.quoted(unsaid)}\": it went to him in the chat instead")
        }
    }


    private fun speakLine(words: String, t: Long, onOwn: Boolean, voiceId: Long? = null) {
        val line = SpokenLine(ids.incrementAndGet(), t, onOwn)
        voiceLines[line.key] = line
        val u = Utterance(voiceId ?: ids.incrementAndGet(), line, words)
        line.clauses += u
        line.ended = true
        timeline.noteLine(u.voiceId, words)
        voiceQueue.trySend(u)
    }

    private fun writeLine(written: WrittenLine) {
        val text = written.text.toString().trim()
        if (text.isEmpty()) return
        herNewest = text
        counts.linesToChat.incrementAndGet()
        val scope = scope ?: return
        val his = rowsBefore(written.atMillis)
        // 1.0.23: lines that follow one another come as a person types them: each after the time it takes her to put it in, by
        // her state ([Bias.typingMillis]: quicker keyed up, slower tired). A first line is not held, and the lines keep their order.
        val inner = com.opendroid.ai.core.life.inner.InnerLife.current
        val burst = lastChatLineAt != 0L && written.atMillis - lastChatLineAt in 0..BURST_WINDOW_MILLIS
        lastChatLineAt = written.atMillis
        val pause = if (burst && inner != null) com.opendroid.ai.core.life.inner.Bias.typingMillis(text.length, inner.biasMind()) / 2 else 0L
        val before = chatChain
        chatChain = scope.launch {
            before?.join()
            if (pause > 0) kotlinx.coroutines.delay(pause)
            if (his.isNotEmpty()) guarded("write his rows") { self.hisRows(his) }
            guarded("write her line") { self.herLine(HerLine(written.atMillis, text, aloud = false)) }
        }
    }

    /** The chat line before, so that a burst of lines is written in order, and when the last one was written. */
    private var chatChain: kotlinx.coroutines.Job? = null
    private var lastChatLineAt = 0L

    /**
     * He spoke to her or typed to her just now: a line of hers is an answer, not her speaking up
     * on her own. His speech that was not to her (overheard) never makes it one.
     */
    private fun heSpokeFirst(t: Long): Boolean = toHerLastAt?.let { t - it <= REPLY_WINDOW_MILLIS } == true

    /** Where a line of hers that starts now goes. */
    private enum class Way { ANSWER, ON_OWN, CHAT }

    /**
     * Decision 5, for a line of hers that starts at [t]: aloud as an answer, aloud as her speaking
     * up on her own (counted against his number an hour), or to the chat.
     */
    private fun wayFor(t: Long): Way {
        val replying = heSpokeFirst(t)
        return when {
            notAloud(t, replying) != null -> Way.CHAT
            replying -> Way.ANSWER
            else -> {
                spokenOnOwn.addLast(t)
                Way.ON_OWN
            }
        }
    }

    /** Why a line she meant to say went to the chat instead, for what she is told (I13): the one thing that held it. */
    private fun notAloudWhy(t: Long): String = notAloud(t, heSpokeFirst(t))?.words ?: NOT_ALOUD_NOW

    /** The words of his speech in front of her lately that the phone could not be sure were his: outside text for a command of hers (I3). */
    private fun unsureOutside(t: Long): List<String> {
        while (unsureGiven.isNotEmpty() && t - unsureGiven.first().first > UNSURE_OUTSIDE_MILLIS) unsureGiven.removeFirst()
        return unsureGiven.map { it.second.text.trim() }.distinct()
    }

    /** Why a line of hers is not said aloud: in the words she is told it in; [alone] when it is only that he is not there. */
    private class NotAloud(val words: String, val alone: Boolean = false)

    /**
     * Decision 5: whether a `say:` of hers that starts at [t] is said aloud; null when it is, else
     * the one thing that holds it. An answer to him while he is with her is said. Speaking up on
     * her own is, only where he set it so, while the screen is on and unlocked, the phone stands
     * open, or earbuds are in with her session; never during his calls, his media or his quiet
     * hours; and no more than his number an hour. Otherwise it goes to the chat.
     */
    private fun notAloud(t: Long, replying: Boolean): NotAloud? {
        val state = Tempo.state(tempoFacts(t))
        if (state == Tempo.State.ALONE || state == Tempo.State.ASLEEP) return NotAloud(NOT_ALOUD_ALONE, alone = true)
        // What she says when he has not just talked to her is her speaking up on her own.
        val lead = if (replying) "" else "he was not talking to me, and "
        if (bodyFacts.inCall) return NotAloud(lead + "he is in a call")
        if (replying) return if (state == Tempo.State.WITH_HIM) null else NotAloud("he is no longer with me")
        if (!current.speaksOnOwn) return NotAloud(lead + "he has speaking up on my own switched off")
        if (!(bodyFacts.screenOnUnlocked || bodyFacts.openOnStand || bodyFacts.earbudsWithSession)) {
            return NotAloud(lead + "his screen is off or locked, the phone does not stand open and no earbuds are in")
        }
        if (bodyFacts.mediaPlaying) return NotAloud(lead + "his music or video is playing")
        if (bodyFacts.quietHours) return NotAloud(lead + "his quiet hours are on")
        while (spokenOnOwn.isNotEmpty() && t - spokenOnOwn.first() >= HOUR_MILLIS) spokenOnOwn.removeFirst()
        val most = current.speaksOnOwnPerHour
        if (spokenOnOwn.size >= most) {
            return NotAloud(lead + "he asked the phone to keep me to $most aloud an hour on my own, and this hour had them")
        }
        return null
    }

    companion object {
        private const val TAG = "HerMind"

        /** Lines of hers to the chat this close together are one burst: each comes after its typing time ([com.opendroid.ai.core.life.inner.Bias.typingMillis]). */
        const val BURST_WINDOW_MILLIS = 30_000L

        /** A beat that waited this long for her turn is told that it waited, and for what. */
        const val TOLD_WAIT_MILLIS = 1_500L

        /** A ready line is said at his pause of this long. */
        const val READY_SILENCE_MILLIS = 700L

        /** A cut at his breath fires at a pause this long. */
        const val BREATH_MILLIS = 250L

        /** His voice over hers this long fires the reflex (§2.6). */
        const val REFLEX_MILLIS = 1_200L

        /** What the app said would stop her voice counts for a line that stopped within this long of it. */
        const val STOP_WHY_MILLIS = 3_000L

        /** He spoke to her or typed this recently: her line is an answer. */
        const val REPLY_WINDOW_MILLIS = 20_000L

        /** What she is told when he switches time of her own off or on while her mind runs. */
        const val OWN_TIME_SWITCHED_OFF = "he switched time of my own off in his settings: from now my mind runs only while he is with me, and rests between his visits."
        const val OWN_TIME_SWITCHED_ON = "he switched time of my own on in his settings: my mind runs near him and alone again, at the gap i choose."

        /** ...switched on while today's spend for her own time is past his cap: it runs again, slowed ([OWN_SLOWED] says how, and when it eases). */
        const val OWN_TIME_SWITCHED_ON_SLOWED = "he switched time of my own on in his settings: my mind runs near him and alone again, " +
            "slowed for now: today's budget for my own time is spent."

        /** What her window keeps in the place of a step of her outing that rode on a beat: the page out there is not kept in her stream. */
        const val STEP_KEPT = "(a step of my outing was in front of me here: what was in front of me out there is not kept in my stream, what i wrote is)"

        /** What a fold of her window gave way to, as she is told it. */
        const val FOLD_FOR_HIS_VOICE = "his voice came"
        const val FOLD_FOR_TYPED = "he wrote"
        const val FOLD_FOR_HER_NAME = "he said my name"

        /** What her next beat is told of a fold of her window that gave way to him ([by]: what came): nothing of it was folded. */
        internal fun foldGaveWayLine(by: String?): String =
            "my folding of my stream into my own words gave way before it was done (${by ?: FOLD_FOR_HIS_VOICE}): nothing was folded, and all of it is still in front of me as it was."

        /** What she is told when the rules of her stream read otherwise now, for anything else than his switch for her own time: the line for a new start. */
        val RULES_CHANGED: String = StreamChanges.rebuiltLine(StreamChanges.Rebuilt.SETTINGS)

        /** What she is told of a `next:` or a `sleep:` line of hers while time of her own is off. */
        const val NEXT_OWN_TIME_OFF = "my next: line is kept as my gap for when time of my own is on again: it is switched off in his settings, and my mind runs only while he is with me."
        const val SLEEP_OWN_TIME_OFF = "my sleep: line did nothing: time of my own is switched off in his settings, so i stay awake."

        /** What stands for her whole stream once she folded it: what follows is her own words for it. */
        const val WHOLE_FOLDED = "my stream up to here, in my own words as i kept it. what follows is mine."

        /** Why a `>> look` took no picture: it was not at his asking. */
        const val LOOK_NOT_ASKED = "a look with >> look is at his asking, and he had not spoken or written to me in the 20 s before that beat"

        /** ...his asking had its look already. */
        const val LOOK_HAD = "one look goes with each time he asks, and this one had its look"

        /** ...or her last look has not reached her yet. */
        const val LOOK_ON_ITS_WAY = "a look of mine is still on its way to me"

        /** What she is told when the beat her look's picture rode on did not go through. */
        const val LOOK_LOST = "the picture of my look went with the beat that did not go through, and it is not kept: i did not see it."

        /** When her next beat of her own time comes, where the gap she named was longer or shorter than a gap can be. */
        const val GAP_LONGEST = "my next beat of my own time comes in 60 min."
        const val GAP_SHORTEST = "my next beat of my own time comes in 1 min."

        /**
         * What she is told when a line of hers ran out of the room of its beat ([half] as she wrote it, its mark included):
         * where it stopped, whether part of it went out, and that the beat after it came at once with the room to speak in.
         */
        fun roomOutLine(half: String, partWentOut: Boolean): String {
            val words = half.substringAfter(':').trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
            val at = (if (words.size > ROOM_OUT_WORDS) "…" else "") + words.takeLast(ROOM_OUT_WORDS).joinToString(" ")
            val after = "; the beat after it came at once, with the room to speak in."
            return if (partWentOut) {
                "my last line ran out of room in that beat: it stopped where my room ran out, at \"$at\", and the rest of it was not said$after"
            } else {
                "my last line ran out of room in that beat and was not said (it ran out at \"$at\")$after"
            }
        }

        private const val ROOM_OUT_WORDS = 8

        /**
         * What brings a beat beside her outing rather than for it: his voice, his message, a call, his pause, a stir. A step
         * such a beat carries, answered with no do: line, leaves her where she is out there.
         */
        private val STEP_ASIDE = setOf(Tempo.Why.TYPED, Tempo.Why.CALLED, Tempo.Why.LISTENING, Tempo.Why.OVERLAP, Tempo.Why.STIRRED, Tempo.Why.CUE)

        /**
         * What she is told when a ready line of hers ([y]) was written for a pause of his at which the ready line before it
         * ([x]) had been said already, while the beat that wrote it was on its way: it is held for his next pause.
         */
        fun readyHeldLine(x: String, y: String): String =
            "he paused while a beat of mine was still on its way: my ready line before it (\"${quotedReady(x)}\") went out at that pause, " +
                "and the one that beat wrote (\"${quotedReady(y)}\") is held for his next pause. say: says it now; ready: none lets it go."

        private fun quotedReady(words: String): String {
            val flat = words.replace(Regex("""\s+"""), " ").trim()
            return if (flat.length <= 120) flat else flat.take(120).trimEnd() + "…"
        }

        /** What she is told when a stretch of her stream was thinned without her, where a fold of it got nothing from her. */
        fun thinnedLine(fromMillis: Long, toMillis: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
            val stamp = LiveTimeline.Stamp(zone)
            return "what reached me in my stream from ${stamp.at(fromMillis)} to ${stamp.at(toMillis)} was past what fits: no words of mine came to keep it, so it is no longer in front of me as it was. " +
                "what he typed to me there and the phone's transcript of what he said to me stay, and every line i wrote in it stands."
        }

        /** What she is told when a picture he showed her rode on a beat that got no answer. */
        const val SHOWN_LOST = "the picture he showed me went with the beat that did not go through, and it is not kept: i did not see it."

        /** What she is told when a picture he showed her waited past its while for a beat of hers (she slept through him). */
        const val SHOWN_LET_GO = "a picture he showed me waited for a beat of mine longer than the phone holds one, and it was let go: i did not see it, and it is not kept."

        /** How long a picture he showed her is held for a beat of hers at most: memory only, and only for a beat. */
        const val SHOWN_KEEP_MILLIS = 2 * 60_000L

        /** How a new stream's first line opens when a stream ran before it; when and why that one stopped follows. */
        const val STREAM_AGAIN = "my stream starts again here."

        /** ...and how it ends: what a stop took, and what it did not. */
        const val FRONT_GONE = "what was in front of me then is gone: my notes, my thoughts and the chat are as i kept them."

        /** That her stream runs is kept this often: about when a stream that broke off without a word last ran. */
        const val ALIVE_EVERY_MILLIS = 5 * 60_000L

        /** What she is told when his cap for her own time is spent: she slows, she does not stop. The time it eases follows. */
        const val OWN_SLOWED =
            "my thinking on my own is slowed: today's budget for my own time is spent. alone i think once an hour, " +
                "near him every 10 min, and the phone's events bring no beat forward."

        /** ...and when the day's spend has eased. */
        const val OWN_PACE_BACK = "my thinking on my own is back at my own pace: the day's spend for my own time has eased."

        /** Why a line of hers is written and not said while she is alone: nobody is there to hear it. Not told: her rules say it. */
        const val NOT_ALOUD_ALONE = "he is not there"

        /** What she is told where a line went to the chat and what held it has changed by the time it is told. */
        const val NOT_ALOUD_NOW = "aloud did not fit at that moment"

        /**
         * What she is told when the governor slows her thinking while he talks ([slowed], why), or lets it go
         * back to its full pace (null). The same words as her "you, now" fact for it, which is then not told again.
         */
        internal fun slowedLine(slowed: Governor.Slowed?): String =
            if (slowed != null) "my thinking while he talks is slowed: ${slowed.words}" else "my thinking while he talks is back at its full pace"

        /**
         * Why a command line of hers was not run, in the words she is told it in: the app's reason for his row
         * ([com.opendroid.ai.core.persona.PersonaActionRows.NotRun.reason]) speaks of her to him, so each has its
         * own words here, said to her.
         */
        internal fun notRunWords(reason: com.opendroid.ai.core.persona.PersonaActionRows.NotRun): String = when (reason) {
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.ACTIONS_OFF -> "he has switched my own actions off in his settings"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NO_PLAN -> "the phone's planner gave no plan"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.ASKED -> "the phone's planner asked a question instead of making a plan"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.CALL_FAILED -> "the phone could not reach its planner"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NOTHING_TO_RUN -> "nothing in the plan could be run on this phone"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.STOPPED -> "it was stopped before a plan was made"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.TURNED_DOWN -> "he turned the plan down"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.LEFT_WAITING -> "the plan was still waiting for his yes when he wrote again, so it was withdrawn"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.STOPPED_WAITING -> "it was stopped while the plan was waiting for his yes"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NOT_LAST_LINE,
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NOT_THE_LAST_COMMAND -> "only the last command of a beat is carried out"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NOT_A_COMMAND -> "that line is too short, too long or without words, so i do not take it for a command"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.CUT_OFF,
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.MOMENT_CUT_OFF -> "my beat ended in the middle of it, so it may be incomplete"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.NOT_FROM_HERE -> "nothing can be started from where that line was written"
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.KEEPS_HER -> com.opendroid.ai.core.persona.PersonaFixedPoints.KEEPS
            com.opendroid.ai.core.persona.PersonaActionRows.NotRun.FAILED -> "something went wrong before the plan could start"
        }

        /** Words of a voice the phone could not be sure is his stay outside text for a command of hers this long. */
        const val UNSURE_OUTSIDE_MILLIS = 30 * 60_000L
        private const val MAX_UNSURE_GIVEN = 64

        /** A `heard:` line of hers that no row took up is let go after this long. */
        const val HEARD_NOTE_KEEP_MILLIS = 2 * 60_000L

        /** What the phone took as a command is remembered this long for the stretch it was said in, and no more than a few. */
        const val TOOK_BY_PHONE_MILLIS = 30_000L
        private const val MAX_TOOK_BY_PHONE = 8

        private val DIGITS = Regex("""\d+""")

        /** Her clock wakes a dozing phone only for a beat or a waking at least this far off. */
        const val ALARM_AFTER_MILLIS = 60_000L

        /** While she sleeps, her sleep is not looked at again sooner than this after a look. */
        const val SLEEP_LOOK_AGAIN_MILLIS = 60_000L

        /** Her body is read again this often between beats. */
        const val BODY_EVERY_MILLIS = 30_000L

        /** ...and at a beat, when it was last read longer ago than this. */
        const val BODY_AT_BEAT_MILLIS = 5_000L

        /** A compaction that did not fold is not asked again for this long. */
        const val COMPACTION_RETRY_MILLIS = 2 * 60_000L

        /** Her prompt could not be built: the next try is this much later. */
        const val PROMPT_RETRY_MILLIS = 30_000L

        /** While her mind runs, her counts go to her log no more often than this. */
        const val COUNTS_LOG_EVERY_MILLIS = 10 * 60_000L

        const val FAILURE_BACKOFF_MILLIS = 2_000L
        const val MAX_BACKOFF_MILLIS = 60_000L
        private const val HOUR_MILLIS = 60 * 60_000L
    }
}
