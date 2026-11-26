package com.opendroid.ai.core.life.ears

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.life.phone.PhoneState

/** What the gate of her ears needs to know about the phone ([EarsGate.Input]), read when asked through [PhoneState]. */
object EarsPhone {

    data class Now(val batteryPercent: Int, val charging: Boolean, val thermalStatus: Int, val inCall: Boolean, val permitted: Boolean)

    fun read(context: Context): Now {
        val power = PhoneState.power(context)
        return Now(
            batteryPercent = power.batteryPercent,
            charging = power.charging,
            thermalStatus = power.thermalStatus,
            // Phone calls, and calls of other apps, are never listened to.
            inCall = PhoneState.inCall(context),
            permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }
}
