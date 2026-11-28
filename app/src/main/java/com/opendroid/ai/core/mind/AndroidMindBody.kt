package com.opendroid.ai.core.mind

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.opendroid.ai.core.life.ears.ChatInFront
import com.opendroid.ai.core.life.eyes.FoldState
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her body as the phone reports it (CONTINUOUS_PLAN §2.3, stream 5; §2.7, part 1): battery and
 * its trend, warmth, the fold, the screen, earbuds, the network, his calls, media and quiet hours.
 * Read from the platform each time, never guessed, and holding no words of anyone's.
 */
@Singleton
class AndroidMindBody @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fold: FoldState,
    private val settingsRepository: SettingsRepository,
    private val engine: PersonaEngine,
    // Her ears say by their own rule whether he is heard over her voice where it comes out now.
    private val ears: com.opendroid.ai.core.life.ears.HerEars
) : MindBody {

    private var lastBattery: Pair<Long, Int>? = null
    private var trend: SelfModel.Trend? = null

    override suspend fun now(): BodyFacts {
        val config = settingsRepository.llmConfig.first()
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val now = System.currentTimeMillis()
        if (percent != null) noteBattery(now, percent)
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val interactive = power?.isInteractive == true
        val locked = keyguard?.isKeyguardLocked != false
        val screen = when {
            !interactive -> SelfModel.Screen.OFF
            locked -> SelfModel.Screen.ON_LOCKED
            else -> SelfModel.Screen.ON_UNLOCKED
        }
        val posture = if (fold.foldable()) postureOf(fold.hingeAngle()) else SelfModel.Posture.NOT_FOLDABLE
        com.opendroid.ai.core.life.phone.Grip.folded = when (posture) {
            SelfModel.Posture.SHUT -> true
            SelfModel.Posture.OPEN, SelfModel.Posture.HALF_OPEN -> false
            else -> null
        }
        val earbuds = earbudsOf(audio)
        val network = networkOf(context)
        val earsOpen = config.personaOpenMic && engine.ownLifeIsOn(config) && (!config.personaOpenMicOnlyCharging || charging)
        val chat = ChatInFront.now
        return BodyFacts(
            body = SelfModel.Body(
                device = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" "),
                batteryPercent = percent,
                charging = charging,
                trend = trend,
                warmth = warmthOf(power),
                posture = posture,
                screen = screen,
                earbuds = earbuds,
                network = network,
                processor = headroom(cpu = true),
                graphics = headroom(cpu = false)
            ),
            screenOnUnlocked = screen == SelfModel.Screen.ON_UNLOCKED,
            openOnStand = posture == SelfModel.Posture.HALF_OPEN && interactive,
            earbudsWithSession = earbuds != SelfModel.Earbuds.NONE && earsOpen,
            chatInFront = chat && screen == SelfModel.Screen.ON_UNLOCKED,
            // Her session behind his side button (OS2) is showing: he just called her up.
            sessionOpen = com.opendroid.ai.core.assistant.HerSession.showing,
            onMobileData = network == SelfModel.Network.MOBILE,
            inCall = audio?.mode == AudioManager.MODE_IN_CALL || audio?.mode == AudioManager.MODE_IN_COMMUNICATION,
            mediaPlaying = audio?.isMusicActive == true,
            quietHours = quietHours(),
            earsOpen = earsOpen,
            hearsOverHerVoice = if (earsOpen && ears.isOpen) ears.mode.value?.hearsOverHerVoice else null,
            health = health(now, config),
            // Her ears wait for his tap: the service could not hold the microphone from where it started.
            earsWaitForHim = earsOpen && ears.status.value.why == com.opendroid.ai.core.life.ears.EarsGate.Closed.NEEDS_TAP.words
        )
    }

    /** How the phone keeps her going, as Android answers now (OS_PLAN §4.2). */
    private fun health(now: Long, config: com.opendroid.ai.data.models.LLMConfig): SelfModel.Health {
        val messages = com.opendroid.ai.core.alive.PhoneHealth.messagesPackage(context)
        return SelfModel.Health(
            stopsToday = com.opendroid.ai.core.alive.HerStart.countsSince(
                context, com.opendroid.ai.core.alive.StopBook.startOfDay(now, java.util.TimeZone.getDefault())
            ),
            unrestricted = com.opendroid.ai.core.alive.PhoneHealth.unrestricted(context),
            exactClock = com.opendroid.ai.core.alive.PhoneHealth.exactAlarms(context),
            sideKey = com.opendroid.ai.core.alive.PhoneHealth.holdsSideKey(context),
            messagesApp = messages?.let { com.opendroid.ai.core.alive.PhoneHealth.label(context, it) },
            hisAsk = true,
            // As the service's notification shows her doing: line (OpenDroidService.createNotification, HerDoing.inNotification).
            doingInNotification = config.checkInShowsText
        )
    }

    /**
     * How much room the phone's processor or graphics chip has left now (Android 16's own
     * headroom, 0 fully loaded to 100 idle), in a few bands so that a small change is not told;
     * null where the phone does not say.
     */
    private fun headroom(cpu: Boolean): SelfModel.Room? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return null
        return try {
            val health = context.getSystemService(android.os.health.SystemHealthManager::class.java) ?: return null
            val value = if (cpu) health.getCpuHeadroom(null) else health.getGpuHeadroom(null)
            SelfModel.Room.of(value)
        } catch (e: Exception) {
            null
        }
    }

    private fun noteBattery(now: Long, percent: Int) {
        val last = lastBattery
        if (last == null) {
            lastBattery = now to percent
            return
        }
        val hours = (now - last.first) / 3_600_000.0
        // A trend is read over at least ten minutes, so that one step of the gauge is not a slope.
        if (hours >= TREND_MIN_HOURS) {
            trend = SelfModel.trend(last.second, percent, hours)
            lastBattery = now to percent
        }
    }

    private fun warmthOf(power: PowerManager?): SelfModel.Warmth? {
        if (power == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return when (power.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> SelfModel.Warmth.COOL
            PowerManager.THERMAL_STATUS_LIGHT -> SelfModel.Warmth.WARM
            PowerManager.THERMAL_STATUS_MODERATE -> SelfModel.Warmth.HOT
            else -> SelfModel.Warmth.VERY_HOT
        }
    }

    private fun earbudsOf(audio: AudioManager?): SelfModel.Earbuds {
        val outputs = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        val wired = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)
        val bluetooth = buildSet {
            add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(AudioDeviceInfo.TYPE_BLE_HEADSET)
                add(AudioDeviceInfo.TYPE_BLE_SPEAKER)
            }
        }
        return when {
            outputs.any { it.type in wired } -> SelfModel.Earbuds.WIRED
            outputs.any { it.type in bluetooth } -> SelfModel.Earbuds.BLUETOOTH
            else -> SelfModel.Earbuds.NONE
        }
    }

    private fun quietHours(): Boolean {
        val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        val filter = notifications.currentInterruptionFilter
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    companion object {
        private const val TREND_MIN_HOURS = 10.0 / 60.0

        /** The network the phone is on now, as her "you, now" block names it; her ears go by it too for his voice as sound (decision 8). */
        fun networkOf(context: Context): SelfModel.Network {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return SelfModel.Network.NONE
            val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return SelfModel.Network.NONE
            return when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> SelfModel.Network.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> SelfModel.Network.MOBILE
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> SelfModel.Network.WIFI
                else -> SelfModel.Network.NONE
            }
        }

        /** How the phone stands, by its hinge: under 30° shut, up to 150° half open on a stand (Flex), else open flat. */
        fun postureOf(angle: Float?): SelfModel.Posture? = when {
            angle == null -> null
            angle < 30f -> SelfModel.Posture.SHUT
            angle <= 150f -> SelfModel.Posture.HALF_OPEN
            else -> SelfModel.Posture.OPEN
        }
    }
}
