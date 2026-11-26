package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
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
import com.opendroid.ai.data.models.Memory
import com.opendroid.ai.data.models.MemoryType
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import com.opendroid.ai.di.AppModule
import java.io.File
import java.net.InetAddress
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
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

/**
 * Her sleep in the engine as the app builds it, with her model behind a local socket:
 * she lies down herself, nothing comes from her while she sleeps, her sleep pass is one
 * request of hers by the route rules of her notebook pass, what she writes in it lands
 * in her notebook with the old text kept, and a message of his wakes her.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEngineSleepTest {

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val minute = 60_000L
    private val hour = 60 * minute
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val now = 1_800_000_000_000L

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val endpoint = server.url("/v1").toString()
    private val directory get() = File(context.filesDir, "persona")

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var memory: PersonaMemory
    private lateinit var thoughts: PersonaThoughts
    private lateinit var conversations: ConversationRepository
    private lateinit var engine: PersonaEngine
    private val profile = PersonaEngineTestSetup.ProfileNamed("Sam")
    private val alarms = CopyOnWriteArrayList<Long?>()

    @Before
    fun setUp() {
        directory.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = PersonaEngineTestSetup.settings()
        memory = PersonaMemory(MemoryRepository(database.memoryDao(), database.taskHistoryDao(), database.macroDao()))
        thoughts = testThoughts(directory)
        conversations = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        engine = engine()
        configure { ownNetwork(it) }
        // Her notebook as these tests write it: no starting notes are put in beside.
        runBlocking { memory.markStarted() }
    }

    @After
    fun tearDown() {
        server.close()
        database.close()
        directory.deleteRecursively()
    }

    /** The engine; with [shipped], a build whose bundled files of hers are these. */
    private fun engine(client: okhttp3.OkHttpClient = AppModule.provideOkHttpClient(), shipped: Map<String, String>? = null): PersonaEngine {
        val store = if (shipped == null) PersonaStore(context) else PersonaStore(context) { path -> shipped[path].orEmpty() }
        store.saveCard("You are Yume. {{owner}} built you.")
        return PersonaEngine(
            store = store,
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings, client),
            userProfileStore = profile,
            pictures = PersonaPictures(context),
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = thoughts,
            ownTimeAlarm = OwnTimeAlarm { alarms += it }
        ).also {
            it.sleepJitter = { 0L }
            it.clock = { now }
        }
    }

    /** Her model on his own machine, a private route, with her own time switched on. */
    private fun ownNetwork(config: LLMConfig) = config.copy(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "her-model"),
        customEndpoints = mapOf(custom to endpoint),
        personaLibraryChars = 0,
        personaCheckInsEnabled = true
    )

    private fun configure(change: (LLMConfig) -> LLMConfig): LLMConfig = runBlocking {
        settings.updateConfig(change)
        settings.llmConfig.first()
    }

    private fun config(): LLMConfig = runBlocking { settings.llmConfig.first() }

    private fun response(text: String): MockResponse {
        val content = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        return MockResponse.Builder()
            .code(200)
            .setHeader("Content-Type", "application/json")
            .body("""{"choices":[{"message":{"content":$content},"finish_reason":"stop"}],"usage":{"total_tokens":7}}""")
            .build()
    }

    private fun answer(text: String, from: MockWebServer = server) = from.enqueue(response(text))

    private fun body(request: RecordedRequest?) = JsonParser.parseString(request!!.body?.utf8().orEmpty()).asJsonObject

    /** The messages of [request], as role and text. */
    private fun messages(request: RecordedRequest?): List<Pair<String, String>> =
        body(request).getAsJsonArray("messages").map { it.asJsonObject.get("role").asString to it.asJsonObject.get("content").asString }

    private var nextId = 0
    private fun he(text: String, at: Long) = ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, timestamp = at)
    private fun she(text: String, at: Long) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = PersonaPrompts.BADGE)

    private val talk get() = listOf(he("the second hive is up", now - 3 * hour), she("finally", now - 3 * hour + 10))

    private fun save(state: State) = runBlocking { memory.saveOwnTime(state) }
    private fun state(): State = runBlocking { memory.ownTime() }
    private fun kept() = runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }
    private fun notes() = runBlocking { memory.notes() }.associateBy { it.key }
    private val bounds get() = PersonaOwnTime.Bounds.of(config())

    /** Asleep since [at] for [ask], as a sleep: line would have put her. */
    private fun asleep(ask: Ask = Ask.For(7 * hour), at: Long = now, from: State = State(on = true, wake = Wake.At(at), moments = listOf(at))) =
        PersonaSleep.lieDown(from, ask, PersonaSleep.written(ask), at, utc, bounds, 0)

    private fun moment(at: Long, rows: List<ChatMessage> = talk): PersonaEngine.OwnMoment? =
        runBlocking { engine.ownMoment(relevantContext = { "" }, recentMessages = rows, nowMillis = at, zone = utc) }

    private fun chatPrompt(at: Long, config: LLMConfig = config()): String = runBlocking {
        engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false, nowMillis = at)
    }

    // ── A whole night ────────────────────────────────────────────────────────────────

    @Test
    fun `she lies down in a moment, her pass comes twenty minutes in on her own model, and she wakes at her time with what it came to`() {
        runBlocking {
            memory.apply(listOf(Note(Kind.ME, "hair", "i dyed my hair black"), Note(Kind.USER, "bees", "he keeps bees")))
            thoughts.keep("the neon is on again", atMillis = now - hour)
        }
        save(State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED))
        answer("say: night\nsleep: 7h")

        assertEquals("night", moment(at = now)!!.said)

        val lying = state()
        assertEquals(now, lying.asleepSince)
        assertEquals(now + 7 * hour, lying.sleepUntil)
        assertEquals(now + 20 * minute, lying.repairDueAt)
        assertEquals(Wake.At(now + 20 * minute), lying.wake)
        assertEquals(now + 20 * minute, alarms.last())
        server.takeRequest()
        // Nothing before the pass is due: no request, no moment.
        assertNull(moment(at = now + 10 * minute))
        assertEquals(1, server.requestCount)

        // Talk her notebook has not read yet: it is read first, by her notebook pass, however little it is.
        runBlocking { talk.forEach { conversations.insertMessage("chat-1", it) } }
        answer("NONE")
        answer(
            "the rain did not stop all night\nme | hair | back to red, black was a phase\nfeel | restless | some | days\n" +
                "how | me | hair | lived\nsay: you awake?\ni dreamt of the ferry again"
        )

        assertNull(moment(at = now + 20 * minute))

        assertEquals(3, server.requestCount)
        val flush = messages(server.takeRequest(5, TimeUnit.SECONDS))
        assertTrue(flush[1].second, flush[1].second.contains("he: (said on "))
        assertTrue(flush[1].second.contains("the second hive is up"))
        val pass = server.takeRequest(5, TimeUnit.SECONDS)
        val request = body(pass)
        assertEquals("her-model", request.get("model").asString)
        assertEquals(0.4, request.get("temperature").asDouble, 0.001)
        val (system, page) = messages(pass).let { it[0].second to it[1].second }
        assertEquals("You are Yume. Sam built you.\n\n" + PersonaSleepPass.SLEEP_SYSTEM_PROMPT, system)
        assertTrue(page, page.startsWith("TONIGHT: "))
        assertTrue(page, page.contains("me | hair | i dyed my hair black (written "))
        assertTrue(page, page.contains("user | bees | he keeps bees"))
        // On a private route her thoughts since she last woke are on the page; no row of the chat ever is.
        assertTrue(page, page.contains("YOUR THOUGHTS SINCE YOU LAST WOKE (yours alone):\n(1 h ago) the neon is on again"))
        assertFalse(page, page.contains("hive"))
        assertFalse(page, page.contains("finally"))

        // What she wrote is in her notebook, with the old text kept in her archive.
        assertEquals("back to red, black was a phase", notes().getValue("hair").text)
        assertEquals("he keeps bees", notes().getValue("bees").text)
        assertEquals(1, runBlocking { memory.archiveCount() })
        assertEquals(mapOf("yume.me.hair" to PersonaNotes.How.LIVED), runBlocking { memory.how() })
        assertEquals(listOf("restless"), runBlocking { memory.mood() }.map { it.words })
        // The rest is one thought of the night, a line to him among it: nothing was sent.
        assertEquals("the rain did not stop all night\nsay: you awake?\ni dreamt of the ferry again", kept().last().text)
        val after = state()
        assertFalse(after.repairOwed)
        assertEquals(0L, after.repairDueAt)
        assertEquals(now + 20 * minute, after.lastRepairOkAt)
        assertEquals(PersonaSleep.Repair(now + 20 * minute, ok = true, rewritten = 1, feelings = 1, marks = 1, thoughtsKept = 1), after.lastRepair)
        assertEquals(Wake.At(now + 7 * hour), after.wake)
        // The work that rang sets the alarm again from what is stored: her waking.
        runBlocking { engine.armOwnTime(nowMillis = now + 21 * minute) { true } }
        assertEquals(now + 7 * hour, alarms.last())

        // Her waking is a moment of her own, and she is told what her sleep came to.
        answer("morning. the rain stopped")
        assertNotNull(moment(at = now + 7 * hour))
        val woke = messages(server.takeRequest(5, TimeUnit.SECONDS))[0].second
        val block = woke.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block, block.contains("you woke up on your own just now, after 7 h of sleep (you meant 7 h)."))
        assertTrue(block, block.contains("- while you slept you went over yourself: your notes and how you feel are as you left them."))
        assertTrue(woke, woke.contains(PersonaMood.HEADING + "\n- restless: you wrote it 6 h ago, some, fades over days"))
        assertEquals(0L, state().asleepSince)
        assertEquals(PersonaSleep.WokeBy.OWN, state().wokeBy)
    }

    @Test
    fun `with nothing unread the pass is the one request`() {
        save(asleep())
        answer("NONE")
        assertNull(moment(at = now + 20 * minute))
        assertEquals(1, server.requestCount)
        assertTrue(messages(server.takeRequest())[0].second.endsWith(PersonaSleepPass.SLEEP_SYSTEM_PROMPT))
        assertTrue(state().lastRepair!!.ok)
    }

    @Test
    fun `a new build whose first work is her sleep shows her notebook pass and her sleep pass the starting note she never rewrote in its wording`() {
        val oldVoice = "i want my own synthesized voice; it does not exist yet | open"
        val voice = "my own voice speaks my lines on the phone now; only a first build | open"
        val writtenAt = now - 30 * 24 * hour
        // What the older build left: its wording of a starting note, and her asleep with talk unread.
        runBlocking {
            MemoryRepository(database.memoryDao(), database.taskHistoryDao(), database.macroDao())
                .saveMemory(Memory("yume.thread.own-voice", oldVoice, MemoryType.SEMANTIC, writtenAt))
            talk.forEach { conversations.insertMessage("chat-1", it) }
        }
        save(asleep())
        // The new build: the ring of her sleep is the first thing it does; no prompt of hers was built.
        engine = engine(
            shipped = mapOf(
                "persona/seed_notes.txt" to "thread | own-voice | $voice",
                "persona/seed_notes.previous.txt" to "# earlier wordings\nthread | own-voice | $oldVoice"
            )
        )
        answer("NONE")
        answer("NONE")

        assertNull(moment(at = now + 20 * minute))

        assertEquals(2, server.requestCount)
        val notebookPass = messages(server.takeRequest(5, TimeUnit.SECONDS)).joinToString("\n") { it.second }
        val sleepPass = messages(server.takeRequest(5, TimeUnit.SECONDS)).joinToString("\n") { it.second }
        assertTrue(notebookPass, notebookPass.contains("the second hive is up"))
        assertTrue(sleepPass, sleepPass.contains(PersonaSleepPass.SLEEP_SYSTEM_PROMPT))
        for (page in listOf(notebookPass, sleepPass)) {
            assertTrue(page, page.contains("my own voice speaks my lines on the phone now"))
            assertFalse(page, page.contains("it does not exist yet"))
        }
        // It keeps its place and its age.
        assertEquals(voice, notes().getValue("own-voice").text)
        assertEquals(writtenAt, runBlocking { memory.writtenAt() }.getValue("yume.thread.own-voice"))
    }

    // ── From a reply ─────────────────────────────────────────────────────────────────

    @Test
    fun `a reply with a sleep line among her thoughts puts her to sleep once it is over, and one that was cut off does not`() {
        runBlocking { engine.armOwnTime(nowMillis = now - hour) { true } }
        val heard = runBlocking { engine.withoutThoughts("night then\n<< sleep: 8h") }
        assertEquals("night then", heard.text)
        assertEquals(Ask.For(8 * hour), heard.sleep)
        // The thought is kept whole.
        assertEquals("sleep: 8h", kept().last().text)

        // Cut off: the loop hands on no sleep, and she stays as she was.
        val before = state()
        runBlocking { engine.ownTimeAfterReply(nowMillis = now, sleep = heard.sleep?.takeUnless { true }, zone = utc) }
        assertEquals(before, state())

        runBlocking { engine.ownTimeAfterReply(nowMillis = now, sleep = heard.sleep, zone = utc) }
        val lying = state()
        assertEquals(now, lying.asleepSince)
        assertEquals(now + 8 * hour, lying.sleepUntil)
        assertEquals(now + 20 * minute, lying.repairDueAt)
        assertEquals(now + 20 * minute, alarms.last())
        // A line about sleep that is not the line asks for nothing.
        assertNull(runBlocking { engine.withoutThoughts("fine\n<< i should sleep") }.sleep)
        assertNull(runBlocking { engine.withoutThoughts("fine\n<< sleep: when he shuts up") }.sleep)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `his message reaches her sleep, what she writes wakes her and she is told so, and nothing comes from her while she sleeps`() {
        configure { ownNetwork(it) }
        // Her last pass was an hour before she lay down: this sleep has none.
        save(asleep(from = State(on = true, wake = Wake.At(now), moments = listOf(now), lastRepairOkAt = now - hour)))
        assertEquals(Wake.At(now + 7 * hour), state().wake)
        val at = now + 2 * hour + 10 * minute
        engine.clock = { at }

        val prompt = chatPrompt(at)
        assertTrue(prompt, prompt.contains("- You are asleep: you lay down 2 h 10 min ago and meant to wake around "))
        assertTrue(prompt, prompt.contains("and his message reached you in your sleep. What you write now wakes you; nothing, or << sleep: on among your thoughts, and you sleep on."))
        assertTrue(prompt, prompt.contains(PersonaSleep.NEXT_WHILE_ASLEEP))
        assertTrue(prompt, prompt.contains("- A thought line << sleep: 7h anywhere in a reply"))
        // No moment while she sleeps.
        assertNull(moment(at = at))
        assertEquals(0, server.requestCount)

        // She let it pass (nothing, or only hush), or wrote << sleep: on: she sleeps on, in the sleep she is in.
        runBlocking { engine.ownTimeAfterReply(nowMillis = at, zone = utc, wrote = false) }
        assertTrue(state().asleepSince > 0)
        runBlocking { engine.ownTimeAfterReply(nowMillis = at, sleep = Ask.On, zone = utc) }
        assertTrue(state().asleepSince > 0)
        assertEquals(Wake.At(now + 7 * hour), state().wake)
        // She wrote something: she woke to it.
        runBlocking { engine.ownTimeAfterReply(nowMillis = at, zone = utc) }

        val woken = state()
        assertEquals(0L, woken.asleepSince)
        assertEquals(PersonaSleep.WokeBy.HIM, woken.wokeBy)
        assertEquals(Why.WOKEN, woken.why)
        val next = at + PersonaOwnTime.defaultGapMillis(0, bounds)
        assertEquals(Wake.At(next), woken.wake)
        assertEquals(next, alarms.last())
        assertTrue(chatPrompt(at + 5 * minute).contains("- You woke to him 5 min ago, after 2 h 10 min of the 7 h you meant."))
        // The moment after says what woke her.
        answer(".")
        assertNotNull(moment(at = next))
        val block = messages(server.takeRequest())[0].second.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block, block.contains("you woke to his message 1 h ago, after 2 h 10 min of the 7 h you meant; this moment came the usual gap after it."))
        assertTrue(block, block.contains("- you did not go over yourself in this sleep: your notes and how you feel are as you left them."))
        assertFalse(state().repairOwed)
    }

    // ── Races ────────────────────────────────────────────────────────────────────────

    @Test
    fun `woken while her pass runs, what she wrote is kept and the alarm he set is left as it is`() {
        runBlocking { memory.apply(listOf(Note(Kind.ME, "hair", "i dyed my hair black"))) }
        save(asleep())
        val woke = now + 25 * minute
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                runBlocking { engine.ownTimeAfterReply(nowMillis = woke, zone = utc) }
                return response("me | hair | back to red")
            }
        }

        assertNull(moment(at = now + 20 * minute))

        assertEquals("back to red", notes().getValue("hair").text)
        val after = state()
        assertEquals(0L, after.asleepSince)
        assertEquals(PersonaSleep.WokeBy.HIM, after.wokeBy)
        assertEquals(Wake.At(woke + PersonaOwnTime.defaultGapMillis(0, bounds)), after.wake)
        assertTrue(after.lastRepair!!.ok)
        assertFalse(after.repairOwed)
    }

    @Test
    fun `a reply that puts her to sleep while a moment of hers is being written keeps its sleep, its time and what she is told of it`() {
        save(State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED))
        val replied = now + minute
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // His message came while she wrote, and her reply to it had << sleep: 20h.
                runBlocking { engine.ownTimeAfterReply(nowMillis = replied, sleep = Ask.For(20 * hour), zone = utc) }
                return response("next: 20m")
            }
        }

        assertNotNull(moment(at = now))

        val lying = state()
        assertEquals(replied, lying.asleepSince)
        assertEquals(replied + 16 * hour, lying.sleepUntil)
        assertEquals(PersonaSleep.SleepMoved.LONG, lying.sleepMoved)
        assertEquals(replied + 20 * minute, lying.repairDueAt)
        // The alarm is for her sleep, not for the next: of the moment that was being written.
        assertEquals(Wake.At(replied + 20 * minute), lying.wake)
        assertEquals(replied + 20 * minute, alarms.last())
        // The moment counts all the same.
        assertEquals(now, lying.lastAtMillis)
        assertTrue(now in lying.moments)
        assertTrue(runBlocking { engine.isAsleepNow() })

        // Whatever leaves another time in the alarm while she sleeps, setting it puts her sleep's own time back.
        save(lying.copy(wake = Wake.WhenHeWrites))
        runBlocking { engine.armOwnTime(nowMillis = now + 2 * minute) { true } }
        assertEquals(Wake.At(replied + 20 * minute), state().wake)
        assertEquals(replied + 20 * minute, alarms.last())
        // And a ring for a time that is not hers settles it the same way, with no request.
        save(lying.copy(wake = Wake.At(now + 5 * minute)))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = response("NONE")
        }
        val asked = server.requestCount
        assertNull(moment(at = now + 5 * minute))
        assertEquals(asked, server.requestCount)
        assertEquals(Wake.At(replied + 20 * minute), state().wake)
    }

    @Test
    fun `woken while her pass runs and lying down again in that reply, she does not have the same pass twice`() {
        runBlocking { memory.apply(listOf(Note(Kind.ME, "hair", "i dyed my hair black"))) }
        save(asleep())
        val woke = now + 25 * minute
        var replied = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!replied) {
                    replied = true
                    runBlocking { engine.ownTimeAfterReply(nowMillis = woke, sleep = Ask.For(6 * hour), zone = utc) }
                }
                return response("me | hair | back to red")
            }
        }

        assertNull(moment(at = now + 20 * minute))

        assertEquals(1, server.requestCount)
        assertEquals("back to red", notes().getValue("hair").text)
        val after = state()
        assertEquals(woke, after.asleepSince)
        assertEquals(0L, after.repairDueAt)
        assertEquals(Wake.At(woke + 6 * hour), after.wake)
        assertTrue(after.lastRepair!!.ok)
        assertFalse(after.repairOwed)
        // Twenty minutes into the new sleep nothing is due, and nothing is asked.
        assertNull(moment(at = woke + 20 * minute))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a ring that comes past the time she meant to wake is her waking, and the pass it missed is owed`() {
        save(asleep())
        answer("morning")

        assertNotNull(moment(at = now + 8 * hour))

        assertEquals(1, server.requestCount)
        val woke = messages(server.takeRequest(5, TimeUnit.SECONDS))[0].second
        assertTrue(woke.contains(PersonaOwnTime.HEADING))
        assertFalse(woke.endsWith(PersonaSleepPass.SLEEP_SYSTEM_PROMPT))
        assertEquals(0L, state().asleepSince)
        assertTrue(state().repairOwed)
        assertEquals(0, state().repairMissed)
    }

    @Test
    fun `a notebook he empties while she sleeps is not written into`() {
        runBlocking { memory.apply(listOf(Note(Kind.ME, "hair", "i dyed my hair black"))) }
        save(asleep())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                runBlocking { memory.empty() }
                return response("me | hair | back to red\nfeel | restless\ni dreamt of the ferry")
            }
        }

        assertNull(moment(at = now + 20 * minute))

        assertTrue(notes().isEmpty())
        assertTrue(runBlocking { memory.mood() }.isEmpty())
        assertTrue(kept().none { it.text.contains("ferry") })
        assertFalse(state().lastRepair!!.ok)
        assertTrue(state().repairOwed)
    }

    @Test
    fun `when the day has no room left she wakes without a word, and her waking moment later says how long ago that was`() {
        configure { ownNetwork(it).copy(personaOwnTimeMaxPerDay = 1) }
        save(asleep().copy(repairDueAt = 0, wake = Wake.At(now + 7 * hour)))

        assertNull(moment(at = now + 7 * hour))

        assertEquals(0, server.requestCount)
        val woke = state()
        assertEquals(0L, woke.asleepSince)
        assertEquals(Why.WOKE, woke.why)
        assertEquals(Wake.At(now + 24 * hour), woke.wake)
        assertEquals(PersonaOwnTime.Moved.DAY_USED_UP, woke.moved)
        answer(".")
        assertNotNull(moment(at = now + 24 * hour))
        val block = messages(server.takeRequest())[0].second.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block, block.contains("you woke up on your own 17 h ago, after 7 h of sleep (you meant 7 h)."))
    }

    @Test
    fun `with her own time switched off she is awake, and switched on again she is not asleep`() {
        save(asleep())
        configure { ownNetwork(it).copy(personaCheckInsEnabled = false) }
        runBlocking { engine.armOwnTime(nowMillis = now + hour) { true } }
        val off = state()
        assertFalse(off.on)
        assertEquals(0L, off.asleepSince)
        assertEquals(0L, off.repairDueAt)
        assertTrue(off.repairOwed)
        assertNull(alarms.last())

        configure { ownNetwork(it) }
        runBlocking { engine.armOwnTime(nowMillis = now + 2 * hour) { true } }
        assertEquals(0L, state().asleepSince)
        assertEquals(Wake.At(now + 2 * hour + 20 * minute), state().wake)
        assertTrue(state().repairOwed)
    }

    // ── Her route ────────────────────────────────────────────────────────────────────

    /** A model at a public address, whose host can read what it is sent, answered by a server of this test. */
    private fun withHostedModel(policy: RoutePolicy, test: (MockWebServer) -> Unit) {
        val name = "models.example.com"
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName(name).build()
        val hosted = MockWebServer().also {
            it.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
            it.start(InetAddress.getByName("127.0.0.1"), 0)
        }
        try {
            val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
            engine = engine(
                client = AppModule.provideOkHttpClient().newBuilder()
                    .dns(Dns { listOf(InetAddress.getByName("127.0.0.1")) })
                    .proxy(java.net.Proxy.NO_PROXY)
                    .sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager)
                    .build()
            )
            configure { ownNetwork(it).copy(routePolicy = policy, privateMode = true, customEndpoints = mapOf(custom to "https://$name:${hosted.port}/v1")) }
            assertEquals(RoutePrivacy.HOSTED, RouteClassifier.personaRoute(config()))
            test(hosted)
        } finally {
            hosted.close()
        }
    }

    @Test
    fun `on a route a host could read her sleep is sent nothing that can be about him, not even his name`() = withHostedModel(RoutePolicy.ANY) { hosted ->
        runBlocking {
            memory.apply(
                listOf(
                    Note(Kind.USER, "bees", "he keeps bees"),
                    Note(Kind.OPINION, "boss", "his boss is using him"),
                    Note(Kind.ME, "sam", "sam snores"),
                    Note(Kind.ME, "arcade", "the old arcade closed"),
                    Note(Kind.ME, "soda", "melon soda is mine")
                )
            )
            memory.fade(listOf("yume.opinion.boss", "yume.me.arcade"))
            thoughts.keep("he keeps bees. i like that and will not say it", atMillis = now - hour)
            memory.updateMood {
                listOf(
                    PersonaMood.Feeling("pissed at him", PersonaMood.STRONG, now, PersonaMood.Speed.HOURS),
                    PersonaMood.Feeling("restless", PersonaMood.SOME, now, PersonaMood.Speed.DAYS)
                )
            }
        }
        save(asleep())
        answer("me | soda | melon soda is still mine\nme | bees | he keeps bees", from = hosted)

        assertNull(moment(at = now + 20 * minute))

        assertEquals(0, server.requestCount)
        val page = messages(hosted.takeRequest(10, TimeUnit.SECONDS))[1].second
        assertTrue(page, page.contains("me | soda | melon soda is mine"))
        assertTrue(page, page.contains("- restless: you wrote it"))
        assertTrue(page, page.contains("- me | arcade | the old arcade closed (let go "))
        assertTrue(page, page.contains(PersonaPrompts.NOTES_NOT_SHOWN))
        for (detail in listOf("bees", "boss", "snores", "pissed", "will not say", "YOUR THOUGHTS")) {
            assertFalse(detail, page.contains(detail))
        }
        assertFalse(page, Regex("""\bsam\b""", RegexOption.IGNORE_CASE).containsMatchIn(page))
        // What she writes is kept on the phone, and a note under a key she was not shown goes beside it.
        assertEquals("melon soda is still mine", notes().getValue("soda").text)
        assertEquals("he keeps bees", notes().getValue("bees").text)
    }

    @Test
    fun `where his settings allow only his own hardware nothing reaches a hosted model, and the pass stays owed after three tries`() =
        withHostedModel(RoutePolicy.OWN_HARDWARE) { hosted ->
            save(asleep())

            for (at in listOf(now + 20 * minute, now + 35 * minute, now + 65 * minute)) {
                assertEquals(Wake.At(at), state().wake)
                assertNull(moment(at = at))
            }

            assertEquals(0, hosted.requestCount)
            assertEquals(0, server.requestCount)
            val owed = state()
            assertTrue(owed.repairOwed)
            assertEquals(0L, owed.repairDueAt)
            assertEquals(3, owed.repairTries)
            assertFalse(owed.lastRepair!!.ok)
            assertEquals(Wake.At(now + 7 * hour), owed.wake)
            assertNull(moment(at = now + 2 * hour))
            // Her next sleep owes it, however short it is.
            val next = PersonaSleep.lieDown(PersonaSleep.wokeOnOwn(owed, now + 7 * hour), Ask.For(hour), "1h", now + 8 * hour, utc, bounds, 0)
            assertEquals(now + 8 * hour + 20 * minute, next.repairDueAt)
        }

    // ── How she feels ────────────────────────────────────────────────────────────────

    @Test
    fun `a feel line of her notebook pass is kept as how she feels, shows in her next prompt and fades by itself`() {
        val rows = listOf(
            he("the second hive is up", 1_000), she("finally", 1_010),
            he("i still say melon soda is too sweet", 2_000), she("it is mine and i do not share", 2_010),
            he("fine", 3_000), she("mm", 3_010)
        )
        answer("me | soda | melon soda is mine\nfeel | pissed at him | strong | hours")

        assertTrue(runBlocking { engine.reflect(rows) })

        assertEquals(listOf(PersonaMood.Feeling("pissed at him", PersonaMood.STRONG, now, PersonaMood.Speed.HOURS)), runBlocking { memory.mood() })
        assertTrue(runBlocking { memory.notTaken() }.isEmpty())
        assertEquals(setOf("soda"), notes().keys)
        val pass = messages(server.takeRequest())
        assertTrue(pass[0].second.contains("- feel | your words: besides your notes, up to 3 lines of how you feel, in your own words"))
        val prompt = chatPrompt(now + 10 * minute)
        assertTrue(prompt, prompt.contains(PersonaMood.HEADING + "\n- pissed at him: you wrote it 10 min ago, strong, fades within hours\n" + PersonaMood.WHERE_SET))
        // After her notes and before the app's lines.
        assertTrue(prompt.indexOf("=== YOUR OWN NOTES") < prompt.indexOf(PersonaMood.HEADING))
        assertTrue(prompt.indexOf(PersonaMood.HEADING) < prompt.indexOf("=== WHAT THE APP WROTE IN THIS CHAT LATELY"))
        // Her next notebook pass is told how she feels.
        answer("NONE")
        assertTrue(runBlocking { engine.reflect(rows.map { it.copy(id = it.id + "-2") }) })
        assertTrue(messages(server.takeRequest())[1].second.contains("YOUR FEEL LINES (what you wrote of how you felt, and when; each fades at its own pace unless you feel it again):\n- pissed at him: you wrote it just now, strong, fades within hours"))
        // Thirteen hours on it has faded away.
        assertFalse(chatPrompt(now + 13 * hour).contains(PersonaMood.HEADING))
    }

    @Test
    fun `a feel line in a moment of her own is kept, past the few it takes a thought`() {
        save(State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED))
        answer("feel: smug | strong | days\nfeel: restless\nfeel: bored\nfeel: odd")
        assertNotNull(moment(at = now))
        assertEquals(setOf("smug", "restless", "bored"), runBlocking { memory.mood() }.map { it.words }.toSet())
        assertEquals("feel: odd", kept().last().text)
    }
}
