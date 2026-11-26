package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.BeatParse.Act
import com.opendroid.ai.core.mind.BeatParse.Early
import com.opendroid.ai.core.mind.BeatParse.Speaking
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaSleep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The marks she can write in a beat (§2.5), read on top of a moment's reading, and read again as they stream in. */
class BeatParseTest {

    @Test
    fun `the noises a stance names are hers, from her page on her sound and her card`() {
        assertEquals("un / mm / tch / fuun / hee~ / hah? / pfft / heh / haa / a laugh / none", BeatParse.Sound.OFFERED)
        for ((written, sound) in listOf(
            "tch" to BeatParse.Sound.TCH, "fuun" to BeatParse.Sound.FUUN, "hee~" to BeatParse.Sound.HEE, "hee" to BeatParse.Sound.HEE,
            "hah?" to BeatParse.Sound.HAH, "pfft" to BeatParse.Sound.PFFT, "heh" to BeatParse.Sound.HEH, "haa" to BeatParse.Sound.HAA,
            "a laugh" to BeatParse.Sound.LAUGH, "laugh" to BeatParse.Sound.LAUGH, "un" to BeatParse.Sound.UN
        )) {
            assertEquals(written, Act.Stance("listening", sound), BeatParse.line("stance: listening | mm: $written"))
        }
        // The quiet girl's crisp hai and a soft laugh are not hers: nothing is named by them.
        assertEquals(Act.Stance("listening", null), BeatParse.line("stance: listening | mm: hai"))
        assertEquals(Act.Stance("listening", null), BeatParse.line("stance: listening | mm: soft laugh"))
        // The rules offer no pick-list of noises (none can play yet): her stance in her own words, and a noise she names is read.
        val rules = BeatPrompt.rules(hearsSound = true, ownLife = false, actions = true)
        assertTrue(rules.contains("    stance: <how you listen>   (kept as your stance while you listen)\n"))
        assertFalse(rules.contains("mm: un"))
        assertFalse(rules.contains(BeatParse.Sound.OFFERED))
        // No mark that does nothing is laid out: no want: / project: line, no attend: him or the room, no "nothing more comes of".
        assertFalse(rules.contains("want: / project:"))
        assertFalse(rules.contains("nothing more comes of"))
        assertTrue(rules.contains("attend: my reading") && rules.contains("another attend: ends it"))
        // What she writes under those words is still hers: kept among her thoughts under its word.
        assertTrue(BeatParse.parse("want: a cold can at 4 am").drives.isNotEmpty())
    }

    @Test
    fun `the listening marks are read`() {
        assertEquals(Act.Hush, BeatParse.line("hush"))
        assertEquals(Act.Hush, BeatParse.line("- Hush."))
        assertEquals(Act.Stance("leaning in", BeatParse.Sound.MM), BeatParse.line("stance: leaning in | mm: mm"))
        assertEquals(Act.Stance("", BeatParse.Sound.LAUGH), BeatParse.line("mm: a laugh"))
        assertEquals(Act.Stance("still", BeatParse.Sound.NONE), BeatParse.line("stance: still | mm: none"))
        assertEquals(Act.Ready("Sure, let's go."), BeatParse.line("ready: \"Sure, let's go.\""))
        assertEquals(Act.Ready(null), BeatParse.line("ready: none"))
        assertEquals(Act.Cut(false, "wait, what?"), BeatParse.line("cut: now | wait, what?"))
        assertEquals(Act.Cut(true, "that's not true"), BeatParse.line("cut: at his breath | that's not true"))
        assertEquals(Act.Heard("he wants to go to the station"), BeatParse.line("heard: he wants to go to the station"))
        assertNull(BeatParse.line("cut: now |"))
        // A label in front of a mark does not unmark it.
        assertEquals(Act.Hush, BeatParse.line("Yume: hush"))
        assertNull(BeatParse.line("hushed voices in the hall"))
    }

    @Test
    fun `the marks for being talked over and the open floor are read`() {
        assertEquals(Act.GoOn, BeatParse.line("go on"))
        assertEquals(Act.Stop, BeatParse.line("stop."))
        assertEquals(Act.Yield, BeatParse.line("yield"))
        assertEquals(Act.Hold, BeatParse.line("hold"))
        assertEquals(Act.Change("actually, never mind"), BeatParse.line("change: actually, never mind"))
        assertEquals(Act.Say("hey, you're back"), BeatParse.line("say: hey, you're back"))
        assertEquals(Act.Attend(BeatParse.Attention.READING), BeatParse.line("attend: my reading"))
        assertEquals(Act.Attend(BeatParse.Attention.HIM), BeatParse.line("attend: him"))
        assertEquals(Act.Recall("the station"), BeatParse.line("recall: the station"))
        assertEquals(Act.TalkedOver(TalkedOverChoice.FINISH_THE_CLAUSE), BeatParse.line("when talked over: finish the clause"))
        assertEquals(Act.Drive("want", "to see the sea"), BeatParse.line("want: to see the sea"))
        assertNull(BeatParse.line("when talked over: whatever"))
    }

    @Test
    fun `a whole beat is sorted, and every other line is read as a moment reads it`() {
        val beat = BeatParse.parse(
            listOf(
                "stance: listening | mm: un",
                "heard: he says the train was late",
                "<< he sounds tired",
                "feel: worried about him | strong | hours",
                "note: user | trains | his train is often late",
                "want: to make him laugh",
                "next: 20m",
                ">> set an alarm for 7:30",
                "just a thought of mine"
            ).joinToString("\n")
        )
        assertEquals(Act.Stance("listening", BeatParse.Sound.UN), beat.stance)
        assertEquals(listOf("he says the train was late"), beat.heard)
        assertEquals(listOf(Act.Drive("want", "to make him laugh")), beat.drives)
        assertTrue(beat.moment.thoughts.contains("he sounds tired"))
        assertTrue(beat.moment.thoughts.contains("just a thought of mine"))
        assertEquals(1, beat.moment.feelings.size)
        assertEquals(1, beat.moment.notes.size)
        assertEquals(PersonaOwnTime.Wish.After(20 * 60_000L), beat.moment.wish)
        assertEquals("set an alarm for 7:30", beat.moment.command)
        // Her say: lines are hers to speak, never a moment's message.
        assertEquals("", beat.moment.said)
        assertFalse(beat.passed)
    }

    @Test
    fun `hush with a thought after it keeps the thought, and a beat of hush alone is let pass`() {
        val beat = BeatParse.parse("hush << he is getting to it")
        assertTrue(beat.hush)
        assertEquals("he is getting to it", beat.moment.thoughts)
        assertTrue(BeatParse.parse("hush").passed)
        assertTrue(BeatParse.parse("").passed)
    }

    @Test
    fun `the newest ready line and her says are kept in order, and sleep is read as a moment reads it`() {
        val beat = BeatParse.parse("ready: one\nready: two\nsay: first\nsay: second\nsleep: 8h")
        assertEquals(Act.Ready("two"), beat.ready)
        assertEquals(listOf("first", "second"), beat.says)
        assertEquals(PersonaSleep.Ask.For(8 * 60 * 60_000L), beat.moment.sleep)
    }

    @Test
    fun `half a ready line at the edge of her room is not armed and stays hers as a thought`() {
        val beat = BeatParse.parse("hush\nready: I was going to say that we", cutOff = true)
        assertNull(beat.ready)
        assertTrue(beat.moment.thoughts.contains("ready: I was going to say that we"))
        // A heard line cut short is still what she heard.
        val heard = BeatParse.parse("hush\nheard: he said the", cutOff = true)
        assertEquals(listOf("he said the"), heard.heard)
    }

    @Test
    fun `after meeting a kid, a line to say that reads as sexual is not kept`() {
        val beat = BeatParse.parse("say: you are so sexy\nsay: hello", kid = true)
        assertEquals(listOf("hello"), beat.says)
        assertEquals(1, beat.kidLinesDropped)
        // Her window keeps the beat without it, nor a thought of the same kind; her heard: lines are his words, and stay.
        val many = BeatParse.parse("hush << so sexy\nheard: he said sexy things\n<< she was naked\nready: you are so sexy\nnote: user | likes | tea\nready: sure", kid = true)
        assertEquals("hush\nheard: he said sexy things\nnote: user | likes | tea\nready: sure", many.kept)
        assertEquals(3, many.kidLinesDropped)
        assertEquals(BeatParse.Act.Ready("sure"), many.ready)
        // Without a kid in front of her, nothing of hers is checked, and her beat stays as she wrote it.
        val text = "say: you are so sexy\n<< naked"
        assertEquals(text, BeatParse.parse(text).kept)
        assertEquals(0, BeatParse.parse(text).kidLinesDropped)
        assertTrue(BeatParse.notKeptToSay("cut: now | so sexy", BeatParse.line("cut: now | so sexy"), kid = true))
        assertFalse(BeatParse.notKeptToSay("heard: so sexy", BeatParse.line("heard: so sexy"), kid = true))
        assertFalse(BeatParse.notKeptToSay("say: so sexy", BeatParse.line("say: so sexy"), kid = false))
        // Her want, project, doing, expect and read lines are kept as her thoughts: they are checked as thoughts are.
        val drives = BeatParse.parse("want: to see her naked\ndoing: something sexy\nwant: a walk by the sea\nproject: read more\nhush", kid = true)
        assertEquals(listOf(BeatParse.Act.Drive("want", "a walk by the sea"), BeatParse.Act.Drive("project", "read more")), drives.drives)
        assertEquals(2, drives.kidLinesDropped)
        assertEquals("want: a walk by the sea\nproject: read more\nhush", drives.kept)
        listOf("want:", "project:", "doing:", "expect:", "read:").forEach { mark ->
            assertTrue(mark, BeatParse.notKeptNearKid("$mark so sexy", BeatParse.line("$mark so sexy"), kid = true))
            assertFalse(mark, BeatParse.notKeptNearKid("$mark so sexy", BeatParse.line("$mark so sexy"), kid = false))
            assertFalse(mark, BeatParse.notKeptNearKid("$mark the sea", BeatParse.line("$mark the sea"), kid = true))
        }
        assertFalse(BeatParse.notKeptNearKid("heard: so sexy", BeatParse.line("heard: so sexy"), kid = true))
        // Without a kid in front of her, her drive lines are hers as she wrote them.
        assertEquals(2, BeatParse.parse("want: to see her naked\ndoing: something sexy").drives.size)
    }

    @Test
    fun `while it streams, a line acts once it ends and a say is handed on clause by clause`() {
        val stream = BeatParse.Stream()
        val out = ArrayList<Early>()
        listOf("hu", "sh\nsay: Oh, ", "you're back. I was ", "just thinking about", " you\nheard: x").forEach { out += stream.feed(it) }
        out += stream.finish()
        assertEquals(Early.Line(0, "hush", Act.Hush), out[0])
        val clauses = out.filterIsInstance<Early.Clause>()
        assertEquals(listOf("Oh, you're back.", "I was just thinking about you"), clauses.map { it.text })
        assertEquals(listOf(false, true), clauses.map { it.last })
        assertTrue(clauses.all { it.kind == Speaking.SAY && it.index == 1 })
        val lines = out.filterIsInstance<Early.Line>()
        assertEquals(Act.Say("Oh, you're back. I was just thinking about you"), lines[1].act)
        assertEquals(Act.Heard("x"), lines[2].act)
        // The line comes after its last clause.
        assertTrue(out.indexOf(lines[1]) > out.indexOf(clauses.last()))
    }

    @Test
    fun `a stream that ran out of room hands on nothing of the line it ended in, and keeps it as half`() {
        val stream = BeatParse.Stream()
        val out = ArrayList<Early>()
        out += stream.feed("hush\nready: sounds good\nsay: Oh, you're back. I was just thinking that the")
        out += stream.finish(cutOff = true)
        // The whole clause before the edge was handed on; the half clause after it, and the line's end, never were.
        assertEquals(listOf("Oh, you're back."), out.filterIsInstance<Early.Clause>().map { it.text })
        assertTrue(out.filterIsInstance<Early.Clause>().none { it.last })
        assertEquals(listOf(Act.Hush, Act.Ready("sounds good")), out.filterIsInstance<Early.Line>().map { it.act })
        assertEquals(2, stream.half?.index)
        assertEquals(Act.Say("Oh, you're back. I was just thinking that the"), stream.half?.act)
        // A stream that ended where a line did has no half line, and one not cut off ends its last line.
        val whole = BeatParse.Stream()
        whole.feed("ready: none\n")
        assertTrue(whole.finish(cutOff = true).isEmpty())
        assertNull(whole.half)
        val ended = BeatParse.Stream()
        ended.feed("ready: I think so")
        assertEquals(Act.Ready("I think so"), (ended.finish().single() as Early.Line).act)
        assertNull(ended.half)
    }

    @Test
    fun `a cut now speaks from its bar, a cut at his breath waits, and short clauses join the next`() {
        val stream = BeatParse.Stream()
        val out = stream.feed("cut: now | No, wait. That's wrong.\ncut: at his breath | later, then.\n") + stream.finish()
        val clauses = out.filterIsInstance<Early.Clause>()
        assertEquals(listOf("No, wait.", "That's wrong."), clauses.map { it.text })
        assertTrue(clauses.all { it.kind == Speaking.CUT_NOW && it.index == 0 })
        assertEquals(Act.Cut(true, "later, then."), (out.last() as Early.Line).act)
        // A number's point is not a clause's end.
        val numbers = BeatParse.Stream()
        val said = (numbers.feed("say: It is 3.5 km") + numbers.feed(" away.") + numbers.finish()).filterIsInstance<Early.Clause>()
        assertEquals(listOf("It is 3.5 km away."), said.map { it.text })
    }

    @Test
    fun `japanese ends a clause at its own marks`() {
        val stream = BeatParse.Stream()
        val clauses = (stream.feed("say: おかえりなさい。今日はどうだった？") + stream.finish()).filterIsInstance<Early.Clause>()
        assertEquals(listOf("おかえりなさい。", "今日はどうだった？"), clauses.map { it.text }.filter { it.isNotEmpty() })
        // The line's end is marked even when nothing is left to say after its last clause.
        assertTrue(clauses.last().last)
    }
}
