package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * While a plan waits for his answer, a microphone that opens listens for that answer,
 * however it was opened. Opened for a new request instead, as the floating button used
 * to do, his "approve" arrived as a chat message and withdrew the plan it was meant to run.
 */
class ListenForTest {

    private fun proposed(id: String) = AgentState.PlanProposed(
        Plan(
            planId = id,
            goal = "tell the beekeeper the hives are ready",
            estimatedDuration = "1m",
            estimatedSteps = 0,
            steps = emptyList(),
            status = PlanStatus.PROPOSED
        )
    )

    @Test
    fun `while a plan waits, his answer to that plan is what is listened for`() {
        assertEquals(ListenFor.Answer("p1"), ListenFor.whileIn(proposed("p1"), locked = false))
        assertEquals(ListenFor.Answer("p2"), ListenFor.whileIn(proposed("p2"), locked = false))
    }

    @Test
    fun `in every other state it is a new request`() {
        for (state in listOf(
            AgentState.Idle,
            AgentState.Listening,
            AgentState.Thinking(),
            AgentState.ExecutingPlan("Open the hive log"),
            AgentState.Speaking("the second hive is up"),
            AgentState.Error("boom")
        )) {
            assertEquals(state.toString(), ListenFor.Request, ListenFor.whileIn(state, locked = false))
        }
    }

    @Test
    fun `with the phone locked nothing is listened for as a command or a yes, whatever the state`() {
        // His locked phone on a table: someone holds the side button, says a command, holds it again and says yes.
        for (state in listOf(
            proposed("p1"),
            AgentState.Idle,
            AgentState.Listening,
            AgentState.Thinking(),
            AgentState.ExecutingPlan("Open the hive log"),
            AgentState.Speaking("the second hive is up"),
            AgentState.Error("boom")
        )) {
            assertEquals(state.toString(), ListenFor.TalkOnly, ListenFor.whileIn(state, locked = true))
        }

        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        // Every way the microphone opens for him reads the lock: the side button and the floating button pass it,
        // the wake phrase's listen reads it where it opens.
        val open = service.substringAfter("    private fun openMicrophoneForHim(").substringBefore("\n    }\n")
        assertTrue(open.contains("locked: Boolean = phoneLocked()"))
        assertTrue(open.contains("ListenFor.whileIn(state, locked)"))
        // Locked, no listen starts: neither the one for a command nor the one for a yes.
        val talkOnly = open.substringAfter("ListenFor.TalkOnly -> {").substringBefore("\n            }\n")
        assertFalse(talkOnly.contains("startListening"))
        assertFalse(talkOnly.contains("announceApproval"))
        assertTrue(talkOnly.contains("startWakeWordDetection()"))
        val tap = service.substringAfter("if (intent?.action == ACTION_TRIGGER_RECORD) {").substringBefore("return START_STICKY")
        assertTrue(tap.contains("val locked = phoneLocked()"))
        assertTrue(tap.contains("openMicrophoneForHim(locked = locked)"))
        // Her stream hears of the button as the phone can tell it: behind his lock screen, not as a touch of his.
        assertTrue(tap.contains("phoneEvent(com.opendroid.ai.core.mind.PhoneKinds.calledUp(locked))"))
        assertEquals(com.opendroid.ai.core.mind.PhoneKinds.CALLED_UP, com.opendroid.ai.core.mind.PhoneKinds.calledUp(false))
        assertEquals(com.opendroid.ai.core.mind.PhoneKinds.CALLED_UP_LOCKED, com.opendroid.ai.core.mind.PhoneKinds.calledUp(true))
        assertTrue(com.opendroid.ai.core.mind.PhoneKinds.CALLED_UP_LOCKED.contains("it cannot tell who held it"))
        assertFalse(com.opendroid.ai.core.mind.PhoneKinds.CALLED_UP_LOCKED == com.opendroid.ai.core.mind.PhoneKinds.SAID_HER_NAME)
        // And nothing of hers is stopped for a microphone that does not open. Where it opens, while her mind runs only the
        // phone's own line stops (her voice is hers, and her ears listen while she talks); without her mind, what is said stops.
        val stops = tap.substringAfter("if (!locked) {").substringBefore("openMicrophoneForHim(locked = locked)")
        assertTrue(stops.contains("if (mindPresence.live) {\n                    textToSpeechEngine.stopPhoneLines()\n                } else {"))
        assertTrue(stops.contains("mindPresence.voiceStops(com.opendroid.ai.core.mind.VoiceStop.HIS_MICROPHONE)"))
        assertTrue(stops.contains("textToSpeechEngine.stop()"))
        assertTrue(tap.indexOf("if (!locked) {") in 0 until tap.indexOf("openMicrophoneForHim(locked = locked)"))
        // What the ears hear with the phone locked is talk only, as before.
        assertTrue(service.contains("if (!aloud.provenHis || phoneLocked()) {\n            agentLoop.processHeard(text, aloud.asTalkOnly(), this)"))
    }

    @Test
    fun `the floating button and the wake phrase open the microphone the same way`() {
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()

        // One function decides, from the state the loop is in at that moment.
        val open = service.substringAfter("    private fun openMicrophoneForHim(").substringBefore("\n    }\n")
        assertTrue(open.contains("val state = agentLoop.agentState.value"))
        assertTrue(open.contains("ListenFor.whileIn(state, locked)"))
        assertTrue(open.contains("startListeningForApproval(listenFor.planId, otherwiseARequest = true)"))
        assertTrue(open.contains("ListenFor.Request -> startListeningForQuery(why)"))

        // The wake reply's end and a tap on the button both go through it.
        // (after his wake phrase it is the phone that opens it, and a line of hers it stops is told so: VoiceStopWiringTest)
        assertTrue(service.contains("openMicrophone = { openMicrophoneForHim(com.opendroid.ai.core.mind.VoiceStop.WAKE_LISTEN) },"))
        val tap = service.substringAfter("if (intent?.action == ACTION_TRIGGER_RECORD) {").substringBefore("return START_STICKY")
        assertTrue(tap.contains("openMicrophoneForHim(locked = locked)"))
        assertFalse("a tap must not listen for a request over a waiting plan", tap.contains("startListeningForQuery("))
        // The prompt that is being said ends in "approve or cancel": it is cut off before
        // the microphone opens, or the phone would answer itself.
        assertTrue(tap.indexOf("textToSpeechEngine.stop()") in 0 until tap.indexOf("openMicrophoneForHim(locked = locked)"))
        assertTrue(tap.indexOf("approvalListenGate.disarm()") in 0 until tap.indexOf("openMicrophoneForHim(locked = locked)"))

        // Nothing else starts a listen for a request.
        assertEquals(2, Regex("startListeningForQuery\\(").findAll(service).count())
    }

    @Test
    fun `the listen for his answer never puts Listening in the place of the proposal`() {
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val approval = service.substringAfter("private fun startListeningForApproval(")
            .substringBefore("override fun onStartCommand(")
        assertFalse(approval.contains("setAgentState("))
        // A yes runs the plan that was waiting, a no drops it, anything else is a new request.
        assertTrue(approval.contains("VoiceApprovalIntent.APPROVE -> approveByVoice(planId)"))
        // A yes aloud runs it unless only the card may approve it (a macro of it sends words).
        val byVoice = service.substringAfter("private fun approveByVoice(").substringBefore("\n    }\n")
        assertTrue(byVoice.contains("agentLoop.approveProposedPlan(this, planId)"))
        assertTrue(approval.contains("VoiceApprovalIntent.REJECT -> agentLoop.rejectProposedPlan()"))
        assertTrue(approval.contains("if (otherwiseARequest && !isOwnWakeReply(utterance)) agentLoop.processQuery(utterance, this)"))
        // What the spoken prompts end on is understood as it is said.
        assertEquals(VoiceApprovalIntent.APPROVE, VoiceApprovalParser.parse("approve"))
        assertEquals(VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse("cancel"))
    }

    @Test
    fun `the floating button shows listening while the microphone is open for his answer`() {
        // The listen for his answer leaves the proposal as the loop's state. By that
        // state alone the button looked the same before and after he tapped it.
        assertEquals(AgentState.Listening, ListenFor.shownOnButton(proposed("p1"), microphoneOpen = true))
        assertEquals(proposed("p1"), ListenFor.shownOnButton(proposed("p1"), microphoneOpen = false))
        // Every other state is shown as it is: a listen for a request sets Listening itself.
        for (state in listOf(
            AgentState.Idle,
            AgentState.Listening,
            AgentState.Thinking(),
            AgentState.ExecutingPlan("Open the hive log"),
            AgentState.Speaking("the second hive is up"),
            AgentState.Error("boom")
        )) {
            assertEquals(state.toString(), state, ListenFor.shownOnButton(state, microphoneOpen = true))
            assertEquals(state.toString(), state, ListenFor.shownOnButton(state, microphoneOpen = false))
        }

        // The button is drawn from that, when it is put up and whenever either part changes.
        val button = java.io.File("src/main/java/com/opendroid/ai/accessibility/OpenDroidAccessibilityService.kt").readText()
        assertTrue(button.contains("com.opendroid.ai.core.agent.PhoneSignals.shownOnButton(state, open, hers = config.personaEnabled, forHer = forHer)"))
        assertTrue(button.contains("agentLoop.agentState.value, OpenMicrophones.open.value, hers = hersOnButton, forHer = OpenMicrophones.forHer.value"))
        // Which reads ListenFor's rule first.
        assertTrue(java.io.File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText().contains("onButton(com.opendroid.ai.core.voice.ListenFor.shownOnButton(state, microphoneOpen), hers)"))
        assertFalse(button.contains("updateState(agentLoop.agentState.value)"))
        // And the listen for his answer does open a microphone that is counted.
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/voice/SpeechRecognitionEngine.kt").readText()
        assertTrue(engine.contains("OpenMicrophones.opened(this)"))
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val approval = service.substringAfter("private fun startListeningForApproval(")
            .substringBefore("override fun onStartCommand(")
        assertTrue(approval.contains("speechRecognitionEngine.startListening("))
    }

    @Test
    fun `in the listen he opened himself a request with a no in it is handed on, not taken for his answer`() {
        // "stop the music" said into the floating button while a plan waits used to turn
        // the plan down and drop the request.
        for (request in listOf("stop the music", "cancel my seven o'clock alarm", "tell Sam there is no need to come")) {
            assertEquals(request, VoiceApprovalIntent.NONE, VoiceApprovalParser.parseAnswerOrRequest(request))
        }
        // His answer, said the way the prompt asks for it, is still his answer.
        assertEquals(VoiceApprovalIntent.APPROVE, VoiceApprovalParser.parseAnswerOrRequest("approve"))
        assertEquals(VoiceApprovalIntent.REJECT, VoiceApprovalParser.parseAnswerOrRequest("cancel"))
        assertEquals(VoiceApprovalIntent.REJECT, VoiceApprovalParser.parseAnswerOrRequest("no"))

        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val approval = service.substringAfter("private fun startListeningForApproval(")
            .substringBefore("override fun onStartCommand(")
        // The stricter rule is for that listen only; the one-shot listen after the spoken
        // prompt, where what comes back is an answer, keeps the lenient one.
        val heard = approval.substringAfter("val heard = if (otherwiseARequest) {").substringBefore("when (heard) {")
        assertTrue(heard.substringBefore("} else {").contains("VoiceApprovalParser.parseAnswerOrRequest(utterance)"))
        assertTrue(heard.substringAfter("} else {").contains("VoiceApprovalParser.parse(utterance)"))
        assertEquals(1, Regex("""VoiceApprovalParser\.parse\(utterance\)""").findAll(service).count())
        // What it calls neither a yes nor a no goes on as a request, in the branch that hands requests on.
        val none = approval.substringAfter("VoiceApprovalIntent.NONE ->").substringBefore("}")
        assertTrue(none.contains("if (otherwiseARequest && !isOwnWakeReply(utterance)) agentLoop.processQuery(utterance, this)"))
    }
}
