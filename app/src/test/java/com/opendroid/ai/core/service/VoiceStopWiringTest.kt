package com.opendroid.ai.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Whoever stops her voice says why first ([com.opendroid.ai.core.mind.MindPresence.voiceStops]),
 * so that the line of hers it stops is told to her with the reason (CONTINUOUS_PLAN I13). What her
 * mind makes of it is tested on the JVM ([com.opendroid.ai.core.mind.HerMindToldTest]); this pins,
 * in the service's and the loop's own source, that every place that stops her voice says why.
 */
class VoiceStopWiringTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private val service = File(main, "core/service/OpenDroidService.kt").readText()
    private val loop = File(main, "core/agent/AgentLoop.kt").readText()
    private val stop = "com.opendroid.ai.core.mind.VoiceStop"

    @Test
    fun `the wake phrase and his microphone say why before they stop what is being said`() {
        val wake = service.substringAfter("stopSpeech = {").substringBefore("},")
        assertTrue(wake.indexOf("mindPresence.voiceStops($stop.WAKE_PHRASE)") in 0 until wake.indexOf("textToSpeechEngine.stop()"))
        val microphone = Regex("""mindPresence\.voiceStops\(com\.opendroid\.ai\.core\.mind\.VoiceStop\.HIS_MICROPHONE\)\s+textToSpeechEngine\.stop\(\)""")
        // His tap on the floating button says it was his microphone...
        assertEquals(1, microphone.findAll(service).count())
        // ...and the listen for his request says the reason it is opened with, before it stops what is being said.
        val listen = service.substringAfter("private fun startListeningForQuery(why: $stop = $stop.HIS_MICROPHONE) {").substringBefore("hearingHim = true")
        assertTrue(listen.indexOf("mindPresence.voiceStops(why)") in 0 until listen.indexOf("textToSpeechEngine.stop()"))
        assertTrue(service.contains("    private fun openMicrophoneForHim(\n        why: $stop = $stop.HIS_MICROPHONE,"))
        val opens = service.substringAfter("    private fun openMicrophoneForHim(").substringBefore("private fun sayWhyNothingWasHeard(")
        assertTrue(opens.contains("ListenFor.Request -> startListeningForQuery(why)"))
        // After his wake phrase it is the phone that opens the microphone, never told as his.
        val wakeOpens = service.substringAfter("private val wakeTurn = WakeTurn(").substringBefore("startDeadline =")
        assertTrue(wakeOpens.contains("openMicrophone = { openMicrophoneForHim($stop.WAKE_LISTEN) },"))
        assertEquals("the phone opened the microphone for what he says after his wake phrase", com.opendroid.ai.core.mind.VoiceStop.WAKE_LISTEN.words)
        // The four places the service stops speech: the wake phrase, his microphone twice, and the loop's own stop, which says why itself.
        assertEquals(4, Regex("""textToSpeechEngine\.stop\(\)""").findAll(service).count())
        val callback = service.substringAfter("agentLoop.onStopSpeakingCallback = {").substringBefore("}")
        assertTrue(callback.contains("textToSpeechEngine.stop()"))
        // While her mind runs his tap (or his side button, unlocked) stops only the phone's own line: her voice is hers, and her
        // ears listen while she talks.
        val tap = service.substringAfter("if (intent?.action == ACTION_TRIGGER_RECORD) {").substringBefore("openMicrophoneForHim(locked = locked)")
        val live = Regex("""if \(mindPresence\.live\) \{\s+textToSpeechEngine\.stopPhoneLines\(\)\s+\} else \{""").find(tap)?.range?.first ?: -1
        assertTrue(tap, live >= 0)
        assertTrue(tap.indexOf("$stop.HIS_MICROPHONE") > live)
        val phoneLines = service.substringAfter("agentLoop.onStopPhoneLinesCallback = {").substringBefore("}")
        assertTrue(phoneLines.contains("textToSpeechEngine.stopPhoneLines()"))
        assertTrue(!phoneLines.contains("textToSpeechEngine.stop()"))
    }

    @Test
    fun `his stop and, without her mind, a message of his for the phone say why before the loop stops what is being said`() {
        val cancel = loop.substringAfter("override fun cancelCurrentTask(record: Boolean) {").substringBefore("val proposed =")
        assertTrue(cancel.indexOf("mind.voiceStops(if (record) $stop.HIS_STOP else $stop.HIS_CHAT)") in 0 until cancel.indexOf("onStopSpeakingCallback?.invoke()"))
        // His Stop stops everything; his emptying the chat while her mind runs stops only the phone's own lines.
        assertTrue(cancel.indexOf("if (record || !mind.live) {") in 0 until cancel.indexOf("mind.voiceStops("))
        assertTrue(cancel.indexOf("onStopPhoneLinesCallback?.invoke()") > cancel.indexOf("onStopSpeakingCallback?.invoke()"))
        val submit = loop.substringAfter("private fun submitQuery(").substringBefore("var cutOff: Job? = null")
        val says = submit.indexOf("mind.voiceStops(")
        assertTrue(says in 0 until submit.indexOf("onStopSpeakingCallback?.invoke()"))
        // While her mind runs a command, a picture or a tap of his stops nothing of hers: only the phone's own lines.
        val live = submit.indexOf("if (mind.live) {\n            onStopPhoneLinesCallback?.invoke()\n        } else {")
        assertTrue(submit, live in 0 until says)
        // Talk to her is in her stream by then, and stops nothing.
        assertTrue(submit.indexOf("messageIntoStream(query, context, explicitSessionId)") in 0 until says)
        assertTrue(submit.contains("$stop.HIS_COMMAND"))
        assertTrue(submit.contains("$stop.HIS_MESSAGE"))
        // The loop stops speech in three places: his stop, a message of his for the phone, and his talk the old way, where no mind of hers is held.
        assertEquals(3, Regex("""onStopSpeakingCallback\?\.invoke\(\)""").findAll(loop).count())
        val old = loop.substringAfter("fun talkHeard(").substringBefore("onStopSpeakingCallback?.invoke()")
        assertTrue(old.contains("if (heardIntoStream(text, unsure = unsure)) return true"))
    }
}
