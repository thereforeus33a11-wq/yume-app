package com.opendroid.ai.core.agent

import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A RUN_MACRO step is known by the words its macro sends before he is asked: while she is
 * on, a plan that runs a macro whose steps send words is put to him on the card, whatever
 * his setting or her rein would let run (plan rule 7).
 */
class MacroWordsTest {

    private fun step(id: String, order: Int, action: String, params: Map<String, String> = emptyMap()) =
        PlanStep(stepId = id, order = order, description = "the planner's own words", action = action, params = params)

    private fun run(name: String, id: String = "s1") = step(id, 1, "RUN_MACRO", mapOf("macroName" to name))

    // The owner's case: a macro saved before the update, with a tool's words signed with his name.
    private val checkin = listOf(
        step("m1", 1, "SEND_WHATSAPP", mapOf("contact" to "Mom", "message" to "Hey Mom! Just checking in, all good here. Love, Dave"))
    )
    private val lights = listOf(step("m1", 1, "TOGGLE_FLASHLIGHT", mapOf("state" to "on")), step("m2", 2, "SET_ALARM", mapOf("time" to "07:00")))

    @Test
    fun `a macro whose steps send words needs his yes, and one that only acts on the phone does not`() {
        val saved = MacroWords.Saved(mapOf("checkin" to checkin, "lights" to lights))
        assertTrue(MacroWords.needsHisYes(listOf(run("checkin")), saved))
        assertFalse(MacroWords.needsHisYes(listOf(run("lights")), saved))
        // A plan of other steps, or a macro that will not run (missing, or switched off while she is on), sends none.
        assertFalse(MacroWords.needsHisYes(listOf(step("s1", 1, "SEND_SMS", mapOf("contact" to "Mom", "message" to "hi"))), saved))
        assertFalse(MacroWords.needsHisYes(listOf(run("nothing of that name")), saved))
        // Every kind of words counts: a post, typed text, an invitation, a compose link.
        for (sends in listOf(
            step("m1", 1, "SOCIAL_CREATE_POST", mapOf("content" to "first snow")),
            step("m1", 1, "TYPE_TEXT", mapOf("content" to "on my way")),
            step("m1", 1, "CREATE_CALENDAR_EVENT", mapOf("title" to "dinner", "attendees" to "aoi@example.com")),
            step("m1", 1, "OPEN_URL", mapOf("url" to "https://wa.me/15551234567?text=hello"))
        )) {
            assertTrue(sends.action, MacroWords.needsHisYes(listOf(run("x")), MacroWords.Saved(mapOf("x" to listOf(sends)))))
        }
    }

    @Test
    fun `a step to a sender that only sends is gone before the macro is judged`() {
        val codes = MacroWords.Saved(mapOf("codes" to listOf(step("m1", 1, "SEND_SMS", mapOf("contact" to "56767", "message" to "STOP")))))
        assertFalse(MacroWords.needsHisYes(listOf(run("codes")), codes))
        // A text to an emergency line is a person's, and is put to him.
        val sos = MacroWords.Saved(mapOf("sos" to listOf(step("m1", 1, "SEND_SMS", mapOf("contact" to "911", "message" to "help")))))
        assertTrue(MacroWords.needsHisYes(listOf(run("sos")), sos))
    }

    @Test
    fun `a macro run from a macro counts, and one that could not be read is taken to send words`() {
        val nested = MacroWords.Saved(mapOf("evening" to listOf(run("checkin", "m1")), "checkin" to checkin))
        assertTrue(MacroWords.needsHisYes(listOf(run("evening")), nested))
        assertEquals(setOf("evening"), MacroWords.namesRun(listOf(run("evening"))))
        assertEquals(setOf("checkin"), MacroWords.namesRun(nested.steps.getValue("evening")))
        assertTrue(MacroWords.needsHisYes(listOf(run("checkin")), MacroWords.Saved(unread = setOf("checkin"))))
        // Past the depth that is read, nothing is known of what it sends.
        val deep = MacroWords.Saved(
            mapOf("a" to listOf(run("b", "m1")), "b" to listOf(run("c", "m1")), "c" to listOf(run("d", "m1")), "d" to lights)
        )
        assertTrue(MacroWords.needsHisYes(listOf(run("a")), deep))
    }

    @Test
    fun `a macro the plan makes before it runs it is judged by the steps it makes`() {
        val made = step(
            "s1", 1, "CREATE_MACRO",
            mapOf("name" to "checkin", "steps" to """[{"action":"SEND_SMS","params":{"contact":"Mom","message":"home soon"}}]""")
        )
        val plan = listOf(made, run("checkin", "s2").copy(order = 2))
        // Saved under that name before, it only switched a light on.
        assertTrue(MacroWords.needsHisYes(plan, MacroWords.Saved(mapOf("checkin" to lights))))
        assertEquals(setOf("checkin"), MacroWords.namesRun(plan))
    }

    @Test
    fun `only the pending steps asked about count`() {
        val saved = MacroWords.Saved(mapOf("checkin" to checkin))
        val done = run("checkin").copy(status = StepStatus.COMPLETED)
        assertFalse(MacroWords.needsHisYes(listOf(done), saved))
        val plan = listOf(run("checkin", "s1"), step("s2", 2, "TOGGLE_WIFI"))
        assertFalse(MacroWords.needsHisYes(plan, saved, only = setOf("s2")))
        assertTrue(MacroWords.needsHisYes(plan, saved, only = setOf("s1")))
    }

    @Test
    fun `the macro a step runs is read by the name the dispatcher runs it under`() {
        assertEquals("checkin", MacroWords.macroName(run(" checkin ")))
        assertNull(MacroWords.macroName(step("s1", 1, "RUN_MACRO")))
        assertNull(MacroWords.macroName(step("s1", 1, "CREATE_MACRO", mapOf("macroName" to "x"))))
    }
}
