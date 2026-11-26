package com.opendroid.ai.core.agent

import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanReplyParsingTest {

    @Test
    fun `a JSON null param is dropped, not turned into the text null`() {
        val plan = parsePlanFromLlmResponse(
            """{"action":"SEND_SMS","params":{"contact":"Mom","message":null}}""",
            userGoal = "text mom"
        )

        val params = plan.steps.single().params
        assertEquals("Mom", params["contact"])
        assertFalse(params.containsKey("message"))
    }

    @Test
    fun `a clarify reply never becomes an action step`() {
        assertThrows(IllegalArgumentException::class.java) {
            parsePlanFromLlmResponse(
                """{"type":"CLARIFY","action":"SEND_WHATSAPP","params":{"contact":"mom","message":"..."},
                   "needsClarification":true,"clarificationQuestion":"What should I say?"}""",
                userGoal = "message mom on whatsapp"
            )
        }
    }

    @Test
    fun `a plain action reply still becomes a single step`() {
        val plan = parsePlanFromLlmResponse(
            """{"type":"PLAN","action":"SEND_SMS","params":{"contact":"Mom","message":"On my way"}}""",
            userGoal = "text mom on my way"
        )

        val step = plan.steps.single()
        assertEquals("SEND_SMS", step.action)
        assertEquals(mapOf("contact" to "Mom", "message" to "On my way"), step.params)
    }

    // ── When the planner does not produce a plan ─────────────────────────────────────

    private fun asked(raw: String): PlannerAskedException =
        assertThrows(PlannerAskedException::class.java) { parsePlanFromLlmResponse(raw, userGoal = "text mom") }

    @Test
    fun `a clarify reply carries the planner's question out with it`() {
        val failure = asked(
            """{"speech":"I need more information.","type":"CLARIFY","needsClarification":true,
               "clarificationQuestion":"What should the message say?"}"""
        )
        assertEquals("What should the message say?", failure.question)
        assertEquals("What should the message say?", plannerNoteFor(failure))
    }

    @Test
    fun `without a question the line it meant to speak is used, and without either a fixed sentence`() {
        val spoken = asked("""{"type":"clarify","speech":" Who is this for? ","clarificationQuestion":null}""")
        assertEquals("Who is this for?", spoken.question)

        for (raw in listOf(
            """{"type":"CLARIFY"}""",
            """{"type":"CLARIFY","clarificationQuestion":"  ","speech":""}""",
            """{"type":"CLARIFY","clarificationQuestion":{"text":"nested"},"speech":["a"]}"""
        )) {
            val silent = asked(raw)
            assertNull(raw, silent.question)
            assertEquals(raw, PLANNER_ASKED_NOTE, plannerNoteFor(silent))
        }
    }

    @Test
    fun `an answer that is no plan is told apart from a question, and its text is never passed on`() {
        val secret = "the locker code is 4512"
        val failure = assertThrows(UnreadablePlanException::class.java) {
            parsePlanFromLlmResponse("Sure! Here is what I would do: $secret", userGoal = "open the locker note")
        }
        assertEquals(PLANNER_UNREADABLE_NOTE, plannerNoteFor(failure))
        assertFalse(plannerNoteFor(failure).contains("4512"))
        // Any other failure while a plan was being made gets a fixed sentence too, never its own message.
        assertEquals(PLANNER_NO_PLAN_NOTE, plannerNoteFor(IllegalStateException(secret)))
        // Every fixed sentence reads as a remark about the planner, and none is an apology:
        // her prompt passes them on as they are.
        for (note in listOf(PLANNER_ASKED_NOTE, PLANNER_UNREADABLE_NOTE, PLANNER_NO_PLAN_NOTE, PLANNER_TALK_ONLY_NOTE)) {
            assertTrue(note, note.startsWith("(") && note.endsWith(")"))
            assertFalse(note, com.opendroid.ai.core.persona.PersonaPrompts.isAssistantProse(note))
            assertTrue(note, com.opendroid.ai.core.persona.PersonaPrompts.plannerNoteLine(note)!!.endsWith(note))
        }
        // Both kinds are still the IllegalArgumentException the stock path has always caught.
        assertTrue(failure is IllegalArgumentException)
        assertTrue(PlannerAskedException(null) is IllegalArgumentException)
    }

    // ── A fallback written as prose ──────────────────────────────────────────────────

    private fun step(id: String, action: String, fallback: String) = PlanStep(
        stepId = id, order = 1, description = "step $id", action = action, params = mapOf("appName" to "Camera"),
        fallback = fallback
    )

    @Test
    fun `a fallback that is prose is blanked, and one that is a registered action stays`() {
        val registered = setOf("OPEN_APP", "SEND_SMS", "TAKE_PHOTO")
        val plan = Plan(
            planId = "p1", goal = "open the camera", estimatedDuration = "instant", estimatedSteps = 3,
            steps = listOf(
                step("s1", "OPEN_APP", "Ask the user to open it manually"),
                step("s2", "OPEN_APP", "TAKE_PHOTO"),
                step("s3", "OPEN_APP", "")
            )
        )

        val cleaned = withoutProseFallbacks(plan) { it in registered }

        assertEquals(listOf("", "TAKE_PHOTO", ""), cleaned.steps.map { it.fallback })
        // Nothing else about the plan or its steps changes.
        assertEquals(plan.copy(steps = emptyList()), cleaned.copy(steps = emptyList()))
        assertEquals(plan.steps.map { it.copy(fallback = "") }, cleaned.steps.map { it.copy(fallback = "") })
        // A plan with nothing to blank comes back equal.
        assertEquals(cleaned, withoutProseFallbacks(cleaned) { it in registered })
    }
}
