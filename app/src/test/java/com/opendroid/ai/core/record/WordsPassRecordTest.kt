package com.opendroid.ai.core.record

import com.opendroid.ai.core.agent.PlanWordsPass
import com.opendroid.ai.core.persona.HerWords
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The record holds a plan as the words pass left it. The words a step sent are the final
 * ones, hers where she wrote them, never the planning tool's draft; a step the pass left
 * out is gone from the plan and so is not on the record, as a step the plan never had is
 * not; and a plan the pass left with nothing to run has no entry, as a plan that only
 * talked has none.
 */
class WordsPassRecordTest {

    private fun step(id: String, order: Int, action: String, params: Map<String, String>) = PlanStep(
        stepId = id, order = order, description = "the planner's description", action = action, params = params, fallback = ""
    )

    private val draft =
        "Hello Tumblr Support,\n\nI am writing because my blog was flagged by mistake.\n\nBest regards,\nRen"

    private val steps = listOf(
        step("s1", 1, "SEND_EMAIL", mapOf("to" to "support@tumblr.com", "subject" to "Request to review my flagged blog", "body" to draft)),
        step("s2", 2, "SEND_SMS", mapOf("contact" to "56767", "message" to "STOP")),
        step("s3", 3, "SEND_SMS", mapOf("contact" to "Mom", "message" to "emailed tumblr"))
    )

    private val his = PlanWordsPass.Origin(
        HerWords.From.HIM,
        "email tumblr support about my blog being flagged, text 56767 STOP, and text mom emailed tumblr"
    )

    private val hers = mapOf("subject" to "my blog got flagged", "body" to "hey, my blog got flagged for nothing. look at it again pls")

    private fun ran(steps: List<PlanStep>) = Plan(
        planId = "p1",
        goal = "the planner's goal",
        estimatedDuration = "",
        estimatedSteps = steps.size,
        steps = steps.map { it.copy(status = StepStatus.COMPLETED) }
    )

    @Test
    fun `the record holds the words the pass left in the plan, hers where she wrote them, and not the steps it left out`() = runBlocking {
        val pass = PlanWordsPass.run(steps, his, write = { ask -> HerWords.Answer.Written(ask.fields.associateWith { hers.getValue(it) }) })

        val entry = PlanEntries.of(ran(pass.steps), PlanStarts.Start(who = Starter.HIM_CHAT), PlanEntries.Ending.Finished(isSuccess = true))!!

        // The text to a short code was left out: it is not on the record, and nothing says it ran.
        assertEquals(listOf("Send email to support@tumblr.com", "Send SMS to Mom"), entry.steps.map { it.line })
        // Her words for the email, his own for his mother.
        val email = entry.steps[0].words.filter { it.param in setOf("subject", "body") }
        assertEquals(listOf(SentWords("subject", hers.getValue("subject")), SentWords("body", hers.getValue("body"))), email)
        assertEquals(listOf(SentWords("message", "emailed tumblr")), entry.steps[1].words)
        assertEquals(Outcome.DONE, entry.outcome)
        // Nothing of the planning tool's draft, or of the step that went, is kept.
        val kept = Json.encodeToString(entry)
        for (gone in listOf("Best regards", "Hello Tumblr", "Request to review", "56767", "STOP")) {
            assertFalse(gone, kept.contains(gone))
        }
    }

    @Test
    fun `a plan the pass left with nothing to run has no entry`() = runBlocking {
        val pass = PlanWordsPass.run(steps.take(2), his, write = { HerWords.Answer.Refused })
        assertEquals(emptyList<PlanStep>(), pass.steps)
        assertNull(PlanEntries.of(ran(pass.steps), PlanStarts.Start(who = Starter.HIM_CHAT), PlanEntries.Ending.NotRun(refused = false)))
    }
}
