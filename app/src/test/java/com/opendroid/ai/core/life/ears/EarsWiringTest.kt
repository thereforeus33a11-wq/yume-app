package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.service.ServiceNotificationText
import com.opendroid.ai.ui.viewmodel.herDayLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

/**
 * How her ears are wired into the service, the notification, her log and her chat: held
 * against the code, where a phone is needed to run it.
 */
class EarsWiringTest {

    private val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
    private val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()

    @Test
    fun `the phone's recogniser is never started in a loop for the wake phrase, so nothing chimes every few seconds`() {
        // It played the speech service's start chime on every round (his phone, 25 Nov).
        assertTrue(service.contains("private fun startWakeWordDetection() {\n        wakeWordDetector.stopListening()\n    }"))
        assertFalse(service.contains("wakeWordDetector.startListening"))
        assertTrue(service.contains("if (herEars.holdsTheMic) {\n            wakeWordDetector.stopListening()\n        } else if (!showFloatingButton && !hearingHim) {\n            startWakeWordDetection()\n        }"))
        // Before they open, the wake phrase listener lets go of the microphone.
        assertTrue(service.contains("== com.opendroid.ai.core.life.ears.EarsGate.Want.Open && !herEars.holdsTheMic) {\n                kotlinx.coroutines.withContext(Dispatchers.Main) { wakeWordDetector.stopListening() }"))
    }

    @Test
    fun `push-to-talk, the chat screen's microphone and the approval listen borrow the microphone`() {
        assertEquals(2, Regex("""hearingHim = true\n(        // The button has the microphone: her ears give it up until the listen ends.\n)?        herEars\.lend\(true\)""").findAll(service).count())
        assertEquals(4, Regex("""herEars\.lend\(com\.opendroid\.ai\.core\.voice\.OpenMicrophones\.open\.value\)""").findAll(service).count())
        assertTrue(service.contains("com.opendroid.ai.core.voice.OpenMicrophones.open.collect { open -> herEars.lend(open) }"))
    }

    @Test
    fun `his voice over hers makes hers trail off at a word, moving the speech generation on as the wake phrase does`() {
        assertTrue(service.contains("override fun overHer() {\n                mainHandler.post { herVoiceCutOff() }"))
        assertTrue(service.contains("private fun herVoiceCutOff() {\n        approvalListenGate.disarm()\n        // His voice is taking the floor: hers trails off at a word, and she is told where.\n        textToSpeechEngine.trailOff()\n        wakeTurn.onSpeechCutOff()\n    }"))
        // trailOff() moves the generation on as stop() does, and a reply said while she writes it says nothing more after that.
        val tts = File("src/main/java/com/opendroid/ai/core/voice/TextToSpeechEngine.kt").readText()
        assertTrue(tts.contains("fun stop() {\n        generation.incrementAndGet()"))
        assertTrue(tts.contains("fun trailOff() {\n        generation.incrementAndGet()"))
        assertTrue(tts.contains("herLane?.trailOff()"))
        assertTrue(loop.contains("if (!speechStoppedSince(speechSince)) {"))
    }

    @Test
    fun `what is said to her goes the way his voice messages go, and a plan he heard is answered by his yes`() {
        assertTrue(service.contains("VoiceApprovalIntent.NONE -> agentLoop.processHeard(text, aloud, this)"))
        assertTrue(service.contains("if (state is AgentState.PlanProposed && state.plan.planId !in notYetAnnounced) {"))
        // Another voice is talk to her only, never an answer or a command.
        assertTrue(service.contains("if (!aloud.fromHim) {\n            agentLoop.anotherVoiceSaid(text, aloud, this)\n            return\n        }"))
        assertTrue(loop.contains("if (!isFreeForCheckIn() || currentJob?.isActive == true) return false"))
        assertTrue(loop.contains("executeSimpleQuery(row, sessionId, context)"))
        // Its words are held against a command of hers as outside text (I3).
        assertTrue(loop.contains("com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(storedMsgs)"))
        assertTrue(loop.contains("com.opendroid.ai.core.life.ears.EarsPrompt.anotherVoiceWords(recent)"))
        // How he sounded goes to her reply only, from memory, and is never stored with the row.
        assertTrue(loop.contains("val aloudNow = if (personaOn) heardAloud.remove(userMsg.id) else null"))
        assertTrue(loop.contains("val heardLine = aloudNow?.let { com.opendroid.ai.core.life.ears.EarsPrompt.aloudLine(it, hearsIt = hearsHim) }"))
        // His voice itself rides on his message only where her model hears it, and never on a row.
        assertTrue(loop.contains("msg.copy(imageBase64 = imageForHer, audioBase64 = if (hearsHim) aloudNow?.clipWav else null)"))
        assertFalse(loop.contains("aloudLine(aloud)"))
    }

    @Test
    fun `only his enrolled voice with the phone unlocked gives commands or answers a plan, anything else is talk only`() {
        val heard = service.substringAfter("private fun onEarsHeard(").substringBefore("private fun phoneLocked()")
        // Nothing is handed on once the ears closed or paused since it was heard.
        assertTrue(heard.contains("if (!herEars.isOpen) return"))
        // A voice before his is enrolled, or any heard while the phone is locked, is talk only: before any yes or no is read.
        val talkOnly = heard.indexOf("if (!aloud.provenHis || phoneLocked()) {\n            agentLoop.processHeard(text, aloud.asTalkOnly(), this)\n            return\n        }")
        assertTrue(talkOnly > 0)
        assertTrue(talkOnly < heard.indexOf("VoiceApprovalParser.parseAnswerOrRequest(text)"))
        // A phone whose lock cannot be read counts as locked.
        assertTrue(service.contains("?.isKeyguardLocked != false"))
        // Talk only never reaches the planner, a shortcut, a screenshot, a pending question or a look.
        val talk = loop.substringAfter("fun talkHeard(").substringBefore("fun personaHeardHim(")
        assertTrue(talk.contains("if (!isFreeForCheckIn() || currentJob?.isActive == true) return false"))
        assertTrue(talk.contains("executeSimpleQuery(row, sessionId, context)"))
        assertFalse(talk.contains("submitQuery") || talk.contains("processQueryLocked") || talk.contains("ScreenContext"))
        assertTrue(talk.contains("if (aloud.provenHis) memoryManager.storeMessage(row, sessionId)"))
        assertTrue(loop.contains("if (aloud.talkOnly) {\n            talkHeard(query, aloud, context)\n            return\n        }"))
        assertTrue(loop.contains("val notSurelyHis = aloudNow != null && (aloudNow.talkOnly || !aloudNow.fromHim)"))
        assertTrue(loop.contains("userMsg.text.takeIf { notSurelyHis }"))
        assertTrue(loop.contains("} else if (notSurelyHis) {"))
    }

    @Test
    fun `her ears are looked at again at once when she lies down or a call starts, and never reopen after the service went`() {
        assertTrue(service.contains("persona.sleepChanges.collect { nudgeEars() }"))
        assertTrue(service.contains("addOnModeChangedListener(mainExecutor, listener)"))
        assertTrue(service.contains("removeOnModeChangedListener(listener)"))
        assertTrue(service.indexOf("herEars.startUp()") in 0 until service.indexOf("herEars.room = object"))
    }

    @Test
    fun `the ears close with the service, and are looked at again when he taps Eyes and ears`() {
        assertTrue(service.contains("herEars.room = null\n        herEars.shutDown()"))
        assertTrue(service.contains("// Holding the microphone again, her ears may open.\n            nudgeEars()"))
        assertTrue(service.contains("awake = !persona.isAsleepNow(),"))
        assertTrue(service.contains("switchedOn = config.personaOpenMic && persona.ownLifeIsOn(config),"))
    }

    @Test
    fun `the notification says as a fact of the phone that its microphone is on for her, or why it is paused`() {
        val open = HerEars.Status(HerEars.State.OPEN, null, true, 0L, 0, 0, 0)
        assertEquals("The microphone is on for her", ServiceNotificationText.ears("Yume", open))
        assertEquals("The microphone for her is paused (a phone call)", ServiceNotificationText.ears("Yume", open.copy(state = HerEars.State.PAUSED, why = "a phone call")))
        assertNull(ServiceNotificationText.ears("Yume", open.copy(state = HerEars.State.CLOSED)))
    }

    @Test
    fun `the status card counts and never quotes`() {
        val utc = TimeZone.getTimeZone("UTC")
        val at = java.util.Calendar.getInstance(utc).apply { clear(); set(2026, 10, 19, 16, 20) }.timeInMillis
        val status = HerEars.Status(HerEars.State.OPEN, null, true, at, 14, 9, 360)
        assertEquals("Ears: open since 16:20; heard you 14 times today (9 to her); others 6 min, not kept.", HerEars.statusLine(status, utc))
        assertEquals("Ears: open since 16:20.", HerEars.statusLine(status.copy(heardHim = 0, toHer = 0, othersSeconds = 0), utc))
        assertNull(HerEars.statusLine(status.copy(switchedOn = false), utc))
    }

    @Test
    fun `one entry a day in her log, read on Her day as counts`() {
        val dir = Files.createTempDirectory("ears-log").toFile()
        try {
            var now = 1_800_000_000_000L
            val log = HerLog({ File(dir, "her_log.json") }, { now })
            val day = now - now % (24 * 60 * 60_000L)
            log.earsCounts(day, mapOf(EarsDay.TO_HER to 3, EarsDay.OPEN_MINUTES to 0))
            now += 60_000
            log.earsCounts(day, mapOf(EarsDay.TO_HER to 2, EarsDay.OTHERS_SECONDS to 360))
            log.earsCounts(day, emptyMap())
            val entry = log.entries().single()
            assertEquals(HerLog.Kind.EARS_DAY, entry.kind)
            assertEquals(mapOf(EarsDay.TO_HER to 5, EarsDay.OTHERS_SECONDS to 360), entry.counts)
            val line = herDayLine(entry, TimeZone.getTimeZone("UTC"))
            assertTrue(line, line.endsWith("her ears · 5 said to her, others 6 min, not kept"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `her chat in front is told to her ears from the chat screen`() {
        val chat = File("src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt").readText()
        assertTrue(chat.contains("androidx.lifecycle.Lifecycle.Event.ON_RESUME -> com.opendroid.ai.core.life.ears.ChatInFront.shown(true)"))
        assertTrue(chat.contains("androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> com.opendroid.ai.core.life.ears.ChatInFront.shown(false)"))
    }

    @Test
    fun `nothing her ears hear goes into a log line`() {
        val sources = File("src/main/java/com/opendroid/ai/core/life/ears").listFiles()!!.filter { it.extension == "kt" }
        val logLine = Regex("""Log\.[dwie]\([^)]*\$\{?(text|heard|words|transcript|written|line)\b""")
        sources.forEach { file -> assertFalse(file.name, logLine.containsMatchIn(file.readText())) }
    }
}
