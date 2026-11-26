package com.opendroid.ai.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A plan that runs a saved macro is approved on what the card showed of it (WHOLE_APP_PLAN
 * section 5): a macro edited between the card and his yes does not run under that yes, and
 * a plan whose macros send words is approved by a tap on the card, never by a yes aloud.
 */
class MacroApprovalsTest {

    @Test
    fun `only the running plan he approved on a card is checked, and only for the macros the card read`() {
        val approvals = MacroApprovals()
        val a = MacroApprovals.of("[1]")
        approvals.shown("p", mapOf("m" to a))

        // Nothing runs: nothing is refused.
        assertFalse(approvals.changed("m", MacroApprovals.of("[2]")))
        approvals.running("p")
        assertTrue(approvals.changed("m", MacroApprovals.of("[2]")))
        assertTrue(approvals.changed("m", MacroApprovals.NOT_RUN))
        assertFalse(approvals.changed("m", a))
        assertFalse(approvals.changed(" m ", a))
        // A macro the card did not read is not checked.
        assertFalse(approvals.changed("other", MacroApprovals.of("[2]")))
        // Another plan stopping leaves this one running.
        approvals.stopped("q")
        assertTrue(approvals.changed("m", MacroApprovals.of("[2]")))
        approvals.stopped("p")
        assertFalse(approvals.changed("m", MacroApprovals.of("[2]")))
    }

    @Test
    fun `a macro the plan makes itself is what the card showed`() {
        val approvals = MacroApprovals()
        approvals.shown("p", mapOf("m" to MacroApprovals.NOT_RUN))
        approvals.running("p")
        approvals.made("m", "[3]")
        assertFalse(approvals.changed("m", MacroApprovals.of("[3]")))
        assertTrue(approvals.changed("m", MacroApprovals.of("[4]")))
    }

    @Test
    fun `the digest is of the stored steps as written`() {
        assertEquals(MacroApprovals.of("[1]"), MacroApprovals.of("[1]"))
        assertNotEquals(MacroApprovals.of("[1]"), MacroApprovals.of("[1] "))
        assertEquals(64, MacroApprovals.of("").length)
    }

    @Test
    fun `the card keeps what each macro was, and his yes runs the plan against it`() {
        val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        val propose = loop.substringAfter("private suspend fun proposePlan(").substringBefore("\n    }\n")
        assertTrue(propose.contains("macroApprovals.shown(plan.planId, asShown)"))
        assertTrue(propose.contains("MacroWords.needsHisYes(plan.steps, saved)"))
        val approved = loop.substringAfter("private suspend fun runApproved(").substringBefore("\n    }\n")
        assertTrue(approved.contains("macroApprovals.running(plan.planId)"))
        assertTrue(approved.contains("macroApprovals.stopped(plan.planId)"))
    }

    @Test
    fun `a plan only the card may approve is never approved by a yes aloud`() {
        val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        // Every yes said aloud goes through the one check.
        assertEquals(1, Regex("""agentLoop\.approveProposedPlan\(""").findAll(service).count())
        val byVoice = service.substringAfter("private fun approveByVoice(").substringBefore("\n    }\n")
        assertTrue(byVoice.contains("if (onCardOnly(planId)) {"))
        assertTrue(service.contains("(agentLoop.agentState.value as? AgentState.PlanProposed)?.takeIf { it.plan.planId == planId }?.onCardOnly == true"))
        assertTrue(byVoice.indexOf("return") < byVoice.indexOf("agentLoop.approveProposedPlan("))
        // His voice message heard by her ears and the approval listen; and his settled speech said to her while her mind is live.
        assertEquals(2, Regex("""VoiceApprovalIntent\.APPROVE -> approveByVoice\(""").findAll(service).count())
        assertEquals(1, Regex("""HeardForThePhone\.Does\.APPROVE -> waiting\?\.let \{ approveByVoice\(it\) \}""").findAll(service).count())
        // The prompt for it listens for no yes.
        val announce = service.substringAfter("private fun announceApproval(").substringBefore("\n    }\n")
        assertTrue(announce.contains("if (listenAfter && !onCard)"))
    }
}
