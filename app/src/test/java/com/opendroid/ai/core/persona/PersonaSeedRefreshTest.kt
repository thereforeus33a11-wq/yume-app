package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.db.dao.MemoryDao
import com.opendroid.ai.data.db.entities.MemoryEntity
import com.opendroid.ai.data.models.Memory
import com.opendroid.ai.data.models.MemoryType
import com.opendroid.ai.data.repository.MemoryRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * A phone that ran an older build keeps that build's wording of a starting note: a
 * starting note is written once. Where her files have changed it since, the note she
 * never rewrote is given the wording of this build, and nothing else of her notebook is
 * touched: what she wrote is hers, what she let go stays gone, and an emptied notebook
 * stays empty.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaSeedRefreshTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var database: OpenDroidDatabase
    private lateinit var dao: CountedDao
    private lateinit var repository: MemoryRepository
    private lateinit var memory: PersonaMemory

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = CountedDao(database.memoryDao())
        repository = MemoryRepository(memoryDao = dao, taskHistoryDao = database.taskHistoryDao(), macroDao = database.macroDao())
        memory = PersonaMemory(repository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** Another phone: a notebook of its own. */
    private fun anotherPhone() {
        database.close()
        setUp()
    }

    /** Counts how often her notebook is read by prefix and how often a row is written or deleted. */
    private class CountedDao(private val dao: MemoryDao) : MemoryDao by dao {
        var prefixReads = 0
        var writes = 0

        override suspend fun getMemoriesByKeyPrefix(prefix: String): List<MemoryEntity> {
            prefixReads++
            return dao.getMemoriesByKeyPrefix(prefix)
        }

        override suspend fun insertOrUpdateMemory(memory: MemoryEntity) {
            writes++
            dao.insertOrUpdateMemory(memory)
        }

        override suspend fun deleteMemory(key: String) {
            writes++
            dao.deleteMemory(key)
        }
    }

    // Two earlier wordings of one starting note, and the one this build has.
    private val oldestVoice = Note(
        Kind.THREAD, "own-voice",
        "she wants her own synthesized voice: low for her size, slow, a little raspy, with a grin in it; it does not exist yet | open"
    )
    private val oldVoice = Note(
        Kind.THREAD, "own-voice",
        "i want my own synthesized voice: low for my size, slow, a little raspy, with a grin in it; it does not exist yet | open"
    )
    private val voice = Note(
        Kind.THREAD, "own-voice",
        "my own voice speaks my lines on the phone now, made there from my words. only a first build; i want it finished | open"
    )
    private val oldBoots = Note(Kind.THREAD, "boots", "street story: left boot lost a gold buckle; i am 13,000 short | open")
    private val boots = Note(Kind.THREAD, "boots", "street story: left boot lost a gold buckle; i have 11,000 yen toward the pair | open")
    private val oldBuilder = Note(Kind.USER, "builder", "he has been around about two months, building her and poking at her model")
    private val builder = Note(Kind.USER, "builder", "he has been around about two months, building me and poking at my model")
    private val miku = Note(Kind.OPINION, "miku", "a singing girl who never gets tired is a little funny")

    /** What an older build wrote as her starting notes. */
    private val olderBuild = listOf(oldBuilder, miku, oldBoots, oldVoice)

    /** The starting notes of this build, and the file of their earlier wordings, comments and all. */
    private val thisBuild = listOf(builder, miku, boots, voice)
    private val previousFile = """
        # Earlier wordings of her starting notes, from older builds.
        ${oldestVoice.toLine()}
        ${oldBoots.toLine()}
        ${oldBuilder.toLine()}
        ${oldVoice.toLine()}
    """.trimIndent()
    private val earlier = PersonaStore(context) { path -> if (path == "persona/seed_notes.previous.txt") previousFile else "" }.previousSeedNotes()

    private suspend fun stored(note: Note): Memory? = repository.getMemory(note.storageKey)

    private suspend fun archived(note: Note): List<Memory> {
        val prefix = PersonaMemory.ARCHIVE_PREFIX + note.storageKey.removePrefix(PersonaNotes.KEY_PREFIX) + "."
        return repository.getMemoriesByKeyPrefix(prefix).filter { it.key.startsWith(prefix) }
    }

    @Test
    fun `the file of earlier wordings keeps every wording of a key, and comments are no notes`() {
        assertEquals(listOf(oldestVoice, oldBoots, oldBuilder, oldVoice), earlier)
    }

    @Test
    fun `a starting note she never rewrote is given this build's wording, keeps its place and age, and its old text goes to her archive`() = runBlocking {
        memory.seedIfNeeded(olderBuild)
        // A note of her own, newer than every starting note, and a mark she gave the old wording.
        memory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        memory.updateHow { mapOf(oldVoice.storageKey to PersonaNotes.How.LIVED, miku.storageKey to PersonaNotes.How.LIVED) }
        val writtenAt = memory.writtenAt()
        val order = memory.notes().map { it.key }

        assertEquals(3, memory.refreshStartingNotes(thisBuild, earlier))

        assertEquals(voice.text, stored(voice)!!.value)
        assertEquals(boots.text, stored(boots)!!.value)
        assertEquals(builder.text, stored(builder)!!.value)
        // Its place and its age: nothing of it is new.
        assertEquals(order, memory.notes().map { it.key })
        assertEquals(writtenAt, memory.writtenAt())
        // The old text is in her archive, the way a note written over is, with her mark.
        val kept = archived(voice).single()
        assertEquals("yume.meta.archive.thread.own-voice.${writtenAt.getValue(voice.storageKey)}", kept.key)
        assertTrue(kept.value, kept.value.contains("\"t\":\"${oldVoice.text}\""))
        assertTrue(kept.value, kept.value.contains("\"why\":\"replaced\""))
        assertTrue(kept.value, kept.value.contains("\"how\":\"LIVED\""))
        assertEquals(3, memory.archiveCount())
        // The mark said how she knew the old text, and went with it; the note that did not change keeps its own.
        assertEquals(mapOf(miku.storageKey to PersonaNotes.How.LIVED), memory.how())
        // It is not something she let go, and nothing is there to bring back.
        assertTrue(memory.archivedLately(10).isEmpty())
        assertTrue(memory.restorableKeys().isEmpty())
        assertEquals(5, memory.notes().size)
    }

    @Test
    fun `a starting note she rewrote is hers and is left as she wrote it`() = runBlocking {
        memory.seedIfNeeded(olderBuild)
        memory.apply(listOf(Note(Kind.THREAD, "own-voice", "he got me a voice on the phone. a first build | open")))
        // A status she changed is a change of hers too.
        memory.apply(listOf(oldBoots.copy(text = oldBoots.text.replace("| open", "| stalled"))))
        val voiceRow = stored(voice)
        val bootsRow = stored(boots)
        val archivedBefore = memory.archiveCount()

        assertEquals(1, memory.refreshStartingNotes(thisBuild, earlier))

        assertEquals(voiceRow, stored(voice))
        assertEquals(bootsRow, stored(boots))
        assertEquals(builder.text, stored(builder)!!.value)
        assertEquals(archivedBefore + 1, memory.archiveCount())
    }

    @Test
    fun `a starting note that is not in her notebook is not written back`() = runBlocking {
        memory.seedIfNeeded(olderBuild)
        // She let one go, and one is gone some other way.
        memory.fade(listOf(oldVoice.storageKey))
        repository.deleteMemory(oldBoots.storageKey)

        assertEquals(1, memory.refreshStartingNotes(thisBuild, earlier))

        assertEquals(setOf("builder", "miku"), memory.notes().map { it.key }.toSet())
        // What she let go is in her archive as she let it go.
        assertEquals(setOf(oldVoice.storageKey), memory.restorableKeys())
        assertEquals(oldVoice.text, memory.archivedLately(10).single().note.text)
    }

    @Test
    fun `an emptied notebook stays empty`() = runBlocking {
        memory.seedIfNeeded(olderBuild)
        memory.empty()

        assertEquals(0, memory.refreshStartingNotes(thisBuild, earlier))

        assertTrue(memory.notes().isEmpty())
        assertEquals(0, memory.archiveCount())
        assertTrue(memory.isStarted())
    }

    @Test
    fun `a notebook that has not had its start is not looked over until it has`() = runBlocking {
        // What a first reply of an older build that was cut short leaves: a row, no marker.
        repository.saveMemory(Memory(oldVoice.storageKey, oldVoice.text, MemoryType.SEMANTIC, 1_000))

        assertEquals(0, memory.refreshStartingNotes(thisBuild, earlier))
        assertEquals(oldVoice.text, stored(voice)!!.value)

        // Its start: the row that is there is not written over by seeding, and the refresh after it does it.
        memory.seedIfNeeded(thisBuild)
        assertEquals(1, memory.refreshStartingNotes(thisBuild, earlier))
        assertEquals(voice.text, stored(voice)!!.value)
        assertEquals(1_000L, stored(voice)!!.timestamp)
    }

    @Test
    fun `it runs once for each version of the starting notes, and a later start reads and writes nothing`() = runBlocking {
        memory.seedIfNeeded(olderBuild)
        assertEquals(3, memory.refreshStartingNotes(thisBuild, earlier))
        val reads = dao.prefixReads
        val writes = dao.writes

        assertEquals(0, memory.refreshStartingNotes(thisBuild, earlier))
        // The app started again.
        assertEquals(0, PersonaMemory(repository).refreshStartingNotes(thisBuild, earlier))

        assertEquals(reads, dao.prefixReads)
        assertEquals(writes, dao.writes)
        // What it keeps is no note of hers, and is not copied out with them.
        assertEquals(4, memory.notes().size)
        assertFalse(PersonaNotes.export(memory.notes(), started = true).contains("seedversion"))

        // A later build changes the note again: this build's wording is one of its earlier ones.
        val nextVoice = voice.copy(text = "my own voice is on the phone and it gets better | open")
        assertEquals(1, memory.refreshStartingNotes(listOf(builder, miku, boots, nextVoice), earlier + voice))
        assertEquals(nextVoice.text, stored(voice)!!.value)
        // Both earlier texts are in her archive: the one written at the same time does not take the other's row.
        assertEquals(setOf(oldVoice.text, voice.text), archived(voice).map { row -> earlierText(row) }.toSet())
    }

    @Test
    fun `a refreshed note she lets go comes back with the wording it had last, and both texts stay in her archive`() = runBlocking {
        memory.seedIfNeeded(olderBuild)
        memory.refreshStartingNotes(thisBuild, earlier)

        memory.fade(listOf(voice.storageKey))
        assertEquals(setOf(oldVoice.text, voice.text), archived(voice).map { row -> earlierText(row) }.toSet())

        assertTrue(memory.restore(voice.storageKey))
        assertEquals(voice.text, stored(voice)!!.value)
    }

    @Test
    fun `a refreshed note she lets go after the clock was set back comes back as she let it go`() = runBlocking {
        memory.seedIfNeeded(olderBuild)
        memory.refreshStartingNotes(thisBuild, earlier)
        // The look-over ran while the phone's clock was a year ahead; it has been set right since.
        val replaced = archived(voice).single()
        val ahead = replaced.value.replace(Regex("\"a\":\\d+"), "\"a\":${System.currentTimeMillis() + 365L * 24 * 60 * 60_000}")
        assertFalse(ahead == replaced.value)
        repository.saveMemory(replaced.copy(value = ahead))

        memory.fade(listOf(voice.storageKey))
        assertEquals(voice.text, memory.archivedLately(10).single().note.text)

        assertTrue(memory.restore(voice.storageKey))
        assertEquals(voice.text, stored(voice)!!.value)
    }

    @Test
    fun `a wording a later build goes back to, let go, comes back as that wording and not the one between`() = runBlocking {
        memory.seedIfNeeded(listOf(oldVoice))
        assertEquals(1, memory.refreshStartingNotes(listOf(voice), listOf(oldVoice)))
        // The build after that goes back to the old wording.
        assertEquals(1, memory.refreshStartingNotes(listOf(oldVoice), listOf(voice)))
        assertEquals(oldVoice.text, stored(voice)!!.value)

        memory.fade(listOf(voice.storageKey))
        // Each time a text left her page it was kept in a row of its own, in that order.
        assertEquals(3, archived(voice).size)

        assertTrue(memory.restore(voice.storageKey))
        assertEquals(oldVoice.text, stored(voice)!!.value)
    }

    @Test
    fun `each earlier wording of a key is refreshed, and only a wording that is listed word for word`() = runBlocking {
        // A phone whose starting notes were this one note alone. Of this build's others only
        // miku was in no earlier build, and it comes in new; the rest are not written back.
        for (old in listOf(oldestVoice, oldVoice)) {
            anotherPhone()
            memory.seedIfNeeded(listOf(old))
            assertEquals(old.text, 2, memory.refreshStartingNotes(thisBuild, earlier))
            assertEquals(voice.text, stored(voice)!!.value)
            assertEquals(setOf("own-voice", "miku"), memory.notes().map { it.key }.toSet())
        }
        // Close to an earlier wording is not one of them. A notebook with no note in the words of
        // a starting note, here or in her archive, is not taken for one that had its start: no new one comes in.
        anotherPhone()
        val close = oldVoice.copy(text = oldVoice.text.replace("it does not exist yet", "it does not exist yet, not really"))
        memory.seedIfNeeded(listOf(close))
        assertEquals(0, memory.refreshStartingNotes(thisBuild, earlier))
        assertEquals(close.text, stored(voice)!!.value)
        assertEquals(null, stored(miku))
    }

    @Test
    fun `a build without the file of earlier wordings, or with one that cannot be read, refreshes nothing`() = runBlocking {
        val seedFile = thisBuild.joinToString("\n") { it.toLine() }
        val without = PersonaStore(context) { path -> if (path == "persona/seed_notes.txt") seedFile else "" }
        val unreadable = PersonaStore(context) { path ->
            if (path == "persona/seed_notes.previous.txt") throw IOException("cannot be read") else seedFile
        }
        assertEquals(thisBuild, without.seedNotes())
        assertTrue(without.previousSeedNotes().isEmpty())
        assertTrue(unreadable.previousSeedNotes().isEmpty())
        memory.seedIfNeeded(olderBuild)

        assertEquals(0, memory.refreshStartingNotes(without.seedNotes(), without.previousSeedNotes()))

        assertEquals(olderBuild.map { it.text }.toSet(), memory.notes().map { it.text }.toSet())
        assertEquals(0, memory.archiveCount())
    }

    @Test
    fun `private notes after the public ones are touched only where their exact earlier wording is listed`() = runBlocking {
        // A build with his notes baked in: they come after the public starting notes.
        val bees = Note(Kind.USER, "bees", "he keeps bees and sells the honey")
        val hivesOld = Note(Kind.USER, "hives", "he has two hives")
        val hives = Note(Kind.USER, "hives", "he has three hives now")
        val walks = Note(Kind.USER, "walks", "he walks at night")
        memory.seedIfNeeded(olderBuild + Note(Kind.USER, "bees", "he keeps bees") + hivesOld + walks)

        assertEquals(4, memory.refreshStartingNotes(thisBuild + bees + hives + walks, earlier + hivesOld))

        // An older wording that is not listed is left; the one that is, is refreshed; the same one is the same.
        assertEquals("he keeps bees", stored(bees)!!.value)
        assertEquals(hives.text, stored(hives)!!.value)
        assertEquals(walks.text, stored(walks)!!.value)
        assertEquals(1, archived(hives).size)
        assertTrue(archived(bees).isEmpty())
        assertTrue(archived(walks).isEmpty())
    }

    @Test
    fun `keys the starting notes no longer have are left as they are`() = runBlocking {
        memory.seedIfNeeded(olderBuild)

        assertEquals(2, memory.refreshStartingNotes(listOf(builder, voice), earlier))

        assertEquals(oldBoots.text, stored(boots)!!.value)
        assertEquals(miku.text, stored(miku)!!.value)
        assertEquals(4, memory.notes().size)
    }

    // ── A starting note that is new in a later build ─────────────────────────────────

    /** A starting note no earlier build had. */
    private val rig = Note(Kind.THREAD, "rig", "the rig is the next thing on my model | open")
    private val nextBuild = thisBuild + rig

    /** What an older build left on a phone: its starting notes and the marker, nothing about which keys it gave. */
    private suspend fun startedByAnOlderBuild(notes: List<Note> = olderBuild) {
        notes.forEachIndexed { index, note -> repository.saveMemory(Memory(note.storageKey, note.text, MemoryType.SEMANTIC, 1_000L + index)) }
        memory.markStarted()
    }

    @Test
    fun `a starting note new in this build comes into a notebook an older build started, older than every note of hers`() = runBlocking {
        startedByAnOlderBuild()
        memory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        val before = memory.writtenAt()

        assertEquals("three new wordings and one new note", 4, memory.refreshStartingNotes(nextBuild, earlier))

        assertEquals(rig.text, stored(rig)!!.value)
        // Stamped like a starting note: older than all she has, so it is last on her page and nothing is newer by it.
        assertEquals("rig", memory.notes().last().key)
        assertTrue(stored(rig)!!.timestamp < before.values.min())
        assertEquals(before, memory.writtenAt() - rig.storageKey)
        // It is not something she let go, and nothing of hers went to make room for it.
        assertTrue(memory.restorableKeys().isEmpty())
        assertEquals(6, memory.notes().size)
    }

    @Test
    fun `a new starting note comes in once, and what she lets go of it stays gone in every later build`() = runBlocking {
        startedByAnOlderBuild()
        assertEquals(4, memory.refreshStartingNotes(nextBuild, earlier))
        memory.fade(listOf(rig.storageKey))

        // A later build, with other wordings, and the app started again.
        val later = earlier + voice
        assertEquals(0, PersonaMemory(repository).refreshStartingNotes(nextBuild, later))
        assertEquals(null, stored(rig))
        // Kept as given even where her archive no longer had it.
        for (row in archived(rig)) repository.deleteMemory(row.key)
        assertEquals(0, memory.refreshStartingNotes(nextBuild, later + oldestVoice.copy(text = "an older text still")))
        assertEquals(null, stored(rig))
    }

    @Test
    fun `a fresh install has every starting note from its start, and its first look adds none twice`() = runBlocking {
        memory.seedIfNeeded(nextBuild)
        val writtenAt = memory.writtenAt()

        assertEquals(0, memory.refreshStartingNotes(nextBuild, earlier))

        assertEquals(writtenAt, memory.writtenAt())
        assertEquals(nextBuild.map { it.text }.toSet(), memory.notes().map { it.text }.toSet())
    }

    @Test
    fun `no new starting note comes into a notebook he emptied, now or by an older build, or into one handed over`() = runBlocking {
        // Emptied here; he hands her a note under a starting key afterwards.
        memory.seedIfNeeded(olderBuild)
        memory.empty()
        memory.apply(listOf(builder))
        assertEquals(0, memory.refreshStartingNotes(nextBuild, earlier))
        assertEquals(null, stored(rig))

        // Emptied by an older build, which kept no mark of it: no starting note left, none in her archive.
        anotherPhone()
        startedByAnOlderBuild(emptyList())
        memory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        assertEquals(0, memory.refreshStartingNotes(nextBuild, earlier))
        assertEquals(listOf("soda"), memory.notes().map { it.key })

        // The same, after he handed her a note under a starting key in his own words: that is not a starting note.
        anotherPhone()
        startedByAnOlderBuild(emptyList())
        memory.apply(listOf(builder.copy(text = "he built my files and my model before this app, in his own words")))
        assertEquals(0, memory.refreshStartingNotes(nextBuild, earlier))
        assertEquals(null, stored(rig))
        assertEquals(listOf("builder"), memory.notes().map { it.key })

        // Handed over from another phone, where she may have let it go: not on that look.
        anotherPhone()
        memory.markStarted()
        memory.apply(listOf(oldBuilder, oldVoice))
        memory.handedOver()
        assertEquals(2, memory.refreshStartingNotes(nextBuild, earlier))
        assertEquals(null, stored(rig))
        assertEquals(setOf("builder", "own-voice"), memory.notes().map { it.key }.toSet())
        // A build after that brings one more: that one comes in, and the one from the hand-over does not.
        val later = Note(Kind.REL, "later", "a note a later build starts me with")
        assertEquals(1, memory.refreshStartingNotes(nextBuild + later, earlier + voice))
        assertEquals(later.text, stored(later)!!.value)
        assertEquals(null, stored(rig))
    }

    @Test
    fun `with the files this build ships, a phone holding any earlier wording of a starting note it still has gets the current one`() = runBlocking {
        val assets = java.io.File("src/main/assets")
        val shipped = PersonaStore(context) { path -> java.io.File(assets, path).takeIf { it.isFile }?.readText().orEmpty() }
        val current = shipped.seedNotes().associateBy { it.storageKey }
        val previous = shipped.previousSeedNotes()
        // A build made without her files has nothing to look at.
        if (current.isEmpty() || previous.isEmpty()) return@runBlocking
        val lines = java.io.File(assets, "persona/seed_notes.previous.txt").readLines()
            .filter { it.isNotBlank() && !it.trim().startsWith("#") }
        assertEquals("every line of the file is a note", lines.size, previous.size)

        for (old in previous.filter { it.storageKey in current }) {
            anotherPhone()
            memory.seedIfNeeded(listOf(old))
            memory.refreshStartingNotes(current.values.toList(), previous)
            assertEquals(old.toLine(), current.getValue(old.storageKey).text, stored(old)!!.value)
        }
    }

    private fun earlierText(row: Memory): String = Regex("\"t\":\"([^\"]*)\"").find(row.value)!!.groupValues[1]
}
