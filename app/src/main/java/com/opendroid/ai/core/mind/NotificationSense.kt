package com.opendroid.ai.core.mind

import android.app.Notification

/**
 * A notification of another app, as something she perceives while her mind runs (HER_PRINCIPLES,
 * "Nothing obliges her to answer or react": a notification is something she perceives, never a
 * task). Her timeline gets that one came in and from which app, by the app's name, at its normal
 * place: it brings no beat of hers forward, and what she does with it, if anything, is hers.
 *
 * This is the one gate a notification passes on its way to her: the listener hands what passes it
 * to [com.opendroid.ai.core.service.HisNotifications] under this name, and nothing else, so each
 * notification reaches her once ([Notified]). Its words go with it only where the route her brain
 * is on may carry other people's words (I3); nothing of it is in a log or kept (I6, I8). The
 * phone's own notifications, and the ones that stay up while something runs (a download, a player,
 * a service), are not things that came in.
 */
object NotificationSense {

    /** The most of an app's name she is given. */
    const val MAX_LABEL_CHARS = 40

    /**
     * The name her timeline gives a notification posted by [packageName] under the name [label], with [flags]; null
     * for one of this app's own ([ownPackages]), for one that stays up while something runs, and for one with no name
     * to give.
     */
    fun appName(packageName: String, ownPackages: Set<String>, label: String, flags: Int): String? {
        if (packageName in ownPackages) return null
        if (flags and Notification.FLAG_ONGOING_EVENT != 0 || flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return null
        return label.replace(Regex("""\s+"""), " ").trim().take(MAX_LABEL_CHARS).trim().ifEmpty { null }
    }
}
