package com.opendroid.ai.core.life.phone

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.life.ears.EarsPhone
import com.opendroid.ai.data.db.MigrationTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The one reader of the phone's battery, heat and calls, behind her ears, her camera, her
 * outings and her time on his screen: they all read the phone alike now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PhoneStateTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Suppress("DEPRECATION")
    private fun battery(level: Int, status: Int, plugged: Int) {
        context.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, level)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_STATUS, status)
                .putExtra(BatteryManager.EXTRA_PLUGGED, plugged)
        )
    }

    @Test
    fun `a phone on its charger counts as charging, also while it holds charging back`() {
        battery(12, BatteryManager.BATTERY_STATUS_NOT_CHARGING, BatteryManager.BATTERY_PLUGGED_AC)
        assertEquals(PhoneState.Power(12, charging = true, thermalStatus = 0), PhoneState.power(context))
        // Her ears read it the same way as her outings now.
        assertTrue(EarsPhone.read(context).charging)
        battery(12, BatteryManager.BATTERY_STATUS_DISCHARGING, 0)
        assertFalse(PhoneState.power(context).charging)
        battery(100, BatteryManager.BATTERY_STATUS_FULL, 0)
        assertTrue(PhoneState.power(context).charging)
    }

    @Test
    fun `a call of any app is a call`() {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.mode = AudioManager.MODE_NORMAL
        assertFalse(PhoneState.inCall(context))
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        assertTrue(PhoneState.inCall(context))
        audio.mode = AudioManager.MODE_NORMAL
    }

    @Test
    fun `no other copy of the reader is left`() {
        val main = File("src/main/java/com/opendroid/ai/core/life")
        for (path in listOf("ears/EarsPhone.kt", "eyes/HerCamera.kt", "OutingHost.kt", "phone/HisScreen.kt")) {
            val text = File(main, path).readText()
            assertFalse(path, text.contains("ACTION_BATTERY_CHANGED"))
            assertFalse(path, text.contains("callState"))
            assertFalse(path, text.contains("isKeyguardLocked"))
        }
    }
}
