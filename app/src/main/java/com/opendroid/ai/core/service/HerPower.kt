package com.opendroid.ai.core.service

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.PowerManager
import android.provider.Settings

/**
 * Whether Android may freeze her, and the wake lock her own work is done under.
 *
 * A phone that optimises the battery stops her service the moment the screen goes off, and
 * nothing of hers runs until he opens the app again: no beat, no moment, no pass, no night.
 * That is a setting, not a bug in her, and she is the one who has to be let out of it.
 */
object HerPower {

    /** True when this app is already exempt: her work then runs with the screen off. */
    fun isExempt(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** The system dialog that asks for the exemption, or null when it is already given. */
    @android.annotation.SuppressLint("BatteryLife")
    fun exemptionRequest(context: Context): Intent? =
        if (isExempt(context)) {
            null
        } else {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData("package:${context.packageName}".toUri())
        }

    /**
     * A wake lock for her own work, taken again at every look of the service while she is
     * busy so the limit starts over. One lock and not a count: a path that ends without
     * giving it back cannot keep the phone awake past its cap.
     */
    class Awake(private val context: Context) {

        private val lock: PowerManager.WakeLock? =
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
                ?.apply { setReferenceCounted(false) }

        fun take(millis: Long) {
            try {
                lock?.acquire(millis)
            } catch (e: Exception) {
                // A refused lock costs her the guarantee, never the work.
            }
        }

        fun giveBack() {
            try {
                if (lock?.isHeld == true) lock.release()
            } catch (e: Exception) {
                // Gone by its own limit already.
            }
        }

        companion object {
            private const val TAG = "opendroid:her-own-work"

            /** The longest her own work may keep the phone awake. A beat is minutes, not an hour. */
            internal const val CAP_MILLIS = 5 * 60_000L
        }
    }
}
