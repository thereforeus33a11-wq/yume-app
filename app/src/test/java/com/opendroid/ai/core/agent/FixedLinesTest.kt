package com.opendroid.ai.core.agent

import com.opendroid.ai.core.mind.MindDoor
import com.opendroid.ai.core.mind.Percept
import com.opendroid.ai.core.mind.PhoneEvent
import com.opendroid.ai.core.mind.PhoneKinds
import com.opendroid.ai.core.mind.Tempo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HER_PRINCIPLES, one mind and "Nothing obliges her to answer or react": no line in her voice or in
 * her manner is fixed. With her on, on either path, every place a fixed line used to stand says
 * nothing in her place, or has the phone say its own plain words in its own voice; her stream is
 * told what happened, as a fact. With her off (stock) each caller's stock line is the answer. Every
 * caller is driven through [FixedLines], with a door into her mind that records what goes in.
 */
class FixedLinesTest {

    /** The door into her mind, recording what goes in. [held]: a mind of hers is held; [running]: it runs now. */
    private class Door(var held: Boolean = true, var running: Boolean = true) : MindDoor {
        val given = ArrayList<Percept>()
        val offered = ArrayList<Percept>()
        val told = ArrayList<Pair<Long, String>>()
        override val live: Boolean get() = held && running
        override val takes: Boolean get() = held
        override fun give(p: Percept): Boolean {
            if (!held) return false
            given += p
            return true
        }
        override fun offer(p: Percept): Boolean {
            if (!live) return false
            offered += p
            return true
        }
        override fun tell(atMillis: Long, line: String): Boolean {
            if (!live) return false
            told += atMillis to line
            return true
        }
        override fun phoneTook(atMillis: Long, text: String): Boolean = live
    }

    private val now = 1_800_000_000_000L
    private val steps = listOf("Send a message to Riya", "Set an alarm for 07:00")

    /** Every caller of a place where a fixed line used to stand, as the loop and the voice service run it. [stock] counts the stock lines asked for. */
    private fun everyCaller(lines: FixedLines, hers: Boolean, stock: MutableList<String>): List<String?> {
        fun s(line: String): () -> String = { stock += line; line }
        return listOf(
            lines.beforeShortcut(hers, s("Turning on the flashlight.")),
            lines.planDropped(hers, s("Okay, I won't go ahead with that.")),
            lines.contactNotPicked(hers, s("I didn't catch that.")).text,
            lines.contactPicked(hers, "Riya", s("Got it! Using Riya.")).text,
            lines.approvalPrompt(hers, "2 steps", steps, herPlan = true, wordsFromOutside = false, onCardOnly = false, stock = s("Approve it?")),
            lines.cardOnly(hers, s(FixedLines.Plain.APPROVE_ON_CARD)),
            lines.wakeAnswer(hers, s("OpenDroid online."))
        )
    }

    @Test
    fun `with her on, on either path, no line goes out in her voice or her manner and no stock line is even made`() {
        for (running in listOf(true, false)) {
            val door = Door(held = running, running = running)
            val stock = ArrayList<String>()
            val out = everyCaller(FixedLines(door) { now }, hers = true, stock)
            assertEquals("no stock line is asked for with her on", emptyList<String>(), stock)
            // Nothing is said in her place where a fixed line of hers stood: the word before a shortcut, a dropped plan, the wake phrase.
            assertNull(out[0])
            assertNull(out[1])
            assertNull(out[6])
            // What the phone has to tell him itself, it says in its own plain words.
            assertEquals(FixedLines.Plain.CONTACT_NOT_PICKED, out[2])
            assertEquals(FixedLines.Plain.contactPicked("Riya"), out[3])
            assertEquals(FixedLines.Plain.approvalPrompt("2 steps", steps, true, false, false), out[4])
            assertEquals(FixedLines.Plain.APPROVE_ON_CARD, out[5])
        }
    }

    @Test
    fun `with her off each caller's stock line is the answer, and her stream is told nothing`() {
        val door = Door(held = false, running = false)
        val stock = ArrayList<String>()
        val out = everyCaller(FixedLines(door) { now }, hers = false, stock)
        assertEquals(listOf("Turning on the flashlight.", "Okay, I won't go ahead with that.", "I didn't catch that.", "Got it! Using Riya.", "Approve it?", FixedLines.Plain.APPROVE_ON_CARD, "OpenDroid online."), out)
        assertEquals(out, stock)
        assertTrue(door.told.isEmpty() && door.given.isEmpty() && door.offered.isEmpty())
    }

    @Test
    fun `her name as his wake phrase reaches her stream as his voice saying her name, and what the phone did is told as a fact`() {
        val door = Door()
        FixedLines(door) { now }.heardWakePhrase(asleep = false, phrase = "hey yume", herName = true, heardAtMillis = now)
        // His voice saying her name to her, as a percept like any word of his: no row, no command, nothing asked of her.
        assertEquals(listOf<Percept>(PhoneEvent(now, PhoneKinds.SAID_HER_NAME)), door.given)
        assertEquals(listOf(now + 1 to FixedLines.nameTold("\"hey yume\"")), door.told)
        assertEquals(
            "he said your name (\"hey yume\"). the phone opened its microphone for what he says next and gives it to you as his voice; " +
                "nothing of yours waits for it: your voice goes on as you write it. on the loudspeaker that microphone hears your voice too, " +
                "so what he says over you is lost to it there; with earbuds in, it hears him over your voice",
            door.told.single().second
        )
        // Nothing of hers waits for the phone's listening (HER_PRINCIPLES, "No turns"), for her name or the phone's own word.
        for (told in listOf(FixedLines.nameTold("\"hey yume\""), FixedLines.phoneWordTold("\"opendroid\""))) {
            assertTrue(told, told.endsWith(FixedLines.MIC_OPEN_FACTS))
            for (gone in listOf("your voice waits", "waits until it has closed", "as soon as this beat of yours is over", "short sound")) assertFalse(gone, told.contains(gone))
        }
        // The engine says a line of her mind's whatever microphone is open; only the phone's own lines wait for one.
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/voice/TextToSpeechEngine.kt").readText()
        assertTrue(engine.contains("if (!line.mind && !awaitClosedMic()) end(mine, saidToTheEnd = false)"))
        // It reaches her at once, as a message of his does, and asks nothing: nothing in it waits for her.
        assertEquals(Tempo.Next(Tempo.State.ALONE, now, Tempo.Why.CALLED), Tempo.next(Tempo.Facts(now = now, calledSinceBeat = true, lastBeatStartAt = now - 1_000)))
        // Asleep it reaches her sleep the same way, and she finds the line when she wakes.
        val asleep = Door()
        FixedLines(asleep) { now }.heardWakePhrase(asleep = true, phrase = "hey yume", herName = true, heardAtMillis = now)
        assertEquals(listOf<Percept>(PhoneEvent(now, PhoneKinds.SAID_HER_NAME)), asleep.given)
        assertTrue(asleep.told.single().second.startsWith("while you slept he said your name (\"hey yume\")"))
    }

    @Test
    fun `the phone's own wake word is the phone's, and she is only told what the phone did`() {
        val door = Door()
        FixedLines(door) { now }.heardWakePhrase(asleep = false, phrase = "opendroid", herName = false, heardAtMillis = now)
        assertTrue(door.given.isEmpty() && door.offered.isEmpty())
        assertEquals(FixedLines.phoneWordTold("\"opendroid\""), door.told.single().second)
        val asleep = Door()
        FixedLines(asleep) { now }.heardWakePhrase(asleep = true, phrase = "opendroid", herName = false, heardAtMillis = now)
        assertEquals(FixedLines.phoneWordWhileAsleep("\"opendroid\""), asleep.told.single().second)
    }

    @Test
    fun `a question the phone asks him is an ordinary event of the phone's, told as a fact, and asks nothing of her`() {
        val door = Door()
        val lines = FixedLines(door) { now }
        lines.approvalPrompt(true, "2 steps", steps, herPlan = true, wordsFromOutside = true, onCardOnly = false) { "x" }
        assertEquals(listOf<Percept>(PhoneEvent(now, PhoneKinds.ASKS_HIM)), door.offered)
        val told = door.told.single().second
        assertEquals(FixedLines.approvalAsked("2 steps", hers = true, wordsFromOutside = true, onCardOnly = false), told)
        assertTrue(told, told.contains("says its words came from outside the two of you, so it asks him first"))
        assertTrue(told, told.endsWith("it waits for his yes or no. nothing was said in your voice"))
        // With no mind running nothing is kept: the question stands in the chat.
        val none = Door(held = true, running = false)
        FixedLines(none) { now }.asksHim("x", now)
        assertTrue(none.told.isEmpty() && none.offered.isEmpty() && none.given.isEmpty())
    }

    @Test
    fun `what the phone says in a fixed line's place is plain, as the phone, and never about her as if she were not there`() {
        val shownToHim = listOf(
            FixedLines.Plain.BROKE_OFF,
            FixedLines.Plain.DROPPED,
            FixedLines.Plain.CONTACT_NOT_PICKED,
            FixedLines.Plain.contactPicked("Riya"),
            FixedLines.Plain.APPROVE_ON_CARD
        ) + listOf(true, false).flatMap { yume -> listOf(true, false).flatMap { outside -> listOf(true, false).map { card -> FixedLines.Plain.approvalPrompt("2 steps", steps, yume, outside, card) } } }
        val firstPerson = Regex("""(?i)\b(i|i'm|i've|i'll|my|me|mine)\b""")
        val asAFeature = Regex("""(?i)\b(assistant|agent|model|bot|ai|persona|program|product|tool)\b""")
        val ofHerAsAbsent = Regex("""(?i)\b(she|her|hers|herself)\b""")
        for (line in shownToHim) {
            assertFalse(line, firstPerson.containsMatchIn(line))
            assertFalse(line, asAFeature.containsMatchIn(line))
            assertFalse(line, ofHerAsAbsent.containsMatchIn(line))
            assertTrue(line, line.first().isUpperCase() && line.endsWith("."))
            // None of them can be heard as a yes: the recogniser that opens next listens for one.
            assertEquals(line, com.opendroid.ai.core.voice.VoiceApprovalIntent.NONE, com.opendroid.ai.core.voice.VoiceApprovalParser.parseAnswerOrRequest(line))
        }
        assertEquals(
            "The plan has 2 steps: Send a message to Riya, Set an alarm for 07:00. Say approve to run it, or cancel.",
            FixedLines.Plain.approvalPrompt("2 steps", steps, false, false, false)
        )
        assertEquals(
            "A command from Yume. The plan has 2 steps: Send a message to Riya, Set an alarm for 07:00. Say approve to run it, or cancel.",
            FixedLines.Plain.approvalPrompt("2 steps", steps, true, false, false)
        )
        assertTrue(FixedLines.Plain.approvalPrompt("2 steps", steps, true, true, false).startsWith("A command from Yume, with words from outside the two of you, so the phone asks you first. "))
    }

    @Test
    fun `every line said to her about the wake phrase and the phone's question is a plain fact in lower case`() {
        val saidToHer = listOf(
            FixedLines.nameTold("\"hey yume\""), FixedLines.nameWhileAsleep("\"hey yume\""),
            FixedLines.phoneWordTold("\"opendroid\""), FixedLines.phoneWordWhileAsleep("\"opendroid\""),
            FixedLines.MIC_OPEN_FACTS, FixedLines.OWN_VOICE_HEARD_TOLD,
            FixedLines.CARD_ONLY_TOLD, FixedLines.NOT_HIS_ANSWER_TOLD,
            PhoneKinds.SAID_HER_NAME, PhoneKinds.ASKS_HIM,
            // What her next beat is told of a fold of her window that gave way to him.
            com.opendroid.ai.core.mind.HerMind.foldGaveWayLine(com.opendroid.ai.core.mind.HerMind.FOLD_FOR_HIS_VOICE),
            com.opendroid.ai.core.mind.HerMind.foldGaveWayLine(com.opendroid.ai.core.mind.HerMind.FOLD_FOR_TYPED),
            com.opendroid.ai.core.mind.HerMind.foldGaveWayLine(com.opendroid.ai.core.mind.HerMind.FOLD_FOR_HER_NAME),
            com.opendroid.ai.core.mind.BeatPrompt.SOUND_GONE_UNANSWERED
        ) + listOf(true, false).flatMap { hers ->
            listOf(true, false).flatMap { outside -> listOf(true, false).map { card -> FixedLines.approvalAsked("2 steps", hers, outside, card) } }
        }
        val notHerWords = Regex("""(?i)\b(tool|assistant|agent|model|bot|ai|persona|program|product|tokens?|window|context|prompt|cache|rate limit|key|frames?|encoder|she|her|hers|herself|user|recogni[sz]er)\b""")
        for (line in saidToHer) {
            assertEquals(line, line.lowercase(), line)
            assertFalse(line, notHerWords.containsMatchIn(line))
            // It says what happened, never what she should feel or do, and never that someone waits on her.
            assertFalse(line, Regex("""\b(should|must|please|feel|do not|dont|never say|answer him|waits for you|waiting for you)\b""").containsMatchIn(line))
        }
    }
}
