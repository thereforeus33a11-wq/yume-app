package com.opendroid.ai.core.service

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A notification's text is handed to the lock screen and to every app with notification
 * access. Unless the owner asked for her words there, none of them may be in it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckInNotificationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val line = "the bees swarmed again. you said you would move the hive"

    private val name = "Yume"

    private fun build(showText: Boolean) =
        CheckInNotification.build(context, "persona_checkin_channel", name, line, showText, open = null)

    @Test
    fun `by default it only says that she wrote`() {
        val notification = build(showText = false)

        assertEquals("Yume wrote to you", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNull(notification.tickerText)
        assertNull(notification.publicVersion)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
        // No field of any kind carries a word of her line.
        for (key in notification.extras.keySet()) {
            @Suppress("DEPRECATION")
            val value = notification.extras.get(key)?.toString().orEmpty()
            assertFalse("$key carries her line", value.contains("bees") || value.contains("hive"))
        }
    }

    @Test
    fun `a plan of hers that waits for his yes is announced by its title alone`() {
        val notification = CheckInNotification.buildWants(context, "persona_checkin_channel", name, open = null)

        assertEquals("A command from Yume waits for your yes in the chat", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNull(notification.tickerText)
        assertNull(notification.publicVersion)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
        // The builder is handed nothing of the plan, so nothing of it can be in there.
        val source = java.io.File("src/main/java/com/opendroid/ai/core/service/CheckInNotification.kt").readText()
        assertEquals(
            "context: Context, channelId: String, name: String, open: PendingIntent?",
            source.substringAfter("fun buildWants(").substringBefore("): Notification")
        )
    }

    @Test
    fun `a plan of hers that waits is announced once, however many of her moments go by, and the work of her moment asks first`() {
        val announced = HashSet<String>()
        assertTrue(CheckInNotification.shouldAnnounce("plan-1", announced))
        // At her next moment, the same plan still waits: not again, whether or not he swiped it away.
        assertFalse(CheckInNotification.shouldAnnounce("plan-1", announced))
        assertFalse(CheckInNotification.shouldAnnounce("plan-1", announced))
        assertTrue(CheckInNotification.shouldAnnounce("plan-2", announced))
        val worker = java.io.File("src/main/java/com/opendroid/ai/core/service/OwnTimeWorker.kt").readText()
        val post = worker.indexOf("OpenDroidService.showOwnTimePlanNotification(applicationContext)")
        assertTrue(worker.indexOf("entryPoint.agentLoop().announceOwnTimePlanOnce(waiting)") in 0 until post)
        val service = java.io.File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("if (agentLoop.announceOwnTimePlanOnce(state.plan.planId)) showOwnTimePlanNotification(applicationContext)"))
    }

    @Test
    fun `an outing that waits for his yes is the phone's question, with Yes and Not now, and no plea in her name`() {
        val text = CheckInNotification.outingAskText("Yume", "reading", 20, 10)
        assertEquals(
            "Yume is going off to read up on something for up to 20 min, in her own space and not on your phone, once you say yes. Yes or Not now, within 10 min.",
            text
        )
        for (kind in listOf("reading", "news", "looking", "scrolling")) assertFalse(kind, CheckInNotification.outingAskText("Yume", kind, 20, 10).contains("wants"))
        assertEquals("Yes", CheckInNotification.YES)
        assertEquals("Not now", CheckInNotification.NOT_NOW)
        val source = java.io.File("src/main/java/com/opendroid/ai/core/service/CheckInNotification.kt").readText()
        assertFalse(source.contains("\"Let her\""))
    }

    @Test
    fun `Yes to an outing asks for his unlock first, so a hand on his locked phone does not answer his question`() {
        val intent = { action: String ->
            android.app.PendingIntent.getService(
                context, 0, android.content.Intent(action), android.app.PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = CheckInNotification.buildOutingAsk(
            context, "persona_checkin_channel", "Yume is going off to read up on something", intent("yes"), intent("no"),
            open = null, timeoutMillis = 60_000L
        )
        val yes = notification.actions.single { it.title.toString() == CheckInNotification.YES }
        assertTrue(yes.isAuthenticationRequired)
        // Not now starts nothing: it is no answer that needs him.
        val notNow = notification.actions.single { it.title.toString() == CheckInNotification.NOT_NOW }
        assertFalse(notNow.isAuthenticationRequired)
    }

    @Test
    fun `her words are shown when the owner switched that on`() {
        val notification = build(showText = true)

        assertEquals(name, notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(line, notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(line, notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    @Test
    fun `where her words are shown and she wrote a command with them, the phone's own line stands after hers`() {
        val herLine = "turned your alarm off, sleep in"
        val mark = "The phone: the command with this line was not run. See the chat."
        val notification = CheckInNotification.build(
            context, "persona_checkin_channel", name, herLine, showText = true, open = null, commandMark = mark
        )

        // After her words, on a line of its own: her words carry no label of the phone's.
        val shown = "$herLine\n$mark"
        assertEquals(shown, notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(shown, notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
        assertEquals(name, notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        // With no command of hers there is nothing to add, and her line is shown as she wrote it.
        assertEquals(herLine, CheckInNotification.shownText(herLine, null))
        assertEquals(herLine, CheckInNotification.shownText(herLine, " "))

        // A notification that hides her words says nothing about a command either: it shows nothing of hers at all.
        val hidden = CheckInNotification.build(
            context, "persona_checkin_channel", name, herLine, showText = false, open = null, commandMark = mark
        )
        assertEquals("Yume wrote to you", hidden.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(hidden.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(hidden.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
    }
}
