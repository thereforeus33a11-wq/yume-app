package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.RetryPolicy
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her notebook pass: it is due from what is stored, not from a count that is lost when
 * the app is closed, and it is written by her, with her card in front of it.
 */
class PersonaNotebookPassTest {

    private var nextId = 0
    private fun row(sender: Sender, badge: String?, at: Long, text: String = "line") =
        ChatMessage(id = "m${nextId++}", text = text, sender = sender, timestamp = at, modelBadge = badge)

    @Test
    fun `a pass is due once three of her replies are newer than the last one`() {
        val rows = listOf(
            row(Sender.USER, null, 100),
            row(Sender.AGENT, PersonaPrompts.BADGE, 110),
            row(Sender.AGENT, "System", 120),
            row(Sender.USER, null, 200),
            row(Sender.AGENT, PersonaPrompts.STOPPED_BADGE, 210),
            row(Sender.USER, null, 300),
            row(Sender.AGENT, PersonaPrompts.BADGE, 310)
        )
        // Counted from the stored rows, so a process that starts afresh still knows: three of hers.
        assertEquals(3, PersonaEngine.repliesSince(rows, 0))
        assertEquals(3, PersonaEngine.REPLIES_PER_REFLECTION)
        // Only replies newer than the last pass count, and the app's rows and his never do.
        assertEquals(2, PersonaEngine.repliesSince(rows, 110))
        assertEquals(1, PersonaEngine.repliesSince(rows, 210))
        assertEquals(0, PersonaEngine.repliesSince(rows, 310))
        assertEquals(0, PersonaEngine.repliesSince(emptyList(), 0))
    }

    @Test
    fun `her line about a result and a line she wrote unprompted are not replies`() {
        val rows = listOf(
            // Two commands of his: the app's exact row, then her line about it.
            row(Sender.USER, null, 100, "flashlight on"),
            row(Sender.AGENT, "System", 110, "Flashlight on."),
            row(Sender.AGENT, PersonaPrompts.BADGE, 120, "light's on"),
            row(Sender.USER, null, 200, "set an alarm for seven"),
            row(Sender.AGENT, "System", 210, "Alarm set for 7:00."),
            row(Sender.AGENT, PersonaPrompts.BADGE, 220, "seven it is"),
            // Hours later she writes first.
            row(Sender.AGENT, PersonaPrompts.BADGE, 9_000, "the boots are still in the window"),
            // And then he says one thing to her.
            row(Sender.USER, null, 9_100, "which boots"),
            row(Sender.AGENT, PersonaPrompts.BADGE, 9_110, "the ones you will hear about until i have them")
        )
        // Four rows carry her badge, and one of them answers him.
        assertEquals(4, rows.count { PersonaPrompts.isHers(it) })
        assertEquals(1, PersonaEngine.repliesSince(rows, 0))
        assertTrue(PersonaEngine.repliesSince(rows, 0) < PersonaEngine.REPLIES_PER_REFLECTION)

        // A reply that ends in a command of her own is one reply, whatever the app and she say after it.
        val ownCommand = listOf(
            row(Sender.USER, null, 100, "it is dark in here"),
            row(Sender.AGENT, PersonaPrompts.BADGE, 110, "then let there be light"),
            row(Sender.AGENT, PersonaActions.REIN_BADGE, 120, "Running on Yume's own command, without asking: 1 step"),
            row(Sender.AGENT, "System", 130, "Flashlight on."),
            row(Sender.AGENT, PersonaPrompts.BADGE, 140, "there")
        )
        assertEquals(1, PersonaEngine.repliesSince(ownCommand, 0))
    }

    @Test
    fun `two short visits on different days add up to a pass`() {
        // Two replies before the app was closed, two after it was opened again: no count
        // kept in memory would have reached three.
        val yesterday = listOf(
            row(Sender.USER, null, 1_000), row(Sender.AGENT, PersonaPrompts.BADGE, 1_010),
            row(Sender.USER, null, 1_100), row(Sender.AGENT, PersonaPrompts.BADGE, 1_110)
        )
        val today = listOf(
            row(Sender.USER, null, 90_000), row(Sender.AGENT, PersonaPrompts.BADGE, 90_010),
            row(Sender.USER, null, 90_100), row(Sender.AGENT, PersonaPrompts.BADGE, 90_110)
        )
        assertTrue(PersonaEngine.repliesSince(yesterday, 0) < PersonaEngine.REPLIES_PER_REFLECTION)
        assertTrue(PersonaEngine.repliesSince(yesterday + today, 0) >= PersonaEngine.REPLIES_PER_REFLECTION)
        // After a pass over all of it nothing is due until she has said more.
        val read = (yesterday + today).maxOf { it.timestamp }
        assertEquals(0, PersonaEngine.repliesSince(yesterday + today, read))
    }

    @Test
    fun `the pass is asked as her, once, with room for the lines it may write`() {
        val dialogue = listOf(
            row(Sender.USER, null, 100, "the second hive is up"),
            row(Sender.AGENT, PersonaPrompts.BADGE, 110, "finally")
        )
        val request = PersonaEngine.reflectionRequest(
            card = "You are Yume. {{owner}} built you.",
            ownerName = "Sam",
            notebook = "rel | stage | past the polite part",
            dialogue = dialogue,
            notesAboutHimHeldBack = false
        )

        // Her card comes first: the one who decides what she keeps is her.
        assertTrue(request.systemPrompt.startsWith("You are Yume. Sam built you.\n\n"))
        assertTrue(request.systemPrompt.endsWith(PersonaPrompts.REFLECTION_SYSTEM_PROMPT))
        val asked = request.messages.single()
        assertEquals(Sender.USER, asked.sender)
        assertTrue(asked.text.contains("rel | stage | past the polite part"))
        assertTrue(asked.text.contains("he: the second hive is up"))
        assertTrue(asked.text.contains("i: finally"))
        assertFalse(asked.text.contains("Not shown"))
        assertEquals(ResponseFormat.TEXT, request.responseFormat)
        assertEquals(RetryPolicy.NONE, request.retryPolicy)
        // Five lines of the longest note are some 1,200 characters; this leaves room for them.
        val longest = PersonaNotes.LINES_PER_PASS * (PersonaNotes.MAX_NOTE_CHARS + 50)
        assertTrue(request.maxTokens * 3 >= longest)

        val heldBack = PersonaEngine.reflectionRequest("You are Yume.", "Sam", "", dialogue, notesAboutHimHeldBack = true)
        assertTrue(heldBack.messages.single().text.contains("Not shown: what you have noted about him, and what you saw on his screen."))
    }
}
