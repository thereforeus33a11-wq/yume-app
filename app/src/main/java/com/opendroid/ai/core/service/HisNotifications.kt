package com.opendroid.ai.core.service

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import com.opendroid.ai.core.agent.herRouteHoldsBack
import com.opendroid.ai.core.mind.Notified
import com.opendroid.ai.core.mind.PerceptSink
import kotlinx.coroutines.flow.first

/**
 * His phone's notifications as she perceives them (OS2, J): each one that comes is offered to her
 * stream ([Notified]) as something she may take up or let pass, and is held here, in memory only,
 * under a short name ("n3"), so that she can answer it through its reply button or clear it, as
 * she chooses or as he asks ([reply], [clear]). Nothing is written anywhere (I6); its words reach
 * her only on a route that may carry other people's words. One-time codes Android hides from her.
 */
object HisNotifications {

    /** How many are held at once: the newest. */
    const val HELD = 30

    private val held = LinkedHashMap<String, StatusBarNotification>()
    private var next = 1
    private val lock = Any()

    @dagger.hilt.EntryPoint
    @dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
    interface Parts {
        fun mindPresence(): com.opendroid.ai.core.mind.MindPresence
        fun settingsRepository(): com.opendroid.ai.data.repository.SettingsRepository
    }

    /**
     * A notification [sbn] of the app called [app] came: offered to her stream while her mind
     * runs, its words only where the route her brain is on may carry other people's. Never throws.
     */
    suspend fun toHer(context: Context, sbn: StatusBarNotification, app: String) {
        try {
            val parts = dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, Parts::class.java)
            val presence = parts.mindPresence()
            if (!presence.live) return
            val wordsAllowed = !parts.settingsRepository().llmConfig.first().herRouteHoldsBack()
            posted(sbn, app, wordsAllowed, PerceptSink { presence.offer(it) })
        } catch (e: Exception) {
            android.util.Log.w("HisNotifications", "A notification did not reach her stream: ${e.javaClass.simpleName}")
        }
    }

    /** What a posted notification is to her stream; pure but for the Android types it reads. */
    data class Shown(val from: String?, val words: String?, val canReply: Boolean)

    fun shownOf(notification: Notification): Shown {
        val extras = notification.extras ?: Bundle()
        val from = (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString()
        val words = (extras.getCharSequence(Notification.EXTRA_TEXT) ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString()
        return Shown(from?.take(MAX_FROM), words?.take(MAX_WORDS), replyAction(notification) != null)
    }

    /** [sbn] came, from the app called [app]: held, and offered to her stream ([sink]) with its words where [wordsAllowed]. */
    fun posted(sbn: StatusBarNotification, app: String, wordsAllowed: Boolean, sink: PerceptSink, nowMillis: Long = System.currentTimeMillis()) {
        val shown = shownOf(sbn.notification ?: return)
        val id = synchronized(lock) {
            held.entries.firstOrNull { it.value.key == sbn.key }?.let { held.remove(it.key) }
            val id = "n${next++}"
            held[id] = sbn
            while (held.size > HELD) held.remove(held.keys.first())
            id
        }
        sink.offer(
            Notified(
                atMillis = nowMillis,
                id = id,
                app = app,
                from = shown.from.takeIf { wordsAllowed },
                words = shown.words.takeIf { wordsAllowed },
                canReply = shown.canReply,
                withheld = !wordsAllowed && (shown.from != null || shown.words != null)
            )
        )
    }

    /** It was removed from his phone: let go here too. */
    fun removed(sbn: StatusBarNotification) {
        synchronized(lock) { held.entries.firstOrNull { it.value.key == sbn.key }?.let { held.remove(it.key) } }
    }

    fun get(id: String): StatusBarNotification? = synchronized(lock) { held[id.trim().lowercase()] }

    /** Let go of all of them (her mind stopped, or notification access was taken back). */
    fun forget() = synchronized(lock) { held.clear() }

    /** A notification's action with a reply field, if it has one. */
    fun replyAction(notification: Notification): Notification.Action? =
        notification.actions?.firstOrNull { action -> action.remoteInputs?.any { it.allowFreeFormInput } == true }

    /** Answers [id] through its reply button with [words]. False where it is gone or has none. */
    fun reply(context: Context, id: String, words: String): Boolean {
        val sbn = get(id) ?: return false
        val action = replyAction(sbn.notification) ?: return false
        val inputs = action.remoteInputs ?: return false
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, words) } }
        val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, fill, results)
        return try {
            action.actionIntent.send(context, 0, fill)
            true
        } catch (e: PendingIntent.CanceledException) {
            false
        }
    }

    /** Clears [id] from his phone. False where it is gone or the listener is not connected. */
    fun clear(id: String): Boolean {
        val sbn = get(id) ?: return false
        val listener = OpenDroidNotificationListener.getInstance() ?: return false
        listener.cancelNotification(sbn.key)
        removed(sbn)
        return true
    }

    private const val MAX_FROM = 80
    private const val MAX_WORDS = 400
}
