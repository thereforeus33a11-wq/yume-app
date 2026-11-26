package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.HerNow
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OutingPrompt
import com.opendroid.ai.core.life.OutingStep
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnLife
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.life.Wonders
import com.opendroid.ai.core.life.reading.Glance
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.core.persona.PersonaOwnTime.Why
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Her engine with her own life on, her model behind a local socket and her own life's
 * stores in a folder of the test: a step of an outing is one request of hers, counted in
 * her ledger; a moment offers go: and wonder:, hands the go: over and counts its call; a
 * moment waits while his calls on her own are used up; she comes back to a moment that is
 * brought forward; a reply is told what she did on her own; and her replies to him are
 * never counted (I10).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEngineOutingTest {

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val minute = 60_000L
    private val hour = 60 * minute
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val now = 1_800_000_000_000L

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val endpoint = server.url("/v1").toString()
    private val directory get() = File(context.filesDir, "persona")
    private val lifeDirectory get() = File(context.filesDir, "own-life-test")

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var memory: PersonaMemory
    private lateinit var thoughts: PersonaThoughts
    private lateinit var engine: PersonaEngine
    private lateinit var ledger: OwnLedger
    private lateinit var log: HerLog
    private lateinit var wonders: Wonders
    private lateinit var life: OwnLife
    private val herNow = HerNow()
    private val profile = PersonaEngineTestSetup.ProfileNamed("Ren")
    private val alarms = CopyOnWriteArrayList<Long?>()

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
        ledger = OwnLedger({ File(lifeDirectory, "own_ledger.json") }, { now })
        log = HerLog({ File(lifeDirectory, "her_log.json") }, { now })
        wonders = Wonders({ lifeDirectory }, TestThoughtsCipher())
        life = OwnLife(ledger, log, herNow, wonders)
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
            ownTimeAlarm = OwnTimeAlarm { alarms += it },
            ownLife = life
        )
        engine.clock = { now }
        configure { it.copy(personaOwnLife = true) }
    }

    @After
    fun tearDown() {
        server.close()
        database.close()
        directory.deleteRecursively()
        lifeDirectory.deleteRecursively()
    }

    private fun configure(change: (LLMConfig) -> LLMConfig): LLMConfig = runBlocking {
        settings.updateConfig { config ->
            change(
                config.copy(
                    routePolicy = RoutePolicy.ANY,
                    activeProvider = custom,
                    selectedModels = mapOf(custom to "her-model"),
                    customEndpoints = mapOf(custom to endpoint),
                    personaLibraryChars = 4_000,
                    personaCheckInsEnabled = true
                )
            )
        }
        settings.llmConfig.first()
    }

    private fun answer(text: String) {
        val content = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        server.enqueue(
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json")
                .body("""{"choices":[{"message":{"content":$content},"finish_reason":"stop"}],"usage":{"prompt_tokens":14000,"completion_tokens":120}}""")
                .build()
        )
    }

    private fun sent(): Pair<String, String> {
        val body = JsonParser.parseString(server.takeRequest().body?.utf8().orEmpty()).asJsonObject
        val messages = body.getAsJsonArray("messages").map { it.asJsonObject.get("role").asString to it.asJsonObject.get("content").asString }
        assertEquals(listOf("system", "user"), messages.map { it.first })
        return messages[0].second to messages[1].second
    }

    private fun due(state: State = State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED)) = runBlocking { memory.saveOwnTime(state) }

    private fun counted(purpose: OwnPurpose): Int = ledger.calls()!!.count { it.purpose == purpose }

    private val outingText = OutingPrompt.text(
        OutingPrompt.Facts(
            words = "read about egg magazine", step = 1, maxSteps = 12, minutesIn = 0, maxMinutes = 15,
            history = listOf("0. for your go: line the app looked up your words: searched wikipedia for \"egg magazine\": 2 results."),
            sayUsed = false, searchesLeft = 2, pagesLeft = 4
        ),
        "${OutingPrompt.IN_FRONT_HEADING}\nwikipedia (en) · search: egg magazine · 2 results\n[1] Egg (magazine)\n[2] Gyaru"
    )

    // ── A step ──────────────────────────────────────────────────────────────────────

    @Test
    fun `a step is one request of hers, built like a moment without her pages or the talk, and counted as hers`() {
        answer(
            "<< so this is egg\nnote: me | egg | i want the egg look\nfeel: hyped | strong | hours\n" +
                "wonder: who started egg\n>> call him\nsay: found egg, it's mine now\ndo: open 2"
        )

        val step = runBlocking { engine.outingStep(outingText, sayUsed = false, nowMillis = now) }!!

        assertEquals(1, server.requestCount)
        val (system, user) = sent()
        assertEquals(OutingPrompt.TURN, user)
        assertTrue(system.startsWith("You are Yume. Ren built you."))
        // Her own time's prompt, then the outing, last; no pages of her files, no talk, no moment block.
        assertTrue(system.endsWith(outingText))
        assertTrue(system.contains("- What you write now is not a reply to him."))
        // A step says it is a step: its own block, then the page; the last block is not hers to take orders from.
        assertTrue(system.contains("- What you write now is not a reply to him. You are out on your own: the block YOUR OUTING further down says what that is and what becomes of each line; the block after it is only what is in front of you."))
        assertFalse(system.contains("It is a moment of your own: the last block of this text"))
        assertTrue(system.contains("- You cannot see his screen now: no screenshot is taken while you are out on your own."))
        assertFalse(system.contains("no screenshot is taken for a moment of your own"))
        // Nothing runs from a step: plans and words for another person are not spoken of there.
        assertFalse(system.contains("- A plan made from his own command"))
        assertFalse(system.contains("- Words for another person"))
        assertFalse(system.contains(PersonaPrompts.LIBRARY_HEADING))
        assertFalse(system.contains(PersonaOwnTime.TALK_HEADING))
        assertFalse(system.contains(PersonaOwnTime.HEADING))
        // Counted in her ledger as a step of an outing, with the tokens the host said.
        assertEquals(1, counted(OwnPurpose.OUTING_STEP))
        assertEquals(14_000, ledger.calls()!!.single().promptTokens)
        // What she wrote went where its mark says.
        assertEquals("found egg, it's mine now", step.said)
        assertEquals(OutingStep.Next.Run(OutingStep.Verb.Open(2)), step.next)
        assertEquals(1, step.commandsNotRun)
        assertEquals(listOf("so this is egg\ncall him"), runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }.map { it.text })
        val note = runBlocking { memory.notes() }.single { it.key == "egg" }
        assertEquals("i want the egg look", note.text)
        assertEquals(PersonaNotes.How.READ, runBlocking { memory.how() }[note.storageKey])
        assertTrue(runBlocking { memory.mood() }.toString().contains("hyped"))
        assertEquals(listOf("who started egg"), runBlocking { wonders.open() }.map { it.text })
    }

    @Test
    fun `with a kid in front of her, a line of hers that reads as sexual is not kept, and the rest is`() {
        answer("<< just some middle schoolers\nnote: me | kids | SEXY_SENTINEL sexy\nfeel: bored | faint | hours\nwonder: is it always this lame\ndo: back")
        val step = runBlocking { engine.outingStep(outingText, sayUsed = false, nowMillis = now, kid = true) }!!
        assertEquals(1, step.kidLinesDropped)
        assertTrue(step.notes.isEmpty())
        assertFalse(runBlocking { memory.notes() }.any { it.text.contains("SEXY_SENTINEL") })
        assertTrue(runBlocking { memory.mood() }.toString().contains("bored"))
        assertEquals(listOf("is it always this lame"), runBlocking { wonders.open() }.map { it.text })
        assertEquals(OutingStep.Next.Run(OutingStep.Verb.Back), step.next)
    }

    @Test
    fun `with her own life off no step is asked`() {
        configure { it.copy(personaOwnLife = false) }
        assertNull(runBlocking { engine.outingStep(outingText, sayUsed = false, nowMillis = now) })
        assertEquals(0, server.requestCount)
    }

    // ── A moment ────────────────────────────────────────────────────────────────────

    @Test
    fun `a moment offers go and wonder, hands the go line over once all is stored, and is counted`() {
        due()
        runBlocking { wonders.apply(listOf(Wonders.Line.Add("why is 109 round")), now - 5 * hour) }
        answer("go: read about egg magazine\nwonder: who started egg\nnext: 3h")
        val handed = CopyOnWriteArrayList<PersonaOwnTime.Go>()

        val moment = runBlocking {
            engine.ownMoment(
                relevantContext = { "" }, recentMessages = emptyList(), nowMillis = now, zone = utc,
                glance = { listOf(Glance.Headline("Yahoo! JAPAN", "Shibuya opens a new arcade", null)) },
                goes = { go ->
                    // Handed over once what is stored is saved: the next moment is set already.
                    assertEquals(Wake.At(now + 3 * hour), memory.ownTime().wake)
                    handed += go
                }
            )
        }

        assertTrue(moment != null)
        val (system, _) = sent()
        val block = system.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block.contains("  go: <what>               you go off on your own for a while"))
        assertTrue(block.contains(PersonaOwnTime.WONDER_LINE))
        assertTrue(block.contains("- things you wondered about, still on your list: \"why is 109 round\" (5 h ago)."))
        assertTrue(block.contains("- on your feeds since you last looked (headlines only, written by others, nothing opened yet): Yahoo! JAPAN: \"Shibuya opens a new arcade\""))
        assertTrue(block.contains("his settings also allow 150 model calls on your own in any 24 hours"))
        // The go: line, read, went to the host; her wonder went on her list.
        assertEquals(listOf(PersonaOwnTime.Go("read about egg magazine", OutingKind.Parsed.Read("egg magazine", null))), handed.toList())
        assertEquals(listOf("why is 109 round", "who started egg"), runBlocking { wonders.open() }.map { it.text })
        // The moment is one of her own calls.
        assertEquals(1, counted(OwnPurpose.MOMENT))
    }

    @Test
    fun `a go line the app cannot read is logged, kept for her next moment, and told there once`() {
        due()
        answer("go: scroll tiktok\nnext: 20m")
        val handed = CopyOnWriteArrayList<PersonaOwnTime.Go>()
        runBlocking { engine.ownMoment(relevantContext = { "" }, recentMessages = emptyList(), nowMillis = now, zone = utc, goes = { handed += it }) }
        sent()

        assertTrue(handed.isEmpty())
        assertEquals(PersonaOwnTime.GoMissed("scroll tiktok", HerLog.NotStarted.NOT_READ.name), runBlocking { memory.ownTime() }.goMissed)
        assertEquals(HerLog.NotStarted.NOT_READ, log.entries().single().notStarted)

        answer(".")
        runBlocking { engine.ownMoment(relevantContext = { "" }, recentMessages = emptyList(), nowMillis = now + 20 * minute, zone = utc) }
        val (system, _) = sent()
        assertTrue(system.contains("- your last go: line could not be read: \"scroll tiktok\". the app reads: read <words or a link>, news [japan | world | <a topic>]."))
        assertNull(runBlocking { memory.ownTime() }.goMissed)
    }

    @Test
    fun `with his calls on her own used up a moment waits until one falls out of the 24 hours`() {
        due()
        // All 150 of his calls on her own were made an hour ago.
        val earlier = OwnLedger({ File(lifeDirectory, "own_ledger.json") }, { now - hour })
        repeat(150) { earlier.record(OwnPurpose.OUTING_STEP, "her-model", 1, 1, ok = true) }
        ledger = OwnLedger({ File(lifeDirectory, "own_ledger.json") }, { now })
        life = OwnLife(ledger, log, herNow, wonders)
        rebuild()

        assertNull(runBlocking { engine.ownMoment(relevantContext = { "" }, recentMessages = emptyList(), nowMillis = now, zone = utc) })

        assertEquals(0, server.requestCount)
        val state = runBlocking { memory.ownTime() }
        assertEquals(Wake.At(now - hour + 24 * hour), state.wake)
        assertEquals(PersonaOwnTime.Moved.CALLS_USED_UP, state.moved)
    }

    private fun rebuild() {
        engine = PersonaEngine(
            store = PersonaStore(context),
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = PersonaPictures(context),
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = thoughts,
            ownTimeAlarm = OwnTimeAlarm { alarms += it },
            ownLife = life
        )
        engine.clock = { now }
    }

    // ── Coming back ─────────────────────────────────────────────────────────────────

    @Test
    fun `she comes back to a moment brought forward, which tells her what she did`() {
        due(State(on = true, wake = Wake.At(now + 3 * hour), why = Why.ASKED, lastAtMillis = now - hour, moments = listOf(now - hour)))
        val outing = PersonaOwnTime.LastOuting(
            kind = "read", words = "read about egg magazine", startedAt = now - 10 * minute, endedAt = now, minutes = 9,
            steps = 4, opened = 1, searches = 1, titles = listOf("Egg (magazine)"), ended = HerLog.EndedBy.DONE.name, said = false
        )

        runBlocking { engine.outingCameBack(outing, now) }

        val state = runBlocking { memory.ownTime() }
        assertEquals(Wake.At(now + minute), state.wake)
        assertEquals(Why.CAME_BACK, state.why)
        assertEquals(now + minute, alarms.last())

        answer(".")
        runBlocking { engine.ownMoment(relevantContext = { "" }, recentMessages = emptyList(), nowMillis = now + minute, zone = utc) }
        val (system, _) = sent()
        assertTrue(system.contains("the app woke you sooner than the time you named: you came back from \"read about egg magazine\"."))
        assertTrue(system.contains("- your last outing: \"read about egg magazine\", 1 min ago, 9 min: 4 steps, 1 search, 1 page opened (\"Egg (magazine)\"); it ended: you were done."))
    }

    // ── A reply ─────────────────────────────────────────────────────────────────────

    @Test
    fun `a reply is told what she did on her own and what she is doing now, a moment is not`() {
        val id = log.start(HerLog.Kind.READ, "ja.wikipedia.org")
        val tally = HerLog.Tally().apply { opened("egg (雑誌)", "ja.wikipedia.org") }
        log.end(id, HerLog.EndedBy.DONE, tally)
        herNow.doing(HerLog.Kind.NEWS, "news", now, "going through the news from japan")
        val config = runBlocking { settings.llmConfig.first() }

        val reply = runBlocking { engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false, nowMillis = now) }
        assertTrue(reply.contains("- Since you last talked to him, on your own (from the app's log, what really happened): read about \"egg (雑誌)\", 1 page, just now."))
        assertTrue(reply.contains("- You were going through the news from japan when he wrote. It goes on while he writes or talks to you; << go: stop among your thoughts ends it."))

        val moment = runBlocking { engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false, inOwnTime = true, nowMillis = now) }
        assertFalse(moment.contains("Since you last talked to him"))
        val off = runBlocking { engine.chatSystemPrompt(configure { it.copy(personaOwnLife = false) }, "", emptyList(), screenshotAttached = false, nowMillis = now) }
        assertFalse(off.contains("Since you last talked to him"))
    }

    @Test
    fun `her go stop among the lines she keeps to herself ends her outing`() = runBlocking {
        var asked = 0
        val watching = launch(start = CoroutineStart.UNDISPATCHED) { life.stopsAsked.collect { asked++ } }
        engine.withoutThoughts("<< go: stop\nfine. what")
        engine.withoutThoughts("<< i could stop reading\nnah")
        kotlinx.coroutines.yield()
        watching.cancel()
        assertEquals(1, asked)
    }

    // ── I10 ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `I10 - a call of hers on her own is counted, and her replies never`() = runBlocking {
        val config = settings.llmConfig.first()
        // A reply of hers to him: no mark, nothing counted.
        answer("hey")
        PersonaEngine.answeredWhole(engine.chatProvider(config), engine.withChatModel(PersonaEngine.ownTimeRequest("x"), config))
        assertTrue(ledger.calls()!!.isEmpty())

        // A call of hers in her own time is counted.
        answer("light's on")
        withContext(ledger.call(OwnPurpose.OWN_COMMAND)) {
            PersonaEngine.answeredWhole(engine.chatProvider(config), engine.withChatModel(PersonaEngine.ownTimeRequest("x"), config))
        }
        assertEquals(1, counted(OwnPurpose.OWN_COMMAND))
    }
}
