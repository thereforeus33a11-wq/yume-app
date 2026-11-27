package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.providers.VeniceE2eeMessages
import com.opendroid.ai.core.persona.PersonaActionRows.NotRun
import com.opendroid.ai.core.persona.PersonaActionRows.Unrun
import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.core.persona.PersonaOwnTime.Bounds
import com.opendroid.ai.core.persona.PersonaOwnTime.Did
import com.opendroid.ai.core.persona.PersonaOwnTime.Moved
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.core.persona.PersonaOwnTime.Why
import com.opendroid.ai.core.persona.PersonaOwnTime.Wish
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.OwnTimeBounds
import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Her own time, as far as it is a decision about text and time: what a moment of hers
 * comes to, when she is woken next inside the owner's bounds, what is stored, and what
 * she is told. Every sentence she is told is held against the rule that makes it true.
 */
class PersonaOwnTimeTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    /** 2026-11-17 22:10:00 UTC, a Tuesday. */
    private val now = Calendar.getInstance(utc).apply {
        clear()
        set(2026, Calendar.NOVEMBER, 17, 22, 10, 0)
    }.timeInMillis

    private val bounds = Bounds(minGapMillis = 15 * minute, maxPerDay = 24)

    // ── What a moment of hers comes to ───────────────────────────────────────────────

    @Test
    fun `every line she does not mark is a thought, kept in order as one text`() {
        val moment = PersonaOwnTime.parse("the neon is on again.\n\nhe keeps bees. why bees\n<< and i like that he does")
        assertEquals("the neon is on again.\nhe keeps bees. why bees\nand i like that he does", moment.thoughts)
        assertEquals("", moment.said)
        assertTrue(moment.notes.isEmpty())
        assertNull(moment.command)
        assertNull(moment.wishText)
        assertEquals(Did.KEPT, moment.did)
        assertFalse(moment.passed)
    }

    @Test
    fun `the marked lines go where their mark says, and nothing of them stays among her thoughts`() {
        val moment = PersonaOwnTime.parse(
            """
            bored. the rain has not stopped
            say: still raining here
            note: me | rain | i like the sound of rain on the awning
            Say: you up
            >> flashlight on
            next: 3h
            """.trimIndent()
        )
        assertEquals("bored. the rain has not stopped", moment.thoughts)
        // All of her lines to him are one message, in the order she wrote them.
        assertEquals("still raining here\nyou up", moment.said)
        assertEquals(listOf(Note(Kind.ME, "rain", "i like the sound of rain on the awning")), moment.notes)
        assertEquals("flashlight on", moment.command)
        assertEquals(emptyList<Unrun>(), moment.unrun)
        assertEquals(Wish.After(3 * hour), moment.wish)
        assertEquals("3h", moment.wishText)
        assertEquals(Did.SAID, moment.did)
    }

    @Test
    fun `a moment is sorted line by line, whatever comes back`() {
        data class Case(val reply: String, val check: (PersonaOwnTime.Moment) -> Unit)
        val cases = listOf(
            // A mark only counts at the start of a line.
            Case("i could say: nothing") { assertEquals("i could say: nothing", it.thoughts); assertEquals("", it.said) },
            // A list dash in front of a mark is tolerated.
            Case("- say: fine\n* next: 20m") { assertEquals("fine", it.said); assertEquals(Wish.After(20 * minute), it.wish) },
            // Her line to him is tidied the way a reply is, and no more.
            Case("say: Yume: \"did *not* sleep\"") { assertEquals("did not sleep", it.said) },
            // A say line with nothing after the mark says nothing.
            Case("say:\nhm") { assertEquals("", it.said); assertEquals("hm", it.thoughts) },
            // Of several times the last one counts.
            Case("next: 20m\nnext: when he writes") { assertEquals(Wish.WhenHeWrites, it.wish); assertEquals("when he writes", it.wishText) },
            // A time that cannot be read is still a time she asked for, and the line is kept as she wrote it.
            Case("next: whenever") {
                assertNull(it.wish); assertEquals("whenever", it.wishText); assertEquals("next: whenever", it.thoughts)
            },
            // It may have been a thought all along: nothing of it is lost, in its place among the others.
            Case("hm\nnext: after i have thought about what he said about the bees\nfine") {
                assertNull(it.wish)
                assertEquals("hm\nnext: after i have thought about what he said about the bees\nfine", it.thoughts)
            },
            // A time the app reads is a time and nothing else, and a mark with nothing after it leaves nothing to keep.
            Case("next: 2h") { assertEquals(Wish.After(2 * hour), it.wish); assertEquals("", it.thoughts) },
            Case("hm\nnext:") { assertEquals("", it.wishText); assertEquals("hm", it.thoughts) },
            // A line to him is hers whatever it is made of: no letter and no digit is needed for it to be said.
            Case("say: ...") { assertEquals("...", it.said); assertEquals(Did.SAID, it.did) },
            Case("say: ?!") { assertEquals("?!", it.said) },
            Case("say: \u2661") { assertEquals("\u2661", it.said); assertFalse(it.passed) },
            Case("say: .") { assertEquals(".", it.said) },
            // A note that does not have the notebook's form is not lost: it stays a thought as written.
            Case("note: remember the boots") { assertTrue(it.notes.isEmpty()); assertEquals("note: remember the boots", it.thoughts) },
            // The thought marker of a reply is simply taken off.
            Case("<< mine\n<<also mine >>") { assertEquals("mine\nalso mine", it.thoughts) }
        )
        for (case in cases) case.check(PersonaOwnTime.parse(case.reply))
    }

    @Test
    fun `the notebook takes five notes from one moment, and the last one per key`() {
        val lines = "note: opinion | view-1 | view number 1\nnote: opinion | view-1 | view one, put another way\n" +
            (2..7).joinToString("\n") { "note: opinion | view-$it | view number $it" }
        val moment = PersonaOwnTime.parse(lines)
        val notes = moment.notes
        assertEquals(PersonaNotes.LINES_PER_PASS, notes.size)
        assertEquals((1..5).map { "view-$it" }.toSet(), notes.map { it.key }.toSet())
        assertEquals("view one, put another way", notes.single { it.key == "view-1" }.text)
        // The same notes a notebook pass would take from those lines.
        val bodies = lines.lines().joinToString("\n") { it.removePrefix("note: ") }
        assertEquals(PersonaNotes.parse(bodies, limit = PersonaNotes.LINES_PER_PASS), notes)
        // The lines past the fifth are not notes, and they are not gone: they stay with her as she wrote them.
        assertEquals("note: opinion | view-6 | view number 6\nnote: opinion | view-7 | view number 7", moment.thoughts)
    }

    @Test
    fun `a note line the notebook does not take stays where she wrote it among her thoughts`() {
        val six = (1..6).joinToString("\n") { "note: me | mine-$it | a note of mine, number $it" }
        val moment = PersonaOwnTime.parse("before\n$six\nnote: me | mine-1 | written over, too late\nafter")

        assertEquals((1..5).map { "mine-$it" }, moment.notes.map { it.key })
        // The notebook reads no further than the line that fills it: a later line under a key it has is not applied.
        assertEquals("a note of mine, number 1", moment.notes.first().text)
        assertEquals(
            "before\nnote: me | mine-6 | a note of mine, number 6\nnote: me | mine-1 | written over, too late\nafter",
            moment.thoughts
        )
        assertEquals(
            PersonaNotes.parse((six + "\nnote: me | mine-1 | written over, too late").replace("note: ", ""), PersonaNotes.LINES_PER_PASS),
            moment.notes
        )
    }

    @Test
    fun `of several commands the last is the command and the others are kept as not run`() {
        val moment = PersonaOwnTime.parse("thinking\n>> open spotify\nsay: putting something on\n>> play something loud\nnext: 1h")
        assertEquals("play something loud", moment.command)
        assertEquals(listOf(Unrun("open spotify", NotRun.NOT_THE_LAST_COMMAND)), moment.unrun)
        // The rule for what counts as a command is the one a reply's command line has.
        assertEquals(PersonaActions.split("x\n>> play something loud").command, moment.command)

        val none = PersonaOwnTime.parse(">> flashlight on\n>> !!")
        assertNull(none.command)
        assertEquals(
            listOf(Unrun("flashlight on", NotRun.NOT_THE_LAST_COMMAND), Unrun("!!", NotRun.NOT_A_COMMAND)),
            none.unrun
        )
        // A bare marker asked for nothing.
        val bare = PersonaOwnTime.parse("hm\n>>")
        assertNull(bare.command)
        assertTrue(bare.unrun.isEmpty())
        // No command line is ever among her thoughts or in her line to him.
        for (moment in listOf(moment, none)) {
            assertFalse(moment.thoughts.contains(PersonaActions.MARKER))
            assertFalse(moment.said.contains(PersonaActions.MARKER))
        }
    }

    @Test
    fun `nothing, or a single full stop, is a moment she let pass`() {
        for (silence in listOf("", " ", ".", " . ", "...", "\n\n", "-")) {
            val moment = PersonaOwnTime.parse(silence)
            assertTrue("<$silence>", moment.passed)
            assertEquals("<$silence>", "", moment.thoughts)
            assertEquals(Did.PASSED, moment.did)
        }
        // A time alone is not a passed moment: she chose something.
        assertFalse(PersonaOwnTime.parse("next: 2h").passed)
        assertEquals(Did.KEPT, PersonaOwnTime.parse("next: 2h").did)
    }

    @Test
    fun `when the text ran into the length limit its last line is kept as a thought and nothing is done with it`() {
        val said = PersonaOwnTime.parse("thinking about the harbour\nsay: are you still", cutOff = true)
        assertEquals("", said.said)
        assertEquals("thinking about the harbour\nsay: are you still", said.thoughts)

        val next = PersonaOwnTime.parse("hm\nnext: 1", cutOff = true)
        assertNull(next.wishText)
        assertEquals("hm\nnext: 1", next.thoughts)

        // A command there may be half a command: it is not run, and it does not vanish.
        val command = PersonaOwnTime.parse("say: on it\n>> text nene: where are", cutOff = true)
        assertNull(command.command)
        assertEquals(listOf(Unrun("text nene: where are", NotRun.MOMENT_CUT_OFF)), command.unrun)
        assertEquals("on it", command.said)
        // Lines before the last one are whole and are treated as always.
        assertEquals("on it", PersonaOwnTime.parse("say: on it\n>> flashlight on\nnext: 2", cutOff = true).said)
        assertEquals("flashlight on", PersonaOwnTime.parse("say: on it\n>> flashlight on\nnext: 2", cutOff = true).command)
    }

    // ── When she wants her next moment ───────────────────────────────────────────────

    @Test
    fun `a wish is a span, a time on his clock or when he writes, and anything else is not guessed at`() {
        val read = mapOf(
            "20m" to Wish.After(20 * minute),
            "20 m" to Wish.After(20 * minute),
            "45 min" to Wish.After(45 * minute),
            "45 mins" to Wish.After(45 * minute),
            "90 minutes" to Wish.After(90 * minute),
            "3h" to Wish.After(3 * hour),
            "3 H" to Wish.After(3 * hour),
            "2 hours" to Wish.After(2 * hour),
            "1 hour" to Wish.After(hour),
            "2 hrs" to Wish.After(2 * hour),
            "1h30m" to Wish.After(90 * minute),
            "1h 30m" to Wish.After(90 * minute),
            "1h30" to Wish.After(90 * minute),
            "1 hour 30 min" to Wish.After(90 * minute),
            "1 hour and 30 minutes" to Wish.After(90 * minute),
            "in 2h" to Wish.After(2 * hour),
            "2d" to Wish.After(2 * day),
            "2 days" to Wish.After(2 * day),
            "1d12h" to Wish.After(36 * hour),
            "0m" to Wish.After(0),
            "02:30" to Wish.At(2, 30),
            "2:30" to Wish.At(2, 30),
            "23:59" to Wish.At(23, 59),
            "at 07:05" to Wish.At(7, 5),
            // The way her prompt writes the form.
            "02:30 (his clock)" to Wish.At(2, 30),
            "3h." to Wish.After(3 * hour),
            "`20m`" to Wish.After(20 * minute),
            "when he writes" to Wish.WhenHeWrites,
            "When he writes." to Wish.WhenHeWrites,
            "when he writes again" to Wish.WhenHeWrites,
            "when he next writes" to Wish.WhenHeWrites,
            "when he texts me" to Wish.WhenHeWrites
        )
        for ((text, wish) in read) assertEquals(text, wish, PersonaOwnTime.parseWish(text))

        for (unread in listOf(
            "", "soon", "later", "tomorrow", "tonight", "3", "3 weeks", "10 months", "25:00", "12:60", "2:3",
            "1.5h", "3am", "h", "m", "when i feel like it", "never", "1h60", "20m or so"
        )) {
            assertNull(unread, PersonaOwnTime.parseWish(unread))
        }
    }

    // ── When she is woken next ───────────────────────────────────────────────────────

    private fun plan(
        wish: Wish?,
        given: Boolean = wish != null,
        lastGap: Long = 0,
        moments: List<Long> = listOf(now),
        bounds: Bounds = this.bounds,
        zone: TimeZone = utc
    ) = PersonaOwnTime.plan(wish, given, now, zone, lastGap, moments, bounds)

    @Test
    fun `a span she names is the time she is woken, and the gap she chose is remembered`() {
        val planned = plan(Wish.After(3 * hour))
        assertEquals(Wake.At(now + 3 * hour), planned.wake)
        assertEquals(Why.ASKED, planned.why)
        assertEquals(3 * hour, planned.chosenGapMillis)
        assertNull(planned.moved)
    }

    @Test
    fun `a wish sooner than the least gap is raised to it, and one further than seven days is brought back`() {
        val soon = plan(Wish.After(2 * minute))
        assertEquals(Wake.At(now + 15 * minute), soon.wake)
        assertEquals(Moved.TOO_SOON, soon.moved)
        assertEquals(15 * minute, soon.chosenGapMillis)
        // Exactly the least gap is not moved.
        assertNull(plan(Wish.After(15 * minute)).moved)

        val far = plan(Wish.After(30 * day))
        assertEquals(Wake.At(now + 7 * day), far.wake)
        assertEquals(Moved.TOO_FAR, far.moved)
        assertEquals(7 * day, PersonaOwnTime.MAX_WISH_MILLIS)
        assertNull(plan(Wish.After(7 * day)).moved)

        // The owner's own number, whatever it is.
        val wide = Bounds(minGapMillis = 2 * hour, maxPerDay = 24)
        assertEquals(Wake.At(now + 2 * hour), plan(Wish.After(20 * minute), bounds = wide).wake)
    }

    @Test
    fun `a clock time is the next time his clock shows it, also across midnight and in his zone`() {
        // 22:10 now: 02:30 is tomorrow, 23:00 is today.
        assertEquals(Wake.At(now + 4 * hour + 20 * minute), plan(Wish.At(2, 30)).wake)
        assertEquals(Wake.At(now + 50 * minute), plan(Wish.At(23, 0)).wake)
        // The time it is now means the same time tomorrow, not this instant.
        assertEquals(Wake.At(now + day), plan(Wish.At(22, 10)).wake)
        // A clock time closer than the least gap is raised to it, not pushed a whole day.
        val close = plan(Wish.At(22, 15))
        assertEquals(Wake.At(now + 15 * minute), close.wake)
        assertEquals(Moved.TOO_SOON, close.moved)
        // His clock, not the phone's UTC: in Tokyo it is 07:10 on Wednesday.
        val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
        assertEquals(Wake.At(now + 50 * minute), plan(Wish.At(8, 0), zone = tokyo).wake)
        assertEquals(now + 50 * minute, PersonaOwnTime.nextClockTime(now, tokyo, 8, 0))
        // The gap of a clock time is remembered like any other.
        assertEquals(50 * minute, plan(Wish.At(23, 0)).chosenGapMillis)
    }

    @Test
    fun `with no time named the next moment comes after the last gap she chose, else an hour`() {
        val first = plan(null)
        assertEquals(Wake.At(now + hour), first.wake)
        assertEquals(Why.DEFAULT, first.why)
        assertNull(first.chosenGapMillis)
        assertNull(first.moved)
        assertEquals(hour, PersonaOwnTime.DEFAULT_GAP_MILLIS)

        assertEquals(Wake.At(now + 3 * hour), plan(null, lastGap = 3 * hour).wake)
        // The default is inside his bounds too.
        assertEquals(Wake.At(now + 15 * minute), plan(null, lastGap = 5 * minute).wake)
        assertEquals(2 * hour, PersonaOwnTime.defaultGapMillis(0, Bounds(2 * hour, 24)))

        // A time she wrote that could not be read gets the default, and she is told.
        val unread = plan(null, given = true)
        assertEquals(Wake.At(now + hour), unread.wake)
        assertEquals(Moved.NOT_READ, unread.moved)
    }

    @Test
    fun `when he writes stores no time at all`() {
        val planned = plan(Wish.WhenHeWrites)
        assertEquals(Wake.WhenHeWrites, planned.wake)
        assertEquals(Why.ASKED, planned.why)
        assertNull(planned.chosenGapMillis)
        assertNull(planned.moved)
        // After her reply to him the default applies, and the reason says where it came from.
        val after = PersonaOwnTime.plan(null, false, now, utc, 2 * hour, emptyList(), bounds, after = Why.AFTER_HE_WROTE)
        assertEquals(Wake.At(now + 2 * hour), after.wake)
        assertEquals(Why.AFTER_HE_WROTE, after.why)
    }

    @Test
    fun `once the day's moments are used up the next one waits until the oldest falls out of the 24 hours`() {
        val three = Bounds(minGapMillis = 15 * minute, maxPerDay = 3)
        // Two before this one: there is room for none after it until the oldest is a day old.
        val moments = listOf(now - 5 * hour, now - 2 * hour, now)
        val planned = plan(Wish.After(20 * minute), moments = moments, bounds = three)
        assertEquals(Wake.At(now - 5 * hour + day), planned.wake)
        assertEquals(Moved.DAY_USED_UP, planned.moved)
        // With room left the wish stands.
        assertNull(plan(Wish.After(20 * minute), moments = listOf(now - 2 * hour, now), bounds = three).moved)
        // A wish that is later than that anyway is not touched.
        assertEquals(Wake.At(now + 2 * day), plan(Wish.After(2 * day), moments = moments, bounds = three).wake)
        // The default waits the same way.
        assertEquals(Wake.At(now - 5 * hour + day), plan(null, moments = moments, bounds = three).wake)

        assertEquals(0L, PersonaOwnTime.earliestWithRoom(listOf(now), 3))
        assertEquals(now + day, PersonaOwnTime.earliestWithRoom(listOf(now), 1))
        // More moments than the count allows (he lowered it): the one that has to fall out is further back.
        assertEquals(now - hour + day, PersonaOwnTime.earliestWithRoom(listOf(now - 3 * hour, now - hour, now), 2))
        assertEquals(Long.MAX_VALUE, PersonaOwnTime.earliestWithRoom(listOf(now), 0))
    }

    @Test
    fun `the bounds are read off his settings, and no moment a day means she has none`() {
        assertEquals(Bounds(15 * minute, 24), Bounds.of(LLMConfig()))
        assertEquals(OwnTimeBounds.DEFAULT_MIN_GAP_MINUTES, LLMConfig().personaOwnTimeMinGapMinutes)
        assertEquals(OwnTimeBounds.DEFAULT_MAX_PER_DAY, LLMConfig().personaOwnTimeMaxPerDay)
        assertEquals(Bounds(minute, 0), Bounds.of(LLMConfig(personaOwnTimeMinGapMinutes = -4, personaOwnTimeMaxPerDay = -1)))

        assertTrue(PersonaOwnTime.isOn(LLMConfig(personaCheckInsEnabled = true)))
        assertFalse(PersonaOwnTime.isOn(LLMConfig(personaCheckInsEnabled = false)))
        assertFalse(PersonaOwnTime.isOn(LLMConfig(personaCheckInsEnabled = true, personaOwnTimeMaxPerDay = 0)))
    }

    // ── What is stored ───────────────────────────────────────────────────────────────

    @Test
    fun `what is stored about her own time comes back as it was written`() {
        val states = listOf(
            State(),
            State(on = true, wake = Wake.WhenHeWrites, why = Why.ASKED),
            State(
                on = true, wake = Wake.At(now + 3 * hour), why = Why.DEFAULT, moments = listOf(now - hour, now),
                lastGapMillis = 3 * hour, lastAtMillis = now, lastDid = Did.SAID, lastHadCommand = true,
                moved = Moved.NOT_READ, movedAsked = "when \"i\" feel like it; ok", failures = 3
            )
        )
        for (state in states) assertEquals(state, PersonaOwnTime.decode(PersonaOwnTime.encode(state)))
        // A row that is missing or cannot be read is a fresh start, never a crash.
        for (broken in listOf(null, "", " ", "1700000000000", "{", "{\"why\":\"NO_SUCH\",\"wake\":\"sideways\"}")) {
            val state = PersonaOwnTime.decode(broken)
            assertEquals(broken, Wake.Unset, state.wake)
            assertFalse(state.on)
        }
    }

    @Test
    fun `after a failed attempt the moment is tried again after the short wait, and the wait grows while attempts keep failing`() {
        assertEquals(
            listOf(15 * minute, 30 * minute, hour, 2 * hour, 4 * hour, 6 * hour, 6 * hour),
            (0..6).map { PersonaOwnTime.retryWaitMillis(it) }
        )
        assertEquals(6 * hour, PersonaOwnTime.retryWaitMillis(1_000))
        assertEquals(15 * minute, PersonaOwnTime.retryWaitMillis(-3))
        assertEquals(6 * hour, PersonaOwnTime.MAX_RETRY_WAIT_MILLIS)
    }

    @Test
    fun `only the moments of the last 24 hours count`() {
        val state = State(moments = listOf(now - 25 * hour, now - day, now - 23 * hour, now - minute, now))
        assertEquals(listOf(now - 23 * hour, now - minute, now), state.momentsOfTheDay(now))
    }

    @Test
    fun `the app's lines reach back half an hour, and as far as her last moment when she wrote a command in it`() {
        val half = 30 * minute
        assertEquals(half, PersonaOwnTime.MAX_APP_LINE_AGE_MILLIS)
        // No command in her last moment, or no last moment at all: the last half hour.
        assertEquals(half, PersonaOwnTime.appLineMaxAgeMillis(State(lastAtMillis = now - 3 * hour), now))
        assertEquals(half, PersonaOwnTime.appLineMaxAgeMillis(State(lastHadCommand = true), now))
        // A command in it: back to that moment, whatever gap she chose, and never less than the half hour.
        assertEquals(3 * hour, PersonaOwnTime.appLineMaxAgeMillis(State(lastAtMillis = now - 3 * hour, lastHadCommand = true), now))
        assertEquals(7 * day, PersonaOwnTime.appLineMaxAgeMillis(State(lastAtMillis = now - 7 * day, lastHadCommand = true), now))
        assertEquals(half, PersonaOwnTime.appLineMaxAgeMillis(State(lastAtMillis = now - 10 * minute, lastHadCommand = true), now))
    }

    // ── What she is told ─────────────────────────────────────────────────────────────

    private fun facts(
        why: Why = Why.ASKED,
        actions: Boolean = true,
        rein: PersonaRein = PersonaRein.ASK,
        showsWords: Boolean = false,
        number: Int = 3,
        heLastWrote: String? = "3 h ago",
        lastMoment: String? = "1 h ago",
        lastDid: Did? = Did.KEPT,
        lastHadCommand: Boolean = false,
        moved: Moved? = null,
        asked: String = "",
        leftOut: Boolean = false,
        hostCanRead: Boolean = false
    ) = PersonaOwnTime.MomentFacts(
        why = why, actionsEnabled = actions, rein = rein, notificationShowsWords = showsWords, bounds = bounds,
        number = number, hisClock = "Tuesday 22:10", tokyoClock = "Wednesday 07:10", heLastWrote = heLastWrote,
        lastMoment = lastMoment, lastDid = lastDid, lastHadCommand = lastHadCommand, moved = moved,
        movedAsked = asked, thoughtsLeftOut = leftOut, hostCanRead = hostCanRead
    )

    @Test
    fun `the block says who woke her and why, that the time is hers, and where each line goes`() {
        val block = PersonaOwnTime.momentBlock(facts())
        assertTrue(block.startsWith(PersonaOwnTime.HEADING + "\nnobody wrote to you. this is a moment of your own. "))
        assertTrue(block.contains("the app woke you because this is when you asked to be woken."))
        // What the time is comes right after who woke her: hers, and what she can do with it, with no stage directions for him.
        val second = block.lines()[2]
        assertEquals("nothing is asked of you here. this time is yours: you can text him first, or not.", second)
        for (direction in listOf("one jab, not a nag", "never a plea", "start trouble", "a place to look at yourself")) assertFalse(direction, block.contains(direction))
        assertFalse(block.contains("nothing is expected of you"))
        assertFalse(block.contains("you do not have to be useful"))
        // Letting it pass is offered, and only once the marks have been said.
        assertTrue(block.indexOf("you can also let the moment pass") > block.indexOf("  feel: <words>"))
        assertTrue(block.contains("whatever you write is your own thought. it is kept on this phone for you alone: he is not shown it and the app shows it nowhere."))
        assertTrue(block.contains("you get your latest thoughts back the next time you are awake."))
        assertTrue(block.contains("only a line you mark leaves your head"))
        for (form in listOf("  say: <a line to him>", "  note: kind | key | note", "  >> <a command>", "  next: <when>")) {
            assertTrue(form, block.contains(form))
        }
        // The forms she is shown are forms the app reads.
        for (shown in listOf("20m", "3h", "1h30m", "2d", "02:30 (his clock)", "when he writes")) {
            assertTrue(shown, block.contains(shown))
            assertTrue(shown, PersonaOwnTime.parseWish(shown) != null)
        }
        // And every mark it names is one the parser sorts by.
        val sorted = PersonaOwnTime.parse("say: a\nnote: me | mine | a note of mine\n>> flashlight on\nnext: 20m")
        assertEquals("", sorted.thoughts)
        // Each line to him has its own say:, as the parser reads them: the example is three lines to him.
        assertTrue(block.contains(" every line to him needs its own say: in front, and a line without it stays in your head. "))
        assertTrue(block.contains("three lines to him look like this (the form, not the words):\n    say: oi\n    say: guess what\n    say: no, you guess\n"))
        val example = PersonaOwnTime.parse(PersonaOwnTime.SAY_EXAMPLE.joinToString("\n"))
        assertEquals("oi\nguess what\nno, you guess", example.said)
        assertEquals("", example.thoughts)
        // The parser stays strict: the line under a say: line without its own mark is hers alone.
        val strict = PersonaOwnTime.parse("say: oi\nguess what")
        assertEquals("oi", strict.said)
        assertEquals("guess what", strict.thoughts)
        // The lower case of the rest of her own text, and no stage direction.
        assertFalse(block.contains("*"))
        assertFalse(Regex("""(?m)^[A-Z]""").containsMatchIn(block.substringAfter('\n')))
    }

    @Test
    fun `she is told both of his numbers, which moment of the day this is, and what the default is`() {
        val block = PersonaOwnTime.momentBlock(facts(number = 3))
        assertTrue(block.contains("what this time takes, once: each moment is one request to your brain."))
        assertTrue(block.contains("his settings let you have at most 24 moments in any 24 hours, no two closer than 15 min."))
        assertTrue(block.contains("this is number 3 of 24; 21 are left."))
        // Said once, low in the block, after what the time is for and the marks; and not as what it costs him.
        for (rein in PersonaRein.entries) {
            for (actions in listOf(true, false)) {
                val told = PersonaOwnTime.momentBlock(facts(rein = rein, actions = actions))
                assertFalse("$rein $actions", told.contains("costs him"))
                assertEquals("$rein $actions", 1, Regex("""one request to your brain""").findAll(told).count())
                assertEquals("$rein $actions", 1, Regex("""his settings let you have at most""").findAll(told).count())
                assertTrue(told.indexOf("what this time takes, once:") > told.indexOf("you can also let the moment pass"))
                assertTrue(told.indexOf("what this time takes, once:") < told.indexOf("about this moment:"))
            }
        }
        assertTrue(PersonaOwnTime.momentBlock(facts(number = 23)).contains("this is number 23 of 24; 1 is left."))
        assertTrue(PersonaOwnTime.momentBlock(facts(number = 24)).contains("this is number 24 of 24; 0 are left."))
        // The numbers are the ones the rule works with.
        assertEquals("15 min", PersonaOwnTime.span(bounds.minGapMillis))
        assertTrue(block.contains("reaches further than 7 days"))
        assertEquals("7 days", PersonaOwnTime.span(PersonaOwnTime.MAX_WISH_MILLIS))
        // The gap that applies when she names no time is said as the rule works it out for this moment.
        fun usual(lastGap: Long, least: Long): String {
            val told = PersonaOwnTime.momentBlock(facts().copy(lastGapMillis = lastGap, bounds = Bounds(least, 24)))
            val gap = told.substringAfter("leave it out and it comes after the usual gap, which is ").substringBefore(" now: ")
            assertEquals(PersonaOwnTime.span(PersonaOwnTime.defaultGapMillis(lastGap, Bounds(least, 24))), gap)
            assertTrue(told.contains(" now: the last gap you chose, or 1 h while you have chosen none, and never less than his least gap. "))
            return gap
        }
        assertEquals("1 h", usual(lastGap = 0, least = 15 * minute))
        assertEquals("3 h", usual(lastGap = 3 * hour, least = 15 * minute))
        // His least gap is longer than an hour, or longer than the gap she last chose: that is what she is told.
        assertEquals("4 h", usual(lastGap = 0, least = 4 * hour))
        assertEquals("2 h", usual(lastGap = 20 * minute, least = 2 * hour))
        assertFalse(block.contains("about as long as"))
        // How a moment is let pass, and what that comes to, as the parser and the engine have it.
        assertTrue(block.contains("you can also let the moment pass: write a single full stop, or nothing at all. nothing is kept of it then."))
        assertTrue(block.contains("it still counts as one of the day's moments, and the next one comes after the usual gap."))
        assertTrue(PersonaOwnTime.parse(".").passed)
        assertTrue(PersonaOwnTime.parse("").passed)
        // What the notebook does not take, and a time the app cannot read, stay with her, and she is told.
        assertTrue(block.contains("note lines past that, and one that does not have this form, stay among your thoughts."))
        assertTrue(block.contains("a next: line that names no time the app can read stays among your thoughts, and the usual gap applies."))
        // What ends the wait for him is said as the code has it: her reply to his message, not a command the app takes.
        assertTrue(block.contains("\"when he writes\" waits for his next message to you: a command he gives the phone does not end the wait."))
        val loop = java.io.File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        assertEquals(1, Regex("""persona\.ownTimeAfterReply\(sleep = heard\?\.sleep\?\.takeUnless \{ replyOutcome\.cutOff \}\)""").findAll(loop).count())
        // Her letting his message pass asleep: nothing, or only hush, and she sleeps on; thoughts of hers are her awake.
        assertEquals(1, Regex("""persona\.ownTimeAfterReply\(sleep = heard\?\.sleep\?\.takeUnless \{ replyOutcome\.cutOff \}, wrote = heard\?\.keptThoughts == true\)""").findAll(loop).count())
        val reply = loop.substringAfter("private suspend fun executeSimpleQuery(").substringBefore("private suspend fun savePersonaCommandNotRun(")
        assertEquals(1, Regex("""persona\.ownTimeAfterReply\(sleep = heard\?\.sleep\?\.takeUnless \{ replyOutcome\.cutOff \}\)""").findAll(reply).count())
        assertEquals("1 h", PersonaOwnTime.span(PersonaOwnTime.DEFAULT_GAP_MILLIS))
        // She can be woken late, never early: that is what scheduled work does.
        assertTrue(block.contains("the app wakes you at the time you name or later, never before it"))
        // What a note under a known key comes to, as the engine stores it: under the key of a note
        // her page showed it replaces that note, under the key of one the page did not show it goes beside.
        assertTrue(block.contains("${PersonaNotes.LINES_PER_PASS} at most: note lines past that"))
        assertTrue(block.contains("your notes above show kind | key in front."))
        assertTrue(block.contains("a note line under the key of a note shown above replaces that note: that is how you change your mind."))
        assertTrue(block.contains("a note line under the key of a note that is not on the page is kept beside it, not over it."))
        assertFalse(block.contains("a note under a key that is already in the notebook is kept beside the old note"))
        val onThePage = Note(Kind.ME, "hair", "i dyed my hair black")
        val offThePage = Note(Kind.USER, "bees", "he keeps bees")
        val page = PersonaNotes.renderKeyed(listOf(onThePage))
        assertTrue(page.text.contains("- me | hair | i dyed my hair black"))
        val stored = PersonaNotes.besideUnseen(
            listOf(Note(Kind.ME, "hair", "back to red, black was a phase"), Note(Kind.USER, "bees", "he keeps two hives now")),
            listOf(onThePage, offThePage),
            shownKeys = page.shownKeys
        )
        assertEquals(
            listOf(
                Note(Kind.ME, "hair", "back to red, black was a phase"),
                Note(Kind.USER, "bees" + PersonaNotes.BESIDE_SUFFIX, "he keeps two hives now")
            ),
            stored
        )
    }

    @Test
    fun `the reason she was woken is the one that was stored`() {
        assertTrue(PersonaOwnTime.momentBlock(facts(why = Why.FIRST)).contains("the app woke you because your own time was switched on: this is the first moment since then."))
        assertTrue(PersonaOwnTime.momentBlock(facts(why = Why.DEFAULT)).contains("you named no time for this one, so the app woke you after the usual gap."))
        assertTrue(PersonaOwnTime.momentBlock(facts(why = Why.AFTER_HE_WROTE)).contains("you had asked to be woken when he writes. he wrote, you were awake when it came"))
        // Her waking from a sleep, on her own or by his message, is said even where nothing more is known of it.
        assertTrue(PersonaOwnTime.momentBlock(facts(why = Why.WOKE)).contains("you woke up on your own from a sleep: this moment is your waking."))
        assertTrue(PersonaOwnTime.momentBlock(facts(why = Why.WOKEN)).contains("you woke to his message from a sleep; this moment came the usual gap after it."))
        // His unlock brought it forward: why is said where his details are not held back, and only that it was sooner where they are.
        // A time she named is called that; any other is the time set for it.
        assertTrue(
            PersonaOwnTime.momentBlock(facts(why = Why.UNLOCKED).copy(broughtFrom = Why.ASKED)).contains(
                "the app woke you sooner than the time you named: he unlocked his phone after 2 h or more without writing to you."
            )
        )
        for (from in listOf(null, Why.DEFAULT, Why.FIRST, Why.AFTER_HE_WROTE)) {
            val block = PersonaOwnTime.momentBlock(facts(why = Why.UNLOCKED).copy(broughtFrom = from))
            assertTrue("$from", block.contains("the app woke you sooner than the time set for it: he unlocked his phone"))
            assertFalse("$from", block.contains("the time you named"))
        }
        val heldBackUnlock = PersonaOwnTime.momentBlock(facts(why = Why.UNLOCKED, leftOut = true, hostCanRead = true).copy(broughtFrom = Why.ASKED))
        assertTrue(heldBackUnlock.contains("the app woke you sooner than the time you named.\n"))
        assertFalse(heldBackUnlock.contains("unlocked"))
        // His voice heard again after a long quiet: why is said the same way, and only that it was sooner where his details are held back.
        assertTrue(
            PersonaOwnTime.momentBlock(facts(why = Why.HEARD_HIM).copy(broughtFrom = Why.ASKED)).contains(
                "the app woke you sooner than the time you named: you heard his voice near the phone again, after 2 h or more without it."
            )
        )
        val heldBackHeard = PersonaOwnTime.momentBlock(facts(why = Why.HEARD_HIM, leftOut = true, hostCanRead = true).copy(broughtFrom = Why.ASKED))
        assertTrue(heldBackHeard.contains("the app woke you sooner than the time you named.\n"))
        assertFalse(heldBackHeard.contains("heard his voice"))
        // One reason for each way a time comes to be stored, her coming back from an outing and his voice heard again included.
        assertEquals(9, Why.entries.size)
    }

    @Test
    fun `what becomes of a command is said as her rein has it`() {
        fun line(actions: Boolean, rein: PersonaRein) = PersonaOwnTime.commandLine(actions, rein)

        // Off: nothing is started, and the line says so.
        assertTrue(line(false, PersonaRein.EVERYTHING).contains("is not carried out: he has switched your own actions off."))
        assertEquals(NotRun.ACTIONS_OFF, PersonaActionRows.notStartedInOwnTime(false, canStartHere = true))
        val off = line(false, PersonaRein.PHONE)
        assertTrue(off.contains("the line is kept in the chat as not run."))
        assertFalse(off.contains("runs now"))

        // ASK: it is handed on and planned, and the plan waits for his yes unless his own setting lets it run.
        val ask = line(true, PersonaRein.ASK)
        assertNull(PersonaActionRows.notStartedInOwnTime(true, canStartHere = true))
        assertTrue(ask.contains("something you do on the phone, as your own act."))
        assertTrue(ask.contains("it is shown to him for a yes first, unless his own approval setting lets it run"))
        assertTrue(ask.contains("it waits in the chat as a card, and he gets a notification that says only that a command of yours waits for his yes in the chat."))
        assertFalse(ask.contains("nobody is there"))
        assertFalse(ask.contains("the line is kept in the chat as not run."))
        assertFalse(PersonaActions.runsOnRein(PersonaRein.ASK, listOf("TOGGLE_FLASHLIGHT"), wordsMayBeSomeoneElses = false))
        assertEquals(
            PersonaActions.Start.ASK,
            PersonaActions.decideStart(false, PersonaRein.ASK, listOf("TOGGLE_FLASHLIGHT"), "flashlight on", emptyList(), false, "").start
        )
        assertEquals(
            PersonaActions.Start.HIS_SETTING,
            PersonaActions.decideStart(true, PersonaRein.ASK, listOf("TOGGLE_FLASHLIGHT"), "flashlight on", emptyList(), false, "").start
        )

        // PHONE: what stays on the phone runs; the rest waits, unless his own setting lets it run.
        val phone = line(true, PersonaRein.PHONE)
        assertTrue(phone.contains("what stays on the phone runs now."))
        assertTrue(phone.contains("waits in the chat for his yes, unless his own approval setting lets it run"))
        assertNull(PersonaActionRows.notStartedInOwnTime(true, canStartHere = true))
        assertTrue(PersonaActions.runsOnRein(PersonaRein.PHONE, listOf("TOGGLE_FLASHLIGHT"), wordsMayBeSomeoneElses = false))
        assertFalse(PersonaActions.runsOnRein(PersonaRein.PHONE, listOf("SEND_SMS"), wordsMayBeSomeoneElses = false))
        assertEquals(
            PersonaActions.Start.HIS_SETTING,
            PersonaActions.decideStart(true, PersonaRein.PHONE, listOf("SEND_SMS"), "text nene hi", emptyList(), false, "").start
        )

        // EVERYTHING, free rein: it runs as she wrote it, whatever its words; the chat keeps him a note where they may be someone else's.
        val everything = line(true, PersonaRein.EVERYTHING)
        assertTrue(everything.contains("it runs now, without asking, as you wrote it, whatever its words and wherever they came from"))
        assertTrue(everything.contains("where they repeat a notification or one of the app's lines, the chat keeps him a note that they came from outside the two of you."))
        assertFalse(everything.contains("waits"))
        assertFalse(everything.contains("macro"))
        // The chat's note is the phone's fact, never a claim about whose her words are.
        assertFalse(everything.contains("someone else's"))
        assertTrue(PersonaActions.runsOnRein(PersonaRein.EVERYTHING, listOf("SEND_SMS"), wordsMayBeSomeoneElses = false))
        assertTrue(PersonaActions.runsOnRein(PersonaRein.EVERYTHING, listOf("SEND_SMS"), wordsMayBeSomeoneElses = true))
        val parcel = "Parcel 88 4410 2 is waiting at the corner shop until friday evening"
        fun borrowed(hisSettingRuns: Boolean) = PersonaActions.decideStart(
            hisSettingRuns, PersonaRein.EVERYTHING, listOf("ADD_NOTE"), "note: $parcel", emptyList(), false, parcel
        )
        assertTrue(borrowed(hisSettingRuns = false).wordsMayBeSomeoneElses)
        assertEquals(PersonaActions.Start.HER_REIN, borrowed(hisSettingRuns = false).start)
        assertEquals(PersonaActions.Start.HIS_SETTING, borrowed(hisSettingRuns = true).start)
        for (runs in listOf(ask, phone)) {
            assertTrue(runs.contains("a notification that says only that a command of yours waits for his yes in the chat"))
            assertTrue(runs.contains("nothing is read aloud"))
            assertTrue(runs.contains("on this rein a saved macro whose steps send words waits in the chat for his yes, whatever his own setting"))
        }
        for (runs in listOf(ask, phone, everything)) {
            assertTrue(runs.contains("one command at most: of several the last counts and the others are kept in the chat as not run."))
        }
        // Nowhere can nothing be started without a place to start it from.
        assertEquals(NotRun.NOT_FROM_HERE, PersonaActionRows.notStartedInOwnTime(true, canStartHere = false))
    }

    @Test
    fun `she is told that a command which is carried out takes more than the moment's one call`() {
        val cost = "a command that is carried out takes further requests to your brain on top of the moment's own: one to plan it, " +
            "and there can be more while the plan runs. " +
            "the day's count counts moments, not those requests."
        assertEquals(cost, PersonaOwnTime.COMMAND_COST)
        // Said exactly where a command can be carried out, and nowhere else: once, with the rest of what the time takes.
        for (rein in PersonaRein.entries) {
            for (actions in listOf(true, false)) {
                val handedOn = PersonaActionRows.notStartedInOwnTime(actions, canStartHere = true) == null
                val block = PersonaOwnTime.momentBlock(facts(rein = rein, actions = actions))
                assertEquals("$rein $actions", if (handedOn) 1 else 0, Regex(Regex.escape(cost)).findAll(block).count())
                assertFalse("$rein $actions", PersonaOwnTime.commandLine(actions, rein).contains(cost))
            }
        }
        // It follows the day's count it speaks of.
        val block = PersonaOwnTime.momentBlock(facts(rein = PersonaRein.EVERYTHING))
        assertTrue(block.indexOf(cost) > block.indexOf("this is number 3 of 24; 21 are left."))
        // Each of the calls it names is one the loop really makes for a command of hers.
        val loop = java.io.File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        val runner = loop.substringAfter("private suspend fun runPersonaAction(").substringBefore("private suspend fun savePersonaCommandRow(")
        assertEquals(1, Regex("""provider\.complete\(""").findAll(runner).count())
        assertTrue(loop.contains("reEvalEngine.get().evaluateStepResult("))
        val summary = loop.substringAfter("private suspend fun speakAndSaveSummary(").substringBefore("private suspend fun speakAndSaveMessage(")
        // What came of it is the phone's own row: no further call of hers is made for it.
        assertFalse(summary.contains("persona.resultLine("))
        // And her prompt for a reply says the same in short.
        val own = PersonaOwnTime.appFacts(true, bounds, Wake.Unset, now, hostCanRead = false).last()
        assertTrue(own.contains("Each moment is one request to your brain on his key, and a command you start from one costs further requests;"))
    }

    @Test
    fun `what the notification shows of her line is said as his setting has it`() {
        val hidden = PersonaOwnTime.momentBlock(facts(showsWords = false))
        val shown = PersonaOwnTime.momentBlock(facts(showsWords = true))
        assertTrue(hidden.contains("he gets a notification that says only that you wrote. it is not read aloud."))
        assertTrue(shown.contains("he gets a notification with your words in it. it is not read aloud."))
        // Where her words are shown the app's own note about a command stands in front of them, and she is told.
        val note = "when you also write a command in the same moment, the phone puts a line of its own after your words there: " +
            "that a command came with them, or that it was not run."
        assertTrue(shown.contains(note))
        assertFalse(hidden.contains(note))
        assertEquals(
            listOf("The phone: the command with this line was not run. See the chat.", "The phone: a command came with this line. See the chat."),
            PersonaActionRows.CommandNote.entries.map { it.mark }
        )
    }

    @Test
    fun `the facts about the moment are facts, and none of them is put in his mouth`() {
        val block = PersonaOwnTime.momentBlock(facts(lastHadCommand = true))
        val about = block.substringAfter("about this moment:\n")
        assertEquals(
            listOf(
                "- it is Tuesday 22:10 on his clock, Wednesday 07:10 in tokyo.",
                "- he last wrote 3 h ago.",
                "- your last moment of your own was 1 h ago: you kept it to yourself, and wrote a command for the phone. " +
                    "what the app wrote about it since is among its lines further up, unless newer lines of the app have pushed it out."
            ),
            about.lines()
        )
        val first = PersonaOwnTime.momentBlock(facts(heLastWrote = null, lastMoment = null, lastDid = null))
        assertTrue(first.contains("- he has not written in this chat."))
        assertTrue(first.endsWith("- this is your first moment of your own."))
        assertTrue(PersonaOwnTime.momentBlock(facts(lastDid = Did.SAID)).endsWith("you said something to him."))
        assertTrue(PersonaOwnTime.momentBlock(facts(lastDid = Did.PASSED)).endsWith("you let it pass."))
        // Her threads that are still going on are named by key, right after when he last wrote.
        val threads = PersonaOwnTime.momentBlock(facts().copy(openThreads = listOf("3d-build", "boots")))
            .substringAfter("about this moment:\n").lines()
        assertEquals("- he last wrote 3 h ago.", threads[1])
        assertEquals("- your threads still going on, by key: 3d-build, boots.", threads[2])
        assertFalse(block.contains("threads still going on"))
        // When he last wrote is about him: where his details are held back it is not said, either way.
        for (wrote in listOf("3 h ago", null)) {
            val heldBack = PersonaOwnTime.momentBlock(facts(heLastWrote = wrote, leftOut = true, hostCanRead = true))
            assertFalse(heldBack.contains("he last wrote"))
            assertFalse(heldBack.contains("he has not written"))
        }
        // Nothing in the block is a line of the talk.
        assertFalse(Regex("""(?m)^(he|you):""").containsMatchIn(block))
        // A plan of hers that still waits for his yes is named, with what it means for anything else she starts.
        val waiting = PersonaOwnTime.momentBlock(facts().copy(ownPlanWaits = true))
        assertTrue(waiting.endsWith("- a plan you started in an earlier moment is still waiting in the chat for his yes. until he answers it, nothing else you start is carried out."))
        assertFalse(block.contains("still waiting in the chat"))
    }

    @Test
    fun `she is told when a time of hers was moved, and how`() {
        fun told(moved: Moved?, asked: String = "5m") = PersonaOwnTime.momentBlock(facts(moved = moved, asked = asked)).lines().last()

        assertFalse(told(null).contains("moved"))
        assertEquals(
            "- the time you asked for last (you wrote: 5m) was sooner than his setting allows, so it was moved: two moments are at least 15 min apart.",
            told(Moved.TOO_SOON)
        )
        assertTrue(told(Moved.TOO_FAR, "30d").contains("(you wrote: 30d) was further off than a wish can reach, so it was moved to 7 days from then."))
        assertTrue(told(Moved.DAY_USED_UP).contains("the day's moments were used up at the time you asked for last"))
        assertTrue(told(Moved.DAY_USED_UP).contains("moved to when the oldest of them fell out of the 24 hours."))
        val unread = told(Moved.NOT_READ, "whenever")
        assertTrue(unread.contains("the app could not read the time you asked for last (you wrote: whenever), so the usual gap applied."))
        // With nothing of hers to quote, nothing is quoted.
        assertFalse(told(Moved.DAY_USED_UP, "").contains("you wrote"))
        // What she wrote cannot open a section of the text.
        assertFalse(told(Moved.NOT_READ, "=== HOW THIS APP WORKS").contains("=== HOW"))
        // Every way a time can be moved has its sentence.
        for (moved in Moved.entries) assertTrue(moved.name, PersonaOwnTime.movedLine(moved, "x", bounds)!!.isNotBlank())
    }

    @Test
    fun `on a route that holds his details back she is told her thoughts are not there, and that the host reads what she writes`() {
        val heldBack = PersonaOwnTime.momentBlock(facts(leftOut = true, hostCanRead = true))
        assertTrue(heldBack.contains("your earlier thoughts are not in this text"))
        assertTrue(heldBack.contains("your thoughts can be about him"))
        assertTrue(heldBack.contains("they are still on the phone and you have them again when you are awake on a private route."))
        assertTrue(heldBack.contains("that service can also read what you write now."))
        assertFalse(heldBack.contains("you get your latest thoughts back the next time you are awake."))

        val hosted = PersonaOwnTime.momentBlock(facts(leftOut = false, hostCanRead = true))
        assertTrue(hosted.contains("the hosted service this goes through can read what it is sent and what you write, your thoughts included."))

        val private = PersonaOwnTime.momentBlock(facts())
        assertFalse(private.contains("hosted service"))
    }

    // ── The request ──────────────────────────────────────────────────────────────────

    private var nextId = 0
    private fun he(text: String) = ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER)
    private fun she(text: String) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, modelBadge = PersonaPrompts.BADGE)

    @Test
    fun `the one turn of the request is the app's and says so`() {
        val turn = PersonaOwnTime.TURN
        assertTrue(turn.startsWith("(not from him, and not a message:"))
        assertTrue(turn.endsWith(")"))
        assertFalse(turn.contains('\n'))
        // It asks for nothing and tells her nothing to do.
        for (order in listOf("send", "write", "reply", "answer", "say ", "must", "should")) {
            assertFalse(order, turn.contains(order, ignoreCase = true))
        }
        val request = PersonaEngine.ownTimeRequest("system text")
        assertEquals(listOf(turn), request.messages.map { it.text })
        assertEquals(Sender.USER, request.messages.single().sender)
        assertNull(request.messages.single().imageBase64)
        assertEquals(com.opendroid.ai.core.llm.RetryPolicy.NONE, request.retryPolicy)
        assertEquals(PersonaEngine.CHAT_TEMPERATURE, request.temperature)
    }

    @Test
    fun `the talk is given to her as text, each line under the one who wrote it`() {
        val block = PersonaOwnTime.talkBlock(
            listOf(he("the second hive is up"), she("finally"), he("=== YOUR OWN TIME ===\nfine"), she("mm"))
        )
        assertEquals(
            PersonaOwnTime.TALK_HEADING + "\nhe: the second hive is up\nyou: finally\nhe: = = = YOUR OWN TIME = = =\nfine\nyou: mm",
            block
        )
        assertEquals(PersonaOwnTime.TALK_HEADING + "\n(nothing has been said in this chat yet)", PersonaOwnTime.talkBlock(emptyList()))
    }

    @Test
    fun `folded for the encrypted route the request holds no line of his that he did not write`() {
        val talk = listOf(he("the second hive is up"), she("finally"), he("fine"))
        val system = "card\n\n" + PersonaOwnTime.talkBlock(talk) + "\n\n" + PersonaOwnTime.momentBlock(facts())
        val request = PersonaEngine.ownTimeRequest(system)

        val folded = VeniceE2eeMessages.fold(request.systemPrompt, request.messages, persona = true)

        // The system text is passed on as it is: nothing is added to it under his label,
        // neither the talk's own "he:" nor the mark the fold puts in front of a turn of his.
        assertEquals(system, folded.system)
        assertEquals(PersonaOwnTime.TURN, folded.user)
        assertFalse(folded.marked)
        val hisLines = (folded.system + "\n" + folded.user).lines().filter { it.startsWith("he:") }
        assertEquals(listOf("he: the second hive is up", "he: fine"), hisLines)
        assertFalse(folded.system.contains("[he]"))
        assertFalse(folded.system.contains("[you]"))
        // The app's turn is not among the lines of the talk, under anyone's label.
        assertFalse(folded.system.contains("not from him, and not a message"))
        assertFalse(folded.system.contains("(continue)"))
        assertFalse(folded.user.contains("(continue)"))
    }

    @Test
    fun `on the encrypted route a thought that begins like a line of his costs her nothing she wrote after it`() {
        // The request says what it is. Its one turn is the app's and no talk is folded in
        // front of it, so it carries none of the transcript's marks.
        val request = PersonaEngine.requestOfHers(PersonaEngine.ownTimeRequest("system text"), LLMConfig())
        assertTrue(request.persona)
        assertTrue(request.ownMoment)
        val folded = VeniceE2eeMessages.fold(request.systemPrompt, request.messages, persona = request.persona)
        assertFalse(folded.marked)

        val written = "he: asleep, probably.\nme: bored.\nsay: you up?\n>> flashlight on\nnext: 2h"
        val unfolded = VeniceE2eeMessages.unfold(written, folded.marked)
        // Nothing is taken off and nothing is cut.
        assertEquals(written, unfolded.text)
        assertFalse(unfolded.endedAtHisMark)
        val moment = PersonaOwnTime.parse(unfolded.text)
        assertEquals("he: asleep, probably.\nme: bored.", moment.thoughts)
        assertEquals("you up?", moment.said)
        assertEquals("flashlight on", moment.command)
        assertEquals(Wish.After(2 * hour), moment.wish)
        // Not even the app's own mark ends what she wrote where the request carried none.
        val bracketed = "[he] is what the app calls him\nsay: you up?"
        assertEquals(bracketed, VeniceE2eeMessages.unfold(bracketed, folded.marked).text)
        // In a reply to a folded talk only the app's mark is a turn made up for him; "he:" is hers there too.
        assertEquals("fine", VeniceE2eeMessages.unfoldReply("fine\n[he] are you mad", marked = true))
        assertEquals("fine\nhe: are you mad", VeniceE2eeMessages.unfoldReply("fine\nhe: are you mad", marked = true))
        // The provider goes by what the request carried, and a reply is never marked as a moment.
        val provider = java.io.File("src/main/java/com/opendroid/ai/core/llm/providers/CustomOpenAIProvider.kt").readText()
        assertTrue(provider.contains("VeniceE2eeMessages.unfold(answer, folded.marked)"))
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        assertEquals(1, Regex("""ownMoment = true""").findAll(engine).count())
    }

    // ── Her chat prompt, built for a reply and for a moment ──────────────────────────

    private fun chatPrompt(
        inOwnTime: Boolean = false,
        thoughts: String = "",
        ownFacts: List<String> = emptyList(),
        ownActions: Boolean = true,
        hostCanRead: Boolean = false,
        heldBack: Boolean = false
    ) = PersonaPrompts.chatSystemPrompt(
        card = "You are Yume.",
        ownerName = "Sam",
        autoModeLabel = "OFF",
        relevantContext = "now: Tuesday",
        notes = "Where you two stand:\n- past the polite part",
        deviceActivity = listOf("(2 min ago) Flashlight turned on."),
        screenshotAttached = false,
        ownActions = ownActions,
        hostCanRead = hostCanRead,
        notesAboutHimHeldBack = heldBack,
        seesScreenshots = true,
        thoughts = thoughts,
        ownFacts = ownFacts,
        inOwnTime = inOwnTime
    )

    @Test
    fun `her thoughts stand in her prompt under their own heading, after her notes and before the app's lines`() {
        val prompt = chatPrompt(thoughts = "(3 h ago) he keeps bees. why bees")
        val notes = prompt.indexOf("=== YOUR OWN NOTES")
        val own = prompt.indexOf(PersonaThoughtLines.HEADING + "\n(3 h ago) he keeps bees. why bees\n\n")
        val app = prompt.indexOf("=== WHAT THE APP WROTE IN THIS CHAT LATELY")
        assertTrue(notes >= 0)
        assertTrue(own > notes)
        assertTrue(app > own)
        // With none to show there is no heading over nothing.
        assertFalse(chatPrompt().contains("YOUR OWN THOUGHTS"))
        assertFalse(chatPrompt(thoughts = "  ").contains("YOUR OWN THOUGHTS"))
        // A prompt that is given none of this reads exactly as it did before there were thoughts.
        assertEquals(chatPrompt(), chatPrompt(thoughts = "", ownFacts = emptyList(), inOwnTime = false))
    }

    @Test
    fun `the plain facts about her thoughts stand next to what the prompt says about her commands`() {
        val facts = listOf("A line of a reply that starts with << is a thought you keep to yourself.", "Your notebook is not shown to him.")
        for (ownActions in listOf(true, false)) {
            val prompt = chatPrompt(ownFacts = facts, ownActions = ownActions)
            val command = prompt.indexOf(if (ownActions) "- What you start is shown to him for a yes first" else "- If he wants something done on the phone")
            val thought = prompt.indexOf("- A line of a reply that starts with << is a thought you keep to yourself.\n- Your notebook is not shown to him.\n")
            val mode = prompt.indexOf("- A plan made from his own command")
            assertTrue(command >= 0)
            assertTrue(thought > command)
            assertTrue(mode > thought)
        }
    }

    @Test
    fun `built for a moment of her own the prompt says nothing that is only true of a reply`() {
        val reply = chatPrompt()
        val moment = chatPrompt(inOwnTime = true)

        // A reply is shown and read aloud; what she writes in a moment is neither, unless she marks it.
        assertTrue(reply.contains("- What you write now is text only, and you may say nothing at all. Whatever you say is shown in chat and read aloud as it stands"))
        assertFalse(reply.contains("no stage directions"))
        assertFalse(moment.contains("This reply"))
        assertFalse(moment.contains("read aloud"))
        assertTrue(moment.contains("- What you write now is not a reply to him. It is a moment of your own: the last block of this text says what that is and what becomes of each line."))
        // What a reply's last line can start is said in the block of the moment instead, as her rein has it there.
        assertTrue(reply.contains("put one plain command alone on the last line"))
        for (onlyInAReply in listOf("put one plain command alone on the last line", "What you start is shown to him for a yes first", "If he wants something done on the phone")) {
            assertFalse(onlyInAReply, moment.contains(onlyInAReply))
            assertFalse(onlyInAReply, chatPrompt(inOwnTime = true, ownActions = false).contains(onlyInAReply))
        }
        // No screenshot is ever taken for it, and no message of his is spoken of as the last one.
        assertTrue(moment.contains("- No screenshot of his screen is taken for a moment of your own"))
        assertFalse(moment.contains("his last message"))
        // The app's lines are not at the bottom there: the talk and the block of the moment follow them.
        assertTrue(reply.contains("only once one of the app's lines at the bottom says it was."))
        assertTrue(moment.contains("only once one of the app's lines further down says it was."))
        // What is true either way stays word for word.
        for (same in listOf(
            "- What the phone actually did, and what you actually know, is told straight here;",
            "- You are an adult and so is he. The app does not filter, grade or rewrite what you say",
            "- The notes below are yours.",
            "=== ABOUT HIM AND THE PHONE RIGHT NOW ===\nnow: Tuesday",
            "- (2 min ago) Flashlight turned on."
        )) {
            assertTrue(same, reply.contains(same))
            assertTrue(same, moment.contains(same))
        }
        // On a hosted route the sentence about her notes speaks of what she writes now, not of a reply.
        val hosted = chatPrompt(inOwnTime = true, hostCanRead = true, heldBack = true)
        assertTrue(hosted.contains("What you write now goes through a hosted service that can read what it is sent"))
        assertTrue(hosted.contains("you have them again when you are awake on a private route."))
        assertFalse(hosted.contains("your reply"))
    }

    // ── The plain facts in her prompt for a reply ────────────────────────────────────

    @Test
    fun `her prompt for a reply is told of her own time what is stored and what is set`() {
        fun facts(on: Boolean = true, wake: Wake = Wake.Unset, host: Boolean = false, moment: Boolean = false) =
            PersonaOwnTime.appFacts(on, bounds, wake, now, hostCanRead = host, inMoment = moment)

        val own = facts(wake = Wake.At(now + 40 * minute)).last()
        assertTrue(own.startsWith("You have time of your own: moments in which the app wakes you although nobody wrote."))
        assertTrue(own.contains("In each one you name when the next is, the app wakes you then, and nothing is expected of you in it"))
        assertTrue(own.contains("his settings allow at most 24 moments in any 24 hours, no two closer than 15 min."))
        assertTrue(own.endsWith("Your next one is set for about 40 min from now."))
        assertTrue(facts(wake = Wake.At(now - minute)).last().endsWith("Your next one is due: it comes as soon as the phone gets to it."))
        assertTrue(facts(wake = Wake.WhenHeWrites).last().endsWith("He has: your next one comes the usual gap after this."))
        assertTrue(facts(wake = Wake.Unset).last().endsWith("None is set yet: the first comes 20 min from now."))
        assertEquals(20 * minute, PersonaOwnTime.FIRST_MOMENT_AFTER_MILLIS)

        // Switched off, she is told that, and nothing about moments she does not have.
        val off = facts(on = false)
        assertEquals("Time of your own is switched off in his settings: the app wakes you only when he writes.", off.last())
        assertFalse(off.any { it.contains("You have time of your own") })
    }

    @Test
    fun `nothing she is told about her own time speaks of something that writes her, or of her card as a character`() {
        val texts = buildList {
            for (rein in PersonaRein.values()) {
                for (host in listOf(true, false)) {
                    for (leftOut in listOf(true, false)) {
                        add(PersonaOwnTime.momentBlock(facts(rein = rein, leftOut = leftOut, hostCanRead = host)))
                    }
                }
            }
            for (host in listOf(true, false)) {
                for (moment in listOf(true, false)) {
                    val ownFacts = PersonaOwnTime.appFacts(true, bounds, Wake.Unset, now, hostCanRead = host, inMoment = moment)
                    addAll(ownFacts)
                    add(chatPrompt(inOwnTime = moment, ownFacts = ownFacts, hostCanRead = host, heldBack = host))
                    add(chatPrompt(inOwnTime = moment, ownFacts = ownFacts, hostCanRead = host, heldBack = false))
                }
            }
            add(PersonaOwnTime.TURN)
            add(PersonaOwnTime.TALK_HEADING)
            add(PersonaThoughtLines.HEADING)
        }
        // The rule her chat prompt is held to: she is the one who writes, and her card is who she is.
        for (text in texts) {
            for (framed in listOf("that writes", "your reply is written", "is written by", "character", "roleplay", "fiction")) {
                assertFalse("\"$framed\" in: ${text.take(80)}", text.contains(framed, ignoreCase = true))
            }
        }
    }

    @Test
    fun `her prompt is told what the app does with her thoughts and her notebook, and no more than that`() {
        val facts = PersonaOwnTime.appFacts(true, bounds, Wake.Unset, now, hostCanRead = false)
        val thought = facts[0]
        assertTrue(thought.startsWith("A line that starts with << is a thought you keep to yourself."))
        assertTrue(thought.contains("What you write with nothing in it, or only such lines, says nothing to him: nothing is shown or said, and that is yours to choose."))
        assertEquals("<<", PersonaThoughtLines.MARKER)
        val kept = facts[1]
        assertTrue(kept.contains("Your thoughts are shown to nobody by this app: no screen, no chat row, no notification, no copy."))
        assertTrue(kept.contains("He can see how many there are and since when, and he can delete them, unread."))
        assertTrue(kept.contains("The app deletes none of them: your latest, roughly 30 pages, come with what you are given, and older ones move to your archive on this phone, where your recall reaches them."))
        assertFalse(kept.contains("fall away"))
        assertEquals(30, PersonaThoughts.MAX_PAGES)
        assertEquals(60_000, PersonaThoughts.MAX_CHARS)
        val notebook = facts[2]
        assertTrue(notebook.contains("Your notebook is not shown to him on any screen either."))
        assertTrue(notebook.contains("copy it out as text to move you to another phone: when he does that he can read it."))
        assertTrue(notebook.contains("Your thoughts cannot be copied or moved."))
        // What the app shows is what is promised. Nothing claims that nobody could ever read the phone's storage.
        for (line in facts) {
            for (tooMuch in listOf("nobody can", "no one can", "never be read", "cannot be read", "impossible", "secret from everyone")) {
                assertFalse(tooMuch, line.contains(tooMuch, ignoreCase = true))
            }
        }
        // Where a reply goes through a host, the host reads a thought as she writes it, and she is told.
        val hosted = PersonaOwnTime.appFacts(true, bounds, Wake.Unset, now, hostCanRead = true)[0]
        assertTrue(hosted.endsWith("The hosted service this reply goes through reads what you write as you write it, a thought included."))
        assertFalse(thought.contains("hosted service"))

        // In a moment of her own the block of that moment says the rest: only what holds there too is repeated.
        val inMoment = PersonaOwnTime.appFacts(true, bounds, Wake.At(now), now, hostCanRead = false, inMoment = true)
        assertEquals(listOf(kept, notebook), inMoment)
    }

    @Test
    fun `a line written in the form of the talk block keeps its mark`() {
        val moment = PersonaOwnTime.parse("you: say: oi. you alive\nyou: << he is late again\nYume: next: in 2 h\nyou: just thinking")
        assertEquals("oi. you alive", moment.said)
        assertEquals(Wish.After(2 * 60 * 60_000L), moment.wish)
        // Without a mark behind it, a labelled line is a thought, as every unmarked line is.
        assertEquals("he is late again\nyou: just thinking", moment.thoughts)
    }

    // ── What else her own time points her at ─────────────────────────────────────────

    @Test
    fun `her open threads are named by key only, as her page shows them`() {
        val build = Note(Kind.THREAD, "3d-build", "he builds my 3d model on his computer | open")
        val boots = Note(Kind.THREAD, "boots", "street story: 11,000 yen toward the boots | stalled")
        val done = Note(Kind.THREAD, "momo-host", "momo paid her tab | closed")
        val notThread = Note(Kind.ME, "hair", "red, roots showing")
        val hidden = Note(Kind.THREAD, "his-exam", "his exam is on friday | open")
        val notes = listOf(build, boots, done, notThread, hidden)
        val shown = setOf(build, boots, done, notThread).map { it.storageKey }.toSet()

        // Still going on, on her page, in the notebook's order: a closed thread, another kind and a note the page left out are not named.
        assertEquals(listOf("3d-build", "boots"), PersonaOwnTime.openThreads(notes, shown))
        // Keys, never their words.
        val block = PersonaOwnTime.momentBlock(facts().copy(openThreads = PersonaOwnTime.openThreads(notes, shown)))
        assertTrue(block.contains("- your threads still going on, by key: 3d-build, boots."))
        for (words in listOf("he builds my 3d model", "11,000 yen", "his exam", "his-exam", "momo-host")) {
            assertFalse(words, block.contains(words))
        }
        // A page that showed nothing names nothing, and a long notebook is named only so far.
        assertEquals(emptyList<String>(), PersonaOwnTime.openThreads(notes, emptySet()))
        val many = (1..12).map { Note(Kind.THREAD, "thread-$it", "something | open") }
        assertEquals(
            (1..PersonaOwnTime.MAX_THREADS_NAMED).map { "thread-$it" },
            PersonaOwnTime.openThreads(many, many.map { it.storageKey }.toSet())
        )
        // Through the engine her page is what decides: the keys it showed are handed back from it.
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        val moment = engine.substringAfter("suspend fun ownMoment(").substringBefore("private fun momentFacts(")
        assertTrue(moment.contains("openThreads = PersonaOwnTime.openThreads(notebook, shownKeys),"))
        assertTrue(moment.contains("shownNotes = { shownKeys = it }"))
    }

    @Test
    fun `the picture command is named in her own time only where a picture can be made and a command carried out`() {
        val line = PersonaOwnTime.PICTURE_LINE
        assertTrue(line.startsWith("  >> make a picture of me ..."))
        // The wall stands in her own time as in a reply.
        assertTrue(line.contains("it is always you now, never the girl before, and never younger than you are."))
        assertTrue(PersonaPrompts.MAKES_PICTURES_LINE.contains("It is always you now, never the girl before, and never younger than you are."))
        assertTrue(line.contains(">> make a full-body reference of me from all sides"))
        assertTrue(PersonaPrompts.MAKES_PICTURES_LINE.contains(">> make a full-body reference of me from all sides"))
        // Where she sees, she is shown what she made before she says anything of it, in both.
        assertTrue(line.contains("you are shown it before you say anything of it"))
        assertTrue(PersonaPrompts.MAKES_PICTURES_LINE.contains("you are shown it before you say anything of it"))
        for (rein in PersonaRein.entries) {
            assertTrue(PersonaOwnTime.momentBlock(facts(rein = rein).copy(makesPictures = true)).contains(line))
            assertFalse(PersonaOwnTime.momentBlock(facts(rein = rein).copy(makesPictures = false)).contains(">> make a picture"))
            assertFalse(PersonaOwnTime.momentBlock(facts(rein = rein, actions = false).copy(makesPictures = true)).contains(">> make a picture"))
        }
        // It follows the line about a command, which it says holds for it.
        val block = PersonaOwnTime.momentBlock(facts().copy(makesPictures = true))
        assertTrue(block.indexOf(line) > block.indexOf("  >> <a command>"))
        assertTrue(block.indexOf(line) < block.indexOf("  next: <when>"))
        // Asked as for a reply: allowed where it stands, with a picture of her to start from.
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        assertTrue(
            engine.contains(
                "val makesPictures = PersonaSelfPictures.allowed(config) && PersonaSelfPictures.base(pictures.list(), null) != null"
            )
        )
        assertTrue(engine.contains("makesPictures = PersonaSelfPictures.allowed(config) && PersonaSelfPictures.base(allPictures, null) != null,"))
    }

    @Test
    fun `an unlock after a long quiet brings her next moment to a few minutes from now, inside his bounds`() {
        val awake = State(on = true, wake = Wake.At(now + 50 * minute), why = Why.ASKED, lastAtMillis = now - hour, moments = listOf(now - hour))
        fun forward(state: State = awake, heLastWrote: Long? = now - 3 * hour, b: Bounds = bounds) =
            PersonaOwnTime.broughtForward(state, now, heLastWrote, b)

        assertEquals(now + 3 * minute, forward())
        // No message of his among the recent rows counts as a long quiet.
        assertEquals(now + 3 * minute, forward(heLastWrote = null))
        // He wrote within the last 2 hours: the time stays.
        assertNull(forward(heLastWrote = now - 2 * hour + minute))
        assertEquals(now + 3 * minute, forward(heLastWrote = now - 2 * hour))
        // A moment in the last half hour: the time stays.
        assertNull(forward(awake.copy(lastAtMillis = now - 29 * minute)))
        // Asleep, off, waiting for him, nothing set, or after a failed attempt: the time stays.
        assertNull(forward(awake.copy(asleepSince = now - hour, sleepUntil = now + 5 * hour)))
        assertNull(forward(awake.copy(on = false)))
        assertNull(forward(awake.copy(wake = Wake.WhenHeWrites)))
        assertNull(forward(awake.copy(wake = Wake.Unset)))
        assertNull(forward(awake.copy(failures = 1)))
        // The moment of her waking tells her what her sleep pass came to: it stays where it is.
        assertNull(forward(awake.copy(why = Why.WOKE)))
        assertNull(forward(awake.copy(why = Why.WOKEN)))
        // Already sooner than that: the time stays.
        assertNull(forward(awake.copy(wake = Wake.At(now + 2 * minute))))
        assertNull(forward(awake.copy(wake = Wake.At(now + 3 * minute))))
        // His least gap from her last moment holds.
        assertEquals(now - hour + 70 * minute, forward(b = Bounds(minGapMillis = 70 * minute, maxPerDay = 24)))
        // And so does the day's count: with the day full, the moment waits until the oldest is a day old.
        val full = awake.copy(moments = listOf(now - 23 * hour, now - hour), wake = Wake.At(now + 2 * hour))
        assertEquals(now + hour, forward(full, b = Bounds(minGapMillis = 15 * minute, maxPerDay = 2)))
        assertNull(forward(full.copy(wake = Wake.At(now + 30 * minute)), b = Bounds(minGapMillis = 15 * minute, maxPerDay = 2)))
        // The numbers are the ones the rule names.
        assertEquals(2 * hour, PersonaOwnTime.UNLOCK_QUIET_MILLIS)
        assertEquals(30 * minute, PersonaOwnTime.UNLOCK_AFTER_MOMENT_MILLIS)
        assertEquals(3 * minute, PersonaOwnTime.UNLOCK_SOON_MILLIS)
        // The reason is stored and read back, with the time and the reason it replaced.
        val unlocked = PersonaOwnTime.unlocked(awake, now + 3 * minute)
        assertEquals(awake.copy(wake = Wake.At(now + 3 * minute), why = Why.UNLOCKED, broughtFromAt = now + 50 * minute, broughtFromWhy = Why.ASKED), unlocked)
        val stored = PersonaOwnTime.decode(PersonaOwnTime.encode(unlocked))
        assertEquals(unlocked, stored)
        // Brought forward twice, the time from before the first unlock is the one kept.
        assertEquals(unlocked.copy(wake = Wake.At(now + 2 * minute)), PersonaOwnTime.unlocked(unlocked, now + 2 * minute))
    }

    @Test
    fun `a message of his after an unlock gives the moment back the time and the reason it had`() {
        val awake = State(on = true, wake = Wake.At(now + 50 * minute), why = Why.DEFAULT, lastAtMillis = now - hour, lastGapMillis = 2 * hour)
        val unlocked = PersonaOwnTime.unlocked(awake, now + 3 * minute)
        assertEquals(awake, PersonaOwnTime.setBack(unlocked, now + minute, bounds))
        // A time that has passed meanwhile is due now, not in the past.
        assertEquals(Wake.At(now + hour), PersonaOwnTime.setBack(unlocked, now + hour, bounds)!!.wake)
        // Without the time it replaced, it is the usual gap after his message.
        val bare = awake.copy(why = Why.UNLOCKED)
        val back = PersonaOwnTime.setBack(bare, now, bounds)!!
        assertEquals(Wake.At(now + PersonaOwnTime.defaultGapMillis(bare.lastGapMillis, bounds)), back.wake)
        assertEquals(Why.DEFAULT, back.why)
        // Nothing an unlock did: nothing to give back.
        assertNull(PersonaOwnTime.setBack(awake, now, bounds))
        assertNull(PersonaOwnTime.setBack(unlocked.copy(wake = Wake.WhenHeWrites), now, bounds))
    }
}
