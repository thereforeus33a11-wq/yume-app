package com.opendroid.ai.core.mind

import android.util.Log
import kotlinx.coroutines.CoroutineScope

/**
 * Whether her one mind runs, as her service keeps it ([apply], at every look of the service): it
 * runs while she is on and the service holds her, and it is stopped when she goes off and when
 * the service goes.
 *
 * Wanted, a mind is started unless one runs (so that one whose loop ended by itself is started
 * again), her presence is told a mind of hers is to run (what he says meanwhile is kept for it),
 * and the phone's events are watched for it. Not wanted, her mind is stopped if one runs, her
 * presence lets go of what it kept, and the phone's events are no longer watched, whether or not a
 * mind was still running: one whose loop had just ended by itself has let go of its ears and its
 * voice already, and nothing may stay registered for a mind that is not wanted.
 */
class MindSwitch(
    private val wiring: MindWiring,
    private val presence: MindPresence,
    /** Watches the phone's events for her mind (true), or lets them go (false). Asked again with the same answer, it does nothing more. */
    private val watchPhone: (Boolean) -> Unit
) {
    enum class Change { STARTED, STOPPED, FAILED, NONE }

    /**
     * Whether a mind of hers may run at all now: false while she sleeps by his Stop (I17,
     * [com.opendroid.ai.core.alive.StartGate]). Then a mind that is wanted is not started, and one
     * that runs is stopped, as for one that is not wanted.
     */
    @Volatile var mayRun: () -> Boolean = { true }

    fun apply(wanted: Boolean, scope: CoroutineScope): Change {
        if (!wanted || !mayRun()) {
            presence.expect(false)
            val wasRunning = wiring.running
            wiring.stop()
            watchPhone(false)
            return if (wasRunning) Change.STOPPED else Change.NONE
        }
        val started = try {
            wiring.start(scope)
        } catch (e: Exception) {
            // Her mind could not be made: the app's own routing stands in until a later look makes one. A kind only (I8).
            Log.w(TAG, "Her mind could not be started: ${e.javaClass.simpleName}")
            presence.expect(false)
            com.opendroid.ai.core.alive.HerHealth.fail(
                com.opendroid.ai.core.alive.HerHealth.Part.MIND,
                "my mind could not be started (${e.javaClass.simpleName}); my service tries again at its next look"
            )
            return Change.FAILED
        }
        // From here what he says or writes is hers as percepts, also across a mind that ends and is started again.
        presence.expect(true)
        watchPhone(true)
        if (started) com.opendroid.ai.core.alive.HerHealth.ok(com.opendroid.ai.core.alive.HerHealth.Part.MIND, "my mind started")
        return if (started) Change.STARTED else Change.NONE
    }

    private companion object {
        const val TAG = "MindSwitch"
    }
}
