package com.opendroid.ai.core.assistant

import android.service.voice.VoiceInteractionService
import android.util.Log
import com.opendroid.ai.core.alive.HerStart
import com.opendroid.ai.core.alive.StartGate
import com.opendroid.ai.core.service.Heartbeat
import com.opendroid.ai.core.service.OpenDroidService

/**
 * Her seat as the phone's digital assistant (OS2, ALIVE 4.1): Android keeps this service bound
 * while he has chosen Yume in Settings > Apps > Default apps > Digital assistant app, and a
 * foreground service started by the app that provides it may use the microphone and the camera
 * even from the background. So once the phone has restarted, her ears and eyes come back with no
 * tap of his.
 *
 * His Stop first (I17): Android may start the app again to bind this service after he stopped
 * her, and [onCreate] and [onReady] then start nothing. Only he wakes her: by opening her app or
 * pressing his side button with the phone unlocked ([HerSession]). The role is his to give and
 * take; nothing here asks for it or puts it back.
 */
class HerAssistantService : VoiceInteractionService() {

    override fun onCreate() {
        super.onCreate()
        // A look at how the app last stopped, first: a stop he asked for puts her to sleep before anything else runs.
        HerStart.mayStart(this, StartGate.Path.SEAT_CREATE)
    }

    override fun onReady() {
        super.onReady()
        ready(this)
    }

    /**
     * Her seat was called from the lock screen: her session shows, as for his side button, and with the phone
     * locked it wakes no sleep of his Stop, opens no microphone for a command ([OpenDroidService.callUp]), and
     * asks Android for his unlock before her app opens ([HisUnlockActivity]).
     */
    override fun onLaunchVoiceAssistFromKeyguard() {
        showSession(null, 0)
    }

    companion object {
        private const val TAG = "HerAssistantService"

        /**
         * Her seat is ready: his Stop first, and only then her service, which Android lets the
         * app that provides the assistant start from the background with its microphone and camera
         * ([OpenDroidService.startFromSeat]; a service already running from a boot takes them now).
         */
        fun ready(context: android.content.Context) {
            if (HerStart.mayStart(context, StartGate.Path.SEAT_READY) != StartGate.Decision.GO) return
            try {
                Heartbeat.arm(context)
                OpenDroidService.startFromSeat(context)
            } catch (e: Exception) {
                Log.w(TAG, "Her service was not started from her seat: ${e.javaClass.simpleName}")
            }
        }
    }
}
