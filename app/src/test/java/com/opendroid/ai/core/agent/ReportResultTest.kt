package com.opendroid.ai.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What came of a plan is the phone's own: its exact result is its row in the chat, said in the
 * phone's voice, and told to her stream as the phone's line. Nothing asks her for a line about it
 * (HER_PRINCIPLES, "Nothing obliges her to answer or react"; his answer Q1: the old switch "She tells
 * you what came of it" is gone).
 */
class ReportResultTest {

    @Test
    fun `the loop marks every hand-over, and what came of a plan is the phone's row on either path`() {
        val loop = java.io.File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        // A step handed to him is remembered, so the record says what was left with him.
        val required = loop.substringAfter("} else if (actionResult is ActionResult.UserActionRequired) {")
            .substringBefore("planManager.updateStepStatus(")
        assertTrue(required.contains("handedOverSteps.add(stepKey(currentPlanState.planId, stepToExecute.stepId))"))

        val summary = loop.substringAfter("private suspend fun speakAndSaveSummary(")
            .substringBefore("private suspend fun speakAndSaveMessage(")
        // The exact text is stored and spoken as the phone's, with the mark that keeps his private data off a readable route.
        assertTrue(
            summary.contains("speakAndSaveMessage(\n            summaryText, sessionId, exactBadge,\n            spoken = com.opendroid.ai.core.persona.PersonaSelfPictures.shownWithoutIds(record.spoken)\n        )")
        )
        for (gone in listOf("wordsResultHerself", "reportResult(", "personaSpeaksResults", "resultLine(", "handOffPlanIds")) {
            assertFalse(gone, loop.contains(gone))
        }
    }

    @Test
    fun `a summary is the app's record and is never spoken as hers, and no line of the phone's is`() {
        val loop = java.io.File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        val summary = loop.substringAfter("private suspend fun speakAndSaveSummary(")
            .substringBefore("private suspend fun speakAndSaveMessage(")
        // The summary is the record built from the steps. None of her fixed lines stands
        // in for it any more, so the exact text never goes through her voice.
        assertTrue(summary.contains("val summaryText = record.text"))
        assertFalse(summary.contains("phrasebook"))
        assertFalse(summary.contains("hers = "))

        // The message helper is the phone's: it never speaks through her voice.
        val message = loop.substringAfter("private suspend fun speakAndSaveMessage(")
            .substringBefore("/** Stores [text] in the chat as the app's own row")
        assertFalse(message.contains("hers: Boolean"))
        assertTrue(message.contains("speakLine(spoken, hers = false)"))
        // What is said aloud is the row, or less of it: lines he was already told.
        assertTrue(message.contains("spoken: String = summaryText"))
        assertFalse(message.contains("onSpeakCallback"))
        // The one other caller: a plan he declined. With her on nothing is said in her place; without her, the stock line.
        val declined = loop.substringAfter("private suspend fun cancelDeclinedPlan(").substringBefore("private suspend fun parkedForApproval(")
        assertTrue(declined.contains("fixedLines.planDropped(personaOn) { \"Okay, I won't go ahead with that.\" }"))
        assertFalse(declined.contains("hers = personaOn"))
    }

    @Test
    fun `a fallback's result goes through the same handling as the step's own, hand-overs included`() {
        val loop = java.io.File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        val fallback = loop.indexOf("actionResult = try {\n                    actionSequenceExecutor.dispatch(stepToExecute.fallback")
        val chain = loop.indexOf("} else if (actionResult is ActionResult.PendingUserAction) {")
        assertTrue(fallback in 0 until chain)
        // The fallback runs once, there, and nowhere else.
        assertEquals(1, Regex("""dispatch\(stepToExecute\.fallback""").findAll(loop).count())
        // A fallback that comes back unknown is a failure of the step, not a reason to replan its primary.
        assertTrue(loop.contains("} else if (actionResult is ActionResult.UnknownAction && primaryError == null) {"))
        // A hand-over told when it happened is remembered, so the summary does not say it again.
        val pending = loop.substringAfter("} else if (actionResult is ActionResult.PendingUserAction) {")
            .substringBefore("planManager.updateStepStatus(")
        assertTrue(pending.contains("handOffsTold.add(stepKey(currentPlanState.planId, stepToExecute.stepId))"))
        assertTrue(loop.contains("toldAlready = { step -> handOffsTold.contains(stepKey(plan.planId, step.stepId)) }"))
    }
}
