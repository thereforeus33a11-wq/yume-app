package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.HerNow
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnLife
import com.opendroid.ai.core.life.Wonders
import com.opendroid.ai.core.life.ears.HerEars
import com.opendroid.ai.core.life.ears.Overheard
import com.opendroid.ai.core.life.eyes.Looks
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.core.persona.PersonaOwnTime.Why
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PersonaRein
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * What her prompts are told of what her ears overheard (P3-1), and his voice heard again
 * bringing her next moment sooner (P3-2): once, in her next reply or moment, and never where
 * his details are held back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEngineEarsTest {

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val minute = 60_000L
    private val hour = 60 * minute
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private var now = 1_800_000_000_000L

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val endpoint = server.url("/v1").toString()
    private val directory get() = File(context.filesDir, "persona")
    private val lifeDirectory get() = File(context.filesDir, "ears-test")

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var memory: PersonaMemory
    private lateinit var engine: PersonaEngine
    private val overheard = Overheard { now }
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
        val ledger = OwnLedger({ File(lifeDirectory, "own_ledger.json") }, { now })
        val log = HerLog({ File(lifeDirectory, "her_log.json") }, { now })
        val wonders = Wonders({ lifeDirectory }, TestThoughtsCipher())
        val life = OwnLife(ledger, log, HerNow(), wonders, null as Looks?, overheard)
        engine = PersonaEngine(
            store = store,
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = PersonaPictures(context),
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = testThoughts(directory),
            ownTimeAlarm = OwnTimeAlarm { alarms += it },
            ownLife = life
        )
        engine.clock = { now }
        configure { it.copy(personaOwnLife = true, personaOpenMic = true) }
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
                    personaLibraryChars = 0,
                    personaCheckInsEnabled = true
                )
            )
        }
        settings.llmConfig.first()
    }

    /** A plain hosted model whose provider can read what it is sent, with private mode on: his details are held back. */
    private fun hosted(config: LLMConfig) = config.copy(customEndpoints = mapOf(custom to "https://api.example.com/v1"), privateMode = true)

    private fun replyPrompt(config: LLMConfig): String = runBlocking { engine.chatSystemPrompt(config, "", emptyList(), screenshotAttached = false) }

    private fun overhear(words: String) = overheard.add(Overheard.Line(now - minute, words, listOf("quietly"), his = true))

    @Test
    fun `her next reply is told what she overheard, once`() {
        val config = runBlocking { settings.llmConfig.first() }
        overhear("where did I leave the charger")
        val first = replyPrompt(config)
        assertTrue(first.contains("- What you overheard near the phone since you were last told, not said to you, through the phone's microphone"))
        // With what is true of him now, not among the plain facts of the app.
        assertTrue(first.indexOf("What you overheard") > first.indexOf("=== ABOUT HIM AND THE PHONE RIGHT NOW ==="))
        assertTrue(first.indexOf("What you overheard") < first.indexOf("=== YOUR OWN NOTES"))
        assertTrue(first.contains("he said \"where did I leave the charger\" (quietly)"))
        now += Overheard.REBUILD_MILLIS + 1
        assertFalse(replyPrompt(config).contains("where did I leave the charger"))
    }

    @Test
    fun `where his details are held back nothing overheard is said, and it is not used up`() {
        val held = configure { hosted(it).copy(personaOwnLife = true, personaOpenMic = true) }
        overhear("where did I leave the charger")
        assertFalse(replyPrompt(held).contains("where did I leave the charger"))
        assertEquals(1, overheard.size())
    }

    @Test
    fun `with her ears off nothing is read of them`() {
        val off = configure { it.copy(personaOwnLife = true, personaOpenMic = false) }
        overhear("where did I leave the charger")
        assertFalse(replyPrompt(off).contains("overheard"))
        assertEquals(1, overheard.size())
    }

    @Test
    fun `her next moment is told what she overheard, in about this moment`() {
        runBlocking { memory.saveOwnTime(State(on = true, wake = Wake.At(now - 1_000), why = Why.ASKED)) }
        overhear("the train was late again")
        answer(".")
        runBlocking { engine.ownMoment(relevantContext = { "" }, recentMessages = emptyList(), nowMillis = now, zone = utc) }
        val system = sentSystem()
        val about = system.substringAfter("about this moment:\n")
        assertTrue(about.contains("- what you overheard near the phone since you were last told, not said to you,"))
        assertTrue(about.contains("he said \"the train was late again\" (quietly)"))
        assertEquals(0, overheard.size())
    }

    @Test
    fun `his voice after a long quiet brings her next moment sooner, and the moment says why`() {
        val config = runBlocking { settings.llmConfig.first() }
        runBlocking {
            memory.saveOwnTime(State(on = true, wake = Wake.At(now + 3 * hour), why = Why.ASKED, lastAtMillis = now - hour, moments = listOf(now - hour)))
            engine.ownTimeOnHearingHim(heLastWroteAt = now - 5 * hour, nowMillis = now)
        }
        val state = runBlocking { memory.ownTime() }
        assertEquals(Why.HEARD_HIM, state.why)
        assertEquals(Wake.At(now + PersonaOwnTime.UNLOCK_SOON_MILLIS), state.wake)
        assertEquals(now + 3 * hour, state.broughtFromAt)
        assertEquals(now + PersonaOwnTime.UNLOCK_SOON_MILLIS, alarms.last())
        // He wrote before it came: the time it had comes back.
        assertEquals(Wake.At(now + 3 * hour), PersonaOwnTime.setBack(state, now + minute, PersonaOwnTime.Bounds.of(config))!!.wake)
        // The moment says why it came sooner, as P3-2 has it.
        val facts = PersonaOwnTime.MomentFacts(
            why = Why.HEARD_HIM, actionsEnabled = true, rein = PersonaRein.ASK, notificationShowsWords = false,
            bounds = PersonaOwnTime.Bounds.of(config), number = 2, hisClock = "Tuesday 22:10", tokyoClock = "Wednesday 07:10",
            heLastWrote = "5 h ago", lastMoment = "1 h ago", lastDid = PersonaOwnTime.Did.KEPT, lastHadCommand = false, moved = null,
            movedAsked = "", thoughtsLeftOut = false, hostCanRead = false, broughtFrom = Why.ASKED
        )
        assertTrue(
            PersonaOwnTime.momentBlock(facts).contains(
                "the app woke you sooner than the time you named: you heard his voice near the phone again, after " +
                    "${PersonaOwnTime.span(HerEars.HEARD_HIM_QUIET_MILLIS)} or more without it."
            )
        )
        // Where his details are held back, only that it came sooner.
        val held = PersonaOwnTime.momentBlock(facts.copy(thoughtsLeftOut = true, hostCanRead = true))
        assertTrue(held.contains("the app woke you sooner than the time you named."))
        assertFalse(held.contains("heard his voice"))
        // A stored HEARD_HIM reads back.
        assertEquals(state, PersonaOwnTime.decode(PersonaOwnTime.encode(state)))
    }

    @Test
    fun `his voice brings nothing sooner while her ears are off or soon after he wrote`() {
        val before = State(on = true, wake = Wake.At(now + 3 * hour), why = Why.ASKED, lastAtMillis = now - hour, moments = listOf(now - hour))
        runBlocking { memory.saveOwnTime(before) }
        configure { it.copy(personaOwnLife = true, personaOpenMic = false) }
        runBlocking { engine.ownTimeOnHearingHim(heLastWroteAt = null, nowMillis = now) }
        assertEquals(before, runBlocking { memory.ownTime() })
        configure { it.copy(personaOwnLife = true, personaOpenMic = true) }
        runBlocking { engine.ownTimeOnHearingHim(heLastWroteAt = now - 30 * minute, nowMillis = now) }
        assertEquals(before, runBlocking { memory.ownTime() })
    }

    private fun answer(text: String) {
        val content = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        server.enqueue(
            MockResponse.Builder().code(200).setHeader("Content-Type", "application/json")
                .body("""{"choices":[{"message":{"content":$content},"finish_reason":"stop"}],"usage":{"prompt_tokens":100,"completion_tokens":10}}""")
                .build()
        )
    }

    private fun sentSystem(): String {
        val body = JsonParser.parseString(server.takeRequest().body?.utf8().orEmpty()).asJsonObject
        return body.getAsJsonArray("messages").first().asJsonObject.get("content").asString
    }
}
