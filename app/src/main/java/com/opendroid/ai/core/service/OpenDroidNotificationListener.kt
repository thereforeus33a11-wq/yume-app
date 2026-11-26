package com.opendroid.ai.core.service

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.opendroid.ai.core.agent.DISCORD_PACKAGES
import com.opendroid.ai.core.agent.SMS_PACKAGES
import com.opendroid.ai.core.agent.TELEGRAM_PACKAGES
import com.opendroid.ai.core.agent.WHATSAPP_PACKAGES
import com.opendroid.ai.core.memory.NotificationIntelligence
import com.opendroid.ai.data.db.dao.NotificationDao
import com.opendroid.ai.data.db.entities.NotificationEntity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Listens for all system notifications, saves them to the database and triggers pattern
 * analysis. It answers nothing: this build has no auto-reply, so no message that comes in
 * is replied to, whoever sent it and whatever the saved auto-reply switches say.
 */
@AndroidEntryPoint
class OpenDroidNotificationListener : NotificationListenerService() {

    @Inject lateinit var notificationDao: NotificationDao
    @Inject lateinit var notificationIntelligence: NotificationIntelligence

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val TAG = "NotifListener"
        private const val OWN_PACKAGE = "com.opendroid.ai"

        private val EMAIL_PACKAGES = setOf(
            "com.google.android.gm",
            "com.microsoft.office.outlook",
            "com.yahoo.mobile.client.android.mail"
        )

        @Volatile
        private var instance: OpenDroidNotificationListener? = null

        fun getInstance(): OpenDroidNotificationListener? = instance
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.d(TAG, "Notification listener connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        HisNotifications.forget()
        Log.d(TAG, "Notification listener disconnected")
        // The system unbinds the listener when access is revoked, so stop feeding the prompt
        // patterns learned while it was granted. A rebind relearns them from the stored history.
        // NonCancellable: onDestroy cancels serviceScope right after this.
        serviceScope.launch(NonCancellable) {
            notificationIntelligence.clearLearnedPatterns()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return

        // Skip our own notifications
        // Compare with the real package id as well: the constant is the code namespace, which
        // an installed build never has, so the app's own notifications were being recorded.
        if (sbn.packageName == OWN_PACKAGE || sbn.packageName == packageName) return

        // Skip ongoing/system notifications (progress bars, media controls, etc.)
        val notification = sbn.notification ?: return
        if (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return

        // While her mind runs, it reaches her once, as something she may take up or let pass (OS2, J): under its app's
        // name, held so that she can answer or clear it, its words only where her brain's route may carry other people's.
        // Nothing here answers it, and it brings no beat of hers forward.
        com.opendroid.ai.core.mind.NotificationSense.appName(
            sbn.packageName, setOf(OWN_PACKAGE, packageName), getAppName(sbn.packageName), notification.flags
        )?.let { app -> serviceScope.launch { HisNotifications.toHer(applicationContext, sbn, app) } }

        serviceScope.launch {
            try {
                val entity = parseNotification(sbn)
                if (entity != null) {
                    notificationDao.insertNotification(entity)
                    // Who wrote and what they wrote stay out of the log: package and length only.
                    Log.d(TAG, "Saved notification from ${sbn.packageName} (${entity.text.length} chars)")

                    // Trigger pattern analysis periodically
                    notificationIntelligence.analyzeIfNeeded()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to process notification: ${e.message}")
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Gone from his phone: gone from what she can answer or clear.
        sbn?.let(HisNotifications::removed)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        instance = null
    }

    /**
     * Parse a StatusBarNotification into our database entity.
     */
    private fun parseNotification(sbn: StatusBarNotification): NotificationEntity? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: ""

        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: ""

        // Skip empty notifications
        if (title.isBlank() && text.isBlank()) return null

        val appName = getAppName(sbn.packageName)
        val category = classifyNotification(sbn)
        val contactName = extractContactName(sbn, title)
        val senderEmail = if (category == "EMAIL") extractSenderEmail(sbn, title) else null

        return NotificationEntity(
            packageName = sbn.packageName,
            appName = appName,
            title = title,
            text = text,
            timestamp = sbn.postTime,
            category = category,
            contactName = contactName,
            senderEmail = senderEmail
        )
    }

    /**
     * Get human-readable app name from package name.
     */
    private fun getAppName(packageName: String): String {
        return try {
            val pm = applicationContext.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName.substringAfterLast('.')
        }
    }

    /**
     * Classify notification type based on package and category.
     */
    private fun classifyNotification(sbn: StatusBarNotification): String {
        val pkg = sbn.packageName
        return when {
            WHATSAPP_PACKAGES.contains(pkg) -> "MESSAGE"
            SMS_PACKAGES.contains(pkg) -> "MESSAGE"
            EMAIL_PACKAGES.contains(pkg) -> "EMAIL"
            sbn.notification?.category == Notification.CATEGORY_MESSAGE -> "MESSAGE"
            sbn.notification?.category == Notification.CATEGORY_EMAIL -> "EMAIL"
            sbn.notification?.category == Notification.CATEGORY_SOCIAL -> "SOCIAL"
            sbn.notification?.category == Notification.CATEGORY_SYSTEM -> "SYSTEM"
            else -> "OTHER"
        }
    }

    /**
     * Extract the sender/contact name from notification.
     */
    private fun extractContactName(sbn: StatusBarNotification, title: String): String? {
        val extras = sbn.notification?.extras ?: return title.ifBlank { null }

        // Try messaging-style person
        val messagingPerson = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        if (!messagingPerson.isNullOrBlank()) return messagingPerson

        // For WhatsApp, the title is usually the contact name
        if (WHATSAPP_PACKAGES.contains(sbn.packageName) ||
            TELEGRAM_PACKAGES.contains(sbn.packageName) ||
            DISCORD_PACKAGES.contains(sbn.packageName)) {
            return title.ifBlank { null }
        }

        // For SMS, title is the contact/number
        if (SMS_PACKAGES.contains(sbn.packageName)) {
            return title.ifBlank { null }
        }

        // For email, try to extract sender
        if (EMAIL_PACKAGES.contains(sbn.packageName)) {
            return title.ifBlank { null }
        }

        return title.ifBlank { null }
    }

    /**
     * Extract sender email address from email notification extras.
     * Gmail includes the sender email in various extras; Outlook typically
     * includes it in the title as "Name <email@example.com>".
     */
    private fun extractSenderEmail(sbn: StatusBarNotification, title: String): String? {
        val extras = sbn.notification?.extras ?: return null
        val emailRegex = Regex("[a-zA-Z0-9._%+\\-]+@[a-zA-Z0-9.\\-]+\\.[a-zA-Z]{2,}")

        // 1. Check android.subText / android.infoText — Gmail puts account email here
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        if (!subText.isNullOrBlank()) {
            emailRegex.find(subText)?.value?.let { return it }
        }
        val infoText = extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()
        if (!infoText.isNullOrBlank()) {
            emailRegex.find(infoText)?.value?.let { return it }
        }

        // 2. Check the big text (full email body often starts with "From: ...")
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        if (!bigText.isNullOrBlank()) {
            // Look for "From: ... <email>" pattern in the body
            val fromMatch = Regex("(?i)from:?\\s*.*?([a-zA-Z0-9._%+\\-]+@[a-zA-Z0-9.\\-]+\\.[a-zA-Z]{2,})").find(bigText)
            fromMatch?.groupValues?.get(1)?.let { return it }
        }

        // 3. Check the title — Outlook often uses "Name <email@example.com>" format
        emailRegex.find(title)?.value?.let { return it }

        // 4. Check EXTRA_PEOPLE_LIST (API 28+)
        try {
            @Suppress("DEPRECATION")
            val people = extras.getStringArray(Notification.EXTRA_PEOPLE)
            people?.forEach { person ->
                if (person.startsWith("mailto:")) {
                    return person.removePrefix("mailto:")
                }
                emailRegex.find(person)?.value?.let { return it }
            }
        } catch (_: Exception) {}

        return null
    }
}
