package com.opendroid.ai.core.mind

import android.util.Log
import com.opendroid.ai.core.voice.own.HerVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Joins her body to her one mind (CONTINUOUS_PLAN Phase 1, the wiring): her ears put what they
 * hear into her mind's inbox as percepts ([Ears.feed]) and his voice itself onto her timeline
 * as sound where her brain hears ([Ears.feedSound]), her live voice is the voice her mind
 * speaks with and tells it how each line went ([Voice.tell]), the rest of the app reaches her
 * through [presence], and what she decides to do (a command, an outing, a line not run) is handed
 * on by [onAct] to the part of the app that carries it out.
 *
 * Her foreground service holds one of these and starts it while she is on; it stops it when she
 * goes off and when the service goes. Each start makes a new mind ([make]): a stopped mind is
 * never started again. Nothing here speaks or writes a word: the wiring only connects.
 */
class MindWiring(
    private val make: (HerVoice, StateFlow<Boolean>) -> HerMind,
    private val ears: Ears,
    private val voice: Voice,
    private val presence: MindPresence,
    private val acts: Flow<MindAct>,
    private val onAct: suspend (MindAct) -> Unit
) {
    /** Her ears as her mind needs them: where his speech goes, and "his speech now" for her tempo and her one reflex. */
    interface Ears {
        val hisSpeechNow: StateFlow<Boolean>

        /** From now on what they hear goes to [sink] as percepts; null: back to the ears' own routing. */
        fun feed(sink: PerceptSink?)

        /**
         * From now on his voice itself goes to [sink] as sound, where her brain hears and his
         * settings let it ([LiveTimeline.offerSound]); null: to nobody. Ears that hand on no
         * sound leave this as it is: she then reads the phone's transcript, and is told so.
         */
        fun feedSound(sink: SoundSink?) {}
    }

    /** Her live voice ([com.opendroid.ai.core.voice.own.HerVoiceOut], behind the phone's speaker lock). */
    interface Voice {
        val herVoice: HerVoice

        /** How each line of hers went ([SpokeAloud]) goes to [sink]; null: to nobody. */
        fun tell(sink: PerceptSink?)
    }

    private val lock = Any()
    private var mind: HerMind? = null
    private var job: Job? = null

    /**
     * Why her mind is stopped when [stop] is next called: she went off, unless the service says
     * that it is going itself. Kept with the stop, and told to the stream that starts after it.
     */
    @Volatile var endsBecause: StreamEnd = StreamEnd.SWITCHED_OFF

    /** Her mind is running. */
    val running: Boolean get() = synchronized(lock) { mind != null }

    /** The mind running now, for its counts. Null while none runs. */
    val current: HerMind? get() = synchronized(lock) { mind }

    /**
     * Starts her mind in [scope] unless one runs already: her acts are taken from the first
     * moment (so that none is missed), her voice and her ears are joined to it at once (so that
     * nothing he says between here and her first beat is lost: her inbox keeps it), and the rest
     * of the app is told it runs. True when this call started it.
     *
     * Should her mind's loop ever end by itself (a failure nobody foresaw), her ears and her voice
     * go back to the app's own routing at once, so that nothing he says is lost, and it is counted
     * ([endedByItself]); the service starts a new one at its next look ([start]).
     */
    fun start(scope: CoroutineScope): Boolean {
        synchronized(lock) {
            if (mind != null) return false
            val her = make(voice.herVoice, ears.hisSpeechNow)
            mind = her
            val ended = CoroutineExceptionHandler { _, e ->
                // A kind only, never a word (I8).
                Log.w(TAG, "Her mind's loop ended by itself: ${e.javaClass.simpleName}")
            }
            val loop = scope.launch(ended, start = CoroutineStart.UNDISPATCHED) {
                // Taken from the first moment: her self hands her acts on without waiting for anyone.
                launch(start = CoroutineStart.UNDISPATCHED) {
                    acts.collect { act ->
                        try {
                            onAct(act)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // A kind only, never a word of hers (I8).
                            Log.w(TAG, "An act of hers was not carried out: ${e.javaClass.simpleName}")
                        }
                    }
                }
                her.start(this).join()
                // Her mind's loop is over while this is still her mind: it ended by itself.
                cancel()
            }
            job = loop
            voice.tell(her.sink)
            // His voice as sound goes straight onto her timeline, which holds it in memory only and zeroes it (I6).
            ears.feedSound(her.timeline)
            ears.feed(her.sink)
            presence.attach(her)
            loop.invokeOnCompletion { letGo(her) }
            return true
        }
    }

    /** How many times her mind's loop ended without being stopped. */
    @Volatile var endedByItself: Int = 0
        private set

    // Her mind is over, whatever ended it: if it is still the one joined, nothing stays joined to it.
    private fun letGo(her: HerMind) {
        val wasCurrent = synchronized(lock) {
            if (mind !== her) return@synchronized false
            mind = null
            job = null
            true
        }
        if (!wasCurrent) return
        endedByItself++
        ears.feed(null)
        ears.feedSound(null)
        voice.tell(null)
        presence.detach(her)
        her.stop(StreamEnd.BY_ITSELF)
    }

    /**
     * Stops her mind: her ears go back to their own routing and her voice tells nobody, before
     * the mind lets go of its timeline (zeroed, I6) and its loop ends. Nothing is lost that he
     * says afterwards: her ears hand it to the app's own routing from here.
     */
    fun stop() {
        val (her, loop) = synchronized(lock) {
            val her = mind ?: return
            mind = null
            val loop = job
            job = null
            her to loop
        }
        ears.feed(null)
        ears.feedSound(null)
        voice.tell(null)
        presence.detach(her)
        her.stop(endsBecause)
        loop?.cancel()
    }

    private companion object {
        const val TAG = "MindWiring"
    }
}
