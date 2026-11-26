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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Her own mind as her engine keeps it (gate check 9): an opinion moved to her archive when the
 * notebook was full comes back in front of her when its subject does, on the old reply path and in a
 * beat of her stream; what she thought before stands under an opinion she changed; her recall
 * reaches her archive; a rehearsal gets a frozen copy, never her live notebook. The engine as the
 * app builds it, on a private route; no model is called by any of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class HerOwnMindEngineTest {

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val now = 1_800_000_000_000L

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory get() = File(context.filesDir, "persona")

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var memory: PersonaMemory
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
        engine = PersonaEngine(
            store = store,
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = PersonaPictures(context),
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = testThoughts(directory)
        )
        engine.clock = { now }
        runBlocking {
            settings.updateConfig {
                it.copy(
                    routePolicy = RoutePolicy.ANY, activeProvider = custom, selectedModels = mapOf(custom to "her-model"),
                    customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"), personaLibraryChars = 0
                )
            }
            // Her notebook has had its start: no starting notes come in over what each test writes.
            memory.markStarted()
        }
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    private suspend fun config(): LLMConfig = settings.llmConfig.first()

    /** An opinion of hers, then a notebook so full that it is moved to her archive for room, as the notebook moves the oldest. */
    private suspend fun moveForRoom(opinion: Note) {
        memory.apply(listOf(opinion))
        Thread.sleep(5)
        val about = (1..PersonaNotes.MAX_TOTAL_NOTES).map { Note(Kind.USER, "fact-$it", "he said thing number $it") }
        val others = (1..PersonaNotes.MIN_THREADS_AND_OPINIONS).map { Note(Kind.OPINION, "view-$it", "a view on number $it") }
        memory.apply(about + others)
        assertTrue(memory.notes().none { it.storageKey == opinion.storageKey })
    }

    private val zero = Note(Kind.OPINION, "strong-zero", "strong zero grapefruit is the only can worth buying")

    @Test
    fun `an opinion moved to her archive for room comes back on her reply page when his words touch it, and not on the next page too`() = runBlocking {
        moveForRoom(zero)
        assertEquals(listOf(zero.storageKey), memory.waitingForRoom().map { it.note.storageKey })
        val cues = listOf(PersonaLibraryText.Cue("you still drink strong zero grapefruit?", 1.0))
        val page = engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false, cues = cues, nowMillis = now)
        assertTrue(page, page.contains(PersonaNotes.BACK_HEADING + "\n- strong zero grapefruit is the only can worth buying (written "))
        assertTrue(page, page.contains(", from your archive)"))
        // The very next page does not bring it back again; the one after may.
        val next = engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false, cues = cues, nowMillis = now)
        assertFalse(next.contains(PersonaNotes.BACK_HEADING))
        val third = engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false, cues = cues, nowMillis = now)
        assertTrue(third.contains(PersonaNotes.BACK_HEADING))
        // Talk that does not touch it does not bring it.
        val other = engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false, cues = listOf(PersonaLibraryText.Cue("the weather in osaka", 1.0)), nowMillis = now)
        assertFalse(other.contains(PersonaNotes.BACK_HEADING))
        // Nothing of it was written back: it waits in her archive still.
        assertTrue(memory.notes().none { it.storageKey == zero.storageKey })
    }

    @Test
    fun `in a beat her live notes and her archive's that fit his words come up, a few at most, and not in the beat right after`() = runBlocking {
        moveForRoom(zero)
        memory.apply(listOf(Note(Kind.ME, "karaoke", "karaoke with eurobeat beats any club")))
        val his = listOf("strong zero grapefruit at karaoke later?")
        val notes = engine.streamNotes(his, null, shown = emptySet(), before = emptySet(), nowMillis = now)
        assertNotNull(notes)
        notes!!
        assertTrue(notes.text, notes.text.startsWith(PersonaNotes.BEAT_HEADING))
        assertTrue(notes.text, notes.text.contains("- opinion | strong-zero | strong zero grapefruit is the only can worth buying (written "))
        assertTrue(notes.text, notes.text.contains("- me | karaoke | karaoke with eurobeat beats any club"))
        assertTrue(notes.keys.contains(zero.storageKey))
        // What the beat before brought up does not come up in the next one; what the start shows does not either.
        assertNull(engine.streamNotes(his, null, shown = emptySet(), before = notes.keys, nowMillis = now))
        val shownAtStart = Note(Kind.ME, "karaoke", "x").storageKey
        val withoutStart = engine.streamNotes(his, null, shown = setOf(shownAtStart), before = emptySet(), nowMillis = now)!!
        assertFalse(withoutStart.text.contains("me | karaoke"))
        // Her own line adds to his words; nothing at all is no beat of notes.
        assertNull(engine.streamNotes(emptyList(), null, shown = emptySet(), before = emptySet(), nowMillis = now))
    }

    @Test
    fun `under an opinion she changed stands what she thought before, and a reworded one has nothing under it`() = runBlocking {
        val miku = Note(Kind.OPINION, "miku", "a singing girl who never gets tired is a little funny and a little rude to me")
        memory.apply(listOf(miku))
        Thread.sleep(5)
        // Worded again: the same view.
        memory.apply(listOf(miku.copy(text = "a singing girl who never gets tired: a little funny, a little rude to me")))
        assertTrue(memory.pasts().isEmpty())
        Thread.sleep(5)
        // Another view, with why.
        memory.apply(listOf(miku.copy(text = "miku live is actually good | because nene took me to one")))
        val pasts = memory.pasts()[miku.storageKey]!!
        assertEquals(listOf("a singing girl who never gets tired: a little funny, a little rude to me"), pasts.map { it.text })
        assertTrue(pasts.single().fromMillis < pasts.single().toMillis)
        val page = engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false, nowMillis = System.currentTimeMillis())
        assertTrue(page, page.contains("- miku live is actually good | because nene took me to one (written just now)\n  before: a singing girl who never gets tired: a little funny, a little rude to me ("))
        // Every wording is still in her archive: nothing was deleted for it.
        assertEquals(2, memory.archiveCount())
    }

    @Test
    fun `an opinion she changed that left her notebook for room comes back with what she thought before`() = runBlocking {
        val miku = Note(Kind.OPINION, "miku", "dasai")
        memory.apply(listOf(miku))
        Thread.sleep(5)
        moveForRoom(miku.copy(text = "ii jan live | because nene took me"))
        val cue = "miku is on tv again"
        val notes = engine.streamNotes(listOf(cue), null, shown = emptySet(), before = emptySet(), nowMillis = now)!!
        assertTrue(notes.text, notes.text.contains("- opinion | miku | ii jan live | because nene took me (written "))
        assertTrue(notes.text, notes.text.contains(", from your archive)\n  before: dasai ("))
        val page = engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = false, cues = listOf(PersonaLibraryText.Cue(cue, 1.0)), nowMillis = now)
        assertTrue(page, page.contains("- ii jan live | because nene took me (written "))
        assertTrue(page, page.contains(", from your archive)\n  before: dasai ("))
    }

    @Test
    fun `her recall reaches what is in her archive, and says so`() = runBlocking {
        moveForRoom(zero)
        val found = engine.recall("strong zero grapefruit", now)
        assertTrue(found.toString(), found.any { it.startsWith("your note, from your archive (written ") && it.contains("strong zero grapefruit is the only can worth buying") })
    }

    @Test
    fun `her recall reaches a wonder of hers that moved to her archive`() = runBlocking {
        val wondered = com.opendroid.ai.core.life.Wonders.Wonder("which host club does momo owe and how much", now - 8 * 86_400_000L)
        val withLife = PersonaEngine(
            store = PersonaStore(context),
            memory = memory,
            library = PersonaLibrary(context),
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = PersonaPictures(context),
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = testThoughts(directory),
            ownLife = object : com.opendroid.ai.core.life.OwnLifeLink by com.opendroid.ai.core.life.OwnLifeLink.NONE {
                override suspend fun archivedWonders() = listOf(wondered)
            }
        )
        withLife.clock = { now }
        val found = withLife.recall("momo host club", now)
        assertTrue(found.toString(), found.any { it.startsWith("your wonder, from your archive (written ") && it.contains("which host club does momo owe") })
    }

    @Test
    fun `a rehearsal gets a frozen copy of a few of her opinions, never her live notebook`() = runBlocking {
        memory.apply((1..8).map { Note(Kind.OPINION, "view-$it", "a view on number $it") } + Note(Kind.USER, "bees", "he keeps bees"))
        val copy = engine.rehearsalCopy(config())
        assertEquals(com.opendroid.ai.core.persona.measure.PushbackRun.FROZEN_NOTES, copy.opinions.size)
        assertTrue(copy.opinions.all { it.kind == Kind.OPINION })
        assertEquals("You are Yume. {{owner}} built you.", copy.card.trim())
        // A copy: what she writes after it does not reach it, and nothing of it is written back.
        val before = copy.opinions.toList()
        memory.apply(listOf(Note(Kind.OPINION, "view-1", "changed since")))
        assertEquals(before, copy.opinions)
        // Where a host could read it, no note that can be about him goes.
        settings.updateConfig { it.copy(customEndpoints = mapOf(custom to "https://api.example.com/v1"), privateMode = true) }
        assertTrue(engine.rehearsalCopy(config()).opinions.isEmpty())
    }
}
