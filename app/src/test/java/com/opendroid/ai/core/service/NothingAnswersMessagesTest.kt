package com.opendroid.ai.core.service

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.os.Looper
import android.os.Process
import android.service.notification.StatusBarNotification
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.memory.NotificationIntelligence
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.repository.MemoryRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Auto-reply has no writer in this build: nothing answers a message for him. A message
 * that comes in is kept in the notification history and nothing else happens: no reply
 * through the notification, no SMS, no email draft, whoever sent it. No code reads the
 * auto-reply switches an earlier build saved, so they cannot change that either.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class NothingAnswersMessagesTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var database: OpenDroidDatabase
    private lateinit var listener: OpenDroidNotificationListener

    private val main = File("src/main/java/com/opendroid/ai")

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // Built and given a context, never bound: binding it needs the whole app.
        listener = Robolectric.buildService(OpenDroidNotificationListener::class.java).get()
        listener.notificationDao = database.notificationDao()
        listener.notificationIntelligence = NotificationIntelligence(
            database.notificationDao(),
            MemoryRepository(database.memoryDao(), database.taskHistoryDao(), database.macroDao())
        )
    }

    @After
    fun tearDown() {
        listener.onDestroy()
        database.close()
    }

    @Test
    fun `a message that could be answered is kept, and nothing answers it`() {
        // A WhatsApp message, an SMS and a Gmail notification from a no-reply sender, each
        // with a reply action the old auto-reply would have filled in and fired.
        listener.onNotificationPosted(messageFrom("com.whatsapp", "Aoi", "are you coming?"))
        listener.onNotificationPosted(messageFrom("com.google.android.apps.messaging", "+15551234567", "call me"))
        listener.onNotificationPosted(
            messageFrom("com.google.android.gm", "Tumblr", "Someone liked your post", "no-reply@tumblr.com")
        )

        savedRows(3)
        // Long enough for a reply with no delay to have gone out, had anything scheduled one.
        repeat(15) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        val saved = savedRows(3)

        assertEquals(setOf("com.whatsapp", "com.google.android.apps.messaging", "com.google.android.gm"), saved.map { it.packageName }.toSet())
        assertTrue(saved.none { it.isAutoReplied || it.autoReplyText != null })
        // No reply action was fired, no compose screen was opened and no SMS went out.
        assertTrue(shadowOf(context).broadcastIntents.none { it.action == REPLY_ACTION })
        assertNull(shadowOf(context).nextStartedActivity)
        val sms = shadowOf(context.getSystemService(SmsManager::class.java))
        assertNull(sms.lastSentTextMessageParams)
        assertNull(sms.lastSentMultipartTextMessageParams)
    }

    @Test
    fun `the listener holds nothing that could answer a message`() {
        // Only the history and its patterns: no engine, no dispatcher, no settings. The way into her mind is the one gate
        // a notification passes (NotificationSense, HisNotifications), which takes a percept and answers nothing.
        val injected = OpenDroidNotificationListener::class.java.declaredFields
            .filter { it.isAnnotationPresent(javax.inject.Inject::class.java) || it.name.endsWith("Dao") || it.name.endsWith("Intelligence") }
            .map { it.type.simpleName }
            .toSet()
        assertEquals(setOf("NotificationDao", "NotificationIntelligence"), injected)
        val source = File(main, "core/service/OpenDroidNotificationListener.kt").readText()
        assertFalse(source.contains("AutoReply"))
        assertFalse(source.contains("SettingsRepository"))
    }

    @Test
    fun `no code answers a message or reads the saved auto-reply switches`() {
        val sources = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(sources.size > 100)
        fun users(text: String) = sources.filter { it.readText().contains(text) }.map { it.relativeTo(main).path.replace('\\', '/') }

        // The writer and its sender are gone: the stock prompt that wrote "on behalf of" him,
        // the inline reply filled into another app's notification, and the "Re:" email draft.
        assertEquals(emptyList<String>(), users("auto-replying on behalf of"))
        // Only her own act, or his command, answers a notification through its reply button (OS2, J): the one
        // place that fills a reply in is called by the planner's REPLY_NOTIFICATION alone, never by the listener
        // or by anything that runs by itself.
        assertEquals(listOf("core/service/HisNotifications.kt"), users("RemoteInput.addResultsToIntent"))
        assertEquals(listOf("actions/NotificationActions.kt"), users("HisNotifications.reply("))
        assertFalse(File(main, "core/service/OpenDroidNotificationListener.kt").readText().contains(".reply("))
        assertEquals(emptyList<String>(), users("\"Re: "))
        for (gone in listOf("AutoReplyPrompts.kt", "AutoReplyGenerator.kt", "AutoReplyEngine.kt", "ReplyDispatcher.kt")) {
            assertTrue(gone, sources.none { it.name == gone })
        }
        // What an earlier build saved is not read at all: its switches are only turned off once.
        assertEquals(emptyList<String>(), users("autoReplyConfig"))
        assertEquals(emptyList<String>(), users("AutoReplyConfig"))
        assertEquals(emptyList<String>(), users("updateAutoReplyConfig"))
        assertEquals(emptyList<String>(), users("markAsAutoReplied"))
    }

    /** The saved rows once there are [count] of them; the listener saves on its own thread. */
    private fun savedRows(count: Int): List<com.opendroid.ai.data.db.entities.NotificationEntity> {
        val until = System.currentTimeMillis() + WAIT_MS
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val rows = runBlocking(Dispatchers.IO) { database.notificationDao().getRecentNotifications() }
            if (rows.size >= count || System.currentTimeMillis() > until) return rows
            Thread.sleep(20)
        }
    }

    private fun messageFrom(packageName: String, from: String, text: String, address: String? = null): StatusBarNotification {
        val me = Person.Builder().setName("Me").build()
        val sender = Person.Builder().setName(from).build()
        val style = NotificationCompat.MessagingStyle(me).addMessage(text, 1_000L, sender)
        val reply = PendingIntent.getBroadcast(context, 0, Intent(REPLY_ACTION), PendingIntent.FLAG_MUTABLE)
        val notification = NotificationCompat.Builder(context, "messages")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(from)
            .setContentText(text)
            .setCategory(if (address != null) Notification.CATEGORY_EMAIL else Notification.CATEGORY_MESSAGE)
            .setStyle(style)
            .addAction(
                NotificationCompat.Action.Builder(0, "Reply", reply)
                    .addRemoteInput(RemoteInput.Builder("text").build())
                    .build()
            )
            .build()
        address?.let { notification.extras.putCharSequence(Notification.EXTRA_INFO_TEXT, it) }
        // Posted now: the history keeps 30 days and drops anything older as it is saved.
        @Suppress("DEPRECATION")
        return StatusBarNotification(
            packageName, packageName, 1, from, 10_123, 0, 0,
            notification, Process.myUserHandle(), System.currentTimeMillis()
        )
    }

    private companion object {
        const val REPLY_ACTION = "com.example.REPLY"
        const val WAIT_MS = 5_000L
    }
}
