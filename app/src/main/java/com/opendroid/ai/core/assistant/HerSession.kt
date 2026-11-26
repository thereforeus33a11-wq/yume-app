package com.opendroid.ai.core.assistant

import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.text.InputType
import android.util.Log
import android.view.View
import com.opendroid.ai.core.alive.PhoneHealth
import com.opendroid.ai.core.life.eyes.Describe
import com.opendroid.ai.core.life.eyes.HerSight
import com.opendroid.ai.core.mind.Looked
import com.opendroid.ai.core.mind.MindPresence
import com.opendroid.ai.core.service.OpenDroidService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/**
 * He called her up with his side button (OS2): her session. It opens her space (her app) and her
 * ears for him, as his button does, with no greeting, no sound and no bubble: nothing answers for
 * her, and whatever comes of it is hers. A sleep of his Stop ends here (I17), with the phone
 * unlocked only ([wakes]): behind his lock screen the button proves nothing of who holds the phone,
 * so a sleep of his Stop goes on, no microphone opens for a command or a yes
 * ([OpenDroidService.callUp]), and her app is not opened behind it. Android's own unlock is asked
 * for instead ([HisUnlockActivity]): only his unlock, in answer to the hold, opens her app, and
 * that is him opening her. The same holds for the lock screen's own way to her
 * ([HerAssistantService.onLaunchVoiceAssistFromKeyguard]), which shows this session.
 *
 * A show that an app on his screen asks for itself ([byAnApp]: Activity.showAssist, or its own
 * voice interaction) is not him: it wakes nothing, opens nothing, and hands her nothing of his
 * screen.
 *
 * What Android hands her seat of his screen reaches her stream ([HisScreen]): the app's name and
 * its text where "Use text from screen" is on, and the screenshot where "Use screenshot" is on, both
 * in his Digital assistant settings and both on unless he turned them off (Android's own default).
 * Only with the phone unlocked, and never while she sleeps by his Stop ([handsOver]): nothing of his
 * screen goes anywhere then, her ages check and its describer included. The picture reaches nothing
 * until her ages check has passed it (I18). Nothing of it is written to disk. The session shows no
 * window of its own.
 */
class HerSession(context: Context) : VoiceInteractionSession(context) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Parts {
        fun mindPresence(): MindPresence
        fun herSight(): HerSight
    }

    private val parts by lazy { EntryPointAccessors.fromApplication(context.applicationContext, Parts::class.java) }
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())
    private var shownAt = 0L

    override fun onCreate() {
        super.onCreate()
        // No window of hers over his screen: her space is her app.
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        shownAt = System.currentTimeMillis()
        // An app on his screen asked for this show itself: not him. Nothing wakes, opens or is handed over.
        byAnAppNow = byAnApp(showFlags)
        if (byAnAppNow) {
            handler.postDelayed({ hide() }, HAND_OVER_MILLIS)
            return
        }
        showing = true
        val locked = OpenDroidService.keyguardLocked(context)
        startedNow = try {
            OpenDroidService.callUp(context, locked)
        } catch (e: Exception) {
            Log.w(TAG, "Her service was not started from the side button: ${e.javaClass.simpleName}")
            false
        }
        try {
            // Unlocked: her app opens, his call. Locked: Android's own unlock first, and only it opens her app.
            val opens = if (wakes(showFlags, locked)) com.opendroid.ai.MainActivity::class.java else HisUnlockActivity::class.java
            startAssistantActivity(Intent(context, opens).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "Her app was not opened from the side button: ${e.javaClass.simpleName}")
        }
        // The screen and its picture come shortly after; the session goes once they had time to.
        handler.postDelayed({ hide() }, HAND_OVER_MILLIS)
    }

    // This show was asked for by an app on his screen ([byAnApp]); and whether it started her service, awake or woken by it.
    private var byAnAppNow = false
    private var startedNow = false

    /**
     * Whether what Android hands of his screen may go on now ([handsOver]): read again in each callback, since the
     * phone can lock between the show and the hand-over.
     */
    private fun handsOverNow(): Boolean = handsOver(
        byAnApp = byAnAppNow,
        locked = OpenDroidService.keyguardLocked(context),
        asleepByHisStop = com.opendroid.ai.core.alive.HerStart.asleep(context),
        mindTakes = parts.mindPresence().takes || startedNow
    )

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    override fun onHandleAssist(state: AssistState) {
        // Behind his lock screen, during his Stop, or for an app's own show, nothing of his screen goes anywhere.
        if (!handsOverNow()) return
        val structure = state.assistStructure ?: return
        val app = structure.activityComponent?.packageName?.let { PhoneHealth.label(context, it) }
        val roots = (0 until structure.windowNodeCount).map { node(structure.getWindowNodeAt(it).rootViewNode) }
        val line = HisScreen.textLine(app, HisScreen.words(roots))
        parts.mindPresence().hand(Looked(listOf(line)))
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        val bitmap = screenshot ?: return
        // Behind his lock screen, during his Stop, or for an app's own show, the picture goes nowhere, not even to her ages check.
        if (!handsOverNow()) {
            bitmap.recycle()
            return
        }
        val jpeg = try {
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.toByteArray()
            }
        } catch (e: Exception) {
            Log.w(TAG, "His screen's picture was not read: ${e.javaClass.simpleName}")
            return
        } finally {
            bitmap.recycle()
        }
        val at = shownAt
        scope.launch {
            try {
                // Her ages check first, on his act (I18): nothing else sees the picture before it.
                val seen = parts.herSight().see(jpeg, Describe.Source.SCREEN, forHim = true)
                val (line, picture) = HisScreen.pictureLine(seen, at)
                parts.mindPresence().hand(Looked(listOf(line), listOfNotNull(picture)))
            } catch (e: Exception) {
                Log.w(TAG, "His screen's picture did not reach her: ${e.javaClass.simpleName}")
            } finally {
                jpeg.fill(0)
            }
        }
    }

    override fun onHide() {
        showing = false
        super.onHide()
    }

    override fun onDestroy() {
        showing = false
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    private fun node(view: AssistStructure.ViewNode): HisScreen.Node {
        return HisScreen.Node(
            text = view.text?.toString(),
            password = isPassword(view.inputType),
            visible = view.visibility == View.VISIBLE,
            children = (0 until view.childCount).map { node(view.getChildAt(it)) }
        )
    }

    private fun isPassword(inputType: Int): Boolean {
        val variation = inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        return variation == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) ||
            variation == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
            variation == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) ||
            variation == (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    companion object {
        /**
         * A show that an app on his screen asked for itself: Activity.showAssist ([SHOW_SOURCE_APPLICATION]) or the app's own
         * voice interaction, Activity.startLocalVoiceInteraction ([SHOW_SOURCE_ACTIVITY]). He did not hold his side button.
         * Every other source stays his call (which flag One UI's side button carries is device test D61).
         */
        fun byAnApp(showFlags: Int): Boolean = showFlags and (SHOW_SOURCE_APPLICATION or SHOW_SOURCE_ACTIVITY) != 0

        /**
         * Whether a show of her session is his call that wakes her (a sleep of his Stop ends, I17) and opens her app at once:
         * only with the phone unlocked, and never for an app's own show ([byAnApp]). Pure.
         */
        fun wakes(showFlags: Int, locked: Boolean): Boolean = !locked && !byAnApp(showFlags)

        /**
         * Whether what Android hands her seat of his screen (its text, its picture) may go on to her: only for a show of his
         * ([byAnApp] false), with the phone unlocked, while she does not sleep by his Stop, and where a mind of hers takes it or
         * is being started by this very call ([mindTakes]). Otherwise nothing of it goes anywhere, her ages check and its
         * describer included. Pure.
         */
        fun handsOver(byAnApp: Boolean, locked: Boolean, asleepByHisStop: Boolean, mindTakes: Boolean): Boolean =
            !byAnApp && !locked && !asleepByHisStop && mindTakes

        /** Her session is showing now: he just called her up ([com.opendroid.ai.core.mind.BodyFacts.sessionOpen]). */
        @Volatile var showing: Boolean = false
            private set

        private const val TAG = "HerSession"
        private const val HAND_OVER_MILLIS = 10_000L
        private const val JPEG_QUALITY = 85
    }
}
