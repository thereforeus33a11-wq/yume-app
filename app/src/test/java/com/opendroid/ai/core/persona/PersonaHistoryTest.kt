package com.opendroid.ai.core.persona

import com.opendroid.ai.core.agent.PlanRecord
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStatus
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How the stored chat reaches her prompt and her notebook pass: what became of a message
 * of his is read off the badge on its row, the app's lines carry their age and say when
 * they were cut, a secret is only ever its marker, and a few commands do not push the
 * talk out of her sight.
 */
class PersonaHistoryTest {

    private val minute = 60_000L
    private val now = 1_700_000_000_000L
    private var nextId = 0

    private fun owner(text: String, badge: String? = PersonaPrompts.OWNER_TALK_BADGE, minutesAgo: Long = 0) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, modelBadge = badge, timestamp = now - minutesAgo * minute)

    private fun yume(text: String, badge: String = PersonaPrompts.BADGE, minutesAgo: Long = 0) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, modelBadge = badge, timestamp = now - minutesAgo * minute)

    private fun app(text: String, badge: String = "System", minutesAgo: Long = 0) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, modelBadge = badge, timestamp = now - minutesAgo * minute)

    // ── What became of a message of his ──────────────────────────────────────────────

    @Test
    fun `a command is labelled by its badge even when no row follows it`() {
        val shaped = PersonaPrompts.shapeHistory(
            listOf(owner("hi"), yume("mm"), owner("text bob im late", badge = PersonaPrompts.OWNER_COMMAND_BADGE))
        )
        assertEquals(
            listOf("hi", "mm", PersonaPrompts.HANDLED_COMMAND_LABEL + "text bob im late"),
            shaped.dialogue.map { it.text }
        )
    }

    @Test
    fun `talk that happens to be followed by an app row is not taken for a command`() {
        // A row marked as not yet a command stays talk, whatever the app writes after it.
        val shaped = PersonaPrompts.shapeHistory(
            listOf(owner("you there"), app("I cancelled the plan I proposed here since you started a new task elsewhere."))
        )
        assertEquals(listOf("you there"), shaped.dialogue.map { it.text })
    }

    @Test
    fun `a row stored before rows were marked is still judged by the row that follows it`() {
        val shaped = PersonaPrompts.shapeHistory(
            listOf(owner("call dad", badge = null), app("calling"), owner("what are you doing", badge = null), yume("nothing"))
        )
        assertEquals(
            listOf(PersonaPrompts.HANDLED_COMMAND_LABEL + "call dad\nwhat are you doing", "nothing"),
            shaped.dialogue.map { it.text }
        )
    }

    @Test
    fun `an answer to the app is labelled as that and is not replayed to her as talk`() {
        val rows = listOf(
            owner("text mom", badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("What should I tell Mom?", badge = PersonaPrompts.QUESTION_BADGE),
            owner("you there?", badge = PersonaPrompts.OWNER_ANSWER_BADGE),
            app("Message sent to Mom!")
        )
        val shaped = PersonaPrompts.shapeHistory(rows)
        assertEquals(
            PersonaPrompts.HANDLED_COMMAND_LABEL + "text mom\n" + PersonaPrompts.ANSWER_LABEL + "you there?",
            shaped.dialogue.single().text
        )
        assertTrue(PersonaPrompts.ANSWER_LABEL.contains("not said to you"))
        // The question is among the app's lines, as a question and not as a result.
        assertEquals(
            listOf(PersonaPrompts.QUESTION_LABEL + "What should I tell Mom?", "Message sent to Mom!"),
            shaped.deviceActivity
        )
    }

    @Test
    fun `shaping the talk a second time does not label it a second time`() {
        val once = PersonaPrompts.shapeHistory(
            listOf(
                owner("torch on", badge = PersonaPrompts.OWNER_COMMAND_BADGE),
                owner("yes", badge = PersonaPrompts.OWNER_ANSWER_BADGE),
                yume("mm")
            )
        ).dialogue
        val twice = PersonaPrompts.shapeHistory(once + owner("so", badge = null)).dialogue
        assertEquals(once.map { it.text } + "so", twice.map { it.text })
        assertEquals(1, Regex(Regex.escape(PersonaPrompts.HANDLED_COMMAND_LABEL)).findAll(twice.first().text).count())
    }

    // ── Secrets ──────────────────────────────────────────────────────────────────────

    @Test
    fun `a secret he gave is only ever its marker, in her prompt, in her notebook pass and in the stock chat`() {
        // Even a row that was somehow stored with the words in it.
        val leaked = owner("save my door code 4471 as a secret", badge = PersonaPrompts.OWNER_SECRET_BADGE)
        val stored = owner(PersonaPrompts.SECRET_MARKER, badge = PersonaPrompts.OWNER_SECRET_BADGE)
        for (row in listOf(leaked, stored)) {
            val rows = listOf(owner("hi"), yume("mm"), row, app("Securely saved 'door' in Level 4 hardware-encrypted storage."))
            val chat = PersonaPrompts.shapeHistory(rows, nowMillis = now)
            val notebook = PersonaPrompts.shapeHistory(rows, forNotebook = true)
            val transcript = PersonaPrompts.reflectionUserPrompt("", notebook.dialogue)
            val stock = PersonaPrompts.stockHistory(rows, holdBack = false)
            val everything = chat.dialogue.joinToString { it.text } + chat.deviceActivity.joinToString() +
                transcript + stock.joinToString { it.text }

            assertFalse(everything, everything.contains("4471"))
            assertTrue(chat.dialogue.last().text.endsWith(PersonaPrompts.SECRET_MARKER))
            assertTrue(transcript.contains(PersonaPrompts.SECRET_MARKER))
            assertEquals(PersonaPrompts.SECRET_MARKER, stock.single { PersonaPrompts.isSecretRow(it) }.text)
        }
        assertEquals("(a secret, kept in the phone's secure store)", PersonaPrompts.SECRET_MARKER)
    }

    @Test
    fun `only a row of his can stand for a secret`() {
        assertFalse(PersonaPrompts.isSecretRow(app("x", badge = PersonaPrompts.OWNER_SECRET_BADGE)))
        assertFalse(PersonaPrompts.isSecretRow(owner("x")))
        val typed = owner("the word secret is not a secret")
        assertEquals(typed, PersonaPrompts.withoutSecret(typed))
    }

    // ── A contact he tapped ──────────────────────────────────────────────────────────

    @Test
    fun `the name of a contact he tapped stays on the phone where a host could read the prompt`() {
        val rows = listOf(
            owner("call riya", badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("Which 'riya' do you mean?\n\n1. Riya Fernhill", badge = PersonaPrompts.appRowBadge(true, PersonaPrompts.QUESTION_BADGE)),
            owner("Riya Fernhill", badge = PersonaPrompts.OWNER_PICK_BADGE),
            app("Calling now.")
        )
        val held = PersonaPrompts.shapeHistory(rows, holdBackPrivateResults = true)
        val heldText = held.dialogue.joinToString { it.text } + held.deviceActivity.joinToString()
        assertFalse(heldText, heldText.contains("Fernhill"))
        assertTrue(heldText, heldText.contains(PersonaPrompts.PICKED_CONTACT_PLACEHOLDER))
        // Held back, the row still says that it was a question.
        assertEquals(PersonaPrompts.QUESTION_LABEL + PersonaPrompts.PRIVATE_RESULT_PLACEHOLDER, held.deviceActivity.first())

        val stock = PersonaPrompts.stockHistory(rows, holdBack = true).joinToString { it.text }
        assertFalse(stock, stock.contains("Fernhill"))

        // Her notebook pass goes the same way as her replies, so it is held back there too.
        val talk = rows + listOf(yume("she never picks up"), owner("she will"))
        val notebook = PersonaPrompts.reflectionUserPrompt(
            "",
            PersonaPrompts.shapeHistory(talk, holdBackPrivateResults = true, forNotebook = true).dialogue
        )
        assertFalse(notebook, notebook.contains("Fernhill"))
        assertTrue(notebook, notebook.contains("he: " + PersonaPrompts.HANDLED_COMMAND_LABEL + "call riya"))
        assertTrue(notebook, notebook.contains(PersonaPrompts.ANSWER_LABEL + PersonaPrompts.PICKED_CONTACT_PLACEHOLDER))
        assertTrue(notebook, notebook.contains("he: she will"))
        // On a private route the pass reads the name like everything else.
        val openNotebook = PersonaPrompts.reflectionUserPrompt(
            "",
            PersonaPrompts.shapeHistory(talk, forNotebook = true).dialogue
        )
        assertTrue(openNotebook, openNotebook.contains("Riya Fernhill"))

        // On a private route she reads it like everything else, labelled as an answer.
        val open = PersonaPrompts.shapeHistory(rows)
        assertTrue(open.dialogue.single().text.endsWith(PersonaPrompts.ANSWER_LABEL + "Riya Fernhill"))
        // Something he typed himself is his own words and is not held back.
        val typed = owner("the second one", badge = PersonaPrompts.OWNER_ANSWER_BADGE)
        assertEquals(listOf(typed), PersonaPrompts.withPrivateResultsHeldBack(listOf(typed)))
    }

    // ── The app's lines ──────────────────────────────────────────────────────────────

    @Test
    fun `every app line carries its age`() {
        val shaped = PersonaPrompts.shapeHistory(
            listOf(
                owner("silent mode", badge = PersonaPrompts.OWNER_COMMAND_BADGE, minutesAgo = 26 * 60),
                app("Phone is now on silent mode.", minutesAgo = 26 * 60),
                app("alarm. ok", badge = "alias", minutesAgo = 3),
                app("Your alarm is set for 7:00 AM!", minutesAgo = 0)
            ),
            nowMillis = now
        )
        assertEquals(
            listOf(
                "(yesterday) Phone is now on silent mode.",
                "(3 min ago) " + PersonaPrompts.STARTED_LABEL + "alarm. ok",
                "(just now) Your alarm is set for 7:00 AM!"
            ),
            shaped.deviceActivity
        )
    }

    @Test
    fun `an age is a few plain words`() {
        assertEquals("just now", PersonaPrompts.age(0))
        assertEquals("just now", PersonaPrompts.age(59_000))
        // A clock that was set back must not produce a line from the future.
        assertEquals("just now", PersonaPrompts.age(-5 * minute))
        assertEquals("1 min ago", PersonaPrompts.age(minute))
        assertEquals("59 min ago", PersonaPrompts.age(59 * minute))
        assertEquals("1 h ago", PersonaPrompts.age(60 * minute))
        assertEquals("23 h ago", PersonaPrompts.age(23 * 60 * minute + 59 * minute))
        assertEquals("yesterday", PersonaPrompts.age(24 * 60 * minute))
        assertEquals("yesterday", PersonaPrompts.age(47 * 60 * minute))
        assertEquals("2 days ago", PersonaPrompts.age(48 * 60 * minute))
        assertEquals("9 days ago", PersonaPrompts.age(9 * 24 * 60 * minute))
    }

    @Test
    fun `a line that had to be shortened says so`() {
        val long = "Here are your notifications: " + "Riya says the hive inspector comes on friday. ".repeat(12)
        val line = PersonaPrompts.shapeHistory(listOf(app(long))).deviceActivity.single()
        assertTrue(line, line.endsWith(PersonaPrompts.CUT_MARK))
        assertTrue(line.length < long.length)
        // A line that fits is left as it is.
        assertEquals("Flashlight turned on", PersonaPrompts.shapeHistory(listOf(app("Flashlight turned on"))).deviceActivity.single())
        assertEquals(" [cut]", PersonaPrompts.CUT_MARK)
    }

    @Test
    fun `a long first result cannot hide that a later step failed`() {
        val record = "Here are your notifications: " + "Riya says the hive inspector comes on friday. ".repeat(12) +
            "\nFailed: set alarm. App 'Clock' is not installed.\nNot run: open app."
        val line = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single()
        assertTrue(line, line.contains(PersonaPrompts.CUT_MARK))
        assertTrue(line, line.contains("Failed: set alarm. App 'Clock' is not installed."))
        assertTrue(line, line.endsWith("Not run: open app."))
        assertFalse(line.contains('\n'))
    }

    @Test
    fun `a result of many lines cannot push the line about a failed step out of the row`() {
        // What the phone read out, eleven lines of it, and then the step that failed.
        val read = "Here are your notifications:\n" + (1..10).joinToString("\n") { "Riya: message number $it about the hives" }
        val record = "$read\nFailed: send SMS to Dad. There was no connection."
        val parts = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single().split(" / ")

        assertEquals(
            listOf(
                // The top of the row, as much of it as fits, and the gap marked where it is.
                "Here are your notifications:",
                "Riya: message number 1 about the hives",
                "Riya: message number 2 about the hives",
                "Riya: message number 3 about the hives",
                "Riya: message number 4 about the hives [cut]",
                // Its last two lines, whatever they are, and the line the app words itself.
                "Riya: message number 9 about the hives",
                "Riya: message number 10 about the hives",
                "Failed: send SMS to Dad. There was no connection."
            ),
            parts
        )
    }

    @Test
    fun `every kind of line about a step that did not go through is kept, in the order the record has them`() {
        val done = (1..9).joinToString("\n") { "Done: step $it." }
        val record = done + "\nFailed: set alarm. App 'Clock' is not installed." +
            "\nWaiting for you: send the draft." +
            "\nStopped before the end. Nothing failed." +
            "\nInterrupted: call (it may or may not have gone through)." +
            "\nNot run: open app, set timer."
        val parts = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single().split(" / ")

        assertEquals(
            listOf(
                // Three of the nine done lines fit beside them: the first and the last two, with the gap marked.
                "Done: step 1. [cut]", "Done: step 8.", "Done: step 9.",
                "Failed: set alarm. App 'Clock' is not installed.",
                "Waiting for you: send the draft.",
                "Stopped before the end. Nothing failed.",
                "Interrupted: call (it may or may not have gone through).",
                "Not run: open app, set timer."
            ),
            parts
        )
    }

    // A step of a plan as the plan loop leaves it.
    private fun step(id: String, action: String, status: StepStatus, result: String? = null, error: String? = null) = PlanStep(
        stepId = id,
        order = id.filter(Char::isDigit).toInt(),
        description = "",
        action = action,
        params = if (action.startsWith("SEND_")) mapOf("contact" to "Dad", "message" to "running late") else emptyMap(),
        status = status,
        result = result,
        error = error
    )

    private fun plan(vararg steps: PlanStep) = Plan(
        planId = "p1",
        goal = "",
        estimatedDuration = "",
        estimatedSteps = steps.size,
        steps = steps.toList(),
        status = PlanStatus.FAILED
    )

    private fun notifications(count: Int) =
        "Here are your notifications:\n" + (1..count).joinToString("\n") { "Riya: message number $it about the hives" }

    // What the handler of a message that was left as a draft reports, word for word.
    private val handOff =
        "I've opened the chat with Dad on WhatsApp with your message ready. Review it and tap Send; sending was not verified."

    @Test
    fun `a step that was handed to him stays in her prompt in the handler's own words however long a result was`() {
        // The record words a hand-off with the handler's sentence, which opens like no
        // line of the app's. Built by the record itself, so that this holds what it writes.
        val record = PlanRecord.of(
            plan(
                step("s1", "READ_NOTIFICATIONS", StepStatus.COMPLETED, result = notifications(10)),
                step("s2", "SEND_WHATSAPP", StepStatus.FAILED, error = handOff)
            ),
            isSuccess = false,
            canonicalName = { it.action },
            handedOver = { it.stepId == "s2" }
        ).text
        assertEquals(12, record.lines().size)
        assertEquals(handOff, record.lines().last())

        val parts = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single().split(" / ")

        // Whole, with the words that say the message did not go out.
        assertEquals(handOff, parts.last())
        assertEquals("Here are your notifications:", parts.first())
        assertEquals("Riya: message number 5 about the hives [cut]", parts[5])
        assertEquals("Riya: message number 10 about the hives", parts[6])
        assertEquals(8, parts.size)
    }

    @Test
    fun `a hand-off keeps its place and its words when failed steps and steps that never ran follow it`() {
        val record = PlanRecord.of(
            plan(
                step("s1", "READ_NOTIFICATIONS", StepStatus.COMPLETED, result = notifications(10)),
                step("s2", "SEND_WHATSAPP", StepStatus.FAILED, error = handOff),
                step("s3", "SEND_SMS", StepStatus.FAILED, error = "There was no connection."),
                step("s4", "SET_ALARM", StepStatus.FAILED, error = "App 'Clock' is not installed."),
                step("s5", "OPEN_APP", StepStatus.PENDING)
            ),
            isSuccess = false,
            canonicalName = { it.action },
            handedOver = { it.stepId == "s2" }
        ).text

        val parts = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single().split(" / ")

        val at = parts.indexOf(handOff)
        assertTrue(parts.toString(), at > 0)
        assertEquals(3, parts.drop(at + 1).size)
        assertTrue(parts.toString(), parts.drop(at + 1).take(2).all { it.startsWith("Failed: ") })
        assertTrue(parts.toString(), parts.last().startsWith("Not run: "))
    }

    @Test
    fun `in a short row too a hand-off is not cut down to make room for the result above it`() {
        // Six lines: nothing is left out, and each line of the result gets its share of the row.
        val record = PlanRecord.of(
            plan(
                step("s1", "READ_NOTIFICATIONS", StepStatus.COMPLETED, result = notifications(4)),
                step("s2", "SEND_WHATSAPP", StepStatus.FAILED, error = handOff)
            ),
            isSuccess = false,
            canonicalName = { it.action },
            handedOver = { it.stepId == "s2" }
        ).text
        val line = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single()

        assertTrue(line, line.endsWith(" / $handOff"))
        assertFalse(line, line.contains(PersonaPrompts.CUT_MARK))
        // A line that is longer than a row of one line may be is still shortened, and says so.
        val long = handOff + " " + "Riya is waiting for it. ".repeat(8)
        val cut = PersonaPrompts.shapeHistory(listOf(app("Done: step 1.\nDone: step 2.\n$long"))).deviceActivity.single()
        assertTrue(cut, cut.contains("sending was not verified."))
        assertTrue(cut, cut.endsWith(PersonaPrompts.CUT_MARK))
    }

    @Test
    fun `lines left out above the first one she is given are marked too`() {
        // More lines about steps that did not go through than a row holds: nothing else fits.
        val record = "Done: step 1.\nDone: step 2.\n" + (1..9).joinToString("\n") { "Failed: step $it." }
        val parts = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single().split(" / ")

        assertEquals(listOf("[cut]", "Failed: step 1."), parts.take(2))
        // And the one that did not fit at the end is marked like any other.
        assertEquals("Failed: step 8. [cut]", parts.last())
        assertEquals(9, parts.size)
    }

    @Test
    fun `the record the app writes for a plan keeps its failed step in her prompt however long a result was`() {
        // Held against the record itself, so that a change to its wording cannot quietly
        // take the failed line out of her sight again.
        val record = PlanRecord.of(
            plan(
                step("s1", "READ_NOTIFICATIONS", StepStatus.COMPLETED, result = notifications(10)),
                step("s2", "SEND_SMS", StepStatus.FAILED, error = "There was no connection.")
            ),
            isSuccess = false,
            canonicalName = { it.action }
        ).text
        assertTrue(record, record.lines().size > 8)

        val line = PersonaPrompts.shapeHistory(listOf(app(record))).deviceActivity.single()

        assertTrue(line, line.contains("Failed: "))
        assertTrue(line, line.contains("Dad"))
        assertTrue(line, line.startsWith("Here are your notifications:"))
    }

    @Test
    fun `a row of very many lines keeps its top and its end, and is marked where lines were left out`() {
        val many = (1..12).joinToString("\n") { "line $it" }
        val parts = PersonaPrompts.shapeHistory(listOf(app(many))).deviceActivity.single().split(" / ")
        assertEquals(
            listOf("line 1", "line 2", "line 3", "line 4", "line 5", "line 6 [cut]", "line 11", "line 12"),
            parts
        )
    }

    @Test
    fun `what the planner said is filed as the planner's words, not as a result`() {
        val shaped = PersonaPrompts.shapeHistory(
            listOf(
                owner("alarm at 7 and quiet", badge = PersonaPrompts.OWNER_COMMAND_BADGE),
                app("I've set your alarm and switched on do not disturb.", badge = PersonaPrompts.PLANNER_BADGE),
                app("Your alarm is set for 7:00 AM!")
            )
        )
        assertEquals(
            listOf(
                PersonaPrompts.PLANNER_LABEL + "I've set your alarm and switched on do not disturb.",
                "Your alarm is set for 7:00 AM!"
            ),
            shaped.deviceActivity
        )
        assertTrue(PersonaPrompts.PLANNER_LABEL.contains("not a result"))
        // Neither badge is hers, and both can be marked private like any app row.
        for (badge in listOf(PersonaPrompts.PLANNER_BADGE, PersonaPrompts.QUESTION_BADGE)) {
            assertFalse(PersonaPrompts.isHers(app("x", badge = badge)))
            assertTrue(PersonaPrompts.isPrivateResult(app("x", badge = PersonaPrompts.appRowBadge(true, badge))))
        }
    }

    @Test
    fun `the planner's reasons for going on do not push what the phone did out of her prompt`() {
        val goesOn = PersonaPrompts.PLANNER_GOES_ON_PREFIX
        // A plan of six steps: the trace, a reason after each of the first five, the record.
        val rows = listOf(owner("do all six", badge = PersonaPrompts.OWNER_COMMAND_BADGE)) +
            app("Running: 6 steps", badge = "Auto-approved") +
            (1..5).map { app(goesOn + "step $it worked, on to the next", badge = PersonaPrompts.PLANNER_BADGE) } +
            app("Message sent to Bob!\nYour alarm is set for 7:00 AM!")

        val shaped = PersonaPrompts.shapeHistory(rows)
        assertEquals(
            listOf(
                "Running: 6 steps",
                PersonaPrompts.PLANNER_LABEL + goesOn + "step 4 worked, on to the next",
                PersonaPrompts.PLANNER_LABEL + goesOn + "step 5 worked, on to the next",
                "Message sent to Bob! / Your alarm is set for 7:00 AM!"
            ),
            shaped.deviceActivity
        )
        // The stock chat is given the same few.
        val stock = PersonaPrompts.stockHistory(rows, holdBack = false).map { it.text }
        assertEquals(2, stock.count { it.startsWith(goesOn) })
        assertTrue(stock.contains("Running: 6 steps"))

        // Why a plan was stopped or changed is not one of these and is never dropped,
        // and neither is what a talk step said. A row marked private counts like any other.
        val kept = (1..4).map { app("Planner's reason: the battery is above 20", badge = PersonaPrompts.PLANNER_BADGE) } +
            (1..3).map { app(goesOn + "fine so far", badge = PersonaPrompts.appRowBadge(true, PersonaPrompts.PLANNER_BADGE)) }
        val lines = PersonaPrompts.shapeHistory(kept, holdBackPrivateResults = true).deviceActivity
        assertEquals(4, lines.count { it.contains("the battery is above 20") })
        assertEquals(2, lines.count { it.contains(PersonaPrompts.PRIVATE_RESULT_PLACEHOLDER) })
        // Words of his or hers that happen to open the same way are talk and stay.
        val talk = listOf(owner(goesOn + "one"), yume("mm"), owner(goesOn + "two"), yume("mm"), owner(goesOn + "three"))
        assertEquals(3, PersonaPrompts.shapeHistory(talk).dialogue.count { it.sender == Sender.USER })
    }

    @Test
    fun `her prompt is told that an app line is from when it was written`() {
        val text = PersonaPrompts.chatSystemPrompt(
            card = "You are Yume.",
            ownerName = "Sam",
            autoModeLabel = "OFF",
            relevantContext = "",
            notes = "",
            deviceActivity = listOf("(yesterday) Phone is now on silent mode."),
            screenshotAttached = false
        )
        assertTrue(text.contains("An app line says what was true when it was written, not what is true now"))
        assertTrue(text.contains("[cut]"))
    }

    @Test
    fun `her prompt is told what the cut mark means wherever it stands in a line`() {
        val text = PersonaPrompts.chatSystemPrompt(
            card = "You are Yume.",
            ownerName = "Sam",
            autoModeLabel = "OFF",
            relevantContext = "",
            notes = "",
            deviceActivity = emptyList(),
            screenshotAttached = false
        )
        assertTrue(
            text.contains(
                "Where an app line has [cut], something was left out at that place: the rest of a long text, " +
                    "or whole lines of a longer record."
            )
        )
        // Which is where the mark is put: after a text that was shortened, and inside a
        // line where lines of the record are missing.
        val shortened = PersonaPrompts.shapeHistory(listOf(app("Riya says the hive inspector comes on friday. ".repeat(12))))
            .deviceActivity.single()
        assertTrue(shortened, shortened.endsWith("[cut]"))
        val linesMissing = PersonaPrompts.shapeHistory(listOf(app((1..12).joinToString("\n") { "line $it" })))
            .deviceActivity.single()
        assertTrue(linesMissing, linesMissing.contains("line 6 [cut] / line 11"))
        assertFalse(linesMissing, linesMissing.endsWith("[cut]"))
    }

    @Test
    fun `for a moment of her own only app lines from the last half hour are passed`() {
        val rows = listOf(
            owner("silent mode", badge = PersonaPrompts.OWNER_COMMAND_BADGE, minutesAgo = 200),
            app("Phone is now on silent mode.", minutesAgo = 200),
            owner("and the torch", badge = PersonaPrompts.OWNER_COMMAND_BADGE, minutesAgo = 190),
            app("Flashlight turned on", minutesAgo = 31),
            app("Timer finished", minutesAgo = 29)
        )
        val shaped = PersonaPrompts.shapeHistory(
            rows,
            nowMillis = now,
            activityMaxAgeMillis = PersonaOwnTime.MAX_APP_LINE_AGE_MILLIS
        )
        assertEquals(listOf("(29 min ago) Timer finished"), shaped.deviceActivity)
        assertEquals(30 * minute, PersonaOwnTime.MAX_APP_LINE_AGE_MILLIS)
        // The talk itself is not cut by age.
        assertEquals(1, shaped.dialogue.size)
    }

    // ── How much of the talk she sees ────────────────────────────────────────────────

    @Test
    fun `a run of commands does not push the conversation out of her sight`() {
        val talk = (1..8).flatMap { listOf(owner("his line $it"), yume("her line $it")) }
        // Three commands, each with the rows the app writes around one.
        val commands = (1..3).flatMap {
            listOf(
                owner("command $it", badge = PersonaPrompts.OWNER_COMMAND_BADGE),
                app("alarm. ok", badge = "alias"),
                app("Running: 1 step\n• Set alarm", badge = "Auto-approved"),
                app("Your alarm is set for 7:0$it AM!")
            )
        }
        val shaped = PersonaPrompts.shapeHistory(talk + commands + owner("so where were we"))

        val replayed = shaped.dialogue.joinToString("\n") { it.text }
        // Sixteen rows of talk, counted after the app's rows are taken out.
        assertTrue(replayed, replayed.contains("her line 3"))
        assertTrue(replayed, replayed.contains("his line 8"))
        assertTrue(replayed, replayed.contains("so where were we"))
        assertFalse(replayed, replayed.contains("his line 1\n"))
        assertEquals(16, PersonaPrompts.MAX_DIALOGUE_ROWS)
        assertEquals(6, shaped.deviceActivity.size)
        assertEquals(Sender.USER, shaped.dialogue.first().sender)
    }

    @Test
    fun `the number of rows of talk kept is the caller's to set`() {
        val talk = (1..10).flatMap { listOf(owner("his $it"), yume("hers $it")) }
        val shaped = PersonaPrompts.shapeHistory(talk, maxDialogueRows = 4)
        assertEquals(listOf("his 9", "hers 9", "his 10", "hers 10"), shaped.dialogue.map { it.text })
    }

    // ── What she read off his screen ─────────────────────────────────────────────────

    @Test
    fun `a reply written with his screen in front of her is stored as hers and marked as that`() {
        assertEquals("Yume (screen)", PersonaPrompts.SCREEN_BADGE)
        assertEquals(PersonaPrompts.BADGE, PersonaPrompts.replyBadge(sawScreen = false))
        assertEquals(PersonaPrompts.SCREEN_BADGE, PersonaPrompts.replyBadge(sawScreen = true))
        assertEquals(PersonaPrompts.STOPPED_BADGE, PersonaPrompts.replyBadge(sawScreen = false, stopped = true))
        assertEquals(PersonaPrompts.SCREEN_STOPPED_BADGE, PersonaPrompts.replyBadge(sawScreen = true, stopped = true))

        for (badge in listOf(PersonaPrompts.SCREEN_BADGE, PersonaPrompts.SCREEN_STOPPED_BADGE)) {
            val reply = yume("bob moving to osaka next month. good riddance", badge = badge)
            assertTrue(badge, PersonaPrompts.isHers(reply))
            assertTrue(badge, PersonaPrompts.readOffScreen(reply))
            assertFalse(badge, PersonaPrompts.isPrivateResult(reply))
        }
        assertFalse(PersonaPrompts.readOffScreen(yume("mm")))
        assertFalse(PersonaPrompts.readOffScreen(yume("mm", badge = PersonaPrompts.STOPPED_BADGE)))
        // A row of his or of the app's is never hers, whatever badge it carries.
        assertFalse(PersonaPrompts.readOffScreen(owner("x", badge = PersonaPrompts.SCREEN_BADGE)))
    }

    @Test
    fun `the notebook pass is told which line she read off his screen, and ordinary talk after it is not marked`() {
        val rows = listOf(
            owner("what does this say", minutesAgo = 9),
            yume("bob moving to osaka next month. good riddance", badge = PersonaPrompts.SCREEN_BADGE, minutesAgo = 9),
            owner("i sold the hive", minutesAgo = 5),
            yume("finally", minutesAgo = 5),
            owner("you would miss the honey", minutesAgo = 1),
            yume("i would not", minutesAgo = 1)
        )
        val notebook = PersonaPrompts.shapeHistory(rows, forNotebook = true).dialogue
        val transcript = PersonaPrompts.reflectionUserPrompt("", notebook)

        assertTrue(transcript, transcript.contains("i: ${PersonaPrompts.SCREEN_REPLY_LABEL}bob moving to osaka"))
        assertTrue(PersonaPrompts.SCREEN_REPLY_LABEL.contains("not something he told me"))
        // The talk that followed is hers and his as it always was.
        assertTrue(transcript, transcript.contains("he: i sold the hive"))
        assertTrue(transcript, transcript.contains("i: finally"))
        assertTrue(transcript, transcript.contains("i: i would not"))
        assertEquals(1, Regex(Regex.escape(PersonaPrompts.SCREEN_REPLY_LABEL)).findAll(transcript).count())

        // In her own chat prompt the reply is replayed as she said it, with no label in her mouth.
        val chat = PersonaPrompts.shapeHistory(rows).dialogue
        assertEquals("bob moving to osaka next month. good riddance", chat[1].text)
        assertFalse(chat.joinToString { it.text }.contains(PersonaPrompts.SCREEN_REPLY_LABEL))
    }

    @Test
    fun `the notebook pass is handed the talk shaped for it, held back by the route it travels on`() {
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        val reflect = engine.substringAfter("internal suspend fun reflect(").substringBefore("class Heard(")
        val route = reflect.indexOf("val heldBack = config.holdsBackDetails(RouteClassifier.personaRoute(config))")
        val shaped = reflect.indexOf("val dialogue = PersonaNotebookTalk.dialogue(page, heldBack)")
        assertTrue(route >= 0)
        assertTrue(shaped > route)
        // The page of unread rows is shaped chat by chat, by the one place that shapes talk for the notebook.
        val talk = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaNotebookTalk.kt").readText()
        val call = talk.substringAfter("fun shaped(").substringBefore(".dialogue")
        assertTrue(call.contains("PersonaPrompts.shapeHistory("))
        assertTrue(call.contains("forNotebook = true"))
        // Held back once, on the rows as they were stored, before any of them is dropped.
        // Done a second time by the shaping, a row would be judged by a row it never stood behind.
        // Her own acts are read as lines of hers first, row for row, so each row keeps its place.
        val acts = call.indexOf("val acts = rows.map { asHerOwnAct(it, commands = !heldBack) ?: it }")
        val held = call.indexOf("val held = if (heldBack) PersonaPrompts.withPrivateResultsHeldBack(acts) else acts")
        assertTrue(acts >= 0)
        assertTrue(held > acts)
        assertTrue(held < call.indexOf("held.drop(firstOfHis),"))
        assertTrue(call.contains("holdBackPrivateResults = false,"))
        assertEquals(1, Regex("""withPrivateResultsHeldBack\(""").findAll(call).count())
    }

    // ── With her switched off ────────────────────────────────────────────────────────

    @Test
    fun `the stock chat gets none of her lines, screen replies included, and keeps the app's rows`() {
        val rows = listOf(
            owner("what is this"),
            yume("a chat with bob", badge = PersonaPrompts.SCREEN_BADGE),
            owner("text mom", badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("What should I tell Mom?", badge = PersonaPrompts.QUESTION_BADGE),
            owner("im late", badge = PersonaPrompts.OWNER_ANSWER_BADGE),
            app("Message sent to Mom!")
        )
        val stock = PersonaPrompts.stockHistory(rows, holdBack = false)
        assertEquals(
            listOf("what is this", "text mom", "What should I tell Mom?", "im late", "Message sent to Mom!"),
            stock.map { it.text }
        )
    }
}
