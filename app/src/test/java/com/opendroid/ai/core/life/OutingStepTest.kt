package com.opendroid.ai.core.life

import com.opendroid.ai.core.life.OutingKind.News
import com.opendroid.ai.core.life.OutingKind.Parsed
import com.opendroid.ai.core.life.OutingKind.Why
import com.opendroid.ai.core.life.OutingStep.Next
import com.opendroid.ai.core.life.OutingStep.Verb
import com.opendroid.ai.core.persona.PersonaNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grammar of a `go:` line, and what one step of an outing of hers comes to. */
class OutingStepTest {

    // ── go: ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `the go grammar reads reading and news and nothing else`() {
        val table = listOf(
            "read egg magazine" to Parsed.Read("egg magazine", null),
            "read about the history of ganguro." to Parsed.Read("the history of ganguro", null),
            "read up on 渋谷109" to Parsed.Read("渋谷109", null),
            "look up kogal slang" to Parsed.Read("kogal slang", null),
            "find out who started egg" to Parsed.Read("who started egg", null),
            "\"read https://ja.wikipedia.org/wiki/Egg\"" to Parsed.Read("https://ja.wikipedia.org/wiki/Egg", "https://ja.wikipedia.org/wiki/Egg"),
            "https://example.com/page" to Parsed.Read("https://example.com/page", "https://example.com/page"),
            "Read this https://example.com/a." to Parsed.Read("this https://example.com/a", "https://example.com/a"),
            "news" to Parsed.NewsOf(News.TOP, null),
            "news japan" to Parsed.NewsOf(News.JAPAN, null),
            "News World" to Parsed.NewsOf(News.WORLD, null),
            "news about gyaru fashion" to Parsed.NewsOf(News.TOPIC, "gyaru fashion"),
            "news 渋谷" to Parsed.NewsOf(News.TOPIC, "渋谷")
        )
        for ((written, expected) in table) assertEquals(written, expected, OutingKind.parse(written))
    }

    @Test
    fun `what the grammar does not read stays a thought, with why`() {
        // Phone time on his screen reads since he lends it to her (phase 5, without accounts of her own):
        // `scroll tiktok` and `watch a video` are read now, and not read where his screen is not offered.
        val reading = setOf(OutingKind.Kind.READ, OutingKind.Kind.NEWS)
        assertEquals(Parsed.Phone(OutingKind.Kind.SCROLL, com.opendroid.ai.core.life.phone.HisApps.TIKTOK), OutingKind.parse("scroll tiktok"))
        assertEquals(Parsed.NotRead("scroll tiktok", Why.NOT_ON), OutingKind.parse("scroll tiktok", runnable = reading))
        assertEquals(Parsed.NotRead("scroll the fridge", Why.NOT_AN_APP), OutingKind.parse("scroll the fridge"))
        // Phase 2 reads a camera look; it is not read where none is offered.
        assertEquals(Parsed.Look(OutingKind.LookAt.BACK), OutingKind.parse("look back"))
        assertEquals(Parsed.NotRead("look back", Why.NOT_ON), OutingKind.parse("look back", runnable = setOf(OutingKind.Kind.READ, OutingKind.Kind.NEWS)))
        assertEquals(Parsed.Phone(OutingKind.Kind.WATCH, null, "a video"), OutingKind.parse("watch a video"))
        assertEquals(Parsed.NotRead("watch a video", Why.NOT_ON), OutingKind.parse("watch a video", runnable = reading))
        assertEquals(Parsed.NotRead("", Why.EMPTY), OutingKind.parse("  "))
        assertEquals(Parsed.NotRead("read", Why.EMPTY), OutingKind.parse("read"))
        assertEquals(Parsed.NotRead("read http://example.com", Why.NOT_HTTPS), OutingKind.parse("read http://example.com"))
        assertEquals(Parsed.NotRead("reading list", Why.UNKNOWN), OutingKind.parse("reading list"))
        assertEquals(Parsed.NotRead("news japan", Why.NOT_ON), OutingKind.parse("news japan", runnable = setOf(OutingKind.Kind.READ)))
        assertTrue(OutingKind.isStop("stop"))
        assertTrue(OutingKind.isStop("Stop."))
        assertFalse(OutingKind.isStop("stop reading about egg"))
    }

    // ── A step ───────────────────────────────────────────────────────────────────────

    @Test
    fun `the last do counts and the earlier ones are not run`() {
        val step = OutingStep.parse("hm\ndo: open 1\ndo: search egg magazine 1999")
        assertEquals(Next.Run(Verb.Search("egg magazine 1999")), step.next)
        assertEquals(1, step.earlierDos)
        assertEquals("hm", step.thought)
    }

    @Test
    fun `no do line, or do done, means she is done`() {
        assertEquals(Next.Finished(said = false), OutingStep.parse("boring page").next)
        assertEquals(Next.Finished(said = false), OutingStep.parse("do: done").next)
        assertEquals(Next.Finished(said = true), OutingStep.parse("say: egg is back\ndo: done").next)
    }

    @Test
    fun `a do on the cut-off last line is not run`() {
        val step = OutingStep.parse("ok this one\ndo: open 1\ndo: sea", cutOff = true)
        assertEquals(Next.CutOff("sea"), step.next)
        // A cut-off line that is no do: is kept as a thought.
        val other = OutingStep.parse("do: open 2\nand then i thou", cutOff = true)
        assertEquals(Next.Run(Verb.Open(2)), other.next)
        assertTrue(other.thought.contains("and then i thou"))
    }

    @Test
    fun `a do the app does not read is not run`() {
        assertEquals(Next.NotRead("like 3"), OutingStep.parse("do: like 3").next)
        assertEquals(Next.NotRead("open the second one"), OutingStep.parse("do: open the second one").next)
    }

    @Test
    fun `the verbs read their arguments`() {
        assertEquals(Verb.Open(3), OutingStep.verb("open 3"))
        assertEquals(Verb.Open(3), OutingStep.verb("open [3]"))
        assertEquals(Verb.More, OutingStep.verb("more"))
        assertEquals(Verb.Back, OutingStep.verb("Back."))
        assertEquals(Verb.Follow(null), OutingStep.verb("follow"))
        assertEquals(Verb.Done, OutingStep.verb("done"))
        assertEquals(Verb.Search("渋谷 ギャル"), OutingStep.verb("search 「渋谷 ギャル」"))
        assertEquals(null, OutingStep.verb("open 0"))
        assertEquals(null, OutingStep.verb("search"))
        assertEquals(null, OutingStep.verb("more more"))
    }

    @Test
    fun `say reaches him once in an outing`() {
        val first = OutingStep.parse("say: oi egg had a reboot\nsay: in 2018")
        assertEquals("oi egg had a reboot\nin 2018", first.said)
        val later = OutingStep.parse("say: and another thing", sayUsed = true)
        assertEquals("", later.said)
        assertEquals("and another thing", later.thought)
    }

    @Test
    fun `a command inside a step is never run`() {
        val step = OutingStep.parse(">> open settings\ndo: more")
        assertEquals(1, step.commandsNotRun)
        assertEquals(Next.Run(Verb.More), step.next)
        assertEquals("open settings", step.thought)
    }

    @Test
    fun `notes, feelings and wonders work as in moments, within the step's bounds`() {
        val step = OutingStep.parse(
            """
            note: opinion | egg-mag | egg was the gyaru bible
            note: thread | ganguro | where ganguro started (unsure) | open
            note: opinion | third | one note too many
            feel: smug | strong
            feel: bored | some
            wonder: who started the ganguro look
            wonder: a second one
            """.trimIndent()
        )
        assertEquals(2, step.notes.size)
        val (first, second) = step.notes
        assertEquals(PersonaNotes.How.READ, step.marks[first.storageKey])
        assertEquals(PersonaNotes.How.UNSURE, step.marks[second.storageKey])
        assertEquals(1, step.feelings.size)
        assertEquals(listOf(Wonders.Line.Add("who started the ganguro look")), step.wonders)
        assertTrue(step.thought.contains("one note too many"))
        assertTrue(step.thought.contains("bored"))
        assertTrue(step.thought.contains("a second one"))
    }

    @Test
    fun `her reaction is one kept thought of at most 300 characters`() {
        val step = OutingStep.parse("<< " + "w".repeat(400) + "\ndo: back")
        assertEquals(OutingStep.MAX_THOUGHT_CHARS, step.thought.length)
        assertTrue(step.thought.endsWith("…"))
        assertEquals(Next.Run(Verb.Back), step.next)
    }

    @Test
    fun `a talk label in front of a mark does not unmark it`() {
        assertEquals(Next.Run(Verb.Open(1)), OutingStep.parse("you: do: open 1").next)
        assertEquals(listOf(Wonders.Line.Add("egg")), OutingStep.parse("yume: wonder: egg").wonders)
    }
}
