package com.opendroid.ai.core.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

class WakeWordDetector internal constructor(
    private val context: Context,
    // Where a recogniser comes from; replaced in tests.
    private val recognizers: (Context, Boolean) -> PreferredRecognizer.Handle?,
    // Whether the plain default recogniser, whose maker may get the audio, may be used
    // when the phone cannot do it offline. See PreferredRecognizer.cloudAllowed.
    cloudAllowed: () -> Boolean = { false }
) {

    /**
     * [cloudAllowed] is asked whenever a recogniser says it cannot work offline. Left
     * out, the answer is no: the sound of the room is then never sent to a speech
     * service, and the detector says that it cannot hear ([cannotHearOffline]).
     */
    constructor(context: Context, cloudAllowed: () -> Boolean = { false }) :
        this(context, PreferredRecognizer::create, cloudAllowed)

    private var speechRecognizer: SpeechRecognizer? = null
    private var onWakeWordDetectedCallback: ((heard: String) -> Unit)? = null
    private var isListening = false

    // What this phone has turned out not to offer so far (see PreferredRecognizer).
    private val choice = PreferredRecognizer.Choice(cloudAllowed)

    /** What counts as the wake phrase. Replaced by the service when settings change. */
    @Volatile var phrases: List<String> = WakeWordMatcher.STOCK_PHRASES

    /**
     * Whether the wake phrases are really being heard: the loop is running and a
     * recogniser has listened. It stays true through the second between two rounds and
     * through one round that stumbles, which recognisers do on a restart. It is false
     * while the detector is stopped (the floating button is on, or a command or an
     * answer is being taken down), on a phone that has no recogniser, and while the
     * microphone is refused, when round after round ends before it has heard anything.
     * What the app says about listening is read from here, not from the settings.
     */
    @Volatile var isHearing: Boolean = false
        private set

    /**
     * True while the wake phrases go unheard for one reason: the phone cannot turn speech
     * into text offline in his language, and the online recogniser may not be used
     * (see [PreferredRecognizer.Choice.offlineUnavailable]). It is set by a round that
     * ended on that answer, and cleared by the next one that ends in words or in silence
     * and when the detector is stopped. A recogniser saying it is ready does not clear
     * it: some speech services open the microphone first and find out afterwards that
     * they cannot work offline, round after round. What the app says about not listening
     * can name the reason.
     */
    @Volatile var cannotHearOffline: Boolean = false
        private set

    /** Told each time [isHearing] or [cannotHearOffline] changes, on the main thread, with [isHearing]. */
    var onHearingChanged: ((Boolean) -> Unit)? = null

    // Rounds in a row that ended without having listened.
    private var missedRounds = 0

    private fun setHearing(hearing: Boolean) {
        if (isHearing == hearing) return
        isHearing = hearing
        onHearingChanged?.invoke(hearing)
    }

    private fun setCannotHearOffline(cannot: Boolean) {
        if (cannotHearOffline == cannot) return
        cannotHearOffline = cannot
        onHearingChanged?.invoke(isHearing)
    }

    private fun roundListened() {
        missedRounds = 0
        setHearing(true)
    }

    /** A round came back with words, or listened to its end and found none: the recogniser works. */
    private fun roundHeard() {
        setCannotHearOffline(false)
        roundListened()
    }

    private fun roundMissed() {
        missedRounds++
        if (missedRounds >= MISSED_ROUNDS_UNTIL_UNHEARD) setHearing(false)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val restartRunnable = Runnable {
        startSpeechListening()
    }

    private fun recognizerIntent(askOffline: Boolean): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // This listens to the room for as long as wake-word mode is on.
            if (askOffline) PreferredRecognizer.preferOffline(this)
            // A wake phrase is matched on the words as they were said.
            PreferredRecognizer.unmasked(this)
        }

    fun startListening(onWakeWordDetected: (heard: String) -> Unit) {
        if (isListening) return
        this.onWakeWordDetectedCallback = onWakeWordDetected
        isListening = true
        startSpeechListening()
    }

    private fun startSpeechListening() {
        if (!isListening) return

        // Clean up previous instance before creating a new one
        cleanupRecognizer()

        // On the phone itself where the phone can do it; see PreferredRecognizer.
        val handle = try {
            recognizers(context, choice.allowOnDevice)
        } catch (e: Exception) {
            null
        }
        if (handle == null) {
            // Nothing on this phone can listen.
            roundMissed()
            scheduleRestart()
            return
        }
        val recognizer = handle.recognizer
        speechRecognizer = recognizer
        val usingOnDevice = handle.onDevice
        val intent = recognizerIntent(choice.asksOffline(usingOnDevice))

        // Whether this round got as far as listening. Only the round that is running has
        // a say: a recogniser that was replaced or stopped has nothing to report any more.
        var listened = false
        fun listening() {
            if (!isListening || speechRecognizer !== recognizer) return
            listened = true
            // After a round that ended on "not offline", ready proves nothing: a speech
            // service may open the microphone and only then find out, again, that it
            // cannot do the work. Such a round counts once it ends in words or in silence.
            if (!cannotHearOffline) roundListened()
        }
        // Whether words came back in this round. A recogniser that hands over words hears
        // the room, whatever error it ends the round on.
        var words = false
        fun heard() {
            if (!isListening || speechRecognizer !== recognizer) return
            listened = true
            words = true
            roundHeard()
        }

        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listening()
            override fun onBeginningOfSpeech() = listening()
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            
            override fun onError(error: Int) {
                // Silence, and speech that was no wake phrase, end a round that listened.
                // Any other error on a round that never got that far means nothing was
                // heard: the microphone is refused, the recogniser is busy or broken.
                if (isListening && speechRecognizer === recognizer) {
                    when {
                        words -> roundListened()
                        // The phone cannot do it offline and the online recogniser may
                        // not be used. No words came out of this round and none can,
                        // whether or not the microphone was opened first: it is a
                        // missed one, the rounds go on missing, and the reason is kept.
                        choice.offlineUnavailable(usingOnDevice, error) -> {
                            roundMissed()
                            setCannotHearOffline(true)
                        }
                        error in LISTENED_AND_FOUND_NOTHING -> roundHeard()
                        listened && !cannotHearOffline -> roundListened()
                        else -> roundMissed()
                    }
                }
                // When the error says the phone's own recogniser lacks the language, or
                // the default one cannot work offline, the next round uses the next
                // choice. The last one, the plain default recogniser, is taken only
                // where that is allowed.
                choice.onError(usingOnDevice, error)
                // Restart listening loop on error or timeout after a delay
                scheduleRestart()
            }

            override fun onResults(results: Bundle?) {
                heard()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (matches != null) {
                    for (match in matches) {
                        if (WakeWordMatcher.matches(match, phrases)) {
                            triggerWakeWord(match)
                            break
                        }
                    }
                }
                scheduleRestart()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                // An empty partial result says no more than "ready" does.
                if (matches?.any { it.isNotBlank() } == true) heard() else listening()
                if (matches != null) {
                    for (match in matches) {
                        if (WakeWordMatcher.matches(match, phrases)) {
                            triggerWakeWord(match)
                            break
                        }
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        try {
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            roundMissed()
            scheduleRestart()
        }
    }

    /** [heard]: what the recogniser wrote down with the wake phrase in it, so that the service knows which phrase it was. */
    private fun triggerWakeWord(heard: String) {
        onWakeWordDetectedCallback?.invoke(heard)
    }

    private fun scheduleRestart() {
        handler.removeCallbacks(restartRunnable)
        if (isListening) {
            // Post restart with 1000ms delay to let the audio system settle and prevent rapid flickering/beeping
            handler.postDelayed(restartRunnable, 1000)
        }
    }

    private fun cleanupRecognizer() {
        try {
            speechRecognizer?.stopListening()
        } catch (e: Exception) {}
        try {
            speechRecognizer?.destroy()
        } catch (e: Exception) {}
        speechRecognizer = null
    }

    fun stopListening() {
        isListening = false
        handler.removeCallbacks(restartRunnable)
        cleanupRecognizer()
        onWakeWordDetectedCallback = null
        missedRounds = 0
        setCannotHearOffline(false)
        setHearing(false)
    }

    fun destroy() {
        // Whoever was told about the hearing is going away with this detector.
        onHearingChanged = null
        stopListening()
    }

    private companion object {
        /** Errors that end a round in which the recogniser did listen and found nothing to report. */
        val LISTENED_AND_FOUND_NOTHING = setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)

        /** One round that stumbles between good ones is not the room going unheard; two in a row are. */
        const val MISSED_ROUNDS_UNTIL_UNHEARD = 2
    }
}
