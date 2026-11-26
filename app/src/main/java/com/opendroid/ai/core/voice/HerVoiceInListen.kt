package com.opendroid.ai.core.voice

/**
 * Whether her own voice sounded while the phone's recogniser listened for his yes or no to a plan.
 *
 * Her live voice does not wait for a microphone, and a recogniser writes down whatever it hears.
 * A yes that her own voice said into the listen must never run a plan in his name: his approval is
 * his. So the listen remembers whether her voice sounded at any moment while it was open, and a
 * yes or a no heard in such a listen is not taken as his answer: the plan goes on waiting for him.
 *
 * A fact about timing only: it holds no word of hers or his.
 */
class HerVoiceInListen {
    private var listening = false
    private var sounded = false

    /** A listen for his answer opens; [speakingNow]: her voice is sounding at this moment. */
    @Synchronized
    fun open(speakingNow: Boolean) {
        listening = true
        sounded = speakingNow
    }

    /** Her voice started or stopped sounding. */
    @Synchronized
    fun voice(speaking: Boolean) {
        if (speaking && listening) sounded = true
    }

    /** The listen is over. True when her voice sounded while it was open. */
    @Synchronized
    fun close(): Boolean {
        listening = false
        val was = sounded
        sounded = false
        return was
    }

    companion object {
        /**
         * True when [heard], a yes or a no, came out of a listen her voice sounded in
         * ([herVoiceSounded]): it is nobody's answer, and the plan goes on waiting for him.
         * Anything that is neither a yes nor a no is left to the listen's own rule.
         */
        fun notHis(heard: VoiceApprovalIntent, herVoiceSounded: Boolean): Boolean =
            herVoiceSounded && heard != VoiceApprovalIntent.NONE
    }
}
