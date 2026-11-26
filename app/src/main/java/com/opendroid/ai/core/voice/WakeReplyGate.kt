package com.opendroid.ai.core.voice

/**
 * Decides when the microphone may open after the wake phrase.
 *
 * The phone answers the wake phrase with a word or two. If the recogniser is already
 * listening while that is said, it writes the phone's own word down as the start of his
 * request, or as his whole request. So the microphone opens when that one utterance has
 * ended, and only then; [onDeadline] is the way out when no ending is ever reported.
 *
 * Like [ApprovalListenGate] it answers yes exactly once for each time it was armed, so the
 * ending and the deadline can never both open the microphone.
 */
class WakeReplyGate {
    private var awaitedUtteranceId: String? = null

    @Synchronized
    fun armFor(utteranceId: String) {
        awaitedUtteranceId = utteranceId
    }

    /** Shuts the gate. True when a wake reply was still awaited, so the microphone it would have opened never will. */
    @Synchronized
    fun disarm(): Boolean {
        val wasAwaited = awaitedUtteranceId != null
        awaitedUtteranceId = null
        return wasAwaited
    }

    /** True exactly once, when the utterance that ended is the wake reply that was armed. */
    @Synchronized
    fun onUtteranceDone(utteranceId: String): Boolean {
        if (utteranceId != awaitedUtteranceId) return false
        awaitedUtteranceId = null
        return true
    }

    /** True when the wake reply is still awaited at its deadline; the gate is then spent. */
    @Synchronized
    fun onDeadline(): Boolean {
        if (awaitedUtteranceId == null) return false
        awaitedUtteranceId = null
        return true
    }

    companion object {
        /** How long the end of the wake reply is waited for before the microphone opens anyway. */
        const val DEADLINE_MILLIS = 3_000L

        /**
         * True when [transcript] is nothing but one of [phoneLines], which the phone has
         * just said itself: the recogniser heard the phone, not him. Compared by letters
         * and digits alone, since a recogniser returns "mm" for "mm?" and "Say it." for
         * "say it". A transcript that holds anything more is his and is kept whole.
         */
        fun isEchoOf(transcript: String, phoneLines: Collection<String>): Boolean {
            val heard = bare(transcript)
            return heard.isNotEmpty() && phoneLines.any { bare(it) == heard }
        }

        private fun bare(text: String): String =
            text.lowercase().filter { it.isLetterOrDigit() || it == ' ' }.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }
}
