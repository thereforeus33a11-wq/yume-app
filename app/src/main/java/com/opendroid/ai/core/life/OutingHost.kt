package com.opendroid.ai.core.life

import android.content.Context
import android.util.Log
import com.opendroid.ai.core.life.eyes.CameraLook
import com.opendroid.ai.core.life.eyes.Eyes
import com.opendroid.ai.core.life.eyes.FoldState
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.life.eyes.HerLooks
import com.opendroid.ai.core.life.eyes.Looks
import com.opendroid.ai.core.life.eyes.Shot
import com.opendroid.ai.core.life.phone.LendRules
import com.opendroid.ai.core.life.phone.PhoneOuting
import com.opendroid.ai.core.life.phone.PhoneState
import com.opendroid.ai.core.life.phone.PhoneTime
import com.opendroid.ai.core.life.reading.Feeds
import com.opendroid.ai.core.life.reading.Glance
import com.opendroid.ai.core.life.reading.HerFeeds
import com.opendroid.ai.core.life.reading.HerFetcher
import com.opendroid.ai.core.life.reading.ReadingSpace
import com.opendroid.ai.core.life.reading.VeniceSearch
import com.opendroid.ai.core.life.reading.Wikipedia
import com.opendroid.ai.core.record.PhoneRecorder
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs her outings: one at a time, in the long-lived service, each a loop of
 * observe → step call → parse → carry out the verb, until she is done or a rule ends it.
 *
 * - She starts one with a `go:` line in a moment of hers; the loop hands it here ([go])
 *   and waits for nothing. It does not start while the service is not running ([start]
 *   has not been called: "her space is not awake"), while another runs, while she sleeps,
 *   with fewer than [OwnLedger.Start.OUTING] calls on her own left, or on a low battery or a
 *   hot phone. Each of those is logged as not started and she is told at her next moment.
 * - Before every step the rules of [OutingRules] are asked: switched off, asleep (I9),
 *   three guard refusals, power, and fewer than [OwnLedger.Start.STEP] calls left (I10) end
 *   it. His talk does not pause it: whether she comes back is hers. While her mind runs each step
 *   is a beat of her one stream ([Mind.inStream]), and his talk reaches her out there in it; the
 *   old way, her next step is told he came ([OutingPrompt.HE_CAME_LINE]). Its minutes and its
 *   steps are capped by his settings.
 * - A step is one call of hers ([Mind.step]); her verbs are carried out by code
 *   ([ReadingSpace]). Where her eyes are open when it starts ([Eyes]), she may have up to
 *   [LLMConfig.personaEyesPerOuting] pictures in front of her described (`look <n>`), each
 *   one call of hers ([OwnPurpose.EYES]) counted in the outing's calls. Her one `say:` of
 *   the outing goes to him through [Room]; nothing else from an outing reaches his chat,
 *   and a `>>` in a step is counted and never run (I1).
 * - It is logged ([HerLog]) with counts, titles and her search words, never what she
 *   thought, noted or felt (I8); [HerNow] says what she is doing for the notification. A
 *   RUNNING entry left by an app that was stopped is closed when the service starts again.
 * - When it ends, she comes back ([Mind.cameBack]): her next moment is brought forward and
 *   told what she did.
 * - A `go: look` is a look through the phone's camera ([Looks]), from her own moments only:
 *   never from a step, whose verbs have no camera. It starts only where [CameraLook.refusal]
 *   lets it (his screen on and unlocked, no call, no talk of his, the battery, the calls, the
 *   day's looks, no other app on a camera) and the fold of the phone has a camera facing that
 *   way. His talk, Stop, his screen going off and a call call it off while it runs (§1.1). Each
 *   frame stays in memory and goes to her eyes only; he is told each time she looks where his
 *   settings say so ([Room.looked]). What the describer wrote is shown to her at once in a
 *   moment of looking (one step of hers, [OutingPrompt.lookText]), a frame with a kid in it as
 *   kid only. The log gets the camera, the time and counts, never a description (I8).
 *
 * Nothing here reaches his phone: no plan, no action, no screen of his, no microphone.
 */
@Singleton
class OutingHost internal constructor(
    private val mind: Mind,
    private val sources: ReadingSpace.Sources,
    private val his: suspend () -> OutgoingGuard.His,
    private val ledger: OwnLedger,
    private val log: HerLog,
    private val herNow: HerNow,
    private val life: OwnLife,
    private val headlines: suspend (List<Feeds.Feed>, Long) -> Glance.Look,
    private val herFeeds: (LLMConfig) -> List<Feeds.Feed>,
    private val phone: Phone,
    private val clock: () -> Long,
    private val wait: suspend (Long) -> Unit,
    private val scope: CoroutineScope,
    /** How a go: that asks him first waits out [ASK_WAITS_MILLIS]; the same wait as the rest, unless a test holds it. */
    private val askWait: suspend (Long) -> Unit = wait,
    /** Her eyes, for pictures in what she reads; null where she has none. Never a camera. */
    private val eyes: Eyes? = null,
    /** Her camera looks, for a `go: look` from a moment of hers; null where she has none. Never handed to a step. */
    private val looks: Looks? = null,
    /** His clock at a time, as her moment of looking says it ("14:02"). */
    private val clockWords: (Long) -> String = { SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(it)) },
    /** Whether a search of hers goes to Venice web search too, as his settings stand ([VeniceSearch.on]). */
    private val webSearch: (LLMConfig) -> Boolean = { false },
    /** Phone time on his screen, lent ([PhoneTime]); null where there is none. */
    private val phoneTime: PhoneTime? = null,
    /** The phone's record, where an outing of hers on his screen goes as hers in his app. */
    private val recorder: PhoneRecorder = PhoneRecorder.NONE,
    /** The chance her hands move by on his screen: a new one each outing; a test seeds it. */
    private val chance: () -> java.util.Random = { java.util.Random() },
    /**
     * Where [start] reads and closes what an app that was stopped left (her log, his sound):
     * the disk's threads in the app, never the main thread the service starts on; in place
     * for a test, so that the room is in as soon as [start] returns.
     */
    private val disk: CoroutineDispatcher = Dispatchers.Unconfined,
    /** 1.0.16: her own settings written ([HerSettings]): the app's settings store, the same one his settings screen writes. */
    private val setSelf: suspend ((LLMConfig) -> LLMConfig) -> Unit = {},
    /** 1.0.16: a line for her next beat (what a setting of hers is now). */
    private val told: (Long, String) -> Unit = { _, _ -> }
) {
    @Inject
    constructor(
        engine: com.opendroid.ai.core.persona.PersonaEngine,
        settings: SettingsRepository,
        wikipedia: Wikipedia,
        fetcher: HerFetcher,
        feeds: Feeds,
        followed: HerFeeds,
        glance: Glance,
        hisDetails: HisDetails,
        ledger: OwnLedger,
        log: HerLog,
        herNow: HerNow,
        life: OwnLife,
        herEyes: com.opendroid.ai.core.life.eyes.HerSight,
        herLooks: HerLooks,
        venice: VeniceSearch,
        @ApplicationContext context: Context,
        hisScreen: com.opendroid.ai.core.life.phone.HisScreen,
        record: PhoneRecorder,
        presence: com.opendroid.ai.core.mind.MindPresence
    ) : this(
        mind = EngineMind(engine, settings),
        sources = object : ReadingSpace.Sources {
            override suspend fun search(words: String) = wikipedia.search(words)
            override suspend fun article(title: String, lang: String) = wikipedia.article(title, lang)
            override suspend fun fetch(url: String) = fetcher.fetch(url)
            override suspend fun feed(feed: Feeds.Feed) = feeds.read(feed)
            override fun follow(url: String, name: String) = followed.follow(url, name)
            override suspend fun image(url: String) = fetcher.image(url)
            override suspend fun webSearch(words: String) = venice.search(words)
        },
        his = hisDetails::read,
        ledger = ledger,
        log = log,
        herNow = herNow,
        life = life,
        headlines = { list, since -> glance.look(list, since, GLANCE_WAIT_MILLIS) },
        herFeeds = { config -> followed.all(config) },
        phone = AndroidPhone(context),
        clock = System::currentTimeMillis,
        wait = { delay(it) },
        scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
                Log.w(TAG, "An outing of hers failed: ${e.javaClass.simpleName}")
            }
        ),
        eyes = herEyes,
        looks = herLooks,
        webSearch = VeniceSearch::on,
        phoneTime = hisScreen,
        recorder = record,
        disk = Dispatchers.IO,
        setSelf = { change -> settings.updateConfig(change) },
        told = { at, line -> presence.tell(at, line) }
    )

    /** What the host asks of her: her settings, her state, one step, and what is kept when she comes back. */
    interface Mind {
        suspend fun config(): LLMConfig

        /** Her own time and her own life are on. */
        fun lifeOn(config: LLMConfig): Boolean

        /** Her thoughts are in her prompts on her route as things are set. */
        fun thoughtsShown(config: LLMConfig): Boolean
        suspend fun asleep(): Boolean

        /**
         * One step of hers over [outing]'s text, or null when the call failed. With [kid],
         * something marked as a kid's is in front of her ([KidGuard]). With [look], it is her
         * moment of looking after a look through the camera.
         */
        suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, look: Boolean): OutingStep.Step?

        /**
         * [step], with [pictures] she sees herself riding on its turn: pictures in front of her
         * that her own model is shown ([ReadingSpace.shownPictures]), or the frames of a look
         * ([CameraLook.shownFrames]). In memory only (I6).
         */
        suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, look: Boolean, pictures: List<String>): OutingStep.Step? =
            step(outing, sayUsed, nowMillis, kid, look)

        /**
         * One step of hers on his screen, lent, in [app]: [step], with her library offered the
         * pages about the app she is in.
         */
        suspend fun phoneStep(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, pictures: List<String>, app: String): OutingStep.Step? =
            step(outing, sayUsed, nowMillis, kid, look = false, pictures = pictures)

        /** Her body for her hands on his screen at [nowMillis] (1.0.19). */
        suspend fun body(nowMillis: Long): com.opendroid.ai.core.life.phone.MotorModel.Body = com.opendroid.ai.core.life.phone.MotorModel.Body()

        /** Something happened to her on his screen that matters to her (1.0.19), appraised as [appraisal]. */
        fun happened(appraisal: com.opendroid.ai.core.persona.AffectModel.Appraisal, nowMillis: Long) {}

        /** She is back: [back] is kept for her next moment, which is brought forward. */
        suspend fun cameBack(back: Back, nowMillis: Long)

        /** A `go:` of hers did not start: she is told at her next moment. */
        suspend fun missed(words: String, why: HerLog.NotStarted)

        /**
         * She goes out ([words]: her go: line), said before the outing's first step: her stream is
         * told so, and goes on while she is out. [stillOut] says whether that outing still runs.
         */
        fun wentOut(words: String, kind: OutingKind.Kind, stillOut: () -> Boolean) = Unit

        /**
         * Her mind runs, and each step of hers is a beat of her one stream ([step] there): his voice and his
         * messages reach her out there in those beats as anywhere, so the outing does not stop for his talk.
         */
        fun inStream(): Boolean = false
    }

    /** The app around the host: where her one line to him goes. Given by the service when it starts. */
    interface Room {
        suspend fun said(line: String, atMillis: Long)

        /**
         * His settings ask him first ([LLMConfig.personaOutingsAsk]): he is asked to let an
         * outing of [kind] start, for [maxMinutes] at most. Her words are not shown. For a
         * look, [camera] says what she would look through ([CameraLook.askWords]).
         */
        suspend fun ask(kind: HerLog.Kind, maxMinutes: Int, atMillis: Long, camera: String) = Unit

        /** The question is over: answered, not answered in time, or dropped. */
        fun askOver() = Unit

        /**
         * She looked through [camera] ("back camera") at [atMillis], and his settings say he is
         * told each time: the camera and the time only, never what was seen.
         */
        suspend fun looked(camera: String, atMillis: Long) = Unit
    }

    /** The phone's power, for the rules. */
    fun interface Phone {
        fun power(): Power
    }

    data class Power(val batteryPercent: Int, val charging: Boolean, val thermalStatus: Int)

    /** What an outing came to, for her next moment. Titles are other people's words. */
    data class Back(
        val kind: OutingKind.Kind,
        val words: String,
        val startedAt: Long,
        val endedAt: Long,
        val minutes: Int,
        val steps: Int,
        val opened: Int,
        val searches: Int,
        val titles: List<String>,
        val endedBy: HerLog.EndedBy,
        val said: Boolean,
        /** Pictures the describer looked at for her. */
        val looked: Int = 0,
        /** The camera of a look ("back camera"); empty for an outing that was no look. */
        val camera: String = "",
        /** Why a look came to nothing she could be shown, in the app's words; empty when it came to something. */
        val unseen: String = "",
        /** Lines of hers about a kid that were not kept in its last step, and so not told yet (PK-2). */
        val untoldDrops: Int = 0,
        /** Something marked as a kid's was in front of her on it: the kept-line check runs in the moment after it. */
        val metKid: Boolean = false,
        /** On his screen, lent: the app she was in ("TikTok"); empty for an outing that was not. */
        val app: String = "",
        val scrolls: Int = 0,
        /** Taps the look-only guard refused. */
        val refused: Int = 0,
        val watchedSeconds: Int = 0,
        /** On his screen: how it was given back ([com.opendroid.ai.core.life.phone.PhoneTime.GaveBack.How], by name); empty for an outing that was not. */
        val screenBack: String = ""
    ) {
        /** What she is told of it at her next beat of her own time ([com.opendroid.ai.core.persona.PersonaOwnTime.lastOutingLine]). */
        fun lastOuting(): com.opendroid.ai.core.persona.PersonaOwnTime.LastOuting = com.opendroid.ai.core.persona.PersonaOwnTime.LastOuting(
            kind = kind.name.lowercase(),
            words = words,
            startedAt = startedAt,
            endedAt = endedAt,
            minutes = minutes,
            steps = steps,
            opened = opened,
            searches = searches,
            titles = titles,
            ended = endedBy.name,
            said = said,
            looked = looked,
            camera = camera,
            unseen = unseen,
            untoldDrops = untoldDrops,
            metKid = metKid,
            app = app,
            scrolls = scrolls,
            refused = refused,
            watchedSeconds = watchedSeconds,
            screenBack = screenBack
        )
    }

    /** What became of a `go:` handed here. */
    sealed class Began {
        data object Started : Began()

        /** His settings ask him first: it waits for his yes ([letHer], [notNow]). */
        data object Asked : Began()

        data class NotStarted(val why: HerLog.NotStarted) : Began()
    }

    /** A `go:` of hers waiting for his yes ([LLMConfig.personaOutingsAsk]). */
    private class Question(val words: String, val parsed: OutingKind.Parsed, val atMillis: Long) {
        @Volatile var expiry: Job? = null
    }

    private class Outing(val words: String, val parsed: OutingKind.Parsed, val startedAt: Long, val hisYes: Boolean = false, val withHim: Boolean = false) {
        @Volatile var job: Job? = null

        @Volatile var endedBy: HerLog.EndedBy? = null
    }

    @Volatile private var room: Room? = null
    /** The room [start] was given, until what was left over is closed and it is let in. */
    private var starting: Room? = null
    @Volatile private var current: Outing? = null
    @Volatile private var asked: Question? = null
    @Volatile private var lastLookedAt = 0L
    private var stopsWatched: Job? = null
    private val lock = Any()

    /** True while an outing of hers runs. */
    val running: Boolean get() = current?.job?.isActive == true

    /** True while a `go:` of hers waits for his yes. */
    val asking: Boolean get() = asked != null

    /** Waits until the outing that runs now has ended: for tests, and for nothing in the app. */
    internal suspend fun awaitEnd() {
        current?.job?.join()
    }

    /**
     * The service is up: her space is awake. A RUNNING entry left in the log by an app
     * that was stopped mid-outing is closed as broken off, and her own `<< go: stop` is
     * listened for from here.
     *
     * The leftovers are read and closed on [disk], not on the thread that calls (the
     * service's main thread), and [room] is let in only once they are: until then no
     * outing can start ([HerLog.NotStarted.SERVICE_DOWN]), so a new RUNNING entry is never
     * closed as broken off by mistake. A [shutDown] in between keeps the room out.
     */
    fun start(room: Room) {
        synchronized(lock) {
            starting = room
            if (stopsWatched?.isActive != true) {
                stopsWatched = scope.launch { life.stopsAsked.collect { stop(HerLog.EndedBy.DONE) } }
            }
        }
        scope.launch(disk) {
            // Only a host that is not up yet has leftovers: what runs in one that is, is its own.
            val leftovers = synchronized(lock) { starting === room && this@OutingHost.room == null && !running }
            if (leftovers) {
                val closed = log.closeLeftovers()
                if (closed > 0) Log.i(TAG, "Outings left running by an app that was stopped: $closed")
                // An outing on his screen broken off by a stop left his sound at nothing: it is put back.
                try {
                    phoneTime?.restoreLeftovers()
                } catch (e: Exception) {
                    Log.w(TAG, "What an outing on his screen left was not put back: ${e.javaClass.simpleName}")
                }
            }
            synchronized(lock) {
                if (starting === room) {
                    this@OutingHost.room = room
                    starting = null
                }
            }
        }
    }

    /** The service is going: what runs breaks off, what waits for his yes is dropped, and nothing starts until it is up again. */
    fun shutDown() {
        synchronized(lock) {
            room = null
            starting = null
        }
        stop(HerLog.EndedBy.BROKE_OFF)
        take()?.let { question ->
            scope.launch { notStarted(question.words, question.parsed.kind, HerLog.NotStarted.SERVICE_DOWN) }
        }
    }

    /** Ends the outing that runs, with [by] as how it ended. Nothing when none runs. */
    fun stop(by: HerLog.EndedBy = HerLog.EndedBy.STOP) {
        val outing = current ?: return
        if (outing.endedBy == null) outing.endedBy = by
        outing.job?.cancel()
    }

    /**
     * The glance at her feeds just before a moment of hers: at most [Glance.MAX_HEADLINES]
     * headlines published since she last looked, with no model call. Empty while her own
     * life or her reading is off, and when the feeds cannot be read in time.
     */
    suspend fun glance(config: LLMConfig, nowMillis: Long = clock()): List<Glance.Headline> {
        if (!mind.lifeOn(config) || OutingKind.Kind.NEWS !in OwnLife.runnable(config)) return emptyList()
        val since = lastLookedAt
        // The glance takes what came in by its deadline; a little more here only in case it overruns.
        val look = try {
            withTimeoutOrNull(GLANCE_WAIT_MILLIS + GLANCE_SLACK_MILLIS) { headlines(herFeeds(config), since) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The glance at her feeds failed: ${e.javaClass.simpleName}")
            null
        }
        // She has looked as far as the feeds that were read: when none came in, the next
        // glance still shows what came since she last really looked.
        look?.asOfMillis?.let { lastLookedAt = minOf(it, nowMillis) }
        return look?.headlines.orEmpty()
    }

    /**
     * Her `go:` line ([words], read as [parsed]), handed over from a moment of hers. It is
     * started here and runs by itself; nothing waits for it. Where his settings ask him
     * first ([LLMConfig.personaOutingsAsk]) it waits for his yes instead ([Began.Asked]),
     * one at a time. What does not start is logged, and she is told at her next moment.
     */
    suspend fun go(words: String, parsed: OutingKind.Parsed, nowMillis: Long = clock()): Began {
        if (parsed is OutingKind.Parsed.Setting) return setting(parsed, nowMillis)
        val config = mind.config()
        // 1.0.16: started while he is with her (talking or writing to her in the last minute), on his asking or
        // her own wish: she goes on his phone right then. No wait for him to put it down; his touch still ends it.
        val withHim = parsed is OutingKind.Parsed.Phone && withHimNow(nowMillis)
        // 1.0.17: what she starts is hers to start. No question to him first and no wait for his yes, whatever the old
        // "ask him first" switch says; his Stop is what ends it.
        val why = whyNot(config, parsed, nowMillis, asking = false, hisYesAt = if (withHim) nowMillis else 0L)
        if (why != null) {
            notStarted(words, parsed.kind, why)
            return Began.NotStarted(why)
        }
        return begin(words, parsed, nowMillis, hisYes = withHim, withHim = withHim)
    }

    /**
     * 1.0.16: a setting of hers set ([HerSettings]): written to the app's settings at once, the same as his own switch,
     * and she is told what it is now. No outing, no ledger: it costs no call of its own.
     */
    private suspend fun setting(parsed: OutingKind.Parsed.Setting, nowMillis: Long): Began {
        val item = HerSettings.find(parsed.name) ?: return Began.NotStarted(HerLog.NotStarted.NOT_READ)
        val before = mind.config()
        var after: LLMConfig? = null
        try {
            setSelf { now -> (HerSettings.apply(now, item, parsed.value) ?: now).also { after = HerSettings.apply(now, item, parsed.value) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            told(nowMillis, "your setting ${item.name} did not change: the app could not write its settings just then.")
            return Began.NotStarted(HerLog.NotStarted.NOT_READ)
        }
        told(nowMillis, HerSettings.told(item, before, after))
        return Began.Started
    }

    /** He is with her now: talk going on, or his talk or message to her within the last minute. */
    private fun withHimNow(nowMillis: Long): Boolean {
        if (life.talkGoingOn()) return true
        val at = life.hisActivityAt.value
        return at > 0L && nowMillis - at < LendRules.HAND_MILLIS
    }

    /**
     * He let her go: the notification's "Let her". The `go:` that waits starts, if it still
     * may (her own life on, awake, room in the ledger, no other outing, the phone's power);
     * null when none waits.
     */
    suspend fun letHer(nowMillis: Long = clock()): Began? {
        val question = take() ?: return null
        room?.askOver()
        // Past its wait by the clock on the wall it is over: it was not answered in time.
        if (expired(question, nowMillis)) {
            notStarted(question.words, question.parsed.kind, HerLog.NotStarted.NOT_ANSWERED)
            return Began.NotStarted(HerLog.NotStarted.NOT_ANSWERED)
        }
        // His yes is the hand-over of his screen: the touch that gave it does not count.
        val why = whyNot(mind.config(), question.parsed, nowMillis, hisYesAt = nowMillis)
        if (why != null) {
            notStarted(question.words, question.parsed.kind, why)
            return Began.NotStarted(why)
        }
        return begin(question.words, question.parsed, nowMillis, hisYes = true)
    }

    /** He said not now: the `go:` that waits does not start, and she is told at her next moment. Null when none waits. */
    suspend fun notNow(): Began? {
        val question = take() ?: return null
        room?.askOver()
        notStarted(question.words, question.parsed.kind, HerLog.NotStarted.HE_SAID_NO)
        return Began.NotStarted(HerLog.NotStarted.HE_SAID_NO)
    }

    /**
     * Why a `go:` read as [parsed] may not start now, or null when it may. On his screen, [asking]
     * is the question his settings ask him first: his screen is looked at when he answers, and
     * [hisYesAt] is when he let her.
     */
    private suspend fun whyNot(
        config: LLMConfig,
        parsed: OutingKind.Parsed,
        nowMillis: Long,
        asking: Boolean = false,
        hisYesAt: Long = 0L
    ): HerLog.NotStarted? {
        val kind = parsed.kind
        return when {
            kind == null -> HerLog.NotStarted.NOT_READ
            !mind.lifeOn(config) || kind !in runnable(config, nowMillis) -> HerLog.NotStarted.NOT_READ
            room == null -> HerLog.NotStarted.SERVICE_DOWN
            running -> HerLog.NotStarted.BUSY
            mind.asleep() -> HerLog.NotStarted.ASLEEP
            parsed is OutingKind.Parsed.Look -> whyNoLook(config, parsed.at, nowMillis)
            parsed is OutingKind.Parsed.Phone -> whyNoPhone(config, parsed, nowMillis, asking, hisYesAt)
            !ledger.canStart(OwnLedger.Start.OUTING, OwnLife.capOf(config), nowMillis) -> HerLog.NotStarted.BUDGET
            powerLow() -> HerLog.NotStarted.POWER
            else -> null
        }
    }

    /**
     * Why phone time on his screen may not start now, or null when it may: the app she named on
     * his phone, phone time left today, the ledger and power, then his screen itself
     * ([LendRules.mayStart]: unlocked, no call, nothing of his playing, not in his hand), which
     * is looked at when he answers where he is asked first.
     */
    private fun whyNoPhone(config: LLMConfig, parsed: OutingKind.Parsed.Phone, nowMillis: Long, asking: Boolean, hisYesAt: Long): HerLog.NotStarted? {
        val time = phoneTime ?: return HerLog.NotStarted.NOT_READ
        val offer = PhoneTime.offer(config, time, log.phoneMinutes(nowMillis), nowMillis) ?: return HerLog.NotStarted.NOT_READ
        if (PhoneTime.appFor(parsed.app, time.installed()) == null) return HerLog.NotStarted.NO_APP
        if (offer.minutesLeft <= 0) return HerLog.NotStarted.PHONE_TIME_USED_UP
        if (!ledger.canStart(OwnLedger.Start.OUTING, OwnLife.capOf(config), nowMillis)) return HerLog.NotStarted.BUDGET
        if (powerLow()) return HerLog.NotStarted.POWER
        if (asking) return null
        // His talk to her is his hand on the phone too: he is there, and it is his.
        val talked = if (life.talkGoingOn()) nowMillis else life.hisActivityAt.value
        if (hisYesAt <= 0L && talked > 0L && nowMillis - talked < LendRules.HAND_MILLIS) return HerLog.NotStarted.IN_HIS_HAND
        return LendRules.mayStart(time.phone(), nowMillis, hisYesAt)?.notStarted
    }

    /** What she can go and do now: reading as his settings say, a look where looks are offered, and his screen where it is. */
    private fun runnable(config: LLMConfig, nowMillis: Long): Set<OutingKind.Kind> =
        OwnLife.runnable(
            config,
            looking = looks?.offer(config, nowMillis) != null,
            lending = PhoneTime.offer(config, phoneTime, log.phoneMinutes(nowMillis), nowMillis) != null
        )

    /**
     * Why a look at [at] may not start now, or null when it may: the phone, his talk, the
     * calls and the day's looks ([CameraLook.refusal]), then whether a camera faces that way
     * as the phone is folded ([CameraLook.plan]).
     */
    private suspend fun whyNoLook(config: LLMConfig, at: OutingKind.LookAt, nowMillis: Long): HerLog.NotStarted? {
        val looks = looks ?: return HerLog.NotStarted.NOT_READ
        val offer = looks.offer(config, nowMillis) ?: return HerLog.NotStarted.NOT_READ
        CameraLook.refusal(
            looks.phone(),
            talking = life.talkGoingOn(),
            callsLeft = ledger.left(OwnLife.capOf(config), nowMillis),
            left = offer.left
        )?.let { return notStartedOf(it) }
        return when (val plan = looks.plan(config, at)) {
            is CameraLook.Plan.Refused -> notStartedOf(plan.why)
            is CameraLook.Plan.Takes -> null
        }
    }

    /** A `go:` that did not start: logged by why, and she is told at her next moment. */
    private suspend fun notStarted(words: String, kind: OutingKind.Kind?, why: HerLog.NotStarted) {
        log.notStarted(why, kind?.let(::logKind)?.word.orEmpty())
        mind.missed(words, why)
    }

    /**
     * His settings ask him first: the `go:` waits for his yes for [ASK_WAITS_MILLIS], and
     * he is asked through [Room.ask]. Unanswered by then, it does not start.
     */
    private suspend fun ask(words: String, parsed: OutingKind.Parsed, config: LLMConfig, nowMillis: Long): Began {
        val kind = parsed.kind ?: return Began.NotStarted(HerLog.NotStarted.NOT_READ)
        val question = Question(words, parsed, nowMillis)
        // An earlier question older than its wait by the clock on the wall is over, even when
        // the wait itself has not run out: that wait stops while the phone sleeps, and the
        // notification that asked him is gone by then.
        val expired = synchronized(lock) { asked?.takeIf { expired(it, nowMillis) }?.also { asked = null } }
        if (expired != null) {
            expired.expiry?.cancel()
            room?.askOver()
            notStarted(expired.words, expired.parsed.kind, HerLog.NotStarted.NOT_ANSWERED)
        }
        val earlier = synchronized(lock) { asked.also { if (it == null) asked = question } }
        if (earlier != null) {
            notStarted(words, kind, HerLog.NotStarted.WAITING)
            return Began.NotStarted(HerLog.NotStarted.WAITING)
        }
        question.expiry = scope.launch {
            askWait(ASK_WAITS_MILLIS)
            val unanswered = synchronized(lock) { if (asked === question) question.also { asked = null } else null }
            if (unanswered != null) {
                room?.askOver()
                notStarted(unanswered.words, kind, HerLog.NotStarted.NOT_ANSWERED)
            }
        }
        // For a look he is told which camera, and that one which faces him does; on his screen, which app.
        val camera = (parsed as? OutingKind.Parsed.Look)?.let { look ->
            (looks?.plan(config, look.at) as? CameraLook.Plan.Takes)?.uses?.let { uses ->
                CameraLook.askWords(uses.take(looks.offer(config, nowMillis)?.left ?: uses.size))
            }
        } ?: (parsed as? OutingKind.Parsed.Phone)?.let { phone ->
            phoneTime?.let { PhoneTime.appFor(phone.app, it.installed())?.name }
        }.orEmpty()
        room?.ask(logKind(kind), OwnLife.maxMinutes(config), nowMillis, camera)
        return Began.Asked
    }

    /** Whether [question] has waited longer than [ASK_WAITS_MILLIS] by the clock on the wall. */
    private fun expired(question: Question, nowMillis: Long): Boolean = nowMillis - question.atMillis >= ASK_WAITS_MILLIS

    /** The `go:` that waits for his yes, taken off: it waits no more. */
    private fun take(): Question? = synchronized(lock) { asked.also { asked = null } }?.also { it.expiry?.cancel() }

    /** Starts the outing for [words] now, unless another started in between. [hisYes]: he let her on the question. */
    private suspend fun begin(words: String, parsed: OutingKind.Parsed, nowMillis: Long, hisYes: Boolean = false, withHim: Boolean = false): Began {
        val kind = parsed.kind ?: return Began.NotStarted(HerLog.NotStarted.NOT_READ)
        val outing = Outing(words, parsed, nowMillis, hisYes, withHim)
        val busy = synchronized(lock) {
            if (running) {
                true
            } else {
                current = outing
                // Said before its first step: her stream is told she went out, and what ends this kind of outing; it goes on meanwhile.
                mind.wentOut(words, kind) { current === outing && outing.job?.isActive != false }
                outing.job = scope.launch { run(outing) }
                false
            }
        }
        if (busy) {
            notStarted(words, kind, HerLog.NotStarted.BUSY)
            return Began.NotStarted(HerLog.NotStarted.BUSY)
        }
        return Began.Started
    }

    private fun powerLow(): Boolean = phone.power().let { OutingRules.powerLow(it.batteryPercent, it.charging, it.thermalStatus) }

    private suspend fun run(outing: Outing) {
        val kind = outing.parsed.kind ?: return
        val parsed = outing.parsed
        if (parsed is OutingKind.Parsed.Look) return look(outing, parsed.at)
        if (parsed is OutingKind.Parsed.Phone) return onHisScreen(outing, parsed)
        val tally = HerLog.Tally()
        // Her steps and her looks as the ledger recorded them: a call that failed or was
        // stopped after it was sent counts as the call it was, so the log and the status card agree.
        val stepsRecordedBefore = ledger.recorded(OwnPurpose.OUTING_STEP)
        val looksRecordedBefore = ledger.recorded(OwnPurpose.EYES)
        fun callsSoFar() = tally.calls(
            ledger.recorded(OwnPurpose.OUTING_STEP) - stepsRecordedBefore + ledger.recorded(OwnPurpose.EYES) - looksRecordedBefore
        )
        val id = log.start(logKind(kind), "")
        herNow.doing(logKind(kind), "", outing.startedAt, OutingPrompt.doing(outing.parsed))
        var endedBy = HerLog.EndedBy.DONE
        var steps = 0
        var sayUsed = false
        var activeMillis = 0L
        val titles = ArrayList<String>()
        var opened = 0
        var searches = 0
        var looked = 0
        var untoldDrops = 0
        var metKid = false
        try {
            var config = mind.config()
            // Her eyes for this outing: open when it starts, or none on it at all.
            val looks = eyes?.takeIf { it.open(config, clock()) }?.let { HerEyes.perOuting(config) } ?: 0
            val space = ReadingSpace(
                sources, his(), herFeeds(config),
                limits = ReadingSpace.Limits(looks = looks, webSearch = webSearch(config)),
                clock = clock,
                eyes = eyes?.takeIf { looks > 0 }
            )
            val history = ArrayList<String>()
            fun took(did: ReadingSpace.Did) {
                did.opened?.let { (title, site) ->
                    tally.opened(title, site)
                    opened++
                    if (titles.size < MAX_TITLES && title.isNotBlank()) titles += title
                }
                did.searched?.let {
                    tally.searched(it)
                    searches++
                }
                did.refusal?.let { tally.refused("guard:" + it.name) }
                did.fetchRefused?.let { tally.refused("fetch:" + it.name) }
                did.kidSkipped?.let { tally.refused(KidGuard.category(it)) }
                did.kidSeen?.let { tally.refused(KidGuard.category(it)) }
                if (did.unchecked) tally.refused(KidGuard.UNCHECKED)
                did.notSeen?.let { tally.refused(EYES_PREFIX + it.name) }
                if (did.looked) {
                    tally.bump(PICTURES_LOOKED)
                    looked++
                }
                if (did.followed) tally.bump(FEEDS_FOLLOWED)
                herNow.at(space.site)
            }
            val first = space.begin(outing.parsed)
            took(first)
            log.update(id, tally)
            history += OutingPrompt.historyLine(0, "for your go: line the app " + firstLook(outing.parsed) + ": " + first.line, null)
            var seenTalk = life.hisActivityAt.value
            var tick = clock()
            while (true) {
                config = mind.config()
                val end = endBefore(config, space)
                if (end != null) {
                    endedBy = end
                    break
                }
                // His talk pauses nothing: whether she comes back (go: stop) is hers. While her mind runs each step is a beat of
                // her stream, and what he wrote or said is in that beat as it came. Where no mind of hers runs, her next step is
                // told he came, so that she knows.
                val inStream = mind.inStream()
                if (!inStream && life.hisActivityAt.value > seenTalk) {
                    seenTalk = life.hisActivityAt.value
                    history += OutingPrompt.HE_CAME_LINE
                }
                if (inStream) seenTalk = life.hisActivityAt.value
                val maxSteps = OwnLife.maxSteps(config)
                val maxMillis = OwnLife.maxMinutes(config) * MINUTE
                if (steps >= maxSteps) {
                    endedBy = HerLog.EndedBy.STEPS
                    break
                }
                if (activeMillis >= maxMillis) {
                    endedBy = HerLog.EndedBy.TIME
                    break
                }
                val facts = OutingPrompt.Facts(
                    words = outing.words,
                    step = steps + 1,
                    maxSteps = maxSteps,
                    minutesIn = (activeMillis / MINUTE).toInt(),
                    maxMinutes = OwnLife.maxMinutes(config),
                    history = history,
                    sayUsed = sayUsed,
                    searchesLeft = space.searchesLeft,
                    pagesLeft = space.pagesLeft,
                    canFollow = space.canFollow,
                    kid = space.kidInFront != null,
                    looksLeft = looksLeft(config, space),
                    paidSearch = space.webSearch,
                    ownEyes = space.hasEyes && eyes?.ownEyes(config) == true,
                    inStream = inStream
                )
                // Each step renews what keeps the phone awake for her (the service's wake lock).
                herNow.stepped()
                val inFront = OutingPrompt.inFront(space.view, showPictures = facts.looksLeft != null)
                if (space.kidInFront != null) metKid = true
                // A line not kept in the step before is told in this one (PK-2).
                untoldDrops = 0
                // The pictures in front of her that she sees herself go with the step, as they are.
                val step = mind.step(
                    OutingPrompt.text(facts, inFront), sayUsed, clock(), space.kidInFront != null, look = false, pictures = space.shownPictures
                )
                val now = clock()
                activeMillis += now - tick
                tick = now
                callsSoFar()
                if (step == null) {
                    endedBy = HerLog.EndedBy.ERROR
                    break
                }
                // A beat his voice, his message or a call brought carried this step, and she wrote no do: line in it: she is
                // still out there, on the same page, and her next beat has it again. It was no step of her reading.
                val stillThere = step.next is OutingStep.Next.StillThere
                if (!stillThere) {
                    steps++
                    tally.step(step)
                }
                repeat(step.kidLinesDropped) { tally.refused(KidGuard.LINE_DROPPED) }
                // Told in her next step, or in her next moment where this was the last one.
                untoldDrops = step.kidLinesDropped
                // She may have lain down, or her own life been switched off, while the step was
                // out: then nothing of it reaches him and nothing more is done (I9).
                config = mind.config()
                if (!mind.lifeOn(config)) {
                    endedBy = HerLog.EndedBy.SWITCHED_OFF
                    break
                }
                if (mind.asleep()) {
                    endedBy = HerLog.EndedBy.ASLEEP
                    break
                }
                // Her one line to him of the whole outing; a later one was kept as her thought.
                sayUsed = said(step, sayUsed, now)
                val thought = step.thought.takeIf { mind.thoughtsShown(config) }
                // A line of hers that was not kept is said in her next step (PK-2).
                val notKept = if (step.kidLinesDropped > 0) " " + KidGuard.NOT_KEPT else ""
                when (val next = step.next) {
                    is OutingStep.Next.Finished -> {
                        endedBy = HerLog.EndedBy.DONE
                        break
                    }
                    is OutingStep.Next.CutOff -> {
                        // A do: on a line the length limit cut is not run, and nothing else is to be done.
                        endedBy = HerLog.EndedBy.DONE
                        break
                    }
                    // Nothing is done, and the same page is in front of her next beat.
                    is OutingStep.Next.StillThere -> Unit
                    is OutingStep.Next.NotRead ->
                        history += OutingPrompt.historyLine(steps, "the app could not read your do: line, so nothing was done", thought) + notKept
                    is OutingStep.Next.Run -> {
                        val did = space.run(next.verb)
                        took(did)
                        history += OutingPrompt.historyLine(steps, did.line, thought) + notKept
                    }
                }
                log.update(id, tally)
            }
        } catch (e: CancellationException) {
            endedBy = outing.endedBy ?: HerLog.EndedBy.BROKE_OFF
            throw e
        } catch (e: Exception) {
            endedBy = HerLog.EndedBy.ERROR
            Log.w(TAG, "An outing of hers broke off: ${e.javaClass.simpleName}")
        } finally {
            withContext(NonCancellable) {
                val endedAt = clock()
                callsSoFar()
                log.end(id, endedBy, tally)
                herNow.nothing()
                synchronized(lock) { if (current === outing) current = null }
                val back = Back(
                    kind = kind,
                    words = outing.words,
                    startedAt = outing.startedAt,
                    endedAt = endedAt,
                    minutes = ((activeMillis + MINUTE / 2) / MINUTE).toInt(),
                    steps = steps,
                    opened = opened,
                    searches = searches,
                    titles = titles.toList(),
                    endedBy = endedBy,
                    said = sayUsed,
                    looked = looked,
                    untoldDrops = untoldDrops,
                    metKid = metKid
                )
                try {
                    mind.cameBack(back, endedAt)
                } catch (e: Exception) {
                    Log.w(TAG, "Her coming back was not kept: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * One look of hers through the phone's camera, facing [at]: the cameras the fold allows,
     * each frame taken in memory and described by her eyes, then her moment of looking, one
     * step of hers with what the describer wrote ([OutingPrompt.lookText]). His talk, Stop,
     * his screen going off or a call call it off while it runs; she lying down or her own life
     * switched off end it before her moment. Logged with the camera, the time and counts.
     */
    private suspend fun look(outing: Outing, at: OutingKind.LookAt) {
        val looks = looks ?: return
        val tally = HerLog.Tally()
        val stepsRecordedBefore = ledger.recorded(OwnPurpose.OUTING_STEP)
        val looksRecordedBefore = ledger.recorded(OwnPurpose.EYES)
        fun callsSoFar() = tally.calls(
            ledger.recorded(OwnPurpose.OUTING_STEP) - stepsRecordedBefore + ledger.recorded(OwnPurpose.EYES) - looksRecordedBefore
        )
        val id = log.start(HerLog.Kind.LOOK, "")
        herNow.doing(HerLog.Kind.LOOK, CAMERA, outing.startedAt, OutingPrompt.doing(outing.parsed))
        var endedBy = HerLog.EndedBy.DONE
        var steps = 0
        var sayUsed = false
        var looked = 0
        var camera = CAMERA
        var unseen = ""
        var untoldDrops = 0
        var metKid = false
        val seenTalk = life.hisActivityAt.value
        // What called the look off, once something did (§1.1): asked at every frame while a camera settles.
        val off = AtomicReference<HerLog.EndedBy?>(null)
        fun callOff(): HerLog.EndedBy? {
            off.get()?.let { return it }
            val why = outing.endedBy ?: lookStops(looks.phone(), life.talkGoingOn() || life.hisActivityAt.value > seenTalk)
            if (why != null) off.compareAndSet(null, why)
            return off.get()
        }
        // His switches are watched while it runs: her own life, her eyes or her camera looks
        // switched off call it off (§1.1), also while a camera settles.
        val switches = scope.launch {
            while (off.get() == null) {
                val now = try {
                    mind.config()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (now != null && !lookSwitchedOn(now)) off.compareAndSet(null, HerLog.EndedBy.SWITCHED_OFF)
                delay(SWITCH_LOOK_MILLIS)
            }
        }
        try {
            var config = mind.config()
            if (!lookSwitchedOn(config)) {
                endedBy = HerLog.EndedBy.SWITCHED_OFF
                return
            }
            val plan = looks.plan(config, at)
            if (plan is CameraLook.Plan.Refused) {
                // The phone was folded another way between her go: and the look.
                tally.refused(CameraLook.CAMERA_PREFIX + plan.why.name)
                unseen = plan.why.words
                return
            }
            // No more frames than looks are left today: `around` takes two only where two are left.
            val left = looks.offer(config, clock())?.left ?: 0
            val uses = (plan as CameraLook.Plan.Takes).uses.take(left)
            if (uses.isEmpty()) {
                tally.refused(CameraLook.CAMERA_PREFIX + CameraLook.Refusal.USED_UP.name)
                unseen = CameraLook.Refusal.USED_UP.words
                return
            }
            camera = CameraLook.where(uses)
            tally.at(camera)
            herNow.at(camera)
            val tellsHim = config.personaCameraTellMe
            val result = looks.look(uses, keepGoing = { callOff() == null }) { taken ->
                tally.bump(CameraLook.CAMERA_LOOKS)
                // He is told she looked, by the camera and the time only.
                if (tellsHim) room?.looked(taken, clock())
            }
            for (frame in result.frames) {
                when (val seen = frame.result) {
                    is CameraLook.Result.Described -> {
                        looked++
                        tally.bump(PICTURES_LOOKED)
                        val kid = seen.kid
                        when {
                            kid != null -> tally.refused(KidGuard.category(kid))
                            seen.ages !is KidGuard.Ages.Read -> tally.refused(KidGuard.UNCHECKED)
                        }
                    }
                    is CameraLook.Result.Shown -> {
                        looked++
                        tally.bump(PICTURES_LOOKED)
                    }
                    is CameraLook.Result.Dark, CameraLook.Result.Blank -> tally.bump(CameraLook.TOO_DARK)
                    is CameraLook.Result.NotSeen -> tally.refused(EYES_PREFIX + seen.why.name)
                    is CameraLook.Result.Failed ->
                        if (seen.why != Shot.Fail.STOPPED) tally.refused(CameraLook.CAMERA_PREFIX + seen.why.name)
                }
            }
            callsSoFar()
            log.update(id, tally)
            if (result.stopped) {
                endedBy = off.get() ?: outing.endedBy ?: HerLog.EndedBy.BROKE_OFF
                return
            }
            unseen = CameraLook.unseen(result)
            config = mind.config()
            if (!lookSwitchedOn(config)) {
                endedBy = HerLog.EndedBy.SWITCHED_OFF
                return
            }
            if (mind.asleep()) {
                endedBy = HerLog.EndedBy.ASLEEP
                return
            }
            if (!CameraLook.worthAMoment(result)) return
            config = mind.config()
            if (!lookSwitchedOn(config)) off.compareAndSet(null, HerLog.EndedBy.SWITCHED_OFF)
            callOff()?.let {
                endedBy = it
                return
            }
            // Her moment of looking: what the describer wrote, a frame with a kid in it as kid only.
            metKid = CameraLook.metKid(result)
            val saw = result.frames.map { CameraLook.saw(it, clockWords(it.atMillis), OutingPrompt::fenced) }
            herNow.stepped()
            // The frames she sees herself go with her moment of looking, as the camera took them.
            val frames = CameraLook.shownFrames(result)
            val step = mind.step(OutingPrompt.lookText(outing.words, saw, ownEyes = frames.isNotEmpty(), inStream = mind.inStream()), sayUsed, clock(), metKid, look = true, pictures = frames)
            callsSoFar()
            if (step == null) {
                endedBy = HerLog.EndedBy.ERROR
                return
            }
            steps++
            tally.step(step)
            repeat(step.kidLinesDropped) { tally.refused(KidGuard.LINE_DROPPED) }
            untoldDrops = step.kidLinesDropped
            // She may have lain down, or her own life been switched off, while she wrote: nothing of it reaches him (I9).
            config = mind.config()
            if (!mind.lifeOn(config)) {
                endedBy = HerLog.EndedBy.SWITCHED_OFF
                return
            }
            if (mind.asleep()) {
                endedBy = HerLog.EndedBy.ASLEEP
                return
            }
            sayUsed = said(step, sayUsed, clock())
        } catch (e: CancellationException) {
            endedBy = outing.endedBy ?: off.get() ?: HerLog.EndedBy.BROKE_OFF
            throw e
        } catch (e: Exception) {
            endedBy = HerLog.EndedBy.ERROR
            Log.w(TAG, "A look of hers broke off: ${e.javaClass.simpleName}")
        } finally {
            switches.cancel()
            withContext(NonCancellable) {
                val endedAt = clock()
                callsSoFar()
                log.end(id, endedBy, tally)
                herNow.nothing()
                synchronized(lock) { if (current === outing) current = null }
                val back = Back(
                    kind = OutingKind.Kind.LOOK,
                    words = outing.words,
                    startedAt = outing.startedAt,
                    endedAt = endedAt,
                    minutes = ((endedAt - outing.startedAt + MINUTE / 2) / MINUTE).toInt(),
                    steps = steps,
                    opened = 0,
                    searches = 0,
                    titles = emptyList(),
                    endedBy = endedBy,
                    said = sayUsed,
                    looked = looked,
                    camera = camera,
                    unseen = unseen,
                    untoldDrops = untoldDrops,
                    metKid = metKid
                )
                try {
                    mind.cameBack(back, endedAt)
                } catch (e: Exception) {
                    Log.w(TAG, "Her coming back from a look was not kept: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Phone time on his screen, lent ([PhoneOuting]): one of his apps, opened on his unlocked
     * screen, where she only looks. Its own loop runs here, under this outing's job: Stop and the
     * watch on his screen cancel it, which cuts off any touch in flight. When it ends, she comes back.
     */
    private suspend fun onHisScreen(outing: Outing, parsed: OutingKind.Parsed.Phone) {
        val time = phoneTime ?: return
        val loop = PhoneOuting(
            time = time,
            mind = object : PhoneOuting.Mind {
                override suspend fun config(): LLMConfig = mind.config()
                override fun lifeOn(config: LLMConfig): Boolean = mind.lifeOn(config)
                override fun thoughtsShown(config: LLMConfig): Boolean = mind.thoughtsShown(config)
                override suspend fun asleep(): Boolean = mind.asleep()
                override suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, pictures: List<String>, app: String) =
                    mind.phoneStep(outing, sayUsed, nowMillis, kid, pictures, app)

                override suspend fun said(line: String, atMillis: Long) = toHim(line, atMillis)
                override fun inStream(): Boolean = mind.inStream()
                override suspend fun body(nowMillis: Long) = mind.body(nowMillis)
                override fun happened(appraisal: com.opendroid.ai.core.persona.AffectModel.Appraisal, nowMillis: Long) = mind.happened(appraisal, nowMillis)
            },
            ledger = ledger,
            log = log,
            herNow = herNow,
            life = life,
            power = {
                val power = phone.power()
                OutingRules.Snapshot(batteryPercent = power.batteryPercent, charging = power.charging, thermalStatus = power.thermalStatus)
            },
            his = his,
            recorder = recorder,
            clock = clock,
            wait = wait,
            scope = scope,
            eyes = eyes,
            random = chance()
        )
        loop.run(
            words = outing.words,
            parsed = parsed,
            startedAt = outing.startedAt,
            hisYes = outing.hisYes,
            withHim = outing.withHim,
            stoppedBy = { outing.endedBy },
            end = { by -> stop(by) }
        ) { came ->
            synchronized(lock) { if (current === outing) current = null }
            val endedAt = clock()
            val back = Back(
                kind = parsed.phoneKind,
                words = outing.words,
                startedAt = outing.startedAt,
                endedAt = endedAt,
                minutes = came.minutes,
                steps = came.steps,
                opened = came.taps,
                searches = came.searches,
                titles = came.opened,
                endedBy = came.endedBy,
                said = came.said,
                looked = came.looked,
                untoldDrops = came.untoldDrops,
                metKid = came.metKid,
                app = came.app,
                scrolls = came.scrolls,
                refused = came.refused,
                watchedSeconds = came.watchedSeconds,
                screenBack = came.screenBack.name
            )
            mind.cameBack(back, endedAt)
        }
    }

    /** Her own life, her eyes and her camera looks are all switched on: a look may go on. */
    private fun lookSwitchedOn(config: LLMConfig): Boolean =
        mind.lifeOn(config) && config.personaCameraLooks && config.personaEyes

    /** Her one line to him of an outing, where she wrote one and has not used it yet. True once it is used. */
    private suspend fun said(step: OutingStep.Step, sayUsed: Boolean, atMillis: Long): Boolean {
        if (step.said.isNotEmpty() && !sayUsed) {
            toHim(step.said, atMillis)
            return true
        }
        return sayUsed
    }

    /** Her one line to him of an outing, through the room: the only way out of the host. */
    private suspend fun toHim(line: String, atMillis: Long) {
        room?.said(line, atMillis)
    }

    /**
     * What ends the outing before its next step, by the rules of [OutingRules], or null
     * when it goes on: switched off, asleep, three guard refusals, power, and fewer than
     * [OwnLedger.Start.STEP] calls on her own left (a ledger that cannot be read counts as
     * none left).
     */
    private suspend fun endBefore(config: LLMConfig, space: ReadingSpace): HerLog.EndedBy? {
        val power = phone.power()
        val events = OutingRules.Snapshot(
            asleep = mind.asleep(),
            callsLeft = ledger.left(OwnLife.capOf(config)),
            batteryPercent = power.batteryPercent,
            charging = power.charging,
            thermalStatus = power.thermalStatus,
            switchedOn = mind.lifeOn(config),
            guardRefusals = space.guardRefusals
        ).events()
        if (OutingRules.decide(OutingRules.Activity.OUTING, events) < OutingRules.Rule.END_AT_NEXT_STEP) return null
        return when {
            OutingRules.Event.SWITCH_OFF in events -> HerLog.EndedBy.SWITCHED_OFF
            OutingRules.Event.ASLEEP in events -> HerLog.EndedBy.ASLEEP
            OutingRules.Event.GUARD_REFUSALS in events -> HerLog.EndedBy.GUARD
            OutingRules.Event.POWER_LOW in events -> HerLog.EndedBy.POWER
            OutingRules.Event.CALLS_LOW in events -> HerLog.EndedBy.BUDGET
            else -> null
        }
    }

    /**
     * The looks she may still have in this step: none offered (null) without eyes on this
     * outing or while they are shut now; else the fewer of the outing's and the day's.
     */
    private fun looksLeft(config: LLMConfig, space: ReadingSpace): Int? {
        val eyes = eyes ?: return null
        if (!space.hasEyes || !eyes.open(config, clock())) return null
        return minOf(space.looksLeft, eyes.leftToday(config, clock()) ?: 0)
    }

    private fun firstLook(parsed: OutingKind.Parsed): String = when (parsed) {
        is OutingKind.Parsed.Read -> if (parsed.url != null) "opened the link you gave" else "looked up your words"
        is OutingKind.Parsed.NewsOf -> "went to your feeds"
        is OutingKind.Parsed.Look -> "looked through the camera"
        is OutingKind.Parsed.Phone -> "opened the app on his screen"
        is OutingKind.Parsed.Setting -> "changed a setting of yours"
        is OutingKind.Parsed.NotRead -> "did nothing"
    }

    companion object {
        private const val TAG = "OutingHost"
        private const val MINUTE = 60_000L

        /** How often a running look reads his switches: a camera settles for about a second. */
        const val SWITCH_LOOK_MILLIS = 150L

        /** How long a `go:` waits for his yes where his settings ask him first. */
        const val ASK_WAITS_MILLIS = com.opendroid.ai.core.persona.PersonaOwnTime.OUTING_ASK_WAITS_MINUTES * MINUTE

        /** How long the glance before a moment may take: what came in by then is shown. */
        const val GLANCE_WAIT_MILLIS = 20_000L

        /** Beyond [GLANCE_WAIT_MILLIS], only in case the glance itself overruns. */
        private const val GLANCE_SLACK_MILLIS = 2_000L

        /** Titles kept for her next moment. */
        const val MAX_TITLES = 5

        /** The count of feeds she followed on an outing. */
        const val FEEDS_FOLLOWED = "feeds followed"

        /** The count of pictures the describer looked at for her on an outing. */
        const val PICTURES_LOOKED = "pictures looked at"

        /** The category of a look her eyes did not make, by why ([HerEyes.Why]). */
        const val EYES_PREFIX = "eyes:"

        fun logKind(kind: OutingKind.Kind): HerLog.Kind = when (kind) {
            OutingKind.Kind.READ -> HerLog.Kind.READ
            OutingKind.Kind.NEWS -> HerLog.Kind.NEWS
            OutingKind.Kind.LOOK -> HerLog.Kind.LOOK
            OutingKind.Kind.SCROLL, OutingKind.Kind.WATCH, OutingKind.Kind.BROWSE -> PhoneOuting.logKindOf(kind)
        }

        /** Where a look is before its cameras are known. */
        private const val CAMERA = "camera"

        /**
         * What calls a running look off now (§1.1, a camera look): his talk ([talk]), his screen
         * going off or locking, a call; null while it may go on. Stop is the host's own.
         */
        fun lookStops(phone: CameraLook.Phone, talk: Boolean): HerLog.EndedBy? {
            val events = OutingRules.Snapshot(
                hisTalk = talk,
                screenOff = !phone.screenOn || !phone.unlocked,
                phoneCall = phone.inCall,
                callsLeft = Int.MAX_VALUE
            ).events()
            if (OutingRules.mayStart(OutingRules.Activity.CAMERA_LOOK, events)) return null
            return when {
                OutingRules.Event.HIS_TALK in events -> HerLog.EndedBy.HIS_MESSAGE
                OutingRules.Event.PHONE_CALL in events -> HerLog.EndedBy.CALL
                OutingRules.Event.SCREEN_OFF in events -> HerLog.EndedBy.SCREEN_OFF
                else -> null
            }
        }

        /** Why a look did not start, for the log and for her next moment. */
        fun notStartedOf(refusal: CameraLook.Refusal): HerLog.NotStarted = when (refusal) {
            CameraLook.Refusal.SCREEN_OFF -> HerLog.NotStarted.SCREEN_OFF
            CameraLook.Refusal.CALL -> HerLog.NotStarted.CALL
            CameraLook.Refusal.TALKING -> HerLog.NotStarted.TALKING
            CameraLook.Refusal.POWER -> HerLog.NotStarted.POWER
            CameraLook.Refusal.CALLS_LOW -> HerLog.NotStarted.BUDGET
            CameraLook.Refusal.USED_UP -> HerLog.NotStarted.LOOKS_USED_UP
            CameraLook.Refusal.IN_USE -> HerLog.NotStarted.CAMERA_BUSY
        }

        /** Why a look did not start where no camera faced the way she asked. */
        fun notStartedOf(refusal: FoldState.Refusal): HerLog.NotStarted = when (refusal) {
            FoldState.Refusal.FRONT_OFF -> HerLog.NotStarted.FRONT_OFF
            FoldState.Refusal.FOLDED_NO_BACK -> HerLog.NotStarted.FOLDED
            FoldState.Refusal.UNKNOWN -> HerLog.NotStarted.FOLD_UNKNOWN
        }
    }
}

/** The host's view of her engine: her settings, her state, one step, and what she brings back. */
private class EngineMind(
    private val engine: com.opendroid.ai.core.persona.PersonaEngine,
    private val settings: SettingsRepository
) : OutingHost.Mind {
    override suspend fun config(): LLMConfig = settings.llmConfig.first()
    override fun lifeOn(config: LLMConfig): Boolean = engine.ownLifeIsOn(config)
    override fun thoughtsShown(config: LLMConfig): Boolean = engine.thoughtsShown(config)
    override suspend fun asleep(): Boolean = engine.isAsleepNow()
    override suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, look: Boolean): OutingStep.Step? =
        engine.outingStep(outing, sayUsed, nowMillis, kid, look)

    override suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, look: Boolean, pictures: List<String>): OutingStep.Step? =
        engine.outingStep(outing, sayUsed, nowMillis, kid, look, pictures)

    override suspend fun phoneStep(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, pictures: List<String>, app: String): OutingStep.Step? =
        engine.phoneStep(outing, sayUsed, nowMillis, kid, pictures, app)

    override suspend fun cameBack(back: OutingHost.Back, nowMillis: Long) {
        engine.outingCameBack(back.lastOuting(), nowMillis)
    }

    override suspend fun missed(words: String, why: HerLog.NotStarted) {
        engine.goMissed(com.opendroid.ai.core.persona.PersonaOwnTime.GoMissed(words, why.name))
    }

    override fun wentOut(words: String, kind: OutingKind.Kind, stillOut: () -> Boolean) = engine.wentOut(words, kind, stillOut)
    override fun inStream(): Boolean = engine.stepsInStream()
    override suspend fun body(nowMillis: Long) = engine.motorBody(nowMillis)
    override fun happened(appraisal: com.opendroid.ai.core.persona.AffectModel.Appraisal, nowMillis: Long) = engine.happened(appraisal, nowMillis)
}

/** The phone's battery and heat, read when asked ([PhoneState]). */
private class AndroidPhone(private val context: Context) : OutingHost.Phone {
    override fun power(): OutingHost.Power {
        val power = PhoneState.power(context)
        return OutingHost.Power(power.batteryPercent, power.charging, power.thermalStatus)
    }
}
