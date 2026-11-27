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

/** The model behind the Mind tab's card and status lines: it only reads. */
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
    fun `the model shows her card as it is stored and has nothing that writes it`() {
        val model = viewModel(store("You are Yume.\n"))
        assertEquals("You are Yume.\n", model.cardText)
        assertFalse(model.isLoading)
        // Only reads: no function of the model changes the card, her notebook or her thoughts.
        val names = PersonaViewModel::class.java.declaredMethods.map { it.name }
        for (writer in listOf("save", "onTextChange", "restoreBundled", "keepEdit", "giveNotes", "emptyNotebook", "emptyThoughts", "copyNotebook")) {
            assertFalse(writer, names.any { it.startsWith(writer) })
        }
    }

    private val startingNotes = listOf(
        Note(Kind.REL, "stage", "at ease, not romance"),
        Note(Kind.THREAD, "boots", "street story: saving for the boots | open")
    )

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
        for (shown in listOf(model.thoughtsLine, model.cardText)) {
            for (word in listOf("bees", "neon", "like")) assertFalse(word, shown.contains(word))
        }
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

}
