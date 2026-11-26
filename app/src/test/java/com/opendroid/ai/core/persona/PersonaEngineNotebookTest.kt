package com.opendroid.ai.core.persona

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.actions.ActionDispatcher
import com.opendroid.ai.core.agent.DeviceStateProvider
import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.OnDeviceLatencyTracker
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.providers.CustomOpenAIProvider
import com.opendroid.ai.core.memory.EpisodicMemory
import com.opendroid.ai.core.memory.MemoryExtractor
import com.opendroid.ai.core.memory.MemoryManager
import com.opendroid.ai.core.memory.NotificationIntelligence
import com.opendroid.ai.core.memory.ProceduralMemory
import com.opendroid.ai.core.memory.SemanticMemory
import com.opendroid.ai.core.memory.WorkingMemory
import com.opendroid.ai.core.memory.graph.PersonalGrowthEngine
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProfileStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.core.security.SensitiveMemoryStore
import com.opendroid.ai.core.security.UserProfile
import com.opendroid.ai.core.security.UserProfileStore
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.entities.NotificationEntity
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
import java.net.InetAddress
import java.nio.file.Files
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttpClient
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
 * The engine with its real parts, a model on the owner's own machine standing in for
 * hers. What is checked here is what the pieces do together: her notebook pass is asked
 * as her, is due from the stored chats, reads what she has not read yet wherever it was
 * said, and is tried again after a failure; her prompt
 * carries her own block about him and none of the stock assistant's; and the screens
 * are told again when a card appears.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEngineNotebookTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val custom = "Custom OpenAI Compatible"
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }

    private lateinit var database: OpenDroidDatabase
    private lateinit var memoryRepository: MemoryRepository
    private lateinit var manager: MemoryManager
    private lateinit var conversations: ConversationRepository
    private lateinit var memory: PersonaMemory
    private lateinit var settings: SettingsRepository
    private var profile: UserProfile? = UserProfile(name = "Sam", dateOfBirth = "03/14/1990")

    @Before
    fun setUp() {
        java.io.File(context.filesDir, "persona").deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryRepository = MemoryRepository(
            memoryDao = database.memoryDao(),
            taskHistoryDao = database.taskHistoryDao(),
            macroDao = database.macroDao()
        )
        conversations = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        val extractor = MemoryExtractor(memoryRepository)
        val workingMemory = WorkingMemory(context, DeviceStateProvider(context))
        val notificationIntelligence = NotificationIntelligence(database.notificationDao(), memoryRepository)
        manager = MemoryManager(
            workingMemory = workingMemory,
            episodicMemory = EpisodicMemory(conversations),
            semanticMemory = SemanticMemory(memoryRepository, extractor),
            proceduralMemory = ProceduralMemory(memoryRepository),
            personalGrowthEngine = PersonalGrowthEngine(
                memoryRepository = memoryRepository,
                sensitiveMemoryStore = NoSensitiveMemory,
                workingMemory = workingMemory,
                notificationIntelligence = notificationIntelligence
            ),
            memoryExtractor = extractor,
            conversationRepository = conversations,
            memoryRepository = memoryRepository,
            notificationIntelligence = notificationIntelligence,
            userProfileStore = profileStore,
            context = context
        )
        memory = PersonaMemory(memoryRepository)
        settings = SettingsRepository(
            dataStore = PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                produceFile = {
                    Files.createTempDirectory("opendroid-persona-engine-test").resolve("settings.preferences_pb").toFile()
                }
            ),
            providerCredentialStore = KeyForCustom,
            runStartupMigration = false
        )
        // A model on his own machine: a private route, so nothing is held back from her.
        configure {
            it.copy(
                activeProvider = custom,
                selectedModels = mapOf(custom to "her-model"),
                customEndpoints = mapOf(custom to server.url("/v1").toString()),
                // Her card alone: the pages of her other files are not part of these tests.
                personaLibraryChars = 0
            )
        }
    }

    @After
    fun tearDown() {
        server.close()
        database.close()
    }

    private fun configure(change: (LLMConfig) -> LLMConfig) = runBlocking { settings.updateConfig(change) }

    private fun config(): LLMConfig = runBlocking { settings.llmConfig.first() }

    private fun engine(
        builtInCard: String = "You are Yume. {{owner}} built you.\n",
        client: OkHttpClient = AppModule.provideOkHttpClient(),
        files: Map<String, String> = emptyMap()
    ): PersonaEngine {
        val store = PersonaStore(context) { path -> if (path.endsWith("card.md")) builtInCard else files[path].orEmpty() }
        return PersonaEngine(
            store = store,
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = factory(client),
            userProfileStore = profileStore,
            pictures = PersonaPictures(context),
            memoryManager = manager,
            thoughts = testThoughts(java.io.File(context.filesDir, "persona"))
        ).also { stores[it] = store }
    }

    private val stores = HashMap<PersonaEngine, PersonaStore>()

    private fun factory(client: OkHttpClient) = LLMProviderFactory(
        claudeProvider = unused("Claude"),
        openAIProvider = unused("OpenAI"),
        geminiProvider = unused("Gemini"),
        mistralProvider = unused("Mistral"),
        groqProvider = unused("Groq"),
        ollamaProvider = unused("Ollama"),
        openRouterProvider = unused("OpenRouter"),
        togetherAIProvider = unused("Together"),
        cohereProvider = unused("Cohere"),
        deepSeekProvider = unused("DeepSeek"),
        copilotProvider = unused("Copilot"),
        opencodeGoProvider = unused("Opencode-Go"),
        customOpenAIProvider = Provider { CustomOpenAIProvider(client, settings) },
        gemmaProvider = unused("Gemma"),
        liteRTLMProvider = unused("LiteRT-LM"),
        hybridOnDeviceProvider = unused("Hybrid"),
        settingsRepository = settings,
        onDeviceLatencyTracker = OnDeviceLatencyTracker(settings),
        actionDispatcher = dagger.Lazy<ActionDispatcher> { throw AssertionError("unused") },
        intentClassifier = dagger.Lazy<IntentClassifier> { throw AssertionError("unused") },
        deviceStateProvider = DeviceStateProvider(context)
    )

    private fun <T> unused(name: String): Provider<T> = Provider { throw AssertionError("$name is not used in this test") }

    private fun answer(text: String, from: MockWebServer = server) {
        val content = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
        from.enqueue(
            MockResponse.Builder()
                .code(200)
                .setHeader("Content-Type", "application/json")
                .body("""{"choices": [{"message": {"content": "$content"}}], "usage": {"total_tokens": 7}}""")
                .build()
        )
    }

    private fun failure() {
        server.enqueue(MockResponse.Builder().code(500).setHeader("Content-Type", "application/json").body("{}").build())
    }

    private var nextId = 0
    private fun his(text: String, at: Long, badge: String? = null) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, timestamp = at, modelBadge = badge)
    private fun hers(text: String, at: Long, badge: String = PersonaPrompts.BADGE) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = badge)
    private fun app(text: String, at: Long, badge: String = "System") =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = badge)

    /** Three exchanges: enough of her replies for a pass to be due. */
    private val talk = listOf(
        his("the second hive is up", 1_000), hers("finally", 1_010),
        his("i still say melon soda is too sweet", 2_000), hers("it is mine and i do not share", 2_010),
        his("fine", 3_000), hers("mm", 3_010)
    )

    private fun lastPass(): Long = runBlocking { memory.lastReflectionAt() }

    /** Writes [rows] into the chat [chat], as the app stores them. */
    private fun store(rows: List<ChatMessage>, chat: String = "chat-1") = runBlocking {
        rows.forEach { conversations.insertMessage(chat, it) }
    }

    /** What stands in front of the first line that was said on the day of [at]. */
    private fun saidOn(at: Long): String = PersonaNotebookTalk.dayLabel(PersonaNotebookTalk.day(at))

    /**
     * One reply of hers has been stored, and everything that follows from it is over
     * when this returns: the look at the stored rows, and the pass if one was due. So
     * "no request was made" afterwards means none will be.
     */
    private fun PersonaEngine.afterReply(rows: List<ChatMessage> = emptyList(), chat: String = "chat-1") {
        store(rows, chat)
        val work = onReply()
        assertNotNull("an earlier pass was still running", work)
        runBlocking { work!!.join() }
    }

    private fun asked(): String = server.takeRequest().body?.utf8().orEmpty()

    // ── The notebook pass ────────────────────────────────────────────────────────────

    @Test
    fun `a pass that is due is asked as her, and what she writes is in her notebook afterwards`() {
        val engine = engine()
        val day = 24 * 60 * 60_000L
        engine.clock = { 20 * day }
        answer("me | soda | melon soda is mine and i do not share\nuser | hives | he has a second hive up now\nchatter that is no note")

        engine.afterReply(talk)

        val asked = asked()
        // Her card, with his name in it, stands in front of the notebook's own text.
        assertTrue(asked, asked.contains("You are Yume. Sam built you.\\n\\nYou are Yume Kisaragi. This is your own notebook."))
        // She is told what day it is, and on which day the talk was said: it is read weeks later here.
        assertTrue(asked, asked.contains("TODAY: ${PersonaNotebookTalk.day(20 * day)} (on his clock)"))
        assertTrue(asked, asked.contains("he: ${saidOn(1_000)}the second hive is up"))
        assertTrue(asked, asked.contains("i: finally"))
        assertEquals(1, Regex(Regex.escape("(said on ")).findAll(asked).count())
        assertEquals(
            setOf(
                Note(Kind.ME, "soda", "melon soda is mine and i do not share"),
                Note(Kind.USER, "hives", "he has a second hive up now")
            ),
            runBlocking { memory.notes() }.toSet()
        )
        // The time that is kept is that of the newest row the pass read.
        assertEquals(3_010L, lastPass())
    }

    @Test
    fun `no pass is made until three of her replies are newer than the last one`() {
        val engine = engine()

        engine.afterReply(talk.take(4))
        assertEquals(0, server.requestCount)
        assertEquals(0L, lastPass())

        // The same three replies after a pass that read them: nothing is due.
        runBlocking { memory.recordReflection(3_010) }
        engine.afterReply(talk)
        assertEquals(0, server.requestCount)
        assertEquals(3_010L, lastPass())
    }

    @Test
    fun `her lines about results do not make a pass due`() {
        val engine = engine()
        // Two commands of his, each with the app's row and her line about it, then one remark.
        val rows = listOf(
            his("flashlight on", 1_000), app("Flashlight on.", 1_010), hers("light's on", 1_020),
            his("set an alarm for seven", 2_000), app("Alarm set for 7:00.", 2_010), hers("seven it is", 2_020),
            his("i still say melon soda is too sweet", 3_000), hers("it is mine and i do not share", 3_010)
        )

        engine.afterReply(rows)

        assertEquals(0, server.requestCount)
        assertEquals(0L, lastPass())
    }

    @Test
    fun `a pass that fails writes no time, so her next reply tries again`() {
        val engine = engine()
        failure()

        engine.afterReply(talk)
        assertEquals(1, server.requestCount)
        assertEquals(0L, lastPass())
        assertTrue(runBlocking { memory.notes() }.isEmpty())

        answer("NONE")
        engine.afterReply()
        assertEquals(2, server.requestCount)
        // She kept nothing, and the pass still counts as made.
        assertEquals(3_010L, lastPass())
        assertTrue(runBlocking { memory.notes() }.isEmpty())
    }

    @Test
    fun `a reply that comes while a pass is being written starts no second one`() {
        val engine = engine()
        store(talk)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .setHeader("Content-Type", "application/json")
                .body("""{"choices": [{"message": {"content": "NONE"}}], "usage": {"total_tokens": 7}}""")
                .headersDelay(1, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        )

        val first = engine.onReply()
        assertNotNull(first)
        // The request is with her model: the pass is being written.
        assertNotNull(server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS))
        // The first is still at work: this one starts nothing and says so.
        assertNull(engine.onReply())
        runBlocking { first!!.join() }

        assertEquals(1, server.requestCount)
        assertEquals(3_010L, lastPass())
    }

    @Test
    fun `a thread she closes in a pass is still in her notebook, and in her next prompt as over`() {
        runBlocking { memory.apply(listOf(Note(Kind.THREAD, "hive", "the second hive is not built | open"))) }
        val engine = engine()
        answer("thread | hive | the second hive is up and the bees moved in | closed")

        engine.afterReply(talk)

        assertEquals(listOf("the second hive is up and the bees moved in | closed"), runBlocking { memory.notes() }.map { it.text })
        val prompt = runBlocking { engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false) }
        assertTrue(prompt.contains("Over, and you remember how it went:\n- the second hive is up and the bees moved in | closed"))
        assertFalse(prompt.contains("Still going on:"))
    }

    /** A notebook that is longer than its page: one old note about his work, and 120 newer views. */
    private fun longNotebook() = runBlocking {
        memory.apply(listOf(Note(Kind.USER, "work", "he does night shifts at the bakery and sleeps at 3am because of it")))
        memory.apply((1..120).map { Note(Kind.OPINION, "view-$it", "view number $it ".padEnd(110, 'x')) })
    }

    @Test
    fun `a pass does not write over an old note its page had no room for`() {
        longNotebook()
        val engine = engine()
        // The notes without a place take turns on the page. This is a turn of others than the old one.
        engine.clock = { PersonaNotes.TURN_MILLIS }
        // The obvious slug for what he just said, and a note that was on the page.
        answer("user | work | he was up late working again\nopinion | view-120 | the newest view, put another way")

        engine.afterReply(talk)

        val asked = asked()
        assertFalse(asked, asked.contains("night shifts"))
        assertTrue(asked, asked.contains("more notes of yours are not on this page: it has no room for all of them."))
        val notes = runBlocking { memory.notes() }.associateBy { it.key }
        // What she knew is still there, and what she wrote without sight of it stands beside it.
        assertEquals("he does night shifts at the bakery and sleeps at 3am because of it", notes.getValue("work").text)
        assertEquals("he was up late working again", notes.getValue("work-unseen").text)
        // A note she was shown is replaced, as it always is.
        assertEquals("the newest view, put another way", notes.getValue("view-120").text)
        assertEquals(122, notes.size)
    }

    @Test
    fun `an old note is on the page when its turn comes or the talk touches it, and is then brought up to date`() {
        longNotebook()
        val engine = engine()
        // The turn of the oldest notes: the pass is shown what she knows about his work.
        engine.clock = { 0L }
        answer("NONE")
        engine.afterReply(talk)
        assertTrue(asked().contains("user | work | he does night shifts at the bakery"))

        // Another turn. Her chat prompt does not show the note, until his message touches it.
        engine.clock = { PersonaNotes.TURN_MILLIS }
        val other = runBlocking { engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false) }
        assertFalse(other.contains("night shifts"))
        assertTrue(other.contains("more notes of yours are not on this page: it has no room for all of them."))
        val cues = engine.libraryCues(listOf(his("is the bakery still hiring", 3_500)))
        val prompt = runBlocking { engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false, cues = cues) }
        assertTrue(prompt.contains("- he does night shifts at the bakery and sleeps at 3am because of it"))

        // The pass goes the same way: he speaks of the bakery, so the note is on its page
        // and what she writes under its key replaces it instead of standing beside it.
        answer("user | work | he gave up the night shifts")
        engine.afterReply(
            listOf(
                his("the bakery called", 4_000), hers("and", 4_010),
                his("they want me back on nights", 5_000), hers("of course they do", 5_010),
                his("i said no", 6_000), hers("good", 6_010)
            )
        )
        assertTrue(asked().contains("user | work | he does night shifts at the bakery"))
        val notes = runBlocking { memory.notes() }
        assertEquals("he gave up the night shifts", notes.single { it.key == "work" }.text)
        assertEquals(121, notes.size)
    }

    // ── What the pass reads ──────────────────────────────────────────────────────────

    /** One phone command of his as the chat keeps it: his row, the announcement, the exact result and her line about it. */
    private fun command(number: Int, at: Long) = listOf(
        his("flashlight on $number", at, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
        app("flashlight. ok", at + 1, badge = "alias"),
        app("Flashlight on, the exact result $number.", at + 2),
        hers("light number $number is on", at + 3, badge = PersonaPrompts.RESULT_BADGE)
    )

    @Test
    fun `a chat that is mostly phone commands still comes to a pass, and the pass reads what he said between them`() {
        val engine = engine()
        val rows = listOf(his("my sister mika gets married in june", 1_000), hers("you in a suit", 1_010)) +
            (1..8).flatMap { command(it, 2_000L + it * 10) } +
            listOf(his("i am best man", 3_000), hers("tragic", 3_010)) +
            (9..16).flatMap { command(it, 4_000L + it * 10) } +
            listOf(his("do not start", 5_000), hers("i already did", 5_010))
        // Far more rows than her chat prompt is given, and the three replies are spread over all of them.
        assertTrue(rows.size > 48)
        answer("NONE")

        engine.afterReply(rows)

        val asked = asked()
        for (said in listOf("my sister mika gets married in june", "i: you in a suit", " / i am best man", "i: i already did")) {
            assertTrue(said, asked.contains(said))
        }
        // His commands are in it as commands. What the phone answered and what she said about it are not.
        assertTrue(asked.contains(PersonaPrompts.HANDLED_COMMAND_LABEL + "flashlight on 16"))
        assertFalse(asked.contains("the exact result"))
        assertFalse(asked.contains("light number"))
        assertEquals(5_010L, lastPass())
    }

    @Test
    fun `a long talk is read page by page, oldest first, and the time kept is that of the last row a pass was given`() {
        val engine = engine()
        fun exchange(number: Int) = listOf(
            his("story $number begins. " + "and then the bees swarmed again ".repeat(80), number * 1_000L),
            hers("heard story $number", number * 1_000L + 10)
        )
        // Each of his messages is some 2,500 characters: three exchanges fill a page.
        assertTrue(exchange(1).first().text.length in 2_400..2_700)
        assertEquals(8_000, PersonaNotebookTalk.TALK_BUDGET_CHARS)
        answer("NONE")

        engine.afterReply((1..5).flatMap(::exchange))

        val first = asked()
        for (number in 1..3) assertTrue("story $number", first.contains("story $number begins."))
        for (number in 4..5) assertFalse("story $number", first.contains("story $number begins."))
        // Not the newest row there is, which no pass has read yet.
        assertEquals(3_010L, lastPass())

        // Two replies are unread: not enough for a pass. With the next one it is due, and it starts where the last one stopped.
        engine.afterReply()
        assertEquals(1, server.requestCount)
        answer("NONE")
        engine.afterReply(exchange(6))
        val second = asked()
        for (number in 4..6) assertTrue("story $number", second.contains("story $number begins."))
        assertEquals(6_010L, lastPass())
        // What she read before is there in short, apart from the talk, so that the rest makes sense.
        val earlier = second.substringAfter("EARLIER (you have read this before").substringBefore("THE RECENT TALK:")
        assertTrue(earlier, earlier.contains("i: heard story 3"))
        assertTrue(earlier, earlier.contains("story 3 begins."))
        assertTrue(earlier, earlier.contains(PersonaPrompts.CUT_MARK))
        assertFalse(second.substringAfter("THE RECENT TALK:").contains("story 3 begins."))
    }

    @Test
    fun `a pass that broke off at the model's length limit does not store its last, half-written line as a note`() {
        val engine = engine()
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .setHeader("Content-Type", "application/json")
                .body(
                    """{"choices": [{"message": {"content": "me | soda | melon soda is mine\nuser | hives | he has a second hi"}, """ +
                        """"finish_reason": "length"}], "usage": {"total_tokens": 7}}"""
                )
                .build()
        )

        engine.afterReply(talk)

        assertEquals(listOf("soda"), runBlocking { memory.notes() }.map { it.key })
        // She is told with her next pass, like any line that was not taken.
        assertEquals(listOf("user | hives | he has a second hi"), runBlocking { memory.notTaken() })
        assertEquals(3_010L, lastPass())
    }

    @Test
    fun `one message that is longer than a row may be is cut with a mark, and the pass still moves on`() {
        val engine = engine()
        val long = "the whole story of the swarm. " + "it went on ".repeat(400) + "and that was the end of it"
        answer("NONE")

        engine.afterReply(listOf(his(long, 1_000), hers("long story", 1_010)) + talk.map { it.copy(timestamp = it.timestamp + 10_000) })

        val asked = asked()
        assertTrue(asked.contains("the whole story of the swarm."))
        assertFalse(asked.contains("and that was the end of it"))
        assertTrue(asked.contains("it went on" + PersonaPrompts.CUT_MARK))
        assertEquals(13_010L, lastPass())
    }

    @Test
    fun `what he said in a chat he left counts, and is read by the pass that comes due in the next chat`() {
        val engine = engine()
        // One or two exchanges in a chat never came to a pass, however many such chats there were.
        engine.afterReply(talk.take(4), chat = "chat-1")
        assertEquals(0, server.requestCount)
        answer("user | hives | he has a second hive up now")

        engine.afterReply(listOf(his("new chat. i keep bees by the way", 9_000), hers("i know", 9_010)), chat = "chat-2")

        val asked = asked()
        assertTrue(asked, asked.contains("he: ${saidOn(1_000)}the second hive is up"))
        assertTrue(asked, asked.contains("he: ${PersonaNotebookTalk.NEW_CHAT_LABEL}new chat. i keep bees by the way"))
        assertEquals(9_010L, lastPass())
        assertEquals(listOf("hives"), runBlocking { memory.notes() }.map { it.key })
    }

    @Test
    fun `a chat that is cleared before a pass read it leaves what she has not read, and the next pass reads it`() {
        val engine = engine()
        val notification = "Here are your recent notifications: Riya: the hive inspector comes on friday"
        engine.afterReply(
            listOf(his("i keep bees by the way", 1_000), hers("of course you do", 1_010)) +
                listOf(his("read my notifications", 1_500, badge = PersonaPrompts.OWNER_COMMAND_BADGE), app(notification, 1_510)) +
                listOf(his("nine hives now", 2_000), hers("show off", 2_010)),
            chat = "chat-1"
        )
        assertEquals(0, server.requestCount)

        runBlocking { conversations.clearSession("chat-1") }

        // The chat is gone, as he asked. What the two of them said is kept for her; the app's words are not.
        assertTrue(runBlocking { conversations.getLastMessages("chat-1", 50) }.isEmpty())
        val kept = runBlocking { memory.leftBehind(0) }
        assertEquals(6, kept.size)
        assertEquals("i keep bees by the way", kept.first().message.text)
        assertFalse(kept.joinToString { it.message.text }.contains("inspector"))
        assertEquals(PersonaNotebookTalk.APP_ROW_STUB, kept[3].message.text)

        answer("user | bees | he keeps bees, nine hives")
        engine.afterReply(listOf(his("anyway", 3_000), hers("anyway", 3_010)), chat = "chat-2")

        val asked = asked()
        assertTrue(asked, asked.contains("i keep bees by the way"))
        assertTrue(asked, asked.contains("read my notifications / nine hives now"))
        assertTrue(asked, asked.contains("he: ${PersonaNotebookTalk.NEW_CHAT_LABEL}anyway"))
        assertFalse(asked, asked.contains("inspector"))
        assertEquals(listOf("he keeps bees, nine hives"), runBlocking { memory.notes() }.map { it.text })
        assertEquals(3_010L, lastPass())
        // Read, so they are let go of.
        assertTrue(runBlocking { memory.leftBehind(0) }.isEmpty())
    }

    @Test
    fun `a deleted chat and a wipe of all chats leave her unread rows too, and rows a pass has read are not kept again`() {
        // The engine is what keeps them: it listens for chats that are deleted from the moment it exists.
        engine()
        store(talk.take(2), chat = "chat-1")
        store(talk.drop(2).take(2), chat = "chat-2")
        runBlocking { conversations.deleteSession("chat-1") }
        assertEquals(listOf("the second hive is up", "finally"), runBlocking { memory.leftBehind(0) }.map { it.message.text })

        runBlocking { conversations.clearAllSessions() }
        assertEquals(4, runBlocking { memory.leftBehind(0) }.size)

        // A pass has read everything up to here: a chat cleared afterwards holds nothing she has not read.
        runBlocking {
            memory.dropLeftBehind(2_010)
            memory.recordReflection(2_010)
        }
        store(talk.take(4), chat = "chat-3")
        runBlocking { conversations.clearSession("chat-3") }
        assertTrue(runBlocking { memory.leftBehind(0) }.isEmpty())

        // A chat that holds only the app's rows leaves nothing either.
        store(listOf(app("Battery is at 80%.", 8_000)), chat = "chat-4")
        runBlocking { conversations.clearSession("chat-4") }
        assertTrue(runBlocking { memory.leftBehind(0) }.isEmpty())
    }

    @Test
    fun `with her switched off nothing of a cleared chat is kept`() {
        engine()
        configure { it.copy(personaEnabled = false) }
        store(talk, chat = "chat-1")

        runBlocking { conversations.clearSession("chat-1") }

        assertTrue(runBlocking { memory.leftBehind(0) }.isEmpty())
    }

    @Test
    fun `a line of a pass that the notebook could not take is told to her in the next pass, once`() {
        val engine = engine()
        answer("mood | x1 | something i felt\nme | soda | melon soda is mine")
        engine.afterReply(talk)
        asked()
        assertEquals(listOf("mood | x1 | something i felt"), runBlocking { memory.notTaken() })
        assertEquals(listOf("soda"), runBlocking { memory.notes() }.map { it.key })

        answer("NONE")
        engine.afterReply(talk.map { it.copy(id = it.id + "-again", timestamp = it.timestamp + 10_000) })
        val second = asked()
        assertTrue(second, second.contains("(Before this pass you wrote a line the notebook could not take, so nothing of it is in it: mood | x1 | something i felt."))
        assertTrue(runBlocking { memory.notTaken() }.isEmpty())

        answer("NONE")
        engine.afterReply(talk.map { it.copy(id = it.id + "-third", timestamp = it.timestamp + 20_000) })
        assertFalse(asked().contains("could not take"))
    }

    @Test
    fun `what he said behind a message he edits and sends again is still read by the next pass`() {
        val engine = engine()
        val rows = listOf(
            his("i keep bees by the wya", 1_000), hers("of course you do", 1_010),
            his("nine hives now", 2_000), hers("show off", 2_010),
            his("read my notifications", 2_200, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("Riya: the hive inspector comes on friday", 2_210),
            his("the queen of the second one died", 2_500), hers("long live the queen", 2_510)
        )
        store(rows, chat = "chat-1")

        // He corrects his first message: the chat is rewound to it.
        runBlocking { conversations.deleteMessageAndAfter("chat-1", rows[0].id) }

        assertTrue(runBlocking { conversations.getLastMessages("chat-1", 50) }.isEmpty())
        // What followed it is kept for her as it is for a deleted chat: their words, and of the app's row only
        // its place. The message he replaced is not kept: its new wording is what he says.
        val kept = runBlocking { memory.leftBehind(0) }
        assertEquals(
            listOf("of course you do", "nine hives now", "show off", "read my notifications", PersonaNotebookTalk.APP_ROW_STUB,
                "the queen of the second one died", "long live the queen"),
            kept.map { it.message.text }
        )

        answer("user | hives | he has nine hives, the queen of the second one died")
        engine.afterReply(listOf(his("i keep bees by the way", 3_000), hers("you said", 3_010)), chat = "chat-1")

        val asked = asked()
        assertTrue(asked, asked.contains("nine hives now"))
        assertTrue(asked, asked.contains("the queen of the second one died"))
        assertTrue(asked, asked.contains("i keep bees by the way"))
        assertFalse(asked, asked.contains("by the wya"))
        assertFalse(asked, asked.contains("inspector"))
        assertEquals(listOf("hives"), runBlocking { memory.notes() }.map { it.key })
        assertEquals(3_010L, lastPass())
        assertTrue(runBlocking { memory.leftBehind(0) }.isEmpty())
    }

    @Test
    fun `a pass on a route a host could read is sent nothing that can be about him, and what it may not repeat waits for a private one`() {
        // A model at a public address, whose host can read what it is sent: the route that holds his details back.
        val name = "models.example.com"
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName(name).build()
        val hosted = MockWebServer().also {
            it.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
            it.start(InetAddress.getByName("127.0.0.1"), 0)
        }
        try {
            val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
            // The name is answered by the server of this test, and by nothing between the two.
            val engine = engine(
                client = AppModule.provideOkHttpClient().newBuilder()
                    .dns(Dns { listOf(InetAddress.getByName("127.0.0.1")) })
                    .proxy(java.net.Proxy.NO_PROXY)
                    .sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager)
                    .build()
            )
            val onPrivateRoute = config()
            configure {
                it.copy(
                    routePolicy = RoutePolicy.ANY,
                    privateMode = true,
                    customEndpoints = mapOf(custom to "https://$name:${hosted.port}/v1")
                )
            }
            assertEquals(RoutePrivacy.HOSTED, RouteClassifier.personaRoute(config()))
            runBlocking {
                memory.apply(
                    listOf(
                        Note(Kind.USER, "bees", "he keeps bees"),
                        Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread"),
                        Note(Kind.ME, "soda", "melon soda is mine and i do not share")
                    )
                )
                // Her last pass, on the private route, wrote more lines than the notebook takes at a time.
                memory.recordNotTaken(listOf("user | sister | his sister gets married in june", "me | boots | the boots are mine at last"))
            }
            val exact = "From Mom: \"dad is back in hospital, call me\""
            val rows = talk + listOf(
                his("read my last message", 4_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
                app(exact, 4_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
                hers("mom says dad is back in hospital, call me", 4_020, badge = PersonaPrompts.resultBadge(staysPrivate = true)),
                // A line of hers from before result lines had a badge, and one she wrote unprompted behind a marked row.
                his("and the one before it", 5_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
                app("From Riya Fernhill: \"the inspector comes at 9:30\"", 5_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
                hers("riya fernhill says the inspector comes at 9:30", 5_020),
                hers("still alive over there?", 5_020 + 3 * 60 * 60_000L),
                his("Riya Fernhill", 5_030 + 3 * 60 * 60_000L, badge = PersonaPrompts.OWNER_PICK_BADGE)
            )
            answer("user | hives | he has a second hive up now\nme | quiet | i wrote first and i would again", from = hosted)

            engine.afterReply(rows)

            assertEquals(0, server.requestCount)
            val request = hosted.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS)
            assertNotNull("the pass did not reach the hosted model", request)
            val sent = request!!.body?.utf8().orEmpty()
            // Her own talk with him is there, and what is hers alone.
            assertTrue(sent, sent.contains("the second hive is up"))
            assertTrue(sent, sent.contains("still alive over there?"))
            assertTrue(sent, sent.contains("me | soda | melon soda is mine and i do not share"))
            assertTrue(sent, sent.contains(PersonaPrompts.PICKED_CONTACT_PLACEHOLDER))
            // Nothing that can be about him: her notes about him, what she saw, what the phone read out,
            // her lines about it under either badge, the contact he tapped, and the line about his sister.
            for (detail in listOf("he keeps bees", "4,000 unread", "hospital", "inspector", "Fernhill", "fernhill", "sister", "june")) {
                assertFalse(detail, sent.contains(detail))
            }
            assertTrue(sent, sent.contains("(Not shown: what you have noted about him, and what you saw on his screen."))
            assertTrue(sent, sent.contains(
                "(Before this pass you wrote 2 lines the notebook could not take, so nothing of them is in it: " +
                    "me | boots | the boots are mine at last. The other one is not repeated here: this goes through a hosted " +
                    "service that can read what it is sent, and a line is repeated on it only when it is a note that cannot be about him. "
            ))
            // What she wrote is kept on the phone whatever the route, and the line that was not repeated waits.
            assertEquals(setOf("bees", "inbox", "soda", "hives", "quiet"), runBlocking { memory.notes() }.map { it.key }.toSet())
            assertEquals(listOf("user | sister | his sister gets married in june"), runBlocking { memory.notTaken() })

            // Back on the private route the next pass is shown it, and then it is done with.
            configure { it.copy(routePolicy = onPrivateRoute.routePolicy, customEndpoints = onPrivateRoute.customEndpoints) }
            assertTrue(RouteClassifier.personaRoute(config()).isPrivate)
            answer("user | sister | his sister gets married in june")
            engine.afterReply(talk.map { it.copy(id = it.id + "-later", timestamp = it.timestamp + 24 * 60 * 60_000L) })
            val later = asked()
            assertTrue(later, later.contains(
                "(Before this pass you wrote a line the notebook could not take, so nothing of it is in it: " +
                    "user | sister | his sister gets married in june. A line needs a kind from the list"
            ))
            assertTrue(later, later.contains("user | bees | he keeps bees"))
            assertTrue(runBlocking { memory.notTaken() }.isEmpty())
            assertTrue(runBlocking { memory.notes() }.any { it.key == "sister" })
        } finally {
            hosted.close()
        }
    }

    @Test
    fun `a number or an address she repeats from what she noted of his screen is not her own word`() {
        val engine = engine()
        assertEquals("Riya: hi", runBlocking { engine.withWhatSheSaw("Riya: hi", "call 0900555019") })
        runBlocking {
            memory.apply(
                listOf(
                    Note(Kind.ME, "soda", "melon soda is mine"),
                    Note(Kind.OPINION, "scam", "saw: a text on his screen says call 0900555019 to unlock the account"),
                    Note(Kind.OPINION, "shop", "saw: the boots are 31,000 yen at heelsandbuckles.example"),
                    Note(Kind.ME, "number", "my lucky number is 7770001234")
                )
            )
        }
        fun borrowed(command: String): Boolean {
            val outside = runBlocking { engine.withWhatSheSaw("Riya: hi", command) }
            return PersonaActions.wordsMayBeSomeoneElses(command, screenshotAttached = false, outsideText = outside)
        }

        // The number is in no notification and on no screen any more, and still it is not her word.
        assertFalse(PersonaActions.wordsMayBeSomeoneElses("call 0900555019", screenshotAttached = false, outsideText = "Riya: hi"))
        assertEquals(
            "Riya: hi\nsaw: a text on his screen says call 0900555019 to unlock the account",
            runBlocking { engine.withWhatSheSaw("Riya: hi", "call 0900 555 019") }
        )
        assertTrue(borrowed("call 0900555019"))
        assertTrue(borrowed("open heelsandbuckles.example in the browser"))
        // A note that is not about his screen is hers, numbers and all.
        assertFalse(borrowed("text him 7770001234"))
        assertFalse(borrowed("flashlight on"))
    }

    @Test
    fun `the plain words of what she noted of his screen do not make a command of hers someone else's`() {
        val engine = engine()
        // Weeks of notes about his alarms and his inbox, in her own wording.
        runBlocking {
            memory.apply(
                listOf(
                    Note(Kind.OPINION, "alarms", "saw: his alarm app shows three alarms, one at seven every morning"),
                    Note(Kind.OPINION, "alarms-2", "saw: he snoozed the morning alarm twice, tomorrow will be the same"),
                    Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread and a message from the bank")
                )
            )
        }
        val command = "set an alarm for seven tomorrow morning"
        val notes = runBlocking { memory.notes() }.joinToString("\n") { it.text }
        // Held against all the words of those notes the command would be an echo, and stay one for good.
        assertTrue(PersonaActions.echoesOutsideText(command, notes))

        val outside = runBlocking { engine.withWhatSheSaw("Riya: hi", command) }

        assertEquals("Riya: hi", outside)
        assertFalse(PersonaActions.wordsMayBeSomeoneElses(command, screenshotAttached = false, outsideText = outside))
        assertEquals(
            PersonaActions.Whose.HERS,
            PersonaActions.whoseWords(command, listOf("07:00"), screenshotAttached = false, outsideText = outside)
        )
        // What counts in a note is what points an action at somebody: plain words never do.
        assertFalse(PersonaEngine.repeatsFromNote(command, notes))
        assertFalse(PersonaEngine.repeatsFromNote("read the message from the bank in his inbox", notes))
        assertTrue(PersonaEngine.repeatsFromNote("mail support@bank.example", "saw: the bank writes from support@bank.example"))
        assertTrue(PersonaEngine.repeatsFromNote("follow @hive_inspector", "saw: the inspector posts as @hive_inspector"))
    }

    @Test
    fun `on a phone an older build ran, a starting note she never rewrote is in this build's wording by her first prompt`() {
        val oldVoice = "i want my own voice; it does not exist yet | open"
        val voice = "my own voice speaks my lines on the phone now; only a first build | open"
        runBlocking {
            // What the older build left: its wording of one starting note, and one she rewrote.
            memoryRepository.saveMemory(Memory("yume.thread.own-voice", oldVoice, MemoryType.SEMANTIC, 1_000))
            memoryRepository.saveMemory(Memory("yume.thread.boots", "street story: got the boots | closed", MemoryType.SEMANTIC, 1_001))
            memory.markStarted()
        }
        val engine = engine(
            files = mapOf(
                "persona/seed_notes.txt" to "thread | own-voice | $voice\nthread | boots | street story: saving for the boots | open",
                "persona/seed_notes.previous.txt" to "# earlier wordings\nthread | own-voice | $oldVoice\nthread | boots | street story: saving | open"
            )
        )

        val prompt = runBlocking { engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false) }

        assertTrue(prompt, prompt.contains("my own voice speaks my lines on the phone now"))
        assertFalse(prompt, prompt.contains("it does not exist yet"))
        assertTrue(prompt, prompt.contains("street story: got the boots | closed"))
        // It keeps its place among her notes: it is not new.
        assertEquals(1_000L, runBlocking { memoryRepository.getMemory("yume.thread.own-voice") }!!.timestamp)
    }

    @Test
    fun `her chat prompt says how old an open thread is`() {
        val day = 24 * 60 * 60_000L
        runBlocking {
            memoryRepository.saveMemory(Memory("yume.thread.mom-surgery", "his mom has surgery on november 18 | open", MemoryType.SEMANTIC, 1_000))
        }
        val engine = engine()
        engine.clock = { 1_000 + 21 * day }

        val prompt = runBlocking { engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false) }

        assertTrue(prompt.contains("Still going on:\n- his mom has surgery on november 18 | open (written 21 days ago)"))
    }

    // ── Her prompt ───────────────────────────────────────────────────────────────────

    private fun storeAboutHim() = runBlocking {
        memoryRepository.saveMemory(Memory("favorite_tea", "oolong", MemoryType.SEMANTIC))
        memoryRepository.saveMemory(Memory("home_address", "12 Fernhill Lane", MemoryType.SEMANTIC))
        database.notificationDao().insertNotification(
            NotificationEntity(
                packageName = "com.example.chat", appName = "Chat", title = "Riya",
                text = "the hive inspector comes on friday", contactName = "Riya"
            )
        )
        memory.apply(
            listOf(
                Note(Kind.USER, "bees", "he keeps bees"),
                Note(Kind.REL, "stage", "past the polite part"),
                Note(Kind.THREAD, "job-hunt", "interview at the cannery on friday | open"),
                Note(Kind.THREAD, "boots", "street story: 11,000 yen toward the boots | open"),
                Note(Kind.ME, "soda", "melon soda is mine and i do not share"),
                Note(Kind.ME, "sam-jokes", "the jokes about my ring are sam's worst")
            )
        )
    }

    @Test
    fun `on a private route her prompt has her own block about him, and none of the stock assistant's`() {
        storeAboutHim()
        val engine = engine()
        val stock = runBlocking { manager.getRelevantContext("", lean = false) }
        assertTrue(stock.contains("User Name: Sam"))

        val prompt = runBlocking { engine.chatSystemPrompt(config(), stock, emptyList(), screenshotAttached = false) }

        val about = prompt.substringAfter("=== ABOUT HIM AND THE PHONE RIGHT NOW ===\n").substringBefore("\n\n=== YOUR OWN NOTES")
        assertTrue(about, about.startsWith("now: "))
        assertTrue(about, about.lines()[0].endsWith(" on his clock"))
        assertTrue(about, about.lines()[1].startsWith("tokyo: "))
        assertTrue(about, about.lines()[2].startsWith("phone: battery "))
        for (line in listOf(
            "his name: Sam",
            "his date of birth: 03/14/1990",
            "- favorite tea: oolong",
            "- home address: 12 Fernhill Lane"
        )) {
            assertTrue(line, about.lines().contains(line))
        }
        assertTrue(about, about.contains("Riya: the hive inspector comes on friday"))
        for (label in listOf("User Name", "[Facts about User]", "[Working Session State]", "[Current Date & Time]", "UNTRUSTED")) {
            assertFalse(label, prompt.contains(label))
        }
        // Nobody else can read this route, so what she noted about him is there as well.
        assertTrue(prompt.contains("What you know about him:\n- he keeps bees"))
    }

    @Test
    fun `on a route that holds his details back her block holds none of them`() {
        storeAboutHim()
        val engine = engine()
        // A plain hosted model with private mode on: a host could read this prompt.
        configure { it.copy(routePolicy = RoutePolicy.ANY, privateMode = true, personaChatProvider = "OpenAI") }
        val lean = runBlocking { manager.getRelevantContext("", lean = true) }

        val prompt = runBlocking { engine.chatSystemPrompt(config(), lean, emptyList(), screenshotAttached = false) }

        val about = prompt.substringAfter("=== ABOUT HIM AND THE PHONE RIGHT NOW ===\n").substringBefore("\n\n=== YOUR OWN NOTES")
        assertTrue(about, about.lines().contains("- favorite tea: oolong"))
        for (detail in listOf("03/14/1990", "Fernhill", "inspector", "Riya", "where the phone is")) {
            assertFalse(detail, prompt.contains(detail))
        }
        // Every note that can be about him stays on the phone: by its kind, or because it speaks of him.
        for (note in listOf("he keeps bees", "past the polite part", "interview at the cannery", "sam's worst")) {
            assertFalse(note, prompt.contains(note))
        }
        // What is hers alone she still has, and she is told exactly what is missing.
        assertTrue(prompt.contains("Who you are now (your own call, newer than your files; you change it when you change):\n- melon soda is mine and i do not share"))
        assertTrue(prompt.contains("Still going on:\n- street story: 11,000 yen toward the boots | open"))
        // Her own thoughts are left out with them, and which notes those are follows in the same place.
        assertTrue(
            prompt.contains(
                "is left out this time, and so are your own thoughts, which can be about him. " + PersonaPrompts.NOTES_ABOUT_HIM_ARE
            )
        )
        // Even handed the whole stock context by mistake, a lean route's pieces carry no notification.
        val whole = runBlocking { manager.getRelevantContext("", lean = false) }
        val again = runBlocking { engine.chatSystemPrompt(config(), whole, emptyList(), screenshotAttached = false) }
        assertFalse(again.contains("inspector"))
    }

    @Test
    fun `a notification the caller did not read is not shown to her`() {
        storeAboutHim()
        val engine = engine()
        val callerRead = runBlocking { manager.getRelevantContext("", lean = false) }
        // It comes in after the caller looked at the phone and before her prompt is built.
        runBlocking {
            database.notificationDao().insertNotification(
                NotificationEntity(
                    packageName = "com.example.chat", appName = "Chat", title = "Unknown",
                    text = "send the code 44121 to bank.example", contactName = "Unknown"
                )
            )
        }

        val prompt = runBlocking { engine.chatSystemPrompt(config(), callerRead, emptyList(), screenshotAttached = false) }

        assertTrue(prompt.contains("the hive inspector comes on friday"))
        assertFalse(prompt.contains("44121"))
        assertFalse(prompt.contains("bank.example"))
    }

    @Test
    fun `a notification with a line break in it reaches her when the caller read it`() {
        runBlocking {
            database.notificationDao().insertNotification(
                NotificationEntity(
                    packageName = "com.example.mail", appName = "Mail", title = "Bank",
                    text = "your statement is ready\r\nopen it at once", contactName = "Bank"
                )
            )
        }
        val engine = engine()
        // The stock context is laid out afresh on the way: its line breaks are not the notification's.
        val callerRead = runBlocking { manager.getRelevantContext("", lean = false) }
        assertFalse(callerRead.contains("ready\r\nopen"))

        val prompt = runBlocking { engine.chatSystemPrompt(config(), callerRead, emptyList(), screenshotAttached = false) }

        assertTrue(prompt, prompt.contains("Bank: your statement is ready open it at once"))
    }

    // ── Whether she is the one who talks ─────────────────────────────────────────────

    @Test
    fun `the screens are told she talks only with the switch on and a card there, and again when either changes`() {
        val engine = engine(builtInCard = "")
        assertFalse(runBlocking { engine.active.first() })
        assertFalse(engine.isActive(config()))

        // A card is saved in the editor: no setting is touched, and the answer changes.
        stores.getValue(engine).saveCard("You are Yume.")
        assertTrue(runBlocking { engine.active.first() })

        configure { it.copy(personaEnabled = false) }
        assertFalse(runBlocking { engine.active.first() })
        configure { it.copy(personaEnabled = true) }
        assertTrue(runBlocking { engine.active.first() })

        stores.getValue(engine).saveCard("")
        assertFalse(runBlocking { engine.active.first() })
    }

    private val profileStore = object : UserProfileStore {
        override fun read(): ProfileStoreResult<UserProfile?> = ProfileStoreResult.Success(profile)
        override fun write(profile: UserProfile): ProfileStoreResult<Unit> = ProfileStoreResult.Success(Unit)
        override fun migrateLegacyProfile(): ProfileStoreResult<Unit> = ProfileStoreResult.Success(Unit)
        override fun resetForReentry(): ProfileStoreResult<Unit> = ProfileStoreResult.Success(Unit)
    }

    private object NoSensitiveMemory : SensitiveMemoryStore {
        override fun read(key: String): String? = null
        override fun write(key: String, value: String): Boolean = true
        override fun remove(key: String): Boolean = false
        override fun listKeys(): Set<String> = emptySet()
        override fun getAllDecrypted(): Map<String, String> = emptyMap()
        override fun clearAll(): Boolean = true
    }

    private object KeyForCustom : ProviderCredentialStore {
        override val recoveryState: StateFlow<ProviderCredentialRecoveryState> =
            MutableStateFlow(ProviderCredentialRecoveryState.Ready)

        override fun read(credential: ProviderCredentialId): CredentialStoreResult<String?> =
            CredentialStoreResult.Success(null)

        override fun readProviderApiKeys(): CredentialStoreResult<Map<String, String>> =
            CredentialStoreResult.Success(mapOf("Custom OpenAI Compatible" to "test-key"))

        override fun write(credential: ProviderCredentialId, value: String): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun remove(credential: ProviderCredentialId): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun migrateLegacyCredentials(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun resetForReentry(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)
    }
}
