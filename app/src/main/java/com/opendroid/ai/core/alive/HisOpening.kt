package com.opendroid.ai.core.alive

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.opendroid.ai.core.service.OpenDroidService

/**
 * Which starts of the app's screen are him opening her (I17, OS_PLAN §4.2): only those end a
 * sleep of his Stop. He opens her when the screen is made fresh (her icon, her widget, a
 * notification of hers, her tile), when it is made again after the app was put away, when an
 * intent of his reaches it while it stands ([newIntent]), and when it comes back to the front
 * after he left it.
 *
 * A screen made again for a change of the phone's shape (a fold or an unfold of his Flip, a turn)
 * is not him opening her, and neither is the screen turning on again with the app on it, or a part
 * of the app coming back into view inside it (a screen of the app's own on top, gone again): those
 * start her service as any other start does, through her gate, which starts nothing while she
 * sleeps by his Stop. Her Stop in the app takes the app off his screen ([putHerToSleep]), so that
 * the next start of the screen is him opening her, never the screen turning on again.
 *
 * Behind his lock screen nothing is him opening her: a start of the screen while the phone is
 * locked (one Android made behind his lock screen) passes her gate like any other, and the
 * opening waits for a start with the phone unlocked. His side button held on the locked phone
 * opens her app only after Android's own unlock ([com.opendroid.ai.core.assistant.HisUnlockActivity]).
 */
object HisOpening {

    // Whether the app's screen last went away for a change of the phone's shape, in this process.
    @Volatile private var awayForAChange = false

    /** Watches [activity] from its onCreate, with the [savedInstanceState] Android gave it. */
    fun watch(activity: ComponentActivity, savedInstanceState: Bundle?) {
        // Made fresh, or made again after the app was put away: him. Made again for a fold or a turn: not.
        var opening = savedInstanceState == null || !awayForAChange
        awayForAChange = false
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // Behind his lock screen it is nobody's opening yet: it passes her gate, and stays an opening for the first
                // start with the phone unlocked.
                if (opening && OpenDroidService.keyguardLocked(activity)) {
                    OpenDroidService.start(activity, fromForeground = true)
                    return
                }
                OpenDroidService.start(activity, fromForeground = true, by = if (opening) WokeBy.OPENED_THE_APP else null)
                opening = false
            }

            override fun onStop(owner: LifecycleOwner) {
                awayForAChange = activity.isChangingConfigurations
                // Left for another app or the home screen: its next start is it coming back to the front.
                // Gone with the screen turning off (his Flip closed, the side button): it was never left.
                opening = !awayForAChange && screenOn(activity)
            }
        })
    }

    private fun screenOn(activity: Activity): Boolean =
        (activity.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != false

    /** An intent of his reached the screen while it stood (her tile, a notification of hers): he opened her. */
    fun newIntent(activity: Activity) {
        OpenDroidService.start(activity, fromForeground = true, by = WokeBy.OPENED_THE_APP)
    }

    /**
     * Her Stop in the app ([OpenDroidService.putHerToSleep]): she sleeps from now, and the app
     * leaves his screen, so that only his opening it again (or his side button, or her button)
     * wakes her.
     */
    fun putHerToSleep(activity: Activity) {
        OpenDroidService.putHerToSleep(activity)
        activity.finishAndRemoveTask()
    }
}
