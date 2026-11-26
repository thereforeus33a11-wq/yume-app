package com.opendroid.ai.core.assistant

import android.content.AttributionSource
import android.content.Context
import android.content.ContextParams
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * The speech recogniser Android asks of every digital assistant (ALIVE 4.1): with Yume in that
 * seat it becomes the phone's default, so other apps' speech requests come here. It serves them
 * as a plain recogniser on the phone, by Android's own on-device recogniser: their sound and their
 * words go back to the app that asked and nowhere else. Nothing of them reaches her ears, her
 * stream or her mind, and nothing is kept or logged (I6, I8). Where the phone has no on-device
 * recogniser, it says so to the app that asked.
 *
 * The phone's recogniser is asked on behalf of the app that asked ([relayContext]): Android books
 * the microphone to that app, as its privacy dot and dashboard show.
 */
class HerRecognitionService : RecognitionService() {

    private var relay: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        val caller = listener ?: return
        stop()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            caller.error(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        try {
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(relayContext(caller.callingAttributionSource))
            recognizer.setRecognitionListener(Relay(caller))
            recognizer.startListening(recognizerIntent ?: Intent())
            relay = recognizer
        } catch (e: Exception) {
            Log.w(TAG, "The phone's recogniser did not start: ${e.javaClass.simpleName}")
            caller.error(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    /**
     * The context the phone's recogniser is asked from: one that carries the asking app ([caller])
     * as the next in its attribution, as Android documents for a recogniser that serves another app.
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
    internal fun relayContext(caller: AttributionSource): Context =
        createContext(ContextParams.Builder().setNextAttributionSource(caller).build())

    override fun onStopListening(listener: Callback?) {
        relay?.stopListening()
    }

    override fun onCancel(listener: Callback?) {
        stop()
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun stop() {
        relay?.let { runCatching { it.cancel(); it.destroy() } }
        relay = null
    }

    /** Hands each answer of the phone's recogniser straight back to the app that asked. */
    private class Relay(private val caller: Callback) : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = runCatching { caller.readyForSpeech(params ?: Bundle()) }.let { }
        override fun onBeginningOfSpeech() = runCatching { caller.beginningOfSpeech() }.let { }
        override fun onRmsChanged(rmsdB: Float) = runCatching { caller.rmsChanged(rmsdB) }.let { }
        override fun onBufferReceived(buffer: ByteArray?) = runCatching { caller.bufferReceived(buffer ?: ByteArray(0)) }.let { }
        override fun onEndOfSpeech() = runCatching { caller.endOfSpeech() }.let { }
        override fun onError(error: Int) = runCatching { caller.error(error) }.let { }
        override fun onResults(results: Bundle?) = runCatching { caller.results(results ?: Bundle()) }.let { }
        override fun onPartialResults(partialResults: Bundle?) = runCatching { caller.partialResults(partialResults ?: Bundle()) }.let { }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val TAG = "HerRecognition"
    }
}
