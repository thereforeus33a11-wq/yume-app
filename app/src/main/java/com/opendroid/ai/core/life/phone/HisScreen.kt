package com.opendroid.ai.core.life.phone

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import androidx.core.content.edit
import com.opendroid.ai.accessibility.LentScreenHands
import com.opendroid.ai.accessibility.MlKitPixelReader
import com.opendroid.ai.accessibility.OpenDroidAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import com.opendroid.ai.core.life.vision.Capture
import com.opendroid.ai.core.life.vision.Perceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * His screen, lent to her, on the phone ([PhoneTime]): his apps of [HisApps] that are installed,
 * the phone's state, the accessibility service's hands, the watch on his screen while it is lent,
 * the sound, and giving the screen back. Thin: what is decided is decided in this package's pure
 * parts ([LendRules], [LendWatch], [LookOnly], [HumanMotion], [Fronts]).
 *
 * The accessibility service tells it what happens on the screen ([onEvent], [onScreenOff],
 * [onUnlocked]): that is when he last touched the phone, and, while it is lent, the signals that
 * end it.
 */
@Singleton
class HisScreen @Inject constructor(@ApplicationContext private val context: Context) : PhoneTime {

    /** When something of his last touched the phone: taps, texts, windows and his scrolling ([HisHand]). */
    private val hand = HisHand()
    @Volatile private var listener: ((LendWatch.Signal) -> Unit)? = null

    /** True while her outing is on his screen: the habit engine learns nothing from it. */
    val lent: Boolean get() = listener != null

    private val main = Handler(Looper.getMainLooper())

    override val ownPackage: String get() = context.packageName

    private fun service(): OpenDroidAccessibilityService? = OpenDroidAccessibilityService.getInstance()

    // ── What the accessibility service tells ─────────────────────────────────────────────

    /** An event on the screen, as the accessibility service got it. */
    fun onEvent(type: Int, packageName: String, atMillis: Long) {
        val watching = listener
        // His hand: something of his touched the phone, in this app too, his scrolling in the app in front among it.
        hand.event(kindOf(type), packageName, atMillis, lent = watching != null)
        if (watching == null) return
        // Her sight looks again sooner when the screen says it changed.
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            sight?.poke()
        }
        when (type) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> watching(LendWatch.Signal.Touch(atMillis))
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ->
                watching(LendWatch.Signal.Interaction(atMillis, packageName))
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED -> front(atMillis)?.let(watching)
        }
    }

    fun onScreenOff(atMillis: Long) {
        hand.touched(atMillis)
        listener?.invoke(LendWatch.Signal.ScreenOff(atMillis))
    }

    fun onUnlocked(atMillis: Long) {
        hand.touched(atMillis)
    }

    private fun kindOf(type: Int): HisHand.Event = when (type) {
        AccessibilityEvent.TYPE_VIEW_CLICKED -> HisHand.Event.CLICK
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> HisHand.Event.LONG_CLICK
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> HisHand.Event.TEXT
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> HisHand.Event.TOUCH
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> HisHand.Event.WINDOW
        AccessibilityEvent.TYPE_VIEW_SCROLLED -> HisHand.Event.SCROLL
        AccessibilityEvent.TYPE_VIEW_SELECTED -> HisHand.Event.SELECTED
        AccessibilityEvent.TYPE_VIEW_FOCUSED -> HisHand.Event.FOCUSED
        else -> HisHand.Event.OTHER
    }

    private fun front(atMillis: Long): LendWatch.Signal.Front? {
        val service = service() ?: return null
        val metrics = context.resources.displayMetrics
        val (front, over) = Fronts.of(
            LentScreenHands.windowsOf(service),
            metrics.widthPixels, metrics.heightPixels, ownPackage
        )
        return LendWatch.Signal.Front(atMillis, front, over)
    }

    // ── PhoneTime ───────────────────────────────────────────────────────────────────────

    override fun installed(): Map<HisApps.App, String> {
        val pm = context.packageManager
        val found = LinkedHashMap<HisApps.App, String>()
        for (app in HisApps.ALL) {
            val pkg = app.packages.firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: continue
            found[app] = pkg
        }
        // 1.0.16: every other app his launcher shows, by its label. Not the screens that are his to answer
        // (the store, Settings, sign-ins, payments), not the call screens, not her own app and not the launcher.
        val skip = HisApps.ALL.flatMap { it.packages }.toSet() + HisApps.GATE_PACKAGES + HisApps.CALL_PACKAGES + ownPackage + launchers()
        val others = try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg in skip) return@mapNotNull null
                    val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                    if (label.isEmpty()) null else HisApps.ofLabel(label, pkg)
                }
                .distinctBy { it.packages.first() }
                .sortedBy { it.name.lowercase() }
        } catch (e: Exception) {
            emptyList()
        }
        HisApps.others = others
        others.forEach { found[it] = it.packages.first() }
        return found
    }

    override fun phone(): LendRules.Phone {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        return LendRules.Phone(
            screenOn = PhoneState.screenOn(context),
            unlocked = PhoneState.unlocked(context),
            inCall = PhoneState.inCall(context),
            // Her own sound is off while she is on his screen: what plays then is not his.
            hisSound = listener == null && audio?.isMusicActive == true,
            lastTouchedAt = hand.lastTouchedAt,
            hands = service() != null
        )
    }

    override suspend fun inFront(): PhoneTime.Before {
        val service = service() ?: return PhoneTime.Before.Unknown
        val metrics = context.resources.displayMetrics
        val (front, _) = Fronts.of(LentScreenHands.windowsOf(service), metrics.widthPixels, metrics.heightPixels, "")
        return when {
            front.isBlank() -> PhoneTime.Before.Unknown
            front in launchers() -> PhoneTime.Before.Home
            else -> PhoneTime.Before.App(front)
        }
    }

    override val hands: PhoneSpace.Hands = object : PhoneSpace.Hands {
        override suspend fun open(packageName: String): Boolean = withContext(Dispatchers.Main) {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return@withContext false
            try {
                // From the service, which may start an activity: his app's task comes to the front as it was.
                (service() ?: context).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (e: Exception) {
                Log.w(TAG, "His app did not open: ${e.javaClass.simpleName}")
                false
            }
        }

        override suspend fun screen(): Screen? {
            val read = withContext(Dispatchers.Main) { service()?.let { LentScreenHands.read(it, System.currentTimeMillis()) } } ?: return null
            return withPixels(read)
        }

        override suspend fun touch(touch: HumanMotion.Touch): Boolean {
            val service = service() ?: return false
            return LentScreenHands.touch(service, touch)
        }

        override suspend fun back(): Boolean = withContext(Dispatchers.Main) {
            service()?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) == true
        }

        override suspend fun search(field: ScreenNode, words: String): Boolean = withContext(Dispatchers.Main) {
            service()?.let { LentScreenHands.search(it, field, words) } == true
        }

        override suspend fun type(field: ScreenNode, words: String): Boolean = withContext(Dispatchers.Main) {
            service()?.let { LentScreenHands.type(it, field, words) } == true
        }

        override suspend fun home(): Boolean = withContext(Dispatchers.Main) {
            service()?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) == true
        }

        // 1.0.16: she finds an app on his home screen or in his drawer, as a person does, not by a launch shortcut.
        override val findsByHand: Boolean get() = true
    }

    /** Her continuous sight while an outing runs (1.0.20); the loop is the outing's, and it is closed with it. */
    @Volatile private var sight: Perceiver? = null

    override fun sight(goal: Set<String>, scope: CoroutineScope): Perceiver? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val metrics = context.resources.displayMetrics
        return Perceiver(
            shoot = {
                val service = service()
                if (service == null) {
                    Capture.None("the app's accessibility service is off")
                } else {
                    withContext(Dispatchers.Main) {
                        val systemOver = Fronts.of(LentScreenHands.windowsOf(service), metrics.widthPixels, metrics.heightPixels, ownPackage).second
                        LentScreenHands.shot(service, systemOver) { System.currentTimeMillis() }
                    }
                }
            },
            read = { withContext(Dispatchers.Main) { service()?.let { LentScreenHands.read(it, System.currentTimeMillis()) } } },
            scope = scope,
            clock = System::currentTimeMillis,
            goal = goal,
            pixels = MlKitPixelReader { metrics.widthPixels }
        ).also { sight = it }
    }

    /**
     * Where the node tree says too little (a game, a drawn or web screen, a launcher that hides its labels), the words
     * read off the picture of the screen on the phone are added as nodes at the places they are (1.0.20). Never where a
     * password box is on the screen, and never from a protected window.
     */
    private suspend fun withPixels(read: Screen): Screen {
        val eyes = sight ?: return read
        if (!LauncherSeen.sparse(read) || read.nodes.any { it.password }) return read
        eyes.now(PIXEL_FRESH_MILLIS)
        val extra = eyes.pixelNodes().filter { p -> read.nodes.none { it.bounds == p.bounds } }
        return if (extra.isEmpty()) read else read.copy(nodes = read.nodes + extra)
    }

    override suspend fun frame(packageName: String): PhoneTime.Frame {
        val service = service() ?: return PhoneTime.Frame.None("the app's accessibility service is off")
        return withContext(Dispatchers.Main) {
            val metrics = context.resources.displayMetrics
            // A heads-up or the shade over the app holds his messages: no picture is taken while one is up.
            val systemOver = Fronts.of(LentScreenHands.windowsOf(service), metrics.widthPixels, metrics.heightPixels, ownPackage).second
            LentScreenHands.frame(service, packageName, systemOver)
        }
    }

    override fun watch(app: String, onSignal: (LendWatch.Signal) -> Unit): AutoCloseable {
        listener = onSignal
        val service = service()
        main.post {
            service?.showLendBar("Yume · $app · looking only · touch the phone to take it back") {
                listener?.invoke(LendWatch.Signal.Touch(System.currentTimeMillis()))
            }
        }
        // A call and the screen are looked at each second as well: not every phone tells them by an event.
        val poll = object : Runnable {
            override fun run() {
                val watching = listener ?: return
                val phone = phone()
                val now = System.currentTimeMillis()
                if (!phone.screenOn || !phone.unlocked) watching(LendWatch.Signal.ScreenOff(now))
                if (phone.inCall) watching(LendWatch.Signal.Call(now))
                main.postDelayed(this, POLL_MILLIS)
            }
        }
        main.postDelayed(poll, POLL_MILLIS)
        return AutoCloseable {
            listener = null
            main.removeCallbacks(poll)
            main.post { service()?.hideLendBar() }
        }
    }

    override suspend fun giveBack(before: PhoneTime.Before, herPackage: String, hers: Boolean): PhoneTime.GaveBack = withContext(Dispatchers.Main) {
        val service = service()
        val metrics = context.resources.displayMetrics
        val front = service?.let { Fronts.of(LentScreenHands.windowsOf(it), metrics.widthPixels, metrics.heightPixels, "").first }.orEmpty()
        val elsewhere = front.isNotBlank() && front != herPackage && front != ownPackage
        // Somewhere else already, by his own doing: what is in front is his, and stays.
        if (elsewhere && !hers) return@withContext PhoneTime.GaveBack(PhoneTime.GaveBack.How.LEFT, "not touched: he was already somewhere else")
        // Somewhere else by a move of hers (a link to another app, a back out of it, her app still opening): his screen is put back all the same.
        val note = if (elsewhere) ", after her own move had left the app" else ""
        val starter: Context = service ?: context
        try {
            when (before) {
                is PhoneTime.Before.App -> {
                    if (before.packageName == herPackage && !elsewhere) {
                        return@withContext PhoneTime.GaveBack(PhoneTime.GaveBack.How.AS_IT_WAS, "his app, where it was")
                    }
                    val intent = context.packageManager.getLaunchIntentForPackage(before.packageName)
                    if (intent == null) {
                        starter.startActivity(home())
                        return@withContext PhoneTime.GaveBack(PhoneTime.GaveBack.How.GIVEN, "home$note")
                    }
                    starter.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    PhoneTime.GaveBack(PhoneTime.GaveBack.How.GIVEN, "his app$note")
                }
                else -> {
                    starter.startActivity(home())
                    PhoneTime.GaveBack(PhoneTime.GaveBack.How.GIVEN, "home$note")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "His screen was not given back: ${e.javaClass.simpleName}")
            PhoneTime.GaveBack(PhoneTime.GaveBack.How.FAILED, "not given back: android refused")
        }
    }

    private fun home(): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    override fun quiet(): AutoCloseable {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return AutoCloseable { }
        val was = try {
            audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        } catch (e: Exception) {
            return AutoCloseable { }
        }
        // The mark first, written through at once: an app stopped mid-outing puts his sound back when it is up again (restoreLeftovers).
        // commit(), not the KTX edit: its answer says whether the mark is on the disk, and nothing is muted unless it is.
        @SuppressLint("UseKtx")
        val marked = marks().edit().putInt(QUIET_WAS, was).commit()
        if (!marked) return AutoCloseable { }
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        } catch (e: Exception) {
            // Do Not Disturb can refuse it: then the sound is as he had it.
            marks().edit { remove(QUIET_WAS) }
            return AutoCloseable { }
        }
        return AutoCloseable {
            try {
                // Put back only what she took: a volume he set meanwhile stays his.
                QuietMark.restore(was, audio.getStreamVolume(AudioManager.STREAM_MUSIC))?.let { audio.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) }
            } catch (e: Exception) {
                Log.w(TAG, "The sound was not put back: ${e.javaClass.simpleName}")
            } finally {
                marks().edit { remove(QUIET_WAS) }
            }
        }
    }

    override fun restoreLeftovers() {
        if (listener != null) return
        val marks = marks()
        if (!marks.contains(QUIET_WAS)) return
        val was = marks.getInt(QUIET_WAS, -1)
        try {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audio != null) {
                QuietMark.restore(was, audio.getStreamVolume(AudioManager.STREAM_MUSIC))?.let {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0)
                    Log.i(TAG, "His sound, left at nothing by an outing broken off, is put back")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "The sound left by an outing was not put back: ${e.javaClass.simpleName}")
        } finally {
            marks.edit { remove(QUIET_WAS) }
        }
    }

    override fun pauseHerSound(always: Boolean): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            if (!always && !audio.isMusicActive) return false
            val at = android.os.SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Her sound was not paused: ${e.javaClass.simpleName}")
            false
        }
    }

    override suspend fun clearShade(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return withContext(Dispatchers.Main) {
            service()?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) == true
        }
    }

    private fun marks() = context.getSharedPreferences(MARKS, Context.MODE_PRIVATE)

    override fun launchers(): Set<String> = try {
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.activityInfo?.packageName }.toSet()
    } catch (e: Exception) {
        emptySet()
    }

    override fun keyboards(): Set<String> = try {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.enabledInputMethodList?.map { it.packageName }?.toSet().orEmpty()
    } catch (e: Exception) {
        emptySet()
    }

    private companion object {
        const val PIXEL_FRESH_MILLIS = 600L
        const val TAG = "HisScreen"
        const val POLL_MILLIS = 1_000L

        /** What an outing on his screen leaves to be put back if the app is stopped in it: his volume before. */
        const val MARKS = "his_screen_lent"
        const val QUIET_WAS = "quiet_was"
    }
}
