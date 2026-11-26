package com.opendroid.ai.core.life.phone

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/**
 * The phone as her life reads it, when asked: the battery, its heat, a call, the screen.
 * The one reader behind her ears (EarsPhone), her camera (HerCamera.phone), her outings
 * (OutingHost's power) and her time on his screen (HisScreen.phone), so that a quirk of a
 * phone is fixed once for all of them. What is decided from it lives in the pure rules
 * (EarsGate, CameraLook, OutingRules, LendRules).
 */
object PhoneState {

    /** The battery and its heat: [thermalStatus] is PowerManager's (0 where the phone cannot tell). */
    data class Power(val batteryPercent: Int, val charging: Boolean, val thermalStatus: Int)

    fun power(context: Context): Power {
        val battery = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (e: Exception) {
            null
        }
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return Power(
            batteryPercent = if (level >= 0 && scale > 0) level * 100 / scale else 100,
            // On a charger counts, also while the phone holds charging back (heat, a weak
            // charger, or a limit he set): the battery is not running down then.
            charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            thermalStatus = thermalStatus(context)
        )
    }

    private fun thermalStatus(context: Context): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.currentThermalStatus ?: 0
        } else {
            0
        }

    /**
     * Ringing, on a call, or in a call of another app's (a voice or video chat): the audio
     * mode says so for all of them, and the phone's call state too where the app may read it.
     */
    fun inCall(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audio != null && audio.mode != AudioManager.MODE_NORMAL && audio.mode != AudioManager.MODE_INVALID) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.callState?.let { it != TelephonyManager.CALL_STATE_IDLE } == true
        } catch (e: Exception) {
            false
        }
    }

    /** The screen is on. */
    fun screenOn(context: Context): Boolean = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true

    /** The phone is unlocked: no lock screen in front. */
    fun unlocked(context: Context): Boolean {
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return keyguard != null && !keyguard.isKeyguardLocked
    }
}
