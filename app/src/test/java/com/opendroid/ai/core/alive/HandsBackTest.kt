package com.opendroid.ai.core.alive

import android.app.Application
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.service.BootReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

/**
 * Her accessibility service on the phone (I20): put back by the app only when an update dropped
 * it, never after his Force stop, which takes it off after the app is gone (no unbind reaches the
 * app), even when an update of the app comes after.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HandsBackTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val resolver get() = app.contentResolver
    private val component get() = HandsBack.component(app)
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))

    @Before
    fun clean() {
        app.createDeviceProtectedStorageContext().getSharedPreferences(Shelf.FILE, 0).edit().clear().commit()
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        version(10)
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Reader:$component")
        // The app's first look, and its first look at her accessibility service: on, at version 10.
        HerStart.gate(app).look()
        HandsBack.look(app)
    }

    private fun version(code: Long) {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).apply {
            longVersionCode = code
            lastUpdateTime = System.currentTimeMillis()
        }
    }

    private fun exit(reason: Int, atMillis: Long) {
        shadowOf(app.getSystemService(android.app.ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(app.packageName)
                .setReason(reason)
                .setTimestamp(atMillis)
                .setImportance(125)
                .build()
        )
    }

    private fun enabled(): String? = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)

    @Test
    fun `after his Force stop and an update of the app, her accessibility service stays off and he is told nothing`() {
        val now = System.currentTimeMillis()
        // Force stop: the app is gone, and Android takes its accessibility service off with it.
        exit(ApplicationExitInfo.REASON_USER_REQUESTED, now + 1_000L)
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Reader")
        // An hour later he installs the next build: the update's broadcast finds her asleep.
        version(11)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertTrue(HerStart.asleep(app))
        // He opens the app: her service starts and looks.
        HerStart.heCalls(app, WokeBy.OPENED_THE_APP)
        assertEquals(StartGate.Decision.GO, HerStart.mayStart(app, StartGate.Path.STICKY_RESTART))
        HandsBack.look(app)
        assertEquals("com.other/.Reader", enabled())
        assertTrue(notifications.allNotifications.isEmpty())
        assertNull(HerStart.book(app).stopsAfter(0L, null).handsBackAt)
        // And at the next update, still not: it was off at the last look.
        version(12)
        HerStart.mayStart(app, StartGate.Path.UPDATE)
        HandsBack.look(app)
        assertEquals("com.other/.Reader", enabled())
    }

    @Test
    fun `when only the update dropped it, the app puts it back and tells him so`() {
        val now = System.currentTimeMillis()
        exit(ApplicationExitInfo.REASON_PACKAGE_UPDATED, now + 1_000L)
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "com.other/.Reader")
        version(11)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals("com.other/.Reader:$component", enabled())
        assertEquals(1, Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED))
        val told = notifications.allNotifications.single()
        assertEquals(HandsBack.HIS_LINE, told.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
    }
}
