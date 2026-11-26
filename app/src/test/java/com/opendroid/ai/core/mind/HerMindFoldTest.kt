package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import com.opendroid.ai.core.mind.MindRig.Companion.HOUR
import com.opendroid.ai.core.mind.MindRig.Companion.MINUTE
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her large compaction at the level of her mind (CONTINUOUS_PLAN §2.4, gate 5): once what is in
 * front of her passes the governor's limit, her mind asks her to fold it, puts her own words in
 * its place, builds the start again after a whole fold, and keeps the newest pairs through a
 * piece. Each test fails if her mind never folded, dropped her fold or emptied her window.
 */
class HerMindFoldTest {

    private val wholeAsk = Compaction.wholeAsk("SINCE").substringBefore(" what you write")
    private val pieceAsk = Compaction.pieceAsk("FROM", "TO").substringBefore(" FROM")

    /** A line of the app's long enough that a few of them fill her window: about 2,000 tokens. */
    private fun filler(n: Int): String = "filler $n " + "lorem ipsum dolor sit amet ".repeat(300)

    /** A brain whose cache is seen not holding, so that the governor's limit is its lowest (20k tokens) and the bench fills it fast. */
    private fun cold(rig: MindRig) {
        rig.link.cachedTokens = 0
    }

    private fun folds(rig: MindRig): List<BeatPrompt.Request> = rig.link.requests.filter { it.messages.last().text.contains("the app:") }

    @Test
    fun `alone, past the limit she is asked to fold all of it, her words take its place, the start is built again, and nothing of it is said`() = runTest {
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = MINUTE) }
        val rig = MindRig(this, BASE, body = BodyFacts(), self = self)
        cold(rig)
        val kept = "what i keep: he was out all evening. i read about the sea and got bored of it."
        rig.link.answer = { request -> if (request.messages.last().text.contains(wholeAsk)) kept else "<< reading on" }
        rig.start()
        // What he said to her earlier is in front of her too.
        rig.says("back late tonight")
        advanceTimeBy(5 * MINUTE)
        // The window fills, a beat at a time, until her mind asks her to fold it.
        var n = 0
        while (rig.mind.counts.compactions.get() == 0 && n < 40) {
            rig.timeline.tell(rig.now(), filler(n++))
            advanceTimeBy(MINUTE + 5_000)
        }
        assertEquals(1, rig.mind.counts.compactions.get())
        assertTrue("fillers: $n", n in 5..25)
        // The fold: one beat, asked with the app's line, with the room of a whole fold, in her own time.
        val fold = folds(rig).single()
        assertTrue(fold.messages.last().text.contains("$wholeAsk what you write in this beat, if anything, takes the place of everything since"))
        assertEquals(BeatPrompt.WHOLE_TOKENS, fold.maxTokens)
        assertTrue(fold.own)
        // She was given everything to fold: every pair of her window rides in the request.
        assertTrue(fold.messages.size > 2 * 5)
        // Her own words stand in the place of all of it: one folded pair, then her stream goes on.
        advanceTimeBy(MINUTE + 5_000)
        val after = rig.link.requests[rig.link.requests.indexOf(fold) + 1]
        assertEquals(3, after.messages.size)
        assertTrue(after.messages[0].text, after.messages[0].text.contains(HerMind.WHOLE_FOLDED))
        assertEquals(ChatMessage.Sender.AGENT, after.messages[1].sender)
        assertEquals(kept, after.messages[1].text)
        assertFalse(rig.link.allWorlds().contains("filler 0 "))
        assertTrue(rig.link.requests.last().messages.size < fold.messages.size)
        // The start of her stream is built again from her stores at a whole fold.
        assertEquals(2, rig.self.prompts)
        // Nothing of the fold is said, written to him, or kept as a thought or a note: it is her window, folded.
        assertTrue(rig.voice.spoken.isEmpty())
        assertTrue(rig.self.herLines.isEmpty())
        assertTrue(rig.self.kept.none { it.moment.thoughts.contains("what i keep") })
        assertTrue(rig.self.acts.isEmpty())
        // His words to her are in the chat, once.
        assertEquals(listOf("back late tonight"), rig.self.hisRows.map { it.text })
        // One fold was enough: she is not asked again while her window is small.
        advanceTimeBy(5 * MINUTE)
        assertEquals(1, folds(rig).size)
    }

    @Test
    fun `with him, in an open silence past the limit, only a piece is folded and the newest six pairs stay as they were`() = runTest {
        val rig = MindRig(this, BASE)
        cold(rig)
        val kept = "kept: he told me about his day, bit by bit. nothing settled yet."
        rig.link.answer = { request -> if (request.messages.last().text.contains(pieceAsk)) kept else "hush" }
        rig.start()
        // He keeps talking to her in short stretches; each beat takes a long line of the app's with his words.
        var n = 0
        while (rig.mind.counts.compactions.get() == 0 && n < 40) {
            rig.timeline.tell(rig.now(), filler(n))
            rig.says("word${n++}")
            advanceTimeBy(6_000)
        }
        assertEquals(1, rig.mind.counts.compactions.get())
        val fold = folds(rig).single()
        assertTrue(fold.messages.last().text.contains(pieceAsk))
        assertEquals(BeatPrompt.PIECE_TOKENS, fold.maxTokens)
        // Talk: on his budget, not her own time.
        assertFalse(fold.own)
        val before = fold.messages.dropLast(1)
        // The next beat: her words for the folded stretch first, and the newest six pairs word for word as they were.
        rig.says("and then")
        advanceTimeBy(6_000)
        val after = rig.link.requests.last().messages.dropLast(1)
        assertTrue(after[0].text, after[0].text.contains(BeatPrompt.STRETCH_FOLDED))
        assertEquals(kept, after[1].text)
        assertTrue(after.size < before.size)
        assertTrue(after.size >= 2 + 2 * Compaction.KEEP_NEWEST_PAIRS)
        val newest = 2 * Compaction.KEEP_NEWEST_PAIRS
        assertEquals(before.takeLast(newest).map { it.text }, after.takeLast(newest).map { it.text })
        // The oldest stretch is gone from in front of her as it was; the start of her stream is not built again for a piece.
        assertFalse(after.any { it.text.contains("filler 0 ") })
        assertEquals(1, rig.self.prompts)
        assertTrue(rig.voice.spoken.isEmpty())
        assertTrue(rig.self.herLines.isEmpty())
    }

    @Test
    fun `a note of hers a beat brought up comes up again with its subject once a piece fold has folded that beat, and not in the beat right after`() = runTest {
        val miku = HerNotes(com.opendroid.ai.core.persona.PersonaNotes.BEAT_HEADING + "\n- opinion | miku | dasai (written 3 weeks ago, from your archive)", setOf("yume.opinion.miku"))
        val self = RigSelf().apply { notesBy = mapOf("miku" to miku) }
        val rig = MindRig(this, BASE, self = self)
        cold(rig)
        rig.link.answer = { request -> if (request.messages.last().text.contains(pieceAsk)) "kept: talk about his day, miku came up." else "hush" }
        rig.start()
        rig.says("miku again on that show")
        advanceTimeBy(6_000)
        fun heading() = rig.link.worlds().count { it.contains(com.opendroid.ai.core.persona.PersonaNotes.BEAT_HEADING) }
        assertEquals(1, heading())
        // While that beat is in front of her, the note is too: his talk on it brings nothing new up.
        var n = 0
        while (rig.mind.counts.compactions.get() == 0 && n < 40) {
            rig.timeline.tell(rig.now(), filler(n))
            rig.says("word${n++}")
            advanceTimeBy(6_000)
        }
        assertEquals(1, rig.mind.counts.compactions.get())
        assertEquals(1, heading())
        // The beat that brought it up is folded away: when he brings miku up again, what she thought is in front of her again.
        rig.says("miku is on tv again")
        advanceTimeBy(6_000)
        assertEquals(2, heading())
        assertTrue(rig.link.requests.last().messages.last().text.contains("- opinion | miku | dasai"))
        // And not in the very next beat.
        rig.says("miku still")
        advanceTimeBy(6_000)
        assertEquals(2, heading())
    }

    @Test
    fun `a fold that gets nothing from her is never asked again for that stretch - its oldest part is thinned without her, what he typed and her lines stand, and she is told`() = runTest {
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = MINUTE) }
        val rig = MindRig(this, BASE, body = BodyFacts(), self = self)
        cold(rig)
        var asked = 0
        rig.link.answer = { request -> if (request.messages.last().text.contains(wholeAsk)) { asked++; "" } else "<< reading on" }
        rig.start()
        // He wrote to her earlier, and she left it on read.
        rig.mind.sink.offer(Typed(rig.now(), "oi you remember what nene said"))
        advanceTimeBy(5 * MINUTE)
        var n = 0
        while (asked == 0 && n < 40) {
            rig.timeline.tell(rig.now(), filler(n++))
            advanceTimeBy(MINUTE + 5_000)
        }
        assertEquals(1, asked)
        // Nothing came from her: not folded, and what reached her in the oldest part is let go; every line she wrote stands.
        assertEquals(0, rig.mind.counts.compactions.get())
        advanceTimeBy(MINUTE + 5_000)
        val after = rig.link.requests.last()
        assertFalse(after.messages.any { it.text.contains("filler 0 ") })
        assertTrue(after.messages.any { it.text.contains(BeatPrompt.STRETCH_THINNED) || it.text.contains(BeatPrompt.STRETCH_THINNED_HIS_STAY) })
        assertTrue(after.messages.any { it.sender == ChatMessage.Sender.AGENT && it.text.contains("<< reading on") })
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains("was past what fits: no words of yours came to keep it, so it is no longer in front of you as it was. what he typed to you there"))
        // What he typed to her is still in front of her: his words are not let go because her window was full.
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains("he typed: \"oi you remember what nene said\""))
        // Only as far as makes room: the newest of it is in front of her as it came.
        assertTrue(rig.link.allWorlds().contains("filler ${n - 1} "))
        // The same ask does not come again for that stretch: not after two minutes, not after ten.
        advanceTimeBy(10 * MINUTE)
        assertEquals(1, asked)
    }

    @Test
    fun `a fold whose call does not reach her brain is not her silence - nothing is thinned, she is not told it was, and the fold comes again after the wait`() = runTest {
        val rig = MindRig(this, BASE, body = BodyFacts(), self = RigSelf().apply { standing = Standing(chosenGapMillis = MINUTE) })
        cold(rig)
        var tries = 0
        rig.link.failWhen = { request -> request.messages.last().text.contains(wholeAsk).also { if (it) tries++ } }
        rig.link.answer = { "<< reading on" }
        rig.start()
        var m = 0
        while (tries == 0 && m < 40) {
            rig.timeline.tell(rig.now(), filler(m++))
            advanceTimeBy(MINUTE + 5_000)
        }
        assertEquals(1, tries)
        advanceTimeBy(MINUTE + 5_000)
        // All of her window is in front of her as it was, and nothing tells her it was thinned or that the words were hers to give.
        assertTrue(rig.link.requests.last().messages.any { it.text.contains("filler 0 ") })
        assertFalse(rig.link.allWorlds().contains("no words of yours came to keep it"))
        assertFalse(rig.link.allWorlds().contains(BeatPrompt.STRETCH_THINNED))
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains("your last beat did not go through"))
        // The ask never reached her: it goes again after the wait, as any beat that did not go through.
        advanceTimeBy(5 * MINUTE)
        assertTrue("tries: $tries", tries >= 2)
    }

    @Test
    fun `a fold that breaks off partway keeps the lines she finished in it as her fold, and not the line it broke off in`() = runTest {
        val rig = MindRig(this, BASE, body = BodyFacts(), self = RigSelf().apply { standing = Standing(chosenGapMillis = MINUTE) })
        cold(rig)
        val kept = "what i keep: he was out all evening.\nnene called twice."
        rig.link.answer = { request -> if (request.messages.last().text.contains(wholeAsk)) "$kept\nhalf a line that never ends" else "<< reading on" }
        rig.link.breakAfter = { request -> if (request.messages.last().text.contains(wholeAsk)) kept.length + 6 else null }
        rig.start()
        var m = 0
        while (rig.mind.counts.compactions.get() == 0 && m < 40) {
            rig.timeline.tell(rig.now(), filler(m++))
            advanceTimeBy(MINUTE + 5_000)
        }
        assertEquals(1, rig.mind.counts.compactions.get())
        advanceTimeBy(MINUTE + 5_000)
        val after = rig.link.requests.last().messages
        assertTrue(after[0].text, after[0].text.contains(HerMind.WHOLE_FOLDED))
        assertEquals(kept, after[1].text)
        assertFalse(rig.link.allWorlds().contains("no words of yours came to keep it"))
    }

    @Test
    fun `on the clock alone, under the limit, a fold that gets nothing leaves every pair as it was, tells her nothing was thinned, and comes again in its hour`() = runTest {
        val rig = MindRig(this, BASE, body = BodyFacts(), self = RigSelf().apply { standing = Standing(chosenGapMillis = 10 * MINUTE) })
        val clock = "is in front of you as it came, and it still fits"
        var asked = 0
        rig.link.answer = { request -> if (request.messages.last().text.contains(clock)) { asked++; "" } else "<< reading on" }
        rig.start()
        repeat(4) { rig.timeline.tell(rig.now(), filler(it)) }
        advanceTimeBy(75 * MINUTE)
        assertEquals(1, asked)
        // Worded as what is so: it fits, and nothing from her leaves it as it is.
        val ask = folds(rig).single().messages.last().text
        assertTrue(ask, ask.contains("if you write nothing, it stays in front of you as it is."))
        assertFalse(ask.contains("past what fits"))
        advanceTimeBy(11 * MINUTE)
        assertEquals(0, rig.mind.counts.compactions.get())
        assertTrue(rig.link.requests.last().messages.any { it.text.contains("filler 0 ") })
        assertFalse(rig.link.allWorlds().contains(BeatPrompt.STRETCH_THINNED))
        assertFalse(rig.link.allWorlds().contains("no words of yours came to keep it"))
        // Its hour comes round again.
        advanceTimeBy(65 * MINUTE)
        assertEquals(2, asked)
    }

    @Test
    fun `with him, after a piece fold got nothing, the next piece is asked for the stretch after it, and her window comes back under its limit`() = runTest {
        val rig = MindRig(this, BASE)
        cold(rig)
        var asks = 0
        rig.link.answer = { request ->
            if (request.messages.last().text.contains(pieceAsk)) { asks++; if (asks == 1) "" else "kept: the second stretch, his day again." } else "hush"
        }
        rig.start()
        var n = 0
        while (asks < 2 && n < 120) {
            rig.timeline.tell(rig.now(), filler(n))
            rig.says("word${n++}")
            advanceTimeBy(6_000)
        }
        assertEquals(2, asks)
        val stretch = Regex("""takes the place of the stretch from (\[[^\]]+\]) to (\[[^\]]+\])""")
        val (first, second) = folds(rig).map { stretch.find(it.messages.last().text)!!.groupValues[1] }
        // Not the thinned stretch again: the one after it.
        assertTrue("$first then $second", second > first)
        assertEquals(1, rig.mind.counts.compactions.get())
        rig.says("and then")
        advanceTimeBy(6_000)
        val after = rig.link.requests.last()
        assertTrue(after.messages.any { it.text == "kept: the second stretch, his day again." })
        val tokens = after.messages.sumOf { com.opendroid.ai.core.llm.PromptBudget.estimateTokens(it.text) }
        assertTrue("tokens: $tokens", tokens < 20_000)
    }

    @Test
    fun `a note of hers a beat brought up comes up again with its subject once that beat was thinned, and not in the beat right after`() = runTest {
        val miku = HerNotes(com.opendroid.ai.core.persona.PersonaNotes.BEAT_HEADING + "\n- opinion | miku | dasai (written 3 weeks ago, from your archive)", setOf("yume.opinion.miku"))
        val self = RigSelf().apply { notesBy = mapOf("miku" to miku) }
        val rig = MindRig(this, BASE, self = self)
        cold(rig)
        rig.link.answer = { request -> if (request.messages.last().text.contains(pieceAsk)) "" else "hush" }
        rig.start()
        rig.says("miku again on that show")
        advanceTimeBy(6_000)
        fun heading() = rig.link.worlds().count { it.contains(com.opendroid.ai.core.persona.PersonaNotes.BEAT_HEADING) }
        assertEquals(1, heading())
        var n = 0
        while (folds(rig).isEmpty() && n < 40) {
            rig.timeline.tell(rig.now(), filler(n))
            rig.says("word${n++}")
            advanceTimeBy(6_000)
        }
        // The piece got nothing from her: thinned, not folded.
        assertEquals(1, folds(rig).size)
        assertEquals(0, rig.mind.counts.compactions.get())
        assertEquals(1, heading())
        rig.says("miku is on tv again")
        advanceTimeBy(6_000)
        assertEquals(2, heading())
        assertTrue(rig.link.requests.last().messages.last().text.contains("- opinion | miku | dasai"))
        rig.says("miku still")
        advanceTimeBy(6_000)
        assertEquals(2, heading())
    }

    @Test
    fun `a fold of her window gives way to a message of his - nothing is folded, his beat comes at once, and she is told`() = runTest {
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = MINUTE) }
        val rig = MindRig(this, BASE, body = BodyFacts(), self = self)
        cold(rig)
        rig.link.firstTokenMillis = 5_000
        rig.link.answer = { request -> if (request.messages.last().text.contains(wholeAsk)) "what i keep: nothing much." else "<< reading on" }
        rig.start()
        var n = 0
        while (folds(rig).isEmpty() && n < 40) {
            rig.timeline.tell(rig.now(), filler(n++))
            repeat(65) { if (folds(rig).isEmpty()) advanceTimeBy(1_000) }
        }
        assertEquals(1, folds(rig).size)
        assertEquals(1, rig.link.inFlight)
        val at = rig.now()
        rig.mind.sink.offer(com.opendroid.ai.core.mind.Typed(at, "hey"))
        advanceTimeBy(100)
        // The fold gave way at once: nothing of it was folded, and the beat for his message runs now, not seconds later.
        assertEquals(0, rig.mind.counts.compactions.get())
        assertEquals(at, rig.link.startedAt.last())
        val world = rig.link.requests.last().messages.last().text
        assertTrue(world.contains("he typed: \"hey\""))
        assertTrue(world, world.contains(HerMind.foldGaveWayLine(HerMind.FOLD_FOR_TYPED)))
        assertTrue(world.contains("your folding of your stream into your own words gave way before it was done (he wrote): nothing was folded"))
        // All of her window is still in front of her as it was.
        assertTrue(rig.link.requests.last().messages.any { it.text.contains("filler 0 ") })
    }
}
