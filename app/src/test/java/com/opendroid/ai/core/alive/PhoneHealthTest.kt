package com.opendroid.ai.core.alive

import android.app.ActivityManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * What "Her setup" reads of the phone is read through Android's public answers only (I20): whether
 * the app may run in the background comes from [ActivityManager.isBackgroundRestricted], never from
 * an app-op name that is not in the SDK.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneHealthTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `whether she may run in the background is Android's own public answer`() {
        val am = shadowOf(app.getSystemService(ActivityManager::class.java))
        am.setBackgroundRestricted(true)
        assertEquals(false, PhoneHealth.runsInBackground(app))
        am.setBackgroundRestricted(false)
        assertEquals(true, PhoneHealth.runsInBackground(app))
    }

    @Test
    fun `the setup screen reads no app-op by a name the SDK does not give`() {
        val model = File("src/main/java/com/opendroid/ai/ui/viewmodel/HerPhoneViewModel.kt").readText()
        // Every app-op it reads is one of AppOpsManager's own OPSTR_ names; no "android:..." string of its own.
        assertFalse(Regex(""""android:[a-z_]+"""").containsMatchIn(model))
        assertFalse(model.contains("RUN_ANY_IN_BACKGROUND"))
        for (op in Regex("""AppOpsManager\.(OPSTR_\w+)""").findAll(model).map { it.groupValues[1] }) {
            assertTrue(op, android.app.AppOpsManager::class.java.fields.any { it.name == op })
        }
        // The second grant of his session is read as Android answers it.
        assertTrue(model.contains("PhoneHealth.runsInBackground(context)"))
    }
}
