package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.agent.DeviceStateProvider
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
import com.opendroid.ai.core.security.ProfileStoreResult
import com.opendroid.ai.core.security.SensitiveMemoryStore
import com.opendroid.ai.core.security.UserProfile
import com.opendroid.ai.core.security.UserProfileStore
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.Memory
import com.opendroid.ai.data.models.MemoryType
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.MemoryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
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

/**
 * Her notebook lives in the shared memories table. It must reach her chat prompt and
 * nothing else: the same table feeds the planner's context, which writes device plans
 * and the bodies of messages sent to other people.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaMemoryTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var database: OpenDroidDatabase
    private lateinit var memoryRepository: MemoryRepository
    private lateinit var manager: MemoryManager
    private lateinit var personaMemory: PersonaMemory

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryRepository = MemoryRepository(
            memoryDao = database.memoryDao(),
            taskHistoryDao = database.taskHistoryDao(),
            macroDao = database.macroDao()
        )
        val conversationRepository = ConversationRepository(
            database,
            database.conversationDao(),
            database.chatSessionDao()
        )
        val extractor = MemoryExtractor(memoryRepository)
        val workingMemory = WorkingMemory(context, DeviceStateProvider(context))
        val notificationIntelligence = NotificationIntelligence(database.notificationDao(), memoryRepository)
        manager = MemoryManager(
            workingMemory = workingMemory,
            episodicMemory = EpisodicMemory(conversationRepository),
            semanticMemory = SemanticMemory(memoryRepository, extractor),
            proceduralMemory = ProceduralMemory(memoryRepository),
            personalGrowthEngine = PersonalGrowthEngine(
                memoryRepository = memoryRepository,
                sensitiveMemoryStore = NoSensitiveMemory,
                workingMemory = workingMemory,
                notificationIntelligence = notificationIntelligence
            ),
            memoryExtractor = extractor,
            conversationRepository = conversationRepository,
            memoryRepository = memoryRepository,
            notificationIntelligence = notificationIntelligence,
            userProfileStore = profileStore,
            context = context
        )
        personaMemory = PersonaMemory(memoryRepository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `her notes never enter the context the planner sees`() = runBlocking {
        memoryRepository.saveMemory(Memory("wife_name", "Sara", MemoryType.SEMANTIC))
        personaMemory.apply(
            listOf(
                Note(Kind.OPINION, "jokes", "his jokes are trash and she tells him so"),
                Note(Kind.USER, "bee", "he keeps 9 hives")
            )
        )

        val plannerContext = manager.getRelevantContext("text my wife i am late")

        assertTrue(plannerContext, plannerContext.contains("wife_name: Sara"))
        assertFalse(plannerContext, plannerContext.contains("trash"))
        assertFalse(plannerContext, plannerContext.contains("hives"))
        assertFalse(plannerContext, plannerContext.contains(PersonaNotes.KEY_PREFIX))
    }

    @Test
    fun `recall and saved notes never hand her notebook back as an action result`() = runBlocking {
        memoryRepository.saveMemory(Memory("note_garage", "Title: garage code 4410", MemoryType.SEMANTIC))
        personaMemory.seedIfNeeded(
            listOf(
                Note(Kind.USER, "hive", "he keeps 9 hives and remembers me asking about it"),
                Note(Kind.THREAD, "boots", "street story: Title: the boots i want | open")
            )
        )
        personaMemory.saveOwnTime(PersonaOwnTime.State(on = true, wake = PersonaOwnTime.Wake.At(1_700_000_000_000)))

        val unused = dagger.Lazy<com.opendroid.ai.core.agent.VisionEngine> { error("not used") }
        val unusedGraph = dagger.Lazy<PersonalGrowthEngine> { error("not used") }
        val actions = com.opendroid.ai.actions.CalendarActions(memoryRepository, unused, unusedGraph).getActions()
        val recall = actions.single { it.name == "RECALL_MEMORY" }
        val readNotes = actions.single { it.name == "READ_NOTES" }

        // "me" is inside the key prefix itself, and the other words are in her notes or keys.
        for (query in listOf("me", "yume", "user", "thread", "meta", "hive", "boots", "1")) {
            val said = recall.execute(mapOf("query" to query), context).data.orEmpty()
            assertFalse("$query -> $said", said.contains("hives and remembers"))
            assertFalse("$query -> $said", said.contains("street story"))
            assertFalse("$query -> $said", said.contains("1700000000000"))
        }
        val garage = recall.execute(mapOf("query" to "garage"), context).data.orEmpty()
        assertTrue(garage, garage.contains("4410"))

        val notes = readNotes.execute(emptyMap(), context).data.orEmpty()
        assertTrue(notes, notes.contains("4410"))
        assertFalse(notes, notes.contains("street story"))

        assertTrue(manager.searchMemory("me").none { it.key.startsWith(PersonaNotes.KEY_PREFIX) })
        assertTrue(memoryRepository.getMemoriesByType(MemoryType.SEMANTIC).none { it.key.startsWith(PersonaNotes.KEY_PREFIX) })
        assertEquals(2, personaMemory.notes().size)
    }

    @Test
    fun `notes come back newest first and ordinary memories are not notes`() = runBlocking {
        memoryRepository.saveMemory(Memory("yumexuser_bee", "not hers: the LIKE wildcard must not match", MemoryType.SEMANTIC))
        memoryRepository.saveMemory(Memory("yume.user.bee", "he keeps 9 hives", MemoryType.SEMANTIC, timestamp = 1_000))
        memoryRepository.saveMemory(Memory("yume.rel.stage", "a while in, at ease", MemoryType.SEMANTIC, timestamp = 2_000))

        assertEquals(listOf("stage", "bee"), personaMemory.notes().map { it.key })
    }

    @Test
    fun `a known key is replaced, and a thread she closes is kept so she knows how it ended`() = runBlocking {
        personaMemory.apply(listOf(Note(Kind.THREAD, "body", "rig still missing | open")))
        personaMemory.apply(listOf(Note(Kind.THREAD, "body", "rig half done | open")))
        assertEquals(listOf("rig half done | open"), personaMemory.notes().map { it.text })

        personaMemory.apply(listOf(Note(Kind.THREAD, "body", "rig finished, it moves | closed")))
        val kept = personaMemory.notes().single()
        assertEquals("rig finished, it moves | closed", kept.text)
        assertTrue(kept.isClosedThread)
        // It reaches her prompt under the heading for what is over.
        assertTrue(PersonaNotes.render(personaMemory.notes()).contains("Over, and i remember how it went:\n- rig finished, it moves | closed"))
    }

    @Test
    fun `lines handed over together keep their order, the last one newest`() = runBlocking {
        personaMemory.apply(
            listOf(
                Note(Kind.USER, "bees", "he keeps bees"),
                Note(Kind.REL, "stage", "past the polite part"),
                Note(Kind.ME, "soda", "melon soda is mine")
            )
        )
        assertEquals(listOf("soda", "stage", "bees"), personaMemory.notes().map { it.key })
    }

    @Test
    fun `seed notes are written once and an emptied notebook stays empty`() = runBlocking {
        val seed = listOf(Note(Kind.REL, "stage", "at ease, not romance"), Note(Kind.USER, "bee", "he keeps 9 hives"))
        personaMemory.seedIfNeeded(seed)
        assertEquals(2, personaMemory.notes().size)

        personaMemory.notes().forEach { memoryRepository.deleteMemory(it.storageKey) }
        personaMemory.seedIfNeeded(seed)
        assertTrue(personaMemory.notes().isEmpty())
    }

    private val startingNotes = listOf(
        Note(Kind.REL, "stage", "at ease, not romance"),
        Note(Kind.OPINION, "hosts", "hosts are scammers with good hair"),
        Note(Kind.THREAD, "boots", "street story: saving for the boots | open"),
        Note(Kind.USER, "bees", "he keeps bees")
    )

    @Test
    fun `seeding that was cut short is finished the next time instead of leaving her with half`() = runBlocking {
        // What a first reply that was cancelled part-way leaves behind: some rows, no marker.
        memoryRepository.saveMemory(Memory("yume.rel.stage", "at ease, not romance", MemoryType.SEMANTIC, 1_000))
        memoryRepository.saveMemory(Memory("yume.opinion.hosts", "hosts are scammers with good hair", MemoryType.SEMANTIC, 1_001))
        assertEquals(2, personaMemory.notes().size)

        personaMemory.seedIfNeeded(startingNotes)

        assertEquals(startingNotes.map { it.storageKey }.toSet(), personaMemory.notes().map { it.storageKey }.toSet())
        // The rows that were there are left as they were, not written a second time.
        assertEquals(1_000L, memoryRepository.getMemory("yume.rel.stage")!!.timestamp)
        // Now it is done, and it stays done.
        personaMemory.notes().forEach { memoryRepository.deleteMemory(it.storageKey) }
        personaMemory.seedIfNeeded(startingNotes)
        assertTrue(personaMemory.notes().isEmpty())
    }

    @Test
    fun `a note she was handed before her first reply is not written over by the starting note of that key`() = runBlocking {
        personaMemory.apply(listOf(Note(Kind.USER, "bees", "he keeps bees and sells the honey")))

        personaMemory.seedIfNeeded(startingNotes)

        val notes = personaMemory.notes()
        assertEquals(4, notes.size)
        assertEquals("he keeps bees and sells the honey", notes.single { it.key == "bees" }.text)
    }

    @Test
    fun `starting notes written after notes she already has are older than every one of them`() = runBlocking {
        // Notes she was handed before her first reply, or a notebook moved here without its first line.
        personaMemory.apply(
            listOf(
                Note(Kind.USER, "bees", "he keeps bees and sells the honey"),
                Note(Kind.THREAD, "rig", "the rig is half done | open")
            )
        )
        val oldestOfHers = personaMemory.notes().minOf { memoryRepository.getMemory(it.storageKey)!!.timestamp }

        personaMemory.seedIfNeeded(startingNotes)

        // Newest first: what she had stays on top, in its order, and the starting notes
        // come after it in theirs. They are not back as her newest notes.
        assertEquals(listOf("rig", "bees", "boots", "hosts", "stage"), personaMemory.notes().map { it.key })
        for (key in listOf("yume.rel.stage", "yume.opinion.hosts", "yume.thread.boots")) {
            assertTrue(key, memoryRepository.getMemory(key)!!.timestamp < oldestOfHers)
        }
        // So when threads and opinions have to make way, a starting one goes before hers.
        assertTrue(
            memoryRepository.getMemory("yume.thread.boots")!!.timestamp <
                memoryRepository.getMemory("yume.thread.rig")!!.timestamp
        )
    }

    @Test
    fun `a notebook that has had its start elsewhere is not given the starting notes again`() = runBlocking {
        assertFalse(personaMemory.isStarted())
        personaMemory.apply(listOf(Note(Kind.USER, "bees", "he keeps bees and sells the honey")))
        // What handing over a notebook copied on another phone records.
        personaMemory.markStarted()
        assertTrue(personaMemory.isStarted())

        personaMemory.seedIfNeeded(startingNotes)

        assertEquals(listOf("bees"), personaMemory.notes().map { it.key })
        // Seeding and emptying both leave a notebook that counts as started.
        val other = PersonaMemory(memoryRepository)
        assertTrue(other.isStarted())
    }

    @Test
    fun `the notebook holds 200 notes, and past that closed threads go first, then old threads and opinions`() = runBlocking {
        assertEquals(200, PersonaNotes.MAX_TOTAL_NOTES)
        var clock = 1_000L
        suspend fun store(note: Note) = memoryRepository.saveMemory(Memory(note.storageKey, note.text, MemoryType.SEMANTIC, clock++))

        // Oldest first: one of each kind that is never taken out, then what can be.
        val kept = listOf(
            Note(Kind.USER, "bees", "he keeps bees"),
            Note(Kind.REL, "stage", "past the polite part"),
            Note(Kind.ME, "soda", "melon soda is mine"),
            Note(Kind.FIX, "emoji", "an emoji at the end of every line read as fake")
        )
        kept.forEach { store(it) }
        store(Note(Kind.OPINION, "old-view", "the oldest view"))
        store(Note(Kind.THREAD, "old-open", "street story: the oldest open thread | open"))
        (1..3).forEach { store(Note(Kind.THREAD, "done-$it", "street story: tab $it is paid | closed")) }
        (1..PersonaNotes.MAX_TOTAL_NOTES - 9).forEach { store(Note(Kind.OPINION, "view-$it", "view number $it")) }
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES, personaMemory.notes().size)

        // Two over the cap: the two oldest closed threads go, although older notes exist.
        personaMemory.apply(listOf(Note(Kind.OPINION, "new-1", "a new view"), Note(Kind.OPINION, "new-2", "another new view")))
        var keys = personaMemory.notes().map { it.key }.toSet()
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES, keys.size)
        assertFalse("done-1" in keys)
        assertFalse("done-2" in keys)
        assertTrue("done-3" in keys)
        assertTrue("old-view" in keys && "old-open" in keys)
        // Moved to her archive, not deleted.
        assertEquals(setOf("done-1", "done-2"), personaMemory.archivedLately(10).map { it.note.key }.toSet())
        assertTrue(personaMemory.archivedLately(10).all { it.why == PersonaMemory.ROOM })

        // Three more: the last closed thread, then the oldest opinion and the oldest open thread.
        personaMemory.apply((3..5).map { Note(Kind.OPINION, "new-$it", "new view $it") })
        keys = personaMemory.notes().map { it.key }.toSet()
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES, keys.size)
        assertFalse("done-3" in keys)
        assertFalse("old-view" in keys)
        assertFalse("old-open" in keys)
        assertTrue("view-1" in keys)
        // What she noted about him, about the two of them and about herself, and what he corrected, stays.
        assertTrue(kept.all { it.key in keys })
    }

    private val staying = listOf(Kind.USER, Kind.REL, Kind.ME, Kind.FIX)

    @Test
    fun `notes about him, the two of them, herself and his corrections are never taken out, however many`() = runBlocking {
        val many = (1..PersonaNotes.MAX_TOTAL_NOTES + 10).map { Note(staying[it % 4], "kept-$it", "kept note number $it") }
        personaMemory.apply(many + Note(Kind.OPINION, "view", "one view"))

        val notes = personaMemory.notes()
        // Nothing was touched: the notes that stay are simply more than the cap, and
        // they do not cost her the one opinion she has.
        assertEquals(many.size + 1, notes.size)
        assertEquals(listOf("one view"), notes.filter { it.kind == Kind.OPINION }.map { it.text })
    }

    @Test
    fun `a thread or an opinion she writes into a notebook full of notes that stay is still there afterwards`() = runBlocking {
        personaMemory.apply((1..PersonaNotes.MAX_TOTAL_NOTES).map { Note(staying[it % 4], "kept-$it", "kept note number $it") })

        // One pass: a thread and an opinion, written with the cap already reached.
        personaMemory.apply(
            listOf(
                Note(Kind.THREAD, "boots", "street story: put the deposit down | open"),
                Note(Kind.OPINION, "his-boss", "his boss is using him")
            )
        )

        val keys = personaMemory.notes().map { it.key }.toSet()
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES + 2, keys.size)
        assertTrue("boots" in keys && "his-boss" in keys)
    }

    @Test
    fun `threads and opinions always have room for forty, and the oldest of them make way past that`() = runBlocking {
        assertEquals(40, PersonaNotes.MIN_THREADS_AND_OPINIONS)
        var clock = 1_000L
        suspend fun store(note: Note) = memoryRepository.saveMemory(Memory(note.storageKey, note.text, MemoryType.SEMANTIC, clock++))
        (1..PersonaNotes.MAX_TOTAL_NOTES - 5).forEach { store(Note(staying[it % 4], "kept-$it", "kept note number $it")) }
        store(Note(Kind.THREAD, "done", "street story: the tab is paid | closed"))
        (1..39).forEach { store(Note(Kind.OPINION, "view-$it", "view number $it")) }

        // 195 notes that stay leave five places under the cap; the room is forty all the same.
        personaMemory.apply(emptyList())
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES - 5 + 40, personaMemory.notes().size)

        // Two more: the closed thread goes first, then the oldest opinion. Not the new ones.
        personaMemory.apply(listOf(Note(Kind.THREAD, "hive", "the second hive is half built | open"), Note(Kind.OPINION, "smoke", "the smoker is overrated")))
        val keys = personaMemory.notes().map { it.key }.toSet()
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES - 5 + 40, keys.size)
        assertFalse("done" in keys)
        assertFalse("view-1" in keys)
        assertTrue("view-2" in keys && "hive" in keys && "smoke" in keys)
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES - 5, personaMemory.notes().count { it.kind in staying })
    }

    @Test
    fun `a note is never taken out by the call that stored it, however many are handed over at once`() = runBlocking {
        memoryRepository.saveMemory(Memory("yume.opinion.old-view", "the oldest view", MemoryType.SEMANTIC, 1_000))
        // A whole notebook handed over in one go, larger than the room for threads and opinions.
        val handed = (1..PersonaNotes.MAX_TOTAL_NOTES + 30).map { Note(Kind.OPINION, "view-$it", "view number $it") }

        personaMemory.apply(handed)

        var keys = personaMemory.notes().map { it.key }.toSet()
        // What was said to be added was added, all of it; the one older note made way.
        assertTrue(handed.all { it.key in keys })
        assertFalse("old-view" in keys)

        // From her next pass on they are notes like any other, and the oldest make way.
        personaMemory.apply(listOf(Note(Kind.OPINION, "new", "a new view")))
        keys = personaMemory.notes().map { it.key }.toSet()
        assertEquals(PersonaNotes.MAX_TOTAL_NOTES, keys.size)
        assertTrue("new" in keys)
        assertFalse("view-1" in keys)
        assertTrue("view-${PersonaNotes.MAX_TOTAL_NOTES + 30}" in keys)
    }

    @Test
    fun `wiping the semantic category on the Memory screen leaves her notebook and its markers alone`() = runBlocking {
        memoryRepository.saveMemory(Memory("favorite_tea", "oolong", MemoryType.SEMANTIC))
        memoryRepository.saveMemory(Memory("macro_hint", "not semantic", MemoryType.PROCEDURAL))
        personaMemory.seedIfNeeded(startingNotes)
        personaMemory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        personaMemory.saveOwnTime(PersonaOwnTime.State(on = true, wake = PersonaOwnTime.Wake.At(1_700_000_000_000)))
        personaMemory.recordReflection(1_700_000_000_500)

        manager.clearMemory(MemoryType.SEMANTIC)

        // The assistant's facts of that category are gone, other categories are untouched.
        assertEquals(null, memoryRepository.getMemory("favorite_tea"))
        assertEquals("not semantic", memoryRepository.getMemory("macro_hint")?.value)
        // Her notebook is not the assistant's memory: every note is still there.
        assertEquals(5, personaMemory.notes().size)
        assertEquals(PersonaOwnTime.Wake.At(1_700_000_000_000), personaMemory.ownTime().wake)
        assertEquals(1_700_000_000_500, personaMemory.lastReflectionAt())
        // And the starting notes are not written again, because the marker survived too.
        personaMemory.notes().forEach { memoryRepository.deleteMemory(it.storageKey) }
        personaMemory.seedIfNeeded(startingNotes)
        assertTrue(personaMemory.notes().isEmpty())
    }

    @Test
    fun `emptying her notebook deletes every note, keeps the markers and is not undone by seeding`() = runBlocking {
        personaMemory.seedIfNeeded(startingNotes)
        personaMemory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        personaMemory.saveOwnTime(PersonaOwnTime.State(on = true, wake = PersonaOwnTime.Wake.At(1_700_000_000_000)))
        memoryRepository.saveMemory(Memory("favorite_tea", "oolong", MemoryType.SEMANTIC))

        assertEquals(5, personaMemory.empty().notes)

        assertTrue(personaMemory.notes().isEmpty())
        assertEquals(PersonaOwnTime.Wake.At(1_700_000_000_000), personaMemory.ownTime().wake)
        // Only her rows were touched.
        assertEquals("oolong", memoryRepository.getMemory("favorite_tea")?.value)
        personaMemory.seedIfNeeded(startingNotes)
        assertTrue(personaMemory.notes().isEmpty())
        assertEquals(0, personaMemory.empty().notes)
    }

    @Test
    fun `a notebook emptied before her first reply is not filled with the starting notes afterwards`() = runBlocking {
        personaMemory.apply(listOf(Note(Kind.USER, "bees", "he keeps bees")))

        assertEquals(1, personaMemory.empty().notes)
        personaMemory.seedIfNeeded(startingNotes)

        assertTrue(personaMemory.notes().isEmpty())
    }

    @Test
    fun `the rows a screen lists leave out her notebook and what the app keeps beside it`() = runBlocking {
        memoryRepository.saveMemory(Memory("favorite_tea", "oolong", MemoryType.SEMANTIC))
        personaMemory.seedIfNeeded(startingNotes)
        personaMemory.apply(listOf(Note(Kind.USER, "hive", "he keeps 9 hives"), Note(Kind.ME, "soda", "melon soda is mine")))
        // Everything the app keeps beside her notes: the state of her own time, the time of
        // her last notebook pass, rows of a deleted chat and a line the notebook could not take.
        personaMemory.saveOwnTime(PersonaOwnTime.State(on = true, wake = PersonaOwnTime.Wake.At(1_700_000_000_000)))
        personaMemory.recordReflection(1_700_000_000_500)
        personaMemory.keepLeftBehind(listOf(kept("chat-a", "m1", "the queen is marked blue", his = true, at = 1_000)))
        personaMemory.recordNotTaken(listOf("mood | x1 | not a kind"))

        val listed = memoryRepository.listedMemories.first()

        // His own stored facts are all there; nothing under her prefix is.
        assertEquals(listOf("favorite_tea"), listed.map { it.key })
        assertTrue(listed.none { it.key.startsWith(PersonaNotes.KEY_PREFIX) })
        assertTrue(listed.none { it.value.contains("hives") || it.value.contains("melon") })
        assertTrue(listed.none { it.value.contains("marked blue") || it.value.contains("not a kind") })
        // The rows are still stored: her notebook is hers to read, and the owner's tools on the card screen read it.
        assertTrue(memoryRepository.allMemories.first().any { it.key.startsWith(PersonaNotes.KEY_PREFIX) })
        // None of what the app keeps beside her notes is a note of hers, or is counted or copied out as one.
        val notes = personaMemory.notes()
        assertEquals(startingNotes.size + 2, notes.size)
        assertEquals(notes.map { it.storageKey }.toSet(), personaMemory.writtenAt().keys)
        val copied = PersonaNotes.export(notes, started = true)
        for (notHers in listOf("marked blue", "not a kind", "1700000000000", "1700000000500", "meta")) {
            assertFalse(notHers, copied.contains(notHers))
        }
        // Emptying her notebook counts and deletes her notes alone: the rest is still what it was.
        assertEquals(startingNotes.size + 2, personaMemory.empty().notes)
        assertEquals(PersonaOwnTime.Wake.At(1_700_000_000_000), personaMemory.ownTime().wake)
        assertEquals(1_700_000_000_500, personaMemory.lastReflectionAt())
        assertEquals(listOf("m1"), personaMemory.leftBehind(0).map { it.message.id })
        assertEquals(listOf("mood | x1 | not a kind"), personaMemory.notTaken())
    }

    @Test
    fun `the time of her last notebook pass is stored and is not a note`() = runBlocking {
        assertEquals(0L, personaMemory.lastReflectionAt())
        personaMemory.recordReflection(1_700_000_000_000)
        assertEquals(1_700_000_000_000, personaMemory.lastReflectionAt())
        assertTrue(personaMemory.notes().isEmpty())
        // It is read from the store, so a new process finds it.
        assertEquals(1_700_000_000_000, PersonaMemory(memoryRepository).lastReflectionAt())
    }

    @Test
    fun `her block is given what the stock context is given, and a lean route holds back the same`() = runBlocking {
        profile = UserProfile(name = "Sam", dateOfBirth = "03/14/1990")
        for ((key, value) in listOf(
            "favorite_tea" to "oolong",
            "home_address" to "12 Fernhill Lane",
            "note_garage" to "Title: garage code 4410",
            "contact_pref_dad" to "Dad||+15550100||",
            "notif_pattern_top_contacts" to "Most contacted people this week: Riya (12 messages)"
        )) {
            memoryRepository.saveMemory(Memory(key, value, MemoryType.SEMANTIC))
        }
        personaMemory.apply(listOf(Note(Kind.USER, "hives", "he keeps 9 hives")))
        database.notificationDao().insertNotification(
            com.opendroid.ai.data.db.entities.NotificationEntity(
                packageName = "com.example.chat", appName = "Chat", title = "Riya",
                text = "the hive inspector comes on friday", contactName = "Riya"
            )
        )

        for (lean in listOf(true, false)) {
            val stock = manager.getRelevantContext("", lean = lean)
            val pieces = manager.contextPieces(lean = lean)

            // Every stored fact she is given stands in the stock context for the same route.
            assertTrue(pieces.facts.isNotEmpty())
            for ((key, value) in pieces.facts) assertTrue("$key lean=$lean", stock.contains("$key: $value"))
            // And what the stock context leaves out, her pieces leave out.
            for (detail in listOf("Fernhill", "4410", "oolong")) {
                assertEquals("$detail lean=$lean", stock.contains(detail), pieces.facts.any { it.second.contains(detail) })
            }
            assertEquals(stock.contains("03/14/1990"), pieces.dateOfBirth == "03/14/1990")
            assertEquals(stock.contains("inspector"), pieces.notifications.contains("inspector"))
            // The notification she is shown is found in the stock context as that context
            // really prints it: this is what ties her block to what the caller read.
            assertEquals(
                if (lean) 0 else 1,
                PersonaEngine.notificationLines(manager.contextPieces(lean = false).notifications, stock).size
            )
            assertEquals(stock.contains("Most contacted"), pieces.notificationPatterns.contains("Most contacted"))
            assertEquals(stock.contains("Location="), pieces.location.isNotEmpty())
            assertEquals("Sam", pieces.ownerName)
            // Never, on any route: a contact's number, or her own notebook.
            val handed = pieces.toString()
            for (never in listOf("+15550100", "9 hives", PersonaNotes.KEY_PREFIX)) {
                assertFalse("$never lean=$lean", handed.contains(never))
            }
        }

        val lean = manager.contextPieces(lean = true)
        assertEquals(listOf("favorite_tea" to "oolong"), lean.facts)
        assertEquals("", lean.dateOfBirth)
        assertEquals("", lean.location)
        assertEquals("", lean.notifications)
        assertEquals("", lean.notificationPatterns)
        assertEquals("", lean.learnedFromUse)
        assertEquals("", lean.planGoal)

        val whole = manager.contextPieces(lean = false)
        assertTrue(whole.facts.contains("home_address" to "12 Fernhill Lane"))
        assertTrue(whole.notifications.contains("the hive inspector comes on friday"))
    }

    @Test
    fun `notebook passes without sight of what she noted about him do not pile up copies in the store`() = runBlocking {
        personaMemory.apply(
            listOf(
                Note(Kind.USER, "tea", "he drinks tea"),
                Note(Kind.THREAD, "hive", "the second hive is half built | open"),
                Note(Kind.OPINION, "smoke", "the smoker is overrated")
            )
        )
        val unseen = PersonaNotes.aboutHim("")

        // A pass that writes the same line again and again adds it once.
        repeat(5) {
            val changes = listOf(Note(Kind.USER, "tea", "he drinks oolong"))
            personaMemory.apply(PersonaNotes.besideUnseen(changes, personaMemory.notes(), unseen))
        }

        val notes = personaMemory.notes()
        assertEquals(4, notes.size)
        assertEquals(
            setOf("he drinks tea", "he drinks oolong"),
            notes.filter { it.kind == Kind.USER }.map { it.text }.toSet()
        )
        // Her thread and her opinion are still there: nothing had to make room.
        assertTrue(notes.any { it.kind == Kind.THREAD })
        assertTrue(notes.any { it.kind == Kind.OPINION })
    }

    @Test
    fun `when each note was written is known by its key, and written again it counts from then`() = runBlocking {
        memoryRepository.saveMemory(Memory("yume.thread.hive", "the second hive is not built | open", MemoryType.SEMANTIC, 5_000))
        memoryRepository.saveMemory(Memory("yume.user.bees", "he keeps bees", MemoryType.SEMANTIC, 7_000))
        personaMemory.recordReflection(9_000)

        assertEquals(mapOf("yume.thread.hive" to 5_000L, "yume.user.bees" to 7_000L), personaMemory.writtenAt())

        personaMemory.apply(listOf(Note(Kind.THREAD, "hive", "the second hive is up | closed")))
        assertTrue(personaMemory.writtenAt().getValue("yume.thread.hive") > 7_000L)
    }

    private fun kept(chat: String, id: String, text: String, his: Boolean, at: Long, badge: String? = null) =
        com.opendroid.ai.data.repository.SessionMessage(
            chat,
            com.opendroid.ai.data.models.ChatMessage(
                id = id,
                text = text,
                sender = if (his) com.opendroid.ai.data.models.ChatMessage.Sender.USER else com.opendroid.ai.data.models.ChatMessage.Sender.AGENT,
                timestamp = at,
                modelBadge = badge
            )
        )

    @Test
    fun `rows kept from a deleted chat are stored until a pass has read them, and are no notes`() = runBlocking {
        assertTrue(personaMemory.leftBehind(0).isEmpty())
        val first = listOf(
            kept("chat-a", "m1", "i keep bees by the way", his = true, at = 1_000, badge = PersonaPrompts.OWNER_TALK_BADGE),
            kept("chat-a", "m2", "of course i do", his = false, at = 1_010, badge = PersonaPrompts.BADGE)
        )
        personaMemory.keepLeftBehind(first)
        // A second chat is deleted later; a row handed over twice is kept once.
        personaMemory.keepLeftBehind(first.take(1) + kept("chat-b", "m3", "nine hives now", his = true, at = 2_000))

        assertEquals(first + kept("chat-b", "m3", "nine hives now", his = true, at = 2_000), personaMemory.leftBehind(0))
        // It is read from the store, so a new process finds it, and only what is newer than the last pass.
        assertEquals(listOf("m3"), PersonaMemory(memoryRepository).leftBehind(1_010).map { it.message.id })
        // They are not notes, and not what the planner or a recall is given.
        assertTrue(personaMemory.notes().isEmpty())
        assertTrue(personaMemory.writtenAt().isEmpty())
        assertFalse(manager.getRelevantContext("bees").contains("i keep bees by the way"))
        assertTrue(manager.searchMemory("bees").isEmpty())

        // A pass read up to the second row: those two go, the third stays.
        personaMemory.dropLeftBehind(1_010)
        assertEquals(listOf("m3"), personaMemory.leftBehind(0).map { it.message.id })
        personaMemory.dropLeftBehind(2_000)
        assertTrue(personaMemory.leftBehind(0).isEmpty())
        // Nothing is left of them in the store.
        assertTrue(memoryRepository.getMemoriesByKeyPrefix("yume.meta.left").isEmpty())
        // Emptying her notebook is about her notes; dropping nothing is no error.
        personaMemory.dropLeftBehind(9_000)
        personaMemory.keepLeftBehind(emptyList())
        assertTrue(personaMemory.leftBehind(0).isEmpty())
    }

    @Test
    fun `only so many rows of deleted chats are held, and the oldest make way`() = runBlocking {
        val many = (1..PersonaMemory.MAX_LEFT_BEHIND_ROWS + 5).map { kept("chat-a", "m$it", "line $it", his = it % 2 == 1, at = it.toLong()) }
        personaMemory.keepLeftBehind(many)
        val held = personaMemory.leftBehind(0)
        assertEquals(PersonaMemory.MAX_LEFT_BEHIND_ROWS, held.size)
        assertEquals("m6", held.first().message.id)
        assertEquals("m${PersonaMemory.MAX_LEFT_BEHIND_ROWS + 5}", held.last().message.id)
    }

    @Test
    fun `lines a pass could not take are kept for the next pass, a few of them and each on one line`() = runBlocking {
        assertTrue(personaMemory.notTaken().isEmpty())
        personaMemory.recordNotTaken(
            listOf("mood | x1 | not a kind", "user | bees", " ", "rel | long | " + "x".repeat(400)) + (1..9).map { "extra | $it | line" }
        )

        val kept = personaMemory.notTaken()
        assertEquals(PersonaMemory.MAX_NOT_TAKEN_LINES, kept.size)
        assertEquals(listOf("mood | x1 | not a kind", "user | bees"), kept.take(2))
        assertEquals(PersonaMemory.MAX_NOT_TAKEN_CHARS, kept[2].length)
        assertTrue(personaMemory.notes().isEmpty())
        assertEquals(kept, PersonaMemory(memoryRepository).notTaken())

        // Once she has been told, the record is gone.
        personaMemory.recordNotTaken(emptyList())
        assertTrue(personaMemory.notTaken().isEmpty())
        personaMemory.recordNotTaken(emptyList())
    }

    // ── Her archive, how she feels, and her marks ────────────────────────────────────

    private suspend fun archiveRows() =
        memoryRepository.getMemoriesByKeyPrefix(PersonaMemory.ARCHIVE_PREFIX).filter { it.key.startsWith(PersonaMemory.ARCHIVE_PREFIX) }

    @Test
    fun `a note written over with other text goes to her archive first, and the same text again keeps no row`() = runBlocking {
        memoryRepository.saveMemory(Memory("yume.me.hair", "i dyed my hair black", MemoryType.SEMANTIC, 5_000))
        personaMemory.updateHow { mapOf("yume.me.hair" to PersonaNotes.How.LIVED) }

        val applied = personaMemory.apply(listOf(Note(Kind.ME, "hair", "back to red"), Note(Kind.ME, "soda", "melon soda is mine")))

        assertEquals(PersonaMemory.Applied(rewritten = 1, added = 1), applied)
        assertEquals("back to red", personaMemory.notes().single { it.key == "hair" }.text)
        val archived = archiveRows().single()
        assertEquals("yume.meta.archive.me.hair.5000", archived.key)
        assertTrue(archived.value, archived.value.contains("\"t\":\"i dyed my hair black\""))
        assertTrue(archived.value, archived.value.contains("\"why\":\"replaced\""))
        assertTrue(archived.value, archived.value.contains("\"how\":\"LIVED\""))
        // What she has under the key now is written again with the same text: nothing to keep.
        assertEquals(PersonaMemory.Applied(0, 0), personaMemory.apply(listOf(Note(Kind.ME, "hair", "back to red"))))
        assertEquals(1, archiveRows().size)
        assertEquals(1, personaMemory.archiveCount())
        // An old text is not something she let go: it is not among what she is shown she let go.
        assertTrue(personaMemory.archivedLately(10).isEmpty())
    }

    @Test
    fun `past the room a thread or an opinion is moved to her archive, not deleted`() = runBlocking {
        var clock = 1_000L
        suspend fun store(note: Note) = memoryRepository.saveMemory(Memory(note.storageKey, note.text, MemoryType.SEMANTIC, clock++))
        store(Note(Kind.THREAD, "done", "street story: the tab is paid | closed"))
        (1..PersonaNotes.MAX_TOTAL_NOTES - 1).forEach { store(Note(Kind.OPINION, "view-$it", "view number $it")) }

        personaMemory.apply(listOf(Note(Kind.OPINION, "new", "a new view")))

        assertFalse(personaMemory.notes().any { it.key == "done" })
        val kept = personaMemory.archivedLately(10).single()
        assertEquals(Note(Kind.THREAD, "done", "street story: the tab is paid | closed"), kept.note)
        assertEquals(PersonaMemory.ROOM, kept.why)
        assertEquals(1_000L, kept.writtenAt)
        assertEquals(null, kept.backAt)
    }

    @Test
    fun `a note she lets go is off her page and out of every reader, and survives a wipe of the Memory screen`() = runBlocking {
        personaMemory.apply(listOf(Note(Kind.OPINION, "hosts", "hosts are scammers with good hair"), Note(Kind.USER, "bees", "he keeps bees")))
        memoryRepository.saveMemory(Memory("favorite_tea", "oolong", MemoryType.SEMANTIC))

        assertEquals(1, personaMemory.fade(listOf("yume.opinion.hosts", "yume.opinion.nothing-here")))

        assertEquals(listOf("bees"), personaMemory.notes().map { it.key })
        assertFalse(personaMemory.writtenAt().containsKey("yume.opinion.hosts"))
        assertFalse(PersonaNotes.export(personaMemory.notes(), started = true).contains("scammers"))
        assertTrue(memoryRepository.listedMemories.first().none { it.value.contains("scammers") })
        assertFalse(manager.getRelevantContext("hosts scammers").contains("scammers"))
        assertTrue(manager.searchMemory("scammers").isEmpty())
        manager.clearMemory(MemoryType.SEMANTIC)
        assertEquals(null, memoryRepository.getMemory("favorite_tea"))
        val faded = personaMemory.archivedLately(10).single()
        assertEquals("hosts are scammers with good hair", faded.note.text)
        assertEquals(PersonaMemory.FADED, faded.why)
        // Held back the way her page is: one that can be about him is not listed where a host could read it.
        assertTrue(personaMemory.archivedLately(10, leaveOut = PersonaNotes.aboutHim("Sam")).isEmpty())
    }

    @Test
    fun `she brings back the newest version of a note she let go, into a free key only, and once`() = runBlocking {
        memoryRepository.saveMemory(Memory("yume.thread.ferry", "i want the night ferry | open", MemoryType.SEMANTIC, 1_000))
        personaMemory.apply(listOf(Note(Kind.THREAD, "ferry", "the night ferry was cancelled | closed")))
        personaMemory.updateHow { it + ("yume.thread.ferry" to PersonaNotes.How.LIVED) }
        personaMemory.fade(listOf("yume.thread.ferry"))
        assertTrue(personaMemory.notes().isEmpty())

        assertTrue(personaMemory.restore("yume.thread.ferry"))

        assertEquals(listOf(Note(Kind.THREAD, "ferry", "the night ferry was cancelled | closed")), personaMemory.notes())
        assertEquals(mapOf("yume.thread.ferry" to PersonaNotes.How.LIVED), personaMemory.how())
        // It is no longer among what she let go, and cannot be brought back over itself.
        assertTrue(personaMemory.archivedLately(10).isEmpty())
        assertFalse(personaMemory.restore("yume.thread.ferry"))
        // A key she has a note under again is never written over from her archive.
        personaMemory.fade(listOf("yume.thread.ferry"))
        personaMemory.apply(listOf(Note(Kind.THREAD, "ferry", "booked the ferry for june | open")))
        assertFalse(personaMemory.restore("yume.thread.ferry"))
        assertEquals("booked the ferry for june | open", personaMemory.notes().single().text)
        // Nothing to bring back, and no note key at all.
        assertFalse(personaMemory.restore("yume.me.nothing"))
        assertFalse(personaMemory.restore("yume.meta.owntime"))
    }

    @Test
    fun `emptying her notebook deletes her archive and her marks with it, says how many, and keeps the started marker`() = runBlocking {
        personaMemory.apply(listOf(Note(Kind.ME, "hair", "black"), Note(Kind.OPINION, "hosts", "scammers")))
        personaMemory.apply(listOf(Note(Kind.ME, "hair", "red")))
        personaMemory.fade(listOf("yume.opinion.hosts"))
        personaMemory.updateHow { it + ("yume.me.hair" to PersonaNotes.How.LIVED) }
        personaMemory.updateMood { listOf(PersonaMood.Feeling("restless", 2, 1_000, PersonaMood.Speed.DAYS)) }
        val before = System.currentTimeMillis()

        assertEquals(PersonaMemory.Emptied(notes = 1, archived = 2), personaMemory.empty())

        assertTrue(personaMemory.notes().isEmpty())
        assertTrue(archiveRows().isEmpty())
        assertTrue(personaMemory.how().isEmpty())
        assertTrue(personaMemory.emptiedAtMillis >= before)
        assertTrue(personaMemory.isStarted())
        // How she feels goes too: her words for a feeling can name him, or anyone.
        assertTrue(personaMemory.mood().isEmpty())
        assertEquals(PersonaMemory.Emptied(0, 0), personaMemory.empty())
    }

    @Test
    fun `a mark of how she knows a note leaves the key with the text it was about`() = runBlocking {
        memoryRepository.saveMemory(Memory("yume.me.hair", "i dyed my hair black", MemoryType.SEMANTIC, 5_000))
        memoryRepository.saveMemory(Memory("yume.user.job", "he works nights at the bakery", MemoryType.SEMANTIC, 6_000))
        memoryRepository.saveMemory(Memory("yume.me.soda", "melon soda is mine", MemoryType.SEMANTIC, 7_000))
        personaMemory.updateHow {
            mapOf("yume.me.hair" to PersonaNotes.How.LIVED, "yume.user.job" to PersonaNotes.How.TOLD, "yume.me.soda" to PersonaNotes.How.LIVED)
        }

        // Written again with the very text it has: the note keeps its age and its mark.
        assertEquals(PersonaMemory.Applied(0, 0), personaMemory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine"))))
        assertEquals(7_000L, personaMemory.writtenAt()["yume.me.soda"])
        assertEquals(PersonaNotes.How.LIVED, personaMemory.how()["yume.me.soda"])

        // Rewritten into a guess: "told" was about the old text, and went to the archive with it.
        assertEquals(PersonaMemory.Applied(1, 0), personaMemory.apply(listOf(Note(Kind.USER, "job", "i think he quit the bakery"))))
        assertEquals(null, personaMemory.how()["yume.user.job"])
        assertTrue(archiveRows().single { it.key.contains("user.job") }.value.contains("\"how\":\"TOLD\""))

        // Let go, and a new note under the key later: the new note has no mark of the old one.
        personaMemory.fade(listOf("yume.me.hair"))
        assertEquals(null, personaMemory.how()["yume.me.hair"])
        personaMemory.apply(listOf(Note(Kind.ME, "hair", "back to red")))
        assertEquals(null, personaMemory.how()["yume.me.hair"])
        assertEquals(mapOf("yume.me.soda" to PersonaNotes.How.LIVED), personaMemory.how())
        // Brought back, the faded one would carry its own mark again; here the key is taken, so nothing comes back.
        assertFalse(personaMemory.restore("yume.me.hair"))

        // A line that comes twice in one write: the later one is the note.
        personaMemory.apply(listOf(Note(Kind.ME, "soda", "melon soda is not mine"), Note(Kind.ME, "soda", "melon soda is mine")))
        assertEquals("melon soda is mine", personaMemory.notes().single { it.key == "soda" }.text)
    }

    @Test
    fun `a mark goes with a thread the notebook had no room for`() = runBlocking {
        var clock = 1_000L
        suspend fun store(note: Note) = memoryRepository.saveMemory(Memory(note.storageKey, note.text, MemoryType.SEMANTIC, clock++))
        store(Note(Kind.THREAD, "done", "street story: the tab is paid | closed"))
        (1..PersonaNotes.MAX_TOTAL_NOTES - 1).forEach { store(Note(Kind.OPINION, "view-$it", "view number $it")) }
        personaMemory.updateHow { mapOf("yume.thread.done" to PersonaNotes.How.LIVED, "yume.opinion.view-5" to PersonaNotes.How.UNSURE) }

        personaMemory.apply(listOf(Note(Kind.OPINION, "new", "a new view")))

        assertEquals(PersonaMemory.ROOM, personaMemory.archivedLately(10).single().why)
        assertEquals(PersonaNotes.How.LIVED, personaMemory.archivedLately(10).single().how)
        assertEquals(mapOf("yume.opinion.view-5" to PersonaNotes.How.UNSURE), personaMemory.how())
    }

    @Test
    fun `every note she let go comes round to her page over the nights, and a back line can reach any of them`() = runBlocking {
        (1..30).forEach {
            memoryRepository.saveMemory(Memory("yume.meta.archive.opinion.view-$it.$it", "{\"t\":\"view $it\",\"w\":$it,\"a\":$it,\"why\":\"faded\"}", MemoryType.SEMANTIC, it.toLong()))
        }
        // An old text she wrote over is kept, and is not among what can come back.
        memoryRepository.saveMemory(Memory("yume.meta.archive.me.hair.1", "{\"t\":\"black\",\"w\":1,\"a\":2,\"why\":\"replaced\"}", MemoryType.SEMANTIC, 2))
        personaMemory.apply(listOf(Note(Kind.ME, "hair", "red"), Note(Kind.OPINION, "view-30", "view 30 again")))

        val newest = (24..29).map { "view-$it" }
        val seen = HashSet<String>()
        for (night in 0L until 6L) {
            val page = personaMemory.archivedLately(10, newest = 6, turn = night)
            assertEquals(10, page.size)
            // The newest are there every night, newest first, and the rest are older ones.
            assertTrue(page.map { it.note.key }.containsAll(newest))
            assertEquals(page.sortedByDescending { it.archivedAt }, page)
            seen += page.map { it.note.key }
        }
        // Over a few nights all 29 she can bring back have been on her page (30 is hers again).
        assertEquals((1..29).map { "view-$it" }.toSet(), seen)
        assertEquals((1..29).map { "yume.opinion.view-$it" }.toSet(), personaMemory.restorableKeys())
        // Without a rotation it is the newest, as before.
        assertEquals((20..29).map { "view-$it" }.reversed(), personaMemory.archivedLately(10).map { it.note.key })
        // An old one off tonight's page comes back all the same.
        assertTrue(personaMemory.restore("yume.opinion.view-2"))
        assertEquals("view 2", personaMemory.notes().single { it.key == "view-2" }.text)
    }

    @Test
    fun `a large archive is never read where her notes are`() = runBlocking {
        personaMemory.apply(listOf(Note(Kind.ME, "soda", "melon soda is mine")))
        (1..1000).forEach {
            memoryRepository.saveMemory(Memory("yume.meta.archive.opinion.view-$it.$it", "{\"t\":\"view $it\",\"w\":$it,\"a\":$it,\"why\":\"faded\"}", MemoryType.SEMANTIC, it.toLong()))
        }

        assertEquals(listOf(Note(Kind.ME, "soda", "melon soda is mine")), personaMemory.notes())
        assertEquals(setOf("yume.me.soda"), personaMemory.writtenAt().keys)
        assertEquals(1000, personaMemory.archiveCount())
        assertEquals(10, personaMemory.archivedLately(10).size)
        assertEquals("view 1000", personaMemory.archivedLately(1).single().note.text)
    }

    @Test
    fun `how she feels and her marks are changed one change at a time, and a mark of a note she no longer has is dropped`() = runBlocking {
        personaMemory.apply(listOf(Note(Kind.ME, "hair", "red"), Note(Kind.USER, "bees", "he keeps bees")))
        kotlinx.coroutines.coroutineScope {
            (1..20).map { index ->
                launch(kotlinx.coroutines.Dispatchers.Default) {
                    personaMemory.updateMood { it + PersonaMood.Feeling("feeling $index", 2, 1_000, PersonaMood.Speed.DAYS) }
                }
            }.joinAll()
        }
        assertEquals(20, personaMemory.mood().size)

        personaMemory.updateHow { mapOf("yume.me.hair" to PersonaNotes.How.LIVED, "yume.user.bees" to PersonaNotes.How.TOLD) }
        personaMemory.fade(listOf("yume.user.bees"))
        personaMemory.updateHow { it + ("yume.me.hair" to PersonaNotes.How.UNSURE) }
        assertEquals(mapOf("yume.me.hair" to PersonaNotes.How.UNSURE), personaMemory.how())
        // A mark for a key that has no note is never kept.
        personaMemory.updateHow { it + ("yume.me.nothing" to PersonaNotes.How.TOLD) }
        assertEquals(setOf("yume.me.hair"), personaMemory.how().keys)
        // None of it is a note, or listed, or copied out.
        assertEquals(setOf("hair", "bees").minus("bees"), personaMemory.notes().map { it.key }.toSet())
        assertTrue(memoryRepository.listedMemories.first().none { it.key.startsWith(PersonaNotes.KEY_PREFIX) })
        assertFalse(PersonaNotes.export(personaMemory.notes(), started = true).contains("feeling"))
    }

    /** The stored profile; none unless a test sets one. */
    private var profile: UserProfile? = null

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
    @Test
    fun `old notes that say i have no thumb or hands are superseded once and nothing else is touched`() = runBlocking {
        personaMemory.apply(
            listOf(
                Note(Kind.ME, "thumb", "i dont have a thumb like he does, i cant scroll or tap anything"),
                Note(Kind.OPINION, "text", "im just text, i can only talk"),
                Note(Kind.ME, "model", "i have no hands on my model, he builds it"),
                Note(Kind.ME, "boots", "boots that sink are a crime"),
                Note(Kind.USER, "hands", "he says he has no hands for the piano")
            )
        )
        assertEquals(2, personaMemory.supersedeSelfLimits())
        val keys = personaMemory.notes().map { it.key }.toSet()
        assertEquals(setOf("model", "boots", "hands"), keys)
        // They are kept (as older versions), never deleted, and never offered back as ones i let go.
        assertEquals(2, personaMemory.archiveCount())
        assertTrue(personaMemory.restorableKeys().isEmpty())
        // Once: a note written later is not looked at again.
        personaMemory.apply(listOf(Note(Kind.ME, "late", "i have no thumb")))
        assertEquals(0, personaMemory.supersedeSelfLimits())
        assertTrue(personaMemory.notes().any { it.key == "late" })
    }
}
