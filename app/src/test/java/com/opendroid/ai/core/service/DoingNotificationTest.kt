package com.opendroid.ai.core.service

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.mind.HerDoing
import com.opendroid.ai.core.mind.SelfModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Her doing: line in the app's notification (OS2): it shows while it is fresh, as she is told
 * ([SelfModel.DOING_SHOWN]), and it goes, with its Live Update and the chip of her name, the
 * moment it is two hours old, whether or not anything else of the phone changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DoingNotificationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private class Built(val text: String?, val promoted: Boolean, val chip: String?)

    private fun build(doing: String?): Built {
        val builder = NotificationCompat.Builder(context, "opendroid_channel").setSmallIcon(android.R.drawable.ic_btn_speak_now)
        OpenDroidService.withDoing(builder, doing, ears = null)
        val notification = builder.build()
        return Built(
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            NotificationCompat.isRequestPromotedOngoing(notification),
            NotificationCompat.getShortCriticalText(notification)
        )
    }

    @Test
    fun `a doing line nobody follows with anything goes from the notification, and its Live Update with it, once it is two hours old`() = runTest {
        val lines = MutableStateFlow<HerDoing.Line?>(null)
        val rebuilt = mutableListOf<Built>()
        val keeping = launch {
            HerDoing.keepFresh(lines, clock = { testScheduler.currentTime }) {
                rebuilt += build(HerDoing.inNotification(lines.value, testScheduler.currentTime, wordsShown = true))
            }
        }
        runCurrent()
        // 23:30: she writes her line, and nothing else changes overnight.
        lines.value = HerDoing.Line("lying down, dont bother", testScheduler.currentTime)
        runCurrent()
        assertEquals("lying down, dont bother", rebuilt.last().text)
        assertTrue(rebuilt.last().promoted)
        assertEquals("Yume", rebuilt.last().chip)
        val whileFresh = rebuilt.size
        advanceTimeBy(HerDoing.FRESH_MILLIS - 60_000L)
        runCurrent()
        assertEquals(whileFresh, rebuilt.size)
        // Two hours on: the notification is built again, with no line of hers and nothing promoted in her name.
        advanceTimeBy(2 * 60_000L)
        runCurrent()
        assertEquals(whileFresh + 1, rebuilt.size)
        assertNull(rebuilt.last().text)
        assertFalse(rebuilt.last().promoted)
        assertNull(rebuilt.last().chip)
        // A newer line starts its two hours again.
        lines.value = HerDoing.Line("reading", testScheduler.currentTime)
        runCurrent()
        assertEquals("reading", rebuilt.last().text)
        advanceTimeBy(HerDoing.FRESH_MILLIS + 1_000L)
        runCurrent()
        assertNull(rebuilt.last().text)
        keeping.cancel()
    }

    @Test
    fun `the service keeps the line fresh and builds the line of her in the one tested place, as she is told`() {
        val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        assertTrue(service.contains("com.opendroid.ai.core.mind.HerDoing.keepFresh { refreshNotification() }"))
        assertFalse(service.contains("HerDoing.now.collect {"))
        assertTrue(service.contains("} else if (withDoing(builder, doingLine(), earsLine())) {"))
        assertEquals(1, Regex("""setRequestPromotedOngoing\(true\)""").findAll(service).count())
        // What shows is what she is told: her words, for two hours, the chip of her name, and his lock screen.
        assertTrue(SelfModel.DOING_SHOWN.contains("for two hours after you write it"))
        assertTrue(SelfModel.DOING_SHOWN.contains("a small chip of your name at the top of his screen"))
        assertTrue(SelfModel.DOING_SHOWN.contains("on his lock screen"))
    }
}
