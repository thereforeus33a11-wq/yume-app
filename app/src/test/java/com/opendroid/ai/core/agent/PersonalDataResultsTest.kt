package com.opendroid.ai.core.agent

import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.models.StepStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A step result can be the text of his notifications, messages, clipboard or screen. The
 * re-evaluation prompt lists every completed step, so on a route a host could read those
 * results are replaced before the prompt is built.
 */
class PersonalDataResultsTest {

    private val notifications = "Here are your recent notifications: Riya: the hive inspector comes on friday"

    private fun step(
        id: String,
        order: Int,
        action: String,
        params: Map<String, String> = emptyMap(),
        result: String? = null,
        fallback: String = "",
        status: StepStatus = StepStatus.COMPLETED
    ) = PlanStep(
        stepId = id,
        order = order,
        description = "step $id",
        action = action,
        params = params,
        fallback = fallback,
        status = status,
        result = result
    )

    /** The plan's own spelling is already canonical in these fixtures. */
    private val names: (PlanStep) -> Collection<String> = { listOf(it.action, it.fallback).filter(String::isNotBlank) }

    private val plan = listOf(
        step("s1", 1, "READ_NOTIFICATIONS", result = notifications),
        step("s2", 2, "TOGGLE_DND", mapOf("state" to "on"), result = "Do Not Disturb is on."),
        step("s3", 3, "DISPLAY_INFO", mapOf("message" to "You have: \$s1"), result = "You have: $notifications"),
        step("s4", 4, "SEND_SMS", mapOf("contact" to "Riya", "message" to "\$\$s3.result"), result = "Message sent."),
        step("s5", 5, "SET_ALARM", mapOf("time" to "07:00"), result = "Alarm set for 07:00.")
    )

    @Test
    fun `a step that reads private data holds it, and so does every step that quotes one`() {
        assertEquals(setOf("s1", "s3", "s4"), PersonalDataResults.stepIdsHolding(plan, names))
    }

    @Test
    fun `plan order decides, not the order the steps are handed over in`() {
        assertEquals(setOf("s1", "s3", "s4"), PersonalDataResults.stepIdsHolding(plan.reversed(), names))
    }

    @Test
    fun `a fallback that reads private data counts, because it may have produced the result`() {
        val steps = listOf(step("s1", 1, "OPEN_APP", mapOf("appName" to "Mail"), result = "Inbox: 3 unread", fallback = "READ_EMAILS"))
        assertEquals(setOf("s1"), PersonalDataResults.stepIdsHolding(steps, names))
    }

    @Test
    fun `the weather holds where he is only when the plan named no place`() {
        val steps = listOf(
            step("s1", 1, "GET_WEATHER", result = "The current weather in Fernhill is Rain, +9°C."),
            step("s2", 2, "GET_WEATHER", mapOf("location" to "current location"), result = "The current weather in Fernhill is Rain, +9°C."),
            step("s3", 3, "GET_WEATHER", mapOf("location" to "  "), result = "The current weather in Fernhill is Rain, +9°C."),
            step("s4", 4, "GET_WEATHER", mapOf("location" to "Lisbon"), result = "The current weather in Lisbon is Sunny, +21°C.")
        )

        assertEquals(setOf("s1", "s2", "s3"), PersonalDataResults.stepIdsHolding(steps, names))
        val shown = PersonalDataResults.heldBack(steps, PersonalDataResults.stepIdsHolding(steps, names))
        assertFalse(shown.take(3).any { it.result!!.contains("Fernhill") })
        assertEquals("The current weather in Lisbon is Sunny, +21°C.", shown[3].result)
    }

    @Test
    fun `a plan that reads nothing private holds nothing back`() {
        val steps = listOf(
            step("s1", 1, "TOGGLE_FLASHLIGHT", result = "Flashlight turned on"),
            step("s2", 2, "DISPLAY_INFO", mapOf("message" to "\$s1"), result = "Flashlight turned on")
        )
        assertTrue(PersonalDataResults.stepIdsHolding(steps, names).isEmpty())
        assertEquals(steps, PersonalDataResults.heldBack(steps, emptySet()))
    }

    @Test
    fun `the re-evaluation prompt gets a placeholder, never the text that was read`() {
        val holding = PersonalDataResults.stepIdsHolding(plan, names)
        val shown = PersonalDataResults.heldBack(plan, holding)
        val prompt = Json.encodeToString(shown)

        assertFalse(prompt, prompt.contains("Riya: the hive inspector"))
        assertFalse(prompt, prompt.contains("hive"))
        // What the planner needs to carry on is all still there.
        assertEquals(plan.map { it.stepId }, shown.map { it.stepId })
        assertEquals(plan.map { it.action }, shown.map { it.action })
        assertEquals(plan.map { it.params }, shown.map { it.params })
        assertTrue(shown.all { it.status == StepStatus.COMPLETED })
        assertEquals("Do Not Disturb is on.", shown[1].result)
        assertEquals("Alarm set for 07:00.", shown[4].result)
        assertEquals(PersonalDataResults.placeholder(notifications), shown[0].result)
        assertTrue(prompt, prompt.contains("kept on the phone"))
        // The plan itself keeps the real results: later steps and the chat still use them.
        assertEquals(notifications, plan[0].result)
    }

    @Test
    fun `the placeholder says there was a result and how long, and nothing of what it said`() {
        val placeholder = PersonalDataResults.placeholder(notifications)
        assertTrue(placeholder.contains("${notifications.length} characters"))
        assertTrue(placeholder.contains("kept on the phone"))
        assertFalse(placeholder.contains("Riya"))
        assertFalse(placeholder.contains('\n'))
    }

    private val custom = "Custom OpenAI Compatible"

    /** Private mode is on by default: a plain hosted main model is one his details are held back from. */
    private val hostedMain = LLMConfig(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "some-plain-model"),
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
    )
    private val encryptedMain = hostedMain.copy(selectedModels = mapOf(custom to "e2ee-gemma-4-26b-a4b-uncensored-p"))
    private val ownNetworkMain = LLMConfig(activeProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434")

    private val encode: (List<PlanStep>) -> String = { Json.encodeToString(it) }

    @Test
    fun `the re-evaluation input for a hosted main route has no result that was read`() {
        val completed = plan.take(3)
        val remaining = plan.drop(3).map { it.copy(status = StepStatus.PENDING, result = null) }

        val input = ReEvalInputs.afterStep(hostedMain, "read my notifications and tell Riya", completed, emptyList(), remaining, names, encode)

        assertFalse(input, input.contains("hive inspector"))
        assertFalse(input, input.contains("Riya: "))
        assertTrue(input, input.contains("kept on the phone"))
        // What the model needs to carry on is still there.
        assertTrue(input, input.contains("- Original goal: read my notifications and tell Riya"))
        assertTrue(input, input.contains("Do Not Disturb is on."))
        assertTrue(input, input.contains("- Remaining steps: ${encode(remaining)}"))
        assertTrue(input, input.contains("- Failed steps: []"))
    }

    @Test
    fun `on a private main route the re-evaluation input carries every result as it is`() {
        val completed = plan.take(3)
        for (config in listOf(encryptedMain, ownNetworkMain, hostedMain.copy(privateMode = false))) {
            val input = ReEvalInputs.afterStep(config, "goal", completed, emptyList(), emptyList(), names, encode)
            assertTrue(input, input.contains("- Completed steps: ${encode(completed)}"))
            assertTrue(input, input.contains("hive inspector"))
        }
    }

    @Test
    fun `a quote is held back even when the step it quotes is in another list`() {
        // The step that read is completed; the one that repeats it failed half way.
        val completed = listOf(plan[0])
        val failed = listOf(plan[2].copy(status = StepStatus.FAILED))

        val input = ReEvalInputs.afterStep(hostedMain, "goal", completed, failed, emptyList(), names, encode)

        assertFalse(input, input.contains("hive inspector"))
    }

    @Test
    fun `the re-plan input after an unknown action holds the same results back`() {
        val unknown = step("s6", 6, "TELEPORT", status = StepStatus.FAILED)
        val completed = plan.take(3)

        val hosted = ReEvalInputs.afterUnknownAction(hostedMain, unknown, completed, emptyList(), names, encode) { Json.encodeToString(it) }
        assertFalse(hosted, hosted.contains("hive inspector"))
        assertTrue(hosted, hosted.contains("kept on the phone"))
        assertTrue(hosted, hosted.contains("TELEPORT"))

        val private = ReEvalInputs.afterUnknownAction(encryptedMain, unknown, completed, emptyList(), names, encode) { Json.encodeToString(it) }
        assertTrue(private, private.contains("- Completed steps: ${encode(completed)}"))
    }

    private val savedPick = SavedPickNotice.of("Rajan Kumar", "+9198*******")

    @Test
    fun `the notice of a saved pick is recognised wherever a result or an error carries it`() {
        assertEquals("Using Rajan Kumar (+9198*******). ", savedPick)
        assertTrue(SavedPickNotice.isIn(savedPick + "Call started."))
        assertTrue(SavedPickNotice.isIn("Primary failed: ${savedPick}No signal. Fallback failed: nothing"))
        // The name or the number may have parentheses of their own.
        assertTrue(SavedPickNotice.isIn(SavedPickNotice.of("Riya (work)", "(555)*********") + "Message sent."))
        assertTrue(SavedPickNotice.isIn(savedPick.trimEnd()))
        assertFalse(SavedPickNotice.isIn("Call started."))
        assertFalse(SavedPickNotice.isIn(null))

        assertEquals(SavedPickNotice.WITHHELD + "Call started.", SavedPickNotice.withheld(savedPick + "Call started."))
        assertEquals(
            SavedPickNotice.WITHHELD + "Message sent.",
            SavedPickNotice.withheld(SavedPickNotice.of("Riya (work)", "(555)*********") + "Message sent.")
        )
        assertEquals("Call started.", SavedPickNotice.withheld("Call started."))
        assertFalse(SavedPickNotice.WITHHELD.contains("Rajan"))
    }

    @Test
    fun `a readable host is told a saved pick was used and what the step did, not who it is`() {
        val steps = listOf(
            step("s1", 1, "MAKE_CALL", mapOf("contact" to "dad"), result = savedPick + "Call started."),
            step("s2", 2, "SEND_SMS", mapOf("contact" to "mom", "message" to "on my way"), result = "Message sent."),
            step("s3", 3, "SEND_WHATSAPP", mapOf("contact" to "dad", "message" to "late"), status = StepStatus.FAILED)
                .copy(error = savedPick + "WhatsApp is not installed."),
            // The same words from an action that looks nobody up are just its result.
            step("s4", 4, "OPEN_APP", mapOf("appName" to "Maps"), result = "Using Maps (beta). Opened.")
        )
        assertEquals(setOf("s1", "s3"), PersonalDataResults.stepIdsNamingContact(steps, names))
        assertTrue(PersonalDataResults.stepIdsHolding(steps, names).isEmpty())

        val shown = PersonalDataResults.forPrompt(hostedMain, steps, canonicalNames = names)
        val prompt = encode(shown)
        assertFalse(prompt, prompt.contains("Rajan"))
        assertFalse(prompt, prompt.contains("+9198"))
        assertEquals(SavedPickNotice.WITHHELD + "Call started.", shown[0].result)
        assertEquals("Message sent.", shown[1].result)
        assertEquals(SavedPickNotice.WITHHELD + "WhatsApp is not installed.", shown[2].error)
        assertEquals(steps[3], shown[3])
        // On a private route nothing is taken out.
        assertEquals(steps, PersonalDataResults.forPrompt(encryptedMain, steps, canonicalNames = names))
    }

    @Test
    fun `a step that quotes a result naming a saved contact holds it too`() {
        val steps = listOf(
            step("s1", 1, "MAKE_CALL", mapOf("contact" to "dad"), result = savedPick + "Call started."),
            step("s2", 2, "DISPLAY_INFO", mapOf("message" to "\$s1"), result = savedPick + "Call started.")
        )
        assertEquals(setOf("s2"), PersonalDataResults.stepIdsHolding(steps, names))
        val prompt = encode(PersonalDataResults.forPrompt(hostedMain, steps, canonicalNames = names))
        assertFalse(prompt, prompt.contains("Rajan"))
    }

    @Test
    fun `the summary of a run that worked holds what its completed steps read or named`() {
        assertTrue(PersonalDataResults.summaryHolds(plan, isSuccess = true, canonicalNames = names))
        assertTrue(
            PersonalDataResults.summaryHolds(
                listOf(step("s1", 1, "MAKE_CALL", mapOf("contact" to "dad"), result = savedPick + "Call started.")),
                isSuccess = true,
                canonicalNames = names
            )
        )
        val plain = listOf(
            step("s1", 1, "TOGGLE_FLASHLIGHT", result = "Flashlight turned on"),
            step("s2", 2, "MAKE_CALL", mapOf("contact" to "555 0100"), result = "Call started."),
            // A step that read something and left no result adds nothing to the summary.
            step("s3", 3, "GET_CLIPBOARD", result = " ")
        )
        assertFalse(PersonalDataResults.summaryHolds(plain, isSuccess = true, canonicalNames = names))
    }

    @Test
    fun `the summary of a run that failed is the failed step's error, so only that can hold a name`() {
        val failedCall = step("s2", 2, "MAKE_CALL", mapOf("contact" to "dad"), status = StepStatus.FAILED)
        val steps = listOf(plan[0], failedCall.copy(error = "No signal."))
        // The notifications were read, but a failure summary does not repeat results.
        assertFalse(PersonalDataResults.summaryHolds(steps, isSuccess = false, canonicalNames = names))
        assertTrue(
            PersonalDataResults.summaryHolds(
                listOf(plan[0], failedCall.copy(error = savedPick + "No signal.")),
                isSuccess = false,
                canonicalNames = names
            )
        )
    }

    @Test
    fun `a step without a result is left as it is`() {
        val steps = listOf(
            step("s1", 1, "READ_MESSAGES", result = null, status = StepStatus.FAILED),
            step("s2", 2, "GET_CLIPBOARD", result = "  ")
        )
        assertEquals(steps, PersonalDataResults.heldBack(steps, setOf("s1", "s2")))
    }
}
