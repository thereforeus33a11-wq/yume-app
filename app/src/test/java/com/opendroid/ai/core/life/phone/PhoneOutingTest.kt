package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.HerNow
import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutgoingGuard
import com.opendroid.ai.core.life.OutingHost
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OutingStep
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnLife
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.life.Wonders
import com.opendroid.ai.core.life.eyes.Describe
import com.opendroid.ai.core.life.eyes.Eyes
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.life.reading.Feeds
import com.opendroid.ai.core.life.reading.Glance
import com.opendroid.ai.core.life.reading.HerFeeds
import com.opendroid.ai.core.life.reading.HerFetcher
import com.opendroid.ai.core.life.reading.ReadingSpace
import com.opendroid.ai.core.life.reading.Wikipedia
import com.opendroid.ai.core.persona.TestThoughtsCipher
import com.opendroid.ai.core.record.LetThrough
import com.opendroid.ai.core.record.Outcome
import com.opendroid.ai.core.record.PhoneLogEntry
import com.opendroid.ai.core.record.PhoneRecorder
import com.opendroid.ai.core.record.Starter
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Her time on his screen, end to end through the host of her outings, with his phone, her
 * engine and her eyes replaced by fakes and a clock of its own: what may start it and what never
 * does, the look-only guard in front of every tap, the moves of her hands, what ends it the
 * instant he takes the phone back, the screen given back, and what goes on her log and on the
 * phone's record (and what never does).
 */
class PhoneOutingTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val now = AtomicLong(1_800_000_000_000L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val ledger by lazy { OwnLedger({ File(folder.root, "persona/own_ledger.json") }, { now.get() }) }
    private val log by lazy { HerLog({ File(folder.root, "persona/her_log.json") }, { now.get() }) }
    private val herNow = HerNow()
    private val life by lazy { OwnLife(ledger, log, herNow, Wonders({ File(folder.root, "persona") }, TestThoughtsCipher())) }

    @After
    fun tearDown() {
        scope.cancel()
    }

    // ── Fixtures ────────────────────────────────────────────────────────────────────────

    private val tiktokPackage = "com.zhiliaoapp.musically"

    /** TikTok's For You, as its accessibility tree gives it: the right rail, the caption, the tabs. */
    private val forYou = Screen(
        tiktokPackage, 1080, 2520, listOf(
            ScreenNode(text = "Following", bounds = Box(300, 120, 520, 200), clickable = true),
            ScreenNode(text = "For Me", bounds = Box(560, 120, 780, 200), clickable = true, selected = true),
            ScreenNode(desc = "Search", bounds = Box(960, 120, 1060, 200), clickable = true),
            ScreenNode(desc = "nene_gal profile", bounds = Box(940, 1100, 1060, 1220), clickable = true),
            ScreenNode(desc = "Follow", bounds = Box(975, 1190, 1025, 1240), clickable = true),
            ScreenNode(desc = "Like video. 12.3K likes", bounds = Box(940, 1300, 1060, 1420), clickable = true),
            ScreenNode(desc = "Read or add comments. 234 comments", bounds = Box(940, 1450, 1060, 1570), clickable = true),
            ScreenNode(desc = "Share video", bounds = Box(940, 1600, 1060, 1720), clickable = true),
            ScreenNode(text = "@nene_gal", bounds = Box(40, 2000, 400, 2060)),
            ScreenNode(text = "SCREEN_SENTINEL kabukicho at 3am, the cats know #gyaru", bounds = Box(40, 2070, 900, 2180)),
            ScreenNode(text = "Home", bounds = Box(0, 2380, 216, 2520), clickable = true, selected = true),
            ScreenNode(text = "Friends", bounds = Box(216, 2380, 432, 2520), clickable = true),
            ScreenNode(desc = "Create", bounds = Box(432, 2380, 648, 2520), clickable = true),
            ScreenNode(text = "Inbox", bounds = Box(648, 2380, 864, 2520), clickable = true),
            ScreenNode(text = "Profile", bounds = Box(864, 2380, 1080, 2520), clickable = true)
        )
    )

    /** TikTok's search page: a box to type in at the top. */
    private val searchPage = Screen(
        tiktokPackage, 1080, 2520, listOf(
            ScreenNode(hint = "Search", bounds = Box(120, 110, 900, 210), clickable = true, editable = true),
            ScreenNode(text = "I may like", bounds = Box(40, 300, 600, 360))
        )
    )

    // ── Fakes ───────────────────────────────────────────────────────────────────────────

    /** His phone, his apps and the service's hands: what is done to them is recorded. */
    private inner class FakeTime : PhoneTime {
        @Volatile var apps: Map<HisApps.App, String> = mapOf(HisApps.TIKTOK to tiktokPackage, HisApps.YOUTUBE to "com.google.android.youtube")
        @Volatile var phoneNow = LendRules.Phone(screenOn = true, unlocked = true, inCall = false, hisSound = false, lastTouchedAt = 0L, hands = true)
        @Volatile var screen: Screen? = forYou

        /** The screen a tap on the search button opens. */
        @Volatile var afterSearchTap: Screen? = searchPage

        /** The screen a tap on a post opens (1.0.19: a screen that did not change answers nothing, so depth moves only when it does), once. */
        @Volatile var afterPostTap: Screen? = null
        private var beforePostTap: Screen? = null
        @Volatile var frameNow: PhoneTime.Frame = PhoneTime.Frame.None("no picture in this test")

        /** What her continuous sight gets of the screen in this test, or null for a phone that gives none. */
        @Volatile var sightGets: (() -> com.opendroid.ai.core.life.vision.Capture)? = null
        @Volatile var sightSeen: com.opendroid.ai.core.life.vision.Perceiver? = null

        override fun sight(goal: Set<String>, scope: kotlinx.coroutines.CoroutineScope): com.opendroid.ai.core.life.vision.Perceiver? {
            val gets = sightGets ?: return null
            return com.opendroid.ai.core.life.vision.Perceiver(
                shoot = { gets() },
                read = { this.screen },
                scope = scope,
                clock = { now.get() },
                goal = goal
            ).also { sightSeen = it }
        }
        val opened = CopyOnWriteArrayList<String>()
        val touches = CopyOnWriteArrayList<HumanMotion.Touch>()
        val touchedAt = CopyOnWriteArrayList<Long>()
        val searched = CopyOnWriteArrayList<String>()
        val gaveBack = CopyOnWriteArrayList<PhoneTime.Before>()
        val gaveBackHers = CopyOnWriteArrayList<Boolean>()

        /** What was done to his phone, in order: the shade, the watch, the app, the pause, the sound. */
        val order = CopyOnWriteArrayList<String>()
        @Volatile var musicPlaying = false
        @Volatile var onRead: () -> Unit = {}
        @Volatile var backs = 0
        @Volatile var listener: ((LendWatch.Signal) -> Unit)? = null
        @Volatile var watchClosed = false
        @Volatile var quietClosed = false
        @Volatile var barApp = ""

        override fun installed() = apps
        override fun phone() = phoneNow
        override suspend fun inFront(): PhoneTime.Before = PhoneTime.Before.Home
        override val hands = object : PhoneSpace.Hands {
            override suspend fun open(packageName: String): Boolean {
                opened += packageName
                order += "open"
                return true
            }

            override suspend fun screen(): Screen? {
                onRead()
                return screen
            }

            override suspend fun touch(touch: HumanMotion.Touch): Boolean {
                touches += touch
                touchedAt += now.get()
                now.addAndGet(touch.durationMillis)
                // A tap on the search button opens the search page.
                val search = screen?.tappable?.firstOrNull { LookOnly.isSearchButton(it) }
                if (search != null && touch.parts.size == 1 && touch.start.x in search.bounds.left.toFloat()..search.bounds.right.toFloat() &&
                    touch.start.y in search.bounds.top.toFloat()..search.bounds.bottom.toFloat()
                ) {
                    afterSearchTap?.let { screen = it }
                } else if (afterPostTap != null && touch.parts.size == 1) {
                    beforePostTap = screen
                    screen = afterPostTap
                    afterPostTap = null
                }
                return true
            }

            override suspend fun back(): Boolean {
                backs++
                beforePostTap?.let { screen = it; beforePostTap = null }
                return true
            }

            override suspend fun search(field: ScreenNode, words: String): Boolean {
                searched += words
                return true
            }
        }

        override suspend fun frame(packageName: String) = frameNow
        override fun watch(app: String, onSignal: (LendWatch.Signal) -> Unit): AutoCloseable {
            barApp = app
            listener = onSignal
            order += "watch"
            return AutoCloseable {
                listener = null
                watchClosed = true
            }
        }

        override suspend fun giveBack(before: PhoneTime.Before, herPackage: String, hers: Boolean): PhoneTime.GaveBack {
            gaveBack += before
            gaveBackHers += hers
            order += "give back"
            return PhoneTime.GaveBack(PhoneTime.GaveBack.How.GIVEN, "home")
        }

        override fun quiet() = AutoCloseable {
            quietClosed = true
            order += "sound back"
        }

        override fun pauseHerSound(always: Boolean): Boolean {
            if (!always && !musicPlaying) return false
            musicPlaying = false
            order += "pause"
            return true
        }

        override suspend fun clearShade(): Boolean {
            order += "shade"
            return true
        }
        override val ownPackage = "com.opendroid.ai"
        override fun launchers() = setOf("com.sec.android.app.launcher")
        override fun keyboards() = setOf("com.samsung.android.honeyboard")

        fun emit(signal: LendWatch.Signal) {
            listener?.invoke(signal)
        }
    }

    /** Her engine: scripted replies, read the way her engine reads them, one counted call per step. */
    private inner class Mind : OutingHost.Mind {
        var config = LLMConfig(personaOwnLife = true, personaLendScreen = true)
        @Volatile var asleepNow = false
        val replies = ArrayDeque<String>()
        val texts = CopyOnWriteArrayList<String>()
        val apps = CopyOnWriteArrayList<String>()
        val pictures = CopyOnWriteArrayList<List<String>>()
        val backs = CopyOnWriteArrayList<OutingHost.Back>()
        val missed = CopyOnWriteArrayList<Pair<String, HerLog.NotStarted>>()
        var duringStep: (Int) -> Unit = {}
        @Volatile var gate: CompletableDeferred<Unit>? = null

        override suspend fun config(): LLMConfig = config
        override fun lifeOn(config: LLMConfig): Boolean = config.personaOwnLife
        override fun thoughtsShown(config: LLMConfig): Boolean = true
        override suspend fun asleep(): Boolean = asleepNow
        override suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, look: Boolean): OutingStep.Step? =
            error("a step on his screen is a phone step")

        override suspend fun phoneStep(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, pictures: List<String>, app: String): OutingStep.Step? {
            texts += outing
            apps += app
            this.pictures += pictures.toList()
            duringStep(texts.size)
            gate?.await()
            now.addAndGet(20_000)
            ledger.record(OwnPurpose.OUTING_STEP, "e2ee-her-model", 14_000, 600, ok = true)
            val reply = synchronized(replies) { replies.removeFirstOrNull() } ?: return null
            return OutingStep.parse(reply, sayUsed = sayUsed, kid = kid)
        }

        override suspend fun cameBack(back: OutingHost.Back, nowMillis: Long) {
            backs += back
        }

        override suspend fun missed(words: String, why: HerLog.NotStarted) {
            missed += words to why
        }
    }

    private class Room : OutingHost.Room {
        val lines = CopyOnWriteArrayList<String>()
        val asked = CopyOnWriteArrayList<Triple<HerLog.Kind, Int, String>>()
        override suspend fun said(line: String, atMillis: Long) {
            lines += line
        }

        override suspend fun ask(kind: HerLog.Kind, maxMinutes: Int, atMillis: Long, camera: String) {
            asked += Triple(kind, maxMinutes, camera)
        }
    }

    /** Her eyes: scripted, one EYES call each, as her sight writes it. */
    private inner class FakeEyes : Eyes {
        val seen = ArrayDeque<HerEyes.Seen>()
        val described = CopyOnWriteArrayList<Describe.Source>()
        val bytes = CopyOnWriteArrayList<ByteArray>()
        @Volatile var sightOn = false
        override fun open(config: LLMConfig, nowMillis: Long) = true
        override fun sees(config: LLMConfig) = sightOn
        override fun leftToday(config: LLMConfig, nowMillis: Long): Int = 60
        override suspend fun describe(image: ByteArray, source: Describe.Source): HerEyes.Seen {
            described += source
            bytes += image
            ledger.record(OwnPurpose.EYES, "her-sight", 900, 60, ok = true)
            return synchronized(seen) { seen.removeFirstOrNull() } ?: HerEyes.Seen.Described("A phone screen with a video.", KidGuard.Ages.Read(setOf(KidGuard.Age.ADULT)))
        }
    }

    private object NoSources : ReadingSpace.Sources {
        override suspend fun search(words: String): Wikipedia.Result<List<Wikipedia.Hit>> = Wikipedia.Result.Empty
        override suspend fun article(title: String, lang: String): Wikipedia.Result<Wikipedia.Article> = Wikipedia.Result.Empty
        override suspend fun fetch(url: String): HerFetcher.Fetched = HerFetcher.Fetched.Refused(HerFetcher.Why.ROBOTS)
        override suspend fun feed(feed: Feeds.Feed): Feeds.Read = Feeds.Read.Items(feed, emptyList())
        override fun follow(url: String, name: String): HerFeeds.Followed = HerFeeds.Followed.ADDED
    }

    private val time = FakeTime()
    private val mind = Mind()
    private val room = Room()
    private val eyes = FakeEyes()
    private val recorded = CopyOnWriteArrayList<PhoneLogEntry>()
    private val askGate = CompletableDeferred<Unit>()

    private fun host(withEyes: Boolean = false) = OutingHost(
        mind = mind,
        sources = NoSources,
        his = { OutgoingGuard.His(name = "Ren Mizuno") },
        ledger = ledger,
        log = log,
        herNow = herNow,
        life = life,
        headlines = { _, _ -> Glance.Look(emptyList(), null) },
        herFeeds = { Feeds.DEFAULTS },
        phone = { OutingHost.Power(80, charging = false, thermalStatus = 0) },
        clock = { now.get() },
        wait = { millis ->
            now.addAndGet(millis)
            delay(1)
        },
        scope = scope,
        // A question waits until the test answers it.
        askWait = { askGate.await() },
        eyes = if (withEyes) eyes else null,
        phoneTime = time,
        recorder = PhoneRecorder { recorded += it },
        chance = { java.util.Random(17) }
    ).also { it.start(room) }

    private fun reply(vararg lines: String) {
        synchronized(mind.replies) { lines.forEach { mind.replies.addLast(it) } }
    }

    private fun go(host: OutingHost, words: String): OutingHost.Began = runBlocking {
        host.go(words, OutingKind.parse(words)).also { withTimeout(10_000) { host.awaitEnd() } }
    }

    private fun entry(): HerLog.Entry = log.entries().last()

    // ── What starts it ──────────────────────────────────────────────────────────────────

    @Test
    fun `his screen is lent only where his switch is on, on by default since 1_0_15`() {
        assertTrue(LLMConfig().personaLendScreen)
        val off = LLMConfig(personaOwnLife = true, personaLendScreen = false)
        assertTrue(OutingKind.Kind.SCROLL !in OwnLife.runnable(off, lending = true))
        assertNull(PhoneTime.offer(off, time, 0, now.get()))
        mind.config = off
        val began = go(host(), "scroll tiktok")
        assertEquals(OutingHost.Began.NotStarted(HerLog.NotStarted.NOT_READ), began)
        assertTrue(time.opened.isEmpty())
        // Switched on, it is offered with the apps on his phone, and the kinds can run.
        val on = LLMConfig(personaOwnLife = true, personaLendScreen = true)
        assertEquals(listOf("tiktok", "youtube"), PhoneTime.offer(on, time, 0, now.get())!!.apps)
        assertTrue(OutingKind.Kind.SCROLL in OwnLife.runnable(on, lending = true))
        // Without the service's hands, it is not offered.
        time.phoneNow = time.phoneNow.copy(hands = false)
        assertNull(PhoneTime.offer(on, time, 0, now.get()))
    }

    @Test
    fun `it never starts while the phone is locked or in his hand, and his yes is the hand-over`() {
        val host = host()
        time.phoneNow = time.phoneNow.copy(unlocked = false)
        assertEquals(OutingHost.Began.NotStarted(HerLog.NotStarted.SCREEN_LOCKED), go(host, "scroll tiktok"))
        // 1.0.16 (changed on purpose): his hand on the phone, his sound, his talk no longer keep her off it: a tug of war.
        time.phoneNow = time.phoneNow.copy(unlocked = true, lastTouchedAt = now.get() - 20_000)
        assertEquals(OutingHost.Began.Started, go(host, "scroll tiktok"))
        time.phoneNow = time.phoneNow.copy(lastTouchedAt = 0L, inCall = true)
        assertEquals(OutingHost.Began.NotStarted(HerLog.NotStarted.ON_A_CALL), go(host, "scroll tiktok"))
        time.phoneNow = time.phoneNow.copy(inCall = false, hisSound = true)
        assertEquals(OutingHost.Began.Started, go(host, "scroll tiktok"))
        time.phoneNow = time.phoneNow.copy(hisSound = false)
        // He just talked to her: he is there, and the phone is his.
        life.heTalks(now.get() - 10_000)
        life.heTalked(now.get() - 9_000)
        assertEquals(OutingHost.Began.Started, go(host, "scroll tiktok"))
        now.addAndGet(LendRules.HAND_MILLIS)
        time.opened.clear()
        assertEquals(OutingHost.Began.NotStarted(HerLog.NotStarted.NO_APP), go(host, "scroll pinterest"))
        assertTrue(time.opened.isEmpty())
        assertEquals(HerLog.NotStarted.NO_APP, mind.missed.last().second)
        // 1.0.17: nothing she starts waits for his yes, whatever an old setting says; his hand just on the phone does not hold her either.
        mind.config = mind.config.copy(personaOutingsAsk = true)
        time.phoneNow = time.phoneNow.copy(lastTouchedAt = now.get() - 3_000)
        reply("do: done")
        assertEquals(OutingHost.Began.Started, go(host, "scroll tiktok"))
        assertTrue(room.asked.isEmpty())
        assertEquals(listOf(tiktokPackage), time.opened)
    }

    // ── An outing end to end ────────────────────────────────────────────────────────────

    @Test
    fun `a scroll outing opens his app, moves like a person, and gives his screen back`() {
        time.afterPostTap = forYou.copy(nodes = forYou.nodes + ScreenNode(text = "nene_gal's page", bounds = Box(40, 300, 600, 360)))
        val host = host()
        reply(
            "<< THOUGHT_SENTINEL nene again lol\nfeel: amused | some | hours\ndo: scroll down",
            "do: open 1",
            "do: watch 10",
            "say: tiktok on my phone is so ossan\ndo: back",
            "do: done"
        )
        assertEquals(OutingHost.Began.Started, go(host, "scroll tiktok"))

        assertEquals(listOf(tiktokPackage), time.opened)
        assertEquals(5, mind.texts.size)
        // Her library is offered the page about the app she is in, by its name.
        assertTrue(mind.apps.all { it == "TikTok" })
        val first = mind.texts.first()
        assertTrue(first.contains("i am in tiktok: his tiktok app, on his phone"))
        // 1.0.28: she looks with her own hands; what acts in public as him is held as a draft (changed on purpose: tapped from 1.0.16).
        assertTrue(first.contains("open, scroll, read, watch, listen, search"))
        assertTrue(first.contains("is not tapped or typed: it is held as a draft for him to approve"))
        assertTrue(first.contains("his finger on the screen does not end this"))
        assertTrue(first.contains(PhonePrompt.ON_SCREEN_HEADING))
        // Other people's words are on her screen, fenced; his account's buttons are not listed.
        assertTrue(first.contains("SCREEN_SENTINEL kabukicho at 3am"))
        // 1.0.16: his account's buttons are listed too now, so the numbers move.
        assertTrue(first.contains("] nene_gal profile"))
        assertTrue(first.contains("] Read or add comments. 234 comments"))
        // 1.0.28: a like button is no item of hers to open.
        assertFalse(first.contains("Like video"))
        // 1.0.28 (changed on purpose): a control of his account is marked his again where it is shown.

        // A scroll, a tap: curved and timed by her hands; the scroll's main swipe moves the finger up.
        assertTrue(time.touches.size >= 2)
        val swipe = time.touches.filter { it.parts.size > 1 }.maxByOrNull { it.start.y - it.end.y }!!
        assertTrue(swipe.end.y < swipe.start.y - 500)
        assertTrue(swipe.parts.size >= MotorModel.PARTS)
        val tap = time.touches.first { it.parts.size == 1 }
        assertTrue(tap.start.x in 940f..1060f && tap.start.y in 1100f..1220f)
        assertEquals(1, time.backs)

        // His screen is given back, the sound put back, the watch and its bar gone.
        assertEquals(listOf<PhoneTime.Before>(PhoneTime.Before.Home), time.gaveBack)
        assertTrue(time.quietClosed)
        assertTrue(time.watchClosed)
        assertEquals("TikTok", time.barApp)
        assertEquals(listOf("tiktok on my phone is so ossan"), room.lines)

        // Her log: counts, what she opened by its label, how it ended; never her thoughts or the screen.
        val e = entry()
        assertEquals(HerLog.Kind.SCROLL, e.kind)
        assertEquals(HerLog.EndedBy.DONE, e.endedBy)
        assertEquals("TikTok", e.where)
        assertEquals(listOf("nene_gal profile"), e.what)
        assertEquals(1, e.counts[PhoneOuting.SCROLLS])
        assertEquals(1, e.counts[HerLog.Tally.OPENED])
        assertEquals(1, e.counts[PhoneOuting.BACKS])
        assertTrue((e.counts[PhoneOuting.WATCHED_SECONDS] ?: 0) in 9..12)
        assertEquals(5, e.calls)
        val logged = File(folder.root, "persona/her_log.json").readText()
        assertFalse(logged.contains("THOUGHT_SENTINEL"))
        assertFalse(logged.contains("SCREEN_SENTINEL"))

        // The phone's record: hers, in his app, let through by his setting, every move counted.
        val record = recorded.single()
        assertEquals(Starter.HER_OUTING, record.who)
        assertEquals(LetThrough.HIS_SETTING, record.letThrough)
        assertEquals(Outcome.DONE, record.outcome)
        val lines = record.steps.map { it.line }
        assertTrue(lines.contains("opened TikTok on his screen"))
        assertTrue(lines.contains("scrolled once"))
        assertTrue(lines.contains("tapped into 1 post, video, profile or comments"))
        assertTrue(lines.contains("went back once"))
        assertTrue(lines.any { it.startsWith("watched for ") })
        assertTrue(lines.contains("gave the screen back: home"))
        val kept = record.toString()
        assertFalse(kept.contains("THOUGHT_SENTINEL"))
        assertFalse(kept.contains("SCREEN_SENTINEL"))
        assertFalse(kept.contains("nene_gal"))
        assertTrue(record.why!!.startsWith("go: scroll tiktok"))

        // She comes back to it in her next moment.
        val back = mind.backs.single()
        assertEquals(OutingKind.Kind.SCROLL, back.kind)
        assertEquals("TikTok", back.app)
        assertEquals(1, back.scrolls)
        assertEquals(listOf("nene_gal profile"), back.titles)
        assertTrue(back.said)
        assertFalse(host.running)
    }

    @Test
    fun `it ends the instant he touches the screen, and gives the screen back`() {
        val host = host()
        reply("do: scroll down", "do: scroll down", "do: done")
        // In her second step he picks the phone up: a touch far from any move of hers.
        mind.duringStep = { n -> if (n == 2) time.emit(LendWatch.Signal.Touch(now.get() + 30_000)) }
        mind.gate = null
        assertEquals(OutingHost.Began.Started, go(host, "scroll tiktok"))
        val e = entry()
        // 1.0.16 (changed on purpose): his touch is a tug of war, not an ending. She is told, and goes on as she likes.
        assertEquals(HerLog.EndedBy.DONE, e.endedBy)
        assertEquals(2, e.counts[PhoneOuting.SCROLLS])
        assertTrue(mind.texts[2], mind.texts[2].contains("his finger was on the screen too since my last step (once)"))
        assertEquals(listOf<PhoneTime.Before>(PhoneTime.Before.Home), time.gaveBack)
        assertTrue(time.watchClosed)
    }

    @Test
    fun `locking his screen, a call and his message end it too`() {
        reply("do: scroll down", "do: scroll down")
        mind.duringStep = { n -> if (n == 1) time.emit(LendWatch.Signal.ScreenOff(now.get())) }
        go(host(), "scroll tiktok")
        assertEquals(HerLog.EndedBy.SCREEN_OFF, entry().endedBy)

        reply("do: scroll down", "do: scroll down")
        mind.duringStep = { n -> if (n == 2) time.emit(LendWatch.Signal.Front(now.get(), "com.samsung.android.incallui")) }
        mind.texts.clear()
        go(host(), "scroll tiktok")
        assertEquals(HerLog.EndedBy.CALL, entry().endedBy)

        // 1.0.17: his message, or his voice said to her, no longer ends it: it reaches her out there and she goes on.
        reply("do: scroll down", "do: scroll down", "do: done")
        mind.texts.clear()
        mind.duringStep = { n -> if (n == 1) life.heTalks(now.get()) }
        go(host(), "scroll tiktok")
        assertEquals(HerLog.EndedBy.DONE, entry().endedBy)
        assertTrue(mind.texts.any { it.contains("he wrote or talked to me since my last step") })
        life.heTalked(now.get())
    }

    @Test
    fun `1_0_17 - he switches to another app and she is there with him, not sent home`() {
        reply("do: scroll down", "do: scroll down", "do: done")
        mind.duringStep = { n ->
            if (n == 1) time.emit(LendWatch.Signal.Front(now.get(), tiktokPackage))
            if (n == 1) now.addAndGet(5_000) // well after any move of hers: this is his doing
            if (n == 1) time.emit(LendWatch.Signal.Front(now.get(), "com.example.maps"))
            if (n == 1) time.screen = Screen("com.example.maps", 1080, 2520, listOf(ScreenNode(text = "Maps", bounds = Box(0, 100, 1080, 200))))
        }
        assertEquals(OutingHost.Began.Started, go(host(), "scroll tiktok"))
        assertEquals(HerLog.EndedBy.DONE, entry().endedBy)
        assertTrue(entry().toString().take(400), mind.texts.any { it.contains("he switched the screen to") && it.contains("i am there now") })
    }

    // ── Look only ───────────────────────────────────────────────────────────────────────

    @Test
    fun `1_0_28 - a like, a follow and a buy are held as drafts for him, nothing tapped`() {
        com.opendroid.ai.core.life.HerDrafts.clear()
        reply("do: like", "do: follow", "do: buy it", "do: done")
        go(host(), "scroll tiktok")
        val e = entry()
        assertNotNull(e.refusals[PhoneOuting.LOOK_ONLY_PREFIX + "LIKE"])
        assertNotNull(e.refusals[PhoneOuting.LOOK_ONLY_PREFIX + "FOLLOW"])
        assertNotNull(e.refusals[PhoneOuting.LOOK_ONLY_PREFIX + "BUY"])
        val held = com.opendroid.ai.core.life.HerDrafts.waiting().map { it.what }
        assertTrue(held.toString(), held.containsAll(listOf(LookOnly.Act.LIKE.words, LookOnly.Act.FOLLOW.words, LookOnly.Act.BUY.words)))
        com.opendroid.ai.core.life.HerDrafts.clear()
    }

    @Test
    fun `a tap her words aim at a control of his account is refused by the guard itself`() {
        val space = PhoneSpace(
            HisApps.TIKTOK, tiktokPackage, time.hands, HumanMotion(java.util.Random(1)), OutgoingGuard.His(name = "Ren Mizuno"),
            LendWatch(now.get()), { now.get() }, { now.addAndGet(it) }
        )
        time.screen = Screen(
            tiktokPackage, 1080, 2520, listOf(
                ScreenNode(desc = "Like video. 12.3K likes", bounds = Box(940, 1300, 1060, 1420), clickable = true),
                ScreenNode(desc = "Follow", bounds = Box(975, 1190, 1025, 1240), clickable = true)
            )
        )
        val did = runBlocking {
            space.look()
            space.run(PhoneVerb.Open(words = "like video"), MotorModel.Body())
        }
        // 1.0.28 (changed on purpose: hers to tap from 1.0.16): a like she names is held as a draft, never tapped.
        assertEquals(LookOnly.Act.LIKE, did.refused)
        assertEquals(0, time.touches.size)
    }

    /** An X timeline: one post row, clickable as a whole, with its avatar and its action row inside it. */
    private val xPackage = "com.twitter.android"
    private val xRow = ScreenNode(desc = "nene. @nene. 2h. keep it cute, kabukicho at 3am", bounds = Box(0, 600, 1080, 925), clickable = true)
    private val xActions = listOf("inline_reply" to "Reply", "inline_retweet" to "Repost", "inline_like" to "Like", "inline_bookmark" to "Bookmark")
        .mapIndexed { i, (id, desc) -> ScreenNode(desc = desc, viewId = "$xPackage:id/$id", bounds = Box(160 + i * 200, 830, 300 + i * 200, 921), clickable = true) }
    private val xAvatar = ScreenNode(desc = "nene's profile", bounds = Box(30, 620, 145, 735), clickable = true)
    private val xTimeline = Screen(xPackage, 1080, 2520, listOf(xRow, xAvatar) + xActions, density = 2.625f)

    private fun xSpace() = PhoneSpace(
        HisApps.X, xPackage, time.hands, HumanMotion(java.util.Random(3)), OutgoingGuard.His(name = "Ren Mizuno"),
        LendWatch(now.get()), { now.get() }, { now.addAndGet(it) }
    )

    @Test
    fun `opening a post presses the post, never its like row or its avatar, at any body`() {
        time.screen = xTimeline
        val bodies = listOf(MotorModel.Body(), MotorModel.Body(fatigue = 0.8), MotorModel.Body(hurry = 0.9), MotorModel.Body(arousal = 0.9, lowMood = 0.5), MotorModel.Body(familiarity = 1.0))
        for (energy in bodies) {
            repeat(60) {
                val space = xSpace()
                val did = runBlocking {
                    space.look()
                    space.run(PhoneVerb.Open(n = space.items.indexOf(xRow) + 1), energy)
                }
                assertEquals(did.line, xRow.desc.take(40), did.opened!!.take(40))
            }
        }
        val presses = time.touches.toList()
        assertEquals(bodies.size * 60, presses.size)
        for (touch in presses) for (p in touch.points) {
            for (control in xActions + xAvatar) assertFalse("$p on ${control.desc}", control.bounds.contains(p.x.toDouble(), p.y.toDouble()))
            assertTrue(xRow.bounds.contains(p.x.toDouble(), p.y.toDouble()))
        }
        // 1.0.28: the like row is no item of hers (changed on purpose: listed from 1.0.16).
        assertFalse(xSpace().let { s -> runBlocking { s.look() }; s.items.any { it.viewId.endsWith("inline_like") } })
    }

    @Test
    fun `the screen is read again right before the press - a feed that moved is not tapped where the post was`() {
        time.screen = xTimeline
        val space = xSpace()
        runBlocking { space.look() }
        val n = space.items.indexOf(xRow) + 1
        // While she looks, the feed moves on: the post is gone from where it was, and a like button is there now.
        time.onRead = {
            time.screen = Screen(xPackage, 1080, 2520, listOf(ScreenNode(desc = "Like", viewId = "$xPackage:id/inline_like", bounds = xRow.bounds, clickable = true)))
        }
        val did = runBlocking { space.run(PhoneVerb.Open(n = n), MotorModel.Body()) }
        assertTrue(did.line, did.line.startsWith("the screen moved before my tap, so nothing was tapped"))
        assertTrue(time.touches.isEmpty())
        // A post with a control of his account drawn over all of it is not pressed: that control could take the press.
        time.onRead = {}
        time.screen = Screen(xPackage, 1080, 2520, listOf(xRow, ScreenNode(desc = "Like", viewId = "$xPackage:id/inline_like", bounds = Box(0, 590, 1080, 935), clickable = true)))
        val covered = xSpace()
        runBlocking { covered.look() }
        assertTrue(xRow in covered.items)
        val blocked = runBlocking { covered.run(PhoneVerb.Open(n = covered.items.indexOf(xRow) + 1), MotorModel.Body()) }
        assertEquals(LookOnly.Act.LIKE, blocked.refused)
        // And a post whose every spot is under its own buttons is not pressed either.
        val buttons = (0 until 4).map { i -> ScreenNode(desc = "nene ${i + 1}", bounds = Box(i * 270, 600, (i + 1) * 270, 925), clickable = true) }
        time.screen = Screen(xPackage, 1080, 2520, listOf(xRow) + buttons)
        val full = xSpace()
        runBlocking { full.look() }
        val none = runBlocking { full.run(PhoneVerb.Open(n = full.items.indexOf(xRow) + 1), MotorModel.Body()) }
        assertEquals("every spot of it is under another button, so nothing was tapped", none.line)
        assertTrue(time.touches.isEmpty())
    }

    @Test
    fun `her search goes only into a search box, after the guard has seen her words`() {
        reply("do: search Ren Mizuno", "do: search stray cats shinjuku", "do: done")
        go(host(), "scroll tiktok")
        // His name never goes into his app; her own words do, into its search box.
        assertEquals(listOf("stray cats shinjuku"), time.searched)
        val e = entry()
        assertEquals(1, e.refusals["guard:HIS_NAME"])
        assertTrue(e.what.contains(HerLog.Tally.SEARCHED_PREFIX + "stray cats shinjuku"))
        val record = recorded.single()
        val search = record.steps.single { it.kind == "Search" && it.end == com.opendroid.ai.core.record.StepEnd.DONE }
        assertEquals("stray cats shinjuku", search.words.single().text)
        assertTrue(record.steps.any { it.line == "searches not typed: 1" })
        assertFalse(record.toString().contains("Ren Mizuno"))
        // On a screen with only a box to write a comment in, nothing is typed.
        time.screen = Screen(tiktokPackage, 1080, 2520, listOf(ScreenNode(hint = "Add comment...", bounds = Box(0, 2300, 1080, 2400), editable = true, clickable = true)))
        time.afterSearchTap = null
        reply("do: search gyaru nails", "do: done")
        go(host(), "scroll tiktok")
        assertEquals(listOf("stray cats shinjuku"), time.searched)
    }

    @Test
    fun `a watch with words searches the first of his video apps`() {
        time.screen = forYou.copy(packageName = "com.google.android.youtube")
        time.afterSearchTap = searchPage.copy(packageName = "com.google.android.youtube")
        reply("do: watch 12", "do: done")
        go(host(), "watch eurobeat edits")
        assertEquals(listOf("com.google.android.youtube"), time.opened)
        assertEquals(listOf("eurobeat edits"), time.searched)
        assertEquals(HerLog.Kind.WATCH, entry().kind)
        assertTrue(mind.texts.first().contains("i am in youtube"))
    }

    // ── Her live sight (1.0.20) ─────────────────────────────────────────────────────────

    private class SightShot(override val glance: com.opendroid.ai.core.life.vision.Glance) : com.opendroid.ai.core.life.vision.Shot {
        override fun jpeg(region: Box?, maxLongSide: Int, quality: Int): ByteArray? = byteArrayOf(5, 5, 5)
        override fun close() {}
    }

    private fun sightGlance(at: Long): com.opendroid.ai.core.life.vision.Glance {
        val cols = com.opendroid.ai.core.life.vision.Glance.COLS
        val rows = 72
        return com.opendroid.ai.core.life.vision.Glance(at, cols, rows, ByteArray(cols * rows) { i -> (40 + (i / cols) % 9 * 20).toByte() }, ByteArray(cols * rows) { 10 }, 1080, 2160)
    }

    @Test
    fun `with her sight on the step carries what she sees live, and a picture goes out only at the first look`() {
        eyes.sightOn = true
        time.sightGets = { com.opendroid.ai.core.life.vision.Capture.Got(SightShot(sightGlance(now.get()))) }
        time.frameNow = PhoneTime.Frame.Taken(ByteArray(64) { 7 })
        reply("do: scroll down", "do: scroll down", "do: done")
        go(host(withEyes = true), "scroll tiktok")
        assertTrue(mind.texts.first().contains("MY SIGHT"))
        assertTrue(mind.texts.last().contains("MY SIGHT"))
        // The screen has plenty of labels of its own: one picture at the first look, none after.
        assertEquals(1, eyes.described.size)
        assertTrue(mind.texts.last().contains("my sight below is live"))
        // And the sight is closed with the outing.
        assertNull(time.sightSeen!!.latest())
    }

    @Test
    fun `with her sight on and the app hiding its screen she is told so and no picture goes out`() {
        eyes.sightOn = true
        time.sightGets = { com.opendroid.ai.core.life.vision.Capture.Hidden }
        reply("do: done")
        go(host(withEyes = true), "scroll tiktok")
        assertTrue(mind.texts.first().contains("hides its screen from pictures"))
        assertTrue(eyes.described.isEmpty())
    }

    @Test
    fun `with her eyes off no sight is started and nothing is looked at`() {
        time.sightGets = { com.opendroid.ai.core.life.vision.Capture.Got(SightShot(sightGlance(now.get()))) }
        reply("do: done")
        go(host(withEyes = true), "scroll tiktok")
        assertNull(time.sightSeen)
    }

    // ── Her eyes ────────────────────────────────────────────────────────────────────────

    @Test
    fun `she sees a fresh look at the screen each step, and a protected screen is said to be one`() {
        time.frameNow = PhoneTime.Frame.Taken(ByteArray(64) { 7 })
        eyes.seen.addLast(HerEyes.Seen.Shown("BASE64PICTURE", KidGuard.Ages.Read(setOf(KidGuard.Age.ADULT))))
        reply("do: scroll down", "do: done")
        go(host(withEyes = true), "scroll tiktok")
        assertEquals(listOf(Describe.Source.SCREEN, Describe.Source.SCREEN), eyes.described.toList())
        // The picture rides on her step as it is, and its bytes are zeroed after.
        assertEquals(listOf("BASE64PICTURE"), mind.pictures.first())
        assertTrue(mind.texts.first().contains("i am looking at it myself"))
        assertTrue(eyes.bytes.all { bytes -> bytes.all { it == 0.toByte() } })
        assertEquals(2, entry().counts[PhoneOuting.SCREENS_SEEN])

        time.frameNow = PhoneTime.Frame.Hidden
        mind.texts.clear()
        eyes.described.clear()
        reply("do: done")
        go(host(withEyes = true), "scroll tiktok")
        assertTrue(mind.texts.first().contains("tiktok hides its screen from pictures (a protected screen)"))
        // No picture went to her eyes for a black screen.
        assertTrue(eyes.described.isEmpty())
        assertEquals(1, entry().counts[PhoneOuting.HIDDEN_SCREENS])
    }

    @Test
    fun `a screen with a kid on it is not watched, and its words are withheld`() {
        time.frameNow = PhoneTime.Frame.Taken(ByteArray(64) { 7 })
        eyes.seen.addLast(HerEyes.Seen.Described("A girl in a school uniform. KID_SENTINEL", KidGuard.Ages.Read(setOf(KidGuard.Age.TEEN))))
        reply("do: watch 20", "do: done")
        go(host(withEyes = true), "scroll tiktok")
        val first = mind.texts.first()
        assertTrue(first.contains("kid: i mark this screen kid"))
        assertFalse(first.contains("KID_SENTINEL"))
        assertFalse(first.contains("SCREEN_SENTINEL"))
        assertTrue(first.contains(com.opendroid.ai.core.life.OutingPrompt.KIDS_LINE))
        assertTrue(mind.texts[1].contains("skipped: a kid"))
        val e = entry()
        assertNull(e.counts[PhoneOuting.WATCHED_SECONDS])
        assertTrue((e.refusals[HerLog.KID_PREFIX + "TEEN"] ?: 0) >= 1)
        assertTrue(mind.backs.single().metKid)
    }

    @Test
    fun `an app that never comes to the front is no outing, nothing of the screen it opened over is read, and the screen is given back`() {
        time.screen = forYou.copy(packageName = "com.opendroid.ai")
        reply("do: scroll down")
        go(host(), "scroll tiktok")
        assertEquals(HerLog.EndedBy.ERROR, entry().endedBy)
        assertTrue(mind.texts.isEmpty())
        assertTrue(time.touches.isEmpty())
        // It was launched, and may still come up: the screen is given back to what he had, whatever is in front now.
        // (Changed on purpose: it used to be left alone as "nothing was opened", though the app had been launched.)
        assertEquals(listOf<PhoneTime.Before>(PhoneTime.Before.Home), time.gaveBack)
        assertEquals(listOf(true), time.gaveBackHers)
        val record = recorded.single()
        assertEquals(Outcome.FAILED, record.outcome)
        assertEquals(com.opendroid.ai.core.record.StepEnd.DONE, record.steps.first { it.line == "opened TikTok on his screen" }.end)
        assertEquals(com.opendroid.ai.core.record.StepEnd.FAILED, record.steps.single { it.line == "TikTok did not come to the front" }.end)
        assertTrue(record.steps.any { it.line == "gave the screen back: home" })
    }

    @Test
    fun `his touch while her app is still opening ends it, and the app she launched is not left on his screen`() {
        // TikTok cold-starts: what is in front is still home, and he touches the phone 3 s in.
        time.screen = forYou.copy(packageName = "com.sec.android.app.launcher")
        time.onRead = { time.emit(LendWatch.Signal.Touch(now.get())) }
        reply("do: scroll down")
        go(host(), "scroll tiktok")
        assertEquals(listOf(tiktokPackage), time.opened)
        // 1.0.16: his touch ends nothing now; TikTok never came to the front, and that is what ends it.
        assertEquals(HerLog.EndedBy.ERROR, entry().endedBy)
        assertTrue(mind.texts.isEmpty())
        // Launched, so given back, as hers: what is in front may still be her app coming up.
        assertEquals(listOf<PhoneTime.Before>(PhoneTime.Before.Home), time.gaveBack)
        assertEquals(listOf(true), time.gaveBackHers)
        val record = recorded.single()
        assertEquals(com.opendroid.ai.core.record.StepEnd.DONE, record.steps.first { it.line == "opened TikTok on his screen" }.end)
        assertTrue(record.steps.any { it.line == "gave the screen back: home" })
    }

    @Test
    fun `a link of hers out of the app ends it as hers, and his screen is put back all the same`() {
        reply("do: scroll down", "do: scroll down", "do: done")
        // In her second step the app in front is Chrome, right after her own scroll: where her move took her.
        mind.duringStep = { n -> if (n == 2) time.screen = forYou.copy(packageName = "com.android.chrome") }
        go(host(), "scroll tiktok")
        assertEquals(HerLog.EndedBy.DONE, entry().endedBy)
        assertEquals(listOf(true), time.gaveBackHers)
        // His own touch is his doing: then what is in front is not hers to take away.
        synchronized(mind.replies) { mind.replies.clear() }
        reply("do: scroll down", "do: scroll down", "do: done")
        time.screen = forYou
        mind.duringStep = { n -> if (n == 2) time.emit(LendWatch.Signal.Touch(now.get() + 30_000)) }
        mind.texts.clear()
        go(host(), "scroll tiktok")
        // 1.0.16: his touch is no ending now: she went on and finished herself.
        assertEquals(HerLog.EndedBy.DONE, entry().endedBy)
        assertEquals(listOf(true, false), time.gaveBackHers)
    }

    @Test
    fun `what she started playing is paused before his sound is put back`() {
        reply("do: watch 10", "do: done")
        mind.duringStep = { n -> if (n == 1) time.musicPlaying = true }
        go(host(), "scroll tiktok")
        assertEquals(listOf("watch", "open", "give back", "pause", "sound back"), time.order.toList())
        assertFalse(time.musicPlaying)
        // With nothing playing, nothing is paused.
        time.order.clear()
        reply("do: done")
        go(host(), "scroll tiktok")
        assertEquals(listOf("watch", "open", "give back", "sound back"), time.order.toList())
    }

    @Test
    fun `1_0_17 - there is no question in the shade before an outing, so the shade is left alone`() {
        val host = host()
        // 1.0.17: no question is put to him, so no shade is pulled down and closed.
        mind.config = mind.config.copy(personaOutingsAsk = true)
        reply("do: done")
        assertEquals(OutingHost.Began.Started, go(host, "scroll tiktok"))
        assertFalse(time.order.contains("shade"))
    }

    @Test
    fun `his messages on the screen end it before she sees anything of them`() {
        time.screen = Screen(tiktokPackage, 1080, 2520, listOf(ScreenNode(hint = "Message...", bounds = Box(0, 2300, 1080, 2400), editable = true)))
        reply("do: scroll down")
        go(host(withEyes = true), "scroll tiktok")
        // 1.0.16 (changed on purpose): his messages are no screen of his to answer any more; she is in them like anywhere.
        assertTrue(recorded.single().steps.any { it.line == "scrolled once" })
        assertFalse(mind.texts.isEmpty())
        assertEquals(listOf<PhoneTime.Before>(PhoneTime.Before.Home), time.gaveBack)
    }
}
