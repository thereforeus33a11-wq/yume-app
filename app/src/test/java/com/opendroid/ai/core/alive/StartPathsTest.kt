package com.opendroid.ai.core.alive

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.service.BootReceiver
import com.opendroid.ai.core.service.HerClock
import com.opendroid.ai.core.service.HerClockReceiver
import com.opendroid.ai.core.service.Heartbeat
import com.opendroid.ai.core.service.OpenDroidService
import com.opendroid.ai.core.service.OwnTimeWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager
import java.io.File

/**
 * His Stop is checked first on every start path (I17, OS_PLAN §4.2): while she sleeps by it, a
 * boot, an update, a ring of her clock or of her heartbeat, a change of the phone's clock, the
 * backstop of her own time and her service's own start start nothing, and nothing sets her
 * heartbeat again. Each path is run for real on the JVM, and each also once awake, to show it
 * does start her then.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StartPathsTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))

    @Before
    fun clean() {
        app.createDeviceProtectedStorageContext().getSharedPreferences(Shelf.FILE, 0).edit().clear().commit()
        while (shadowOf(app).nextStartedService != null) Unit
    }

    private fun asleep() {
        HerStart.gate(app).look()
        HerStart.hisStop(app)
        assertTrue(HerStart.asleep(app))
    }

    private fun startedHerService(): Boolean {
        val started = shadowOf(app).nextStartedService ?: return false
        return started.component?.className == OpenDroidService::class.java.name
    }

    @Test
    fun `a boot and an update start nothing while she sleeps by his Stop, and start her service awake`() {
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            clean()
            asleep()
            BootReceiver().onReceive(app, Intent(action))
            assertFalse(action, startedHerService())
            assertNull(action, alarms.nextScheduledAlarm)
            // Awake, the same broadcast starts her service and sets her heartbeat.
            HerStart.heCalls(app, WokeBy.OPENED_THE_APP)
            BootReceiver().onReceive(app, Intent(action))
            assertTrue(action, startedHerService())
            assertNotNull(action, alarms.nextScheduledAlarm)
        }
    }

    @Test
    fun `a ring of her clock, of her heartbeat, or a change of the phone's clock start nothing while she sleeps, and take her alarms off`() {
        for (action in listOf(HerClock.ACTION_RING, Heartbeat.ACTION, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) {
            clean()
            Heartbeat.arm(app)
            asleep()
            // Her mind's door is never reached while she sleeps: this application has none, and the receiver would fail on it.
            HerClockReceiver().onReceive(app, Intent(action))
            assertFalse(action, startedHerService())
            assertNull(action, alarms.nextScheduledAlarm)
        }
        // Awake, her heartbeat starts her service when it is gone, and is set again.
        clean()
        HerClockReceiver().onReceive(app, Intent(Heartbeat.ACTION))
        assertTrue(startedHerService())
        assertNotNull(alarms.nextScheduledAlarm)
    }

    @Test
    fun `her heartbeat is one exact alarm a quarter of an hour ahead, allowed while the phone dozes`() {
        val before = System.currentTimeMillis()
        Heartbeat.arm(app, before)
        val alarm = alarms.nextScheduledAlarm!!
        assertEquals(before + Heartbeat.EVERY_MILLIS, alarm.triggerAtMs)
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertTrue(alarm.isAllowWhileIdle)
        Heartbeat.off(app)
        assertNull(alarms.nextScheduledAlarm)
    }

    @Test
    fun `her heartbeat follows her clock - set hours off, nothing of it rings before her clock does, and off it is a quarter of an hour`() {
        val heartbeat = Heartbeat.intent(app)
        fun heartbeatAt(): Long? = alarms.scheduledAlarms.singleOrNull { it.operation == heartbeat }?.triggerAtMs
        val clock = HerClock(app)
        try {
            Heartbeat.arm(app)
            // She lies down at 23:00 and her mind sets her clock for her waking at 07:00.
            val now = System.currentTimeMillis()
            val waking = now + 8 * 3_600_000L
            clock.set(waking)
            assertTrue(heartbeatAt()!! >= waking)
            assertEquals(waking + Heartbeat.EVERY_MILLIS, heartbeatAt())
            // Her service's own push while it runs keeps it there.
            Heartbeat.arm(app, now + Heartbeat.PUSH_EVERY_MILLIS)
            assertEquals(waking + Heartbeat.EVERY_MILLIS, heartbeatAt())
            // Her clock near, or off: a quarter of an hour from now, as before.
            val soon = System.currentTimeMillis()
            clock.set(soon + 5 * 60_000L)
            assertTrue(heartbeatAt()!! <= System.currentTimeMillis() + Heartbeat.EVERY_MILLIS)
            assertTrue(heartbeatAt()!! >= soon + Heartbeat.EVERY_MILLIS)
            clock.set(waking)
            val off = System.currentTimeMillis()
            clock.set(null)
            assertTrue(heartbeatAt()!! in off + Heartbeat.EVERY_MILLIS..System.currentTimeMillis() + Heartbeat.EVERY_MILLIS)
            // After his Stop her heartbeat is off, and her clock taken off as her mind stops sets nothing (I17).
            clock.set(waking)
            OpenDroidService.putHerToSleep(app)
            clock.set(null)
            assertNull(heartbeatAt())
            // The rule itself, as the phone's clock reads it.
            assertEquals(1_000L + Heartbeat.EVERY_MILLIS, Heartbeat.nextAt(1_000L, null))
            assertEquals(1_000L + Heartbeat.EVERY_MILLIS, Heartbeat.nextAt(1_000L, 1_000L + Heartbeat.EVERY_MILLIS))
            assertEquals(9_000_000L + Heartbeat.EVERY_MILLIS, Heartbeat.nextAt(1_000L, 9_000_000L))
        } finally {
            clock.set(null)
            Heartbeat.off(app)
        }
    }

    @Test
    fun `her service's start from the background starts nothing while she sleeps, and his opening the app wakes her`() {
        asleep()
        OpenDroidService.start(app)
        assertFalse(startedHerService())
        assertTrue(HerStart.asleep(app))
        // A start from the front that is not his opening the app (a screen of the app resuming) starts nothing either.
        OpenDroidService.start(app, fromForeground = true)
        assertFalse(startedHerService())
        assertTrue(HerStart.asleep(app))
        // He opens her app (HisOpening): that wakes her.
        OpenDroidService.start(app, fromForeground = true, by = WokeBy.OPENED_THE_APP)
        assertTrue(startedHerService())
        assertFalse(HerStart.asleep(app))
        assertEquals(WokeBy.OPENED_THE_APP, HerStart.book(app).sleptToTell()!!.by)
        // Awake, a start from the background starts her service.
        OpenDroidService.start(app)
        assertTrue(startedHerService())
    }

    @Test
    fun `the backstop of her own time may do nothing while she sleeps`() {
        assertTrue(OwnTimeWorker.mayRun(app))
        asleep()
        assertFalse(OwnTimeWorker.mayRun(app))
        // And it is the first thing the work asks.
        val work = File("src/main/java/com/opendroid/ai/core/service/OwnTimeWorker.kt").readText()
        val doWork = work.substring(work.indexOf("override suspend fun doWork(): Result {"))
        val body = doWork.lines().drop(1).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }
        assertEquals("if (!mayRun(applicationContext)) return Result.success()", body.first())
    }

    @Test
    fun `her Stop in the app puts her to sleep and takes her heartbeat off`() {
        Heartbeat.arm(app)
        OpenDroidService.putHerToSleep(app)
        assertTrue(HerStart.asleep(app))
        assertNull(alarms.nextScheduledAlarm)
        assertEquals(SleepHow.IN_THE_APP, HerStart.book(app).let { it.wake(System.currentTimeMillis(), WokeBy.OPENED_THE_APP)!!.how })
    }

    @Test
    fun `a stop Android gives as asked for by him puts her to sleep on the next start path`() {
        val am = shadowOf(app.getSystemService(android.app.ActivityManager::class.java))
        HerStart.gate(app).look()
        am.addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(app.packageName)
                .setReason(android.app.ApplicationExitInfo.REASON_USER_REQUESTED)
                .setTimestamp(System.currentTimeMillis() + 1_000L)
                .setImportance(125)
                .build()
        )
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(startedHerService())
        assertTrue(HerStart.asleep(app))
    }

    @Test
    fun `on his Android a stop he asked for a minute before an update is his, and the update's broadcast starts nothing`() {
        val am = shadowOf(app.getSystemService(android.app.ActivityManager::class.java))
        HerStart.gate(app).look()
        val now = System.currentTimeMillis()
        // Force stop, then the next build installed a minute later.
        am.addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(app.packageName)
                .setReason(android.app.ApplicationExitInfo.REASON_USER_REQUESTED)
                .setTimestamp(now + 1_000L)
                .setImportance(125)
                .build()
        )
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).lastUpdateTime = now + 61_000L
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(startedHerService())
        assertNull(alarms.nextScheduledAlarm)
        assertTrue(HerStart.asleep(app))
        assertEquals(now + 1_000L, HerStart.book(app).asleepSince())
    }

    @Test
    fun `her service checks his Stop first in its own start, before any foreground service, microphone or beat`() {
        val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        val onCreate = service.substring(service.indexOf("override fun onCreate() {"))
        val gate = onCreate.indexOf("HerStart.mayStart(this, com.opendroid.ai.core.alive.StartGate.Path.STICKY_RESTART)")
        assertTrue(gate > 0)
        assertTrue(gate < onCreate.indexOf("startForegroundCompat("))
        assertTrue(gate < onCreate.indexOf("herEars.startUp()"))
        assertTrue(gate < onCreate.indexOf("makeMindWiring()"))
        assertTrue(onCreate.substring(gate, onCreate.indexOf("createNotificationChannel()")).contains("asleepAtStart = true\n            return"))
        // A start command finds her asleep before anything else, and goes.
        val command = service.substring(service.indexOf("override fun onStartCommand("))
        assertTrue(command.indexOf("if (asleepAtStart)") < command.indexOf("ACTION_STOP_OUTING"))
        // The one switch of her mind reads his Stop too.
        assertTrue(service.contains("mindSwitch?.mayRun = { !com.opendroid.ai.core.alive.HerStart.book(applicationContext).asleep() }"))
    }
}
