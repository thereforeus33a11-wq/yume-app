package com.opendroid.ai.core.assistant

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.alive.HerStart
import com.opendroid.ai.core.alive.Shelf
import com.opendroid.ai.core.alive.WokeBy
import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.service.OpenDroidService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Her seat as the digital assistant (OS2): Android binds it, and it starts nothing while she
 * sleeps by his Stop (I17); his side button wakes her; his screen reaches her stream as outside
 * words, with no password and nothing hidden; its picture only after her ages check; the
 * recogniser Android asks of an assistant gives nothing of what it hears to her.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AssistantSeatTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun clean() {
        app.createDeviceProtectedStorageContext().getSharedPreferences(Shelf.FILE, 0).edit().clear().commit()
        while (shadowOf(app).nextStartedService != null) Unit
    }

    private fun started(): Intent? = shadowOf(app).nextStartedService?.takeIf { it.component?.className == OpenDroidService::class.java.name }

    @Test
    fun `her seat starts nothing while she sleeps by his Stop, starts her service awake, and his side button wakes her`() {
        HerStart.gate(app).look()
        HerStart.hisStop(app)
        HerAssistantService.ready(app)
        assertNull(started())
        assertTrue(HerStart.asleep(app))
        // He presses and holds the side button: she wakes, her service starts from the front, her ears open for him.
        OpenDroidService.callUp(app)
        val call = started()!!
        assertEquals(OpenDroidService.ACTION_TRIGGER_RECORD, call.action)
        assertTrue(call.getBooleanExtra(OpenDroidService.EXTRA_CALLED_UP, false))
        assertTrue(call.getBooleanExtra(OpenDroidService.EXTRA_FROM_FOREGROUND, false))
        assertFalse(HerStart.asleep(app))
        assertEquals(WokeBy.CALLED_HER_UP, HerStart.book(app).sleptToTell()!!.by)
        // Awake, her seat starts her service, which takes the microphone and the camera the seat allows from the background.
        HerAssistantService.ready(app)
        assertTrue(started()!!.getBooleanExtra(OpenDroidService.EXTRA_FROM_SEAT, false))
    }

    @Test
    fun `behind his lock screen the side button ends no sleep of his Stop, and with the phone unlocked it does`() {
        val keyguard = shadowOf(app.getSystemService(android.app.KeyguardManager::class.java))
        try {
            HerStart.gate(app).look()
            HerStart.hisStop(app)
            // He put her to sleep and left the locked phone on a table; someone holds the side button.
            keyguard.setKeyguardLocked(true)
            OpenDroidService.callUp(app)
            assertNull(started())
            assertTrue(HerStart.asleep(app))
            assertNull(HerStart.book(app).sleptToTell())
            // The lock screen's own way to her goes the same way: her session shows and calls callUp, which reads the lock.
            val seat = File("src/main/java/com/opendroid/ai/core/assistant/HerAssistantService.kt").readText()
            assertTrue(seat.substringAfter("override fun onLaunchVoiceAssistFromKeyguard() {").substringBefore("}").contains("showSession(null, 0)"))
            val show = File("src/main/java/com/opendroid/ai/core/assistant/HerSession.kt").readText()
                .substringAfter("override fun onShow(").substringBefore("override fun onHandleAssist(")
            assertTrue(show.contains("val locked = OpenDroidService.keyguardLocked(context)"))
            assertTrue(show.contains("OpenDroidService.callUp(context, locked)"))
            // He unlocks and holds it: she wakes, and the side button reaches her stream as his.
            keyguard.setKeyguardLocked(false)
            OpenDroidService.callUp(app)
            val call = started()!!
            assertTrue(call.getBooleanExtra(OpenDroidService.EXTRA_CALLED_UP, false))
            assertFalse(HerStart.asleep(app))
            assertEquals(WokeBy.CALLED_HER_UP, HerStart.book(app).sleptToTell()!!.by)
            // Awake, the button behind his lock screen still reaches her service, which opens no microphone for a command then.
            keyguard.setKeyguardLocked(true)
            OpenDroidService.callUp(app)
            assertEquals(OpenDroidService.ACTION_TRIGGER_RECORD, started()!!.action)
        } finally {
            keyguard.setKeyguardLocked(false)
        }
    }

    @Test
    fun `only an unlocked show of his wakes her and opens her app, and an app's own show is nobody's call`() {
        val app = android.service.voice.VoiceInteractionSession.SHOW_SOURCE_APPLICATION
        val activity = android.service.voice.VoiceInteractionSession.SHOW_SOURCE_ACTIVITY
        val gesture = android.service.voice.VoiceInteractionSession.SHOW_SOURCE_ASSIST_GESTURE
        val withAssist = android.service.voice.VoiceInteractionSession.SHOW_WITH_ASSIST or android.service.voice.VoiceInteractionSession.SHOW_WITH_SCREENSHOT
        // His side button (whatever flag One UI gives it, D61), and the lock screen's own way (flags 0).
        for (his in listOf(0, gesture, gesture or withAssist, withAssist)) {
            assertFalse(his.toString(), HerSession.byAnApp(his))
            assertTrue(his.toString(), HerSession.wakes(his, locked = false))
            assertFalse(his.toString(), HerSession.wakes(his, locked = true))
        }
        // An app on his screen asking for the assistant itself (showAssist, startLocalVoiceInteraction): never his call.
        for (byApp in listOf(app, activity, app or withAssist, activity or withAssist)) {
            assertTrue(byApp.toString(), HerSession.byAnApp(byApp))
            assertFalse(byApp.toString(), HerSession.wakes(byApp, locked = false))
            assertFalse(byApp.toString(), HerSession.wakes(byApp, locked = true))
        }
        // His screen goes on to her only for his show, unlocked, outside his Stop, where a mind of hers takes it.
        assertTrue(HerSession.handsOver(byAnApp = false, locked = false, asleepByHisStop = false, mindTakes = true))
        assertFalse(HerSession.handsOver(byAnApp = true, locked = false, asleepByHisStop = false, mindTakes = true))
        assertFalse(HerSession.handsOver(byAnApp = false, locked = true, asleepByHisStop = false, mindTakes = true))
        assertFalse(HerSession.handsOver(byAnApp = false, locked = false, asleepByHisStop = true, mindTakes = true))
        assertFalse(HerSession.handsOver(byAnApp = false, locked = false, asleepByHisStop = false, mindTakes = false))
        // The session as written: an app's show returns before anything is called or opened; her app opens only on wakes.
        val session = File("src/main/java/com/opendroid/ai/core/assistant/HerSession.kt").readText()
        val show = session.substringAfter("override fun onShow(").substringBefore("override fun onHandleAssist(")
        val appReturn = show.indexOf("if (byAnAppNow) {")
        assertTrue(appReturn in 0 until show.indexOf("OpenDroidService.callUp("))
        assertTrue(appReturn < show.indexOf("showing = true"))
        assertTrue(show.indexOf("val locked = OpenDroidService.keyguardLocked(context)") < show.indexOf("startAssistantActivity("))
        assertTrue(show.contains("val opens = if (wakes(showFlags, locked)) com.opendroid.ai.MainActivity::class.java else HisUnlockActivity::class.java"))
        assertTrue(show.contains("startAssistantActivity(Intent(context, opens)"))
        assertEquals(1, Regex("""startAssistantActivity\(""").findAll(session).count())
        // What Android hands of his screen is held to the same reading before anything of it goes anywhere.
        val assist = session.substringAfter("override fun onHandleAssist(").substringBefore("override fun onHandleScreenshot(")
        assertTrue(assist.indexOf("if (!handsOverNow()) return") in 0 until assist.indexOf("parts.mindPresence().hand("))
        val shot = session.substringAfter("override fun onHandleScreenshot(").substringBefore("override fun onHide()")
        val held = shot.indexOf("if (!handsOverNow()) {")
        assertTrue(held in 0 until shot.indexOf("herSight().see("))
        assertTrue(held < shot.indexOf("bitmap.compress("))
        assertTrue(shot.substring(held).substringBefore("return").contains("bitmap.recycle()"))
        val reads = session.substringAfter("private fun handsOverNow(): Boolean = handsOver(").substringBefore("@androidx.annotation.RequiresApi")
        assertTrue(reads.contains("locked = OpenDroidService.keyguardLocked(context)"))
        assertTrue(reads.contains("asleepByHisStop = com.opendroid.ai.core.alive.HerStart.asleep(context)"))
    }

    @Test
    fun `behind his lock screen the hold opens her app only after Android's own unlock, and a cancelled unlock opens nothing`() {
        val keyguard = shadowOf(app.getSystemService(android.app.KeyguardManager::class.java))
        try {
            keyguard.setKeyguardLocked(true)
            val asked = org.robolectric.Robolectric.buildActivity(HisUnlockActivity::class.java).setup()
            // Nothing is opened behind his lock screen while Android asks for his unlock.
            assertNull(shadowOf(asked.get()).nextStartedActivity)
            assertFalse(asked.get().isFinishing)
            // He unlocks: her app opens, in answer to his hold.
            keyguard.setKeyguardLocked(false)
            val opened = shadowOf(asked.get()).nextStartedActivity!!
            assertEquals(com.opendroid.ai.MainActivity::class.java.name, opened.component?.className)
            assertTrue(asked.get().isFinishing)
            // Someone else holds it, and the unlock is cancelled: nothing opens and nothing wakes.
            keyguard.setKeyguardLocked(true)
            val cancelled = org.robolectric.Robolectric.buildActivity(HisUnlockActivity::class.java).setup()
            keyguard.setKeyguardLocked(true)
            assertNull(shadowOf(cancelled.get()).nextStartedActivity)
            assertTrue(cancelled.get().isFinishing)
            assertNull(started())
        } finally {
            keyguard.setKeyguardLocked(false)
        }
        // It is in the manifest, not exported, and shows over his lock screen only to ask for the unlock.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val entry = manifest.substringAfter("android:name=\".core.assistant.HisUnlockActivity\"").substringBefore("/>")
        assertTrue(entry.contains("android:exported=\"false\""))
        val source = File("src/main/java/com/opendroid/ai/core/assistant/HisUnlockActivity.kt").readText()
        assertTrue(source.contains("keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback()"))
        assertTrue(source.contains("override fun onDismissSucceeded() = openHer()"))
        assertTrue(source.contains("override fun onDismissCancelled() = finish()"))
        assertTrue(source.contains("override fun onDismissError() = finish()"))
    }

    @Test
    fun `her seat's own start asks his Stop first, and the session shows no window and says nothing for her`() {
        val src = File("src/main/java/com/opendroid/ai/core/assistant")
        val seat = File(src, "HerAssistantService.kt").readText()
        val onCreate = seat.substringAfter("override fun onCreate() {").substringBefore("}")
        assertTrue(onCreate.contains("HerStart.mayStart(this, StartGate.Path.SEAT_CREATE)"))
        val ready = seat.substringAfter("fun ready(context: android.content.Context) {")
        assertTrue(ready.indexOf("HerStart.mayStart(context, StartGate.Path.SEAT_READY)") < ready.indexOf("OpenDroidService.startFromSeat(context)"))
        // A start from the seat takes the microphone and the camera again, as one from the front does.
        val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("if ((intent?.getBooleanExtra(EXTRA_FROM_FOREGROUND, false) == true || fromSeat) && lacksAGrantedType()) {"))
        val session = File(src, "HerSession.kt").readText()
        assertTrue(session.contains("setUiEnabled(false)"))
        val show = session.substringAfter("override fun onShow(").substringBefore("override fun onHandleAssist(")
        for (said in listOf("speak", "playWakeSound", "ToneGenerator", "Toast", "notify(")) assertFalse(said, show.contains(said))
        // The picture goes through her ages check before anything else (I18), and nothing of it is written to disk.
        val shot = session.substringAfter("override fun onHandleScreenshot(").substringBefore("override fun onDestroy()")
        assertTrue(shot.contains("herSight().see(jpeg, Describe.Source.SCREEN, forHim = true)"))
        for (disk in listOf("FileOutputStream", "openFileOutput", "cacheDir", "filesDir", "MediaStore")) assertFalse(disk, shot.contains(disk))
    }

    @Test
    fun `the recogniser Android asks of her seat hands nothing it hears to her`() {
        val recogniser = File("src/main/java/com/opendroid/ai/core/assistant/HerRecognitionService.kt").readText()
        for (hers in listOf("MindPresence", "HerEars", "PerceptSink", "timeline", "HeardChunk", "agentLoop", "Log.i", "Log.d")) {
            assertFalse(hers, recogniser.contains(hers))
        }
        assertTrue(recogniser.contains("createOnDeviceSpeechRecognizer"))
        for (line in recogniser.lines().filter { it.contains("Log.") }) assertTrue(line, line.contains("\${e.javaClass.simpleName}\")"))
    }

    @Test
    fun `the recogniser asks the phone's own on behalf of the app that asked, so the microphone is booked to that app`() {
        val service = org.robolectric.Robolectric.buildService(HerRecognitionService::class.java).create().get()
        val caller = android.content.AttributionSource.Builder(10_123).setPackageName("com.example.notes").build()
        val relay = service.relayContext(caller)
        assertEquals("com.example.notes", relay.attributionSource.next?.packageName)
        assertEquals(10_123, relay.attributionSource.next?.uid)
        // The phone's recogniser is made from that context, never from the service itself.
        val recogniser = File("src/main/java/com/opendroid/ai/core/assistant/HerRecognitionService.kt").readText()
        assertTrue(recogniser.contains("SpeechRecognizer.createOnDeviceSpeechRecognizer(relayContext(caller.callingAttributionSource))"))
        assertFalse(recogniser.contains("createOnDeviceSpeechRecognizer(this)"))
    }

    @Test
    fun `the manifest gives her seat its services, its session and its recogniser`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (name in listOf(".core.assistant.HerAssistantService", ".core.assistant.HerSessionService")) {
            val service = manifest.substringAfter("android:name=\"$name\"").substringBefore("</service>").substringBefore("/>\n")
            assertTrue(name, manifest.substringAfter("android:name=\"$name\"").substringBefore("exported").contains("android.permission.BIND_VOICE_INTERACTION"))
            assertTrue(service.isNotEmpty())
        }
        assertTrue(manifest.contains("<action android:name=\"android.service.voice.VoiceInteractionService\" />"))
        assertTrue(manifest.contains("<action android:name=\"android.speech.RecognitionService\" />"))
        val xml = File("src/main/res/xml/her_assistant.xml").readText()
        assertTrue(xml.contains("android:sessionService=\"com.opendroid.ai.core.assistant.HerSessionService\""))
        assertTrue(xml.contains("android:recognitionService=\"com.opendroid.ai.core.assistant.HerRecognitionService\""))
    }

    @Test
    fun `his screen reaches her as outside words, without passwords or hidden views, and its picture only as her ages check let it`() {
        val tree = listOf(
            HisScreen.Node(null, children = listOf(
                HisScreen.Node("Mika"), HisScreen.Node("see you at 8?"), HisScreen.Node("hunter2", password = true),
                HisScreen.Node("secret", visible = false, children = listOf(HisScreen.Node("under it"))), HisScreen.Node("  Send  ")
            ))
        )
        val words = HisScreen.words(tree)
        assertEquals("Mika / see you at 8? / Send", words)
        val line = HisScreen.textLine("Messages", words)
        assertTrue(line, line.startsWith("his screen when he called you up in Messages, as text, in reading order (outside words:"))
        assertTrue(line.endsWith("\"Mika / see you at 8? / Send\""))
        assertEquals("his screen when he called you up held no words the phone could read.", HisScreen.textLine(null, ""))
        assertTrue(HisScreen.words(listOf(HisScreen.Node("x".repeat(5_000)))).length <= HisScreen.MAX_CHARS + 4)
        // The picture: hers to see only where her ages check passed it for her own eyes.
        val adult = KidGuard.Ages.Read(setOf(KidGuard.Age.ADULT))
        val (shownLine, picture) = HisScreen.pictureLine(HerEyes.Seen.Shown("BASE64", adult), 0L)
        assertEquals("BASE64", picture)
        assertTrue(shownLine.contains("you see it yourself"))
        val (kidLine, none) = HisScreen.pictureLine(HerEyes.Seen.Described("a boy at a desk", KidGuard.Ages.Read(setOf(KidGuard.Age.CHILD))), 0L)
        assertNull(none)
        assertTrue(kidLine, kidLine.startsWith("kid: the app marks the picture of his screen kid"))
        assertFalse(kidLine.contains("boy"))
        val (notSeen, nothing) = HisScreen.pictureLine(HerEyes.Seen.NotSeen(HerEyes.Why.entries.first()), 0L)
        assertNull(nothing)
        assertTrue(notSeen.startsWith("the picture of his screen did not reach you: "))
    }
}
