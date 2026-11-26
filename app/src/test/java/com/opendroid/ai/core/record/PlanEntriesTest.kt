package com.opendroid.ai.core.record

import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the record keeps of a plan: who, why, how, and each step with its words and its end, and nothing it must not hold. */
class PlanEntriesTest {

    private fun step(
        id: String,
        action: String,
        params: Map<String, String> = emptyMap(),
        status: StepStatus = StepStatus.COMPLETED,
        result: String? = null,
        error: String? = null
    ) = PlanStep(
        stepId = id,
        order = id.removePrefix("s").toInt(),
        description = "the planner's own words about $action",
        action = action,
        params = params,
        status = status,
        result = result,
        error = error
    )

    private fun plan(vararg steps: PlanStep) = Plan(
        planId = "app-1",
        goal = "the planner's goal",
        estimatedDuration = "1m",
        estimatedSteps = steps.size,
        steps = steps.toList(),
        createdAt = 1_000L
    )

    private val his = PlanStarts.Start(Starter.HIM_CHAT, "text nene i'm running late", LetThrough.HIS_YES)

    private fun stored(entry: PhoneLogEntry?) = Json.encodeToString(entry!!)

    @Test
    fun `a plan of his keeps who, why, how, the recipient, the words and how each step ended`() {
        val entry = PlanEntries.of(
            plan(step("s1", "SEND_SMS", mapOf("contact" to "Nene", "message" to "running late, sorry"))),
            his,
            PlanEntries.Ending.Finished(isSuccess = true)
        )!!
        assertEquals("app-1", entry.id)
        assertEquals(1_000L, entry.at)
        assertEquals(Starter.HIM_CHAT, entry.who)
        assertEquals("text nene i'm running late", entry.why)
        assertEquals(LetThrough.HIS_YES, entry.letThrough)
        assertEquals(Outcome.DONE, entry.outcome)
        val sent = entry.steps.single()
        assertEquals("Send SMS to Nene", sent.line)
        assertEquals("Send SMS", sent.kind)
        assertEquals("Messages", sent.app)
        assertEquals(listOf(SentWords("message", "running late, sorry")), sent.words)
        assertEquals(StepEnd.DONE, sent.end)
        // The planner's words about its own plan are no part of the record.
        assertFalse(stored(entry).contains("planner"))
    }

    @Test
    fun `a secret a step was given is never kept, and neither is a message that held one`() {
        val entry = PlanEntries.of(
            plan(
                step("s1", "SAVE_SENSITIVE_INFO", mapOf("key" to "locker", "secret" to "4589")),
                step("s2", "SEND_SMS", mapOf("contact" to "Nene", "message" to "the code is 4589"), status = StepStatus.PENDING)
            ),
            his.copy(why = "save locker 4589 and text nene the code"),
            PlanEntries.Ending.Stopped()
        )!!
        val text = stored(entry)
        assertFalse(text, text.contains("4589"))
        assertNull(entry.why)
        // The secure store's step is there, with no words.
        assertEquals(emptyList<SentWords>(), entry.steps.first().words)
    }

    @Test
    fun `what a step read is never kept, only that it ran, and a quote of it is named as such`() {
        val entry = PlanEntries.of(
            plan(
                step("s1", "READ_NOTIFICATIONS", result = "Mom: the surprise party is at 8"),
                step("s2", "SEND_SMS", mapOf("contact" to "Aoi", "message" to "Mom wrote: \$s1"), result = "SMS sent to Aoi")
            ),
            his,
            PlanEntries.Ending.Finished(isSuccess = true)
        )!!
        val text = stored(entry)
        assertFalse(text, text.contains("surprise"))
        assertFalse(text, text.contains("SMS sent to Aoi"))
        assertEquals(StepEnd.DONE, entry.steps[0].end)
        assertEquals("Mom wrote: [the answer to step 1]", entry.steps[1].words.single().text)
    }

    @Test
    fun `a failed reading step keeps no reason, since its error can quote what it read`() {
        val entry = PlanEntries.of(
            plan(step("s1", "READ_EMAILS", status = StepStatus.FAILED, error = "Could not parse: Dear Ren, your test results")),
            his,
            PlanEntries.Ending.Finished(isSuccess = false)
        )!!
        assertEquals(StepEnd.FAILED, entry.steps.single().end)
        assertNull(entry.steps.single().reason)
        assertEquals(Outcome.FAILED, entry.outcome)
    }

    @Test
    fun `a draft left for his tap is left open, never done or sent`() {
        val email = step(
            "s1", "SEND_EMAIL",
            mapOf("to" to "staff@tumblr.com", "subject" to "About my account", "body" to "Hi, ... Best, Ren"),
            status = StepStatus.FAILED,
            error = "Email draft opened. Review it and tap Send; sending was not verified."
        )
        val entry = PlanEntries.of(
            plan(email),
            PlanStarts.Start(Starter.HER_REPLY, "email tumblr about my account", LetThrough.HER_REIN),
            PlanEntries.Ending.Finished(isSuccess = false),
            handedOver = { it.stepId == "s1" }
        )!!
        val left = entry.steps.single()
        assertEquals(StepEnd.LEFT_OPEN, left.end)
        assertEquals("Email draft opened. Review it and tap Send; sending was not verified.", left.reason)
        assertEquals(Outcome.LEFT_OPEN, entry.outcome)
        // The whole email, as it was written: she can read what went out in his name.
        assertEquals(listOf("subject", "body"), left.words.map { it.param })
        assertEquals("Hi, ... Best, Ren", left.words.last().text)
        assertEquals("the email app", left.app)

        // A dialer open and waiting for his tap is left open as well.
        val call = PlanEntries.of(
            plan(step("s1", "MAKE_CALL", mapOf("contact" to "Mom"), result = "The dialer is open for Mom. Tap call to start it.")),
            his,
            PlanEntries.Ending.Finished(isSuccess = true),
            toldAlready = { true }
        )!!
        assertEquals(StepEnd.LEFT_OPEN, call.steps.single().end)
        assertEquals(Outcome.LEFT_OPEN, call.outcome)
    }

    @Test
    fun `a post saved as a draft for his tap is left open, never told as posted`() {
        val post = step(
            "s1", "SOCIAL_CREATE_POST", mapOf("platform" to "X", "content" to "first snow in Sapporo today"),
            result = "Drafted Post for X\n\"first snow in Sapporo today\"\nDraft saved with ID `d1`. Say \"approve\" or view in Social Center to publish."
        )
        val entry = PlanEntries.of(
            plan(post),
            PlanStarts.Start(Starter.HER_REPLY, "post on X: first snow in Sapporo today", LetThrough.HER_REIN),
            PlanEntries.Ending.Finished(isSuccess = true)
        )!!
        val left = entry.steps.single()
        assertEquals(StepEnd.LEFT_OPEN, left.end)
        assertEquals("saved as a draft for him to publish", left.reason)
        // The words are the post's own, kept as what waits for his tap.
        assertEquals(listOf(SentWords("content", "first snow in Sapporo today")), left.words)
        assertEquals(Outcome.LEFT_OPEN, entry.outcome)

        // The stock writers' drafts, which run only with her off, wait for him the same way.
        for ((action, reason) in listOf(
            "SOCIAL_CREATE_CAMPAIGN" to "its posts were saved as drafts for him to publish",
            "SOCIAL_DRAFT_REPLIES" to "any replies it drafted wait for him to send"
        )) {
            val drafted = PlanEntries.of(plan(step("s1", action)), his, PlanEntries.Ending.Finished(isSuccess = true))!!.steps.single()
            assertEquals(action, StepEnd.LEFT_OPEN, drafted.end)
            assertEquals(action, reason, drafted.reason)
        }
        // One that failed saved nothing, and is told as failed.
        val failed = PlanEntries.of(
            plan(post.copy(status = StepStatus.FAILED, result = null, error = "The post needs its words.")),
            his,
            PlanEntries.Ending.Finished(isSuccess = false)
        )!!.steps.single()
        assertEquals(StepEnd.FAILED, failed.end)
    }

    @Test
    fun `his no to the card is recorded as not run, and so is his no to a step while it ran`() {
        val refused = PlanEntries.of(
            plan(step("s1", "SEND_WHATSAPP", mapOf("contact" to "Nene", "message" to "hey"), status = StepStatus.PENDING)),
            PlanStarts.Start(Starter.HER_REPLY, "text nene hey"),
            PlanEntries.Ending.NotRun(refused = true)
        )!!
        assertEquals(LetThrough.HIS_NO, refused.letThrough)
        assertEquals(Outcome.NOT_RUN, refused.outcome)
        assertEquals(StepEnd.NOT_RUN, refused.steps.single().end)
        assertEquals("hey", refused.steps.single().words.single().text)

        // A plan dropped because a new message came was not refused by him.
        val dropped = PlanEntries.of(
            plan(step("s1", "TOGGLE_WIFI", status = StepStatus.PENDING)),
            his.copy(how = null),
            PlanEntries.Ending.NotRun(refused = false)
        )!!
        assertNull(dropped.letThrough)

        val declined = PlanEntries.of(
            plan(
                step("s1", "TOGGLE_WIFI"),
                step("s2", "CONFIRM_ACTION", status = StepStatus.FAILED, error = "You said no."),
                step("s3", "SEND_SMS", mapOf("contact" to "Nene", "message" to "on my way"), status = StepStatus.PENDING)
            ),
            his,
            PlanEntries.Ending.Declined("s3")
        )!!
        assertEquals(LetThrough.HIS_NO, declined.letThrough)
        // The question itself is not a step of the record; what ran and what he stopped are.
        assertEquals(listOf(StepEnd.DONE, StepEnd.NOT_RUN), declined.steps.map { it.end })
        assertEquals("he said no", declined.steps.last().reason)
        assertEquals(Outcome.STOPPED, declined.outcome)
    }

    @Test
    fun `a stopped plan says what was under way, unless it was only waiting for his answer`() {
        val steps = arrayOf(
            step("s1", "TOGGLE_WIFI"),
            step("s2", "SEND_SMS", mapOf("contact" to "Nene", "message" to "hi"), status = StepStatus.RUNNING),
            step("s3", "SET_ALARM", mapOf("time" to "7:00"), status = StepStatus.PENDING)
        )
        val stopped = PlanEntries.of(plan(*steps), his, PlanEntries.Ending.Stopped())!!
        assertEquals(listOf(StepEnd.DONE, StepEnd.INTERRUPTED, StepEnd.NOT_RUN), stopped.steps.map { it.end })
        assertEquals(Outcome.STOPPED, stopped.outcome)
        val waiting = PlanEntries.of(plan(*steps), his, PlanEntries.Ending.Stopped(waitingForAnswer = true))!!
        assertEquals(listOf(StepEnd.DONE, StepEnd.NOT_RUN, StepEnd.NOT_RUN), waiting.steps.map { it.end })
    }

    @Test
    fun `a step that failed says why in plain words, and one that needed it did not run`() {
        val entry = PlanEntries.of(
            plan(
                step("s1", "SEND_SMS", mapOf("contact" to "Nene", "message" to "hi"), status = StepStatus.FAILED,
                    error = "java.lang.SecurityException: Permission Denial: SEND_SMS"),
                step("s2", "SET_ALARM", status = StepStatus.FAILED, error = "Skipped: depends on failed step s1")
            ),
            his,
            PlanEntries.Ending.Finished(isSuccess = false)
        )!!
        assertEquals("A permission is missing.", entry.steps[0].reason)
        assertEquals(StepEnd.NOT_RUN, entry.steps[1].end)
        assertEquals(Outcome.FAILED, entry.outcome)
        val partly = PlanEntries.of(
            plan(step("s1", "TOGGLE_WIFI"), step("s2", "SET_ALARM", status = StepStatus.FAILED, error = "No clock app.")),
            his,
            PlanEntries.Ending.Finished(isSuccess = false)
        )!!
        assertEquals(Outcome.PARTLY, partly.outcome)
    }

    @Test
    fun `a plan that only talked has no entry, and its talk is never a step`() {
        assertNull(
            PlanEntries.of(
                plan(step("s1", "CHAT", mapOf("message" to "Sure, here you go"), result = "Sure, here you go")),
                his,
                PlanEntries.Ending.Finished(isSuccess = true)
            )
        )
        val entry = PlanEntries.of(
            plan(step("s1", "TOGGLE_FLASHLIGHT"), step("s2", "CHAT", mapOf("message" to "Done!"), result = "Done!")),
            his,
            PlanEntries.Ending.Finished(isSuccess = true)
        )!!
        assertEquals(1, entry.steps.size)
        assertFalse(stored(entry).contains("Done!"))
    }

    @Test
    fun `a plan with nothing noted is named by who it falls back to`() {
        val entry = PlanEntries.of(
            plan(step("s1", "TOGGLE_WIFI")),
            null,
            PlanEntries.Ending.Finished(isSuccess = true),
            fallbackWho = Starter.HER_OWN_TIME
        )!!
        assertEquals(Starter.HER_OWN_TIME, entry.who)
        assertNull(entry.why)
        assertNull(entry.letThrough)
    }

    @Test
    fun `the words of a step are kept in full up to their cap`() {
        val long = "word ".repeat(400).trim()
        val entry = PlanEntries.of(
            plan(step("s1", "SEND_EMAIL", mapOf("to" to "a@b.c", "subject" to "s", "body" to long), status = StepStatus.FAILED,
                error = "Email draft opened. Review it and tap Send; sending was not verified.")),
            his,
            PlanEntries.Ending.Finished(isSuccess = false),
            handedOver = { true }
        )!!
        val body = entry.steps.single().words.single { it.param == "body" }.text
        assertEquals(PhoneLogEntry.MAX_WORDS_CHARS, body.length)
        assertTrue(body.endsWith(PhoneLogEntry.CUT_MARK))
    }

    @Test
    fun `a macro's run keeps every step inside it under the macro's name`() {
        val entry = RunEntries.sequence(
            SequenceRun.macro("good morning"),
            listOf(
                step("s1", "TOGGLE_WIFI"),
                step("s2", "SEND_WHATSAPP", mapOf("contact" to "Nene", "message" to "morning"), status = StepStatus.FAILED,
                    error = "I've opened the chat with Nene on WhatsApp with your message ready. Review it and tap Send; sending was not verified."),
                step("s3", "SET_ALARM", status = StepStatus.PENDING)
            ),
            PlanEntries.Ending.Finished(isSuccess = false),
            handedOverStepId = "s2",
            atMillis = 5_000L
        )!!
        assertEquals(Starter.MACRO, entry.who)
        assertEquals("good morning", entry.why)
        assertNull(entry.letThrough)
        assertEquals(5_000L, entry.at)
        assertEquals(listOf(StepEnd.DONE, StepEnd.LEFT_OPEN, StepEnd.NOT_RUN), entry.steps.map { it.end })
        assertEquals("morning", entry.steps[1].words.single().text)
        assertEquals(Outcome.PARTLY, entry.outcome)
    }

    @Test
    fun `a send from a social screen is his tap, with the words and where they went`() {
        val posted = RunEntries.social(RunEntries.SocialSend.POST, "X", "@ren", "new song out friday", "USER", error = null, atMillis = 7L)
        assertEquals(Starter.HIM_SCREEN, posted.who)
        assertEquals(LetThrough.HIS_TAP, posted.letThrough)
        assertEquals("Publish post as @ren on X", posted.steps.single().line)
        assertEquals("new song out friday", posted.steps.single().words.single().text)
        assertEquals(Outcome.DONE, posted.outcome)

        val failed = RunEntries.social(RunEntries.SocialSend.COMMENT_REPLY, "YouTube", "Aoi", "thanks!", "OPENDROID_AI",
            error = "Network is unreachable", atMillis = 8L)
        assertEquals(Starter.APP, failed.who)
        assertNull(failed.letThrough)
        assertEquals(StepEnd.FAILED, failed.steps.single().end)
        assertEquals("There was no connection.", failed.steps.single().reason)
    }

    @Test
    fun `a step whose fallback ran is told as the fallback, with the action that failed first`() {
        val entry = PlanEntries.of(
            plan(step("s1", "SEND_WHATSAPP", mapOf("contact" to "Mom", "message" to "running late")).copy(fallback = "SEND_SMS")),
            his,
            PlanEntries.Ending.Finished(isSuccess = true),
            ranAs = { if (it.stepId == "s1") PlanEntries.AsRun(action = "SEND_SMS") else null }
        )!!
        val sent = entry.steps.single()
        assertEquals("Send SMS to Mom", sent.line)
        assertEquals("Send SMS", sent.kind)
        assertEquals("Messages", sent.app)
        assertEquals("Send whatsapp", sent.insteadOf)
        assertEquals("running late", sent.words.single().text)
        assertEquals(StepEnd.DONE, sent.end)

        // A step that ran as written names nothing in its place.
        val plain = PlanEntries.of(plan(step("s1", "SEND_SMS", mapOf("contact" to "Mom", "message" to "hi"))), his,
            PlanEntries.Ending.Finished(isSuccess = true))!!
        assertNull(plain.steps.single().insteadOf)
    }

    @Test
    fun `a fallback does not bring back a secret of the action it stands in for`() {
        // On a sensitive action every parameter it does not declare is a secret; on a plain one it is not.
        val entry = PlanEntries.of(
            plan(step("s1", "SAVE_SENSITIVE_INFO", mapOf("key" to "locker", "message" to "combination 4589")).copy(fallback = "SEND_SMS")),
            his,
            PlanEntries.Ending.Finished(isSuccess = true),
            ranAs = { PlanEntries.AsRun(action = "SEND_SMS") }
        )!!
        assertEquals("Send SMS", entry.steps.single().kind)
        assertFalse(stored(entry).contains("4589"))
    }

    @Test
    fun `the words he gave when a step asked for them are the words it sent`() {
        val entry = PlanEntries.of(
            plan(step("s1", "SEND_SMS", mapOf("contact" to "Mom"))),
            his,
            PlanEntries.Ending.Finished(isSuccess = true),
            ranAs = { PlanEntries.AsRun(given = mapOf("message" to "on my way")) }
        )!!
        assertEquals(listOf(SentWords("message", "on my way")), entry.steps.single().words)
    }

    @Test
    fun `what he gave is noted without a secret`() {
        assertEquals(
            mapOf("label" to "gym locker"),
            PlanStarts.kept("SAVE_SENSITIVE_INFO", mapOf("label" to "gym locker", "secret" to "4589"))
        )
        // On a sensitive action a parameter it does not declare is a secret too.
        assertEquals(emptyMap<String, String>(), PlanStarts.kept("SAVE_SENSITIVE_INFO", mapOf("pin" to "4589")))
        // And a parameter that is a secret on any action is never kept, whatever the step is.
        assertEquals(mapOf("message" to "on my way"), PlanStarts.kept("SEND_SMS", mapOf("message" to "on my way", "secret" to "4589", "contact" to " ")))
    }

    @Test
    fun `how often a plan went on the record is counted`() {
        val notes = PlanStarts()
        assertEquals(0, notes.timesRecorded("p"))
        notes.recorded("p")
        notes.recorded("p")
        assertEquals(2, notes.timesRecorded("p"))
    }

    @Test
    fun `the notes of how a plan ran, a fallback, what he gave, and a fresh start`() {
        val notes = PlanStarts()
        notes.valuesGiven("p", "s1", "SEND_WHATSAPP", mapOf("message" to "late"))
        notes.valuesGiven("p", "s1", "SEND_WHATSAPP", mapOf("message" to "late", "contact" to "Mom Sato"))
        assertEquals(PlanEntries.AsRun(given = mapOf("message" to "late", "contact" to "Mom Sato")), notes.asRun("p", "s1"))
        // The fallback runs with the step's own parameters: what was given to the first try does not carry over.
        notes.fallbackRan("p", "s1", "SEND_SMS")
        assertEquals(PlanEntries.AsRun(action = "SEND_SMS"), notes.asRun("p", "s1"))
        notes.stepStarted("p", "s1")
        assertNull(notes.asRun("p", "s1"))

        // Only the newest plans are kept.
        val few = PlanStarts(max = 2)
        listOf("a", "b", "c").forEach { few.fallbackRan(it, "s1", "SEND_SMS") }
        assertNull(few.asRun("a", "s1"))
        assertEquals("SEND_SMS", few.asRun("c", "s1")?.action)
    }

    @Test
    fun `what the phone put on the clipboard is kept, and what it read off the clipboard is not`() {
        val entry = PlanEntries.of(
            plan(
                step("s1", "GET_CLIPBOARD", result = "Clipboard contains: \"the door code is 7731\""),
                step("s2", "COPY_TO_CLIPBOARD", mapOf("text" to "meet at 8, Shibuya exit")),
                step("s3", "COPY_TO_CLIPBOARD", mapOf("text" to "\$s1"))
            ),
            his,
            PlanEntries.Ending.Finished(isSuccess = true)
        )!!
        assertEquals(emptyList<SentWords>(), entry.steps[0].words)
        assertEquals(listOf(SentWords("text", "meet at 8, Shibuya exit")), entry.steps[1].words)
        assertEquals(listOf(SentWords("text", "[the answer to step 1]")), entry.steps[2].words)
        assertFalse(stored(entry).contains("7731"))
    }

    @Test
    fun `an entry is dated by when it ended as well as when it began`() {
        val entry = PlanEntries.of(
            plan(step("s1", "TOGGLE_WIFI")),
            his,
            PlanEntries.Ending.Finished(isSuccess = true),
            endedAtMillis = 9_000L
        )!!
        assertEquals(1_000L, entry.at)
        assertEquals(9_000L, entry.endedAt)
        assertEquals(9_000L, entry.lastAt)
        // Without an end, it goes by when it began.
        assertEquals(1_000L, PlanEntries.of(plan(step("s1", "TOGGLE_WIFI")), his, PlanEntries.Ending.Finished(isSuccess = true))!!.lastAt)
    }

    @Test
    fun `a run whose end is not known, with nothing failed, is told as that`() {
        val unknown = PhoneLogStep("Auto-reply", "Auto-reply", end = StepEnd.UNKNOWN)
        assertEquals(Outcome.UNKNOWN, PlanEntries.outcomeOf(listOf(unknown), PlanEntries.Ending.Finished(isSuccess = true)))
        val done = PhoneLogStep("Toggle wifi", "Toggle wifi", end = StepEnd.DONE)
        assertEquals(Outcome.UNKNOWN, PlanEntries.outcomeOf(listOf(done, unknown), PlanEntries.Ending.Finished(isSuccess = true)))
    }
}
