package com.opendroid.ai.core.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Her one mind as her foreground service runs it (CONTINUOUS_PLAN Phase 1, the wiring), read in
 * the service's own source: the joining itself is tested end to end on the JVM in
 * [com.opendroid.ai.core.mind.MindWiringTest]; this pins that the service joins it that way. Her
 * mind starts before her ears are looked at, her ears feed it and her live voice tells it, her
 * acts are carried out by the parts that do them today, it stops before her ears and her voice
 * go, and her clock rings into it while the phone dozes.
 */
class MindServiceWiringTest {

    private val main = File("src/main/java/com/opendroid/ai")
    private val service = File(main, "core/service/OpenDroidService.kt").readText()
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test
    fun `her mind starts with her, before her ears are looked at, and stops before her ears and her voice go`() {
        val collector = service.indexOf("personaActive = persona.isActive(config)")
        assertTrue(service.indexOf("applyMind(personaActive)", collector) in collector until service.indexOf("nudgeEars()", collector))
        val destroy = service.indexOf("override fun onDestroy()")
        val stop = service.indexOf("applyMind(false)", destroy)
        assertTrue(stop > destroy)
        // Before the service's scope is cancelled: that would end her loop behind the wiring's back, and leave the phone's events watched.
        assertTrue(stop < service.indexOf("serviceScope.cancel()", destroy))
        assertTrue(stop < service.indexOf("herEars.shutDown()", destroy))
        assertTrue(stop < service.indexOf("textToSpeechEngine.destroy()", destroy))
        // A look still on its way to the main thread starts nothing on a service that is gone.
        assertTrue(service.indexOf("mindSwitch = null", destroy) in stop until service.indexOf("serviceScope.cancel()", destroy))
        // Whether her mind runs is kept by one switch, which tests run for real (MindWiringTest).
        val apply = service.substring(service.indexOf("private fun applyMind("), service.indexOf("private fun makeMindWiring()"))
        assertTrue(apply.contains("switch.apply(wanted, mindScope)"))
        assertTrue(service.contains("com.opendroid.ai.core.mind.MindSwitch(wiring, mindPresence) { on -> watchPhoneSenses(on) }"))
    }

    @Test
    fun `for the phone's own mechanics only his proven voice with the phone unlocked does anything, a yes or no answers a waiting plan, and anything else may be a command`() {
        // A voice the phone cannot be sure is his, or the phone locked: nothing, whatever was said.
        assertEquals(HeardForThePhone.Does.NOTHING, HeardForThePhone.decide("yes", provenHis = false, locked = false, planWaits = true))
        assertEquals(HeardForThePhone.Does.NOTHING, HeardForThePhone.decide("set a timer", provenHis = true, locked = true, planWaits = false))
        // A plan he was told about waits: a yes or a no answers it; anything else is hers already, or a command for the loop to sort.
        assertEquals(HeardForThePhone.Does.APPROVE, HeardForThePhone.decide("approve", provenHis = true, locked = false, planWaits = true))
        assertEquals(HeardForThePhone.Does.REJECT, HeardForThePhone.decide("cancel", provenHis = true, locked = false, planWaits = true))
        assertEquals(HeardForThePhone.Does.MAYBE_COMMAND, HeardForThePhone.decide("what do you think of the sea", provenHis = true, locked = false, planWaits = true))
        // No plan waits: a yes is only talk, and whether it is a command is the loop's to say.
        assertEquals(HeardForThePhone.Does.MAYBE_COMMAND, HeardForThePhone.decide("approve", provenHis = true, locked = false, planWaits = false))
        assertEquals(4, HeardForThePhone.Does.entries.size)
        val forPhone = service.substring(service.indexOf("private fun onEarsHeardForThePhone("))
        val body = forPhone.substring(0, forPhone.indexOf("\n    }\n"))
        assertTrue(body.contains("HeardForThePhone.decide(text, provenHis = aloud.provenHis, locked = phoneLocked(), planWaits = waiting != null)"))
        assertTrue(body.contains("HeardForThePhone.Does.MAYBE_COMMAND -> agentLoop.commandHeard(text, aloud, this)"))
    }

    @Test
    fun `her ears feed her mind, her live voice is her mind's voice and tells it how each line went`() {
        assertTrue(service.contains("herEars.mind = sink"))
        assertTrue(service.contains("override val hisSpeechNow = herEars.hisSpeechNow"))
        assertTrue(service.contains("override val herVoice: com.opendroid.ai.core.voice.own.HerVoice get() = textToSpeechEngine.herVoice"))
        assertTrue(service.contains("textToSpeechEngine.perceptSink = sink"))
        assertTrue(service.contains("make = { voice, hisSpeechNow -> herMindFactory.create(voice, hisSpeechNow) }"))
    }

    @Test
    fun `her ears hand his voice as sound to her mind's timeline, go by the network for it, and the engine keeps his voice, his notes and his sounds with her mind live`() {
        // As the service joins them: his voice as sound goes from her ears onto her mind's timeline, and nowhere once her mind stops.
        assertTrue(service.contains("override fun feedSound(sink: com.opendroid.ai.core.mind.SoundSink?) {\n                herEars.mindSound = sink"))
        assertTrue(service.contains("herEars.onMobileData = { com.opendroid.ai.core.mind.AndroidMindBody.networkOf(this) == com.opendroid.ai.core.mind.SelfModel.Network.MOBILE }"))
        val wiring = File(main, "core/mind/MindWiring.kt").readText()
        assertTrue(wiring.contains("ears.feedSound(her.timeline)"))
        assertEquals(2, Regex("""ears\.feedSound\(null\)""").findAll(wiring).count())
        // On the phone (the engine cannot run on the JVM): with her mind live a settled stretch is told how it sounded
        // against his usual, his voice is kept for a brain that hears, each second once, and a sound the gate cut
        // out is named as it is without her mind.
        val engine = File(main, "core/life/ears/SherpaHearing.kt").readText()
        assertTrue(engine.contains("val soundFrom = soundCursor.from(job.stretch, w).takeIf { keepClips }"))
        assertTrue(engine.contains("p.hearPiece(job, print, spells, m, now, transcribeOthers = othersMayTalk(), usual = usual, soundFrom = soundFrom)"))
        assertTrue(engine.contains("if (closing) piece.clip?.fill(0f) else listener.piece(piece)"))
        assertTrue(engine.contains("private fun handleSound(p: SherpaPipeline, clip: SoundGate.Clip) {\n            if (take != null) {"))
        val ears = File(main, "core/life/ears/HerEars.kt").readText()
        assertTrue(ears.contains("sherpa.keepClips = HeardClip.reachesHer(config)"))
        // His voice is a clip only where every second of it was his and his voiceprint takes it whole for his; never her echo.
        val pipeline = File(main, "core/life/ears/SherpaPipeline.kt").readText()
        assertTrue(pipeline.contains("val clipSpan = if (text != null && soundFrom != null) PiecePlan.soundSpan(plan, w.from, w.to, soundFrom, usable != null) else null"))
        assertTrue(pipeline.contains("val clip = clipSpan?.let { hisClip(job, it, usable) }"))
        assertTrue(pipeline.contains("judgeWindow(samples, print) == Voice.HIM"))
        assertTrue(pipeline.contains("val sound = if (w.settled && text != null) {"))
    }

    @Test
    fun `what she decides is carried out where it always was, and his voice commands still reach the phone`() {
        // Her command goes on with the words of a voice the phone could not be sure was his that she had in front of her (I3).
        assertTrue(service.contains("is com.opendroid.ai.core.mind.MindAct.Command -> agentLoop.personaStreamCommand(act.command, this, own = act.own, heardUnsure = act.outside)"))
        // Speech heard while the phone is locked is marked so by her ears.
        assertTrue(service.contains("herEars.phoneLocked = { phoneLocked() }"))
        assertTrue(service.contains("is com.opendroid.ai.core.mind.MindAct.Go -> outings.go("))
        val forPhone = service.substring(service.indexOf("private fun onEarsHeardForThePhone("))
        assertTrue(forPhone.substring(0, forPhone.indexOf("\n    }\n")).contains("agentLoop.commandHeard(text, aloud, this)"))
    }

    @Test
    fun `her clock is the phone's exact alarm, rings into a receiver only the system and the app reach, and the worker is the backstop`() {
        assertTrue(manifest.contains("android.permission.USE_EXACT_ALARM"))
        assertTrue(manifest.contains("android.permission.SCHEDULE_EXACT_ALARM\" android:maxSdkVersion=\"32\""))
        val receiver = manifest.substring(manifest.indexOf(".core.service.HerClockReceiver") - 40)
        assertTrue(receiver.substring(0, receiver.indexOf("</receiver>")).contains("android:exported=\"false\""))
        val clock = File(main, "core/service/HerClock.kt").readText()
        assertTrue(clock.contains("setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP"))
        assertTrue(clock.contains("acquire(HerClock.AWAKE_MILLIS)"))
        val worker = File(main, "core/service/OwnTimeWorker.kt").readText()
        val work = worker.substring(worker.indexOf("override suspend fun doWork()"))
        // The work is the backstop wherever her mind runs or can be started; only then is a moment had the old way.
        assertTrue(work.indexOf("if (mindRuns()) return backstop()") in 0 until work.indexOf("personaOwnTime(applicationContext)"))
        val runs = worker.substring(worker.indexOf("private suspend fun mindRuns()"))
        assertTrue(runs.indexOf("if (presence.live) return true") < runs.indexOf("OpenDroidService.start(applicationContext)"))
        // The backstop does what her sleep needs through the loop, and takes the work off when her own time is off.
        val backstop = worker.substring(worker.indexOf("private suspend fun backstop()"))
        assertTrue(backstop.contains("entryPoint().agentLoop().personaStreamBackstop(now)"))
        assertTrue(backstop.contains("arm(applicationContext, if (look?.ownTimeOn == false) null else backstopAt(now, look?.sleepAt))"))
    }

    @Test
    fun `his speech said to her counts as his talk for her own life, and a line she writes while he is away is his notification`() {
        val forPhone = service.substring(service.indexOf("private fun onEarsHeardForThePhone("))
        val body = forPhone.substring(0, forPhone.indexOf("\n    }\n"))
        // Before the checks that only his proven voice with the phone unlocked passes: talk to her is talk to her either way.
        assertTrue(body.indexOf("agentLoop.saidToHerInStream()") in 0 until body.indexOf("HeardForThePhone.decide("))
        assertTrue(service.contains("is com.opendroid.ai.core.mind.MindAct.Wrote ->\n                if (!com.opendroid.ai.core.life.ears.ChatInFront.now) showCheckInNotification(applicationContext, act.text, lastConfig?.checkInShowsText == true)"))
        val self = File(main, "core/mind/EngineMindSelf.kt").readText()
        assertTrue(self.contains("if (!line.aloud) handedOn.emit(MindAct.Wrote(line.text))"))
    }
}
