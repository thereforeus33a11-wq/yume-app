package com.opendroid.ai.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.agent.PlanApprovalSummary
import com.opendroid.ai.core.voice.ApprovalListenGate
import com.opendroid.ai.core.voice.ListenFor
import com.opendroid.ai.core.voice.PreferredRecognizer
import com.opendroid.ai.core.voice.SpeechRecognitionEngine
import com.opendroid.ai.core.voice.TextToSpeechEngine
import com.opendroid.ai.core.voice.VoiceApprovalIntent
import com.opendroid.ai.core.voice.PendingApprovalListen
import com.opendroid.ai.core.voice.VoiceApprovalParser
import com.opendroid.ai.core.voice.WakeTurn
import com.opendroid.ai.core.voice.WakeWordDetector
import com.opendroid.ai.core.voice.WakeWordMatcher
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class OpenDroidService : Service() {

    @Inject
    lateinit var agentLoop: AgentLoop

    @Inject
    lateinit var settingsRepository: SettingsRepository

    // No local MCP server here: it is off in this build (BuildSwitchOffs), and its code,
    // with the privileged shell behind it, is gone from the app.

    @Inject
    lateinit var persona: com.opendroid.ai.core.persona.PersonaEngine

    /** Her outings run here, in the long-lived service: her space is awake while it is. */
    @Inject
    lateinit var outings: com.opendroid.ai.core.life.OutingHost

    /** What she is doing on her own now, for the notification. */
    @Inject
    lateinit var herNow: com.opendroid.ai.core.life.HerNow

    /** Whether this service holds the camera type, for her camera looks. */
    @Inject
    lateinit var cameraArm: com.opendroid.ai.core.life.eyes.CameraArm

    /** Her camera, whose watch for other apps on the cameras starts with the service. */
    @Inject
    lateinit var herCamera: com.opendroid.ai.core.life.eyes.HerCamera

    /** Her ears, open while she is awake and he switched them on (OWN_LIFE_PLAN phase 3). */
    @Inject
    lateinit var herEars: com.opendroid.ai.core.life.ears.HerEars

    // A look he asks her for (>> look): he is told each time where his settings say so.
    @Inject
    lateinit var hisLooks: com.opendroid.ai.core.life.eyes.HisLooks

    // Her one mind (CONTINUOUS_PLAN Phase 1): made here, from her voice and her ears, while she is on.
    @Inject
    lateinit var herMindFactory: com.opendroid.ai.core.mind.HerMindFactory

    @Inject
    lateinit var mindPresence: com.opendroid.ai.core.mind.MindPresence

    @Inject
    lateinit var mindSelf: com.opendroid.ai.core.mind.EngineMindSelf

    private lateinit var wakeWordDetector: WakeWordDetector
    private lateinit var speechRecognitionEngine: SpeechRecognitionEngine
    private lateinit var textToSpeechEngine: TextToSpeechEngine

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var showFloatingButton = false
    @Volatile private var personaActive = false
    @Volatile private var lastConfig: com.opendroid.ai.data.models.LLMConfig? = null
    private val pendingApprovalListen = PendingApprovalListen()
    private val approvalListenGate = ApprovalListenGate()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // True from the moment a listen for his words starts until its result or error. For
    // that time wake-word detection is paused, and the listen's own callbacks bring it back.
    @Volatile private var hearingHim = false

    // From the wake phrase to the open microphone: see WakeTurn for the order of things.
    private val wakeTurn = WakeTurn(
        pauseDetection = { wakeWordDetector.stopListening() },
        resumeDetection = { onMainThread { if (!hearingHim && !showFloatingButton) startWakeWordDetection() } },
        stopSpeech = {
            approvalListenGate.disarm()
            // While her mind runs nothing of hers is stopped for a wake phrase of his (her name or the phone's word): her voice
            // goes on as she writes it. Without it, what the phone was saying stops, and a line of hers that this stops is told to her (I13).
            if (!mindPresence.live) {
                mindPresence.voiceStops(com.opendroid.ai.core.mind.VoiceStop.WAKE_PHRASE)
                textToSpeechEngine.stop()
            }
        },
        speakReply = { replyId -> speakWakeGreeting(replyId) },
        // After his wake phrase the phone opens the microphone itself: a line of hers it stops is told as that, not as his tap.
        openMicrophone = { openMicrophoneForHim(com.opendroid.ai.core.mind.VoiceStop.WAKE_LISTEN) },
        startDeadline = { task, delayMillis -> mainHandler.postDelayed(task, delayMillis) },
        cancelDeadline = { task -> mainHandler.removeCallbacks(task) }
    )

    // What the phone says where a fixed line in her manner used to stand ([com.opendroid.ai.core.agent.FixedLines]):
    // with her on, nothing in her voice; the phone's own plain words, and her stream is told what happened.
    private val fixedLines by lazy { com.opendroid.ai.core.agent.FixedLines(mindPresence) }

    // The last wake phrase, as the phone heard it, and whether it was her name: what he says next is then talk to her.
    // Main thread.
    private var lastWakeHeard = ""
    private var lastWakeWasHerName = false

    // Whether her own voice sounded while the phone listened for his yes or no to a plan. Her voice is watched
    // for it from the first such listen while her mind runs; before that her live voice says nothing.
    private val herVoiceInListen = com.opendroid.ai.core.voice.HerVoiceInListen()
    private var herVoiceWatch: kotlinx.coroutines.Job? = null

    // The approval prompt that is being said or is waiting to be, so it can be taken back
    // when he answers on the card instead.
    @Volatile private var spokenApprovalPromptId: String? = null
    private var foregroundStarted = false

    // The type the service runs in the foreground with, and whether that lets it use the
    // microphone; the camera's is [cameraArm]. After a start from the background neither holds,
    // and the notification offers "Eyes and ears", which starts it again from the front.
    @Volatile private var micHeld = false
    @Volatile private var ownTimeWanted: Boolean? = null

    // Her one mind, joined to her ears and her voice while she is on ([applyMind]). Its loop and
    // its beats run off the main thread, under the service's scope.
    private var mindWiring: com.opendroid.ai.core.mind.MindWiring? = null

    // Whether her mind runs, kept at every look of the service ([applyMind]).
    private var mindSwitch: com.opendroid.ai.core.mind.MindSwitch? = null
    private val mindScope by lazy { CoroutineScope(serviceScope.coroutineContext + Dispatchers.Default) }

    // The phone's events her mind hears of (his unlock, the screen, the charger, earbuds, her chat).
    private var phoneSenses: android.content.BroadcastReceiver? = null
    private var earbudsWatch: android.media.AudioDeviceCallback? = null
    @Volatile private var earbudsIn = false

    companion object {
        const val ACTION_TRIGGER_RECORD = "com.opendroid.ai.action.TRIGGER_RECORD"

        /** Stop on the notification while she is out on her own: her outing ends. */
        const val ACTION_STOP_OUTING = "com.opendroid.ai.action.STOP_OUTING"

        /** "Let her" on the notification that asks him first: the outing she wants starts. */
        const val ACTION_LET_OUTING = "com.opendroid.ai.action.LET_OUTING"

        /** "Not now" on the notification that asks him first: the outing she wants does not start. */
        const val ACTION_OUTING_NOT_NOW = "com.opendroid.ai.action.OUTING_NOT_NOW"

        /**
         * "Eyes and ears" on the notification, by way of [com.opendroid.ai.ui.EyesAndEarsActivity]:
         * the service is promoted again from the front, so that it holds the camera and the
         * microphone after a start from the background (a reboot, a restart by the system).
         */
        const val ACTION_EYES_AND_EARS = "com.opendroid.ai.action.EYES_AND_EARS"

        /** "Mute 1 h" on the notification while her ears are open: they close for an hour. */
        const val ACTION_EARS_MUTE = "com.opendroid.ai.action.EARS_MUTE"

        /** How often the service looks again at whether her ears may be open (her sleep, the battery, a call). */
        const val EARS_LOOK_MILLIS = 30_000L

        /** On the start that his side button made: he called her up (OS2). */
        const val EXTRA_CALLED_UP = "com.opendroid.ai.extra.CALLED_UP"

        /**
         * On a start from her seat as the digital assistant (OS2): Android lets the app that provides
         * the assistant hold the microphone and the camera from the background, so the service takes
         * them again, as from the front, where a start that Android allowed less (a boot) left them out.
         */
        const val EXTRA_FROM_SEAT = "com.opendroid.ai.extra.FROM_SEAT"

        /** Her seat is ready ([com.opendroid.ai.core.assistant.HerAssistantService]): his Stop first, then her service with what the seat allows. */
        fun startFromSeat(context: Context) {
            if (com.opendroid.ai.core.alive.HerStart.mayStart(context, com.opendroid.ai.core.alive.StartGate.Path.SEAT_READY) !=
                com.opendroid.ai.core.alive.StartGate.Decision.GO
            ) {
                return
            }
            context.startForegroundService(Intent(context, OpenDroidService::class.java).putExtra(EXTRA_FROM_SEAT, true))
        }

        /**
         * He called her up with his side button ([com.opendroid.ai.core.assistant.HerSession]): a sleep of his Stop ends (I17),
         * the service is started from the front, and her ears open for him as for his button.
         *
         * Behind his lock screen ([locked]) the button proves nothing of who holds the phone, so it is no wake of his: a sleep
         * of his Stop goes on (I17), and only Android's own unlock in answer to the hold opens her app
         * ([com.opendroid.ai.core.assistant.HisUnlockActivity]), which is him opening her ([com.opendroid.ai.core.alive.HisOpening]).
         * Awake, her stream hears of the button, and no microphone opens for a command or a yes ([ListenFor.TalkOnly]).
         * True when her service was started.
         */
        fun callUp(context: Context, locked: Boolean = keyguardLocked(context)): Boolean {
            val decision = if (locked) {
                com.opendroid.ai.core.alive.HerStart.mayStart(context, com.opendroid.ai.core.alive.StartGate.Path.CALLED_UP_LOCKED)
            } else {
                com.opendroid.ai.core.alive.HerStart.heCalls(context, com.opendroid.ai.core.alive.WokeBy.CALLED_HER_UP)
            }
            if (decision != com.opendroid.ai.core.alive.StartGate.Decision.GO) return false
            val intent = Intent(context, OpenDroidService::class.java)
                .setAction(ACTION_TRIGGER_RECORD)
                .putExtra(EXTRA_FROM_FOREGROUND, true)
                .putExtra(EXTRA_CALLED_UP, true)
            context.startForegroundService(intent)
            return true
        }

        /**
         * The permanent notification's line of her while her [doing] line is fresh ([com.opendroid.ai.core.mind.HerDoing.inNotification]):
         * her own words, what the phone listens with ([ears]) beside them, and a Live Update with her name as its chip, as
         * she is told ([com.opendroid.ai.core.mind.SelfModel.DOING_SHOWN]). Nothing of it with no fresh line. True when it was put in.
         */
        internal fun withDoing(builder: NotificationCompat.Builder, doing: String?, ears: String?): Boolean {
            if (doing == null) return false
            builder.setContentText(doing)
            ears?.let { builder.setSubText(it) }
            builder.setRequestPromotedOngoing(true).setShortCriticalText(com.opendroid.ai.core.persona.PersonaPrompts.BADGE)
            return true
        }

        /** Whether the phone is locked (its keyguard is up); a phone that cannot say counts as locked. */
        fun keyguardLocked(context: Context): Boolean =
            (context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isKeyguardLocked != false

        /** On a start from an activity of the app, which is in front: the service may take the camera and the microphone. */
        const val EXTRA_FROM_FOREGROUND = "com.opendroid.ai.extra.FROM_FOREGROUND"

        /**
         * How long the phone is kept from sleeping for one outing of hers: its longest
         * length by his setting, and one minute more. The lock is taken with this limit,
         * taken again (the limit starts over) at every step, and let go when the outing ends.
         */
        fun outingWakeLockMillis(config: com.opendroid.ai.data.models.LLMConfig?): Long =
            ((config?.let(com.opendroid.ai.core.life.OwnLife::maxMinutes) ?: com.opendroid.ai.data.models.OwnLifeBounds.DEFAULT_OUTING_MINUTES) + 1) * 60_000L

        private const val CHANNEL_ID = "opendroid_channel"

        /** What Android's settings show for the permanent notification's channel. */
        internal const val SERVICE_CHANNEL_NAME = "Yume app running"
        internal const val SERVICE_CHANNEL_DESCRIPTION =
            "Keeps the app's service running: her outings, her ears, the wake phrase and the commands it carries out."
        private const val NOTIFICATION_ID = 2024
        private const val CHECK_IN_CHANNEL_ID = "persona_checkin_channel"
        private const val CHECK_IN_NOTIFICATION_ID = 2025
        private const val OWN_TIME_PLAN_NOTIFICATION_ID = 2026
        private const val OUTING_ASK_NOTIFICATION_ID = 2027
        private const val LOOK_NOTIFICATION_ID = 2028
        private const val LOOK_CHANNEL_ID = "persona_look_channel"

        /** How long the notification that she looked stays. */
        const val LOOK_NOTIFICATION_MILLIS = 60_000L

        /**
         * What he is told when a look was taken: "The camera was used for a look (back camera)". A fact about the phone, as
         * Android's camera dot is: the camera and nothing else, never her attention.
         */
        fun lookedText(camera: String): String =
            "The camera was used for a look ($camera" +
                (if (camera == com.opendroid.ai.core.life.eyes.FoldState.OUTER_CAMERA) ", which faces you while the phone is folded" else "") + ")"

        /** The notification's action after a start from the background: it starts the service again from the front. */
        const val EYES_AND_EARS = "Eyes and ears"

        /** The notification's action while her ears are open: they close for an hour. */
        const val EARS_MUTE = "Mute 1 h"

        /** The channel for what she marks for him in her own time, and what opens the app from it. */
        private fun ownTimeChannel(context: Context): Pair<NotificationManager, android.app.PendingIntent?> {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHECK_IN_CHANNEL_ID, "Messages from Yume", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "A line she wrote in her own time, or something she wants to do" }
            )
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val open = launch?.let {
                android.app.PendingIntent.getActivity(
                    context, 0, it,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
            }
            return manager to open
        }

        /**
         * Shows a line she wrote to him in a moment of her own as a notification.
         * Callable without the service: the scheduled work that woke her can run while it
         * is not up. [showText] puts her words into the notification; otherwise it only
         * says that she wrote. [commandMark] is the app's note about a command she wrote
         * with the line, put in front of her words where they are shown.
         */
        fun showCheckInNotification(context: Context, line: String, showText: Boolean, commandMark: String? = null) {
            val (manager, open) = ownTimeChannel(context)
            val notification = CheckInNotification.build(
                context = context,
                channelId = CHECK_IN_CHANNEL_ID,
                name = com.opendroid.ai.core.persona.PersonaPrompts.BADGE,
                line = line,
                showText = showText,
                open = open,
                commandMark = commandMark
            )
            try {
                manager.notify(CHECK_IN_NOTIFICATION_ID, notification)
            } catch (e: SecurityException) {
                // Notifications are switched off for the app; the line is still in the chat.
            }
        }

        /**
         * Tells him that a plan she started in a moment of her own waits in the chat for
         * his yes, and nothing else about it. It takes the place of the spoken approval
         * prompt, which is not said into a room he may be asleep in.
         */
        fun showOwnTimePlanNotification(context: Context) {
            val (manager, open) = ownTimeChannel(context)
            val notification = CheckInNotification.buildWants(
                context = context,
                channelId = CHECK_IN_CHANNEL_ID,
                name = com.opendroid.ai.core.persona.PersonaPrompts.BADGE,
                open = open
            )
            try {
                manager.notify(OWN_TIME_PLAN_NOTIFICATION_ID, notification)
            } catch (e: SecurityException) {
                // Notifications are switched off for the app; the card is still in the chat.
            }
        }


        /**
         * The one way her service is started. [fromForeground] is for a start from an activity of
         * the app that is in front: the service then takes the camera and the microphone types
         * where they are granted, which Android allows only from there.
         *
         * Only [by], him opening her app ([com.opendroid.ai.core.alive.HisOpening]) or calling her
         * up, ends a sleep of his Stop (I17). Any other start, from the front ones of a screen
         * coming back into view included, passes [com.opendroid.ai.core.alive.HerStart] first, and
         * nothing starts while she sleeps by his Stop or before his first unlock.
         */
        fun start(context: Context, fromForeground: Boolean = false, by: com.opendroid.ai.core.alive.WokeBy? = null) {
            val decision = if (by != null) {
                com.opendroid.ai.core.alive.HerStart.heCalls(context, by)
            } else {
                com.opendroid.ai.core.alive.HerStart.mayStart(context, com.opendroid.ai.core.alive.StartGate.Path.SERVICE)
            }
            if (decision != com.opendroid.ai.core.alive.StartGate.Decision.GO) return
            val intent = Intent(context, OpenDroidService::class.java)
            if (fromForeground) intent.putExtra(EXTRA_FROM_FOREGROUND, true)
            context.startForegroundService(intent)
        }

        /** "Eyes and ears", from the front: the service holds the camera and the microphone again. */
        fun rearm(context: Context) {
            if (com.opendroid.ai.core.alive.HerStart.heCalls(context, com.opendroid.ai.core.alive.WokeBy.OPENED_THE_APP) !=
                com.opendroid.ai.core.alive.StartGate.Decision.GO
            ) {
                return
            }
            val intent = Intent(context, OpenDroidService::class.java)
                .setAction(ACTION_EYES_AND_EARS)
                .putExtra(EXTRA_FROM_FOREGROUND, true)
            context.startForegroundService(intent)
        }

        /**
         * Her Stop in the app (I17): she sleeps from now until he opens her app or calls her up.
         * Her service stops, her heartbeat and the backstop of her own time are taken off, and
         * nothing of hers starts until he wakes her; her next stream is told why she slept.
         */
        fun putHerToSleep(context: Context) {
            com.opendroid.ai.core.alive.HerStart.hisStop(context)
            Heartbeat.off(context)
            try {
                OwnTimeWorker.arm(context, null)
            } catch (e: Exception) {
                android.util.Log.w("OpenDroidService", "The backstop was not taken off: ${e.javaClass.simpleName}")
            }
            stop(context)
        }

        /** Whether her service runs in this process now: her heartbeat starts it again when it does not. */
        @Volatile var running: Boolean = false
            private set

        /** Whether her mind ran at the service's last look (1.0.28): shown to him in her self-check. */
        @Volatile var mindRunning: Boolean = false
            private set

        fun stop(context: Context) {
            val intent = Intent(context, OpenDroidService::class.java)
            context.stopService(intent)
        }
    }

    // Her service was created while she sleeps by his Stop, or before his first unlock: nothing of hers starts (I17).
    private var asleepAtStart = false

    override fun onCreate() {
        super.onCreate()

        // His Stop first, before any foreground service, microphone, camera, voice or beat (I17): a
        // restart of this service by Android after it was put away comes here without any start path.
        if (com.opendroid.ai.core.alive.HerStart.mayStart(this, com.opendroid.ai.core.alive.StartGate.Path.STICKY_RESTART) !=
            com.opendroid.ai.core.alive.StartGate.Decision.GO
        ) {
            asleepAtStart = true
            return
        }

        // Start Foreground Notification. A refused start (boot on Android 15, or a
        // sticky restart from the background) stops the service instead of crashing
        // the process; MainActivity and the Navigation ON_RESUME hook start it again,
        // whatever is granted.
        createNotificationChannel()
        foregroundStarted = startForegroundCompat(fromForeground = false)
        if (!foregroundStarted) {
            stopSelf()
            return
        }
        running = true
        // Her heartbeat is set from here: it starts this service again if it is gone.
        pushHeartbeat()
        // Her accessibility service, looked at on each start: put back only where an update dropped it (I20).
        com.opendroid.ai.core.alive.HandsBack.look(applicationContext)
        herCamera.watch()

        // Her space is awake from here: her outings run in this service. Her one line to him
        // from one is stored in the chat and shown like a line from her own time, never spoken.
        outings.start(object : com.opendroid.ai.core.life.OutingHost.Room {
            override suspend fun said(line: String, atMillis: Long) {
                agentLoop.personaOutingSaid(line, atMillis)
                showCheckInNotification(applicationContext, line, lastConfig?.checkInShowsText == true)
            }

            // His settings ask him first: one notification per outing, with Let her and Not now.
            override suspend fun ask(kind: com.opendroid.ai.core.life.HerLog.Kind, maxMinutes: Int, atMillis: Long, camera: String) {
                showOutingAsk(kind, maxMinutes, camera)
            }

            override fun askOver() {
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.cancel(OUTING_ASK_NOTIFICATION_ID)
            }

            // His settings say he is told each time she looks: the camera and nothing else, gone after a minute.
            override suspend fun looked(camera: String, atMillis: Long) {
                showLooked(camera)
            }
        })
        // The notification says what she is doing on her own, with Stop, and the phone is
        // kept awake for an outing only as long as one can run. It is built again at every
        // change of what she is doing (a step, a page, a pause), and its clock runs by itself.
        serviceScope.launch {
            herNow.now.collect { now ->
                holdForOuting(now)
                refreshNotification()
            }
        }
        // Her doing: line, in her own words, as the notification's line of her (a Live Update where One UI shows one), built
        // again when she writes one and again the moment it is two hours old, so that no stale line of hers stands there.
        serviceScope.launch {
            com.opendroid.ai.core.mind.HerDoing.keepFresh { refreshNotification() }
        }

        // Her ears: what is said to her is a message to her, his voice over hers stops her, and
        // his voice heard again after a long quiet may bring her next moment forward.
        // A look he asked for tells him as hers does: the camera and nothing else, gone after a minute.
        hisLooks.tellHim = { camera -> showLooked(camera) }

        herEars.startUp()
        // Speech heard while the phone is locked is talk only, and marked so for her mind.
        herEars.phoneLocked = { phoneLocked() }
        // On mobile data his voice goes to her brain as sound only as a small clip (decision 8).
        herEars.onMobileData = { com.opendroid.ai.core.mind.AndroidMindBody.networkOf(this) == com.opendroid.ai.core.mind.SelfModel.Network.MOBILE }
        herEars.room = object : com.opendroid.ai.core.life.ears.HerEars.Room {
            override fun saidToHer(text: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud) {
                mainHandler.post { onEarsHeard(text, aloud) }
            }

            override fun forThePhone(text: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud) {
                mainHandler.post { onEarsHeardForThePhone(text, aloud) }
            }

            override fun overHer() {
                mainHandler.post { herVoiceCutOff() }
            }

            override fun heardHimAfterQuiet() {
                serviceScope.launch(Dispatchers.Default) {
                    try {
                        agentLoop.personaHeardHim()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("OpenDroidService", "Her next moment was not brought forward: ${e.javaClass.simpleName}")
                    }
                }
            }

            override fun changed() {
                mainHandler.post { earsChanged() }
            }
        }

        // Initialize engines. Neither recogniser goes on to the online speech service
        // when the phone cannot do it offline, unless plain hosted models are allowed.
        val cloudSpeechAllowed = { PreferredRecognizer.cloudAllowed(lastConfig) }
        wakeWordDetector = WakeWordDetector(this, cloudAllowed = cloudSpeechAllowed)
        // The notification says "listening" only while the wake phrases really are heard.
        wakeWordDetector.onHearingChanged = { refreshNotification() }
        speechRecognitionEngine = SpeechRecognitionEngine(this, cloudAllowed = cloudSpeechAllowed)
        textToSpeechEngine = TextToSpeechEngine(this, settingsRepository)
        mindWiring = makeMindWiring().also { wiring ->
            mindSwitch = com.opendroid.ai.core.mind.MindSwitch(wiring, mindPresence) { on -> watchPhoneSenses(on) }
            // His Stop is read by the one switch too: while she sleeps by it, no mind of hers runs (I17).
            mindSwitch?.mayRun = { !com.opendroid.ai.core.alive.HerStart.book(applicationContext).asleep() }
        }

        // Bind Agent Loop TTS. While something she started in a moment of her own runs by
        // itself nothing is read aloud: nobody asked for it, and the room may be asleep.
        // What would have been said is in the chat, and the line counts as ended at once.
        agentLoop.onSpeakCallback = { text ->
            if (agentLoop.quietForOwnTime) speechEnded() else textToSpeechEngine.speak(text)
        }
        // Her own lines, and only those, get her speech respelling. A reply of hers said
        // while she writes it belongs to the speech from its start (since).
        agentLoop.onPersonaSpeakCallback = { text, since ->
            if (agentLoop.quietForOwnTime) speechEnded() else textToSpeechEngine.speak(text, personaVoice = true, since = since)
        }
        // Her own words go to her live voice: one track, clause by clause, able to trail off at a word.
        agentLoop.onHerWordsCallback = { text, since ->
            if (agentLoop.quietForOwnTime) speechEnded() else textToSpeechEngine.speakHers(text, since = since)
        }
        agentLoop.speechGenerationCallback = { textToSpeechEngine.speechGeneration() }
        // Stop and Clear cancel the task, and a new message of his moves on from whatever
        // was being said; speech already playing, waiting or still being fetched stops
        // with it, and no microphone opens for a prompt that was cut off. A wake reply
        // that was cut off this way is followed by no listen, so detection resumes.
        agentLoop.onStopSpeakingCallback = {
            approvalListenGate.disarm()
            textToSpeechEngine.stop()
            wakeTurn.onSpeechCutOff()
        }
        // While her mind runs a message of his for the phone moves on from the phone's own lines only, never from hers.
        agentLoop.onStopPhoneLinesCallback = {
            approvalListenGate.disarm()
            textToSpeechEngine.stopPhoneLines()
            wakeTurn.onSpeechCutOff()
        }

        // Set TTS completion listener to transition back to Idle
        textToSpeechEngine.onCompletionListener = { utteranceId ->
            speechEnded()
            if (approvalListenGate.onUtteranceDone(utteranceId)) {
                pendingApprovalListen.take()?.let { planId -> startListeningForApproval(planId) }
            }
            wakeTurn.onUtteranceDone(utteranceId)
        }
        // A line that was cut off or dropped has ended too, so nothing waits on it for
        // ever. It opens no microphone: only a prompt that was heard to its end does.
        textToSpeechEngine.onInterruptedListener = { _ -> speechEnded() }

        // Her ears are looked at again every so often (her sleep, the battery, a call), and at
        // once whenever something that matters changes (nudgeEars).
        serviceScope.launch(Dispatchers.Default) {
            while (true) {
                // A mind whose loop ended by itself is started again here, on the main thread as the settings' look does.
                mainHandler.post { applyMind(personaActive) }
                holdForHerOwnWork()
                pushHeartbeat()
                applyEars()
                kotlinx.coroutines.withTimeoutOrNull(EARS_LOOK_MILLIS) { earsNudge.receive() }
            }
        }
        // A recogniser of the app (push-to-talk, the chat screen's microphone, the approval
        // listen) borrows the microphone from her ears, and gives it back when it closes.
        serviceScope.launch {
            com.opendroid.ai.core.voice.OpenMicrophones.open.collect { open -> herEars.lend(open) }
        }
        // After a reply or a moment of hers she may have lain down to sleep: the ears are looked at again.
        serviceScope.launch {
            agentLoop.agentState.collect { state -> if (state is AgentState.Idle) nudgeEars() }
        }
        // She lay down or got up, whatever way it came: the ears are looked at again at once.
        serviceScope.launch {
            persona.sleepChanges.collect { nudgeEars() }
        }
        // A call starts or ends (the phone's audio mode changes): the ears pause or come back at once.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            try {
                val audio = getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                val listener = android.media.AudioManager.OnModeChangedListener { nudgeEars() }
                audio?.addOnModeChangedListener(mainExecutor, listener)
                audioModeListener = listener
            } catch (e: Exception) {
                android.util.Log.w("OpenDroidService", "The phone's calls are not followed for her ears: ${e.javaClass.simpleName}")
            }
        }

        // Monitor floating button config to start/stop wake word detection dynamically
        serviceScope.launch {
            // Run again when a card is saved or removed as well: who talks follows the card too.
            settingsRepository.llmConfig.combine(persona.active) { config, _ -> config }.collectLatest { config ->
                showFloatingButton = config.showFloatingButton
                lastConfig = config
                personaActive = persona.isActive(config)
                wakeWordDetector.phrases = WakeWordMatcher.resolve(config.wakePhrases, personaActive)
                // Her mind first, so that her ears hand it what they hear from their first moment.
                applyMind(personaActive)
                applyOwnTimeSchedule(persona.ownTimeIsOn(config))
                nudgeEars()
                if (showFloatingButton) {
                    wakeWordDetector.stopListening()
                } else {
                    startWakeWordDetection()
                }
                // The permanent notification says who is running and what is listened for.
                refreshNotification()
            }
        }

        // Hands-free plan approval (upstream issue 18 spec, voice section):
        // speak the prompt once per proposal; auto-listen for the reply only in
        // wake-word mode, where the user is known to be voice-driven. Keyed on the
        // whole plan: a re-evaluation can propose the same planId again mid-run,
        // and that second proposal must not wait in silence.
        serviceScope.launch {
            var promptedPlan: Plan? = null
            // Plans of hers from a moment of her own that came up once without being announced.
            val unannounced = HashSet<String>()
            agentLoop.agentState.collectLatest { state ->
                pendingApprovalListen.onAgentState(state)
                if (state !is AgentState.PlanProposed) {
                    // He answered on the card, or the plan is gone: the prompt that asks
                    // for an answer is not read on over a plan that is already running
                    // or already dropped. Only that one line is taken back.
                    spokenApprovalPromptId?.let { textToSpeechEngine.cancelUtterance(it) }
                    spokenApprovalPromptId = null
                    approvalListenGate.disarm()
                }
                if (state is AgentState.PlanProposed && state.plan != promptedPlan) {
                    promptedPlan = state.plan
                    // A plan she started in a moment of her own came up with nobody there. It
                    // is not announced into a quiet room and no microphone opens for an
                    // answer: the card waits in the chat and a notification says only that
                    // she wants to do something. It is read to him the first time he opens the
                    // microphone while it waits ([openMicrophoneForHim]), so a spoken yes is
                    // never taken for a plan he did not hear. Once he has said yes and the
                    // plan comes up again, changed, it is announced like any other.
                    // So is one of hers that repeats words heard behind his lock screen: nothing of it is said to whoever holds it.
                    if (agentLoop.waitsForHisScreen(state.plan.planId) && unannounced.add(state.plan.planId)) {
                        approvalListenGate.disarm()
                        notYetAnnounced.add(state.plan.planId)
                        // Once for each plan: the work of her moment does not post it again.
                        if (agentLoop.announceOwnTimePlanOnce(state.plan.planId)) showOwnTimePlanNotification(applicationContext)
                        return@collectLatest
                    }
                    announceApproval(state.plan, listenAfter = !showFloatingButton)
                }
            }
        }
    }

    // Plans of hers from a moment of her own that were not announced when they came up,
    // and have not been since. Read on the main thread and in the state collector.
    private val notYetAnnounced: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /**
     * Speaks the approval prompt for [plan]. With [listenAfter] the microphone opens for
     * his yes or no once the prompt has been heard to its end, unless only the card may
     * approve it ([onCardOnly]): a macro of it sends words that are on the card and are not
     * read out, so the prompt sends him there and no yes is listened for.
     */
    private fun announceApproval(plan: Plan, listenAfter: Boolean) {
        val onCard = onCardOnly(plan.planId)
        notYetAnnounced.remove(plan.planId)
        // Armed with the prompt's own id before it is queued, so only the prompt
        // finishing opens the mic, never an earlier utterance.
        val promptId = UUID.randomUUID().toString()
        if (listenAfter && !onCard) {
            pendingApprovalListen.arm(plan.planId)
            approvalListenGate.armFor(promptId)
        } else {
            approvalListenGate.disarm()
        }
        // The phone asks, in its own plain words and its own voice, with her on as without her. The count and the
        // step lines are the app's, built from the steps that will run, and the prompt goes through the plain speech
        // path: a name in a step line has to be read as it is written. With her on, a plan made from a command of hers
        // is named as hers, and what the phone asked reaches her stream as a fact: it asks nothing of her.
        val hers = lastConfig?.let { persona.isActive(it) } ?: personaActive
        val prompt = fixedLines.approvalPrompt(
            hers = hers,
            stepCount = PlanApprovalSummary.stepCount(plan),
            stepLines = PlanApprovalSummary.stepLines(plan),
            herPlan = agentLoop.isPersonaPlan(plan.planId),
            wordsFromOutside = agentLoop.isBorrowedPersonaPlan(plan.planId),
            onCardOnly = onCard
        ) {
            if (onCard) PlanApprovalSummary.spokenPromptOnCard(plan) else PlanApprovalSummary.spokenPrompt(plan)
        }
        textToSpeechEngine.speak(prompt, utteranceId = promptId)
        spokenApprovalPromptId = promptId
    }

    /**
     * She has time of her own: the phone is woken at the time she named for her next
     * moment by scheduled work (see [OwnTimeWorker]), which the system also runs while
     * the phone sleeps. The time is stored; here the alarm is set from it when the
     * service starts and whenever her own time is switched on or off, so a moment whose
     * time passed while the app was not running is had as soon as it can be. What she
     * writes to him then only becomes a notification. Nothing of it is spoken: an
     * unexpected voice in a quiet room is worse than a line he reads later.
     */
    private fun applyOwnTimeSchedule(wanted: Boolean) {
        if (ownTimeWanted == wanted) return
        ownTimeWanted = wanted
        serviceScope.launch(Dispatchers.Default) {
            try {
                agentLoop.armOwnTime()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ownTimeWanted = null
                android.util.Log.w("OpenDroidService", "The alarm for her own time was not set: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Her one mind runs while she is on ([wanted]) and the service holds her: started once, with
     * her ears feeding it and her voice telling it how each line went; stopped when she goes off
     * and when the service goes. While it runs, what he says and types reaches her as percepts
     * and her own time is her stream; while it does not, the app's own routing stands in.
     * Also looked at whenever her ears are, so that a mind whose loop ended is started again.
     */
    private fun applyMind(wanted: Boolean) {
        val switch = mindSwitch ?: return
        when (switch.apply(wanted, mindScope)) {
            com.opendroid.ai.core.mind.MindSwitch.Change.STARTED ->
                android.util.Log.i("OpenDroidService", "Her mind started (${mindWiring?.endedByItself ?: 0} ended by itself before)")
            com.opendroid.ai.core.mind.MindSwitch.Change.STOPPED -> android.util.Log.i("OpenDroidService", "Her mind stopped")
            else -> Unit
        }
        mindRunning = mindWiring?.running == true
    }

    private fun makeMindWiring(): com.opendroid.ai.core.mind.MindWiring = com.opendroid.ai.core.mind.MindWiring(
        make = { voice, hisSpeechNow -> herMindFactory.create(voice, hisSpeechNow) },
        ears = object : com.opendroid.ai.core.mind.MindWiring.Ears {
            override val hisSpeechNow = herEars.hisSpeechNow
            override fun feed(sink: com.opendroid.ai.core.mind.PerceptSink?) {
                herEars.mind = sink
            }
            override fun feedSound(sink: com.opendroid.ai.core.mind.SoundSink?) {
                herEars.mindSound = sink
            }
        },
        voice = object : com.opendroid.ai.core.mind.MindWiring.Voice {
            override val herVoice: com.opendroid.ai.core.voice.own.HerVoice get() = textToSpeechEngine.herVoice
            override fun tell(sink: com.opendroid.ai.core.mind.PerceptSink?) {
                textToSpeechEngine.perceptSink = sink ?: com.opendroid.ai.core.mind.PerceptSink { }
            }
        },
        presence = mindPresence,
        acts = mindSelf.acts,
        onAct = { act -> onMindAct(act) }
    )

    /**
     * What her mind decided to do, carried out by the part of the app that does it today: her
     * command through the planner, her rein and his approval wall; a command line not run, as a
     * row; her outing, by the host of her outings in her own space; a line she wrote to him
     * while he was not reading her chat, as his notification. Her sleep she lies down to herself
     * ([com.opendroid.ai.core.mind.EngineMindSelf]).
     */
    private suspend fun onMindAct(act: com.opendroid.ai.core.mind.MindAct) {
        when (act) {
            is com.opendroid.ai.core.mind.MindAct.Command -> agentLoop.personaStreamCommand(act.command, this, own = act.own, heardUnsure = act.outside)
            is com.opendroid.ai.core.mind.MindAct.NotRun -> agentLoop.personaStreamNotRun(act.command, act.reason)
            is com.opendroid.ai.core.mind.MindAct.Go -> outings.go(act.go.words, act.go.parsed, System.currentTimeMillis())
            is com.opendroid.ai.core.mind.MindAct.Sleep -> Unit
            // A line she wrote to him and did not say: he is told as for a line from her own time, unless he is reading her chat.
            is com.opendroid.ai.core.mind.MindAct.Wrote ->
                if (!com.opendroid.ai.core.life.ears.ChatInFront.now) showCheckInNotification(applicationContext, act.text, lastConfig?.checkInShowsText == true)
        }
    }

    /**
     * The phone's events that reach her mind while it runs ([com.opendroid.ai.core.mind.PhoneSenses]):
     * his unlock, the screen going off, the charger, earbuds in or out, her chat coming to the
     * front or leaving it. Kinds only, never anyone's words.
     */
    private fun watchPhoneSenses(on: Boolean) {
        if (on) {
            if (phoneSenses != null) return
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    com.opendroid.ai.core.mind.PhoneSenses.kindOf(intent?.action)?.let(::phoneEvent)
                }
            }
            val filter = android.content.IntentFilter().apply { com.opendroid.ai.core.mind.PhoneSenses.ACTIONS.forEach(::addAction) }
            // System broadcasts only: nothing from another app reaches it.
            androidx.core.content.ContextCompat.registerReceiver(this, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            phoneSenses = receiver
            val audio = getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            earbudsIn = earbudsNow(audio)
            val watch = object : android.media.AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) = earbudsChanged(audio)
                override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) = earbudsChanged(audio)
            }
            audio?.registerAudioDeviceCallback(watch, mainHandler)
            earbudsWatch = watch
            com.opendroid.ai.core.life.ears.ChatInFront.changed = { inFront -> phoneEvent(com.opendroid.ai.core.mind.PhoneSenses.chat(inFront)) }
        } else {
            phoneSenses?.let { runCatching { unregisterReceiver(it) } }
            phoneSenses = null
            earbudsWatch?.let { watch -> runCatching { (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.unregisterAudioDeviceCallback(watch) } }
            earbudsWatch = null
            com.opendroid.ai.core.life.ears.ChatInFront.changed = null
        }
    }

    private fun phoneEvent(kind: String) {
        mindPresence.offer(com.opendroid.ai.core.mind.PhoneEvent(System.currentTimeMillis(), kind))
    }

    private fun earbudsChanged(audio: android.media.AudioManager?) {
        val now = earbudsNow(audio)
        val kind = com.opendroid.ai.core.mind.PhoneSenses.earbuds(earbudsIn, now)
        earbudsIn = now
        kind?.let(::phoneEvent)
    }

    private fun earbudsNow(audio: android.media.AudioManager?): Boolean {
        val outputs = audio?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        val kinds = buildSet {
            addAll(listOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                add(android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        }
        return outputs.any { it.type in kinds }
    }

    // Only Speaking resets to Idle - speech that happens to play while a
    // plan sits in PlanProposed must not knock the approval gate over.
    private fun speechEnded() {
        if (agentLoop.agentState.value is AgentState.Speaking) {
            agentLoop.setAgentState(AgentState.Idle)
        }
    }

    /**
     * Starts the service in the foreground, or promotes it again, with the widest type that is
     * granted and allowed ([ForegroundStart.typesFor]), and notes what that lets it use:
     * the camera ([cameraArm]) and the microphone only after a start from the front
     * ([fromForeground]) where Android needs one.
     */
    private fun startForegroundCompat(fromForeground: Boolean): Boolean {
        val notification = createNotification()
        val sdk = android.os.Build.VERSION.SDK_INT
        val types = ForegroundStart.typesFor(sdk, granted(android.Manifest.permission.RECORD_AUDIO), granted(android.Manifest.permission.CAMERA))
        val type = ForegroundStart.startedWith(types) { type ->
            if (type == null) {
                startForeground(NOTIFICATION_ID, notification)
            } else {
                androidx.core.app.ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            }
        }
        if (type == ForegroundStart.NOT_STARTED) {
            com.opendroid.ai.core.alive.HerHealth.fail(
                com.opendroid.ai.core.alive.HerHealth.Part.SERVICE,
                "Android refused to let my service run in the foreground" + (if (fromForeground) "" else " from the background") +
                    ", so it stopped. Letting me out of battery optimisation helps."
            )
            if (!HerPower.isExempt(this)) {
                com.opendroid.ai.core.alive.HerHealth.fail(
                    com.opendroid.ai.core.alive.HerHealth.Part.SERVICE,
                    "i am still under battery optimisation, and that is what stops me."
                )
            }
            return false
        }
        com.opendroid.ai.core.alive.HerHealth.ok(com.opendroid.ai.core.alive.HerHealth.Part.SERVICE, "my service runs in the foreground")
        cameraArm.held(ForegroundStart.holdsCamera(sdk, type, fromForeground))
        micHeld = ForegroundStart.holdsMicrophone(sdk, type, fromForeground)
        return true
    }

    private fun granted(permission: String): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(this, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Whether the camera or the microphone is granted but the service does not hold it yet. */
    private fun lacksAGrantedType(): Boolean =
        ForegroundStart.lacksAGrantedType(
            cameraGranted = granted(android.Manifest.permission.CAMERA),
            cameraHeld = cameraArm.held.value,
            micGranted = granted(android.Manifest.permission.RECORD_AUDIO),
            micHeld = micHeld
        )

    /**
     * Whether the notification offers "Eyes and ears": the service lacks a type it could hold
     * from the front, the camera for her looks where he switched them on, or the microphone.
     */
    private fun needsEyesAndEars(): Boolean {
        val config = lastConfig ?: return false
        val cameraWanted = config.personaCameraLooks && granted(android.Manifest.permission.CAMERA)
        val micWanted = granted(android.Manifest.permission.RECORD_AUDIO)
        return (cameraWanted && !cameraArm.held.value) || (micWanted && !micHeld)
    }

    /** "The camera was used for a look (back camera)": silent, gone after a minute. */
    private fun showLooked(camera: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(LOOK_CHANNEL_ID, "Yume's looks through the camera", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Each time she looks through the phone's camera: which camera, and nothing of what was seen" }
        )
        val notification = NotificationCompat.Builder(this, LOOK_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(lookedText(camera))
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(LOOK_NOTIFICATION_MILLIS)
            .setCategory(Notification.CATEGORY_STATUS)
            .build()
        try {
            manager.notify(LOOK_NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Notifications are switched off for the app: the camera light was still seen.
        }
    }

    /**
     * The wake phrase listener of the phone's own recogniser does not run. It restarted the
     * recogniser about a second after every round, and the phone's speech service plays its
     * start chime on every start, so on his phone a chime went off every few seconds whenever
     * it ran (25 Nov). Her name is heard through her ears, which use the app's own capture
     * and make no sound; the side key, the floating button and opening the app still call her
     * up. A quiet wake listener on the app's own capture replaces this one when it is built.
     */
    private fun startWakeWordDetection() {
        wakeWordDetector.stopListening()
    }

    // ── Her ears ────────────────────────────────────────────────────────────────────

    private val earsNudge = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    // The listener for the phone's audio mode (a call), on Android 12 and later; an Any so that older phones never load its type.
    private var audioModeListener: Any? = null

    /** Something that bears on her ears changed: they are looked at again at once. */
    private fun nudgeEars() {
        earsNudge.trySend(Unit)
    }

    /**
     * Opens, pauses or closes her ears for the phone as it is now ([com.opendroid.ai.core.life.ears.EarsGate]):
     * her own life and his switch, her sleep, the microphone permission and type, the
     * battery, the heat, a call and his charger-only choice. Before they open, the wake
     * phrase listener lets go of the microphone: the ears take its place.
     */
    private suspend fun applyEars() {
        try {
            val config = lastConfig ?: return
            val phone = com.opendroid.ai.core.life.ears.EarsPhone.read(this)
            val input = com.opendroid.ai.core.life.ears.EarsGate.Input(
                switchedOn = config.personaOpenMic && persona.ownLifeIsOn(config),
                awake = !persona.isAsleepNow(),
                permitted = phone.permitted,
                micHeld = micHeld,
                nowMillis = System.currentTimeMillis(),
                onlyCharging = config.personaOpenMicOnlyCharging,
                charging = phone.charging,
                batteryPercent = phone.batteryPercent,
                thermalStatus = phone.thermalStatus,
                inCall = phone.inCall
            )
            if (com.opendroid.ai.core.life.ears.EarsGate.decide(input) == com.opendroid.ai.core.life.ears.EarsGate.Want.Open && !herEars.holdsTheMic) {
                kotlinx.coroutines.withContext(Dispatchers.Main) { wakeWordDetector.stopListening() }
            }
            herEars.apply(input, config)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("OpenDroidService", "Her ears were not looked at: ${e.javaClass.simpleName}")
        }
    }

    /** Her ears opened, paused or closed: the notification says so, and the wake phrase listener steps aside or comes back. */
    private fun earsChanged() {
        if (herEars.holdsTheMic) {
            wakeWordDetector.stopListening()
        } else if (!showFloatingButton && !hearingHim) {
            startWakeWordDetection()
        }
        refreshNotification()
    }

    /**
     * With her mind live, his settled speech said to her, for the phone's own mechanics only: her
     * mind already has the same speech, so nothing here makes a chat row or a turn of hers. His
     * enrolled voice, with the phone unlocked, answers a plan he was asked about with a yes or a
     * no ([VoiceApprovalParser]); anything else, and anything the phone cannot be sure is his,
     * does nothing here. Nothing is done once the ears have closed or paused since it was heard.
     */
    private fun onEarsHeardForThePhone(text: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud) {
        if (!herEars.isOpen) return
        // Said to her: for her own life he is talking to her, as with a message (an outing of hers steps back).
        agentLoop.saidToHerInStream()
        val state = agentLoop.agentState.value
        val waiting = (state as? AgentState.PlanProposed)?.plan?.planId?.takeIf { it !in notYetAnnounced }
        when (HeardForThePhone.decide(text, provenHis = aloud.provenHis, locked = phoneLocked(), planWaits = waiting != null)) {
            HeardForThePhone.Does.NOTHING -> Unit
            HeardForThePhone.Does.APPROVE -> waiting?.let { approveByVoice(it) }
            HeardForThePhone.Does.REJECT -> agentLoop.rejectProposedPlan()
            // A command for the phone in his enrolled voice goes through the planner and his approval
            // wall, as always (CONTINUOUS_PLAN §2.5). Talk to her is hers already: nothing is done there.
            HeardForThePhone.Does.MAYBE_COMMAND -> agentLoop.commandHeard(text, aloud, this)
        }
    }

    /**
     * Something was said out loud to her and her ears heard it. His enrolled voice, with the
     * phone unlocked, goes the way his voice messages go: while a plan he was asked about
     * waits, a yes or a no answers it and anything else is a new message ([ListenFor]); a plan
     * of hers he was not told about is not answered by a word he said before he heard it.
     * What the phone cannot be sure is his (any voice before his is enrolled, a guest or the
     * TV among them) and anything heard while the phone is locked is talk to her only: no
     * command, no yes to a plan, no answer to the app's question. The open microphone never
     * does more for a voice in the room than his lock screen would let it. Another voice is
     * talk to her only, and only while nothing of his is going on. Nothing is handed on once
     * the ears have closed or paused since it was heard.
     */
    private fun onEarsHeard(text: String, aloud: com.opendroid.ai.core.life.ears.HeardAloud) {
        if (!herEars.isOpen) return
        if (!aloud.fromHim) {
            agentLoop.anotherVoiceSaid(text, aloud, this)
            return
        }
        if (!aloud.provenHis || phoneLocked()) {
            agentLoop.processHeard(text, aloud.asTalkOnly(), this)
            return
        }
        val state = agentLoop.agentState.value
        if (state is AgentState.PlanProposed && state.plan.planId !in notYetAnnounced) {
            when (VoiceApprovalParser.parseAnswerOrRequest(text)) {
                VoiceApprovalIntent.APPROVE -> approveByVoice(state.plan.planId)
                VoiceApprovalIntent.REJECT -> agentLoop.rejectProposedPlan()
                VoiceApprovalIntent.NONE -> agentLoop.processHeard(text, aloud, this)
            }
            return
        }
        agentLoop.processHeard(text, aloud, this)
    }

    /** Whether the phone is locked (its keyguard is up): his lock screen stands between a voice in the room and his phone. */
    private fun phoneLocked(): Boolean = keyguardLocked(this)

    /**
     * His voice came in over hers ([com.opendroid.ai.core.life.ears.HerEars.Room.overHer]):
     * her voice trails off at the end of a word, as a person's does, instead of being cut.
     * That moves the speech generation on, as a stop does, so nothing more of a reply she is
     * still writing is said; what he says next is her next message.
     */
    private fun herVoiceCutOff() {
        approvalListenGate.disarm()
        // His voice is taking the floor: hers trails off at a word, and she is told where.
        textToSpeechEngine.trailOff()
        wakeTurn.onSpeechCutOff()
    }

    /**
     * The wake phrase was heard. He is about to talk, so whatever the phone was saying is
     * cut off. The wake reply is then spoken under an id of its own, and the microphone
     * opens when that one utterance has ended, not before: opened at once, as it used to
     * be, the recogniser hears the phone say "what" or "say it" and hands that over as
     * the start of his request, or as all of it. If no ending is reported in time the
     * deadline opens the microphone instead. [WakeTurn] keeps the order.
     */
    private fun onWakePhrase(heard: String) {
        val hers = lastConfig?.let { persona.isActive(it) } ?: personaActive
        lastWakeHeard = heard
        // Her name said to her is talking to her: what he says next is hers to hear, never a command for the phone.
        lastWakeWasHerName = hers && com.opendroid.ai.core.voice.WakeWordMatcher.saysHerName(heard)
        wakeTurn.onWakePhrase()
    }

    /** Runs [task] on the main thread, at once when already there: the recognisers live on it. */
    private fun onMainThread(task: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) task() else mainHandler.post(task)
    }

    /**
     * The microphone opens for what he says next, by whichever way he asked for it: the
     * wake reply has ended, or he tapped the floating button. While a plan waits for his
     * answer, that is what is listened for ([ListenFor]): a listen for a new request
     * would put Listening in the place of the proposal and lose it, and his "yes" would
     * arrive as a chat message, which withdraws the plan. Anything that is neither a yes
     * nor a no is a new request. With the phone [locked] nothing opens ([ListenFor.TalkOnly]):
     * whoever holds a locked phone gets no command and no yes out of it, and her ears, where
     * open, hear what is said as talk to her only ([onEarsHeard]).
     */
    private fun openMicrophoneForHim(
        why: com.opendroid.ai.core.mind.VoiceStop = com.opendroid.ai.core.mind.VoiceStop.HIS_MICROPHONE,
        locked: Boolean = phoneLocked()
    ) {
        val state = agentLoop.agentState.value
        when (val listenFor = ListenFor.whileIn(state, locked)) {
            // No listen follows, so the wake phrase's own listener is started again here, as a listen's end would.
            ListenFor.TalkOnly -> {
                wakeTurn.forgetReply()
                if (!hearingHim && !showFloatingButton) startWakeWordDetection()
            }
            // A plan of hers from a moment of her own that he was not told about is read
            // to him first, and his answer is listened for after it: a yes he says before
            // he has heard what it is to would run a plan unheard.
            is ListenFor.Answer -> if (listenFor.planId in notYetAnnounced && state is AgentState.PlanProposed) {
                announceApproval(state.plan, listenAfter = true)
            } else {
                startListeningForApproval(listenFor.planId, otherwiseARequest = true)
            }
            ListenFor.Request -> startListeningForQuery(why)
        }
    }

    /**
     * A listen that could not start because the phone cannot turn speech into text
     * offline is not left to end in silence: he tapped or spoke, and nothing would
     * happen. The reason is said once, by the phone's own voice, as the app's line.
     */
    private fun sayWhyNothingWasHeard(error: String) {
        if (error == PreferredRecognizer.OFFLINE_UNAVAILABLE) textToSpeechEngine.speak(error)
    }

    /**
     * What is said when the wake phrase is heard, and the words that were said. Without her, the
     * stock line (a word or two, never a wake phrase, so the recogniser that starts next cannot hear
     * it as a command or as another wake-up). With her on nothing at all: no sound and no words, and
     * null, so that the microphone opens at once ([WakeTurn]); her stream is told what the phone did
     * ([com.opendroid.ai.core.agent.FixedLines.heardWakePhrase]).
     */
    private fun speakWakeGreeting(utteranceId: String): String? {
        // Asked afresh each time: the card can be saved or removed without a settings change.
        val hers = lastConfig?.let { persona.isActive(it) } ?: personaActive
        val reply = fixedLines.wakeAnswer(hers) { "OpenDroid online." }
        if (reply == null) {
            tellHerOfWakePhrase(lastWakeHeard, lastWakeWasHerName)
            return null
        }
        textToSpeechEngine.speak(reply, utteranceId = utteranceId)
        return reply
    }

    /** Her stream is told of the wake phrase (her name, or the phone's own word), asleep or awake. Nothing is said or played. */
    private fun tellHerOfWakePhrase(heard: String, herName: Boolean) {
        val heardAt = System.currentTimeMillis()
        serviceScope.launch {
            val asleep = try {
                kotlinx.coroutines.withContext(Dispatchers.Default) { persona.isAsleepNow() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            fixedLines.heardWakePhrase(asleep, com.opendroid.ai.core.voice.WakeWordMatcher.phraseIn(heard), herName, heardAt)
        }
    }

    /**
     * Whether [transcript], heard by a microphone of the phone's while her mind runs, is her own voice from the
     * loudspeaker (or a line of the phone's): it reads like a line just said ([com.opendroid.ai.core.life.ears.HearingRules.soundsLikeThePhone]).
     * Such a transcript is not his and is not taken as a request: until the phone can tell his voice from hers there,
     * what he says over her on the loudspeaker is lost to it. Her voice never waits for that microphone
     * ([com.opendroid.ai.core.agent.FixedLines.MIC_OPEN_FACTS]).
     */
    private fun heardHerOwnVoice(transcript: String): Boolean {
        if (!mindPresence.live) return false
        val now = com.opendroid.ai.core.life.ears.HearingRules.now()
        return com.opendroid.ai.core.life.ears.HearingRules.soundsLikeThePhone(
            transcript, now, com.opendroid.ai.core.voice.VoiceOut.since(now - com.opendroid.ai.core.life.ears.HearingRules.ECHO_TEXT_MILLIS)
        )
    }

    /**
     * True when [transcript] is only the phone's own answer to the wake phrase, picked up by the
     * microphone: the line it just said. That is not something he said and is not run or stored as
     * his. With her on nothing was said, so nothing is taken for an echo. Asked only for the listen
     * that follows a wake reply, and once.
     */
    private fun isOwnWakeReply(transcript: String): Boolean = wakeTurn.isOwnReply(transcript)

    private fun startListeningForQuery(why: com.opendroid.ai.core.mind.VoiceStop = com.opendroid.ai.core.mind.VoiceStop.HIS_MICROPHONE) {
        // The listen the phone opened after he said her name: what he says is talk to her. His tap is not that.
        val toHer = why == com.opendroid.ai.core.mind.VoiceStop.WAKE_LISTEN && lastWakeWasHerName
        lastWakeWasHerName = false
        // Temporarily pause wake word to avoid hearing itself
        wakeWordDetector.stopListening()
        // He is about to speak (the bubble can be tapped while the phone is talking):
        // what is being said stops, and nothing more is said until the microphone has
        // closed, or the recogniser would write the phone's voice down as his words.
        wakeTurn.onMicrophoneOpening()
        approvalListenGate.disarm()
        // While her mind runs, the phone's listening stops no voice of hers, and her lines never wait for it to close
        // (TextToSpeechEngine says a line of her mind's as she wrote it). Without it, what is being said stops, and why her
        // voice stops here is told to her as it is: his tap, or the phone itself after his wake phrase.
        if (!mindPresence.live) {
            mindPresence.voiceStops(why)
            textToSpeechEngine.stop()
        }
        textToSpeechEngine.holdForMic()
        hearingHim = true
        // The button has the microphone: her ears give it up until the listen ends.
        herEars.lend(true)

        // Set agent state to Listening. The listen that follows her name is marked so: nothing of the app's shows it.
        com.opendroid.ai.core.voice.OpenMicrophones.listenIsForHer(toHer)
        agentLoop.setAgentState(AgentState.Listening)

        // Start speech recognizer for query input
        speechRecognitionEngine.startListening(
            onResult = { query ->
                hearingHim = false
                com.opendroid.ai.core.voice.OpenMicrophones.listenIsForHer(false)
                textToSpeechEngine.releaseMic()
                herEars.lend(com.opendroid.ai.core.voice.OpenMicrophones.open.value)
                if (isOwnWakeReply(query)) {
                    // The microphone heard the phone, not him: nothing was asked.
                    agentLoop.setAgentState(AgentState.Idle)
                } else if (heardHerOwnVoice(query)) {
                    // It heard her own voice from the loudspeaker: not his words, and nothing is asked. She is told, plainly.
                    agentLoop.setAgentState(AgentState.Idle)
                    fixedLines.tell(com.opendroid.ai.core.agent.FixedLines.OWN_VOICE_HEARD_TOLD)
                } else if (toHer) {
                    // He said her name and then this: talk to her, whatever its words.
                    agentLoop.processSaidToHer(query, this)
                } else {
                    agentLoop.processQuery(query, this)
                }
                // Resume wake word detection only if floating button is disabled
                if (!showFloatingButton) {
                    startWakeWordDetection()
                } else {
                    agentLoop.setAgentState(AgentState.Idle)
                }
            },
            onError = { error ->
                hearingHim = false
                com.opendroid.ai.core.voice.OpenMicrophones.listenIsForHer(false)
                textToSpeechEngine.releaseMic()
                herEars.lend(com.opendroid.ai.core.voice.OpenMicrophones.open.value)
                wakeTurn.forgetReply()
                agentLoop.setAgentState(AgentState.Idle)
                sayWhyNothingWasHeard(error)
                // Resume wake word detection only if floating button is disabled
                if (!showFloatingButton) {
                    startWakeWordDetection()
                }
            }
        )
    }

    /**
     * His yes, said aloud, to the plan [planId]. A plan that only the card may approve
     * ([AgentState.PlanProposed.onCardOnly]) is not run by it: the words a macro of it sends
     * are on the card and were not read to him, so he is sent there. His no is taken aloud.
     */
    private fun approveByVoice(planId: String) {
        if (onCardOnly(planId)) {
            val hers = lastConfig?.let { persona.isActive(it) } ?: personaActive
            // The phone's own words in the phone's voice; with her on her stream is told what the phone told him.
            textToSpeechEngine.speak(fixedLines.cardOnly(hers) { PlanApprovalSummary.APPROVE_ON_CARD })
            return
        }
        agentLoop.approveProposedPlan(this, planId)
    }

    /** Whether the plan [planId] waits for his answer and only the card may approve it ([AgentState.PlanProposed.onCardOnly]). */
    private fun onCardOnly(planId: String): Boolean =
        (agentLoop.agentState.value as? AgentState.PlanProposed)?.takeIf { it.plan.planId == planId }?.onCardOnly == true

    /**
     * One-shot reply capture after the spoken approval prompt. Unrecognized
     * speech (or an error) is a deliberate no-op: the plan stays in
     * PlanProposed with the visual modal still on screen. Never a grant path -
     * nothing spoken may widen the allowlist.
     *
     * [otherwiseARequest] is for the listen that follows the wake phrase, or a tap on the
     * floating button, while a plan waits: he may have opened the microphone to answer,
     * or to ask for something else. What is neither a yes nor a no is then handed on as
     * a new request, unless it is only the phone's own wake reply coming back through
     * the microphone. In that listen a no has to be all he said: "stop the music" and
     * "cancel my alarm" are requests, not his answer to the plan.
     */
    private fun startListeningForApproval(planId: String, otherwiseARequest: Boolean = false) {
        wakeWordDetector.stopListening()
        wakeTurn.onMicrophoneOpening()
        // Nothing is said while this microphone is open: a result or another line spoken
        // into it could be taken for his yes or no.
        textToSpeechEngine.holdForMic()
        hearingHim = true
        herEars.lend(true)
        // Her live voice does not wait for a microphone: a yes or a no heard while it sounded is not his answer.
        val herMindRuns = mindPresence.live
        if (herMindRuns && herVoiceWatch == null) {
            herVoiceWatch = serviceScope.launch {
                textToSpeechEngine.herVoice.speaking.collect { speaking -> herVoiceInListen.voice(speaking) }
            }
        }
        herVoiceInListen.open(herMindRuns && textToSpeechEngine.herVoice.speaking.value)
        speechRecognitionEngine.startListening(
            onResult = { utterance ->
                hearingHim = false
                textToSpeechEngine.releaseMic()
                herEars.lend(com.opendroid.ai.core.voice.OpenMicrophones.open.value)
                val herVoiceSounded = herVoiceInListen.close()
                val heard = if (otherwiseARequest) {
                    VoiceApprovalParser.parseAnswerOrRequest(utterance)
                } else {
                    VoiceApprovalParser.parse(utterance)
                }
                if (com.opendroid.ai.core.voice.HerVoiceInListen.notHis(heard, herVoiceSounded)) {
                    // A yes or a no, heard while her own voice sounded: the plan goes on waiting for him, and she is told.
                    fixedLines.tell(com.opendroid.ai.core.agent.FixedLines.NOT_HIS_ANSWER_TOLD)
                } else when (heard) {
                    VoiceApprovalIntent.APPROVE -> approveByVoice(planId)
                    VoiceApprovalIntent.REJECT -> agentLoop.rejectProposedPlan()
                    VoiceApprovalIntent.NONE ->
                        if (otherwiseARequest && !isOwnWakeReply(utterance)) agentLoop.processQuery(utterance, this)
                }
                if (!showFloatingButton) startWakeWordDetection()
            },
            onError = { error ->
                hearingHim = false
                textToSpeechEngine.releaseMic()
                herEars.lend(com.opendroid.ai.core.voice.OpenMicrophones.open.value)
                herVoiceInListen.close()
                wakeTurn.forgetReply()
                sayWhyNothingWasHeard(error)
                if (!showFloatingButton) startWakeWordDetection()
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (asleepAtStart) {
            // She sleeps by his Stop: nothing of hers starts. A start the app asked of Android in the
            // foreground must still show its notification for a moment, or Android takes it for a fault.
            if (intent != null) keepAndroidsForegroundRule()
            stopSelf()
            return START_NOT_STICKY
        }
        // The service is already stopping; a sticky restart would only be refused again.
        if (!foregroundStarted) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP_OUTING) {
            // He pressed Stop on the notification: her outing ends.
            outings.stop(com.opendroid.ai.core.life.HerLog.EndedBy.STOP)
            return START_STICKY
        }
        if (intent?.action == ACTION_LET_OUTING) {
            // He let her go: the outing she asked for starts, if it still may.
            serviceScope.launch(Dispatchers.Default) { outings.letHer() }
            return START_STICKY
        }
        if (intent?.action == ACTION_OUTING_NOT_NOW) {
            serviceScope.launch(Dispatchers.Default) { outings.notNow() }
            return START_STICKY
        }
        if (intent?.action == ACTION_EARS_MUTE) {
            // "Mute 1 h": her ears close for an hour, and open again by themselves after it.
            herEars.mute(System.currentTimeMillis() + com.opendroid.ai.core.life.ears.EarsGate.MUTE_MILLIS)
            nudgeEars()
            return START_STICKY
        }
        // Started from the front (an activity of the app, or "Eyes and ears"): promoted again, so
        // that it holds the camera and the microphone where a start from the background left
        // them out, or where he granted them since. The app starts it on every resume, so a
        // start that would add nothing changes nothing.
        val fromSeat = intent?.getBooleanExtra(EXTRA_FROM_SEAT, false) == true
        if ((intent?.getBooleanExtra(EXTRA_FROM_FOREGROUND, false) == true || fromSeat) && lacksAGrantedType()) {
            startForegroundCompat(fromForeground = true)
            refreshNotification()
            // Holding the microphone again, her ears may open.
            nudgeEars()
            // The wake phrase listener waits for the microphone (startWakeWordDetection).
            if (!hearingHim && !showFloatingButton) startWakeWordDetection()
        }
        if (intent?.action == ACTION_EYES_AND_EARS) return START_STICKY
        if (intent?.action == ACTION_TRIGGER_RECORD) {
            // Behind his lock screen the side button or a tap proves nothing of who holds the phone: no microphone opens for a
            // command or a yes then ([ListenFor.TalkOnly]), and nothing of hers is stopped for one.
            val locked = phoneLocked()
            // He called her up with his side button (her seat, OS2): it reaches her stream as a touch of his, and her ears open for
            // him as for his button; with the phone locked, as the button held behind his lock screen. No sound, no line and no
            // bubble answer for her: whatever comes of it is hers.
            if (intent.getBooleanExtra(EXTRA_CALLED_UP, false)) phoneEvent(com.opendroid.ai.core.mind.PhoneKinds.calledUp(locked))
            if (!locked) {
                // The floating button was tapped. It can be tapped while the phone is talking,
                // the approval prompt included: what is being said stops first, or the
                // recogniser would take the prompt's own "approve or cancel" for his answer.
                // While her mind runs her voice is hers: his tap opens the microphone and stops only the phone's own line
                // (her ears listen while she talks); without her mind it stops what is being said, as it always did.
                approvalListenGate.disarm()
                if (mindPresence.live) {
                    textToSpeechEngine.stopPhoneLines()
                } else {
                    mindPresence.voiceStops(com.opendroid.ai.core.mind.VoiceStop.HIS_MICROPHONE)
                    textToSpeechEngine.stop()
                }
            }
            openMicrophoneForHim(locked = locked)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    /**
     * He swiped the app away. Her service goes with the task, so the heartbeat is pushed now
     * rather than at the next throttled tick: minutes of her life instead of a quarter of an hour.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (personaActive) {
            heartbeatPushedAt = 0L
            pushHeartbeat()
        }
        super.onTaskRemoved(rootIntent)
    }

    /**
     * A foreground start that finds her asleep by his Stop: the special-use notification for a
     * moment, and nothing else (no microphone, camera, voice or beat), then it goes.
     */
    private fun keepAndroidsForegroundRule() {
        try {
            createNotificationChannel()
            val notification = createNotification()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                androidx.core.app.ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            android.util.Log.w("OpenDroidService", "The asleep start was not shown: ${e.javaClass.simpleName}")
        }
    }

    // When her heartbeat was last pushed ahead from here.
    @Volatile private var heartbeatPushedAt = 0L

    /** Pushes her heartbeat ahead, at most every [Heartbeat.PUSH_EVERY_MILLIS], while this service runs. */
    private fun pushHeartbeat() {
        val now = System.currentTimeMillis()
        if (now - heartbeatPushedAt < Heartbeat.PUSH_EVERY_MILLIS) return
        heartbeatPushedAt = now
        try {
            Heartbeat.arm(applicationContext, now)
        } catch (e: Exception) {
            android.util.Log.w("OpenDroidService", "Her heartbeat was not set: ${e.javaClass.simpleName}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        running = false
        mindRunning = false
        // Her mind stops first, while its loop is still the one joined: her ears and her voice are let go of it, the
        // phone's events are no longer watched, what he said to her is written to the chat, and its timeline is zeroed (I6).
        // Only then is the service's scope cancelled, which would otherwise end her loop behind the wiring's back.
        // Her next stream is told that it was the app that closed, not his switching her off.
        mindWiring?.endsBecause = com.opendroid.ai.core.mind.StreamEnd.APP_CLOSED
        applyMind(false)
        // Her doing: line goes with her mind: nothing of it is shown once she is gone.
        com.opendroid.ai.core.mind.HerDoing.forget()
        // A look at her mind that was still on its way to the main thread starts nothing on a service that is gone.
        mindSwitch = null
        mindWiring = null
        serviceScope.cancel()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            (audioModeListener as? android.media.AudioManager.OnModeChangedListener)?.let { listener ->
                runCatching { (getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)?.removeOnModeChangedListener(listener) }
            }
            audioModeListener = null
        }
        wakeTurn.close()
        if (!foregroundStarted) return
        // Her space goes to sleep with the service: an outing breaks off and none starts.
        outings.shutDown()
        // Her ears close with it, and the day's counts are written down.
        herEars.room = null
        herEars.shutDown()
        cameraArm.held(false)
        releaseOutingWakeLock()
        awake.giveBack()
        wakeWordDetector.destroy()
        speechRecognitionEngine.destroy()
        textToSpeechEngine.destroy()
    }

    /**
     * The channel of the permanent notification. Its id stays as it was, so what he set for
     * it carries over; creating it again with the same id, as every start does, renames it
     * on his phone.
     */
    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            SERVICE_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = SERVICE_CHANNEL_DESCRIPTION
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    /**
     * The permanent notification, worded from what is true when it is built
     * ([ServiceNotificationText]). It is built once before the settings have been read,
     * when it carries the app's name and claims nothing, and again whenever the settings
     * or her card change and whenever the wake phrases start or stop being heard
     * ([refreshNotification]).
     */
    private fun createNotification(): Notification {
        val config = lastConfig
        val text = if (config == null) {
            ServiceNotificationText.starting(applicationInfo.loadLabel(packageManager).toString())
        } else {
            // Asked of the detector, not worked out from the settings: it is not listening
            // while a command or an answer is taken down, without the microphone, or on a
            // phone that has no recogniser.
            val detector = if (::wakeWordDetector.isInitialized) wakeWordDetector else null
            ServiceNotificationText.of(
                herName = com.opendroid.ai.core.persona.PersonaPrompts.BADGE.takeIf { persona.isActive(config) },
                listening = detector?.isHearing == true,
                phrases = detector?.phrases.orEmpty(),
                cannotHearOffline = detector?.cannotHearOffline == true
            )
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(text.title)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        // While she is out on her own it says what she is doing, where and for how long, with Stop.
        val outing = if (::herNow.isInitialized) {
            com.opendroid.ai.core.life.HerNow.notificationText(herNow.now.value, System.currentTimeMillis())
        } else {
            null
        }
        if (outing != null) {
            val stop = android.app.PendingIntent.getService(
                this, 1, Intent(this, OpenDroidService::class.java).setAction(ACTION_STOP_OUTING),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val since = (herNow.now.value as? com.opendroid.ai.core.life.HerNow.Now.Doing)?.sinceMillis
            builder.setContentText(outing).addAction(0, "Stop", stop)
            if (since != null) builder.setWhen(since).setShowWhen(true).setUsesChronometer(true)
        } else if (withDoing(builder, doingLine(), earsLine())) {
            // Her own words, as she wrote them in her doing: line; what the phone listens with stays beside them.
        } else if (earsLine() != null) {
            builder.setContentText(earsLine())
        } else if (text.line.isNotEmpty()) {
            builder.setContentText(text.line).setStyle(NotificationCompat.BigTextStyle().bigText(text.full))
        }
        // While her ears are open, or only paused, he can mute them for an hour from here.
        if (::herEars.isInitialized && herEars.holdsTheMic) {
            val mute = android.app.PendingIntent.getService(
                this, 5, Intent(this, OpenDroidService::class.java).setAction(ACTION_EARS_MUTE),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, EARS_MUTE, mute)
        }
        // After a start from the background the camera and the microphone wait for his tap.
        if (needsEyesAndEars()) {
            val rearm = android.app.PendingIntent.getActivity(
                this, 4, Intent(this, com.opendroid.ai.ui.EyesAndEarsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, EYES_AND_EARS, rearm)
        }
        return builder.build()
    }

    /**
     * Her latest doing: line while it is fresh, in her own words, where his settings show her words
     * in notifications; null while there is none, while they keep them out, or while she is off.
     */
    private fun doingLine(): String? {
        val config = lastConfig ?: return null
        if (!persona.isActive(config)) return null
        return com.opendroid.ai.core.mind.HerDoing.inNotification(com.opendroid.ai.core.mind.HerDoing.now.value, System.currentTimeMillis(), config.checkInShowsText)
    }

    /** "Yume is awake · listening on this phone" while her ears are open, or why they are paused; null while closed. */
    private fun earsLine(): String? {
        if (!::herEars.isInitialized) return null
        val config = lastConfig ?: return null
        if (!persona.isActive(config)) return null
        return ServiceNotificationText.ears(com.opendroid.ai.core.persona.PersonaPrompts.BADGE, herEars.status.value)
    }

    /** Asks him to let an outing of hers start: what kind and for how long, never her words. */
    private fun showOutingAsk(kind: com.opendroid.ai.core.life.HerLog.Kind, maxMinutes: Int, camera: String) {
        val (manager, open) = ownTimeChannel(this)
        fun action(action: String, code: Int) = android.app.PendingIntent.getService(
            this, code, Intent(this, OpenDroidService::class.java).setAction(action),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val notification = CheckInNotification.buildOutingAsk(
            context = this,
            channelId = CHECK_IN_CHANNEL_ID,
            text = CheckInNotification.outingAskText(
                com.opendroid.ai.core.persona.PersonaPrompts.BADGE, kind.word, maxMinutes,
                com.opendroid.ai.core.persona.PersonaOwnTime.OUTING_ASK_WAITS_MINUTES,
                camera
            ),
            letHer = action(ACTION_LET_OUTING, 2),
            notNow = action(ACTION_OUTING_NOT_NOW, 3),
            open = open,
            timeoutMillis = com.opendroid.ai.core.life.OutingHost.ASK_WAITS_MILLIS
        )
        try {
            manager.notify(OUTING_ASK_NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Notifications are switched off for the app: he cannot be asked, and it does not start.
        }
    }

    // Held while an outing of hers runs, always with a limit.
    private var outingWakeLock: android.os.PowerManager.WakeLock? = null

    // Held while her mind runs: a beat, a moment and a pass of hers are her own work.
    private val awake by lazy { HerPower.Awake(this) }

    /**
     * Keeps the phone from dozing while her mind runs. Taken again at every look of the
     * service, so the limit starts over while she is busy, and let go when her mind stops.
     */
    private fun holdForHerOwnWork() {
        if (mindRunning) awake.take(HerPower.Awake.CAP_MILLIS) else awake.giveBack()
    }

    /**
     * Keeps the phone from sleeping while she is out on her own, so an outing finishes
     * with the screen off: a partial wake lock, taken with the outing's longest length plus
     * a minute as its limit and taken again at each change (every step starts the limit
     * over), and let go when the outing ends.
     */
    private fun holdForOuting(now: com.opendroid.ai.core.life.HerNow.Now) {
        val out = now as? com.opendroid.ai.core.life.HerNow.Now.Doing
        if (out == null) {
            releaseOutingWakeLock()
            return
        }
        val limit = outingWakeLockMillis(lastConfig)
        try {
            val power = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            val lock = outingWakeLock ?: power.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "opendroid:her-outing").apply {
                setReferenceCounted(false)
            }
            outingWakeLock = lock
            // Not counted by reference: taken again, the one lock gets the new limit.
            lock.acquire(limit)
        } catch (e: Exception) {
            android.util.Log.w("OpenDroidService", "The phone was not kept awake for her outing: ${e.javaClass.simpleName}")
        }
    }

    private fun releaseOutingWakeLock() {
        try {
            outingWakeLock?.takeIf { it.isHeld }?.release()
        } catch (e: Exception) {
            // Released by its limit already.
        }
        outingWakeLock = null
    }

    /** Puts the notification as it reads now in the place of the one the service started with. */
    private fun refreshNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            manager.notify(NOTIFICATION_ID, createNotification())
        } catch (e: SecurityException) {
            // Notifications are switched off for the app; the service runs all the same.
        }
    }
}
