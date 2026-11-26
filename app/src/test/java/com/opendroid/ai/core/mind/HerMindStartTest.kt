package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import com.opendroid.ai.core.mind.MindRig.Companion.HOUR
import com.opendroid.ai.core.mind.MindRig.Companion.MINUTE
import com.opendroid.ai.core.persona.PersonaMood
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The start of her stream is kept from beat to beat, for the host's cache, and nothing in it is
 * left to go stale without a word (HER_PRINCIPLES 1 and gate 4): her clock, her feelings as they
 * fade, and the pages of her files that fit the talk are told to her as change lines, and the
 * start is made again when she wakes and when her notes changed where her stream did not see.
 * Each test drives her whole mind, and fails when the piece is switched off.
 */
class HerMindStartTest {

    private fun count(text: String, what: String): Int = Regex(Regex.escape(what)).findAll(text).count()

    @Test
    fun `her clock is told in her first beat and whenever its hour changes while she is with him, and not in between`() = runTest {
        // Tuesday 14:50 on his clock: 23:50 in tokyo.
        val rig = MindRig(this, BASE + 14 * HOUR + 50 * MINUTE).start()
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.worlds()[0], rig.link.worlds()[0].contains("your clock: tuesday 23:50 in tokyo (tuesday 14:50 on his clock)"))
        // Beat after beat within the hour: not told again.
        rig.mind.sink.offer(Typed(rig.now(), "still here"))
        advanceTimeBy(BASE + 14 * HOUR + 59 * MINUTE + 50_000 - rig.now())
        assertTrue(rig.link.requests.size > 5)
        assertEquals(1, count(rig.link.allWorlds(), "your clock:"))
        // He talks across her midnight: the first beat after her hour changed says so, a listening beat too.
        rig.run { rig.talk(30) }
        advanceTimeBy(40_000)
        assertEquals(2, count(rig.link.allWorlds(), "your clock:"))
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains("your clock: wednesday 00:00 in tokyo (tuesday 15:00 on his clock)"))
    }

    @Test
    fun `alone, her clock is told again after a gap of more than half an hour between her beats, and only at the hour otherwise`() = runTest {
        // Her beats 40 min apart, both inside one hour of her clock (09:05 and 09:45 in tokyo): told in each.
        val wide = RigSelf().apply { standing = Standing(chosenGapMillis = 40 * MINUTE) }
        val far = MindRig(this, BASE - 35 * MINUTE, body = BodyFacts(), self = wide).start()
        advanceTimeBy(85 * MINUTE)
        assertEquals(2, far.link.requests.size)
        assertTrue(far.link.worlds()[0], far.link.worlds()[0].contains("your clock: tuesday 09:05 in tokyo (tuesday 00:05 on his clock)"))
        assertTrue(far.link.worlds()[1], far.link.worlds()[1].contains("your clock: tuesday 09:45 in tokyo (tuesday 00:45 on his clock)"))
        far.mind.stop()

        // Her beats 20 min apart (09:02, 09:22, 09:42, 10:02): told in the first, and again when her hour has changed.
        val close = RigSelf().apply { standing = Standing(chosenGapMillis = 20 * MINUTE) }
        val near = MindRig(this, BASE - 18 * MINUTE - 85 * MINUTE, body = BodyFacts(), self = close).start()
        advanceTimeBy(85 * MINUTE)
        assertEquals(4, near.link.requests.size)
        assertEquals(listOf(true, false, false, true), near.link.worlds().map { it.contains("your clock:") })
        assertTrue(near.link.worlds()[3].contains("your clock: tuesday 10:02 in tokyo"))
    }

    @Test
    fun `a feeling she set fades by itself, and nothing is said when it passes the app's marks - no gauge, no fold, no new start`() = runTest {
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = 30 * MINUTE) }
        val rig = MindRig(this, BASE + HOUR, body = BodyFacts(), self = self).start()
        var set = false
        rig.link.answer = {
            if (!set) {
                set = true
                "feel: bored of the build | strong | hours"
            } else {
                "hush"
            }
        }
        advanceTimeBy(30 * MINUTE + 5_000)
        val setAt = self.mood.single().atMillis
        assertEquals(PersonaMood.STRONG, self.mood.single().strength)
        // What she set herself is not told back to her; nor is anything as the clock runs on past the app's marks, gone included.
        advanceTimeBy(setAt + 11 * HOUR - rig.now())
        assertTrue(rig.link.requests.size > 10)
        assertFalse(rig.link.allWorlds().contains(StreamChanges.FEEL))
        for (gauge in listOf("was strong", "now some", "now faint", "now gone", "how you feel, now")) assertFalse(gauge, rig.link.allWorlds().contains(gauge))
        // No fold and no new start stood in for it: the start of her stream is the one built first.
        assertEquals(1, self.prompts)
        assertEquals(0, rig.mind.counts.compactions.get())
        // The app never set her feeling: it is hers as she wrote it.
        assertEquals(setAt, self.moodWrites.single())
    }

    @Test
    fun `a feeling she set or let go where her stream did not see is told to her, in her words for it`() = runTest {
        val rig = MindRig(this, BASE + HOUR).start()
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(3_000)
        // Her notebook pass sets one.
        rig.self.mood = listOf(PersonaMood.Feeling("fond of him", PersonaMood.STRONG, rig.now(), PersonaMood.Speed.WEEKS))
        rig.mind.sink.offer(Typed(rig.now(), "you ok"))
        advanceTimeBy(3_000)
        // As her own record: her words and when, never how strong it is now.
        assertTrue(
            rig.link.worlds().last(),
            rig.link.worlds().last().contains(
                "a feel line of yours outside your stream (an outing, your notebook pass or your sleep): \"fond of him\", written just now"
            )
        )
        // Felt again there, weaker.
        rig.self.mood = listOf(PersonaMood.Feeling("fond of him", PersonaMood.SOME, rig.now(), PersonaMood.Speed.DAYS))
        rig.mind.sink.offer(Typed(rig.now(), "hm"))
        advanceTimeBy(3_000)
        assertTrue(
            rig.link.worlds().last(),
            rig.link.worlds().last().contains(
                "a feel line of yours outside your stream (an outing, your notebook pass or your sleep): \"fond of him\", written just now"
            )
        )
        assertFalse(rig.link.worlds().last().contains("was strong"))
        // Let go there.
        rig.self.mood = emptyList()
        rig.mind.sink.offer(Typed(rig.now(), "and"))
        advanceTimeBy(3_000)
        assertTrue(
            rig.link.worlds().last(),
            rig.link.worlds().last().contains(
                "a feel line of yours outside your stream (an outing, your notebook pass or your sleep) let go of \"fond of him\""
            )
        )
        assertFalse(rig.link.worlds().last().contains("pushed out"))
        // Nothing moved: nothing told.
        rig.mind.sink.offer(Typed(rig.now(), "ok"))
        advanceTimeBy(3_000)
        assertFalse(rig.link.worlds().last().contains(StreamChanges.FEEL))
        // Her own feel line, and her own letting go, are not told back to her.
        val answers = ArrayDeque(listOf("feel: smug | some | hours", "feel: smug | gone"))
        rig.link.answer = { request -> if (request.messages.last().text.contains("he typed")) answers.removeFirstOrNull() ?: "hush" else "hush" }
        repeat(4) {
            rig.mind.sink.offer(Typed(rig.now(), "go on $it"))
            advanceTimeBy(3_000)
        }
        assertTrue(rig.self.mood.isEmpty())
        assertFalse(rig.link.allWorlds().contains("how you feel, now: smug"))
    }

    @Test
    fun `a page of her files that fits what he just said is in front of her in the beat that takes his words, once`() = runTest {
        val ring = HerPage("look: Piercings now", "[look: Piercings now]\nThe gold ring in her navel is her piercing.")
        val self = RigSelf().apply {
            shownPages = setOf("core: Who she is")
            pages = mapOf("ring" to ring, "who are you" to HerPage("core: Who she is", "[core: Who she is]\nShe is tokyo."))
        }
        val rig = MindRig(this, BASE, self = self).start()
        rig.link.answer = { request -> if (request.messages.last().text.contains("\"is that ring")) "say: mine. hands off" else "hush" }
        rig.says("is that ring in your navel real gold")
        advanceTimeBy(6_000)
        // The beat that takes his words has the page under them: he named it, and it is in front of her.
        val world = rig.link.worlds().single { it.contains("\"is that ring in your navel real gold\"") }
        assertTrue(world, world.contains(StreamChanges.PAGE_HEADING + "\n[look: Piercings now]\nThe gold ring in her navel is her piercing."))
        // He names it again: it is in front of her already, and is not given twice.
        rig.says("the ring again")
        advanceTimeBy(6_000)
        assertEquals(1, count(rig.link.allWorlds(), "[look: Piercings now]"))
        // A page that stands in the start of her stream is not given again in a beat.
        rig.says("who are you really")
        advanceTimeBy(6_000)
        assertFalse(rig.link.allWorlds().contains("[core: Who she is]"))
        // Her files are asked once for each thing he says, with his newest words first, her own last line, and what is in front of her.
        assertEquals(3, self.pageAsks.size)
        assertEquals(listOf("is that ring in your navel real gold"), self.pageAsks[0].first)
        assertEquals(setOf("core: Who she is"), self.pageAsks[0].third)
        assertEquals(listOf("who are you really", "the ring again"), self.pageAsks[2].first)
        assertEquals("mine. hands off", self.pageAsks[2].second)
        assertEquals(setOf("core: Who she is", "look: Piercings now"), self.pageAsks[2].third)
        // While he only listens to silence, nothing is asked.
        advanceTimeBy(5 * MINUTE)
        assertEquals(3, self.pageAsks.size)
    }

    @Test
    fun `the start of her stream is made again when her notes changed where her stream did not see, and she is told why`() = runTest {
        val rig = MindRig(this, BASE + HOUR)
        rig.self.promptText = { "HER PROMPT, BUILD ${rig.self.prompts}" }
        rig.start()
        rig.link.answer = { request -> if (request.messages.last().text.contains("he typed: \"note it\"")) "note: user | bees | he keeps bees" else "hush" }
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(3_000)
        assertEquals(1, rig.self.prompts)
        // A note she writes in a beat is in front of her as she wrote it: no new start for it.
        rig.mind.sink.offer(Typed(rig.now(), "note it"))
        advanceTimeBy(3_000)
        assertEquals(1, rig.self.kept.sumOf { it.moment.notes.size })
        rig.mind.sink.offer(Typed(rig.now(), "ok"))
        advanceTimeBy(3_000)
        assertEquals(1, rig.self.prompts)
        assertFalse(rig.link.allWorlds().contains("as they stand now"))
        // Her notebook pass rewrites a note while her stream runs.
        rig.self.notes++
        rig.mind.sink.offer(Typed(rig.now(), "and?"))
        advanceTimeBy(3_000)
        assertEquals(2, rig.self.prompts)
        val beat = rig.link.requests.last()
        assertTrue(beat.systemPrompt.startsWith("HER PROMPT, BUILD 2"))
        assertTrue(
            beat.messages.last().text,
            beat.messages.last().text.contains(
                "your notes changed outside your stream (an outing, your notebook pass or your sleep): " +
                    "your notes, your pages, your feel lines and your thoughts in front of you are as they stand now."
            )
        )
        // What was in front of her stays: only the start is new.
        assertTrue(beat.messages.any { it.text.contains("he typed: \"hi\"") })
        // Nothing changed since: the start stands.
        rig.mind.sink.offer(Typed(rig.now(), "fine"))
        advanceTimeBy(3_000)
        assertEquals(2, rig.self.prompts)
        assertEquals(1, count(rig.link.allWorlds(), "as they stand now"))
        // Nothing in it counts or points at what changed.
        assertFalse(rig.link.allWorlds().contains("made again"))
    }

    @Test
    fun `when she wakes the start of her stream is made again from her stores as they stand, and she is told`() = runTest {
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = 10 * MINUTE) }
        val rig = MindRig(this, BASE + 2 * HOUR, body = BodyFacts(), self = self)
        self.onAct = { act -> if (act is MindAct.Sleep) self.sleepsUntil = rig.now() + 2 * HOUR }
        val answers = ArrayDeque(listOf("<< tired\nsleep: 2h"))
        rig.link.answer = { answers.removeFirstOrNull() ?: "hush" }
        rig.start()
        advanceTimeBy(10 * MINUTE + 5_000)
        assertEquals(1, rig.link.requests.size)
        assertEquals(1, self.prompts)
        // In her sleep her pass goes over how she feels.
        self.mood = listOf(PersonaMood.Feeling("done with yesterday", PersonaMood.SOME, rig.now() + HOUR, PersonaMood.Speed.DAYS))
        advanceTimeBy(2 * HOUR + 5 * MINUTE)
        // Awake at her time: her first beat has a start made from her stores as they are now.
        assertEquals(2, rig.link.requests.size)
        assertEquals(2, self.prompts)
        val world = rig.link.worlds()[1]
        assertTrue(
            world,
            world.contains("you woke: your notes, your pages, your feel lines and your thoughts in front of you are as they stand now.")
        )
        // How she feels is in that start: it is not told a second time as a change.
        assertFalse(world.contains(StreamChanges.FEEL))
        // And her clock, after the hours she slept.
        assertTrue(world.contains("your clock:"))
    }

    @Test
    fun `a new day on his clock makes the start again, and she is told`() = runTest {
        val rig = MindRig(this, BASE + 23 * HOUR + 58 * MINUTE).start()
        rig.mind.sink.offer(Typed(rig.now(), "late"))
        advanceTimeBy(3_000)
        assertEquals(1, rig.self.prompts)
        advanceTimeBy(3 * MINUTE)
        rig.mind.sink.offer(Typed(rig.now(), "past midnight"))
        advanceTimeBy(3_000)
        assertEquals(2, rig.self.prompts)
        assertEquals(1, count(rig.link.allWorlds(), "as they stand now"))
        assertTrue(rig.link.allWorlds().contains("a new day began on his clock: your notes, your pages, your feel lines and your thoughts in front of you are as they stand now."))
    }
}
