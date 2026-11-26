package com.opendroid.ai.core.alive

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.service.OpenDroidService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The app's screen as MainActivity wires it: the same two calls, from the same two places. */
class OpeningTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HisOpening.watch(this, savedInstanceState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        HisOpening.newIntent(this)
    }
}

/**
 * Only his opening the app ends a sleep of his Stop (I17): a fold or a turn of the phone, the
 * dashboard resuming under a screen he leaves, and the screen turning on again with the app on it
 * start nothing while she sleeps. Her Stop in the app takes the app off his screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HisOpeningTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun clean() {
        app.createDeviceProtectedStorageContext().getSharedPreferences(Shelf.FILE, 0).edit().clear().commit()
        HerStart.gate(app).look()
        drain()
    }

    private fun drain() {
        while (shadowOf(app).nextStartedService != null) Unit
    }

    private fun startedHerService(): Boolean {
        var started = false
        while (true) {
            val next = shadowOf(app).nextStartedService ?: break
            if (next.component?.className == OpenDroidService::class.java.name) started = true
        }
        return started
    }

    private fun screen(on: Boolean) {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(on)
    }

    @Test
    fun `a fold or a turn, and the dashboard resuming, never wake her, and his opening the app does`() {
        val shown = Robolectric.buildActivity(OpeningTestActivity::class.java).setup()
        assertTrue(startedHerService())
        // She is put to sleep while the app's screen stands.
        OpenDroidService.putHerToSleep(app)
        assertTrue(HerStart.asleep(app))
        // The dashboard's resume (Navigation's ON_RESUME hook) starts nothing.
        OpenDroidService.start(app, fromForeground = true)
        assertFalse(startedHerService())
        assertTrue(HerStart.asleep(app))
        // He unfolds his Flip: the screen is made again, with what Android saved of it.
        shown.recreate()
        assertFalse(startedHerService())
        assertTrue(HerStart.asleep(app))
        shown.pause().stop().destroy()
        // He opens the app: a screen made fresh is him, and it wakes her.
        Robolectric.buildActivity(OpeningTestActivity::class.java).setup()
        assertTrue(startedHerService())
        assertFalse(HerStart.asleep(app))
        assertEquals(WokeBy.OPENED_THE_APP, HerStart.book(app).sleptToTell()!!.by)
    }

    @Test
    fun `the screen turning on again with the app on it does not wake her, and coming back to it after leaving does`() {
        val shown = Robolectric.buildActivity(OpeningTestActivity::class.java).setup()
        drain()
        OpenDroidService.putHerToSleep(app)
        // He closes the Flip with the app on top, and later opens and unlocks it.
        screen(on = false)
        shown.pause().stop()
        screen(on = true)
        shown.restart().resume()
        assertFalse(startedHerService())
        assertTrue(HerStart.asleep(app))
        // He goes to his home screen and comes back to the app from Recents: that is him opening her.
        shown.pause().stop()
        shown.restart().resume()
        assertTrue(startedHerService())
        assertFalse(HerStart.asleep(app))
    }

    @Test
    fun `the app's screen made behind his lock screen is nobody's opening, and his first start of it unlocked is him`() {
        val keyguard = shadowOf(app.getSystemService(android.app.KeyguardManager::class.java))
        try {
            OpenDroidService.putHerToSleep(app)
            drain()
            // Android made the app's screen behind his lock screen (whoever held the phone): she sleeps on.
            keyguard.setKeyguardLocked(true)
            val shown = Robolectric.buildActivity(OpeningTestActivity::class.java).setup()
            assertFalse(startedHerService())
            assertTrue(HerStart.asleep(app))
            assertNull(HerStart.book(app).sleptToTell())
            // Still locked, it goes behind and comes back: still nobody's.
            shown.pause().stop()
            shown.restart().resume()
            assertFalse(startedHerService())
            assertTrue(HerStart.asleep(app))
            // He unlocks, and the screen starts with the phone unlocked: him opening her.
            keyguard.setKeyguardLocked(false)
            shown.pause().stop()
            shown.restart().resume()
            assertTrue(startedHerService())
            assertFalse(HerStart.asleep(app))
            assertEquals(WokeBy.OPENED_THE_APP, HerStart.book(app).sleptToTell()!!.by)
        } finally {
            keyguard.setKeyguardLocked(false)
        }
    }

    @Test
    fun `an intent of his reaching the standing screen wakes her`() {
        val shown = Robolectric.buildActivity(OpeningTestActivity::class.java).setup()
        drain()
        OpenDroidService.putHerToSleep(app)
        shown.newIntent(Intent(app, OpeningTestActivity::class.java))
        assertTrue(startedHerService())
        assertFalse(HerStart.asleep(app))
    }

    @Test
    fun `the app made again after it was put away is him coming back to it`() {
        val shown = Robolectric.buildActivity(OpeningTestActivity::class.java).setup()
        shown.pause().stop()
        drain()
        OpenDroidService.putHerToSleep(app)
        // Android made the screen again from what it saved, after the app was away (not for a fold).
        Robolectric.buildActivity(OpeningTestActivity::class.java).setup(Bundle())
        assertTrue(startedHerService())
        assertFalse(HerStart.asleep(app))
    }

    @Test
    fun `her Stop in the app takes the app off his screen, and its going starts nothing`() {
        val shown = Robolectric.buildActivity(OpeningTestActivity::class.java).setup()
        drain()
        HisOpening.putHerToSleep(shown.get())
        assertTrue(shown.get().isFinishing)
        assertTrue(HerStart.asleep(app))
        shown.pause().stop().destroy()
        assertFalse(startedHerService())
        assertTrue(HerStart.asleep(app))
    }

    @Test
    fun `MainActivity and the dashboard are wired as the test screen is, and only his opening wakes her`() {
        val main = File("src/main/java/com/opendroid/ai/MainActivity.kt").readText()
        assertTrue(main.contains("HisOpening.watch(this, savedInstanceState)"))
        assertTrue(main.contains("HisOpening.newIntent(this)"))
        assertFalse(main.contains("OpenDroidService.start("))
        // The dashboard's resume passes no waking.
        val navigation = File("src/main/java/com/opendroid/ai/ui/Navigation.kt").readText()
        assertTrue(navigation.contains("OpenDroidService.start(context, fromForeground = true)\n"))
        // The button of her Stop goes through the call that takes the app off his screen.
        val screen = File("src/main/java/com/opendroid/ai/ui/screens/HerPhoneScreens.kt").readText()
        assertTrue(screen.contains("onClick = { viewModel.putHerToSleep(context.findActivity()) }"))
        val model = File("src/main/java/com/opendroid/ai/ui/viewmodel/HerPhoneViewModel.kt").readText()
        assertTrue(model.contains("if (activity != null) HisOpening.putHerToSleep(activity) else OpenDroidService.putHerToSleep(context)"))
        // Only the openings of the app, his side button and her button wake her.
        val wakers = File("src/main/java/com/opendroid/ai").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && Regex("""WokeBy\.(OPENED_THE_APP|CALLED_HER_UP|HER_BUTTON)""").containsMatchIn(it.readText()) }
            .map { it.name }.toSet()
        assertEquals(setOf("HisOpening.kt", "OpenDroidService.kt", "OpenDroidAccessibilityService.kt", "StopBook.kt", "StopsTold.kt"), wakers)
    }
}
