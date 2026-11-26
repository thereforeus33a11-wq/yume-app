package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What her engine hands her stream so that nothing in the kept start of it goes stale without a
 * word (HER_PRINCIPLES gate 4): a start that says as of when it is, the pages it shows by label
 * and a page of her files for later talk, how she feels now as she set it, and a mark of her
 * notes that moves whenever they change. The engine as the app builds it, on a private route;
 * no model is called by any of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEngineStreamTest {

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val hour = 60 * 60_000L
    private val now = 1_800_000_000_000L

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory get() = File(context.filesDir, "persona")

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var memory: PersonaMemory
    private lateinit var library: PersonaLibrary
    private lateinit var engine: PersonaEngine
    private val profile = PersonaEngineTestSetup.ProfileNamed("Sam")

    @Before
    fun setUp() {
        directory.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java).allowMainThreadQueries().build()
        settings = PersonaEngineTestSetup.settings()
        val store = PersonaStore(context)
        store.saveCard("You are Yume. {{owner}} built you.")
        memory = PersonaMemory(
            MemoryRepository(memoryDao = database.memoryDao(), taskHistoryDao = database.taskHistoryDao(), macroDao = database.macroDao())
        )
        library = PersonaLibrary(context)
        engine = PersonaEngine(
            store = store,
            memory = memory,
            library = library,
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = PersonaPictures(context),
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = testThoughts(directory)
        )
        engine.clock = { now }
        configure { ownNetwork(it) }
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    /** Her model on his own machine, a private route, with her own time switched on. */
    private fun ownNetwork(config: LLMConfig) = config.copy(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "her-model"),
        customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"),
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

    @Test
    fun `the start of her stream says as of when its block about him and the phone is, and a moment's page still says right now`() = runBlocking {
        val start = engine.streamPrompt("", emptyList(), now).text
        val asOf = java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.ENGLISH).format(java.util.Date(now))
        assertTrue(
            start,
            start.contains(
                "=== ABOUT HIM AND THE PHONE (as of $asOf on his clock. after this, your clock, what changes of the phone and each notification " +
                    "that comes in are told in your beats) ===\n"
            )
        )
        assertFalse(start.contains("ABOUT HIM AND THE PHONE RIGHT NOW"))
        // A moment the old way, and a reply, are built for now and say so.
        val moment = engine.chatSystemPrompt(settings.llmConfig.first(), "", emptyList(), screenshotAttached = false, inOwnTime = true, nowMillis = now)
        assertTrue(moment.contains("=== ABOUT HIM AND THE PHONE RIGHT NOW ===\n"))
        val reply = engine.chatSystemPrompt(settings.llmConfig.first(), "", emptyList(), screenshotAttached = false, nowMillis = now)
        assertTrue(reply.contains("=== ABOUT HIM AND THE PHONE RIGHT NOW ===\n"))
    }

    @Test
    fun `the mark of her notes moves whenever a note is written or let go, and stands while nothing changes`() = runBlocking {
        engine.streamPrompt("", emptyList(), now)
        val before = engine.notesMark()
        assertEquals(before, engine.notesMark())
        memory.apply(listOf(Note(Kind.USER, "bees", "he keeps bees")))
        val written = engine.notesMark()
        assertNotEquals(before, written)
        assertEquals(written, engine.notesMark())
        // Let go again.
        memory.fade(listOf(Note(Kind.USER, "bees", "he keeps bees").storageKey))
        assertNotEquals(written, engine.notesMark())
    }

    @Test
    fun `how she feels now is read as she set it, without what has faded away and without what this route is not given`() = runBlocking {
        val bored = PersonaMood.Feeling("bored of the build", PersonaMood.STRONG, now - 2 * hour, PersonaMood.Speed.HOURS)
        val faded = PersonaMood.Feeling("annoyed at the rain", PersonaMood.FAINT, now - 6 * hour, PersonaMood.Speed.HOURS)
        val his = PersonaMood.Feeling("mad at sam", PersonaMood.STRONG, now - hour, PersonaMood.Speed.DAYS)
        memory.updateMood { listOf(bored, faded, his) }
        // As she set them: nothing is scored or changed by the reading.
        assertEquals(setOf(bored, his), engine.streamFeelings(now).toSet())
        assertEquals(listOf(bored, faded, his), memory.mood())
        // Where a host could read her prompt, a feeling that can be about him is not shown, so no change of it is told either.
        configure { hosted(it) }
        assertEquals(listOf(bored), engine.streamFeelings(now))
    }

    @Test
    fun `a page of her own files is picked for his newest words, once, and never where her library is switched off`() = runBlocking {
        assumeTrue("her library is not in this checkout", library.shelf().pages.isNotEmpty())
        val asked = listOf("is that ring in your navel a real piercing")
        val page = engine.streamPage(asked, null, emptySet())
        assertNotNull(page)
        page!!
        // The page as her prompt writes one: its label on it, and her files' own words under it.
        assertTrue(page.text, page.text.startsWith("[${page.label}]\n"))
        assertTrue(page.text, page.text.contains("navel", ignoreCase = true) || page.text.contains("piercing", ignoreCase = true))
        assertFalse(page.text.contains("==="))
        assertFalse(page.text.contains("{{owner"))
        // In front of her already: the next page that fits, or none; never the same one.
        val next = engine.streamPage(asked, null, setOf(page.label))
        assertTrue(next == null || next.label != page.label)
        // Her own last line can add weight to a page, never bring one in alone.
        assertNull(engine.streamPage(emptyList(), "is that ring in your navel a real piercing", emptySet()))
        assertNull(engine.streamPage(listOf("ok"), null, emptySet()))
        // The start of her stream says which pages it shows, by the labels on them.
        val rows = listOf(
            com.opendroid.ai.data.models.ChatMessage(id = "m1", text = asked.single(), sender = com.opendroid.ai.data.models.ChatMessage.Sender.USER, timestamp = now - 1_000)
        )
        val start = engine.streamPrompt("", rows, now)
        assertTrue(start.shownPages.contains(page.label))
        start.shownPages.forEach { assertTrue(it, start.text.contains("[$it]\n")) }
        assertNull(engine.streamPage(asked, null, start.shownPages)?.takeIf { it.label in start.shownPages })
        // He switched her library off: no page in the start, and none in a beat.
        configure { it.copy(personaLibraryChars = 0) }
        assertNull(engine.streamPage(asked, null, emptySet()))
        assertTrue(engine.streamPrompt("", rows, now).shownPages.isEmpty())
    }
}
