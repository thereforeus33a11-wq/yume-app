package com.opendroid.ai.core.voice

import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether a recogniser of this app has the microphone open for his words.
 *
 * Nothing is said while one has: a recogniser writes down whatever it hears, the phone's
 * own voice included, and hands that on as something he said. The service that speaks
 * and the chat screen each have a recogniser of their own, so the fact is kept here, in
 * the one place both reach. Every [SpeechRecognitionEngine] says when it starts to listen
 * and when it has stopped, and [TextToSpeechEngine] holds its lines for as long as any of
 * them is listening.
 *
 * The wake-word listener is not counted. In wake-word mode it listens all the time, and
 * the wake phrase is meant to be heard over the phone's own voice.
 */
object OpenMicrophones {

    private val listening: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
    private val state = MutableStateFlow(false)

    /** True while at least one recogniser is listening. */
    val open: StateFlow<Boolean> = state

    private val forHerState = MutableStateFlow(false)

    /**
     * True while the listen that is open is the one that follows her name (his wake phrase): what he says is talk to her,
     * and nothing of the app's shows that it was heard (HER_PRINCIPLES: no "she heard you" light). Android's own
     * microphone dot still shows that the microphone is open.
     */
    val forHer: StateFlow<Boolean> = forHerState

    /** The listen being opened follows her name ([on]), or it has ended or is his tap or the phone's own wake word. */
    fun listenIsForHer(on: Boolean) {
        forHerState.value = on
    }

    /** [recogniser] has started to listen. Saying so twice is the same as saying it once. */
    @Synchronized
    fun opened(recogniser: Any) {
        listening += recogniser
        state.value = true
    }

    /** [recogniser] has stopped: a result or an error came back, or it was cancelled. */
    @Synchronized
    fun closed(recogniser: Any) {
        listening -= recogniser
        state.value = listening.isNotEmpty()
    }

    /** For a listen that never reported its end: it must not keep the phone silent for good. */
    @Synchronized
    fun forgetAll() {
        listening.clear()
        state.value = false
    }
}
