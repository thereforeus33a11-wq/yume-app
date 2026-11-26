package com.opendroid.ai.core.alive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Her accessibility service on the phone ([AccessibilityKeeper]'s rule): looked at on each start
 * of hers, and put back by the app, by itself, only when an update of the app or of the phone
 * dropped it, with the grant he gave in his computer session (WRITE_SECURE_SETTINGS, [HerSetup]).
 * He is told in a notification, and she in her next stream. A service he or a security feature
 * turned off stays off: one Android let go of while the app ran, and one that went with a stop of
 * his, his Force stop above all ([StopBook.handsTurnedOff]).
 */
object HandsBack {

    private const val TAG = "HandsBack"
    private const val CHANNEL = "her_setup_channel"
    private const val NOTIFICATION_ID = 2031

    private const val LOOK_ON = "hands.on"
    private const val LOOK_VERSION = "hands.version"
    private const val LOOK_BUILD = "hands.build"
    /** What he is told when it was put back: the app did it, by itself. */
    const val HIS_LINE =
        "The update had switched Yume's accessibility service off, and the app switched it back on, as it was before the update. " +
            "To turn it off: Settings > Accessibility > Installed apps > Yume."

    /** The channel of that notification, as his notification settings show it. */
    const val CHANNEL_DESCRIPTION = "When an update dropped one of Yume's grants and the app put it back"

    /** Her accessibility service, as Android's setting names it. */
    fun component(context: Context): String =
        ComponentName(context, com.opendroid.ai.accessibility.OpenDroidAccessibilityService::class.java).flattenToString()

    /** Looks, puts it back where the rule says, and keeps this look for the next. Never throws. */
    fun look(context: Context) {
        try {
            val shelf = Shelf.of(context)
            val book = StopBook(shelf)
            val resolver = context.contentResolver
            val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            val component = component(context)
            val version = versionOf(context)
            val build = Build.FINGERPRINT.orEmpty()
            val last = shelf.long(LOOK_VERSION)?.let { v ->
                AccessibilityKeeper.Look(shelf.int(LOOK_ON) == 1, v, shelf.text(LOOK_BUILD).orEmpty(), book.handsTurnedOffSinceLook())
            }
            val mayWrite = ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            var onNow = AccessibilityKeeper.holds(enabled, component)
            if (AccessibilityKeeper.decide(last, onNow, version, build, mayWrite) == AccessibilityKeeper.Do.PUT_BACK &&
                BuilderWall.buildersMayTouch(context.packageName, null, null)
            ) {
                Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, AccessibilityKeeper.withService(enabled, component))
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                onNow = true
                book.handsPutBack(System.currentTimeMillis())
                tellHim(context)
                Log.i(TAG, "Her accessibility service was put back after an update")
            }
            shelf.edit {
                putInt(LOOK_ON, if (onNow) 1 else 0)
                put(LOOK_VERSION, version)
                putText(LOOK_BUILD, build)
                putInt(StopBook.HANDS_OFF, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Her accessibility service was not looked at: ${e.javaClass.simpleName}")
        }
    }

    /** Android let go of her accessibility service while the app ran: he or a security feature turned it off, and it stays off. */
    fun turnedOffWhileRunning(context: Context) {
        try {
            HerStart.book(context).handsTurnedOff()
        } catch (e: Exception) {
            Log.w(TAG, "That her accessibility service went off was not kept: ${e.javaClass.simpleName}")
        }
    }

    private fun versionOf(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    private fun tellHim(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Yume's setup", NotificationManager.IMPORTANCE_LOW).apply {
                description = CHANNEL_DESCRIPTION
            }
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Yume's accessibility service is back on")
            .setContentText(HIS_LINE)
            .setStyle(NotificationCompat.BigTextStyle().bigText(HIS_LINE))
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Notifications are off for the app; Her setup shows the state all the same.
        }
    }
}
