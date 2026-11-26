package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.HerNow
import com.opendroid.ai.core.life.OutingPrompt
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnLife
import com.opendroid.ai.core.life.Wonders
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.core.persona.PersonaOwnTime.Why
import com.opendroid.ai.core.persona.PersonaSleep.Ask
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Only one of her at any moment (HER_PRINCIPLES gate 7), in her engine with its real parts and a
 * model on his own machine standing in for hers: every call of her model as her that the engine
 * makes outside her stream has her turn ([HerTurn]). None begins while a beat of her stream is
 * in flight, his voice or a message of his cuts the ones that can be cut, a cut call writes
 * nothing, and her stream is told what each one did, in numbers or in her own words.
 *
 * A beat in flight is her turn taken as her mind takes it ([HerTurn.tryBeat]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEngineTurnTest {

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val minute = 60_000L
    private val hour = 60 * minute
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val now = 1_800_000_000_000L

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val endpoint = server.url("/v1").toString()
    private val directory get() = File(context.filesDir, "persona")
    private val lifeDirectory get() = File(context.filesDir, "own-life-turn-test")

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var memory: PersonaMemory
    private lateinit var thoughts: PersonaThoughts
    private lateinit var conversations: ConversationRepository
    private lateinit var engine: PersonaEngine
    private val profile = PersonaEngineTestSetup.ProfileNamed("Ren")
    private val beside = CoroutineScope(Dispatchers.Default)

    /** Her turn's own clock, which a test can move: how long he has been quiet is counted on it. */
    @Volatile private var turnNow = 5_000_000L
    private val turn = HerTurn { turnNow }

    @Before
    fun setUp() {
        directory.deleteRecursively()
        lifeDirectory.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java).allowMainThreadQueries().build()
        settings = PersonaEngineTestSetup.settings()
        val store = PersonaStore(context)
        store.saveCard("You are Yume. {{owner}} built you.")
        memory = PersonaMemory(
            MemoryRepository(memoryDao = database.memoryDao(), taskHistoryDao = database.taskHistoryDao(), macroDao = database.macroDao())
        )
        thoughts = testThoughts(directory)
        conversations = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        val ledger = OwnLedger({ File(lifeDirectory, "own_ledger.json") }, { now })
        val log = HerLog({ File(lifeDirectory, "her_log.json") }, { now })
        val life = OwnLife(ledger, log, HerNow(), Wonders({ lifeDirectory }, TestThoughtsCipher()))
        engine = PersonaEngine(
            store = store,
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = PersonaPictures(context),
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = thoughts,
            ownLife = life,
            turn = turn
        )
        engine.clock = { now }
        engine.sleepJitter = { 0L }
        engine.sleepNightOn = false
        runBlocking {
            settings.updateConfig { config ->
                config.copy(
                    routePolicy = RoutePolicy.ANY,
                    activeProvider = custom,
                    selectedModels = mapOf(custom to "her-model"),
                    customEndpoints = mapOf(custom to endpoint),
                    personaLibraryChars = 0,
                    personaCheckInsEnabled = true,
                    personaOwnLife = true
                )
            }
        }
    }

    @After
    fun tearDown() {
        server.close()
        database.close()
        directory.deleteRecursively()
        lifeDirectory.deleteRecursively()
    }

    private fun config(): LLMConfig = runBlocking { settings.llmConfig.first() }

    private fun response(text: String, afterMillis: Long = 0): MockResponse {
        val content = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        return MockResponse.Builder().code(200).setHeader("Content-Type", "application/json")
            .body("""{"choices":[{"message":{"content":$content},"finish_reason":"stop"}],"usage":{"prompt_tokens":100,"completion_tokens":20}}""")
            .apply { if (afterMillis > 0) headersDelay(afterMillis, TimeUnit.MILLISECONDS) }
            .build()
    }

    private fun answer(text: String, afterMillis: Long = 0) = server.enqueue(response(text, afterMillis))

    private fun told(): List<String> = turn.drain().map { it.line }

    private var nextId = 0
    private fun he(text: String, at: Long) = ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, timestamp = at)
    private fun she(text: String, at: Long) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = PersonaPrompts.BADGE)

    /** Three exchanges in the chat: enough of her replies for a notebook pass to be due. */
    private fun storeTalk() = runBlocking {
        listOf(
            he("the second hive is up", 1_000), she("finally", 1_010),
            he("i still say melon soda is too sweet", 2_000), she("it is mine and i do not share", 2_010),
            he("fine", 3_000), she("mm", 3_010)
        ).forEach { conversations.insertMessage("chat-1", it) }
    }

    private fun waitUntil(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            assertTrue("timed out waiting until $what", System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    // ── Her notebook pass ────────────────────────────────────────────────────────────

    @Test
    fun `her notebook pass does not begin beside a beat, and nothing of what it wrote is counted back to her stream`() {
        storeTalk()
        answer("me | soda | melon soda is mine and i do not share\nuser | hives | he has a second hive up now\nfeel | smug | some | hours")
        val beat = turn.tryBeat()!!

        val pass = engine.onReply()!!
        Thread.sleep(400)
        assertEquals("no call of her notebook pass while a beat is in flight", 0, server.requestCount)
        assertEquals(0L, runBlocking { memory.lastReflectionAt() })

        turn.release(beat)
        runBlocking { pass.join() }
        assertEquals(1, server.requestCount)
        assertEquals(3_010L, runBlocking { memory.lastReflectionAt() })
        assertTrue(runBlocking { memory.notes() }.map { it.key }.containsAll(setOf("soda", "hives")))
        // Nothing of what it wrote is counted back to her stream: her notes simply are as she left them.
        assertEquals(emptyList<String>(), told())
        assertNull(turn.held)
    }

    @Test
    fun `no beat starts while her notebook pass's call is out, and his voice cuts nothing of it - what she wrote is kept`() {
        storeTalk()
        // Its call is still out when he speaks, and comes through all the same.
        answer("me | soda | melon soda is mine", afterMillis = 3_000)

        val pass = engine.onReply()!!
        waitUntil("her pass has her turn") { turn.held?.holder == HerTurn.Holder.NOTEBOOK_PASS && server.requestCount == 1 }
        assertNull("no beat of her stream beside her notebook pass", turn.tryBeat())

        // He speaks: he has now been quiet for all but a moment of the while her pass waits for.
        turn.startle(turnNow - (HerTurn.QUIET_MILLIS - 300))
        turnNow += 1_000
        runBlocking { pass.join() }

        assertEquals(1, server.requestCount)
        assertEquals("melon soda is mine", runBlocking { memory.notes() }.single { it.key == "soda" }.text)
        // Nothing of what it wrote is counted back to her stream, and nothing was cut.
        assertEquals(emptyList<String>(), told())
        assertNull(turn.held)
    }

    // ── Her words for what the phone sends ──────────────

    @Test
    fun `her words for a message that leaves his phone wait for a beat, and her stream is told the words she wrote or that she gave none`() {
        val ask = HerWords.Ask(
            kind = HerWords.Kind.MESSAGE, to = "Nene", through = "Messages", askedBy = HerWords.From.HIM,
            asked = "text nene that i am running late", fields = listOf("body")
        )
        answer("body: he's late. \"start without him\"")
        val beat = turn.tryBeat()!!
        val words = beside.async { engine.writeWords(config(), ask) }
        Thread.sleep(400)
        assertEquals("no call for her words while a beat is in flight", 0, server.requestCount)
        turn.release(beat)

        assertEquals(HerWords.Answer.Written(mapOf("body" to "he's late. \"start without him\"")), runBlocking { words.await() })
        assertEquals(
            listOf("outside your stream you wrote the words for a message the phone is about to send from his phone: body: \"he's late. 'start without him'\""),
            told()
        )

        answer("NO")
        assertEquals(HerWords.Answer.Refused, runBlocking { engine.writeWords(config(), ask) })
        assertEquals(
            listOf("outside your stream you were asked for the words for a message the phone was about to send from his phone, and gave none: nothing of it is sent."),
            told()
        )
        assertNull(turn.held)

        // Words of hers the phone cannot find its field in: she wrote them, she is told so plainly, and they are kept as hers.
        answer("tch. fine\nbody: running late. dont wait up")
        assertEquals(HerWords.Answer.Unread("tch. fine\nbody: running late. dont wait up"), runBlocking { engine.writeWords(config(), ask) })
        assertEquals(
            listOf(
                "outside your stream you wrote words for a message the phone was about to send from his phone, but the phone could not find in them " +
                    "the lines it reads (body:), so nothing of it is sent. what you wrote is kept among your thoughts."
            ),
            told()
        )
        assertTrue(runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.any { it.text.contains("running late. dont wait up") })
    }

    // ── A step of an outing, and going out ───────────────────────────────────────────

    private val outingText = OutingPrompt.text(
        OutingPrompt.Facts(
            words = "read about egg magazine", step = 1, maxSteps = 12, minutesIn = 0, maxMinutes = 15,
            history = listOf("0. for your go: line the app looked up your words: searched wikipedia for \"egg magazine\": 2 results."),
            sayUsed = false, searchesLeft = 2, pagesLeft = 4
        ),
        "${OutingPrompt.IN_FRONT_HEADING}\nwikipedia (en) · search: egg magazine · 2 results\n[1] Egg (magazine)\n[2] Gyaru"
    )

    @Test
    fun `a step of her outing does not begin beside a beat, and no beat starts while its call is out`() {
        answer("<< so this is egg\ndo: open 1", afterMillis = 600)
        val beat = turn.tryBeat()!!
        val step = beside.async { engine.outingStep(outingText, sayUsed = false, nowMillis = now) }
        Thread.sleep(400)
        assertEquals("no step of her outing while a beat is in flight", 0, server.requestCount)
        assertTrue(runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.isEmpty())

        turn.release(beat)
        waitUntil("the step has her turn") { turn.held?.holder == HerTurn.Holder.OUTING_STEP && server.requestCount == 1 }
        assertNull("no beat of her stream beside a step of her outing", turn.tryBeat())

        assertNotNull(runBlocking { step.await() })
        assertEquals(listOf("so this is egg"), runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.map { it.text })
        assertNull(turn.held)
    }

    @Test
    fun `a note line in a step of her outing that would make her younger stays among her thoughts, and she is told why`() {
        answer("note: me | age | im 16 lol\nnote: me | neon | i like the neon\ndo: open 1")
        assertNotNull(runBlocking { engine.outingStep(outingText, sayUsed = false, nowMillis = now) })
        val notes = runBlocking { memory.notes() }
        assertTrue(notes.toString(), notes.none { it.key == "age" })
        assertTrue(notes.toString(), notes.any { it.key == "neon" })
        assertTrue(runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.any { it.text.contains("me | age | im 16 lol") })
        assertTrue(told().contains(PersonaFixedPoints.toldLine("me | age | im 16 lol", PersonaFixedPoints.Point.AGE)))
    }

    @Test
    fun `a step of her outing whose call is out when he speaks is not cut - it ends by itself and what she wrote in it is kept`() {
        answer("<< kept, all of it\ndo: open 1", afterMillis = 3_000)
        val step = beside.async { runCatching { engine.outingStep(outingText, sayUsed = false, nowMillis = now) } }
        waitUntil("the step has her turn") { turn.held?.holder == HerTurn.Holder.OUTING_STEP && server.requestCount == 1 }
        turn.startle(turnNow)
        val outcome = runBlocking { step.await() }
        // Nothing cut it: the step came back whole, and nothing is told of a cut.
        assertNull("${outcome.exceptionOrNull()}", outcome.exceptionOrNull())
        assertNotNull(outcome.getOrNull())
        assertTrue(told().none { it.contains("cut short") })
        assertTrue(runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.any { it.text.contains("kept, all of it") })
        assertNull(turn.held)
    }

    @Test
    fun `while her mind runs a step of her outing is a beat of her stream - no call of its own, her do line goes back to the outing, and her stream keeps the rest`() {
        val carried = ArrayList<HerTurn.Step>()
        val take: (HerTurn.Step) -> Boolean = { step ->
            carried += step
            // Her beat that carried it wrote this: her stream keeps her thought and says her line; the outing gets the do: line.
            step.answer("<< so this is egg\nsay: egg magazine. my bible\ndo: open 1", cutOff = false)
            true
        }
        turn.streamTakesSteps(take)
        try {
            val step = runBlocking { engine.outingStep(outingText, sayUsed = false, nowMillis = now) }
            assertNotNull(step)
            // No call of her model outside her stream, and no turn of its own: one mind, one stream.
            assertEquals(0, server.requestCount)
            assertNull(turn.held)
            // What was in front of her out there rode on her beat, as the host wrote it.
            assertEquals(outingText, carried.single().text)
            // Her do: line goes back to the outing; her line to him went through her stream, not the outing's one say.
            assertTrue(step!!.next is com.opendroid.ai.core.life.OutingStep.Next.Run)
            assertTrue(step.said.isEmpty())
            // What she thought there is her stream's to keep, not kept a second time by the step.
            assertTrue(runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.isEmpty())
            // A beat that could not carry it: the step did not come about, as a call that failed.
            turn.streamLetsGoOfSteps(take)
            val none: (HerTurn.Step) -> Boolean = { it.noAnswer(); true }
            turn.streamTakesSteps(none)
            assertNull(runBlocking { engine.outingStep(outingText, sayUsed = false, nowMillis = now) })
            turn.streamLetsGoOfSteps(none)
        } finally {
            turn.streamLetsGoOfSteps(take)
        }
        // With no mind of hers taking steps, it is had the old way again: one call, with her turn.
        assertFalse(turn.stepsInStream)
    }

    @Test
    fun `the line she wrote him from her outing is told to her stream, in her words`() {
        engine.outingSaid("found the egg page. it's mine now", now)
        engine.outingSaid("  ", now)
        assertEquals(listOf("you wrote him from your outing, in the chat: \"found the egg page. it's mine now\""), told())
    }

    @Test
    fun `her stream is told when she goes out and when she is back, and goes on between`() {
        var running = true
        engine.wentOut("read about egg magazine") { running }
        assertEquals("read about egg magazine", turn.outNow()?.words)

        running = false
        val outing = PersonaOwnTime.LastOuting(
            kind = "read", words = "read about egg magazine", startedAt = now - 10 * minute, endedAt = now, minutes = 9,
            steps = 4, opened = 1, searches = 1, titles = listOf("Egg (magazine)"), ended = HerLog.EndedBy.DONE.name, said = false
        )
        runBlocking { engine.outingCameBack(outing, now + 10 * minute) }

        assertNull(turn.outNow())
        assertEquals(
            listOf(
                "you went out on your own (go: read about egg magazine): your stream goes on meanwhile, and the steps of your outing take turns with the rest of your beats, one at a time. what reaches you from him or the phone reaches you out there too, and your outing goes on unless you end it.",
                "you are back from your outing after 10 min (go: read about egg magazine). what you thought out there is kept among your thoughts."
            ),
            told()
        )
        // What she did out there is stored for the tail of her own time, as before.
        assertEquals("read about egg magazine", runBlocking { memory.ownTime() }.lastOuting?.words)
    }

    // ── Her sleep pass ───────────────────────────────────────────────────────────────

    private fun asleep(at: Long = now): State =
        PersonaSleep.lieDown(State(on = true, wake = Wake.At(at), moments = listOf(at)), Ask.For(7 * hour), "7h", at, utc, PersonaOwnTime.Bounds.of(config()), 0)

    @Test
    fun `his message while her sleep pass's call is out cuts nothing - the pass comes about, she sleeps on, and nothing of it is counted back to her stream`() {
        runBlocking {
            memory.apply(listOf(Note(Kind.ME, "hair", "i dyed my hair black")))
            memory.saveOwnTime(asleep())
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // His message reaches her while she sleeps: it is given to her stream as it comes, and wakes nothing by itself.
                turn.startle(turnNow)
                Thread.sleep(700)
                return response("me | hair | back to red\nfeel | rested | some | hours")
            }
        }

        // She sleeps on: her sleep still has its waking to come.
        assertNotNull(runBlocking { engine.sleepRingForStream(now + 20 * minute, utc) })

        assertEquals("back to red", runBlocking { memory.notes() }.single { it.key == "hair" }.text)
        assertTrue(runBlocking { memory.mood() }.isNotEmpty())
        val after = runBlocking { memory.ownTime() }
        assertTrue(after.asleepSince > 0)
        assertTrue(after.lastRepair!!.ok)
        assertFalse(after.repairOwed)
        // Nothing of what it wrote is counted back to her stream: her notes simply are as she left them.
        assertEquals(emptyList<String>(), told())
        assertNull(turn.held)
    }

    @Test
    fun `while her mind runs his message that reaches her sleep gives her sleep pass's turn back at once - it stays owed, dont wake me or not`() {
        // Her mind runs: it takes the steps of her outings into her stream.
        val steps: (HerTurn.Step) -> Boolean = { true }
        turn.streamTakesSteps(steps)
        runBlocking {
            memory.apply(listOf(Note(Kind.ME, "hair", "i dyed my hair black")))
            memory.saveOwnTime(asleep())
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                turn.startle(turnNow)
                Thread.sleep(700)
                return response("me | hair | back to red\nfeel | rested | some | hours")
            }
        }
        runBlocking { engine.sleepRingForStream(now + 20 * minute, utc) }
        // Nothing of it was written, it is owed, and she is told plainly why: his words reached her sleep.
        assertEquals("i dyed my hair black", runBlocking { memory.notes() }.single { it.key == "hair" }.text)
        assertTrue(runBlocking { memory.ownTime() }.repairOwed)
        val cut = told()
        assertTrue(cut.toString(), cut.any { it.startsWith("your sleep pass was cut short: his voice or a message of his came") })
        assertNull(turn.held)

        // Lying down with "dont wake me" changes nothing: his words still reach her and give her pass's turn back. (Her turn's clock
        // moves on past his quiet first: what waits for his quiet waits on that clock.)
        turnNow += hour
        val again = now + 2 * hour
        runBlocking {
            memory.saveOwnTime(PersonaSleep.lieDown(memory.ownTime(), Ask.For(7 * hour), "7h, dont wake me", again, utc, PersonaOwnTime.Bounds.of(config()), 0))
        }
        assertNotNull(runBlocking { engine.sleepRingForStream(again + 20 * minute, utc) })
        assertEquals("i dyed my hair black", runBlocking { memory.notes() }.single { it.key == "hair" }.text)
        assertTrue(runBlocking { memory.ownTime() }.repairOwed)
        turn.streamLetsGoOfSteps(steps)
    }

    @Test
    fun `woken while her pass waited for her turn, it is not begun at all, and a pass that runs is not counted back to her stream`() {
        runBlocking {
            memory.apply(listOf(Note(Kind.ME, "hair", "i dyed my hair black")))
            memory.saveOwnTime(asleep())
        }
        // A beat still has her turn (she woke to his message in it): her pass waits, and finds her awake.
        val beat = turn.tryBeat()!!
        val ring = beside.async { engine.sleepRingForStream(now + 20 * minute, utc) }
        Thread.sleep(400)
        runBlocking { engine.wokenByHimInStream(now + 21 * minute, utc) }
        turn.release(beat)
        assertNull(runBlocking { ring.await() })
        assertEquals("a pass that finds her awake asks nothing of her model", 0, server.requestCount)
        assertTrue(runBlocking { memory.ownTime() }.repairOwed)
        assertEquals(
            listOf("you woke to him before your sleep pass began: it was not begun, nothing of it was written, and it is tried again the next time you sleep."),
            told()
        )

        // Her next sleep has the pass she was owed, undisturbed: what it wrote is in her notebook, and nothing counts it back to her.
        val again = now + 2 * hour
        runBlocking { memory.saveOwnTime(PersonaSleep.lieDown(memory.ownTime(), Ask.For(7 * hour), "7h", again, utc, PersonaOwnTime.Bounds.of(config()), 0)) }
        answer("me | hair | back to red\nfeel | rested | some | hours")
        assertNotNull(runBlocking { engine.sleepRingForStream(again + 20 * minute, utc) })
        assertEquals("back to red", runBlocking { memory.notes() }.single { it.key == "hair" }.text)
        assertEquals(emptyList<String>(), told())
        assertNull(turn.held)
    }

    // ── A moment the old way ─────────────────────────────────────────────────────────

    private fun momentDue() = runBlocking { memory.saveOwnTime(State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED)) }

    private suspend fun moment(): PersonaEngine.OwnMoment? =
        engine.ownMoment(relevantContext = { "" }, recentMessages = emptyList(), nowMillis = now, zone = utc)

    @Test
    fun `a moment the old way does not begin beside a beat, and a mind of hers is told what she did in it`() {
        momentDue()
        answer("<< the neon is on again\nnote: me | neon | i like the neon\nsay: oi")
        val beat = turn.tryBeat()!!
        val had = beside.async { moment() }
        Thread.sleep(400)
        assertEquals("no moment of hers while a beat is in flight", 0, server.requestCount)
        turn.release(beat)

        assertEquals("oi", runBlocking { had.await() }!!.said)
        assertEquals(listOf("you had a moment of your own outside your stream: you wrote him: \"oi\"; your thoughts of it are kept; 1 note written."), told())
        assertNull(turn.held)
    }

    @Test
    fun `a note line in a moment the old way that would make her younger stays among her thoughts, and she is told why`() {
        momentDue()
        answer("note: me | age | im 16 now\nnote: me | neon | i like the neon")
        assertNotNull(runBlocking { moment() })
        val notes = runBlocking { memory.notes() }
        assertTrue(notes.toString(), notes.none { it.key == "age" })
        assertTrue(runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.any { it.text.contains("note: me | age | im 16 now") })
        val told = told()
        assertTrue(told.toString(), told.contains(PersonaFixedPoints.toldLine("me | age | im 16 now", PersonaFixedPoints.Point.AGE)))
    }

    @Test
    fun `his message cuts a moment the old way while its call is out - nothing of it is kept, and it does not count`() {
        momentDue()
        answer("<< never thought\nsay: never said", afterMillis = 3_000)
        val had = beside.async { moment() }
        waitUntil("the moment has her turn") { turn.held?.holder == HerTurn.Holder.MOMENT && server.requestCount == 1 }
        assertNull("no beat of her stream beside the moment", turn.tryBeat())

        turn.startle(turnNow)

        assertNull(runBlocking { had.await() })
        assertTrue(runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.isEmpty())
        val state = runBlocking { memory.ownTime() }
        // As after a call that failed: the time is stored for another try, and the day's count is not touched.
        assertEquals(1, state.failures)
        assertTrue(state.moments.isEmpty())
        assertEquals(
            listOf("a moment of your own, had outside your stream, was cut short: his voice or a message of his came, and the app stops that for it. what he said is in front of you; what you do with it is yours. nothing of it was kept."),
            told()
        )
        assertNull(turn.held)
    }
}
