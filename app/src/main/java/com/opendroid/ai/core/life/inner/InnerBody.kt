package com.opendroid.ai.core.life.inner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager

/**
 * The phone's own body for her (1.0.21): the battery, its heat and the charger from the system's battery broadcast (which costs
 * nothing: it is sticky and the system sends it anyway), and how the phone is folded from the hinge-angle sensor where it
 * has one (a Flip has), which reports only when the angle changes. Nothing here is polled and nothing leaves the phone:
 * the numbers go to [InnerLife.phone] and are felt there ([Interoception]).
 */
object InnerBody {

    @Volatile private var started = false
    @Volatile private var fold = Interoception.Fold.UNKNOWN

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val battery = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = tell(i)
        }
        try {
            app.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { tell(it) }
        } catch (e: Exception) {
            // The battery is not felt, which is no reason to fail.
        }
        try {
            val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val hinge = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) sm?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) else null
            if (sm != null && hinge != null) {
                sm.registerListener(object : SensorEventListener {
                    override fun onSensorChanged(e: SensorEvent) {
                        fold = Interoception.foldOf(e.values.firstOrNull())
                        last?.let { tell(it) }
                    }
                    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
                }, hinge, SensorManager.SENSOR_DELAY_NORMAL)
            }
        } catch (e: Exception) {
            // The fold is not felt.
        }
    }

    @Volatile private var last: Intent? = null

    private fun tell(i: Intent) {
        last = i
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) / 10.0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (level >= 0) InnerLife.current?.phone(level * 100 / scale, charging, temp, fold)
    }
}
