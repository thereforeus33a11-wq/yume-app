package com.opendroid.ai.core.life.ears

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.opendroid.ai.core.voice.PreferredRecognizer
import com.opendroid.ai.core.voice.VoiceOut
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her ears' fallback (OWN_LIFE_PLAN phase 3, engine order 2): Android's own recogniser, only
 * the one that is guaranteed to stay on the phone ([PreferredRecognizer.create] gives it, as
 * [PreferredRecognizer.Handle.onDevice], on Android 12 and later). The default recogniser, which may send the room to its maker's
 * servers, is never used here, not even when asked to work offline.
 *
 * It listens in rounds, one after the other, while she is awake. It cannot tell one voice
 * from another, so everything it hears is [Voice.NOT_ENROLLED]; it cannot cut her own voice
 * out of the sound, so it does not listen while the phone speaks, nor for
 * [HearingRules.TAIL_MILLIS] after, and a transcript that reads like a line the phone just
 * said is dropped. Talking over her does not cut her off with it. What it hears goes to the
 * listener and nowhere else (I6).
 */
@Singleton
class AndroidOnDeviceHearing @Inject constructor(
    @ApplicationContext private val context: Context,
) : HearingEngine {

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var listener: HearingEngine.Listener? = null
    @Volatile private var recognizer: SpeechRecognizer? = null
    @Volatile private var paused = false
    @Volatile private var listening = false
    @Volatile private var open = false
    private var round = 0
    private var startedAt = 0L
    private var speechAt: Long? = null
    private var endedAt: Long? = null

    override val isOpen: Boolean get() = open

    override fun open(listener: HearingEngine.Listener): HearingEngine.Closed? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return HearingEngine.Closed.NO_PERMISSION
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !PreferredRecognizer.isOnDeviceAvailable(context)) {
            return HearingEngine.Closed.NOT_ON_DEVICE
        }
        this.listener = listener
        if (open) return null
        open = true
        paused = false
        main.post { next(0) }
        return null
    }

    override fun pause() {
        paused = true
        main.post { stopRound() }
    }

    override fun resume() {
        paused = false
        main.post { next(0) }
    }

    override fun close() {
        open = false
        paused = false
        main.post {
            stopRound()
            recognizer?.destroy()
            recognizer = null
        }
    }

    // On the main thread, like every call of the recogniser.
    private fun next(delay: Long) {
        main.removeCallbacks(start)
        if (open && !paused) main.postDelayed(start, delay)
    }

    private val start = Runnable { startRound() }

    private fun startRound() {
        if (!open || paused || listening) return
        // While the phone speaks, and just after, it would hear her: it waits.
        val playing = VoiceOut.playingSince() != null
        val lastEnd = VoiceOut.since(HearingRules.now() - HearingRules.TAIL_MILLIS).mapNotNull { it.endedAt }.maxOrNull()
        if (playing || (lastEnd != null && HearingRules.now() - lastEnd < HearingRules.TAIL_MILLIS)) {
            next(WAIT_FOR_HER_MILLIS)
            return
        }
        val r = recognizer ?: run {
            // Only the recogniser that stays on the phone: the default one, whose maker may get
            // the sound of the room, is let go of unused.
            val handle = try {
                PreferredRecognizer.create(context, allowOnDevice = true)
            } catch (e: Exception) {
                null
            }
            if (handle == null || !handle.onDevice) {
                handle?.recognizer?.destroy()
                fail(HearingEngine.Closed.NOT_ON_DEVICE)
                return
            }
            recognizer = handle.recognizer
            handle.recognizer
        }
        val mine = ++round
        listening = true
        startedAt = HearingRules.now()
        speechAt = null
        endedAt = null
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() {
                if (mine != round) return
                speechAt = HearingRules.now()
                // Nobody's voice is told apart here: any speech is his, as before enrolment, and it never comes over hers (the round waits for her).
                speaking(true)
            }

            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                if (mine != round) return
                endedAt = HearingRules.now()
                speaking(false)
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                if (mine != round) return
                listening = false
                speaking(false)
                when {
                    PreferredRecognizer.isLanguageFailure(error) -> fail(HearingEngine.Closed.NOT_ON_DEVICE)
                    error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail(HearingEngine.Closed.NO_PERMISSION)
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT -> next(BUSY_WAIT_MILLIS)
                    else -> next(ROUND_GAP_MILLIS)
                }
            }

            override fun onResults(results: Bundle?) {
                if (mine != round) return
                listening = false
                speaking(false)
                // Closed or paused since this round began: what it heard goes nowhere.
                if (!open || paused) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                val from = speechAt ?: startedAt
                val to = endedAt ?: HearingRules.now()
                if (!text.isNullOrBlank()) handOn(text, from, to)
                next(ROUND_GAP_MILLIS)
            }
        })
        try {
            r.startListening(intent())
        } catch (e: Exception) {
            listening = false
            next(BUSY_WAIT_MILLIS)
        }
    }

    private fun handOn(text: String, from: Long, to: Long) {
        if (!open || paused) return
        val l = listener ?: return
        val spells = VoiceOut.since(from - HearingRules.ECHO_TEXT_MILLIS)
        when {
            to - from < HearingRules.MIN_SEGMENT_MILLIS -> l.dropped(Dropped.TOO_SHORT, to - from)
            // The phone began to speak while this round listened: what it heard may be her.
            HearingRules.cleanPart(from, to, spells) == null -> l.dropped(Dropped.HER_VOICE, to - from)
            HearingRules.soundsLikeThePhone(text, to, spells) -> l.dropped(Dropped.HER_VOICE, to - from)
            HearingRules.words(text) < HearingRules.MIN_WORDS -> l.dropped(Dropped.FEW_WORDS, to - from)
            else -> l.heard(Heard(from, to, Voice.NOT_ENROLLED, null, text.trim(), null, overHer = false))
        }
    }

    private fun intent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        PreferredRecognizer.unmasked(this)
    }

    private fun stopRound() {
        main.removeCallbacks(start)
        round++
        listening = false
        speaking(false)
        runCatching { recognizer?.cancel() }
    }

    // Whether his speech is coming in now, for whoever listens: told only when it changes.
    private var speakingNow = false

    private fun speaking(now: Boolean) {
        if (speakingNow == now) return
        speakingNow = now
        listener?.hisSpeech(now)
    }

    private fun fail(why: HearingEngine.Closed) {
        Log.w(TAG, "Her ears' on-device recogniser stopped: ${why.name}")
        val l = listener
        open = false
        stopRound()
        recognizer?.destroy()
        recognizer = null
        l?.failed(why)
    }

    private companion object {
        const val TAG = "HerEarsOnDevice"
        const val ROUND_GAP_MILLIS = 150L
        const val BUSY_WAIT_MILLIS = 2_000L
        const val WAIT_FOR_HER_MILLIS = 300L
    }
}
