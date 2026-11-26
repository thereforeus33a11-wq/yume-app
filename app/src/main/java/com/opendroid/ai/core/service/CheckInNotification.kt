package com.opendroid.ai.core.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat

/**
 * The notifications for what she marked for the owner in a moment of her own: a line
 * she wrote to him, and a plan of hers that waits for his yes.
 *
 * A notification is not private to the app that posts it: it can be read on the lock
 * screen, and the system hands its text to every other app with notification access (a
 * watch, a car, another assistant), which may pass it on. Her line is written from her
 * notebook and the recent talk, so unless the owner asked to see her words here the
 * notification only says that she wrote. The line itself is in the chat either way.
 * The one about a plan never says more than that there is one: what the plan is stands
 * on its card in the chat. Her thoughts are in no notification at all.
 *
 * Where her words are shown and she wrote a command for the phone with them, the phone's
 * own line about the command stands after them, on a line of its own. Her line may speak
 * of the command as done, and the notification is all the owner reads without opening the
 * chat: what the phone did must not reach him from her line alone.
 *
 * Where his settings ask him first before an outing of hers, one more notification asks
 * him to let it start: it names the kind of outing and its length, never her words.
 */
internal object CheckInNotification {

    /** What the notification says when it does not show her words. */
    fun wroteTitle(name: String): String = "$name wrote to you"

    /** All the notification says when a plan of hers waits for his yes: the phone's fact, never a plea in her name. */
    fun wantsTitle(name: String): String = "A command from $name waits for your yes in the chat"

    /**
     * Whether a plan of hers that waits for his yes, [planId], is to be announced now: the first time only. [announced]
     * holds the plans announced so far, and this adds [planId] to it. Each waiting plan is announced once, however many
     * of her moments go by while it waits, and whether or not he swiped the notification away: the phone does not ask
     * twice in her name.
     */
    fun shouldAnnounce(planId: String, announced: MutableSet<String>): Boolean = synchronized(announced) { announced.add(planId) }

    /**
     * The notification for a plan she started in a moment of her own that waits in the
     * chat for his yes. It carries the title and nothing of the plan, and is marked
     * private like the one that hides her words. It is posted once for each plan
     * ([shouldAnnounce]), never again while that plan waits.
     */
    fun buildWants(context: Context, channelId: String, name: String, open: PendingIntent?): Notification =
        NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setContentTitle(wantsTitle(name))
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()

    /**
     * What the notification shows where it shows her words. [commandMark] is the phone's
     * own line about a command she wrote with the line, or null when she wrote none. It
     * comes after her words, on a line of its own: hers are not labelled.
     */
    fun shownText(line: String, commandMark: String?): String =
        if (commandMark.isNullOrBlank()) line else "$line\n$commandMark"

    /** [name] is who wrote; it is handed in so that this file needs nothing from her own code. */
    fun build(
        context: Context,
        channelId: String,
        name: String,
        line: String,
        showText: Boolean,
        open: PendingIntent?,
        commandMark: String? = null
    ): Notification {
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setAutoCancel(true)
            .setContentIntent(open)
        if (showText) {
            val shown = shownText(line, commandMark)
            builder.setContentTitle(name)
                .setContentText(shown)
                .setStyle(NotificationCompat.BigTextStyle().bigText(shown))
        } else {
            // No text at all, so there is nothing for a lock screen or another app to
            // show; and marked private, so a lock screen set to hide content hides this too.
            builder.setContentTitle(wroteTitle(name))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        }
        return builder.build()
    }

    /**
     * What the notification says when his settings ask him first before an outing of hers:
     * what kind of outing, for how long at most, and that it is in her own space. Her
     * `go:` words are not in it. [kind] is the log's word for it ("reading", "news"). For a
     * look, [camera] is what she would look through: "the back camera", or "the front camera,
     * which faces you".
     */
    fun outingAskText(name: String, kind: String, maxMinutes: Int, waitsMinutes: Int, camera: String = ""): String {
        // A look is one frame through a camera, not an outing of minutes.
        if (kind == "looking") {
            val through = camera.ifBlank { "the phone's camera" }
            return "A look of $name's waits for your yes: one look through $through, while your screen is on. Yes or Not now, within $waitsMinutes min."
        }
        // Time on his screen: which app of his, that she only looks, and that his touch ends it.
        if (kind == "scrolling" || kind == "watching" || kind == "looking around an app") {
            val app = camera.ifBlank { "one of your apps" }
            return "Time on your screen for $name waits for your yes: up to $maxMinutes min, $app, $kind, looking only (no likes, follows, comments or messages). " +
                "Her searches and what she opens are made from your account: they show in its history and can change what it recommends to you. " +
                "It ends the moment you touch the phone. Yes or Not now, within $waitsMinutes min."
        }
        val what = when (kind) {
            "news" -> "read the news from her feeds"
            "reading" -> "read up on something"
            else -> kind
        }
        return "$name is going off to $what for up to $maxMinutes min, in her own space and not on your phone, once you say yes. " +
            "Yes or Not now, within $waitsMinutes min."
    }

    /** The buttons of the notification about an outing of hers that waits for his yes: the phone's question, never a permission slip. */
    const val YES = "Yes"
    const val NOT_NOW = "Not now"

    /**
     * The notification that asks his yes for an outing of hers, with [YES] and [NOT_NOW].
     * It goes by itself once the question is over ([timeoutMillis]).
     *
     * The question is his, and the notification shows on his lock screen too, where anyone who
     * holds the phone can tap it: [YES] asks for his unlock first (Android's own
     * [NotificationCompat.Action.Builder.setAuthenticationRequired]), so that only he answers it.
     * [NOT_NOW] needs none: an outing that does not start asks nothing of him.
     */
    fun buildOutingAsk(
        context: Context,
        channelId: String,
        text: String,
        letHer: PendingIntent,
        notNow: PendingIntent,
        open: PendingIntent?,
        timeoutMillis: Long
    ): Notification =
        NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentIntent(open)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .addAction(NotificationCompat.Action.Builder(0, YES, letHer).setAuthenticationRequired(true).build())
            .addAction(0, NOT_NOW, notNow)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(timeoutMillis)
            .build()
}
