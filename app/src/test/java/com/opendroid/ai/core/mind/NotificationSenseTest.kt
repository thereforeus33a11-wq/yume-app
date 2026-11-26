package com.opendroid.ai.core.mind

import android.app.Notification
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A notification of another app reaches her mind as something she perceives (HER_PRINCIPLES, "Nothing obliges her to
 * answer or react"): once, under its app's name, through one gate, its words only where her brain's route may carry other
 * people's, and no beat brought forward.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationSenseTest {

    private val own = setOf("com.opendroid.ai", "com.opendroid.ai.debug")

    @Test
    fun `a notification of another app passes one gate under its app's name, its words only where her route may carry them, and the app's own pass none`() {
        assertEquals("LINE", NotificationSense.appName("jp.naver.line.android", own, "LINE", 0))
        assertEquals("Instagram", NotificationSense.appName("com.instagram.android", own, "  Instagram \n", 0))
        assertNull(NotificationSense.appName("com.opendroid.ai.debug", own, "Yume", 0))
        assertNull(NotificationSense.appName("com.spotify.music", own, "Spotify", Notification.FLAG_ONGOING_EVENT))
        assertNull(NotificationSense.appName("com.android.vending", own, "Play Store", Notification.FLAG_FOREGROUND_SERVICE))
        assertNull(NotificationSense.appName("x.y", own, " ", 0))
        assertEquals(NotificationSense.MAX_LABEL_CHARS, NotificationSense.appName("x.y", own, "a".repeat(90), 0)!!.length)
        assertTrue(PhoneKinds.isNotification(PhoneKinds.NOTIFICATION))
        assertFalse(PhoneKinds.isNotification(PhoneKinds.UNLOCKED))
        // The listener hands it on through that one gate, once, to the one place that holds it for her, and hands the gate
        // nothing of the notification's words.
        val listener = File("src/main/java/com/opendroid/ai/core/service/OpenDroidNotificationListener.kt").readText()
        val call = listener.substringAfter("NotificationSense.appName(").substringBefore("?.let { app -> serviceScope.launch { HisNotifications.toHer(applicationContext, sbn, app) } }")
        assertEquals(1, Regex("""NotificationSense\.appName\(""").findAll(listener).count())
        assertEquals(1, Regex("""HisNotifications\.toHer\(""").findAll(listener).count())
        assertTrue(listener.contains(")?.let { app -> serviceScope.launch { HisNotifications.toHer(applicationContext, sbn, app) } }"))
        for (never in listOf("EXTRA_TEXT", "EXTRA_TITLE", "title", "text", "extras")) assertFalse(never, call.contains(never))
        for (never in listOf("mind.offer(", "PhoneEvent(", "NotificationSense.percept(")) assertFalse(never, listener.contains(never))
        // Its words go with it only where the route her brain is on may carry other people's (I3).
        val held = File("src/main/java/com/opendroid/ai/core/service/HisNotifications.kt").readText()
        assertTrue(held.contains("from = shown.from.takeIf { wordsAllowed }"))
        assertTrue(held.contains("words = shown.words.takeIf { wordsAllowed }"))
        assertTrue(held.contains("val wordsAllowed = !parts.settingsRepository().llmConfig.first().herRouteHoldsBack()"))
    }

    @Test
    fun `alone, a notification that came in is in her next beat whenever it comes, and brings none forward`() = runTest {
        val rig = MindRig(this, 1_700_000_000_000L, body = BodyFacts())
        rig.start()
        advanceTimeBy(60_000)
        rig.mind.sink.offer(Notified(rig.now(), "n1", "LINE"))
        rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.NOTIFICATION))
        advanceTimeBy(3 * 60_000)
        assertEquals("no beat brought forward", 0, rig.link.requests.size)
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS)
        assertTrue(rig.link.requests.isNotEmpty())
        assertTrue(rig.link.worlds().first(), rig.link.worlds().first().contains("the phone: a notification (n1) from LINE"))
    }
}
