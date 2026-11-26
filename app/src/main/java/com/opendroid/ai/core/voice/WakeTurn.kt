package com.opendroid.ai.core.voice

import java.util.UUID

/**
 * What happens between the wake phrase and the microphone opening.
 *
 * He said the wake phrase, so he is about to talk: whatever the phone was saying is cut
 * off and wake-word detection pauses. Without her, the phone answers with a word or two under
 * an id of its own, and the microphone opens when that one utterance has ended, not before
 * ([WakeReplyGate]); if no ending is reported in time, the deadline opens it instead. With her
 * on nothing answers for her (no sound, no words: HER_PRINCIPLES, "Nothing obliges her"), so
 * there is nothing to wait for and the microphone opens at once. While her mind runs nothing of
 * hers waits for it either (HER_PRINCIPLES, "No turns": no waiting for the phone's listening to
 * close before her voice); a line of her voice said outside her stream waits until it has closed
 * ([TextToSpeechEngine.awaitClosedMic]).
 *
 * Detection is started again only by the listen that follows. So when the wake reply is
 * cut off before that listen began (Stop, or a message he typed in the meantime), it is
 * started again from here. Without that the phone would stop answering to the wake
 * phrase until a setting was saved or the service restarted.
 *
 * The service supplies what each step does. This class decides only the order, so that
 * the order can be tested without a phone.
 */
class WakeTurn(
    private val pauseDetection: () -> Unit,
    private val resumeDetection: () -> Unit,
    /** Cuts off whatever the phone is saying and drops what was waiting to be said. */
    private val stopSpeech: () -> Unit,
    /** Speaks the wake reply under the given utterance id and returns the words it said; null: nothing answers, and the microphone opens at once. */
    private val speakReply: (utteranceId: String) -> String?,
    private val openMicrophone: () -> Unit,
    private val startDeadline: (task: Runnable, delayMillis: Long) -> Unit,
    private val cancelDeadline: (task: Runnable) -> Unit,
    private val newUtteranceId: () -> String = { UUID.randomUUID().toString() }
) {
    private val gate = WakeReplyGate()

    // The way out when the end of the wake reply is never reported: the microphone opens
    // anyway. Opening it stops speech first, so a clip still on its way cannot play into it.
    private val deadline = Runnable {
        if (gate.onDeadline()) openMicrophone()
    }

    // What the phone last said in answer to the wake phrase, to tell it from his words.
    @Volatile private var lastReply: String? = null

    /** The wake phrase was heard. */
    fun onWakePhrase() {
        pauseDetection()
        stopSpeech()
        val replyId = newUtteranceId()
        gate.armFor(replyId)
        val reply = speakReply(replyId)
        cancelDeadline(deadline)
        lastReply = reply
        if (reply == null) {
            // Nothing answered: nothing is waited for, and the microphone opens now.
            gate.disarm()
            openMicrophone()
            return
        }
        startDeadline(deadline, WakeReplyGate.DEADLINE_MILLIS)
    }

    /** An utterance was said to its end. Opens the microphone when it was the wake reply. */
    fun onUtteranceDone(utteranceId: String) {
        if (!gate.onUtteranceDone(utteranceId)) return
        cancelDeadline(deadline)
        openMicrophone()
    }

    /**
     * Speech was cut off by something he did (Stop, a new message). A wake reply that was
     * still awaited opens no microphone any more, and since no listen will follow it,
     * wake-word detection is started again here.
     */
    fun onSpeechCutOff() {
        if (disarm()) resumeDetection()
    }

    /**
     * A microphone is opening for his words by another way (the bubble, or this turn's
     * own). An awaited wake reply opens nothing more; the listen that is starting brings
     * detection back when it ends.
     */
    fun onMicrophoneOpening() {
        disarm()
    }

    /**
     * True when [transcript] is only the phone's own answer to the wake phrase, picked up
     * by the microphone: the line it just said. That is not something he said. Answered
     * for the listen that follows a wake reply, and once.
     */
    fun isOwnReply(transcript: String): Boolean {
        val reply = lastReply ?: return false
        lastReply = null
        return WakeReplyGate.isEchoOf(transcript, listOf(reply))
    }

    /** The listen after the wake reply ended without a transcript: there is nothing left to compare. */
    fun forgetReply() {
        lastReply = null
    }

    /** The service is going away. */
    fun close() {
        disarm()
    }

    private fun disarm(): Boolean {
        cancelDeadline(deadline)
        return gate.disarm()
    }
}
