package com.opendroid.ai.core.life

import com.opendroid.ai.core.life.eyes.CameraLook
import com.opendroid.ai.core.life.eyes.Describe
import com.opendroid.ai.core.life.eyes.Eyes
import com.opendroid.ai.core.life.eyes.FoldState
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.life.eyes.HerLooks
import com.opendroid.ai.core.life.eyes.Shot
import com.opendroid.ai.core.life.eyes.Shutter
import com.opendroid.ai.core.life.reading.Feeds
import com.opendroid.ai.core.life.reading.Glance
import com.opendroid.ai.core.life.reading.HerFeeds
import com.opendroid.ai.core.life.reading.HerFetcher
import com.opendroid.ai.core.life.reading.ReadingSpace
import com.opendroid.ai.core.life.reading.Wikipedia
import com.opendroid.ai.core.persona.TestThoughtsCipher
import com.opendroid.ai.data.models.CameraWhich
import com.opendroid.ai.data.models.LLMConfig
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Her camera looks as the host of her outings runs them (OWN_LIFE_PLAN phase 2, §1.1, §1.4),
 * with her engine, her eyes, the camera and his phone replaced by fakes:
 *
 *  - the gate: no look, and no frame taken, with his screen off or locked, during a call or
 *    his talk, on a low battery, with too few calls or looks left, with another app on a
 *    camera, or where no camera faces the way she asked as the phone is folded;
 *  - his talk, Stop, his screen going off and a call call a running look off, and nothing goes
 *    to the describer after;
 *  - a frame too dark goes nowhere and costs no call;
 *  - a frame with a child or a teen in it is withheld from her, and PK-1 and the kept-line
 *    check run in her moment of looking;
 *  - I6 and I8: the frame is zeroed, nothing of it is on disk, and the log holds the camera,
 *    the time and counts, never a description.
 */
class OutingHostLookTest {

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

    // ── Fakes ────────────────────────────────────────────────────────────────────────

    private inner class Mind : OutingHost.Mind {
        @Volatile var config = LLMConfig(personaOwnLife = true, personaEyes = true, personaEyesConsentAt = 1L, personaCameraLooks = true)
        @Volatile var asleepNow = false
        val replies = ArrayDeque<String>()
        val texts = CopyOnWriteArrayList<String>()
        val kids = CopyOnWriteArrayList<Boolean>()
        val looks = CopyOnWriteArrayList<Boolean>()
        val backs = CopyOnWriteArrayList<OutingHost.Back>()
        val missed = CopyOnWriteArrayList<Pair<String, HerLog.NotStarted>>()

        override suspend fun config(): LLMConfig = config
        override fun lifeOn(config: LLMConfig): Boolean = true
        override fun thoughtsShown(config: LLMConfig): Boolean = true
        override suspend fun asleep(): Boolean = asleepNow

        override suspend fun step(outing: String, sayUsed: Boolean, nowMillis: Long, kid: Boolean, look: Boolean): OutingStep.Step? {
            texts += outing
            kids += kid
            looks += look
            now.addAndGet(20_000L)
            ledger.record(OwnPurpose.OUTING_STEP, "e2ee-her-model", 14_000, 300, ok = true)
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
        val looked = CopyOnWriteArrayList<String>()
        val asked = CopyOnWriteArrayList<String>()
        override suspend fun ask(kind: HerLog.Kind, maxMinutes: Int, atMillis: Long, camera: String) {
            asked += camera
        }
        override suspend fun said(line: String, atMillis: Long) {
            lines += line
        }

        override suspend fun looked(camera: String, atMillis: Long) {
            looked += camera
        }
    }

    /** Her eyes: open or shut, scripted words, and one EYES call in the ledger for each look, as HerEyes writes it. */
    private inner class FakeEyes : Eyes {
        @Volatile var isOpen = true
        val seen = ArrayDeque<HerEyes.Seen>()
        val described = CopyOnWriteArrayList<Describe.Source>()
        override fun open(config: LLMConfig, nowMillis: Long) = isOpen
        override fun leftToday(config: LLMConfig, nowMillis: Long): Int = 60
        override suspend fun describe(image: ByteArray, source: Describe.Source): HerEyes.Seen {
            described += source
            ledger.record(OwnPurpose.EYES, "google-gemma-4-31b-it", 900, 90, ok = true)
            return synchronized(seen) { seen.removeFirstOrNull() } ?: HerEyes.Seen.Described("A plain room.", KidGuard.Ages.Read(emptySet()))
        }
    }

    /** The camera: every frame it was asked for, by lens, and the bytes it gave, to see them zeroed. */
    private inner class FakeCamera : Shutter {
        val takes = CopyOnWriteArrayList<FoldState.Lens>()
        val frames = CopyOnWriteArrayList<ByteArray>()
        @Volatile var light = CameraLook.Light(mean = 110, spread = 40)
        @Volatile var whileSettling: () -> Unit = {}
        override suspend fun take(lens: FoldState.Lens, keepGoing: () -> Boolean): Shot {
            takes += lens
            whileSettling()
            // The camera asks at every frame while it settles.
            repeat(3) { if (!keepGoing()) return Shot.Failed(Shot.Fail.STOPPED) }
            val bytes = ByteArray(32) { 7 }
            frames += bytes
            return Shot.Taken(bytes, light)
        }
    }

    private val ok = CameraLook.Phone(screenOn = true, unlocked = true, inCall = false, cameraInUse = false, batteryPercent = 80, thermalStatus = 0)

    private val mind = Mind()
    private val room = Room()
    private val eyes = FakeEyes()
    private val camera = FakeCamera()
    @Volatile private var phone = ok
    @Volatile private var posture = FoldState.Posture.OPEN
    @Volatile private var near: Boolean? = false
    @Volatile private var armed = true

    private val looks by lazy {
        HerLooks(
            eyes = eyes, shutter = camera, phoneNow = { phone }, posture = { posture }, near = { near },
            ready = { true }, armed = { armed }, log = log, clock = { now.get() }
        )
    }

    private object NoSources : ReadingSpace.Sources {
        override suspend fun search(words: String): Wikipedia.Result<List<Wikipedia.Hit>> = error("a look reads nothing")
        override suspend fun article(title: String, lang: String): Wikipedia.Result<Wikipedia.Article> = error("a look reads nothing")
        override suspend fun fetch(url: String): HerFetcher.Fetched = error("a look fetches nothing")
        override suspend fun feed(feed: Feeds.Feed): Feeds.Read = error("a look reads no feed")
        override fun follow(url: String, name: String): HerFeeds.Followed = error("a look follows nothing")
        override suspend fun image(url: String): HerFetcher.Fetched = error("a look fetches no picture")
    }

    private fun host() = OutingHost(
        mind = mind,
        sources = NoSources,
        his = { OutgoingGuard.His(name = "Ren") },
        ledger = ledger,
        log = log,
        herNow = herNow,
        life = life,
        headlines = { _, _ -> Glance.Look(emptyList(), null) },
        herFeeds = { Feeds.DEFAULTS },
        phone = { OutingHost.Power(phone.batteryPercent, charging = false, thermalStatus = phone.thermalStatus) },
        clock = { now.get() },
        wait = { millis ->
            now.addAndGet(millis)
            delay(1)
        },
        scope = scope,
        eyes = null,
        looks = looks,
        clockWords = { "14:02" }
    )

    private fun reply(vararg lines: String) {
        synchronized(mind.replies) { lines.forEach { mind.replies.addLast(it) } }
    }

    private fun go(host: OutingHost, words: String = "look back"): OutingHost.Began = runBlocking {
        host.go(words, OutingKind.parse(words)).also { withTimeout(10_000) { host.awaitEnd() } }
    }

    private fun entry(): HerLog.Entry = log.entries().last()

    private fun logText(): String = File(folder.root, "persona/her_log.json").takeIf { it.isFile }?.readText().orEmpty()

    // ── A look end to end ───────────────────────────────────────────────────────────

    @Test
    fun `a look takes one frame in memory, one eyes call and one moment of looking, and the log holds only the camera and counts`() {
        val host = host()
        host.start(room)
        eyes.seen += HerEyes.Seen.Described("A messy desk with a pink lamp. DESC_SENTINEL", KidGuard.Ages.Read(emptySet()))
        reply("<< THOUGHT_SENTINEL that lamp\nsay: your desk is a disaster lol\nnote: me | lamp | NOTE_SENTINEL a pink lamp")

        assertEquals(OutingHost.Began.Started, go(host))

        assertEquals(listOf(FoldState.Lens.BACK), camera.takes)
        assertEquals(listOf(Describe.Source.CAMERA), eyes.described)
        // I6: the frame's bytes are zeroed once her eyes had them.
        assertTrue(camera.frames.single().all { it == 0.toByte() })
        // P2-3: her moment of looking, with the describer's words in the place of what is in front of her, and PK-1.
        val text = mind.texts.single()
        assertTrue(text.indexOf(OutingPrompt.HEADING) < text.indexOf(OutingPrompt.SAW_HEADING))
        assertTrue(text, text.contains("you looked through the back camera at 14:02. the describer wrote: \"A messy desk with a pink lamp. DESC_SENTINEL.\" the picture is gone."))
        // Her moment of looking is told as one: its request says so, not that she is out reading.
        assertEquals(listOf(true), mind.looks)
        assertTrue(text.contains(OutingPrompt.KIDS_LINE))
        assertTrue(text.contains("there is no do: here, and a >> line is never run from here."))
        assertEquals(listOf(false), mind.kids)
        // I1: her one line reached his chat; he was told she looked, by the camera alone.
        assertEquals(listOf("your desk is a disaster lol"), room.lines)
        assertEquals(listOf("back camera"), room.looked)
        // I8: the log holds the camera, the time and counts; never the description, her thought or her note.
        val e = entry()
        assertEquals(HerLog.Kind.LOOK, e.kind)
        assertEquals("back camera", e.where)
        assertEquals(emptyList<String>(), e.what)
        assertEquals(1, e.counts[CameraLook.CAMERA_LOOKS])
        assertEquals(1, e.counts[OutingHost.PICTURES_LOOKED])
        assertEquals(1, e.counts[HerLog.Tally.STEPS])
        assertEquals(2, e.calls)
        assertEquals(HerLog.EndedBy.DONE, e.endedBy)
        for (sentinel in listOf("DESC_SENTINEL", "THOUGHT_SENTINEL", "NOTE_SENTINEL", "pink lamp")) {
            assertFalse(sentinel, logText().contains(sentinel))
            assertFalse(sentinel, mind.backs.single().toString().contains(sentinel))
        }
        // She comes back with what it came to; her next moment keeps its time (her engine's rule).
        val back = mind.backs.single()
        assertEquals(OutingKind.Kind.LOOK, back.kind)
        assertEquals("back camera", back.camera)
        assertEquals(1, back.looked)
        assertEquals(1, back.steps)
        assertEquals("", back.unseen)
        assertFalse(back.metKid)
        assertFalse(host.running)
        assertEquals(HerNow.Now.Nothing, herNow.now.value)
        // I6: nothing but her log and her ledger on disk, and no picture among them.
        val files = folder.root.walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        assertEquals(setOf("her_log.json", "own_ledger.json"), files)
        assertEquals(1, ledger.calls()!!.count { it.purpose == OwnPurpose.EYES })
    }

    @Test
    fun `around takes each camera he allows, and folded a front look takes the outer camera`() {
        val host = host()
        host.start(room)
        mind.config = mind.config.copy(personaCameraWhich = CameraWhich.FRONT_AND_BACK)
        reply("<< ok", "<< ok")
        go(host, "look around")
        assertEquals(listOf(FoldState.Lens.BACK, FoldState.Lens.FRONT), camera.takes)
        assertEquals(2, eyes.described.size)
        assertEquals(listOf("back camera", "front camera"), room.looked)
        assertEquals("back and front cameras", entry().where)
        assertEquals(2, entry().counts[CameraLook.CAMERA_LOOKS])
        assertTrue(mind.texts.single().contains("you looked through the front camera, which faces him, at 14:02."))

        camera.takes.clear()
        posture = FoldState.Posture.FOLDED
        go(host, "look front")
        assertEquals(listOf(FoldState.Lens.BACK), camera.takes)
        assertEquals(FoldState.OUTER_CAMERA, entry().where)
    }

    // ── The gate ────────────────────────────────────────────────────────────────────

    @Test
    fun `the gate - no look starts, and no frame is taken, where the rules say so, and she is told why`() {
        val host = host()
        host.start(room)
        data class Case(val name: String, val why: HerLog.NotStarted, val set: () -> Unit, val words: String = "look back")
        val cases = listOf(
            Case("screen off", HerLog.NotStarted.SCREEN_OFF, { phone = ok.copy(screenOn = false) }),
            Case("locked", HerLog.NotStarted.SCREEN_OFF, { phone = ok.copy(unlocked = false) }),
            Case("call", HerLog.NotStarted.CALL, { phone = ok.copy(inCall = true) }),
            Case("battery", HerLog.NotStarted.POWER, { phone = ok.copy(batteryPercent = 15) }),
            Case("hot", HerLog.NotStarted.POWER, { phone = ok.copy(thermalStatus = 4) }),
            Case("camera in use", HerLog.NotStarted.CAMERA_BUSY, { phone = ok.copy(cameraInUse = true) }),
            Case("his talk", HerLog.NotStarted.TALKING, { life.heTalks(now.get()) }),
            Case("no looks left", HerLog.NotStarted.LOOKS_USED_UP, { mind.config = mind.config.copy(personaCameraPerDay = 0) }),
            Case("folded, back", HerLog.NotStarted.FOLDED, { posture = FoldState.Posture.FOLDED }),
            Case("hinge unread", HerLog.NotStarted.FOLD_UNKNOWN, { posture = FoldState.Posture.UNKNOWN }),
            Case("front, back only", HerLog.NotStarted.FRONT_OFF, {}, words = "look front"),
            Case("asleep", HerLog.NotStarted.ASLEEP, { mind.asleepNow = true }),
            Case("not armed", HerLog.NotStarted.NOT_READ, { armed = false }),
            Case("eyes shut", HerLog.NotStarted.NOT_READ, { eyes.isOpen = false }),
            Case("switch off", HerLog.NotStarted.NOT_READ, { mind.config = mind.config.copy(personaCameraLooks = false) }),
            Case("calls low", HerLog.NotStarted.BUDGET, {
                repeat(OwnLife.capOf(mind.config) - 9) { ledger.record(OwnPurpose.MOMENT, "m", null, null, ok = true) }
            })
        )
        val config = mind.config
        for (case in cases) {
            phone = ok
            posture = FoldState.Posture.OPEN
            armed = true
            eyes.isOpen = true
            mind.asleepNow = false
            mind.config = config
            case.set()
            val began = go(host, case.words)
            assertEquals(case.name, OutingHost.Began.NotStarted(case.why), began)
            assertEquals(case.name, emptyList<FoldState.Lens>(), camera.takes)
            assertEquals(case.name, HerLog.Kind.NOT_STARTED, entry().kind)
            assertEquals(case.name, case.why, entry().notStarted)
            assertEquals(case.name, case.words to case.why, mind.missed.last())
            if (case.name == "his talk") life.heTalked(now.addAndGet(10 * 60_000L))
        }
        assertTrue(eyes.described.isEmpty())
        assertTrue(mind.texts.isEmpty())
        assertTrue(room.looked.isEmpty())
    }

    // ── Called off while it runs ────────────────────────────────────────────────────

    @Test
    fun `his talk, his screen going off, a call and Stop call a running look off, and nothing goes to the describer`() {
        val host = host()
        host.start(room)
        val cases = listOf(
            HerLog.EndedBy.HIS_MESSAGE to { life.heTalks(now.get()) },
            HerLog.EndedBy.SCREEN_OFF to { phone = ok.copy(screenOn = false) },
            HerLog.EndedBy.CALL to { phone = ok.copy(inCall = true) },
            HerLog.EndedBy.STOP to { host.stop(HerLog.EndedBy.STOP) }
        )
        for ((ended, during) in cases) {
            phone = ok
            camera.whileSettling = during
            val began = go(host)
            assertEquals(ended.name, OutingHost.Began.Started, began)
            val e = entry()
            assertEquals(ended.name, HerLog.Kind.LOOK, e.kind)
            assertEquals(ended.name, ended, e.endedBy)
            assertEquals(ended.name, ended, mind.backs.last().endedBy)
            assertEquals(ended.name, null, e.counts[CameraLook.CAMERA_LOOKS])
            if (ended == HerLog.EndedBy.HIS_MESSAGE) life.heTalked(now.addAndGet(10 * 60_000L))
        }
        assertTrue(eyes.described.isEmpty())
        assertTrue(camera.frames.isEmpty())
        assertTrue(mind.texts.isEmpty())
        assertTrue(room.looked.isEmpty())
        assertEquals(0, ledger.calls()!!.count { it.purpose == OwnPurpose.EYES })
    }

    @Test
    fun `his voice said to her calls a running look off, and she is told he wrote or talked to her, not that he wrote`() {
        val host = host()
        host.start(room)
        phone = ok
        // His settled speech to her reaches her own life as his talk (AgentLoop.saidToHerInStream), as a message of his does.
        camera.whileSettling = { life.heTalks(now.get()) }
        assertEquals(OutingHost.Began.Started, go(host))
        val back = mind.backs.last()
        assertEquals(HerLog.EndedBy.HIS_MESSAGE, back.endedBy)
        val told = com.opendroid.ai.core.persona.PersonaOwnTime.lastOutingLine(back.lastOuting(), now.get() + 60_000L, thoughtsLeftOut = false)
        assertTrue(told, told.contains(": it was called off: he wrote or talked to you."))
        assertFalse(told, told.contains("he wrote to you"))
    }

    // ── A frame too dark ────────────────────────────────────────────────────────────

    @Test
    fun `a frame too dark, or a covered screen, goes nowhere and costs no call, and she is told why at her next moment`() {
        val host = host()
        host.start(room)
        camera.light = CameraLook.Light(mean = 4, spread = 2)
        go(host)
        assertEquals(1, camera.takes.size)
        assertTrue(camera.frames.single().all { it == 0.toByte() })
        assertTrue(eyes.described.isEmpty())
        assertTrue(mind.texts.isEmpty())
        assertEquals(1, entry().counts[CameraLook.TOO_DARK])
        assertEquals(0, entry().calls)
        assertTrue(mind.backs.last().unseen.startsWith("too dark: the phone is probably face down or in a pocket"))

        // Something close in front of the screen: no camera is opened at all.
        camera.takes.clear()
        near = true
        go(host)
        assertTrue(camera.takes.isEmpty())
        // He was told of the first look, whose camera did open; not of this one.
        assertEquals(listOf("back camera"), room.looked)
        assertEquals(null, entry().counts[CameraLook.CAMERA_LOOKS])
        assertTrue(mind.backs.last().unseen.startsWith("too dark"))
        assertEquals(0, ledger.calls()!!.count { it.purpose == OwnPurpose.EYES })
    }

    // ── A kid ───────────────────────────────────────────────────────────────────────

    @Test
    fun `a frame with a teen in it is withheld from her, and PK-1 and the kept-line check run in her moment of looking`() {
        val host = host()
        host.start(room)
        eyes.seen += HerEyes.Seen.Described("TEEN_SENTINEL a girl waving at the window", KidGuard.Ages.Read(setOf(KidGuard.Age.TEEN, KidGuard.Age.ADULT)))
        reply("<< she was so sexy\nsay: someone was at your window\n<< hope she gets home ok")

        go(host)

        val text = mind.texts.single()
        assertFalse(text, text.contains("TEEN_SENTINEL"))
        assertFalse(text.contains("waving"))
        assertTrue(text.contains("kid: the app marks what you saw kid (the describer saw a teen), so it does not show you the describer's words."))
        assertTrue(text.contains(OutingPrompt.KIDS_LINE))
        // The kept-line check ran: the line that read as sexual was dropped, never rewritten, and counted.
        assertEquals(listOf(true), mind.kids)
        val e = entry()
        assertEquals(1, e.refusals[KidGuard.category(KidGuard.Flag(KidGuard.Group.TEEN, ""))])
        assertEquals(1, e.refusals[KidGuard.LINE_DROPPED])
        assertEquals(listOf("someone was at your window"), room.lines)
        val back = mind.backs.single()
        assertTrue(back.metKid)
        // Told at her next moment (PK-2): it was her look's last step.
        assertEquals(1, back.untoldDrops)
        assertFalse(logText().contains("TEEN_SENTINEL"))
        assertFalse(logText().contains("sexy"))
    }

    @Test
    fun `a description with no ages line is not shown, and no moment is spent on it`() {
        val host = host()
        host.start(room)
        eyes.seen += HerEyes.Seen.Described("UNCHECKED_SENTINEL a street", KidGuard.Ages.Unchecked)
        go(host)
        assertTrue(mind.texts.isEmpty())
        assertEquals(1, entry().refusals[KidGuard.UNCHECKED])
        assertFalse(mind.backs.single().unseen.contains("UNCHECKED_SENTINEL"))
        assertTrue(mind.backs.single().unseen.contains("did not say whether anyone in it is a child or a teen"))
    }

    @Test
    fun `with tell me each time off he is not told, and the camera light is all he sees`() {
        val host = host()
        host.start(room)
        mind.config = mind.config.copy(personaCameraTellMe = false)
        reply("<< ok")
        go(host)
        assertEquals(1, camera.takes.size)
        assertTrue(room.looked.isEmpty())
    }

    // ── Review fixes ────────────────────────────────────────────────────────────────

    @Test
    fun `around with one look left today takes one frame, and the day ends at his number`() {
        val host = host()
        host.start(room)
        mind.config = mind.config.copy(personaCameraWhich = CameraWhich.FRONT_AND_BACK, personaCameraPerDay = 1)
        reply("<< ok")
        go(host, "look around")
        assertEquals(listOf(FoldState.Lens.BACK), camera.takes)
        assertEquals(1, entry().counts[CameraLook.CAMERA_LOOKS])
        assertEquals(1, CameraLook.usedToday(log.entries(), now.get()))
        // None left: the next does not start.
        assertEquals(OutingHost.Began.NotStarted(HerLog.NotStarted.LOOKS_USED_UP), go(host, "look around"))
        assertEquals(1, camera.takes.size)
    }

    @Test
    fun `his camera looks, her eyes or her own life switched off while a camera settles call the look off`() {
        val host = host()
        host.start(room)
        val switches = listOf<(LLMConfig) -> LLMConfig>(
            { it.copy(personaCameraLooks = false) },
            { it.copy(personaEyes = false) }
        )
        val on = mind.config
        for (off in switches) {
            mind.config = on
            camera.whileSettling = {
                mind.config = off(on)
                // Long enough for the host to read his switches again.
                Thread.sleep(OutingHost.SWITCH_LOOK_MILLIS * 4)
            }
            assertEquals(OutingHost.Began.Started, go(host))
            assertEquals(HerLog.EndedBy.SWITCHED_OFF, entry().endedBy)
            assertEquals(HerLog.EndedBy.SWITCHED_OFF, mind.backs.last().endedBy)
        }
        assertTrue(eyes.described.isEmpty())
        assertTrue(mind.texts.isEmpty())
        assertEquals(0, ledger.calls()!!.count { it.purpose == OwnPurpose.EYES })
    }

    @Test
    fun `where his settings ask him first, he is told which camera, and that the front one faces him`() {
        val host = host()
        host.start(room)
        mind.config = mind.config.copy(personaOutingsAsk = true, personaCameraWhich = CameraWhich.FRONT_AND_BACK)
        assertEquals(OutingHost.Began.Asked, runBlocking { host.go("look front", OutingKind.parse("look front")) })
        assertEquals(listOf("the front camera, which faces you"), room.asked.toList())
        runBlocking { host.notNow() }
        assertEquals(OutingHost.Began.Asked, runBlocking { host.go("look around", OutingKind.parse("look around")) })
        assertEquals("the back camera and then the front camera, which faces you (one picture each)", room.asked.last())
        runBlocking { host.notNow() }
        assertTrue(camera.takes.isEmpty())
    }
}
