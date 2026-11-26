package com.opendroid.ai.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * His approval is his: a yes or a no that the phone's recogniser heard while her own voice was
 * sounding is not taken as his answer to a plan.
 */
class HerVoiceInListenTest {

    @Test
    fun `her voice sounding at any moment of the listen is remembered until the listen closes`() {
        val listen = HerVoiceInListen()
        // Before any listen, her voice is nothing to it.
        listen.voice(true)
        listen.voice(false)
        assertFalse(listen.close())
        // Silent throughout.
        listen.open(speakingNow = false)
        assertFalse(listen.close())
        // She began a line while it was open, and had finished before the result came.
        listen.open(speakingNow = false)
        listen.voice(true)
        listen.voice(false)
        assertTrue(listen.close())
        // She was in the middle of a line when it opened.
        listen.open(speakingNow = true)
        assertTrue(listen.close())
        // Each listen starts clean, and her voice after it has closed is nothing to the next.
        listen.voice(true)
        listen.open(speakingNow = false)
        assertFalse(listen.close())
    }

    @Test
    fun `a yes or a no heard while her voice sounded is nobody's answer, and the service asks before it acts`() {
        // A yes or a no out of a listen her voice sounded in is not his; out of a silent one it is.
        for (answer in listOf(VoiceApprovalIntent.APPROVE, VoiceApprovalIntent.REJECT)) {
            assertTrue(HerVoiceInListen.notHis(answer, herVoiceSounded = true))
            assertFalse(HerVoiceInListen.notHis(answer, herVoiceSounded = false))
        }
        // What is neither is left to the listen's own rule, as before.
        assertFalse(HerVoiceInListen.notHis(VoiceApprovalIntent.NONE, herVoiceSounded = true))
        val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val listen = service.substringAfter("private fun startListeningForApproval(").substringBefore("override fun onStartCommand(")
        // Opened with whether her voice sounds now, watched while it is open, closed with the result or the error.
        assertTrue(listen.contains("herVoiceInListen.open(herMindRuns && textToSpeechEngine.herVoice.speaking.value)"))
        assertTrue(listen.contains("textToSpeechEngine.herVoice.speaking.collect { speaking -> herVoiceInListen.voice(speaking) }"))
        assertEquals(2, Regex("""herVoiceInListen\.close\(\)""").findAll(listen).count())
        // The plan is approved or turned down only where that check let the answer through, and she is told when it did not.
        val decided = listen.substringAfter("if (com.opendroid.ai.core.voice.HerVoiceInListen.notHis(heard, herVoiceSounded)) {")
        val notTaken = decided.substringBefore("} else when (heard) {")
        assertTrue(notTaken.contains("fixedLines.tell(com.opendroid.ai.core.agent.FixedLines.NOT_HIS_ANSWER_TOLD)"))
        assertFalse(notTaken.contains("approveByVoice") || notTaken.contains("rejectProposedPlan") || notTaken.contains("processQuery"))
        val taken = decided.substringAfter("} else when (heard) {")
        assertTrue(taken.contains("VoiceApprovalIntent.APPROVE -> approveByVoice(planId)"))
        assertTrue(taken.contains("VoiceApprovalIntent.REJECT -> agentLoop.rejectProposedPlan()"))
        assertEquals(1, Regex("""approveByVoice\(planId\)""").findAll(listen).count())
        assertEquals(1, Regex("""agentLoop\.rejectProposedPlan\(\)""").findAll(listen).count())
    }
}
