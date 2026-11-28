package com.opendroid.ai.core.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.opendroid.ai.core.alive.HerStart
import com.opendroid.ai.core.alive.StartGate
import com.opendroid.ai.core.mind.Clock
import com.opendroid.ai.core.mind.MindAlarm
import com.opendroid.ai.core.mind.MindPresence
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her clock (ALIVE_PLAN 1.7, CONTINUOUS_PLAN Phase 1): the phone's own exact alarm, so that her
 * next beat of her own time, or her waking, comes at its time while the phone dozes. Her mind
 * ([com.opendroid.ai.core.mind.HerMind]) sets it to the time her next NEAR or ALONE beat is due
 * and takes it off when nothing of hers is far off. When it rings ([HerClockReceiver]) the phone
 * is kept awake for a short while under a time-limited partial wake lock, and her mind is woken
 * with a [Clock] percept: its own timer may have stood still while the phone slept. Her mind's
 * own rules start the beat; the clock decides nothing.
 *
 * The alarm is exact (`setExactAndAllowWhileIdle`, RTC_WAKEUP) where the app may set one
 * (`USE_EXACT_ALARM`, granted at install; `SCHEDULE_EXACT_ALARM` on Android 12), and inexact but
 * still allowed while idle where it may not. Android lets an app's while-idle alarms ring only
 * every few minutes in deep Doze, which her gaps of a minute or more fit (D46 measures it).
 * [OwnTimeWorker] stays only as a backstop.
 */
@Singleton
class HerClock @Inject constructor(@ApplicationContext private val context: Context) : MindAlarm {

    override fun set(atMillis: Long?) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val ring = ringIntent(context)
        val now = System.currentTimeMillis()
        // Her heartbeat follows her clock: set far off, her clock's own ring is the look in on her service.
        Heartbeat.herClockSet(context, atMillis, now)
        when (val how = How.of(atMillis, now, exactAllowed(alarms))) {
            How.Off -> alarms.cancel(ring)
            is How.Exact -> try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, how.atMillis, ring)
            } catch (e: SecurityException) {
                // The exact alarm was taken from the app after all: the inexact one is the fallback.
                Log.w(TAG, "Her clock rings inexactly: ${e.javaClass.simpleName}")
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, how.atMillis, ring)
            }
            is How.Inexact -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, how.atMillis, ring)
        }
    }

    private fun exactAllowed(alarms: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    /** How the alarm is set for a wanted time: pure, so that it is tested on the JVM. */
    sealed class How {
        /** Nothing is wanted: the alarm is taken off. */
        object Off : How()

        data class Exact(val atMillis: Long) : How()

        data class Inexact(val atMillis: Long) : How()

        companion object {
            /** A time that has passed rings at once, never in the past. */
            fun of(atMillis: Long?, nowMillis: Long, exactAllowed: Boolean): How {
                val at = atMillis?.coerceAtLeast(nowMillis) ?: return Off
                return if (exactAllowed) Exact(at) else Inexact(at)
            }
        }
    }

    companion object {
        private const val TAG = "HerClock"

        /** The action of her clock's ring. */
        const val ACTION_RING = "com.opendroid.ai.HER_CLOCK_RING"

        /** How long a ring keeps the phone awake: a beat's round trip, with room to spare. */
        const val AWAKE_MILLIS = 60_000L

        private const val REQUEST = 4_217

        fun ringIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST,
            Intent(context, HerClockReceiver::class.java).setAction(ACTION_RING),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}

/**
 * Where her clock rings ([HerClock]), and where a change of the phone's time or time zone is
 * heard (her mind then plans again from the new clock). Not exported: only the system and this
 * app reach it.
 */
class HerClockReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Parts {
        fun mindPresence(): MindPresence
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        val ring = Ring.of(intent?.action)
        if (ring == Ring.NONE) return
        // His Stop first (I17): while she sleeps by it, or before his first unlock, nothing of hers
        // starts and nothing wakes the phone for her again; her clock and her heartbeat are taken off.
        val decision = HerStart.mayStart(context, ring.path)
        if (decision != StartGate.Decision.GO) {
            if (decision == StartGate.Decision.ASLEEP) {
                com.opendroid.ai.core.alive.HerHealth.fail(
                    com.opendroid.ai.core.alive.HerHealth.Part.SERVICE,
                    "my alarm rang, but I am asleep by a stop that looks like yours, so I took my alarms off until you open me"
                )
            }
            Heartbeat.off(context)
            HerClock.ringIntent(context).let { (context.getSystemService(AlarmManager::class.java))?.cancel(it) }
            return
        }
        val presence by lazy { EntryPointAccessors.fromApplication(context.applicationContext, Parts::class.java).mindPresence() }
        when (ring) {
            Ring.RING -> {
                // Awake for her beat, for a short while at most, whatever comes of it.
                val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG)?.acquire(HerClock.AWAKE_MILLIS)
                // Her clock rang: her heartbeat need not wake the phone before its own time from now.
                Heartbeat.arm(context)
                if (!presence.offer(Clock(System.currentTimeMillis()))) startHerService(context)
            }
            Ring.HEARTBEAT -> {
                Heartbeat.arm(context)
                // Her service is gone (the phone closed the app, or it stopped): it is started again, as Android allows from an exact alarm.
                if (!OpenDroidService.running) startHerService(context)
            }
            Ring.TIME_CHANGED -> {
                // The phone's clock or zone changed: her heartbeat is set again from the new clock, and her mind plans again from it.
                Heartbeat.arm(context)
                presence.offer(Clock(System.currentTimeMillis()))
            }
            Ring.NONE -> Unit
        }
    }

    private fun startHerService(context: Context) {
        // No mind of hers runs in this process: the service that holds it is started, and it starts her mind.
        try {
            OpenDroidService.start(context)
        } catch (e: Exception) {
            Log.w(TAG, "Her clock could not start her service: ${e.javaClass.simpleName}")
            com.opendroid.ai.core.alive.HerHealth.fail(
                com.opendroid.ai.core.alive.HerHealth.Part.SERVICE,
                "my alarm rang but Android would not let me start my service again (${e.javaClass.simpleName}). Letting me out of battery optimisation helps."
            )
        }
    }

    /** What a broadcast to this receiver is, and the start path it is ([path]). */
    enum class Ring(val path: StartGate.Path) {
        RING(StartGate.Path.CLOCK), HEARTBEAT(StartGate.Path.HEARTBEAT), TIME_CHANGED(StartGate.Path.TIME_CHANGED), NONE(StartGate.Path.CLOCK);

        companion object {
            fun of(action: String?): Ring = when (action) {
                HerClock.ACTION_RING -> RING
                Heartbeat.ACTION -> HEARTBEAT
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> TIME_CHANGED
                else -> NONE
            }
        }
    }

    private companion object {
        const val TAG = "HerClockReceiver"
        const val WAKE_TAG = "OpenDroid:HerClock"
    }
}

/**
 * Her heartbeat (OS_PLAN §4.2, the watchdog): one exact alarm, allowed while the phone dozes,
 * that starts her service again if it is gone. It is pushed [EVERY_MILLIS] ahead whenever her
 * clock rings, her service starts or looks at her ears, the phone boots, the app is updated, or
 * the phone's clock or zone changes; so it rings only when nothing else of hers woke the phone
 * for that long. In deep Doze her service's own look at her ears stands still with the phone, so
 * only the rings move it on.
 *
 * While her clock is set further off than that (her night's sleep, a long gap of hers), the
 * heartbeat is set [EVERY_MILLIS] after her clock instead ([nextAt]): her clock's own ring starts
 * her service again if it is gone, and sets the heartbeat again. So the heartbeat wakes the phone
 * no more often than her clock does, and every quarter of an hour only while her clock is off or
 * near. While she sleeps by his Stop it is taken off, and nothing sets it until he wakes her (I17).
 */
object Heartbeat {

    /** The action of her heartbeat's ring. */
    const val ACTION = "com.opendroid.ai.HER_HEARTBEAT"

    /** How far ahead her heartbeat is set. */
    const val EVERY_MILLIS = 15 * 60_000L

    /** Her service pushes it ahead at most this often while it runs. */
    const val PUSH_EVERY_MILLIS = 5 * 60_000L

    private const val REQUEST = 4_218
    private const val TAG = "Heartbeat"

    // Her clock's time as last set in this process ([HerClock.set]; null: off), and whether the heartbeat is on
    // ([arm] since the last [off]). A process started afresh knows neither until her clock or a start sets them.
    @Volatile private var herClockAt: Long? = null
    @Volatile private var on = false

    fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST,
        Intent(context, HerClockReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /**
     * When it rings next, set at [nowMillis] with her clock at [clockAt]: [EVERY_MILLIS] from now, or [EVERY_MILLIS]
     * after her clock where that rings further off than a heartbeat would.
     */
    fun nextAt(nowMillis: Long, clockAt: Long? = null): Long =
        if (clockAt != null && clockAt > nowMillis + EVERY_MILLIS) clockAt + EVERY_MILLIS else nowMillis + EVERY_MILLIS

    /** Sets her heartbeat [EVERY_MILLIS] from now, or after her clock where it is set further off ([nextAt]), in the place of the one before. */
    fun arm(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val ring = intent(context)
        val at = nextAt(nowMillis, herClockAt)
        on = true
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        try {
            if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, ring) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, ring)
        } catch (e: SecurityException) {
            Log.w(TAG, "Her heartbeat rings inexactly: ${e.javaClass.simpleName}")
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, ring)
        }
    }

    /** Takes her heartbeat off. */
    fun off(context: Context) {
        on = false
        context.getSystemService(AlarmManager::class.java)?.cancel(intent(context))
    }

    /**
     * Her clock was set for [atMillis] (null: taken off): a heartbeat that is on is set again from it ([nextAt]). One that
     * is off stays off: her clock taken off as her mind stops after his Stop sets nothing (I17).
     */
    fun herClockSet(context: Context, atMillis: Long?, nowMillis: Long = System.currentTimeMillis()) {
        herClockAt = atMillis
        if (on) arm(context, nowMillis)
    }
}
