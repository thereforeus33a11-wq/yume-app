package com.opendroid.ai.core.persona

import com.opendroid.ai.data.models.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaActionRowsTest {

    @Test
    fun `every reason is one plain sentence that starts the same way`() {
        for (reason in PersonaActionRows.NotRun.entries) {
            val line = PersonaActionRows.notRun(reason)
            assertTrue(line, line.startsWith("Not run: "))
            assertTrue(line, line.endsWith("."))
            assertFalse(line, line.contains('\n'))
            // The app's words, not hers and not an apology.
            assertFalse(line, line.contains("sorry", ignoreCase = true))
            assertFalse(line, Regex("""\bI\b""").containsMatchIn(line))
        }
        assertEquals(
            "Not run: the planning tool asked a question instead of making a plan.",
            PersonaActionRows.notRun(PersonaActionRows.NotRun.ASKED)
        )
        assertEquals(
            "Not run: actions from Yume are switched off in his settings.",
            PersonaActionRows.notRun(PersonaActionRows.NotRun.ACTIONS_OFF)
        )
        // No two reasons read the same.
        assertEquals(
            PersonaActionRows.NotRun.entries.size,
            PersonaActionRows.NotRun.entries.map { it.reason }.toSet().size
        )
    }

    @Test
    fun `what a step was missing is said in plain words, without a name or a value`() {
        assertEquals("the duration", PersonaActionRows.needed("duration", contactChoice = false))
        assertEquals("the due date", PersonaActionRows.needed("dueDate", contactChoice = false))
        assertEquals("the save as", PersonaActionRows.needed("save_as", contactChoice = false))
        assertEquals("to know who it goes to", PersonaActionRows.needed("contact", contactChoice = false))
        assertEquals("to know who it goes to", PersonaActionRows.needed("to", contactChoice = false))
        assertEquals("the words to send", PersonaActionRows.needed("message", contactChoice = false))
        assertEquals("a detail the command did not give", PersonaActionRows.needed("value", contactChoice = false))
        assertEquals("a detail the command did not give", PersonaActionRows.needed(null, contactChoice = false))
        assertEquals("a detail the command did not give", PersonaActionRows.needed("  ", contactChoice = false))
        // A choice between contacts is named as that, whatever parameter it was for.
        assertEquals(
            "to know which of several contacts was meant",
            PersonaActionRows.needed("contact", contactChoice = true)
        )
    }

    @Test
    fun `a step that needed something ends the plan with a row, and says whether anything ran before`() {
        assertEquals(
            "Not run: it needed the duration.",
            PersonaActionRows.notRunNeeding("the duration", ranBefore = false)
        )
        val partway = PersonaActionRows.notRunNeeding("to know who it goes to", ranBefore = true)
        assertEquals("Stopped partway: the next step needed to know who it goes to.", partway)
        assertFalse(partway.contains("Not run"))
    }

    @Test
    fun `a changed plan is said to be the planning tool's work, not her words`() {
        val row = PersonaActionRows.changedPlanRecord("Yume")
        assertTrue(row.startsWith("Shown to you first: this plan changed while it ran."))
        assertTrue(row.contains("written by the planning tool"))
        assertTrue(row.endsWith("not by Yume."))
    }

    @Test
    fun `a plan that leaves the gate before it started was not run`() {
        assertEquals(
            "Not run: he turned the plan down.",
            PersonaActionRows.leftGate(PersonaActionRows.LeftGate.TURNED_DOWN, ran = 0, failed = 0)
        )
        assertEquals(
            "Not run: the plan was still waiting for his yes when he wrote again, so it was withdrawn.",
            PersonaActionRows.leftGate(PersonaActionRows.LeftGate.LEFT_WAITING, ran = 0, failed = 0)
        )
        assertEquals(
            "Not run: it was stopped while the plan was waiting for his yes.",
            PersonaActionRows.leftGate(PersonaActionRows.LeftGate.STOPPED, ran = 0, failed = 0)
        )
    }

    @Test
    fun `a plan that leaves the gate after steps ran is never said not to have run`() {
        for (how in PersonaActionRows.LeftGate.entries) {
            val row = PersonaActionRows.leftGate(how, ran = 1, failed = 0, reported = listOf("Message sent to Sam"))
            assertTrue(row, row.startsWith("Stopped partway: "))
            assertFalse(row, row.contains("Not run"))
            assertTrue(row, row.contains("Before that 1 step had run."))
            // No summary follows such a plan, so what the step reported is kept, word for word.
            assertTrue(row, row.endsWith("What the phone reported: Message sent to Sam"))
        }
        assertEquals(
            "Stopped partway: he turned down the rest of the plan. Before that 2 steps had run and 1 step had failed. " +
                "What the phone reported: Message sent to Sam. Alarm set for 7:00",
            PersonaActionRows.leftGate(
                PersonaActionRows.LeftGate.TURNED_DOWN, ran = 2, failed = 1,
                reported = listOf("Message sent to Sam", "Alarm set for 7:00")
            )
        )
        // A step that was tried and failed is not "not run" either.
        assertEquals(
            "Stopped partway: the rest of the plan was withdrawn when he wrote again instead of answering. " +
                "Before that 1 step had failed.",
            PersonaActionRows.leftGate(PersonaActionRows.LeftGate.LEFT_WAITING, ran = 0, failed = 1)
        )
        // Steps that ran and had nothing to report are still counted.
        assertEquals(
            "Stopped partway: the rest of the plan was stopped while it waited for his yes. " +
                "Before that 3 steps had run.",
            PersonaActionRows.leftGate(PersonaActionRows.LeftGate.STOPPED, ran = 3, failed = 0)
        )
    }

    @Test
    fun `a row about what became of her plan has a badge of its own, marked or not`() {
        assertTrue(PersonaActionRows.isPlanRow(PersonaActionRows.PLAN_BADGE))
        assertTrue(PersonaActionRows.isPlanRow(PersonaPrompts.appRowBadge(true, base = PersonaActionRows.PLAN_BADGE)))
        assertEquals(PersonaActionRows.PLAN_BADGE, PersonaPrompts.appRowBadge(false, base = PersonaActionRows.PLAN_BADGE))
        for (other in listOf(
            PersonaActions.COMMAND_BADGE, PersonaActions.BORROWED_BADGE, PersonaActions.REIN_BADGE,
            "System", PersonaPrompts.PRIVATE_RESULT_BADGE, PersonaPrompts.BADGE, null
        )) {
            assertFalse(other.toString(), PersonaActionRows.isPlanRow(other))
        }
        // Such a row can repeat what a step reported or what the planning tool wrote. It is
        // not her own words, so a later command of hers is still held against it.
        assertFalse(PersonaActions.isHerOwnWordsRow(PersonaActionRows.PLAN_BADGE))
        // Marked, it is held back from a route that could read it like any other app row.
        val marked = ChatMessage(
            id = "1", text = "Stopped partway: he turned down the rest of the plan.",
            sender = ChatMessage.Sender.AGENT,
            modelBadge = PersonaPrompts.appRowBadge(true, base = PersonaActionRows.PLAN_BADGE)
        )
        assertTrue(PersonaPrompts.isPrivateResult(marked))
        assertFalse(PersonaPrompts.isPrivateResult(marked.copy(modelBadge = PersonaActionRows.PLAN_BADGE)))
    }

    @Test
    fun `a change that ran on her rein names the new steps and their words as the planning tool's`() {
        val row = PersonaActionRows.changedOnReinRecord(
            "Yume",
            stepLines = listOf("Send WhatsApp to +15550100"),
            outgoingTexts = listOf("running late, start without me")
        )
        assertEquals(
            "The planning tool changed this plan while it ran (1 step, written by the planning tool, not by Yume). " +
                "It ran without asking, by the rein in his settings:\n" +
                "• Send WhatsApp to +15550100\n" +
                "Words the new steps send, in full:\n" +
                "\"running late, start without me\"",
            row
        )
        val silent = PersonaActionRows.changedOnReinRecord("Yume", listOf("Set alarm", "Open app"), emptyList())
        assertTrue(silent.contains("(2 steps, written by the planning tool, not by Yume)"))
        // Her next prompt gets one line of the row, cut at a fixed length: the steps must fit into it.
        val shaped = PersonaPrompts.shapeHistory(
            listOf(
                ChatMessage(id = "1", text = "go on", sender = ChatMessage.Sender.USER),
                ChatMessage(id = "2", text = row, sender = ChatMessage.Sender.AGENT, modelBadge = PersonaActionRows.PLAN_BADGE)
            )
        )
        assertTrue(shaped.deviceActivity.single().contains("• Send WhatsApp to +15550100"))
        assertTrue(silent.endsWith("• Set alarm\n• Open app"))
        assertFalse(silent.contains("Words the new steps send"))
    }

    @Test
    fun `a command line that was taken out without running is listed with its reason`() {
        // Not on the last line: removed from what is shown, and never run.
        assertEquals(
            listOf(PersonaActionRows.Unrun("flashlight on", PersonaActionRows.NotRun.NOT_LAST_LINE)),
            PersonaActionRows.unrunCommands("sure\n>> flashlight on\nthere you go")
        )
        // Two command lines: only the last one is handed on.
        val two = "ok\n>> open spotify\n>> play something loud"
        assertEquals("play something loud", PersonaActions.split(two).command)
        assertEquals(
            listOf(PersonaActionRows.Unrun("open spotify", PersonaActionRows.NotRun.NOT_LAST_LINE)),
            PersonaActionRows.unrunCommands(two)
        )
        // A last line the app does not take for a command.
        assertEquals(
            listOf(PersonaActionRows.Unrun("!!", PersonaActionRows.NotRun.NOT_A_COMMAND)),
            PersonaActionRows.unrunCommands("fine\n>> !!")
        )
        val tooLong = "text nene: " + "the bees are back in the box. ".repeat(20)
        assertTrue(tooLong.length > 500)
        assertEquals(null, PersonaActions.split("on it\n>> $tooLong").command)
        assertEquals(
            listOf(PersonaActionRows.Unrun(tooLong.trim(), PersonaActionRows.NotRun.NOT_A_COMMAND)),
            PersonaActionRows.unrunCommands("on it\n>> $tooLong")
        )
        // A command that is handed on, a bare marker and a reply without any marker leave nothing.
        for (reply in listOf("fine\n>> flashlight on", ">> flashlight on\n", "ok\n>>\nthen", ">>", "3 > 2. obviously", "")) {
            assertEquals(reply, emptyList<PersonaActionRows.Unrun>(), PersonaActionRows.unrunCommands(reply))
        }
        // Every line it lists is one the reply is shown without.
        for (reply in listOf("sure\n>> flashlight on\nthere you go", two, "fine\n>> !!")) {
            val shown = PersonaActions.split(reply).text
            PersonaActionRows.unrunCommands(reply).forEach { assertFalse(reply, shown.contains(it.command)) }
        }
    }

    @Test
    fun `while a reply streams, the bubble never shows a command line`() {
        val reply = "fine. *rolls eyes*\nwatch this\n>> flashlight on"
        // Every prefix of the reply, the way the chunks arrive.
        for (end in 1..reply.length) {
            val shown = PersonaActionRows.shownSoFar(reply.substring(0, end))
            assertFalse("after $end chars: $shown", shown.contains(">"))
            assertFalse("after $end chars: $shown", shown.contains("flashlight"))
        }
        // Her gesture is hers and stays; only the command line is taken out.
        assertEquals("fine. *rolls eyes*\nwatch this", PersonaActionRows.shownSoFar(reply))
        // The view of the whole reply is what is stored when the reply is complete.
        assertEquals(
            PersonaPrompts.cleanReply(PersonaActions.split(reply).text),
            PersonaActionRows.shownSoFar(reply)
        )
    }

    @Test
    fun `a reply that is only a command shows nothing at all`() {
        for (soFar in listOf(">", ">>", ">> ", ">> open the cam", ">> open the camera", "\n>> open the camera\n", "", "   ")) {
            assertEquals(soFar, "", PersonaActionRows.shownSoFar(soFar))
        }
    }

    @Test
    fun `a reply without a command is shown as it will stand`() {
        assertEquals("the boots are in a back street", PersonaActionRows.shownSoFar("Yume: the boots are in a back street"))
        assertEquals("did not", PersonaActionRows.shownSoFar("did *not*"))
        // An angle bracket inside a line is her text and stays.
        assertEquals("3 > 2. obviously", PersonaActionRows.shownSoFar("3 > 2. obviously"))
    }

    @Test
    fun `the label for a row of hers that was cut off does not call her an assistant`() {
        assertEquals("(cut off)", PersonaActionRows.CUT_OFF_LABEL)
        assertFalse(PersonaActionRows.CUT_OFF_LABEL.contains("assistant", ignoreCase = true))
    }
}
