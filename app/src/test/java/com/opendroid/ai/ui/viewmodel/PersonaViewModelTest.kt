package com.opendroid.ai.ui.viewmodel

import android.app.Application
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.persona.PersonaLibrary
import com.opendroid.ai.core.persona.PersonaMemory
import com.opendroid.ai.core.persona.PersonaNotes
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaStore
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.dao.MemoryDao
import com.opendroid.ai.data.db.entities.MemoryEntity
import com.opendroid.ai.data.repository.MemoryRepository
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * The card screen's model: an edit that cannot be written is reported and not lost, a
 * saved edit on an older built-in card is pointed out with its two choices, and her
 * notebook can be copied whole and emptied only on purpose.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaViewModelTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory get() = File(context.filesDir, "persona")
    private lateinit var database: OpenDroidDatabase
    private lateinit var memory: PersonaMemory

    private fun store(builtIn: String) = PersonaStore(context) { path -> if (path.endsWith("card.md")) builtIn else "" }

    private fun viewModel(store: PersonaStore): PersonaViewModel =
        PersonaViewModel(store, memory, PersonaLibrary(context), thoughts, ownLife, presence).also { model -> await("the card to load") { !model.isLoading } }

    // The door into her mind, as the app holds it: no mind of hers runs unless a test attaches one.
    private val presence = com.opendroid.ai.core.mind.MindPresence()

    // Her own life: the ledger, the log, what she does now and her wonders, in her directory, on the test's clock.
    @Volatile private var lifeConfig = com.opendroid.ai.data.models.LLMConfig(personaCheckInsEnabled = true, personaOwnLife = true)
    private val ledger by lazy { com.opendroid.ai.core.life.OwnLedger({ File(directory, "own_ledger.json") }, { now }) }
    private val herLog by lazy { com.opendroid.ai.core.life.HerLog({ File(directory, "her_log.json") }, { now }) }
    private val herNow = com.opendroid.ai.core.life.HerNow()
    private val wonders by lazy { com.opendroid.ai.core.life.Wonders({ directory }, com.opendroid.ai.core.persona.TestThoughtsCipher()) }
    private val ownLife by lazy { com.opendroid.ai.core.life.OwnLifeStatus({ lifeConfig }, ledger, herLog, herNow, wonders) }

    // Her thoughts, sealed with a key that lives in the test.
    private val thoughts by lazy { com.opendroid.ai.core.persona.testThoughts(directory) }

    // The model reads and writes off the main thread and shows the result on the paused main looper.
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            assertTrue("Timed out waiting for $what", System.currentTimeMillis() < deadline)
            Thread.sleep(5)
        }
    }

    @Before
    fun setUp() {
        directory.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memory = PersonaMemory(
            MemoryRepository(
                memoryDao = database.memoryDao(),
                taskHistoryDao = database.taskHistoryDao(),
                macroDao = database.macroDao()
            )
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a save that cannot be written says so, keeps what he typed and does not leave the screen`() {
        val model = viewModel(store("You are Yume.\n"))
        model.onTextChange("You are Yume, and you keep bees.")
        // Storage that cannot take the file: something stands where its directory should be.
        directory.parentFile!!.mkdirs()
        directory.writeText("in the way")
        var left = false

        model.save(then = { left = true })
        await("the failed save to be reported") { model.cardError.isNotEmpty() }

        assertTrue(model.cardError.contains("could not be saved"))
        assertEquals("You are Yume, and you keep bees.", model.cardText)
        assertTrue(model.hasUnsavedChanges)
        assertFalse(model.usesSavedEdit)
        assertFalse(left)
    }

    @Test
    fun `a save that went through shows what is stored, and only then lets him leave`() {
        val model = viewModel(store("You are Yume.\n"))
        model.onTextChange("You are Yume, and you keep bees.")
        var left = false

        model.save(then = { left = true })
        await("the save") { left }

        assertEquals("You are Yume, and you keep bees.\n", model.cardText)
        assertTrue(model.usesSavedEdit)
        assertFalse(model.hasUnsavedChanges)
        assertEquals("", model.cardError)
        assertEquals(CardEditNotice.NONE, model.editNotice)
    }

    @Test
    fun `an edit that stands on an older built-in card is pointed out, and keeping it settles the notice`() {
        store("You are Yume.\n").saveCard("You are Yume, and you keep bees.")

        val updated = store("You are Yume. You say what you want.\n")
        val model = viewModel(updated)
        assertEquals(CardEditNotice.BUILT_IN_CHANGED, model.editNotice)
        assertEquals("You are Yume, and you keep bees.\n", model.cardText)

        // He is in the middle of typing when he answers the notice: his typing stays.
        model.onTextChange("You are Yume, and you keep bees and chickens.")
        model.keepEdit()
        await("the choice to be stored") { model.editNotice == CardEditNotice.NONE }
        assertEquals("You are Yume, and you keep bees and chickens.", model.cardText)
        assertTrue(model.hasUnsavedChanges)
        assertTrue(model.usesSavedEdit)
        // The next start does not ask again.
        assertEquals(CardEditNotice.NONE, viewModel(store("You are Yume. You say what you want.\n")).editNotice)
    }

    @Test
    fun `using the new built-in card removes the edit`() {
        store("You are Yume.\n").saveCard("You are Yume, and you keep bees.")
        val model = viewModel(store("You are Yume. You say what you want.\n"))

        model.restoreBundled()
        await("the edit to be removed") { !model.usesSavedEdit }

        assertEquals("You are Yume. You say what you want.\n", model.cardText)
        assertEquals(CardEditNotice.NONE, model.editNotice)
        assertFalse(File(directory, "card.md").exists())
    }

    @Test
    fun `her notebook is copied whole, in the form the hand-over field takes, and the screen says how it is moved`() {
        runBlocking {
            memory.apply(
                listOf(
                    Note(Kind.USER, "bees", "he keeps bees"),
                    Note(Kind.ME, "soda", "melon soda is mine"),
                    Note(Kind.THREAD, "tab", "street story: the tab is paid | closed")
                )
            )
        }
        val model = viewModel(store("You are Yume.\n"))
        var copied: String? = null

        model.copyNotebook { copied = it }
        await("the notebook to be copied") { copied != null }

        assertEquals(
            "user | bees | he keeps bees\nme | soda | melon soda is mine\nthread | tab | street story: the tab is paid | closed",
            copied
        )
        assertTrue(model.notesStatus.startsWith("Copied 3 notes."))
        assertTrue(model.notesStatus.contains("that is how her notebook is moved"))
        // What was copied is exactly what another install takes in.
        assertEquals(3, PersonaNotes.parse(copied!!).size)
    }

    private val startingNotes = listOf(
        Note(Kind.REL, "stage", "at ease, not romance"),
        Note(Kind.THREAD, "boots", "street story: saving for the boots | open")
    )

    @Test
    fun `a notebook that is moved says it has had its start, and is not given the starting notes again`() {
        // The old phone: the starting notes were written long ago, and she closed one and wrote more.
        runBlocking {
            memory.seedIfNeeded(startingNotes)
            memory.apply(
                listOf(
                    Note(Kind.THREAD, "boots", "street story: got the boots | closed"),
                    Note(Kind.USER, "bees", "he keeps bees")
                )
            )
        }
        var copied: String? = null
        val old = viewModel(store("You are Yume.\n"))
        old.copyNotebook { copied = it }
        await("the notebook to be copied") { copied != null }
        assertEquals(PersonaNotes.STARTED_MARK, copied!!.lines().first())
        assertEquals(3, PersonaNotes.parse(copied!!).size)
        assertTrue(old.notesStatus.startsWith("Copied 3 notes."))

        // The new phone: an empty notebook, and the copied lines are pasted and added.
        database.close()
        setUp()
        val model = viewModel(store("You are Yume.\n"))
        model.onNotesDraftChange(copied!!)
        model.giveNotes()
        await("the hand-over") { model.notesStatus.isNotEmpty() }
        // The first line is no note and is not counted as one that did not fit.
        assertEquals("Added 3. They are in her notebook now.", model.notesStatus)

        // Her first reply there: the starting notes are not written in again.
        runBlocking {
            memory.seedIfNeeded(startingNotes + Note(Kind.OPINION, "hosts", "hosts are scammers with good hair"))
            assertEquals(listOf("bees", "boots", "stage"), memory.notes().map { it.key })
            assertEquals("street story: got the boots | closed", memory.notes().single { it.key == "boots" }.text)
        }
    }

    // A starting note as an older build wrote it, as this build has it, and the file of its earlier wordings.
    private val oldVoice = Note(Kind.THREAD, "own-voice", "i want my own voice; it does not exist yet | open")
    private val voice = Note(Kind.THREAD, "own-voice", "my own voice speaks my lines on the phone now; only a first build | open")
    private val oldBoots = Note(Kind.THREAD, "boots", "street story: saving for the boots, 13,000 short | open")
    private val thisBuild = listOf(Note(Kind.REL, "stage", "at ease, not romance"), oldBoots.copy(text = "street story: saving for the boots | open"), voice)

    /** The store of a build that ships [thisBuild] and the earlier wordings of its starting notes. */
    private fun storeWithEarlierWordings() = PersonaStore(context) { path ->
        when {
            path.endsWith("card.md") -> "You are Yume.\n"
            path.endsWith("seed_notes.txt") -> thisBuild.joinToString("\n") { it.toLine() }
            path.endsWith("seed_notes.previous.txt") -> "# earlier wordings\n${oldVoice.toLine()}\n${oldBoots.toLine()}"
            else -> ""
        }
    }

    @Test
    fun `a notebook handed over from a phone with an older build gets this build's wording of what she never rewrote, and keeps what she did`() {
        // The old phone, on an older build: its starting notes, and she rewrote one.
        runBlocking {
            memory.seedIfNeeded(listOf(Note(Kind.REL, "stage", "at ease, not romance"), oldBoots, oldVoice))
            memory.apply(listOf(Note(Kind.THREAD, "boots", "street story: got the boots, gold buckle and all | closed")))
        }
        var copied: String? = null
        viewModel(store("You are Yume.\n")).copyNotebook { copied = it }
        await("the notebook to be copied") { copied != null }

        // Handed over before her first reply on the new phone, and after it: there her first
        // reply wrote this build's starting notes and looked them over already.
        for (repliedFirst in listOf(false, true)) {
            database.close()
            setUp()
            val store = storeWithEarlierWordings()
            if (repliedFirst) runBlocking {
                memory.seedIfNeeded(store.seedNotes())
                assertEquals(0, memory.refreshStartingNotes(store.seedNotes(), store.previousSeedNotes()))
            }
            val model = viewModel(store)
            model.onNotesDraftChange(copied!!)
            model.giveNotes()
            await("the hand-over") { model.notesStatus.isNotEmpty() }

            runBlocking {
                val stored = memory.notes().associate { it.key to it.text }
                assertEquals("$repliedFirst", voice.text, stored["own-voice"])
                assertEquals("$repliedFirst", "street story: got the boots, gold buckle and all | closed", stored["boots"])
                // Her next start there changes nothing more, and writes no starting note in.
                memory.seedIfNeeded(store.seedNotes())
                assertEquals(0, memory.refreshStartingNotes(store.seedNotes(), store.previousSeedNotes()))
                assertEquals(stored, memory.notes().associate { it.key to it.text })
            }
        }
    }

    @Test
    fun `her first start on the new phone, coming once the handed-over lines are in, writes back no starting note she let go`() {
        // The old phone: its starting notes, one of them she let go, and one note of her own.
        runBlocking {
            memory.seedIfNeeded(startingNotes)
            memory.fade(listOf(startingNotes.single { it.key == "boots" }.storageKey))
            memory.apply(listOf(Note(Kind.USER, "bees", "he keeps bees")))
        }
        var copied: String? = null
        viewModel(store("You are Yume.\n")).copyNotebook { copied = it }
        await("the notebook to be copied") { copied != null }

        // The new phone, where she has not had her start yet. Her first reply there starts
        // her notebook just as the hand-over is recorded, its lines all in by then.
        database.close()
        setUp()
        val rows = database.memoryDao()
        var startCame = false
        lateinit var persona: PersonaMemory
        val hooked = object : MemoryDao by rows {
            override suspend fun insertOrUpdateMemory(memory: MemoryEntity) {
                if (memory.key == "yume.meta.seedversion" && !startCame) {
                    startCame = true
                    persona.seedIfNeeded(startingNotes)
                }
                rows.insertOrUpdateMemory(memory)
            }
        }
        persona = PersonaMemory(MemoryRepository(memoryDao = hooked, taskHistoryDao = database.taskHistoryDao(), macroDao = database.macroDao()))
        memory = persona
        val model = viewModel(store("You are Yume.\n"))
        model.onNotesDraftChange(copied!!)
        model.giveNotes()
        await("the hand-over") { model.notesStatus.isNotEmpty() }

        assertTrue(startCame)
        runBlocking {
            assertEquals(setOf("bees", "stage"), memory.notes().map { it.key }.toSet())
            assertTrue(memory.isStarted())
        }
    }

    @Test
    fun `notes typed in by hand do not stop the starting notes from being written`() {
        val model = viewModel(store("You are Yume.\n"))
        model.onNotesDraftChange("user | bees | he keeps bees")
        model.giveNotes()
        await("the hand-over") { model.notesStatus.isNotEmpty() }

        runBlocking {
            assertFalse(memory.isStarted())
            memory.seedIfNeeded(startingNotes)
            assertEquals(setOf("bees", "boots", "stage"), memory.notes().map { it.key }.toSet())
        }
    }

    @Test
    fun `the screen is told how many thoughts she keeps and since when, and nothing of what they say`() {
        runBlocking {
            thoughts.keep("he keeps bees. i like that and will not say it", atMillis = 1_700_000_000_000)
            thoughts.keep("the neon is on again", atMillis = 1_700_003_600_000)
        }
        val model = viewModel(store("You are Yume.\n"))
        assertEquals("", model.thoughtsLine)

        model.loadThoughtsCount()
        await("the count to be shown") { model.thoughtsLine.isNotEmpty() }

        assertTrue(model.thoughtsLine, model.thoughtsLine.startsWith("She has kept 2 thoughts of her own on this phone, the oldest from 1"))
        // Nothing the model holds for the screen carries a word of them.
        for (shown in listOf(model.thoughtsLine, model.thoughtsStatus, model.notesStatus, model.notesDraft, model.cardText)) {
            for (word in listOf("bees", "neon", "like")) assertFalse(word, shown.contains(word))
        }
    }

    @Test
    fun `emptying her private thoughts deletes them unseen and says how many there were`() {
        runBlocking {
            thoughts.keep("he keeps bees. i like that and will not say it", atMillis = 1_700_000_000_000)
            thoughts.keep("the neon is on again", atMillis = 1_700_003_600_000)
            memory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        }
        val model = viewModel(store("You are Yume.\n"))

        model.emptyThoughts()
        await("her thoughts to be emptied") { model.thoughtsStatus.isNotEmpty() }

        assertEquals("Her private thoughts are deleted: 2 of them. None was shown.", model.thoughtsStatus)
        assertEquals("She has kept no thoughts of her own on this phone.", model.thoughtsLine)
        assertEquals(0, runBlocking { thoughts.summary() }.count)
        assertFalse(File(directory, "thoughts.sealed").exists())
        // Her notebook is another thing and is not touched.
        assertEquals(1, runBlocking { memory.notes() }.size)

        // Emptying what is empty says so.
        val again = viewModel(store("You are Yume.\n"))
        again.emptyThoughts()
        await("the second emptying") { again.thoughtsStatus.isNotEmpty() }
        assertEquals("There were no thoughts of hers to delete.", again.thoughtsStatus)
    }

    @Test
    fun `copying her notebook takes none of her thoughts along`() {
        runBlocking {
            thoughts.keep("he keeps bees. i like that and will not say it", atMillis = 1_700_000_000_000)
            memory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        }
        val model = viewModel(store("You are Yume.\n"))
        var copied: String? = null

        model.copyNotebook { copied = it }
        await("the notebook to be copied") { copied != null }

        assertEquals("me | soda | melon soda is mine", copied)
    }

    @Test
    fun `an empty notebook copies nothing and says so`() {
        val model = viewModel(store("You are Yume.\n"))
        var copied: String? = null
        model.copyNotebook { copied = it }
        await("the answer") { model.notesStatus.isNotEmpty() }
        assertEquals(null, copied)
        assertEquals("Her notebook is empty. Nothing was copied.", model.notesStatus)
    }

    @Test
    fun `emptying her notebook deletes her notes and says how many`() {
        runBlocking {
            memory.seedIfNeeded(listOf(Note(Kind.REL, "stage", "at ease"), Note(Kind.USER, "bees", "he keeps bees")))
        }
        val model = viewModel(store("You are Yume.\n"))

        model.emptyNotebook()
        await("the notebook to be emptied") { model.notesStatus.isNotEmpty() }

        assertTrue(model.notesStatus.contains("2 notes were deleted"))
        assertTrue(model.notesStatus.contains("The starting notes are not written again"))
        runBlocking {
            assertTrue(memory.notes().isEmpty())
            memory.seedIfNeeded(listOf(Note(Kind.REL, "stage", "at ease")))
            assertTrue(memory.notes().isEmpty())
        }
    }

    @Test
    fun `emptying her notebook says how many archived notes went with it`() {
        runBlocking {
            memory.apply(listOf(Note(Kind.ME, "hair", "black"), Note(Kind.OPINION, "hosts", "hosts are scammers")))
            memory.apply(listOf(Note(Kind.ME, "hair", "red")))
            memory.fade(listOf("yume.opinion.hosts"))
        }
        val model = viewModel(store("You are Yume.\n"))

        model.emptyNotebook()
        await("the notebook to be emptied") { model.notesStatus.isNotEmpty() }

        assertEquals(
            "Her notebook is empty now: 1 note was deleted. 2 archived notes went with it. The starting notes are not written again.",
            model.notesStatus
        )
        assertEquals(0, runBlocking { memory.archiveCount() })
        assertEquals("Her notebook was empty already.", emptiedLine(0, 0))
        assertEquals("Her notebook is empty now: 3 notes were deleted. The starting notes are not written again.", emptiedLine(3, 0))
        assertEquals("Her notebook is empty now: it held no notes, but 1 archived note was deleted. The starting notes are not written again.", emptiedLine(0, 1))
        assertEquals("Her notebook is empty now: it held no notes, but 4 archived notes were deleted. The starting notes are not written again.", emptiedLine(0, 4))
    }

    @Test
    fun `before her notebook is emptied he is told that her archive and how she feels go too, and how many archived notes there are`() {
        runBlocking {
            memory.apply(listOf(Note(Kind.ME, "hair", "black"), Note(Kind.OPINION, "hosts", "hosts are scammers")))
            memory.apply(listOf(Note(Kind.ME, "hair", "red")))
            memory.fade(listOf("yume.opinion.hosts"))
        }
        val model = viewModel(store("You are Yume.\n"))
        assertNull(model.archivedCount)
        model.loadArchiveCount()
        await("the archive to be counted") { model.archivedCount != null }
        assertEquals(2, model.archivedCount)
        val asked = com.opendroid.ai.ui.screens.emptyNotebookConfirm(model.archivedCount)
        assertTrue(asked, asked.contains("Her archive goes too (the old text of notes she wrote over, and the notes she let go: 2 now), and so does how she feels."))
        assertTrue(asked, asked.contains("Copying the notebook does not take the archive along"))
        assertTrue(com.opendroid.ai.ui.screens.emptyNotebookConfirm(null).contains("and the notes she let go), and so does"))
        assertTrue(com.opendroid.ai.ui.screens.emptyNotebookConfirm(1).contains("the notes she let go: 1 now)"))
    }

    @Test
    fun `what is said after a hand-over names the lines that are no notes and the notes that were cut`() {
        val short = Note(Kind.ME, "soda", "melon soda is mine")
        assertEquals("Added 1. They are in her notebook now.", notesStatusFor(1, listOf(short), emptyList()))
        assertEquals("Nothing added. Each line has to read: kind | key | note", notesStatusFor(2, emptyList(), listOf("a", "b")))

        // A note of 230 characters is added whole, so "added" is all there is to say about it.
        val whole = PersonaNotes.read("user | story | " + "he told the swarm story again ".repeat(8))
        assertTrue(whole.shortened.isEmpty())
        assertEquals("Added 2. They are in her notebook now.", notesStatusFor(2, listOf(short) + whole.notes, emptyList(), whole.shortened.size))
        // One that is too long even for that is cut: he is told, not left to think all of it is there.
        val cut = PersonaNotes.read("user | story | " + "he told the swarm story again ".repeat(16))
        assertEquals(1, cut.shortened.size)
        assertEquals(
            "Added 2. They are in her notebook now. 1 note was longer than 400 characters and was cut there; it is marked [cut].",
            notesStatusFor(2, listOf(short) + cut.notes, emptyList(), cut.shortened.size)
        )
        val two = cut.notes + cut.notes.map { it.copy(key = "story-2") }
        assertTrue(notesStatusFor(2, two, emptyList(), shortened = 2).endsWith("2 notes were longer than 400 characters and were cut there; they are marked [cut]."))
        // "Marked", not "ends in": a thread keeps its status behind the mark.
        assertTrue(cut.notes.single().text.endsWith("[cut]"))
        assertTrue(PersonaNotes.read("thread | swarm | " + "he told the swarm story again ".repeat(16) + "| closed").shortened.single().text.endsWith("[cut] | closed"))
        // A note that carries the mark of a cut made long ago is added as it is, and nothing is said about a cut.
        assertEquals("Added 2. They are in her notebook now.", notesStatusFor(2, listOf(short) + cut.notes, emptyList()))

        // Up to three lines are named, a long one in short.
        val notRead = listOf("mood | x1 | not a kind", "just a sentence", "user | bees", "rel", "x".repeat(90))
        assertEquals(
            "Added 1 of 6 lines. The rest did not fit the form: \"mood | x1 | not a kind\"; \"just a sentence\"; \"user | bees\" and 2 more.",
            notesStatusFor(6, listOf(short), notRead)
        )
        assertTrue(notesStatusFor(2, listOf(short), listOf("x".repeat(90))).contains("\"" + "x".repeat(60) + "...\"."))
    }

    @Test
    fun `a line of his that is too long or has an untidy key is added, and he is told what was cut`() {
        val model = viewModel(store("You are Yume.\n"))
        val long = "he told the swarm story again ".repeat(16).trim()
        model.onNotesDraftChange("user | Dad's job | his dad drives a truck\nthread | swarm | $long | closed")

        model.giveNotes()
        await("the hand-over") { model.notesStatus.isNotEmpty() }

        assertEquals(
            "Added 2. They are in her notebook now. 1 note was longer than 400 characters and was cut there; it is marked [cut].",
            model.notesStatus
        )
        runBlocking {
            val notes = memory.notes().associateBy { it.key }
            assertEquals("his dad drives a truck", notes.getValue("dads-job").text)
            // The thread he handed her as closed is still closed.
            assertTrue(notes.getValue("swarm").isClosedThread)
            assertTrue(notes.getValue("swarm").text.endsWith("[cut] | closed"))
        }
    }

    @Test
    fun `a notebook that is moved to another phone is not said to have been cut there because a note was cut long ago`() {
        // A pass once cut this thread. "Copy her notebook" writes it as it is stored, mark and all.
        runBlocking { memory.apply(PersonaNotes.parse("thread | swarm | " + "he told the swarm story again ".repeat(16) + "| closed\nme | soda | melon soda is mine")) }
        val old = viewModel(store("You are Yume.\n"))
        var copied = ""
        old.copyNotebook { copied = it }
        await("the copy") { copied.isNotEmpty() }
        assertTrue(copied.contains("[cut] | closed"))
        runBlocking { memory.empty() }

        val model = viewModel(store("You are Yume.\n"))
        model.onNotesDraftChange(copied)
        model.giveNotes()
        await("the hand-over") { model.notesStatus.isNotEmpty() }

        // Nothing was cut by this hand-over, so nothing is said to have been.
        assertEquals("Added 2. They are in her notebook now.", model.notesStatus)
        assertTrue(runBlocking { memory.notes() }.single { it.key == "swarm" }.text.endsWith("[cut] | closed"))
    }

    @Test
    fun `a note about herself can be handed to her like any other`() {
        val model = viewModel(store("You are Yume.\n"))
        model.onNotesDraftChange("me | soda | melon soda is mine\nmood | x1 | not a kind she has")

        model.giveNotes()
        await("the hand-over") { model.notesStatus.isNotEmpty() }

        // The line that is not a note is named, so that he does not believe she has it.
        assertEquals(
            "Added 1 of 2 lines. The rest did not fit the form: \"mood | x1 | not a kind she has\".",
            model.notesStatus
        )
        runBlocking { assertEquals(listOf(Note(Kind.ME, "soda", "melon soda is mine")), memory.notes()) }
    }

    // ── Her own time, in times and counts ────────────────────────────────────────────

    private val minute = 60_000L
    private val hour = 60 * minute
    private val utc: java.util.TimeZone = java.util.TimeZone.getTimeZone("UTC")

    /** 2026-11-17 22:10:00 UTC. */
    private val now = java.util.Calendar.getInstance(utc).apply {
        clear()
        set(2026, java.util.Calendar.NOVEMBER, 17, 22, 10, 0)
    }.timeInMillis

    private fun lines(state: PersonaOwnTime.State, at: Long = now) =
        ownTimeStatusLines(state, at, utc, java.util.Locale.ENGLISH)

    @Test
    fun `the own-time card says when her last moment was, what it came to, and when the next is due`() {
        val said = PersonaOwnTime.State(
            on = true, wake = PersonaOwnTime.Wake.At(now + 40 * minute), why = PersonaOwnTime.Why.ASKED,
            moments = listOf(now - 5 * hour, now - 20 * minute), lastAtMillis = now - 20 * minute, lastDid = PersonaOwnTime.Did.SAID
        )
        assertEquals(
            listOf(
                "Last moment: 17 Nov, 21:50 (20 min ago). She wrote to you.",
                "Moments in the last 24 hours: 2.",
                "Next moment: about 17 Nov, 22:50 (in 40 min)."
            ),
            lines(said)
        )
        assertTrue(lines(said.copy(lastDid = PersonaOwnTime.Did.KEPT))[0].endsWith("She kept it to herself."))
        assertTrue(lines(said.copy(lastDid = PersonaOwnTime.Did.PASSED))[0].endsWith("She let it pass."))
        // A moment older than a day is not counted among the day's.
        assertEquals("Moments in the last 24 hours: 1.", lines(said.copy(moments = listOf(now - 25 * hour, now - 20 * minute)))[1])
        // The next one, however it stands.
        assertEquals("Next moment: due now. It comes when the phone gets to it.", lines(said.copy(wake = PersonaOwnTime.Wake.At(now - minute)))[2])
        assertEquals(
            "Next moment: the usual gap after your next message reaches her. She asked to wait for you.",
            lines(said.copy(wake = PersonaOwnTime.Wake.WhenHeWrites))[2]
        )
        assertEquals(
            "Next moment: none set yet. The first comes 20 min after your first message reaches her.",
            lines(PersonaOwnTime.State(on = true))[2]
        )
        assertEquals("She has had no moment of her own yet.", lines(PersonaOwnTime.State(on = true))[0])
        // Off, nothing is said to be due.
        val off = lines(said.copy(on = false))
        assertEquals(3, off.size)
        assertTrue(off[2].startsWith("Her own time is not running now"))
        assertFalse(off.any { it.startsWith("Next moment") })
    }

    @Test
    fun `the own-time card tells a failed attempt from a quiet moment, and says until when she sleeps`() {
        val awake = PersonaOwnTime.State(
            on = true, wake = PersonaOwnTime.Wake.At(now + 15 * minute), lastAtMillis = now - 3 * hour, lastDid = PersonaOwnTime.Did.KEPT
        )
        assertFalse(lines(awake).any { it.contains("did not come about") })
        assertEquals("The last attempt did not come about. The app tries again later.", lines(awake.copy(failures = 1)).last())
        assertEquals(
            "The last 3 attempts in a row did not come about. Each new try waits longer, up to 6 h.",
            lines(awake.copy(failures = 3)).last()
        )
        // Asleep: until when, and no moment is said to be due in between.
        val asleep = awake.copy(asleepSince = now - hour, sleepUntil = now + 6 * hour, wake = PersonaOwnTime.Wake.At(now + 2 * hour))
        val night = lines(asleep)
        assertTrue(night.contains("Asleep until 18 Nov, 04:10 (in 6 h). No moment comes while she sleeps; your message wakes her."))
        assertFalse(night.any { it.startsWith("Next moment") })
        // Past the time she meant to wake, and not yet woken.
        assertTrue(lines(asleep, at = now + 6 * hour + 5 * minute).contains("Asleep: she meant to wake at 18 Nov, 04:10 (5 min ago) and wakes when the phone gets to it."))
    }

    @Test
    fun `the own-time card shows nothing she wrote, and the screen reads it off what is stored`() {
        // What she asked for in her own words is in what is stored. None of it reaches the card.
        val state = PersonaOwnTime.State(
            on = true, wake = PersonaOwnTime.Wake.At(now + hour), lastAtMillis = now - hour, lastDid = PersonaOwnTime.Did.SAID,
            moved = PersonaOwnTime.Moved.NOT_READ, movedAsked = "whenever the neon dies", sleepAsked = "till the trains run"
        )
        for (line in lines(state)) {
            assertFalse(line, line.contains("neon"))
            assertFalse(line, line.contains("trains"))
        }
        // The function is given the stored state and nothing else: no note, no thought, no chat row.
        val source = File("src/main/java/com/opendroid/ai/ui/viewmodel/PersonaViewModel.kt").readText()
        val body = source.substringAfter("internal fun ownTimeStatusLines(").substringBefore("internal fun thoughtsCountLine(")
            .replace(Regex("""(?s)/\*.*?\*/"""), "").replace(Regex("""//.*"""), "")
        for (never in listOf("Thought", "thoughts", "notes", "Note", "movedAsked", "sleepAsked", "ChatMessage")) {
            assertFalse(never, body.contains(never))
        }

        // The model reads it from her memory and shows it.
        runBlocking { memory.saveOwnTime(state) }
        val model = viewModel(store("You are Yume.\n"))
        model.loadOwnTimeStatus(nowMillis = { now })
        await("her own time to be read") { model.ownTimeLines.isNotEmpty() }
        assertEquals(ownTimeStatusLines(state, now), model.ownTimeLines)
    }

    // ── Her own life, in counts, times and places ────────────────────────────────────

    private fun lifeLines(at: Long = now): List<String> = runBlocking {
        ownLifeStatusLines(ownLife.read(at), com.opendroid.ai.core.persona.PersonaOwnTime.isOn(lifeConfig), at)
    }

    /** A day of hers: calls of every kind, an outing with titles and search words, what she does now, two wonders. */
    private fun herDay(sentinel: String) = runBlocking {
        val purposes = List(16) { com.opendroid.ai.core.life.OwnPurpose.MOMENT } +
            List(19) { com.opendroid.ai.core.life.OwnPurpose.OUTING_STEP } +
            List(6) { com.opendroid.ai.core.life.OwnPurpose.OWN_COMMAND } +
            List(2) { com.opendroid.ai.core.life.OwnPurpose.NOTEBOOK } +
            listOf(com.opendroid.ai.core.life.OwnPurpose.SLEEP_PASS)
        purposes.forEach { ledger.record(it, "e2ee-her-model", 14_000, 600, ok = true) }
        repeat(12) { ledger.count(com.opendroid.ai.core.life.OwnPurpose.FETCH) }
        val id = herLog.start(com.opendroid.ai.core.life.HerLog.Kind.READ, "ja.wikipedia.org")
        val tally = com.opendroid.ai.core.life.HerLog.Tally().apply {
            searched("$sentinel search")
            opened("$sentinel title", "ja.wikipedia.org")
            called()
        }
        herLog.end(id, com.opendroid.ai.core.life.HerLog.EndedBy.DONE, tally)
        herLog.end(herLog.start(com.opendroid.ai.core.life.HerLog.Kind.NEWS, "news.yahoo.co.jp"), com.opendroid.ai.core.life.HerLog.EndedBy.TIME)
        herLog.command(">> $sentinel command", "a plan was made", 2)
        wonders.apply(
            listOf(
                com.opendroid.ai.core.life.Wonders.Line.Add("$sentinel why do trains hum"),
                com.opendroid.ai.core.life.Wonders.Line.Add("$sentinel what is egg magazine now")
            ),
            now - hour
        )
        herNow.doing(com.opendroid.ai.core.life.HerLog.Kind.READ, "ja.wikipedia.org", now - 3 * minute, herWords = "$sentinel her words")
    }

    @Test
    fun `the own-life card says his calls by purpose with a price, what she does now, her outings and how many wonders, and nothing she wrote`() {
        herDay("SENTINEL")
        val lines = lifeLines()
        assertEquals(
            listOf(
                "Calls on her own: 41 of 150 in the last 24 h (moments 16, outings 19, commands 6). About $0.27.",
                "Upkeep, not held against his number but in the price above: sleep pass 1, notebook 2.",
                "Pages and feeds fetched for her in 24 h: 12.",
                "Now: reading (3 min).",
                "Outings in 24 h: 2 (reading 1, news 1).",
                // His screen is lent by default since 1.0.15.
                "On your screen in 24 h: nothing yet.",
                "Open wonders: 2."
            ),
            lines
        )
        // Her titles, her search words, her command, her wonders and her go: words are not in any line.
        for (line in lines) assertFalse(line, line.contains("SENTINEL"))
        // No outing running.
        herNow.nothing()
        assertTrue(lifeLines().contains("Now: no outing."))
        // Older than a day, an outing is not among the day's.
        assertTrue(lifeLines(at = now + 25 * hour).contains("Outings in 24 h: none."))
    }

    @Test
    fun `switched off, the card says so and holds her moments to no number of his, and an unreadable ledger is said to stop outings`() {
        runBlocking { repeat(3) { ledger.record(com.opendroid.ai.core.life.OwnPurpose.MOMENT, "e2ee-her-model", null, null, ok = true) } }
        lifeConfig = lifeConfig.copy(personaOwnLife = false)
        val off = lifeLines()
        assertTrue(off.first(), off.first().startsWith("Her own life is switched off"))
        assertTrue(off.any { it.startsWith("Calls on her own: 3 in the last 24 h (moments 3).") })
        assertFalse(off.any { it.contains(" of 150") })

        // On, with her own time off: none of it runs, and the card says so.
        lifeConfig = lifeConfig.copy(personaOwnLife = true, personaCheckInsEnabled = false)
        assertEquals("Her own life is switched on, but her own time is off, so none of it runs.", lifeLines().first())

        // A ledger that cannot be read: no outing starts, and the card says that instead of a count.
        lifeConfig = lifeConfig.copy(personaCheckInsEnabled = true)
        File(directory, "own_ledger.json").writeText("not a ledger")
        val unreadable = ownLifeStatusLines(
            runBlocking {
                com.opendroid.ai.core.life.OwnLifeStatus(
                    { lifeConfig },
                    com.opendroid.ai.core.life.OwnLedger({ File(directory, "own_ledger.json") }, { now }),
                    herLog, herNow, wonders
                ).read(now)
            },
            ownTimeOn = true,
            nowMillis = now
        )
        assertEquals("Calls on her own: the count cannot be read, so no outing starts.", unreadable.first())
    }

    @Test
    fun `the card screen reads her own life through the model, and the lines are built from counts alone`() {
        herDay("SENTINEL")
        val model = viewModel(store("You are Yume.\n"))
        model.loadOwnLifeStatus(nowMillis = { now })
        await("her own life to be read") { model.ownLifeLines.isNotEmpty() }
        assertEquals(lifeLines(), model.ownLifeLines)
        // The function is given the snapshot of counts and nothing of what she wrote.
        val source = File("src/main/java/com/opendroid/ai/ui/viewmodel/PersonaViewModel.kt").readText()
        val body = source.substringAfter("internal fun ownLifeStatusLines(").substringBefore("@HiltViewModel")
            .replace(Regex("""(?s)/\*.*?\*/"""), "").replace(Regex("""//.*"""), "")
        for (never in listOf("inHerWords", ".what", ".text", "Thought", "notes", "wonders.open")) {
            assertFalse(never, body.contains(never))
        }
        // And the card screen shows them under their own heading, with the way to "Her day".
        val screen = File("src/main/java/com/opendroid/ai/ui/screens/PersonaCardScreen.kt").readText()
        assertTrue(screen.contains("viewModel.loadOwnLifeStatus()"))
        assertTrue(screen.contains("viewModel.ownLifeLines.forEach"))
        assertTrue(screen.contains("onClick = onOpenHerDay"))
    }

    // ── Talk with her, in dollars, and her mind's counts ─────────────────────────────

    @Test
    fun `beside the beats of her own time the card says what talk with her cost that day, off the ledger her governor reads`() {
        // The ledger of her beats: the one her mind holds his talk cap against.
        val mindLedger = com.opendroid.ai.core.mind.MindLedger { now }
        val status = com.opendroid.ai.core.life.OwnLifeStatus({ lifeConfig }, ledger, herLog, herNow, wonders, mindLedger = mindLedger)
        fun shown(at: Long = now) = runBlocking { ownLifeStatusLines(status.read(at), ownTimeOn = true, nowMillis = at) }
        fun talk(at: Long = now) = shown(at).single { it.startsWith("Talk with her") }

        // Nothing spent yet: the line stands all the same, so that he sees his cap.
        assertEquals("Talk with her in 24 h: about $0.00 of your $3.00 a day.", talk())

        runBlocking {
            repeat(10) { ledger.recordWithCache(com.opendroid.ai.core.life.OwnPurpose.BEAT, "xiaomi-mimo-v2-6-flash", 20_000, 40, 19_000, ok = true) }
        }
        // Talk of this day, and what is not talk of this day: talk older than 24 hours, and a beat of her own time.
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now - 25 * hour, own = false, usd = 5.0))
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now - hour, own = false, usd = 0.5))
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now - minute, own = false, usd = 0.34))
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now - minute, own = true, usd = 1.9))
        val lines = shown()
        // Her own time is counted off the same ledger: its one beat of her own time, not the calls of her own ledger.
        val own = lines.indexOfFirst { it == "Beats of her own time in 24 h: 1, about $1.90 of her $2.00 a day." }
        assertTrue(lines.toString(), own >= 0)
        // Right after the line of her own time, in its shape.
        assertEquals("Talk with her in 24 h: about $0.84 of your $3.00 a day.", lines[own + 1])
        // The number shown is the number enforced: the sum her governor is given, against the cap it is given.
        val spent = mindLedger.spentUsd(own = false, now = now)
        val settings = com.opendroid.ai.core.mind.MindSettings.of(lifeConfig, ownTimeOn = true, ownLife = true).governor
        assertEquals(com.opendroid.ai.core.mind.MindLedger.talkLine(spent, settings.talkUsdPerDay), lines[own + 1])
        fun decided() = com.opendroid.ai.core.mind.Governor.decide(
            com.opendroid.ai.core.mind.Governor.Input(
                now, talkUsd24h = mindLedger.spentUsd(own = false, now = now), ownUsd24h = 0.0, ownRoomAgainAt = null,
                cache = com.opendroid.ai.core.mind.Governor.CacheStats(), rate = com.opendroid.ai.core.mind.Governor.RateState(),
                onMobileData = false, withHim = true,
                settings = com.opendroid.ai.core.mind.MindSettings.of(lifeConfig, ownTimeOn = true, ownLife = true).governor
            )
        )
        assertEquals(3.0 - 0.84, decided().talkUsdLeft, 1e-9)
        assertEquals(null, decided().slowedBecause)

        // His own cap, as he set it under "Talk with her, most a day".
        lifeConfig = lifeConfig.copy(mindTalkUsdPerDay = 1.0)
        assertEquals("Talk with her in 24 h: about $0.84 of your $1.00 a day.", talk())
        // Once it is spent the line says so, exactly when her governor slows her for it.
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now, own = false, usd = 0.2))
        assertEquals(
            "Talk with her in 24 h: about $1.04 of your $1.00 a day. Spent: she still hears every word, but thinks every 3-4 seconds " +
                "until the day's spend falls back under it.",
            talk()
        )
        assertEquals(com.opendroid.ai.core.mind.Governor.Slowed.BUDGET, decided().slowedBecause)
        // A day on, that talk has left the sum.
        assertEquals("Talk with her in 24 h: about $0.00 of your $1.00 a day.", talk(at = now + 25 * hour))
        // Dollars and nothing else are read for it, and it stands also where the count of her calls cannot be read.
        File(directory, "own_ledger.json").writeText("not a ledger")
        val unreadable = runBlocking {
            ownLifeStatusLines(
                com.opendroid.ai.core.life.OwnLifeStatus(
                    { lifeConfig }, com.opendroid.ai.core.life.OwnLedger({ File(directory, "own_ledger.json") }, { now }), herLog, herNow, wonders,
                    mindLedger = mindLedger
                ).read(now),
                ownTimeOn = true,
                nowMillis = now
            )
        }
        assertEquals("Calls on her own: the count cannot be read, so no outing starts.", unreadable[0])
        assertTrue(unreadable[1], unreadable[1].startsWith("Talk with her in 24 h: about $1.04 of your $1.00 a day."))
    }

    @Test
    fun `the card's line of her own time is the sum her governor holds his own-time cap against, from the same call, and says spent exactly when it slows her`() {
        // The ledger of her beats, which her governor reads; and whether her running mind's governor slows her own time now.
        val mindLedger = com.opendroid.ai.core.mind.MindLedger { now }
        var liveSlowed: Boolean? = null
        val status = com.opendroid.ai.core.life.OwnLifeStatus({ lifeConfig }, ledger, herLog, herNow, wonders, mindLedger = mindLedger, ownSlowed = { liveSlowed })
        fun shown(at: Long = now) = runBlocking { ownLifeStatusLines(status.read(at), ownTimeOn = true, nowMillis = at) }
        fun ownLine(at: Long = now) = shown(at).singleOrNull { it.startsWith("Beats of her own time") }
        val settings = { com.opendroid.ai.core.mind.MindSettings.of(lifeConfig, ownTimeOn = true, ownLife = true).governor }
        fun decided(wasSlowed: Boolean = false) = com.opendroid.ai.core.mind.Governor.decide(
            com.opendroid.ai.core.mind.Governor.Input(
                now, talkUsd24h = 0.0, ownUsd24h = mindLedger.spentUsd(own = true, now = now), ownRoomAgainAt = null,
                cache = com.opendroid.ai.core.mind.Governor.CacheStats(), rate = com.opendroid.ai.core.mind.Governor.RateState(),
                onMobileData = false, withHim = false, settings = settings(), ownWasSlowed = wasSlowed
            )
        )
        fun dollars(usd: Double) = String.format(java.util.Locale.US, "%.2f", usd)

        // Her own ledger prices her calls its own way: 10 beats of her stream at its prices.
        runBlocking {
            repeat(10) { ledger.recordWithCache(com.opendroid.ai.core.life.OwnPurpose.BEAT, "xiaomi-mimo-v2-6-flash", 20_000, 40, 19_000, ok = true) }
        }
        val ownLedgerSays = shown().first { it.startsWith("Calls on her own") }
        // The ledger her governor reads: three beats of her own time at the governor's prices, one more older than a day, and talk.
        val usage = com.opendroid.ai.core.mind.MindUsage(promptTokens = 30_000, cachedTokens = 12_000, completionTokens = 80)
        val beat = com.opendroid.ai.core.mind.Governor.usd("xiaomi-mimo-v2-6-flash", usage)
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now - 25 * hour, own = true, usd = 1.5))
        repeat(3) { mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now - minute, own = true, usd = beat)) }
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now - minute, own = false, usd = 0.7))

        // The line shows the sum her governor is given, from the same call, against the cap it is given.
        val enforced = mindLedger.spentUsd(own = true, now = now)
        assertEquals(3 * beat, enforced, 1e-12)
        assertEquals("Beats of her own time in 24 h: 3, about $" + dollars(enforced) + " of her $2.00 a day.", ownLine())
        assertEquals(com.opendroid.ai.core.mind.MindLedger.ownLine(3, enforced, settings().ownUsdPerDay, slowed = false), ownLine())
        assertEquals(settings().ownUsdPerDay - enforced, decided().ownUsdLeft, 1e-12)
        // ...and not the 10 calls her own ledger counts at its own prices.
        assertTrue(ownLedgerSays, ownLine()!!.startsWith("Beats of her own time in 24 h: 3,"))

        // His own cap, as he set it: shown as the governor holds it, and spent exactly when it slows her.
        lifeConfig = lifeConfig.copy(mindOwnUsdPerDay = 0.5)
        mindLedger.record(com.opendroid.ai.core.mind.MindLedger.Beat(now, own = true, usd = 0.5))
        assertTrue(decided().ownSlowed)
        assertEquals(
            "Beats of her own time in 24 h: 4, about $" + dollars(mindLedger.spentUsd(own = true, now = now)) + " of her $0.50 a day. " +
                "Spent: she thinks about once an hour until the day's spend eases.",
            ownLine()
        )
        // While her mind runs the card says what its governor decided: slowed, it stays so until the spend eases under nine tenths.
        lifeConfig = lifeConfig.copy(mindOwnUsdPerDay = mindLedger.spentUsd(own = true, now = now) / 0.95)
        assertFalse(decided().ownSlowed)
        assertTrue(decided(wasSlowed = true).ownSlowed)
        liveSlowed = true
        assertTrue(ownLine()!!.endsWith(" Spent: she thinks about once an hour until the day's spend eases."))
        liveSlowed = false
        assertFalse(ownLine()!!.contains("Spent"))
        // Two days on, none of it is in the sum, and the line goes.
        liveSlowed = null
        assertNull(ownLine(at = now + 2 * 24 * hour))
        // The service's door hands the card the running mind's own decision.
        val sources = java.io.File("src/main/java/com/opendroid/ai")
        assertTrue(java.io.File(sources, "core/mind/MindPresence.kt").readText().contains("fun ownSlowed(): Boolean? = mind?.ownSlowedNow"))
        assertTrue(java.io.File(sources, "core/life/OwnLifeStatus.kt").readText().contains("mindLedger, mind::ownSlowed)"))
        assertTrue(java.io.File(sources, "core/mind/HerMind.kt").readText().contains("ownSlowedSeen = ownSlowedUntil != null"))
    }

    /** A mind of hers that was never started: it beats for nobody, and its counts are set by the test. */
    private fun quietMind() = com.opendroid.ai.core.mind.HerMind(
        link = object : com.opendroid.ai.core.mind.MindLink {
            override suspend fun beat(request: com.opendroid.ai.core.mind.BeatPrompt.Request, onPiece: suspend (String) -> Unit) =
                com.opendroid.ai.core.mind.MindLink.Result(com.opendroid.ai.core.mind.MindUsage())
            override suspend fun brain() = com.opendroid.ai.core.mind.SelfModel.Brain("m", "r", "w")
            override suspend fun hears() = false
        },
        voice = object : com.opendroid.ai.core.voice.own.HerVoice {
            override suspend fun speak(lineId: Long, text: String, style: Int) = com.opendroid.ai.core.voice.own.SpokenResult(lineId, 0, true, false)
            override fun trailOff() = Unit
            override fun stopNow() = Unit
            override val speaking = kotlinx.coroutines.flow.MutableStateFlow(false)
            override fun heardUntil(): Pair<Long, Int>? = null
        },
        timeline = com.opendroid.ai.core.mind.LiveTimeline { utc },
        hisSpeechNow = kotlinx.coroutines.flow.MutableStateFlow(false),
        self = object : com.opendroid.ai.core.mind.MindSelf {
            override suspend fun prompt(nowMillis: Long) = com.opendroid.ai.core.mind.HerPrompt("", "")
            override suspend fun asleepUntil(nowMillis: Long): Long? = null
            override suspend fun awakeSince(): Long? = null
            override suspend fun kidInFront(nowMillis: Long) = false
            override suspend fun standing() = com.opendroid.ai.core.mind.Standing()
            override suspend fun saveStanding(standing: com.opendroid.ai.core.mind.Standing) = Unit
            override suspend fun keep(kept: com.opendroid.ai.core.mind.Kept) = Unit
            override suspend fun herLine(line: com.opendroid.ai.core.mind.HerLine) = Unit
            override suspend fun hisRows(rows: List<com.opendroid.ai.core.mind.HisRow>) = Unit
            override suspend fun act(act: com.opendroid.ai.core.mind.MindAct) = Unit
            override suspend fun recall(words: String, nowMillis: Long) = emptyList<String>()
        },
        body = com.opendroid.ai.core.mind.MindBody { com.opendroid.ai.core.mind.BodyFacts() },
        ledger = com.opendroid.ai.core.mind.MindLedger { now },
        settings = { com.opendroid.ai.core.mind.MindSettings() }
    )

    @Test
    fun `the card screen reads her mind's counts through the model as a copy of its numbers, and says when no mind of hers runs`() {
        val model = viewModel(store("You are Yume.\n"))
        assertTrue(model.mindLines.isEmpty())
        // No mind of hers runs: nothing to count, and the card says when one does.
        model.loadMindStatus(nowMillis = { now })
        assertEquals(listOf(MIND_NOT_RUNNING), model.mindLines)

        // Her mind as it stands two hours after it was started.
        val mind = quietMind()
        mind.counts.apply {
            sinceMillis.set(now - 2 * hour)
            beats.set(412)
            listening.set(96)
            maxGapWhileHeTalksMillis.set(2_140)
            trailOffs.set(3)
            readySaid.set(14)
            readyNotSaid.set(5)
        }
        presence.attach(mind)
        model.loadMindStatus(nowMillis = { now })
        assertEquals(mindStatusLines(presence.counts(), now), model.mindLines)
        assertEquals(2, model.mindLines.size)
        assertTrue(model.mindLines[0], model.mindLines[0].contains(", 2 h ago): 412 beats, 96 of them to listen while you were still talking. Longest time between two beats in a row while you talked: 2.1 s."))
        assertEquals(
            "Times her voice faded at a word because you talked over her: 3. Lines she had ready when you paused: 14 said aloud, " +
                "5 not (you had kept talking, or they went to the chat).",
            model.mindLines[1]
        )
        // Her mind counts on; the screen shows what it read until it is opened again.
        mind.counts.beats.set(500)
        assertTrue(model.mindLines[0].contains("412 beats"))
        model.loadMindStatus(nowMillis = { now })
        assertTrue(model.mindLines[0].contains("500 beats"))
        // Stopped, her mind is no longer the one at the door.
        presence.detach(mind)
        model.loadMindStatus(nowMillis = { now })
        assertEquals(listOf(MIND_NOT_RUNNING), model.mindLines)
        // And the card screen asks for them as it opens, and shows them under their own heading.
        val screen = File("src/main/java/com/opendroid/ai/ui/screens/PersonaCardScreen.kt").readText()
        assertTrue(screen.contains("viewModel.loadMindStatus()"))
        assertTrue(screen.contains("viewModel.mindLines.forEach"))
    }
}
