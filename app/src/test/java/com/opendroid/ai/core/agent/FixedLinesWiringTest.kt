package com.opendroid.ai.core.agent

import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.ui.screens.FIXED_LINES_NOTE
import com.opendroid.ai.ui.screens.HER_COMMAND_BORROWED_NOTE
import com.opendroid.ai.ui.screens.HER_COMMAND_LABEL
import com.opendroid.ai.ui.screens.herCommandLine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Where [FixedLines] (tested by itself in [FixedLinesTest]) is joined to the loop, the voice service,
 * his settings and the card that asks him: no line in her voice is fixed on any caller, the wake
 * phrase answers nothing for her, and what his settings say is what the code does.
 */
class FixedLinesWiringTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private val loop = File(main, "core/agent/AgentLoop.kt").readText()
    private val service = File(main, "core/service/OpenDroidService.kt").readText()

    private fun loopBody(from: String, to: String) = loop.substringAfter(from).substringBefore(to)

    @Test
    fun `no line in her voice is fixed - the phrasebook and his switch for it are gone, and a stored value of the switch is read past`() {
        // Nothing of the phrasebook is left anywhere in the app.
        val users = main.walkTopDown().filter { it.extension == "kt" && Regex("""(?i)phrasebook""").containsMatchIn(it.readText()) }
            .map { it.relativeTo(main).path }.toList()
        assertEquals(emptyList<String>(), users)
        assertFalse(File(main, "core/persona/PersonaPhrasebook.kt").exists())
        // His two old settings for her are gone from the screen, the view model and the stored settings; a value an earlier
        // build stored is dropped as it is read, and nothing else of his settings changes with it.
        val settings = File(main, "ui/screens/PersonaSettingsCards.kt").readText()
        val viewModel = File(main, "ui/viewmodel/SettingsViewModel.kt").readText()
        for (gone in listOf("mindFixedLines", "STREAM_FIXED_LINES", "updateMindFixedLines", "mindTalkedOverOffer", "updateMindTalkedOverOffer", "personaSpeaksResults")) {
            assertFalse(gone, settings.contains(gone) || viewModel.contains(gone) || loop.contains(gone) || service.contains(gone))
        }
        val json = Json { ignoreUnknownKeys = true }
        val stored = json.encodeToString(LLMConfig(mindKeepsHeard = false)).dropLast(1) +
            ",\"mindFixedLines\":true,\"mindTalkedOverOffer\":\"HOLD\",\"personaSpeaksResults\":true}"
        assertEquals(LLMConfig(mindKeepsHeard = false), json.decodeFromString<LLMConfig>(stored))
        // The note under her switch says what is true now.
        assertTrue(FIXED_LINES_NOTE.startsWith("No line in her voice or in her manner is fixed."))
        assertTrue(FIXED_LINES_NOTE.contains("in the phone's voice, in plain words, as the app"))
        assertFalse(Regex("""(?i)\b(assistant|agent|model|bot|ai|persona|feature)\b""").containsMatchIn(FIXED_LINES_NOTE))
    }

    @Test
    fun `the loop says nothing in her voice in a fixed line's place, and every spoken line of the app's is in the phone's voice`() {
        // The word before a shortcut and a dropped plan: the stock line only, and spoken in the phone's voice.
        val shortcut = loopBody("private suspend fun executeAliasDirect(", "// Build a single-step plan from the alias")
        assertTrue(shortcut.contains("val speechText = fixedLines.beforeShortcut(personaOn) { humanizePreSpeech(alias.action) }"))
        assertTrue(shortcut.contains("speakLine(speechText, hers = false)"))
        val declined = loopBody("private suspend fun cancelDeclinedPlan(", "private suspend fun parkedForApproval(")
        assertTrue(declined.contains("val dropped = fixedLines.planDropped(personaOn) { \"Okay, I won't go ahead with that.\" }"))
        assertTrue(declined.contains("saveAppRow(FixedLines.Plain.DROPPED, sessionId)"))
        // What the phone says itself, it says in its own voice: her voice speaks only her own words.
        val message = loopBody("private suspend fun speakAndSaveMessage(", "/** Stores [text] in the chat as the app's own row")
        assertTrue(message.contains("speakLine(spoken, hers = false)"))
        // A command of hers that would clear what is kept of her: the phone's plain row of why, and no line in her voice.
        val keeps = loopBody("if (com.opendroid.ai.core.persona.PersonaFixedPoints.erasesHer(command)) {", "// What she noted of his screen")
        assertTrue(keeps.contains("saveAppRow(\n                    com.opendroid.ai.core.persona.PersonaActionRows.notRun(com.opendroid.ai.core.persona.PersonaActionRows.NotRun.KEEPS_HER),\n                    sessionId\n                )"))
        assertFalse(keeps.contains("provider.complete("))
        val spoken = Regex("""(?<!fun )speakLine\([^\n]*\)""").findAll(loop).map { it.value }.toList()
        assertEquals(
            listOf(
                "speakLine(speechText, hers = false)",
                "speakLine(piece, hers = true, since = speechSince)",
                "speakLine(toSay, hers = personaOn, since = speechSince)",
                "speakLine(said, hers = false)",
                "speakLine(spoken, hers = false)"
            ),
            spoken
        )
        // The contact rows are the phone's plain sentences, told to her stream as the phone's rows.
        val picker = loopBody("private suspend fun handleContactPicker(", "private suspend fun handlePendingUserAction(")
        assertTrue(picker.contains("if (missed.tellHerStream) tellStreamOfAppRow(failMsg)"))
        assertTrue(picker.contains("if (using.tellHerStream) tellStreamOfAppRow(confirmMsg)"))
    }

    @Test
    fun `the wake phrase answers nothing for her - no sound, no words, the microphone at once, and after her name his words are talk to her`() {
        val greeting = service.substringAfter("private fun speakWakeGreeting(").substringBefore("private fun tellHerOfWakePhrase(")
        assertTrue(greeting.contains("val reply = fixedLines.wakeAnswer(hers) { \"OpenDroid online.\" }"))
        assertTrue(greeting.contains("return null"))
        // No sound of the app's, ever.
        for (gone in listOf("ToneGenerator", "playWakeSound", "HerWakeAnswer", "onWakeTaken", "wakeAnsweredHerOwnWay", "WAKE_TONE_MILLIS")) assertFalse(gone, service.contains(gone))
        assertFalse(File(main, "core/mind/HerMindFactory.kt").readText().contains("onWakeTaken"))
        assertFalse(File(main, "core/voice/HerWakeAnswer.kt").exists())
        // Her name said to her is talking to her: the listen the phone opens after it hands his words to her as talk.
        assertTrue(service.contains("lastWakeWasHerName = hers && com.opendroid.ai.core.voice.WakeWordMatcher.saysHerName(heard)"))
        assertTrue(service.contains("val toHer = why == com.opendroid.ai.core.mind.VoiceStop.WAKE_LISTEN && lastWakeWasHerName"))
        assertTrue(service.contains("} else if (toHer) {\n                    // He said her name and then this: talk to her, whatever its words.\n                    agentLoop.processSaidToHer(query, this)"))
        assertTrue(loop.contains("submitQuery(query, context, explicitSessionId = null, tappedContact = null, saidToHer = true)"))
        assertTrue(loop.contains("val shape = if (userMsg.id in saidToHerIds) MessageShape.Talk else IntentClassifier.shapeWhilePersonaTalks("))
        assertTrue(com.opendroid.ai.core.voice.WakeWordMatcher.saysHerName("hey yume what time is it"))
        assertFalse(com.opendroid.ai.core.voice.WakeWordMatcher.saysHerName("hey opendroid set an alarm"))
        assertEquals("hey yume", com.opendroid.ai.core.voice.WakeWordMatcher.phraseIn("Hey Yume, what's up"))

        // While her mind runs, neither his wake phrase nor the phone's listening stops her voice.
        val stops = service.substringAfter("stopSpeech = {").substringBefore("speakReply =")
        assertTrue(stops.contains("if (!mindPresence.live) {"))
        val listen = service.substringAfter("private fun startListeningForQuery(").substringBefore("speechRecognitionEngine.startListening(")
        assertTrue(listen.indexOf("if (!mindPresence.live) {") in 0 until listen.indexOf("textToSpeechEngine.stop()"))
        // What that microphone hears of her own voice on the loudspeaker is not taken for his words, and she is told; it is
        // looked at before her name's listen hands what it heard to her as his talk.
        val result = service.substringAfter("private fun startListeningForQuery(").substringBefore("onError = { error ->")
        assertTrue(result.indexOf("} else if (heardHerOwnVoice(query)) {") in 0 until result.indexOf("} else if (toHer) {"))
        assertTrue(result.indexOf("} else if (toHer) {") in 0 until result.indexOf("agentLoop.processQuery(query, this)"))
        assertTrue(result.contains("fixedLines.tell(com.opendroid.ai.core.agent.FixedLines.OWN_VOICE_HEARD_TOLD)"))
    }

    @Test
    fun `the approval is asked by the phone in its own voice, and her stream is told what the phone asked`() {
        val announce = service.substringAfter("val prompt = fixedLines.approvalPrompt(").substringBefore("textToSpeechEngine.speak(prompt, utteranceId = promptId)")
        assertTrue(announce.contains("wordsFromOutside = agentLoop.isBorrowedPersonaPlan(plan.planId),"))
        assertTrue(announce.contains("if (onCard) PlanApprovalSummary.spokenPromptOnCard(plan) else PlanApprovalSummary.spokenPrompt(plan)"))
        assertTrue(service.contains("textToSpeechEngine.speak(fixedLines.cardOnly(hers) { PlanApprovalSummary.APPROVE_ON_CARD })"))
        assertFalse(service.contains("personaVoice = said.inHerVoice"))
    }

    @Test
    fun `for a command she wrote, the card that asks him shows her own line as she wrote it under the app's plain labels`() {
        // Her line, with the mark she writes a command with, and nothing added.
        assertEquals(">> text riya the inspector comes on friday", herCommandLine("text riya the inspector comes on friday"))
        assertEquals(">> open the camera", herCommandLine("  open the camera "))
        assertEquals("Her own command, as she wrote it:", HER_COMMAND_LABEL)
        assertEquals("Shown to you first: the words in it may be someone else's.", HER_COMMAND_BORROWED_NOTE)
        for (label in listOf(HER_COMMAND_LABEL, HER_COMMAND_BORROWED_NOTE)) {
            assertFalse(label, Regex("""(?i)\b(i|my|me|mine)\b""").containsMatchIn(label))
        }

        // A plan of his has none, and the card is as it was.
        val his = AgentState.PlanProposed(com.opendroid.ai.data.models.Plan(planId = "p", goal = "g", estimatedDuration = "", estimatedSteps = 0, steps = emptyList()))
        assertNull(his.herCommand)
        assertFalse(his.herWordsMayBeSomeoneElses)

        // The loop hands the card her command only for a plan she started, only while her stream is live, never with a secret.
        val command = loopBody("private fun herCommandFor(", "\n    }\n")
        assertTrue(command.contains("if (!fixedLines.streamLive || !isPersonaPlan(plan.planId) || PlanRecord.takesASecret(plan)) return null"))
        assertTrue(command.contains("planWordOrigins[plan.planId]?.takeIf { it.askedBy == com.opendroid.ai.core.persona.HerWords.From.HER }?.words"))
        val propose = loopBody("private suspend fun proposePlan(", "private fun herCommandFor(")
        assertTrue(propose.contains("herCommand = herCommandFor(plan),"))
        assertTrue(propose.contains("herWordsMayBeSomeoneElses = isBorrowedPersonaPlan(plan.planId)"))

        // The screen shows it above the goal, in her words only.
        val screen = File(main, "ui/screens/ChatScreen.kt").readText()
        assertTrue(screen.contains("herCommand = proposed.herCommand,"))
        assertTrue(screen.contains("herWordsMayBeSomeoneElses = proposed.herWordsMayBeSomeoneElses,"))
        val prompt = screen.substringAfter("fun ProposedPlanPrompt(")
        val shown = prompt.substringAfter("if (herCommand != null) {").substringBefore("text = \"Goal: ")
        assertTrue(shown.indexOf("Text(text = HER_COMMAND_LABEL,") in 0 until shown.indexOf("text = herCommandLine(herCommand),"))
        assertTrue(shown.contains("if (herWordsMayBeSomeoneElses) {"))
        assertTrue(shown.contains("Text(text = HER_COMMAND_BORROWED_NOTE,"))
    }
}
