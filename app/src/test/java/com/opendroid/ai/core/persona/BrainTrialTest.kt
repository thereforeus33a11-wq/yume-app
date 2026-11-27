package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.agent.herRouteHoldsBack
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.HerNow
import com.opendroid.ai.core.life.OwnCall
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnLife
import com.opendroid.ai.core.life.Wonders
import com.opendroid.ai.core.life.ears.Overheard
import com.opendroid.ai.core.life.eyes.Looks
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.memory.MemoryManager
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * "Try her brain", run against her engine the way the app builds it: each model is asked with
 * her real reply prompt (the one her reply in the chat is built from, on the settings she would
 * have on that model), through the route that model takes, and nothing of the try is left
 * behind: no row, note, thought, feeling, log line, ledger call or setting, and what she
 * overheard is still there for her next real reply.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class BrainTrialTest {

    /** Her sampling follows her state; a try is held at her resting temperature, whatever an earlier test left running. */
    @org.junit.Before
    fun herStateIsAtRest() {
        com.opendroid.ai.core.life.inner.InnerLife.use(null)
    }

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val seeing = VenicePrivateTier.SEEING_BRAIN
    private val encrypted = "e2ee-kimi-k2-6"
    private val look = "LOOKS: he can ask me to look through the camera."
    private var now = 1_800_000_000_000L

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory get() = File(context.filesDir, "persona")
    private val lifeDirectory get() = File(context.filesDir, "brain-trial-test")

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var memory: PersonaMemory
    private lateinit var memoryManager: MemoryManager
    private lateinit var conversations: ConversationRepository
    private lateinit var thoughts: PersonaThoughts
    private lateinit var pictures: PersonaPictures
    private lateinit var ledger: OwnLedger
    private lateinit var engine: PersonaEngine
    private val overheard = Overheard { now }
    private val profile = PersonaEngineTestSetup.ProfileNamed("Ren")
    private val sent = CopyOnWriteArrayList<Pair<LLMConfig, LLMRequest>>()
    private val hersOnHerOwn = CopyOnWriteArrayList<Boolean>()

    /** The phone's record as her engine is handed it: what it was asked, and the lines it gives. */
    private class Record : PhoneRecordLink {
        var lines: List<String> = emptyList()
        val asked = CopyOnWriteArrayList<Triple<String, String, Boolean>>()
        override suspend fun forReply(hisMessage: String, heldBack: Boolean, nowMillis: Long): List<String> {
            asked += Triple("reply", hisMessage, heldBack)
            return lines
        }
        override suspend fun forMoment(heldBack: Boolean, nowMillis: Long): List<String> {
            asked += Triple("moment", "", heldBack)
            return lines
        }
        override suspend fun forNotebook(sinceMillis: Long, heldBack: Boolean, nowMillis: Long): List<String> {
            asked += Triple("notebook", "", heldBack)
            return lines
        }
    }
    private val record = Record()

    @Before
    fun setUp() {
        directory.deleteRecursively()
        lifeDirectory.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java).allowMainThreadQueries().build()
        settings = PersonaEngineTestSetup.settings()
        val store = PersonaStore(context)
        store.saveCard("I am Yume. {{owner}} built me.")
        memory = PersonaMemory(
            MemoryRepository(memoryDao = database.memoryDao(), taskHistoryDao = database.taskHistoryDao(), macroDao = database.macroDao())
        )
        ledger = OwnLedger({ File(lifeDirectory, "own_ledger.json") }, { now })
        val log = HerLog({ File(lifeDirectory, "her_log.json") }, { now })
        val life = OwnLife(ledger, log, HerNow(), Wonders({ lifeDirectory }, TestThoughtsCipher()), null as Looks?, overheard)
        memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile)
        conversations = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        thoughts = testThoughts(directory)
        pictures = PersonaPictures(context)
        engine = PersonaEngine(
            store = store,
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = pictures,
            memoryManager = memoryManager,
            thoughts = thoughts,
            ownLife = life,
            phoneRecord = record
        )
        engine.clock = { now }
        configure { it }
        runBlocking {
            memory.apply(listOf(Note(Kind.USER, "bees", "he keeps bees on the roof"), Note(Kind.ME, "soda", "melon soda is mine")))
            val session = conversations.createSession()
            talk(session, "did i eat", her = false)
            talk(session, "melon bread. me", her = true)
            talk(session, "what am i doing tonight", her = false)
            talk(session, "sleeping probably. why", her = true)
            // Her starting notes are written once a process, by whichever prompt of hers comes first.
            engine.chatSystemPrompt(settings.llmConfig.first(), "", emptyList(), screenshotAttached = false, nowMillis = now - 200_000)
        }
        overheard.add(Overheard.Line(now - 60_000, "where did I leave the charger", listOf("quietly"), his = true))
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
        lifeDirectory.deleteRecursively()
    }

    private var rowAt = 1_799_999_000_000L

    private suspend fun talk(session: String, text: String, her: Boolean) {
        rowAt += 60_000
        conversations.insertMessage(
            session,
            ChatMessage(
                id = "row-$rowAt",
                text = text,
                sender = if (her) ChatMessage.Sender.AGENT else ChatMessage.Sender.USER,
                timestamp = rowAt,
                modelBadge = if (her) PersonaPrompts.replyBadge(false) else PersonaPrompts.OWNER_TALK_BADGE
            )
        )
    }

    private fun configure(change: (LLMConfig) -> LLMConfig): LLMConfig = runBlocking {
        settings.updateConfig { config ->
            change(
                config.copy(
                    routePolicy = RoutePolicy.ENCRYPTED,
                    activeProvider = custom,
                    selectedModels = mapOf(custom to "e2ee-deepseek-v4-1-flash-1017-abliterated"),
                    customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1"),
                    trustVenicePrivate = true,
                    privateMode = true,
                    personaLibraryChars = 0,
                    personaOwnLife = true,
                    personaOpenMic = true,
                    personaCheckInsEnabled = true
                )
            )
        }
        settings.llmConfig.first()
    }

    private fun trial(fail: Set<String> = emptySet()) = BrainTrial(
        recentRows = { conversations.currentSessionId.first()?.let { conversations.getLastMessages(it, BrainTrial.HISTORY_ROWS) }.orEmpty() },
        prompt = { config, rows -> engine.trialRequest(config, rows, look) },
        send = { config, request ->
            sent += config to request
            hersOnHerOwn += currentCoroutineContext()[OwnCall] != null
            if (request.modelOverride in fail) throw LLMErrorMapper.providerRefused(custom, request.modelOverride.orEmpty())
            LLMResponse(
                content = "mm. tonight im mine\n<< he asked about tonight. i like that\n>> play some music",
                tokensUsed = 0,
                model = request.modelOverride.orEmpty(),
                provider = custom,
                latencyMs = 0,
                promptTokens = 13_000,
                completionTokens = 200
            )
        },
        clock = { now }
    )

    private fun run(config: LLMConfig, models: List<String>, ask: BrainTrial.Ask, fail: Set<String> = emptySet()): List<BrainTrial.Entry> {
        val entries = CopyOnWriteArrayList<BrainTrial.Entry>()
        runBlocking { trial(fail).run(config, models, ask) { entries += it } }
        return entries.sortedBy { models.indexOf(it.model) }
    }

    private fun sentTo(model: String): LLMRequest = sent.single { it.second.modelOverride == model }.second

    @Test
    fun `each model is asked with her real reply prompt, built as her reply in the chat is`() {
        val config = runBlocking { settings.llmConfig.first() }
        assertNull(HerBrain.whyNotMove(config))
        val typed = BrainTrial.Ask.Typed("come over later?")
        run(config, listOf(seeing, encrypted), typed)
        assertEquals(2, sent.size)
        for (model in listOf(seeing, encrypted)) {
            val asHers = BrainChoice.withBrain(config, model)
            val request = sentTo(model)
            // The rows her reply is built from: the recent talk of the chat, then his message.
            val rows = runBlocking { conversations.getLastMessages(conversations.currentSessionId.first()!!, BrainTrial.HISTORY_ROWS) }.takeLast(BrainTrial.HISTORY_ROWS - 1) +
                ChatMessage("his", "come over later?", ChatMessage.Sender.USER, timestamp = now, modelBadge = PersonaPrompts.OWNER_TALK_BADGE)
            // As the chat loop builds her reply to his talk: what its route holds back, the context read for his
            // message, the rows shaped, and her prompt with the same pieces (no picture, sound or planner's note).
            val heldBack = asHers.herRouteHoldsBack()
            val shaped = PersonaPrompts.shapeHistory(rows, holdBackPrivateResults = heldBack, nowMillis = now)
            val expected = runBlocking {
                engine.chatSystemPrompt(
                    config = asHers,
                    relevantContext = memoryManager.getRelevantContext("come over later?", lean = heldBack),
                    deviceActivity = shaped.deviceActivity,
                    screenshotAttached = false,
                    cues = engine.libraryCues(shaped.dialogue),
                    lookLine = look,
                    hisMessage = "come over later?"
                )
            }
            assertEquals(model, expected, request.systemPrompt)
            assertEquals(shaped.dialogue.map { it.sender to it.text }, request.messages.map { it.sender to it.text })
            assertEquals("come over later?", request.messages.last().text)
            // Her reply's own sampling, room and mark, on the model tried, with the options "Use this one" would set.
            val hers = PersonaEngine.requestOfHers(PersonaEngine.replyRequest(expected, shaped.dialogue), asHers)
            assertEquals(hers.temperature, request.temperature)
            assertEquals(PersonaEngine.CHAT_TEMPERATURE, request.temperature)
            assertEquals(PersonaEngine.CHAT_MAX_TOKENS, request.maxTokens)
            assertEquals(ResponseFormat.TEXT, request.responseFormat)
            assertTrue(request.persona)
            assertEquals(model, request.modelOverride)
            assertEquals(hers.extraBodyOverride, request.extraBodyOverride)
            assertEquals(hers.thinkingOff, request.thinkingOff)
            assertEquals(hers.keepsOwnSampling, request.keepsOwnSampling)
            // Her prompt is hers: her card, her notes, what she overheard, and the line about looks.
            assertTrue(request.systemPrompt.contains("I am Yume. Ren built me."))
            assertTrue(request.systemPrompt.contains("melon soda is mine"))
            assertTrue(request.systemPrompt.contains("where did I leave the charger"))
            assertTrue(request.systemPrompt.contains(look))
            // No picture and no sound go with a try.
            assertTrue(request.messages.none { it.imageBase64 != null || it.moreImagesBase64.isNotEmpty() || it.audioBase64 != null })
            // Sent with the settings she would have on it.
            assertEquals(asHers, sent.single { it.second.modelOverride == model }.first)
        }
    }

    @Test
    fun `a try and her reply are told what the phone did for his message, and a moment of her own is not told it there`() {
        record.lines = listOf("2 h ago: he asked in the chat: \"text nene i'm late\"; he said yes. Send SMS to Nene: \"late\" - done")
        val config = runBlocking { settings.llmConfig.first() }
        run(config, listOf(encrypted), BrainTrial.Ask.Typed("did nene answer?"))
        val system = sentTo(encrypted).systemPrompt
        assertTrue(system.contains(PersonaPrompts.PHONE_RECORD_HEADING + "\n- " + record.lines.single() + "\n"))
        assertTrue(system.contains(PersonaPrompts.PHONE_RECORD_FACT))
        // Asked for his message, with his details held back as her route on that model holds them.
        val asHers = BrainChoice.withBrain(config, encrypted)
        assertEquals(listOf(Triple("reply", "did nene answer?", asHers.herRouteHoldsBack())), record.asked.toList())

        // Her chat prompt for a moment of her own or a step of an outing does not ask: the moment has its own block.
        record.asked.clear()
        val moment = runBlocking {
            engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false, inOwnTime = true, hisMessage = "x")
        }
        val outing = runBlocking {
            engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false, onOuting = true, hisMessage = "x")
        }
        val noMessage = runBlocking { engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false) }
        assertTrue(record.asked.isEmpty())
        for (prompt in listOf(moment, outing, noMessage)) assertFalse(prompt.contains(PersonaPrompts.PHONE_RECORD_HEADING))
    }

    @Test
    fun `a try leaves nothing behind, and what she overheard is still there for her next real reply`() {
        val config = runBlocking { settings.llmConfig.first() }
        val session = runBlocking { conversations.currentSessionId.first()!! }
        fun snapshot() = runBlocking {
            listOf(
                conversations.getLastMessages(session, 1_000).map { listOf(it.id, it.text, it.modelBadge, it.timestamp) },
                conversations.sessions.first().map { it.id to it.updatedAt },
                database.memoryDao().getAllMemories().map { listOf(it.key, it.value, it.timestamp) }.sortedBy { it.toString() },
                thoughts.summary().count,
                pictures.turn(),
                settings.llmConfig.first(),
                lifeDirectory.list()?.sorted().orEmpty()
            )
        }
        val before = snapshot()
        val entries = run(config, listOf(seeing, encrypted), BrainTrial.Ask.Typed("come over later?")) +
            run(config, listOf(seeing, encrypted), BrainTrial.Ask.LastExchange)
        assertEquals(4, entries.count { it.shown is BrainTrial.Shown.Reply })
        assertEquals(before, snapshot())
        // Her ledger counts none of it: no call ran as a call of hers on her own.
        assertTrue(hersOnHerOwn.none { it })
        assertEquals(emptyList<OwnLedger.Call>(), ledger.calls().orEmpty())
        // What she overheard is still to be told, and her next real reply is told it.
        assertEquals(1, overheard.size())
        val next = runBlocking { engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false) }
        assertTrue(next.contains("where did I leave the charger"))
        assertEquals(0, overheard.size())
    }

    @Test
    fun `her reply is shown as the chat would show it, and her thought and command are only said`() {
        val config = runBlocking { settings.llmConfig.first() }
        val entry = run(config, listOf(seeing), BrainTrial.Ask.Typed("come over later?")).single()
        val reply = entry.shown as BrainTrial.Shown.Reply
        assertEquals("mm. tonight im mine", reply.said)
        assertTrue(reply.keptToHerself.contains("he asked about tonight"))
        assertEquals("play some music", reply.command)
        assertEquals(13_000, reply.promptTokens)
        assertEquals(200, reply.replyTokens)
        assertTrue(reply.counted)
        assertEquals(BrainModels.usd(seeing, 13_000, 200)!!, reply.usd!!, 0.0)
        // The thought was not kept as hers.
        assertEquals(0, runBlocking { thoughts.summary().count })
    }

    @Test
    fun `a model that answers as her with nothing is her letting it pass, shown as that and never as a failure`() {
        val config = runBlocking { settings.llmConfig.first() }
        run(config, listOf(seeing), BrainTrial.Ask.Typed("come over later?"))
        // Her try is asked the way her reply is: an empty answer she ended is hers.
        assertTrue(sentTo(seeing).silenceIsAnAnswer)
        val empty = BrainTrial.reply(
            seeing,
            sentTo(seeing),
            LLMResponse(content = "", tokensUsed = 0, model = seeing, provider = custom, latencyMs = 0)
        )
        assertEquals("", empty.said)
        assertEquals(BrainTrial.LET_IT_PASS, BrainTrial.saidLine(empty))
        assertFalse(BrainTrial.saidLine(empty).contains("fail", ignoreCase = true))
        // The screen shows it through the same line.
        val screen = java.io.File("src/main/java/com/opendroid/ai/ui/screens/BrainTrialScreen.kt").readText()
        assertTrue(screen.contains("BrainTrial.saidLine(shown)"))
    }

    @Test
    fun `the last exchange is asked again without her answer to it, and a typed message comes after the talk`() {
        val config = runBlocking { settings.llmConfig.first() }
        run(config, listOf(seeing), BrainTrial.Ask.LastExchange)
        val again = sent.single().second.messages
        assertEquals("what am i doing tonight", again.last().text)
        assertEquals(ChatMessage.Sender.USER, again.last().sender)
        assertTrue(again.none { it.text.contains("sleeping probably") })
        sent.clear()
        run(config, listOf(seeing), BrainTrial.Ask.Typed("come over later?"))
        val typed = sent.single().second.messages
        assertEquals("come over later?", typed.last().text)
        assertTrue(typed.any { it.text.contains("sleeping probably") })
        // A blank message is not sent anywhere.
        sent.clear()
        val blank = run(config, listOf(seeing, encrypted), BrainTrial.Ask.Typed("  "))
        assertTrue(sent.isEmpty())
        assertTrue(blank.all { (it.shown as BrainTrial.Shown.NotTried).why == BrainTrial.NO_MESSAGE })
    }

    @Test
    fun `each model goes by the trust setting, and a model that fails or cannot go says so in its place`() {
        // Untrusted, with private routes only: the Private-tier model is not asked, the encrypted one is.
        val untrusted = configure { it.copy(trustVenicePrivate = false) }
        val entries = run(untrusted, listOf(seeing, encrypted), BrainTrial.Ask.Typed("come over later?"), fail = setOf(encrypted))
        val notTried = entries.first { it.model == seeing }.shown as BrainTrial.Shown.NotTried
        assertTrue(notTried.why.contains(BrainChoice.TRUST_SWITCH))
        val failed = entries.first { it.model == encrypted }.shown as BrainTrial.Shown.Failed
        assertTrue(failed.why.contains("turned her reply down"))
        assertEquals(listOf(encrypted), sent.map { it.second.modelOverride })

        // Untrusted where any route may run: hosted, so her notes about him stay on the phone; encrypted, she has them.
        sent.clear()
        val any = configure { it.copy(trustVenicePrivate = false, routePolicy = RoutePolicy.ANY) }
        run(any, listOf(seeing, encrypted), BrainTrial.Ask.Typed("come over later?"))
        assertFalse(sentTo(seeing).systemPrompt.contains("he keeps bees on the roof"))
        assertTrue(sentTo(encrypted).systemPrompt.contains("he keeps bees on the roof"))

        // At most four, each once.
        sent.clear()
        val trusted = configure { it }
        val many = listOf(seeing, encrypted, "xiaomi-mimo-v2-5", "venice-uncensored-role-play", "kimi-k3", seeing)
        assertEquals(4, run(trusted, many, BrainTrial.Ask.Typed("hi")).size)
        assertEquals(4, sent.map { it.second.modelOverride }.distinct().size)
    }
}
