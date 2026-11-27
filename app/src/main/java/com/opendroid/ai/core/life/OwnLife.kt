package com.opendroid.ai.core.life

import com.opendroid.ai.core.life.eyes.CameraLook
import com.opendroid.ai.core.life.eyes.HerLooks
import com.opendroid.ai.core.life.eyes.Looks
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * What her engine asks of her own life, in one narrow door, so that her package does not
 * hold the ledger, the log or the host itself: the mark that counts a call of hers, what
 * her moment is told, her wonders, a `go:` that did not start, what a reply of hers is
 * told about what she did on her own, and her own `<< go: stop`.
 *
 * [NONE] is no own life at all: nothing is counted and nothing is told. It is what a test
 * or a build without it gets; the app binds [OwnLife].
 */
interface OwnLifeLink {

    /** The context a call of hers for [purpose] runs in so that it is counted; empty where nothing counts. */
    fun counted(purpose: OwnPurpose): CoroutineContext

    /** Her own life as her moment is told it now, or null while it is off. */
    suspend fun now(config: LLMConfig, nowMillis: Long): Now?

    /** Puts her `wonder:` lines on her list (or takes one off). */
    suspend fun wonder(lines: List<Wonders.Line>, atMillis: Long)

    /** Her wonders that moved to her archive past the most that are open, oldest first: her recall reaches them. */
    suspend fun archivedWonders(): List<Wonders.Wonder> = emptyList()

    /** A `go:` of hers that did not start, logged by why. */
    fun notStarted(why: HerLog.NotStarted, where: String = "")

    /** What a reply of hers is told about her own life, or null while it is off. */
    fun forReply(config: LLMConfig, nowMillis: Long): ForReply?

    /** Her `<< go: stop` in a reply: the outing she is on ends. */
    fun stopOuting()

    /** Lines of hers about a kid not kept in the moment after an outing or a look that met one: counted with it (§1.4). */
    fun kidLinesDropped(count: Int) = Unit

    /**
     * What her ears overheard since she last heard of it, for her next prompt, taken once
     * ([com.opendroid.ai.core.life.ears.Overheard.take]); null while her ears are off or
     * nothing was. The caller asks only where his details are not held back.
     */
    fun overheard(config: LLMConfig): com.opendroid.ai.core.life.ears.Overheard.Taken? = null

    /**
     * What [overheard] would hand her next prompt now, read and not used up
     * ([com.opendroid.ai.core.life.ears.Overheard.peek]): for a try of her brain on his tap, which
     * leaves her next real prompt to be told it.
     */
    fun overheardNow(config: LLMConfig): com.opendroid.ai.core.life.ears.Overheard.Taken? = null

    /** Her own life as it stands for one moment of hers. */
    data class Now(
        /** What she can go and do: the kinds that can run now. */
        val runnable: Set<OutingKind.Kind>,
        val maxMinutes: Int,
        val maxSteps: Int,
        /** His cap of calls on her own in any 24 hours. */
        val cap: Int,
        /** How many are left now, or null when the ledger cannot be read. */
        val left: Int?,
        /** When one is free again, where none is left. */
        val roomAgainAt: Long?,
        /** Her open wonders, oldest first. */
        val wonders: List<Wonders.Wonder>,
        /** Each outing waits for his yes first ([LLMConfig.personaOutingsAsk]). */
        val asks: Boolean = false,
        /** A look through the camera as it is offered now ([Kind.LOOK] is runnable), or null when it is not. */
        val camera: CameraLook.Offer? = null,
        /** Her eyes are switched on, with his consent: pictures can be described for her, each a call of hers. */
        val eyes: Boolean = false,
        /** A search of hers goes to Venice web search too ([com.opendroid.ai.core.life.reading.VeniceSearch.on]). */
        val paidSearch: Boolean = false,
        /** Phone time on his screen, lent, as it is offered now, or null when it is not. */
        val phone: com.opendroid.ai.core.life.phone.PhoneTime.Offer? = null,
        /** He lends her his screen, but the accessibility service (her hands on it) is off. */
        val screenNeedsHim: Boolean = false,
        /** 1.0.19: why no app of his is offered, where none is ([ScreenWhy.NONE]: one is, or the phone is not read). */
        val screenWhy: ScreenWhy = ScreenWhy.NONE,
        /** 1.0.16: her own settings in the app as they stand ([HerSettings.now]), hers to change with `go: set`. */
        val settings: String = ""
    )

    /** 1.0.19: the plain reason her hands on his screen are not offered now. */
    enum class ScreenWhy { NONE, NO_HANDS, LEND_OFF, NO_APPS }

    /** What a reply of hers is told: what she did on her own since he last talked to her, and what she is doing now. */
    data class ForReply(
        /** Outings that ended since he last talked to her, oldest first. */
        val done: List<HerLog.Entry>,
        /** What she is doing now, in the words of her own prompt; null when nothing. */
        val doing: String?,
        /** A look through the camera as her moments are offered it now, or null when they are not. */
        val camera: CameraLook.Offer? = null,
        /** What she is doing now is time on his screen, lent: his talk ends it, it does not wait. */
        val onHisScreen: Boolean = false,
        /** 1.0.19: his apps as they are offered to her now, for a reply too, or null where they are not. */
        val phone: com.opendroid.ai.core.life.phone.PhoneTime.Offer? = null,
        /** 1.0.19: why no app of his is offered, where none is. */
        val screenWhy: ScreenWhy = ScreenWhy.NONE
    )

    companion object {
        /** No own life: nothing is counted, nothing is told. */
        val NONE: OwnLifeLink = object : OwnLifeLink {
            override fun counted(purpose: OwnPurpose): CoroutineContext = EmptyCoroutineContext
            override suspend fun now(config: LLMConfig, nowMillis: Long): Now? = null
            override suspend fun wonder(lines: List<Wonders.Line>, atMillis: Long) = Unit
            override fun notStarted(why: HerLog.NotStarted, where: String) = Unit
            override fun forReply(config: LLMConfig, nowMillis: Long): ForReply? = null
            override fun stopOuting() = Unit
        }
    }
}

/**
 * Her own life as the app holds it: the ledger of her calls, the log of what she did,
 * what she is doing now and her wonders, read for her engine ([OwnLifeLink]); and when
 * he last talked to her, which the loop sets and the host of her outings reads.
 *
 * Her own life is on when he switched it on ([LLMConfig.personaOwnLife]); the rest of
 * her own time must be on for it to matter, which her engine asks itself.
 */
@Singleton
class OwnLife internal constructor(
    private val ledger: OwnLedger,
    private val log: HerLog,
    private val herNow: HerNow,
    private val wonders: Wonders,
    /** Her camera looks, which a moment of hers is offered where they can be had; null where she has none. */
    private val looks: Looks?,
    /** What her ears overheard, in memory only; null where she has no ears. */
    private val heard: com.opendroid.ai.core.life.ears.Overheard? = null,
    /** Phone time on his screen, lent; null where there is none. */
    private val phoneTime: com.opendroid.ai.core.life.phone.PhoneTime? = null
) : OwnLifeLink {

    @Inject
    constructor(
        ledger: OwnLedger,
        log: HerLog,
        herNow: HerNow,
        wonders: Wonders,
        looks: HerLooks,
        heard: com.opendroid.ai.core.life.ears.Overheard,
        hisScreen: com.opendroid.ai.core.life.phone.HisScreen
    ) : this(ledger, log, herNow, wonders, looks as Looks, heard, hisScreen)

    /** Without camera looks: what a test of her outings gets. */
    constructor(ledger: OwnLedger, log: HerLog, herNow: HerNow, wonders: Wonders) : this(ledger, log, herNow, wonders, null as Looks?)

    // ── His talk ─────────────────────────────────────────────────────────────────────

    private val activityAt = MutableStateFlow(0L)
    private val going = AtomicInteger(0)
    @Volatile private var talkBegan = 0L
    @Volatile private var talkBefore = 0L

    /** When he last wrote, gave a command or talked to her, or when the task that followed it ended. */
    val hisActivityAt: StateFlow<Long> = activityAt.asStateFlow()

    /** He wrote, gave a command or talked to her at [atMillis]: what he started is going on. */
    fun heTalks(atMillis: Long) {
        talkBefore = talkBegan
        talkBegan = atMillis
        going.incrementAndGet()
        activityAt.value = atMillis
    }

    /** What he started is over at [atMillis]: the talk goes quiet from here. */
    fun heTalked(atMillis: Long) {
        going.updateAndGet { (it - 1).coerceAtLeast(0) }
        activityAt.value = maxOf(activityAt.value, atMillis)
    }

    /** True while something he started is still going on. */
    fun talkGoingOn(): Boolean = going.get() > 0

    // ── Her own stop ─────────────────────────────────────────────────────────────────

    private val stops = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    /** Her own `<< go: stop`, for the host of her outings. */
    val stopsAsked: SharedFlow<Unit> = stops.asSharedFlow()

    override fun stopOuting() {
        stops.tryEmit(Unit)
    }

    // ── For her engine ───────────────────────────────────────────────────────────────

    override fun counted(purpose: OwnPurpose): CoroutineContext = ledger.call(purpose)

    override suspend fun now(config: LLMConfig, nowMillis: Long): OwnLifeLink.Now? {
        if (!config.personaOwnLife) return null
        val cap = capOf(config)
        // A look is offered where his switch is on, her eyes are open and the service holds the camera.
        val camera = if (config.personaOwnLife) looks?.offer(config, nowMillis) else null
        val phone = com.opendroid.ai.core.life.phone.PhoneTime.offer(config, phoneTime, log.phoneMinutes(nowMillis), nowMillis)
        return OwnLifeLink.Now(
            runnable = runnable(config, looking = camera != null, lending = phone != null),
            maxMinutes = maxMinutes(config),
            maxSteps = maxSteps(config),
            cap = cap,
            left = ledger.left(cap, nowMillis),
            roomAgainAt = ledger.roomAgainAt(cap, nowMillis),
            wonders = wonders.open(),
            // 1.0.17: nothing she starts waits for his yes.
            asks = false,
            camera = camera,
            eyes = config.personaEyes && com.opendroid.ai.core.life.eyes.HerEyes.consentCovers(config),
            paidSearch = com.opendroid.ai.core.life.reading.VeniceSearch.on(config),
            phone = phone,
            screenNeedsHim = phone == null && config.personaLendScreen && phoneTime?.phone()?.hands == false,
            screenWhy = screenWhy(config, phone != null),
            settings = HerSettings.now(config)
        )
    }

    /** 1.0.19: why no app of his is offered: his switch, her hands, or no app found. NONE where one is offered or the phone is not read. */
    private fun screenWhy(config: LLMConfig, offered: Boolean): OwnLifeLink.ScreenWhy {
        if (offered) return OwnLifeLink.ScreenWhy.NONE
        val time = phoneTime ?: return OwnLifeLink.ScreenWhy.NONE
        return when {
            !config.personaLendScreen -> OwnLifeLink.ScreenWhy.LEND_OFF
            !time.phone().hands -> OwnLifeLink.ScreenWhy.NO_HANDS
            time.installed().isEmpty() -> OwnLifeLink.ScreenWhy.NO_APPS
            else -> OwnLifeLink.ScreenWhy.NONE
        }
    }

    override suspend fun wonder(lines: List<Wonders.Line>, atMillis: Long) {
        if (lines.isNotEmpty()) wonders.apply(lines, atMillis)
    }

    override suspend fun archivedWonders(): List<Wonders.Wonder> = wonders.archived()

    override fun notStarted(why: HerLog.NotStarted, where: String) {
        log.notStarted(why, where)
    }

    override fun kidLinesDropped(count: Int) {
        log.droppedAfter(count)
    }

    override fun overheard(config: LLMConfig): com.opendroid.ai.core.life.ears.Overheard.Taken? =
        if (config.personaOwnLife && config.personaOpenMic) heard?.take() else null

    override fun overheardNow(config: LLMConfig): com.opendroid.ai.core.life.ears.Overheard.Taken? =
        if (config.personaOwnLife && config.personaOpenMic) heard?.peek() else null

    override fun forReply(config: LLMConfig, nowMillis: Long): OwnLifeLink.ForReply? {
        if (!config.personaOwnLife) return null
        // Since he last talked to her: his message before the one this reply answers.
        val since = maxOf(talkBefore, nowMillis - REPLY_LOOKS_BACK_MILLIS)
        val done = log.entries()
            .filter { it.kind in OUTINGS && it.endedBy != HerLog.EndedBy.RUNNING && (it.endedAt ?: 0L) > since }
            .takeLast(REPLY_OUTINGS)
        // A look of hers is called off when he writes: it does not wait for him as an outing does.
        val kind = (herNow.now.value as? HerNow.Now.Doing)?.kind
        val looking = kind == HerLog.Kind.LOOK
        val replyPhone = com.opendroid.ai.core.life.phone.PhoneTime.offer(config, phoneTime, log.phoneMinutes(nowMillis), nowMillis)
        return OwnLifeLink.ForReply(
            done, herNow.inHerWords().takeUnless { looking }, camera = looks?.offer(config, nowMillis),
            onHisScreen = kind in HerLog.PHONE_KINDS,
            phone = replyPhone,
            screenWhy = screenWhy(config, replyPhone != null)
        )
    }

    /**
     * The titles she opened on her outings lately, from her log: other people's words, which
     * her moments and her replies are told of. A `>>` of hers is held against them like any
     * outside text, so a command that echoes a title is never run on her rein (I3). Empty
     * while her own life is off. Her search words and her own commands are not in it.
     */
    fun outsideText(config: LLMConfig, nowMillis: Long = System.currentTimeMillis()): String {
        if (!config.personaOwnLife) return ""
        return log.entries()
            .filter { it.kind in OUTINGS && maxOf(it.startedAt, it.endedAt ?: 0L) > nowMillis - OUTSIDE_LOOKS_BACK_MILLIS }
            .flatMap { entry -> entry.what.filterNot { it.startsWith(HerLog.Tally.SEARCHED_PREFIX) } }
            .distinct()
            .joinToString("\n")
    }

    companion object {
        /** How far back the titles of her outings count as outside text: longer than any of her prompts tells of them. */
        const val OUTSIDE_LOOKS_BACK_MILLIS = 48 * 60 * 60_000L

        /** A reply is told of her outings of the last day at most, however long he was away. */
        const val REPLY_LOOKS_BACK_MILLIS = 24 * 60 * 60_000L

        /** The most outings a reply is told of. */
        const val REPLY_OUTINGS = 5

        private val OUTINGS = setOf(HerLog.Kind.READ, HerLog.Kind.NEWS, HerLog.Kind.LOOK, HerLog.Kind.SCROLL, HerLog.Kind.WATCH, HerLog.Kind.BROWSE)

        /** His cap of calls on her own, inside the bounds the settings offer. */
        fun capOf(config: LLMConfig): Int = config.personaOwnCallsPerDay.coerceIn(1, 1_000)

        fun maxMinutes(config: LLMConfig): Int = config.personaOutingMaxMinutes.coerceIn(1, 120)

        fun maxSteps(config: LLMConfig): Int = config.personaOutingMaxSteps.coerceIn(1, 50)

        /**
         * What she can go and do with these settings: reading while he lets her read, a look
         * through the camera where one is offered now ([looking]: his switch on, her eyes open,
         * the service holding the camera), and phone time on his screen where it is offered now
         * ([lending]: his switch on, the accessibility service connected, an app of his to visit).
         */
        fun runnable(config: LLMConfig, looking: Boolean = false, lending: Boolean = false): Set<OutingKind.Kind> {
            if (!config.personaOwnLife) return emptySet()
            return buildSet {
                if (config.personaReads) {
                    add(OutingKind.Kind.READ)
                    add(OutingKind.Kind.NEWS)
                }
                if (looking && config.personaCameraLooks) add(OutingKind.Kind.LOOK)
                if (lending && config.personaLendScreen) {
                    add(OutingKind.Kind.SCROLL)
                    add(OutingKind.Kind.WATCH)
                    add(OutingKind.Kind.BROWSE)
                }
            }
        }
    }
}
