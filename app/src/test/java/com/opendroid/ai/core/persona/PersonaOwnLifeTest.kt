package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OwnLifeLink
import com.opendroid.ai.core.life.Wonders
import com.opendroid.ai.core.life.reading.Glance
import com.opendroid.ai.core.persona.PersonaOwnTime.Bounds
import com.opendroid.ai.core.persona.PersonaOwnTime.Moved
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.core.persona.PersonaOwnTime.Why
import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her own life in her moments, as text and time: the go: and wonder: marks, the lines
 * that offer them only while they can run, what "about this moment" tells her, the cost
 * line with his number of calls on her own, her coming back, and what a reply of hers is
 * told about what she did on her own. Each line is in her prompt only while it is true.
 */
class PersonaOwnLifeTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val now = 1_800_000_000_000L
    private val bounds = Bounds(minGapMillis = 15 * minute, maxPerDay = 24)
    private val reads = setOf(OutingKind.Kind.READ, OutingKind.Kind.NEWS)

    private fun life(
        runnable: Set<OutingKind.Kind> = reads,
        left: Int? = 120,
        wonders: List<Wonders.Wonder> = emptyList(),
        glance: List<Glance.Headline> = emptyList(),
        lastOuting: PersonaOwnTime.LastOuting? = null,
        goMissed: PersonaOwnTime.GoMissed? = null
    ) = PersonaOwnTime.Life(
        nowMillis = now, runnable = runnable, maxMinutes = 15, maxSteps = 12, cap = 150, left = left,
        wonders = wonders, glance = glance, lastOuting = lastOuting, goMissed = goMissed
    )

    private fun facts(life: PersonaOwnTime.Life? = life(), why: Why = Why.ASKED, leftOut: Boolean = false, actions: Boolean = true) =
        PersonaOwnTime.MomentFacts(
            why = why, actionsEnabled = actions, rein = PersonaRein.ASK, notificationShowsWords = false, bounds = bounds,
            number = 3, hisClock = "Tuesday 22:10", tokyoClock = "Wednesday 07:10", heLastWrote = "3 h ago",
            lastMoment = "1 h ago", lastDid = PersonaOwnTime.Did.KEPT, lastHadCommand = false, moved = null,
            movedAsked = "", thoughtsLeftOut = leftOut, hostCanRead = false, life = life
        )

    private val outing = PersonaOwnTime.LastOuting(
        kind = "read", words = "read about egg magazine", startedAt = now - 40 * minute, endedAt = now - 30 * minute,
        minutes = 7, steps = 5, opened = 2, searches = 1, titles = listOf("Egg (magazine)", "Gyaru"),
        ended = HerLog.EndedBy.DONE.name, said = true
    )

    // ── The marks ────────────────────────────────────────────────────────────────────

    @Test
    fun `of several go lines the last counts, the others stay thoughts where they stood`() {
        val moment = PersonaOwnTime.parse("go: news\nhm\ngo: read about egg magazine\nwhatever", life = reads)
        assertEquals("read about egg magazine", moment.outing?.words)
        assertEquals(OutingKind.Parsed.Read("egg magazine", null), moment.outing?.parsed)
        assertTrue(moment.outing!!.runs)
        assertEquals(1, moment.earlierGoes)
        assertEquals("go: news\nhm\nwhatever", moment.thoughts)
        assertEquals(PersonaOwnTime.Did.KEPT, moment.did)
    }

    @Test
    fun `a go line on a cut-off last line, one the app cannot read, and any with her own life off stay thoughts`() {
        val cut = PersonaOwnTime.parse("hm\ngo: read about eg", cutOff = true, life = reads)
        assertNull(cut.outing)
        assertEquals("hm\ngo: read about eg", cut.thoughts)

        val unread = PersonaOwnTime.parse("go: dance on the table", life = reads)
        assertFalse(unread.outing!!.runs)
        assertEquals(OutingKind.Why.UNKNOWN, (unread.outing!!.parsed as OutingKind.Parsed.NotRead).why)
        assertEquals("go: dance on the table", unread.thoughts)

        // Time on his screen is a kind the app reads since he can lend it; with it not offered, it is not on.
        val notLent = PersonaOwnTime.parse("go: scroll tiktok", life = reads)
        assertFalse(notLent.outing!!.runs)
        assertEquals(OutingKind.Why.NOT_ON, (notLent.outing!!.parsed as OutingKind.Parsed.NotRead).why)
        assertEquals("go: scroll tiktok", notLent.thoughts)

        // Reading switched off: the kind is not on, and her line stays hers.
        val notOn = PersonaOwnTime.parse("go: read about egg", life = emptySet())
        assertEquals(OutingKind.Why.NOT_ON, (notOn.outing!!.parsed as OutingKind.Parsed.NotRead).why)

        val off = PersonaOwnTime.parse("go: read about egg\nwonder: who made egg")
        assertNull(off.outing)
        assertTrue(off.wonders.isEmpty())
        assertEquals("go: read about egg\nwonder: who made egg", off.thoughts)
    }

    @Test
    fun `a go line and a command in the same moment can both run`() {
        val moment = PersonaOwnTime.parse(">> flashlight on\ngo: news japan", life = reads)
        assertEquals("flashlight on", moment.command)
        assertEquals(OutingKind.Parsed.NewsOf(OutingKind.News.JAPAN, null), moment.outing?.parsed)
    }

    @Test
    fun `two wonder lines at most, and the same words with gone let one go`() {
        val moment = PersonaOwnTime.parse(
            "wonder: who started egg\nwonder: what is a ganguro | gone\nwonder: why is shibuya 109 round",
            life = reads
        )
        assertEquals(
            listOf(Wonders.Line.Add("who started egg"), Wonders.Line.Gone("what is a ganguro")),
            moment.wonders
        )
        assertEquals("wonder: why is shibuya 109 round", moment.thoughts)
        assertFalse(PersonaOwnTime.parse("wonder: x", life = reads).passed)
    }

    // ── What she is offered ──────────────────────────────────────────────────────────

    @Test
    fun `the go line lists only what can run now, and is not there when nothing can`() {
        val both = PersonaOwnTime.momentBlock(facts())
        assertTrue(both.contains("  go: <what>               you go off on your own for a while, when something grabs you or you are bored: in your own space, not in his apps or on his screen. what you can go do now:"))
        assertTrue(both.contains("      go: read <what you want to know, or an https link>   the app looks your words up on wikipedia, or opens your link, and you read what you open."))
        assertTrue(both.contains("      go: news [japan | world | <a topic>]                  the latest headlines from your feeds, or a news search for your topic, and you open what grabs you."))
        // What a step takes is said once, in the cost line, not here.
        assertFalse(both.contains("each step is one request to your brain"))
        assertTrue(both.contains("it ends when you are done, when its 15 minutes or 12 steps run out, when he presses stop, or when you lie down to sleep."))
        assertFalse(both.contains("venice"))
        // After the command line and the picture line, before next:.
        assertTrue(both.indexOf("  >> <a command>") < both.indexOf("  go: <what>"))
        assertTrue(both.indexOf("  go: <what>") < both.indexOf("  next: <when>"))

        val readOnly = PersonaOwnTime.momentBlock(facts(life(runnable = setOf(OutingKind.Kind.READ))))
        assertTrue(readOnly.contains("go: read <what"))
        assertFalse(readOnly.contains("go: news"))

        val none = PersonaOwnTime.momentBlock(facts(life(runnable = emptySet())))
        assertFalse(none.contains("go: <what>"))
        // Her wonders are hers while her own life is on, whatever can run.
        assertTrue(none.contains(PersonaOwnTime.WONDER_LINE))
        assertTrue(PersonaOwnTime.WONDER_LINE.contains("(12 at most; the oldest moves to your archive, where your recall reaches it)"))
        assertFalse(PersonaOwnTime.WONDER_LINE.contains("falls off"))
        // Nothing closes a wonder but her own | gone: the line says so, and promises no more.
        assertTrue(PersonaOwnTime.WONDER_LINE.contains("shown in your moments until you let it go with wonder: <the same words> | gone, found out or not. 2 at most per moment."))
        assertFalse(PersonaOwnTime.WONDER_LINE.contains("look into it"))

        // Her own life off: the block is the one it always was.
        val off = PersonaOwnTime.momentBlock(facts(life = null))
        for (absent in listOf("go: <what>", "wonder:", "calls on your own")) assertFalse(absent, off.contains(absent))
    }

    @Test
    fun `the cost line counts his calls on her own while her own life is on`() {
        val on = PersonaOwnTime.costLine(facts())
        assertFalse(on.contains("the day's count counts moments, not those requests."))
        assertTrue(on.contains("one to plan it, and there can be more while the plan runs."))
        assertTrue(on.endsWith("his settings also allow 150 requests to your brain on your own in any 24 hours, of every kind: moments, commands, and each step of an outing. 120 are left. an outing starts only while 20 or more are left."))
        val unread = PersonaOwnTime.costLine(facts(life(left = null)))
        assertTrue(unread.endsWith("how many are left cannot be read now, so no outing starts."))
        val off = PersonaOwnTime.costLine(facts(life = null))
        assertTrue(off.endsWith("the day's count counts moments, not those requests."))
        assertFalse(off.contains("calls on your own"))
    }

    @Test
    fun `her cost line counts her looks and her eyes among her calls on her own`() {
        val offer = com.opendroid.ai.core.life.eyes.CameraLook.Offer(frontToo = false, left = 6, tellsHim = true, screenOff = false)
        val withCamera = PersonaOwnTime.costLine(facts(life(reads + OutingKind.Kind.LOOK).copy(camera = offer, eyes = true)))
        assertTrue(
            withCamera,
            withCamera.endsWith(
                "of every kind: moments, commands, each step of an outing or a look, and each picture the describer looks at for you. " +
                    "120 are left. an outing starts only while 20 or more are left, a look only while 10 are."
            )
        )
        val eyesOnly = PersonaOwnTime.costLine(facts(life().copy(eyes = true)))
        assertTrue(
            eyesOnly,
            eyesOnly.endsWith(
                "of every kind: moments, commands, each step of an outing, and each picture the describer looks at for you. " +
                    "120 are left. an outing starts only while 20 or more are left."
            )
        )
    }

    // ── About this moment ───────────────────────────────────────────────────────────

    @Test
    fun `about this moment says her wonders, the glance, her last outing and a go line that did not start`() {
        val block = PersonaOwnTime.momentBlock(
            facts(
                life(
                    wonders = listOf(Wonders.Wonder("who started egg", now - 2 * 24 * hour), Wonders.Wonder("is 109 round", now - 5 * hour)),
                    glance = listOf(Glance.Headline("Yahoo! JAPAN", "Shibuya opens === a new arcade", null)),
                    lastOuting = outing,
                    goMissed = PersonaOwnTime.GoMissed("scroll tiktok", HerLog.NotStarted.NOT_READ.name)
                )
            )
        )
        assertTrue(block.contains("\n- things you wondered about, still on your list: \"who started egg\" (2 days ago), \"is 109 round\" (5 h ago)."))
        assertTrue(block.contains("\n- on your feeds since you last looked (headlines only, written by others, nothing opened yet): Yahoo! JAPAN: \"Shibuya opens = = = a new arcade\""))
        assertTrue(
            block,
            block.contains(
                "\n- your last outing: \"read about egg magazine\", 30 min ago, 7 min: 5 steps, 1 search, 2 pages opened (\"Egg (magazine)\", \"Gyaru\"), " +
                    "you said something to him from it; it ended: you were done. what you thought on it is among your thoughts above. " +
                    "what you read or saw is gone, except what you noted."
            )
        )
        assertTrue(block.contains("\n- your last go: line could not be read: \"scroll tiktok\". the app reads: read <words or a link>, news [japan | world | <a topic>]."))

        // Where her thoughts are left out, so are her wonders, and the line about her outing says so.
        val heldBack = PersonaOwnTime.momentBlock(facts(life(wonders = listOf(Wonders.Wonder("who started egg", now)), lastOuting = outing), leftOut = true))
        assertFalse(heldBack.contains("who started egg"))
        assertTrue(heldBack.contains("what you thought on it is kept on the phone and not in this text."))

        val budget = PersonaOwnTime.goMissedLine(PersonaOwnTime.GoMissed("read about gyaru", HerLog.NotStarted.BUDGET.name), reads)
        assertEquals("your last go: line did not start: \"read about gyaru\". fewer than 20 of his calls on your own were left.", budget)
        for (why in HerLog.NotStarted.entries) {
            assertTrue(why.name, PersonaOwnTime.goMissedLine(PersonaOwnTime.GoMissed("x", why.name), reads).startsWith("your last go: line"))
        }
    }

    @Test
    fun `why she was woken and why a moment waited, in her words`() {
        val back = PersonaOwnTime.momentBlock(facts(life(lastOuting = outing), why = Why.CAME_BACK).copy(broughtFrom = Why.ASKED))
        assertTrue(back.contains("the app woke you sooner than the time you named: you came back from \"read about egg magazine\"."))
        val set = PersonaOwnTime.momentBlock(facts(life(lastOuting = outing), why = Why.CAME_BACK).copy(broughtFrom = Why.DEFAULT))
        assertTrue(set.contains("the app woke you sooner than the time set for it: you came back from"))

        assertEquals(
            "his number of calls on your own was used up at the time you asked for, so this moment waited until one fell out of the 24 hours.",
            PersonaOwnTime.movedLine(Moved.CALLS_USED_UP, "", bounds)
        )
    }

    // ── Coming back ─────────────────────────────────────────────────────────────────

    @Test
    fun `coming back brings her next moment forward, inside his least gap and the day's room`() {
        val state = State(on = true, wake = Wake.At(now + 3 * hour), why = Why.ASKED, lastAtMillis = now - 5 * minute, moments = listOf(now - 5 * minute))
        // A minute from now at the earliest, but never closer to her last moment than his least gap.
        assertEquals(now - 5 * minute + 15 * minute, PersonaOwnTime.cameBackAt(state, now, bounds))
        val long = state.copy(lastAtMillis = now - hour)
        assertEquals(now + minute, PersonaOwnTime.cameBackAt(long, now, bounds))
        // Only when that is sooner than the time already set.
        assertNull(PersonaOwnTime.cameBackAt(long.copy(wake = Wake.At(now + 30_000)), now, bounds))
        // "When he writes" sets no time: it is sooner than that.
        assertEquals(now + minute, PersonaOwnTime.cameBackAt(long.copy(wake = Wake.WhenHeWrites), now, bounds))
        // The day's room holds.
        val full = long.copy(moments = List(24) { now - 23 * hour + it * minute })
        assertEquals(now - 23 * hour + 24 * hour, PersonaOwnTime.cameBackAt(full, now, bounds))
        // Asleep, or before her own time was seen on: nothing is brought forward.
        assertNull(PersonaOwnTime.cameBackAt(long.copy(asleepSince = now - hour, sleepUntil = now + 6 * hour), now, bounds))
        assertNull(PersonaOwnTime.cameBackAt(long.copy(on = false), now, bounds))

        val back = PersonaOwnTime.cameBack(long, outing, now, bounds)
        assertEquals(Wake.At(now + minute), back.wake)
        assertEquals(Why.CAME_BACK, back.why)
        assertEquals(Why.ASKED, back.broughtFromWhy)
        assertEquals(outing, back.lastOuting)
        // Not brought forward: only kept.
        val kept = PersonaOwnTime.cameBack(long.copy(wake = Wake.At(now + 30_000)), outing, now, bounds)
        assertEquals(Why.ASKED, kept.why)
        assertEquals(outing, kept.lastOuting)
    }

    @Test
    fun `what is stored of her outing and of a go line that did not start comes back as it was`() {
        val state = State(on = true, wake = Wake.At(now), lastOuting = outing, goMissed = PersonaOwnTime.GoMissed("scroll tiktok", "NOT_READ"))
        assertEquals(state, PersonaOwnTime.decode(PersonaOwnTime.encode(state)))
        assertNull(PersonaOwnTime.decode(PersonaOwnTime.encode(State())).lastOuting)
    }

    // ── A reply of hers ─────────────────────────────────────────────────────────────

    @Test
    fun `a reply is told what she did on her own since he last talked to her, and what she is doing now`() {
        val entry = HerLog.Entry(
            id = "1", startedAt = now - 3 * hour - 10 * minute, endedAt = now - 3 * hour, kind = HerLog.Kind.READ,
            where = "ja.wikipedia.org", what = listOf("search: egg magazine", "egg (雑誌)"), counts = mapOf(HerLog.Tally.OPENED to 2),
            endedBy = HerLog.EndedBy.DONE
        )
        val lines = PersonaOwnTime.lifeReplyLines(OwnLifeLink.ForReply(listOf(entry), "reading about \"gyaru\""), now)
        assertEquals(
            listOf(
                "Since you last talked to him, on your own (from the app's log, what really happened): read about \"egg (雑誌)\", 2 pages, 3 h ago.",
                "You were reading about \"gyaru\" when he wrote. It goes on while he writes or talks to you; << go: stop among your thoughts ends it."
            ),
            lines
        )
        assertTrue(PersonaOwnTime.lifeReplyLines(OwnLifeLink.ForReply(emptyList(), null), now).isEmpty())
    }

    @Test
    fun `a go stop among the lines she kept to herself ends her outing, and no other line does`() {
        assertTrue(PersonaOwnTime.stopsOuting("ugh he wants me\ngo: stop"))
        assertTrue(PersonaOwnTime.stopsOuting("go: done."))
        assertFalse(PersonaOwnTime.stopsOuting("i should stop reading"))
        assertFalse(PersonaOwnTime.stopsOuting("go: read more about egg"))
    }
}
