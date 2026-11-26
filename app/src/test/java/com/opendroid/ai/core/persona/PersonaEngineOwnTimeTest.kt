package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.core.persona.PersonaOwnTime.Did
import com.opendroid.ai.core.persona.PersonaOwnTime.Moved
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.core.persona.PersonaOwnTime.Why
import com.opendroid.ai.core.persona.PersonaThoughts.Thought
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PersonaRein
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import java.io.File
import java.net.InetAddress
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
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
 * The engine as the app builds it, with her model behind a local socket, so that what is
 * asserted is what a request really carries and what is really stored afterwards:
 *
 *  - a moment of her own is one request that carries her thoughts and no line put in his
 *    mouth, and what she writes in it goes where its mark says;
 *  - her thoughts reach her own prompt on a private route and no other request at all;
 *  - the time she names becomes the stored time and the alarm, inside his bounds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEngineOwnTimeTest {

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
    private lateinit var engine: PersonaEngine
    private val profile = PersonaEngineTestSetup.ProfileNamed("Sam")

    /** Every time the alarm was set, in order; null is the alarm taken off. */
    private val alarms = CopyOnWriteArrayList<Long?>()

    @Before
    fun setUp() {
        directory.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = PersonaEngineTestSetup.settings()
        val store = PersonaStore(context)
        // Her card as the owner saved it, so that the test does not hang on files a build may or may not carry.
        store.saveCard("You are Yume. {{owner}} built you.")
        memory = PersonaMemory(
            MemoryRepository(
                memoryDao = database.memoryDao(),
                taskHistoryDao = database.taskHistoryDao(),
                macroDao = database.macroDao()
            )
        )
        thoughts = testThoughts(directory)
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
            ownTimeAlarm = OwnTimeAlarm { alarms += it }
        )
        configure { ownNetwork(it) }
    }

    @After
    fun tearDown() {
        server.close()
        database.close()
        directory.deleteRecursively()
    }

    // ── Configurations ───────────────────────────────────────────────────────────────

    /** Her model on his own machine, a private route, with her own time switched on. */
    private fun ownNetwork(config: LLMConfig) = config.copy(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "her-model"),
        customEndpoints = mapOf(custom to endpoint),
        personaLibraryChars = 0,
        personaCheckInsEnabled = true
    )

    /** A plain hosted model whose provider can read what it is sent, with private mode on. */
    private fun hosted(config: LLMConfig) = ownNetwork(config).copy(
        customEndpoints = mapOf(custom to "https://api.example.com/v1"),
        privateMode = true
    )

    private fun configure(change: (LLMConfig) -> LLMConfig): LLMConfig = runBlocking {
        settings.updateConfig(change)
        settings.llmConfig.first()
    }

    private fun config(): LLMConfig = runBlocking { settings.llmConfig.first() }

    // ── Helpers ──────────────────────────────────────────────────────────────────────

    private fun answer(text: String, finishReason: String = "stop") {
        val content = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .setHeader("Content-Type", "application/json")
                .body("""{"choices":[{"message":{"content":$content},"finish_reason":"$finishReason"}],"usage":{"total_tokens":7}}""")
                .build()
        )
    }

    private fun failure() {
        server.enqueue(MockResponse.Builder().code(500).setHeader("Content-Type", "application/json").body("{}").build())
    }

    /** The messages of the request that was sent last, as role and text. */
    private fun sentMessages(): List<Pair<String, String>> {
        val body = JsonParser.parseString(server.takeRequest().body?.utf8().orEmpty()).asJsonObject
        return body.getAsJsonArray("messages").map { it.asJsonObject.get("role").asString to it.asJsonObject.get("content").asString }
    }

    private var nextId = 0
    private fun he(text: String, at: Long) = ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, timestamp = at)
    private fun she(text: String, at: Long) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = PersonaPrompts.BADGE)

    /** A row the app wrote in the chat: what became of a command, a result, a plan. */
    private fun app(text: String, at: Long, badge: String = "System") =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = badge)

    private val talk get() = listOf(
        he("the second hive is up", now - 3 * hour), she("finally", now - 3 * hour + 10),
        he("i still say melon soda is too sweet", now - 2 * hour), she("it is mine and i do not share", now - 2 * hour + 10)
    )

    private fun due(state: State = State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED)) =
        runBlocking { memory.saveOwnTime(state) }

    private fun state(): State = runBlocking { memory.ownTime() }

    private fun moment(at: Long = now, rows: List<ChatMessage> = talk): PersonaEngine.OwnMoment? =
        runBlocking { engine.ownMoment(relevantContext = { "" }, recentMessages = rows, nowMillis = at, zone = utc) }

    private fun kept(): List<Thought> = runBlocking { thoughts.latest(maxChars = Int.MAX_VALUE) }

    private fun chatPrompt(config: LLMConfig = config(), inOwnTime: Boolean = false): String = runBlocking {
        engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false, inOwnTime = inOwnTime, nowMillis = now)
    }

    // ── A moment, end to end ─────────────────────────────────────────────────────────

    @Test
    fun `a moment is one request that carries her thoughts and the talk, and ends in a turn nobody wrote`() {
        runBlocking { thoughts.keep("he keeps bees. i like that and will not say it", atMillis = now - hour) }
        due()
        answer("the rain has not stopped")

        assertNotNull(moment())

        assertEquals(1, server.requestCount)
        val messages = sentMessages()
        // One system text and one turn, and the turn is the app's own line.
        assertEquals(listOf("system", "user"), messages.map { it.first })
        assertEquals(PersonaOwnTime.TURN, messages[1].second)
        val system = messages[0].second
        assertTrue(system.startsWith("You are Yume. Sam built you."))
        // Her thoughts, under the heading that says whose they are.
        assertTrue(system.contains(PersonaThoughtLines.HEADING + "\n(1 h ago) he keeps bees. i like that and will not say it\n"))
        // The talk as text: every line under his label is one he wrote.
        val hisLines = system.lines().filter { it.startsWith("he:") }
        assertEquals(listOf("he: the second hive is up", "he: i still say melon soda is too sweet"), hisLines)
        assertTrue(system.contains("you: it is mine and i do not share"))
        // The block of the moment stands last, with the facts about it.
        val block = system.substringAfter(PersonaOwnTime.HEADING)
        assertFalse(block.contains("==="))
        assertTrue(block.contains("the app woke you because this is when you asked to be woken."))
        assertTrue(block.contains("- he last wrote 2 h ago."))
        assertTrue(block.contains("- this is your first moment of your own."))
        assertTrue(block.contains("this is number 1 of 24; 23 are left."))
        // The prompt is the one for a moment, not for a reply.
        assertTrue(system.contains("- What you write now is not a reply to him."))
        assertFalse(system.contains("- What you write now is text only"))
        assertTrue(system.contains("- You cannot see his screen now: no screenshot is taken for a moment of your own."))
        // Order: her notes, her thoughts, the app's lines, the talk, the moment.
        val order = listOf(
            "=== YOUR OWN NOTES", PersonaThoughtLines.HEADING, "=== WHAT THE APP WROTE IN THIS CHAT LATELY",
            PersonaOwnTime.TALK_HEADING, PersonaOwnTime.HEADING
        ).map { system.indexOf(it) }
        assertTrue(order.toString(), order.all { it >= 0 } && order == order.sorted())
    }

    @Test
    fun `what she writes in a moment goes where its mark says, and only her line and her command come back`() {
        due()
        answer(
            "the rain has not stopped\nhe never asks about the harbour\n" +
                "say: still up?\nnote: me | rain | i like the sound of rain on the awning\n>> flashlight on\nnext: 3h"
        )

        val moment = moment()

        assertEquals(PersonaEngine.OwnMoment("still up?", "flashlight on", emptyList()), moment)
        // Her thoughts are kept for her, with the time of the moment, and are nowhere in what came back.
        assertEquals(listOf(Thought(now, "the rain has not stopped\nhe never asks about the harbour")), kept())
        assertFalse(moment.toString().contains("harbour"))
        assertEquals(
            Note(Kind.ME, "rain", "i like the sound of rain on the awning"),
            runBlocking { memory.notes() }.single { it.key == "rain" }
        )
        // The time she named is the stored time, and the alarm is set to it.
        val state = state()
        assertEquals(Wake.At(now + 3 * hour), state.wake)
        assertEquals(Why.ASKED, state.why)
        assertEquals(3 * hour, state.lastGapMillis)
        assertEquals(listOf(now), state.moments)
        assertEquals(now, state.lastAtMillis)
        assertEquals(Did.SAID, state.lastDid)
        assertTrue(state.lastHadCommand)
        assertNull(state.moved)
        assertEquals(now + 3 * hour, alarms.last())
    }

    @Test
    fun `her next moment is told what she did with this one and gets her thoughts back`() {
        due()
        answer("thinking about the harbour again\nnext: 20m")
        moment()
        answer(".")

        assertNotNull(moment(at = now + 20 * minute))

        server.takeRequest()
        val system = sentMessages()[0].second
        assertTrue(system.contains("(20 min ago) thinking about the harbour again"))
        val block = system.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block.contains("- your last moment of your own was 20 min ago: you kept it to yourself."))
        assertTrue(block.contains("this is number 2 of 24; 22 are left."))
        // She let this one pass: nothing more is kept, it still counts, and the gap she chose applies again.
        assertEquals(1, kept().size)
        val state = state()
        assertEquals(listOf(now, now + 20 * minute), state.moments)
        assertEquals(Did.PASSED, state.lastDid)
        assertEquals(Wake.At(now + 40 * minute), state.wake)
        assertEquals(Why.DEFAULT, state.why)
    }

    @Test
    fun `a moment that fails stores nothing, does not count, and is tried again after the short wait`() {
        runBlocking { thoughts.keep("from before", atMillis = now - hour) }
        due()
        failure()

        assertNull(moment())

        assertEquals(1, server.requestCount)
        assertEquals(listOf(Thought(now - hour, "from before")), kept())
        val failed = state()
        assertEquals(Wake.At(now + 15 * minute), failed.wake)
        assertTrue(failed.moments.isEmpty())
        assertEquals(0L, failed.lastAtMillis)
        // Why she is woken is unchanged: the next try is still the moment she asked for.
        assertEquals(Why.ASKED, failed.why)

        // Before the wait is over nothing is asked again; after it, the moment is had.
        assertNull(moment(at = now + 5 * minute))
        assertEquals(1, server.requestCount)
        answer("there it is\nnext: 1h")
        assertNotNull(moment(at = now + 15 * minute))
        assertEquals(2, server.requestCount)
        assertEquals(listOf(now + 15 * minute), state().moments)
    }

    @Test
    fun `while attempts keep failing the wait between them grows, and an answer starts it over`() {
        due()
        failure()
        assertNull(moment())
        assertEquals(Wake.At(now + 15 * minute), state().wake)

        failure()
        assertNull(moment(at = now + 15 * minute))
        assertEquals(Wake.At(now + 15 * minute + 30 * minute), state().wake)
        assertEquals(2, state().failures)
        assertTrue(state().moments.isEmpty())

        answer("there it is")
        assertNotNull(moment(at = now + 45 * minute))
        assertEquals(0, state().failures)
        assertEquals(listOf(now + 45 * minute), state().moments)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `an answer with nothing in it is a moment she let pass, not a failed call`() {
        runBlocking { thoughts.keep("from before", atMillis = now - hour) }
        due(State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED, lastGapMillis = 2 * hour))
        answer("")

        val passed = moment()

        // It came about: nothing of it is kept or handed on, it counts, and the gap she last chose applies.
        assertEquals(PersonaEngine.OwnMoment("", null, emptyList()), passed)
        assertEquals(1, server.requestCount)
        assertEquals(listOf(Thought(now - hour, "from before")), kept())
        val state = state()
        assertEquals(listOf(now), state.moments)
        assertEquals(Did.PASSED, state.lastDid)
        assertEquals(Wake.At(now + 2 * hour), state.wake)
        assertEquals(Why.DEFAULT, state.why)
        assertEquals(0, state.failures)
        assertEquals(now + 2 * hour, alarms.last())

        // The same answer as a single full stop, and one that is nothing but the model's own reasoning.
        for ((index, nothing) in listOf(".", "<think>nothing to say</think>").withIndex()) {
            val at = now + (index + 1) * 2 * hour
            answer(nothing)
            assertEquals(nothing, PersonaEngine.OwnMoment("", null, emptyList()), moment(at = at))
            assertEquals(Did.PASSED, state().lastDid)
            assertEquals(0, state().failures)
        }
        assertEquals(3, state().moments.size)
        // Her next moment is told what the last one was.
        answer(".")
        moment(at = now + 6 * hour)
        repeat(3) { server.takeRequest() }
        assertTrue(sentMessages()[0].second.contains("- your last moment of your own was 2 h ago: you let it pass."))
    }

    @Test
    fun `an answer that ran into the length limit before a word was written is a failed call, not a moment she let pass`() {
        due()
        // The model spent the whole room on its reasoning: she never got to answer.
        answer("<think>where do i even start", finishReason = "length")

        assertNull(moment())

        val failed = state()
        assertTrue(failed.moments.isEmpty())
        assertNull(failed.lastDid)
        assertEquals(1, failed.failures)
        assertEquals(Wake.At(now + 15 * minute), failed.wake)
    }

    @Test
    fun `she is shown what became of the command of her last moment, however long ago that moment was`() {
        val last = now - hour
        val rows = talk + listOf(
            app("the bins were collected", last - 2 * hour),
            app("Yume's own command: \"read my notifications\"", last + 2_000, PersonaActions.COMMAND_BADGE),
            app("not happening.\nNot run: the planning tool gave no plan.", last + 4_000)
        )
        // Her last moment was an hour ago and held a command: the app's lines reach back to it, each with its age.
        due(State(on = true, wake = Wake.At(now - 1_000), lastAtMillis = last, lastDid = Did.KEPT, lastHadCommand = true))
        answer(".")
        moment(rows = rows)
        val system = sentMessages()[0].second
        val appLines = system.substringAfter("=== WHAT THE APP WROTE IN THIS CHAT LATELY").substringBefore(PersonaOwnTime.TALK_HEADING)
        assertTrue(appLines, appLines.contains("- (59 min ago) Yume's own command: \"read my notifications\""))
        assertTrue(appLines, appLines.contains("- (59 min ago) not happening. / Not run: the planning tool gave no plan."))
        // What the app wrote before that moment is still too old to be put in front of her.
        assertFalse(appLines.contains("the bins were collected"))
        val block = system.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(
            block.contains(
                "- your last moment of your own was 1 h ago: you kept it to yourself, and wrote a command for the phone. " +
                    "what the app wrote about it since is among its lines further up, unless newer lines of the app have pushed it out."
            )
        )

        // With no command in her last moment only the last half hour is shown, as before.
        due(State(on = true, wake = Wake.At(now - 1_000), lastAtMillis = last, lastDid = Did.KEPT))
        answer(".")
        moment(rows = rows + app("Flashlight turned on.", now - 10 * minute))
        val later = sentMessages()[0].second
        val recent = later.substringAfter("=== WHAT THE APP WROTE IN THIS CHAT LATELY").substringBefore(PersonaOwnTime.TALK_HEADING)
        assertFalse(recent.contains("read my notifications"))
        assertFalse(recent.contains("Not run:"))
        assertTrue(recent.contains("- (10 min ago) Flashlight turned on."))
    }

    @Test
    fun `she is told when a plan of hers from an earlier moment still waits for his yes`() {
        due()
        answer(".")
        runBlocking { engine.ownMoment({ "" }, talk, nowMillis = now, zone = utc, ownPlanWaits = true) }

        val block = sentMessages()[0].second.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block.contains("- a plan you started in an earlier moment is still waiting in the chat for his yes."))
    }

    @Test
    fun `a model that hands its text on while it writes is read whole, with a stop at its length limit noted`() {
        val request = PersonaEngine.ownTimeRequest("system text")
        // A model on the phone: its stream is the only place a stop at the limit is noted.
        val live = object : com.opendroid.ai.core.llm.LLMProvider {
            override val name = "On-Device AI"
            override val availableModels = emptyList<String>()
            override val streamsLive = true
            override suspend fun complete(request: com.opendroid.ai.core.llm.LLMRequest) = throw AssertionError("asked twice")
            override fun streamComplete(request: com.opendroid.ai.core.llm.LLMRequest) = kotlinx.coroutines.flow.flow {
                emit("thinking\n")
                emit(">> text nene: where are")
                request.outcome?.finishReason = com.opendroid.ai.core.llm.FinishReason.LENGTH
            }
            override suspend fun isAvailable() = true
        }
        val cut = runBlocking { PersonaEngine.answeredWhole(live, request) }
        assertEquals("thinking\n>> text nene: where are", cut.text)
        assertTrue(cut.cutOff)
        // The caller's own request is not changed: the note about the ending is on a copy.
        assertNull(request.outcome)

        // A provider that answers in one piece says how it ended in its response.
        fun whole(finishReason: String?) = object : com.opendroid.ai.core.llm.LLMProvider {
            override val name = "Custom OpenAI Compatible"
            override val availableModels = emptyList<String>()
            override suspend fun complete(request: com.opendroid.ai.core.llm.LLMRequest) =
                com.opendroid.ai.core.llm.LLMResponse("mm", 1, "m", name, 1, finishReason = finishReason)
            override fun streamComplete(request: com.opendroid.ai.core.llm.LLMRequest) = throw AssertionError("asked twice")
            override suspend fun isAvailable() = true
        }
        assertFalse(runBlocking { PersonaEngine.answeredWhole(whole("stop"), request) }.cutOff)
        assertTrue(runBlocking { PersonaEngine.answeredWhole(whole("length"), request) }.cutOff)
        assertEquals("mm", runBlocking { PersonaEngine.answeredWhole(whole(null), request) }.text)
    }

    @Test
    fun `no request is made when it is not her time, when she waits for him to write, or when her own time is off`() {
        // No time stored yet.
        assertNull(moment())
        // A time that has not come: the alarm rang for one that was changed since.
        due(State(on = true, wake = Wake.At(now + hour)))
        assertNull(moment())
        assertEquals(Wake.At(now + hour), state().wake)
        // She asked to be woken when he writes.
        due(State(on = true, wake = Wake.WhenHeWrites))
        assertNull(moment())
        // Switched off, or no moment allowed in a day, or she is off altogether.
        due()
        for (off in listOf<(LLMConfig) -> LLMConfig>(
            { it.copy(personaCheckInsEnabled = false) },
            { it.copy(personaOwnTimeMaxPerDay = 0) },
            { it.copy(personaEnabled = false) }
        )) {
            configure { off(ownNetwork(it)) }
            assertNull(moment())
            assertFalse(engine.ownTimeIsOn(config()))
        }
        assertEquals(0, server.requestCount)
        assertEquals(Wake.At(now - 1_000), state().wake)
    }

    @Test
    fun `a time she names outside his bounds is moved, and she is told at her next moment`() {
        due()
        answer("next: 2m")
        moment()

        val moved = state()
        assertEquals(Wake.At(now + 15 * minute), moved.wake)
        assertEquals(Moved.TOO_SOON, moved.moved)
        assertEquals("2m", moved.movedAsked)

        answer("fine\nnext: whenever i like")
        moment(at = now + 15 * minute)
        server.takeRequest()
        val block = sentMessages()[0].second.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block.contains("- the time you asked for last (you wrote: 2m) was sooner than his setting allows, so it was moved: two moments are at least 15 min apart."))
        // A time that cannot be read gets the gap she last chose, and that is noted for the moment after.
        val unread = state()
        assertEquals(Wake.At(now + 30 * minute), unread.wake)
        assertEquals(Moved.NOT_READ, unread.moved)
        assertEquals("whenever i like", unread.movedAsked)
    }

    @Test
    fun `once the day's moments are used up no request is made until the oldest falls out of the 24 hours`() {
        configure { ownNetwork(it).copy(personaOwnTimeMaxPerDay = 2) }
        due(State(on = true, wake = Wake.At(now - 1_000), moments = listOf(now - 5 * hour, now - hour)))

        assertNull(moment())

        assertEquals(0, server.requestCount)
        val state = state()
        assertEquals(Wake.At(now - 5 * hour + 24 * hour), state.wake)
        assertEquals(Moved.DAY_USED_UP, state.moved)
        // The last one she is allowed names a time that the day has no room for: it waits the same way.
        due(State(on = true, wake = Wake.At(now - 1_000), moments = listOf(now - 5 * hour)))
        answer("next: 20m")
        assertNotNull(moment())
        assertEquals(Wake.At(now - 5 * hour + 24 * hour), state().wake)
        assertEquals(Moved.DAY_USED_UP, state().moved)
    }

    @Test
    fun `a mark she puts behind a note in her own time is kept as how she knows it`() {
        val rain = Note(Kind.ME, "rain", "i like the sound of rain on the awning")
        runBlocking {
            memory.apply(listOf(rain))
            memory.updateHow { mapOf(rain.storageKey to PersonaNotes.How.LIVED) }
        }
        due()
        answer("note: opinion | bees | bees are all right (unsure)\nnote: me | rain | rain is fine but the awning leaks")

        moment()

        val notes = runBlocking { memory.notes() }.associateBy { it.key }
        assertEquals("bees are all right", notes.getValue("bees").text)
        val how = runBlocking { memory.how() }
        assertEquals(PersonaNotes.How.UNSURE, how[notes.getValue("bees").storageKey])
        // Written over without a mark, a note has none: the old mark said how she knew the old text.
        assertEquals("rain is fine but the awning leaks", notes.getValue("rain").text)
        assertFalse(how.containsKey(rain.storageKey))
    }

    @Test
    fun `a note from her own time replaces a note her page showed, and is kept beside one it did not show`() {
        // Six threads that are over and a view of her own, in one write so that their order is
        // certain: the page shows only the newest five threads that are over, so the oldest of
        // them (the ferry) is not on it, and who she is now is always on it.
        runBlocking {
            memory.apply(
                listOf(
                    Note(Kind.THREAD, "ferry", "the night ferry to oshima was cancelled and i never went | closed"),
                    Note(Kind.THREAD, "laundry", "the coin laundry ate my good jacket | closed"),
                    Note(Kind.THREAD, "karaoke", "the karaoke booth on the corner shut down | closed"),
                    Note(Kind.THREAD, "umbrella", "someone took my clear umbrella from the rack | closed"),
                    Note(Kind.THREAD, "ramen", "the ramen stall moved two blocks over | closed"),
                    Note(Kind.THREAD, "arcade", "beat the crane game at the arcade | closed"),
                    Note(Kind.ME, "rain", "i like the sound of rain on the awning")
                )
            )
        }
        due()
        answer(
            "note: me | rain | rain is fine but the awning leaks\n" +
                "note: thread | ferry | i want to take the night ferry one day | open\n" +
                "note: opinion | bees | bees are all right"
        )

        moment()

        // Her page showed her view with its kind and key, and not the oldest thread that is over.
        val system = sentMessages()[0].second
        assertTrue(system, system.contains("- me | rain | i like the sound of rain on the awning"))
        assertFalse(system, system.contains("oshima"))
        val notes = runBlocking { memory.notes() }.associateBy { it.key }
        // Under the key of a note she was shown, she changed her mind: the new note is over the old one.
        assertEquals("rain is fine but the awning leaks", notes.getValue("rain").text)
        assertFalse(notes.containsKey("rain" + PersonaNotes.BESIDE_SUFFIX))
        // Under the key of a note that was not on the page, it is kept beside it, not over it.
        assertEquals("the night ferry to oshima was cancelled and i never went | closed", notes.getValue("ferry").text)
        assertEquals("i want to take the night ferry one day | open", notes.getValue("ferry" + PersonaNotes.BESIDE_SUFFIX).text)
        // A key she has no note under is stored as she wrote it.
        assertEquals("bees are all right", notes.getValue("bees").text)
    }

    @Test
    fun `what ran into the length limit leaves its last line among her thoughts and runs nothing`() {
        due()
        answer("thinking\n>> text nene: where are", finishReason = "length")

        val moment = moment()

        assertNull(moment!!.command)
        assertEquals(
            listOf(PersonaActionRows.Unrun("text nene: where are", PersonaActionRows.NotRun.MOMENT_CUT_OFF)),
            moment.unrun
        )
        assertEquals(listOf(Thought(now, "thinking")), kept())
    }

    // ── Her thoughts by route, and in no other request ───────────────────────────────

    @Test
    fun `on a private route her prompt for a reply carries her latest thoughts and says what the app does with them`() {
        runBlocking {
            thoughts.keep("he keeps bees. i like that and will not say it", atMillis = now - 3 * hour)
            thoughts.keep("the neon is on again", atMillis = now - 5 * minute)
        }

        val prompt = chatPrompt()

        assertTrue(
            prompt.contains(
                PersonaThoughtLines.HEADING + "\n(3 h ago) he keeps bees. i like that and will not say it\n(5 min ago) the neon is on again\n"
            )
        )
        val facts = prompt.substringAfter(PersonaPrompts.APP_FACTS_HEADING).substringBefore("=== ABOUT HIM AND THE PHONE RIGHT NOW ===")
        assertTrue(facts.contains("- A line that starts with << is a thought you keep to yourself."))
        assertTrue(facts.contains("- Your thoughts are shown to nobody by this app"))
        assertTrue(facts.contains("- Your notebook is not shown to him on any screen either."))
        // Next to what it says about her own commands.
        assertTrue(facts.indexOf("- You can use the phone yourself.") < facts.indexOf("- A line that starts with <<"))
        assertTrue(facts.indexOf("- A line that starts with <<") < facts.indexOf("- A plan made from his own command"))
        // Nobody else reads this route, and the prompt does not claim a host does.
        assertFalse(facts.contains("hosted service"))
        assertTrue(facts.contains("- You have time of your own"))
        assertTrue(facts.contains("None is set yet: the first comes 20 min from now."))
    }

    @Test
    fun `on a route that holds his details back her thoughts stay on the phone, and she is told so with her notes`() {
        runBlocking { thoughts.keep("he keeps bees. i like that and will not say it", atMillis = now - hour) }
        val config = configure { hosted(it) }

        for (prompt in listOf(chatPrompt(config), chatPrompt(config, inOwnTime = true))) {
            assertFalse(prompt.contains(PersonaThoughtLines.HEADING))
            assertFalse(prompt.contains("bees"))
            assertTrue(prompt.contains("is left out this time, and so are your own thoughts, which can be about him."))
            assertTrue(prompt.contains("Those notes are not gone, and neither are your thoughts: they are still on the phone"))
        }
        assertTrue(chatPrompt(config).contains("you have them again when you write on a private route."))
        assertTrue(chatPrompt(config, inOwnTime = true).contains("What you write now goes through a hosted service that can read what it is sent"))
        assertTrue(chatPrompt(config, inOwnTime = true).contains("you have them again when you are awake on a private route."))
        // She is told that the host reads a thought as she writes it.
        assertTrue(chatPrompt(config).contains("The hosted service this reply goes through reads what you write as you write it, a thought included."))
        // A thought she marks there is still kept for her on the phone.
        val heard = runBlocking { engine.withoutThoughts("fine\n<< not saying what i think of that") }
        assertEquals("fine", heard.text)
        assertEquals(2, kept().size)

        // With private mode off the same host is sent her thoughts with her notes, and she is told that too.
        val open = configure { hosted(it).copy(privateMode = false) }
        val sent = chatPrompt(open)
        assertTrue(sent.contains(PersonaThoughtLines.HEADING))
        assertTrue(sent.contains("the notes below go to it with the rest, and so do your own thoughts."))
    }

    @Test
    fun `her notebook pass is asked without her thoughts`() {
        runBlocking { thoughts.keep("he keeps bees. i like that and will not say it", atMillis = now - hour) }
        val rows = listOf(
            he("the second hive is up", 1_000), she("finally", 1_010),
            he("i still say melon soda is too sweet", 2_000), she("it is mine and i do not share", 2_010),
            he("fine", 3_000), she("mm", 3_010)
        )

        answer("NONE")
        assertTrue(runBlocking { engine.reflect(rows) })
        val notebookPass = server.takeRequest().body?.utf8().orEmpty()

        for (request in listOf(notebookPass)) {
            assertTrue(request.contains("You are Yume. Sam built you."))
            assertFalse(request.contains("YOUR OWN THOUGHTS"))
            assertFalse(request.contains("bees"))
            assertFalse(request.contains("YOUR OWN TIME"))
        }
    }

    @Test
    fun `a line she keeps to herself is taken out of a reply and kept, and only that`() {
        val heard = runBlocking { engine.withoutThoughts("on it\n<< he never says please\n>> flashlight on") }

        assertEquals("on it\n>> flashlight on", heard.text)
        assertTrue(heard.keptThoughts)
        assertEquals(listOf("he never says please"), kept().map { it.text })

        // A reply without one is handed back as it is, and nothing is written.
        val plain = runBlocking { engine.withoutThoughts("3 < 4. obviously") }
        assertEquals("3 < 4. obviously", plain.text)
        assertFalse(plain.keptThoughts)
        assertEquals(1, kept().size)
        // Only thoughts: nothing is left to say, and the caller is told that this was her choice.
        val only = runBlocking { engine.withoutThoughts("<< not answering that") }
        assertEquals("", only.text.trim())
        assertTrue(only.keptThoughts)
    }

    // ── When her own time starts, and the alarm ──────────────────────────────────────

    @Test
    fun `switched on, her first moment comes twenty minutes later, once he has talked to her`() {
        // Seen switched on in a chat he has not written in: nothing is set until her first reply.
        runBlocking { engine.armOwnTime(nowMillis = now) { false } }
        assertEquals(Wake.Unset, state().wake)
        assertTrue(state().on)
        assertNull(alarms.last())

        runBlocking { engine.ownTimeAfterReply(nowMillis = now + minute) }
        assertEquals(Wake.At(now + 21 * minute), state().wake)
        assertEquals(Why.FIRST, state().why)
        assertEquals(now + 21 * minute, alarms.last())
        // From here the time is hers: another reply does not move it, and setting the alarm again only repeats it.
        runBlocking { engine.ownTimeAfterReply(nowMillis = now + 5 * minute) }
        runBlocking { engine.armOwnTime(nowMillis = now + 6 * minute) { true } }
        assertEquals(Wake.At(now + 21 * minute), state().wake)
        assertEquals(now + 21 * minute, alarms.last())

        // Switched off: the alarm is taken off. Switched on again in a chat he has written in: twenty minutes.
        configure { ownNetwork(it).copy(personaCheckInsEnabled = false) }
        runBlocking { engine.armOwnTime(nowMillis = now + hour) { true } }
        assertNull(alarms.last())
        assertFalse(state().on)
        configure { ownNetwork(it) }
        runBlocking { engine.armOwnTime(nowMillis = now + 2 * hour) { true } }
        assertEquals(Wake.At(now + 2 * hour + 20 * minute), state().wake)
        assertEquals(now + 2 * hour + 20 * minute, alarms.last())
    }

    @Test
    fun `a time from before her own time was switched off is not rung for when it is switched on again`() {
        // She had named a time. He switches her own time off: the alarm goes, and the time stays stored.
        due(State(on = true, wake = Wake.At(now - hour), why = Why.ASKED, lastGapMillis = 3 * hour))
        configure { ownNetwork(it).copy(personaCheckInsEnabled = false) }
        runBlocking { engine.armOwnTime(nowMillis = now - 30 * minute) { true } }
        assertFalse(state().on)
        assertEquals(Wake.At(now - hour), state().wake)
        assertNull(alarms.last())

        // He switches it on again. The work Settings starts has the moment first and sets the alarm after it,
        // so the moment is what meets the old time: nothing is asked, and nothing is put off either.
        configure { ownNetwork(it) }
        assertNull(moment())
        runBlocking { engine.putOffOwnTime(nowMillis = now) }
        assertEquals(0, server.requestCount)
        assertEquals(Wake.At(now - hour), state().wake)
        // Until the switch is seen her prompt for a reply does not speak of the old time.
        assertTrue(chatPrompt().contains("None is set yet: the first comes 20 min from now."))

        // Setting the alarm is what sees the switch: her first moment comes twenty minutes later.
        runBlocking { engine.armOwnTime(nowMillis = now) { true } }
        val first = state()
        assertTrue(first.on)
        assertEquals(Wake.At(now + 20 * minute), first.wake)
        assertEquals(Why.FIRST, first.why)
        assertEquals(now + 20 * minute, alarms.last())
        // The gap she chose before is still hers.
        assertEquals(3 * hour, first.lastGapMillis)

        // That moment is had at its time, and she is told why she was woken: not that she asked for it.
        assertNull(moment(at = now + 5 * minute))
        answer("back again")
        assertNotNull(moment(at = now + 20 * minute))
        assertEquals(1, server.requestCount)
        val block = sentMessages()[0].second.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block.contains("the app woke you because your own time was switched on: this is the first moment since then."))
        assertFalse(block.contains("this is when you asked to be woken"))
        // The same holds when it was the day's count that was set to none and back.
        configure { ownNetwork(it).copy(personaOwnTimeMaxPerDay = 0) }
        runBlocking { engine.armOwnTime(nowMillis = now + hour) { true } }
        assertFalse(state().on)
        configure { ownNetwork(it).copy(personaOwnTimeMaxPerDay = 24) }
        assertNull(moment(at = now + 9 * hour))
        runBlocking { engine.armOwnTime(nowMillis = now + 9 * hour) { true } }
        assertEquals(Wake.At(now + 9 * hour + 20 * minute), state().wake)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `switched off while she writes, the end of her moment does not switch her own time on again`() {
        due()
        answer("still here\nsay: you up?\nnext: 1h")

        val moment = runBlocking {
            engine.ownMoment(
                relevantContext = {
                    // He switches her own time off while her request is being put together, and the service sees it.
                    settings.updateConfig { it.copy(personaCheckInsEnabled = false) }
                    engine.armOwnTime(nowMillis = now) { true }
                    ""
                },
                recentMessages = talk, nowMillis = now, zone = utc
            )
        }

        // What she wrote is hers and is put where it belongs.
        assertEquals("you up?", moment!!.said)
        assertEquals(listOf(Thought(now, "still here")), kept())
        // Her own time stays off as it was seen, and nothing is rung for.
        assertFalse(state().on)
        assertNull(alarms.last())

        // Switched on again: not the time she named before, but twenty minutes from the switch.
        configure { ownNetwork(it) }
        assertNull(moment(at = now + 2 * hour))
        runBlocking { engine.armOwnTime(nowMillis = now + 2 * hour) { true } }
        assertEquals(Wake.At(now + 2 * hour + 20 * minute), state().wake)
        assertEquals(Why.FIRST, state().why)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `when he writes means no moment until he does, and after her reply the gap she last chose applies`() {
        due()
        answer("leave me be\nnext: 2h")
        moment()
        answer("next: when he writes")
        moment(at = now + 2 * hour)

        assertEquals(Wake.WhenHeWrites, state().wake)
        // Nothing wakes the phone for her now.
        assertNull(alarms.last())
        assertNull(moment(at = now + 9 * hour))
        runBlocking { engine.armOwnTime(nowMillis = now + 9 * hour) { true } }
        assertNull(alarms.last())
        assertEquals(2, server.requestCount)

        // He writes and she answers: from there the gap she last chose applies.
        runBlocking { engine.ownTimeAfterReply(nowMillis = now + 10 * hour) }
        val state = state()
        assertEquals(Wake.At(now + 12 * hour), state.wake)
        assertEquals(Why.AFTER_HE_WROTE, state.why)
        assertEquals(now + 12 * hour, alarms.last())
    }

    @Test
    fun `a moment that is due while he is in the middle of something is put off, not dropped and not counted`() {
        due()

        runBlocking { engine.putOffOwnTime(nowMillis = now) }

        assertEquals(Wake.At(now + 5 * minute), state().wake)
        assertTrue(state().moments.isEmpty())
        assertEquals(now + 5 * minute, alarms.last())
        // A time that is further off than that anyway is left alone.
        due(State(on = true, wake = Wake.At(now + hour)))
        runBlocking { engine.putOffOwnTime(nowMillis = now) }
        assertEquals(Wake.At(now + hour), state().wake)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `on a rein that asks first she is told that what she starts waits for his yes`() {
        configure { ownNetwork(it).copy(personaRein = PersonaRein.ASK) }
        due()
        answer(">> flashlight on")
        // The command comes back to be handed on, as on every other rein.
        assertEquals("flashlight on", moment()?.command)
        val ask = sentMessages()[0].second.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(ask.contains("  >> <a command>           something you do on the phone, as your own act. it is shown to him for a yes first"))
        assertFalse(ask.contains("is not carried out from here"))

        configure { ownNetwork(it).copy(personaRein = PersonaRein.EVERYTHING) }
        due()
        answer(".")
        moment()
        val free = sentMessages()[0].second
        assertTrue(free.substringAfter(PersonaOwnTime.HEADING).contains("it runs now, without asking, as you wrote it,"))
        // The lines about a reply's command are not in the prompt of a moment: its own block says what holds here.
        assertFalse(free.contains("put one plain command alone on the last line"))
    }

    // ── What her own time points her at ──────────────────────────────────────────────

    @Test
    fun `in a moment her open threads are named by key, and on a hosted route only what her page may show`() {
        runBlocking {
            memory.apply(
                listOf(
                    Note(Kind.THREAD, "mech-body", "a mechanical body that looks like me | open"),
                    Note(Kind.THREAD, "boots", "street story: 11,000 yen toward the boots | open"),
                    Note(Kind.THREAD, "old-tab", "street story: the tab is paid | closed")
                )
            )
        }
        fun threadsLine(system: String): List<String> =
            system.substringAfter(PersonaOwnTime.HEADING).lines()
                .single { it.startsWith("- your threads still going on, by key: ") }
                .removePrefix("- your threads still going on, by key: ").removeSuffix(".").split(", ")

        due()
        answer(".")
        moment()
        val private = sentMessages()[0].second
        val named = threadsLine(private)
        assertTrue(named.toString(), named.containsAll(listOf("mech-body", "boots")))
        assertFalse(named.contains("old-tab"))
        // Keys only: the words of a thread are on her page above, not in this line.
        assertFalse(private.substringAfter("about this moment:").contains("11,000 yen"))
        assertTrue(private.substringAfter("about this moment:").contains("- he last wrote 2 h ago."))

        // Where a host could read it, a thread that can be about him is not on her page, so its key is not named
        // either: the keys come from what that page showed. (When he last wrote is left out there as well:
        // the block's own test holds that.)
        val config = configure { hosted(it) }
        var shown: Set<String> = emptySet()
        val page = runBlocking {
            engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false, inOwnTime = true, nowMillis = now, shownNotes = { shown = it })
        }
        assertFalse(page.contains("a mechanical body that looks like me"))
        val namedThere = PersonaOwnTime.openThreads(runBlocking { memory.notes() }, shown)
        assertTrue(namedThere.toString(), namedThere.contains("boots"))
        assertFalse(namedThere.toString(), namedThere.contains("mech-body"))
    }

    @Test
    fun `an unlock after a long quiet brings her next moment forward, and asks nothing of the model`() {
        val waiting = State(on = true, wake = Wake.At(now + 50 * minute), why = Why.ASKED, lastAtMillis = now - hour, moments = listOf(now - hour))
        due(waiting)
        alarms.clear()

        runBlocking { engine.ownTimeOnUnlock(heLastWroteAt = now - 3 * hour, nowMillis = now) }

        assertEquals(Wake.At(now + 3 * minute), state().wake)
        assertEquals(Why.UNLOCKED, state().why)
        assertEquals(listOf<Long?>(now + 3 * minute), alarms.toList())
        assertEquals(0, server.requestCount)
        // Nothing else about her own time changed: the moment has not happened, and nothing counts.
        assertEquals(
            waiting.copy(wake = Wake.At(now + 3 * minute), why = Why.UNLOCKED, broughtFromAt = now + 50 * minute, broughtFromWhy = Why.ASKED),
            state()
        )

        // The moment it brought forward says why, on a private route.
        answer(".")
        assertNotNull(moment(at = now + 3 * minute))
        assertTrue(
            sentMessages()[0].second.substringAfter(PersonaOwnTime.HEADING).contains(
                "the app woke you sooner than the time you named: he unlocked his phone after 2 h or more without writing to you."
            )
        )

        // He wrote lately: the stored time stays, and no alarm is set.
        due(waiting)
        alarms.clear()
        runBlocking { engine.ownTimeOnUnlock(heLastWroteAt = now - hour, nowMillis = now) }
        assertEquals(waiting, state())
        assertTrue(alarms.isEmpty())

        // With her own time switched off nothing is touched.
        configure { ownNetwork(it).copy(personaCheckInsEnabled = false) }
        due(waiting)
        runBlocking { engine.ownTimeOnUnlock(heLastWroteAt = null, nowMillis = now) }
        assertEquals(waiting, state())
        assertTrue(alarms.isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a message of his after an unlock puts back the time it replaced, and the moment for his silence does not come`() {
        val waiting = State(on = true, wake = Wake.At(now + 50 * minute), why = Why.ASKED, lastAtMillis = now - hour, moments = listOf(now - hour))
        due(waiting)
        runBlocking { engine.ownTimeOnUnlock(heLastWroteAt = now - 3 * hour, nowMillis = now) }
        assertEquals(Wake.At(now + 3 * minute), state().wake)
        alarms.clear()

        // He writes a minute after the unlock, and she answers.
        runBlocking { engine.ownTimeAfterReply(nowMillis = now + minute) }

        assertEquals(waiting, state())
        assertEquals(listOf<Long?>(now + 50 * minute), alarms.toList())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `an unlock says the time was named only when she named it, and leaves the moment of her waking alone`() {
        // The time the app set for it, not one she named.
        due(State(on = true, wake = Wake.At(now + 50 * minute), why = Why.DEFAULT, lastAtMillis = now - hour, moments = listOf(now - hour)))
        runBlocking { engine.ownTimeOnUnlock(heLastWroteAt = now - 3 * hour, nowMillis = now) }
        assertEquals(Why.UNLOCKED, state().why)
        answer(".")
        assertNotNull(moment(at = now + 3 * minute))
        val block = sentMessages()[0].second.substringAfter(PersonaOwnTime.HEADING)
        assertTrue(block, block.contains("the app woke you sooner than the time set for it: he unlocked his phone"))
        assertFalse(block, block.contains("the time you named"))

        // His message woke her from a sleep: that moment tells her what her sleep pass came to, and stays where it is.
        for (why in listOf(Why.WOKEN, Why.WOKE)) {
            val woken = State(on = true, wake = Wake.At(now + 50 * minute), why = why, lastAtMillis = now - hour, moments = listOf(now - hour))
            due(woken)
            alarms.clear()
            runBlocking { engine.ownTimeOnUnlock(heLastWroteAt = now - 3 * hour, nowMillis = now) }
            assertEquals(woken, state())
            assertTrue(alarms.isEmpty())
        }
    }
}
