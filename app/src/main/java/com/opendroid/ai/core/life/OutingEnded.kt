package com.opendroid.ai.core.life

/**
 * How an outing of hers ended, in the words she is told it: in the tail of her own time (her own-time
 * page's last outing, look and time on his screen) and in the phone's record of a time on his screen,
 * which is read to her as well. [HerLog.EndedBy.words] are the log's own, for his screen.
 */
object OutingEnded {

    /**
     * What of his ends an outing of hers ([HerLog.EndedBy.HIS_MESSAGE]): his message, or his voice said to her (her
     * ears hand his settled speech to her own life as his talk, [OwnLife.heTalks]).
     */
    const val HIS_WORDS = "he wrote or talked to you"

    /** How an outing ended when a step of it was cut for him ([HerLog.EndedBy.HIS_TALK]). */
    const val HIS_TALK_ENDED = "his voice or a message of his came while a step was under way"

    /** How an outing to read, for the news or on his screen ended. */
    fun words(ended: HerLog.EndedBy): String = when (ended) {
        HerLog.EndedBy.DONE -> "you were done"
        HerLog.EndedBy.HIS_MESSAGE -> HIS_WORDS
        HerLog.EndedBy.STOP -> "he pressed stop"
        HerLog.EndedBy.TIME -> "its minutes ran out"
        HerLog.EndedBy.STEPS -> "its steps ran out"
        HerLog.EndedBy.BUDGET -> "his calls on your own ran low"
        HerLog.EndedBy.ASLEEP -> "you lay down to sleep"
        HerLog.EndedBy.GUARD -> "three of your searches or links would have carried something about him"
        HerLog.EndedBy.ERROR -> "something failed"
        HerLog.EndedBy.HIS_TALK -> HIS_TALK_ENDED
        HerLog.EndedBy.BROKE_OFF -> "the app was stopped"
        HerLog.EndedBy.TAKEOVER -> "he took his phone back"
        HerLog.EndedBy.SCREEN_OFF -> "his screen went off or locked"
        HerLog.EndedBy.CALL -> "a call came in"
        HerLog.EndedBy.NOTIFICATION -> "a notification came up on his screen"
        HerLog.EndedBy.NEEDS_HIM -> "a sign-in, payment or permission screen came up, which is his to answer"
        HerLog.EndedBy.SWITCHED_OFF -> "your own life or his screen for you was switched off"
        else -> ended.words
    }

    /** How a time on his screen ended: his words end it at once, as his touch does, since his screen is his while he is there. */
    fun onHisScreen(ended: HerLog.EndedBy): String = when (ended) {
        HerLog.EndedBy.HIS_MESSAGE -> "$HIS_WORDS: his screen is his while he does"
        else -> words(ended)
    }

    /** How a look was called off. */
    fun ofLook(ended: HerLog.EndedBy): String = when (ended) {
        HerLog.EndedBy.HIS_MESSAGE -> HIS_WORDS
        HerLog.EndedBy.STOP -> "he pressed stop"
        HerLog.EndedBy.SCREEN_OFF -> "his screen went off or locked"
        HerLog.EndedBy.CALL -> "a call came in"
        HerLog.EndedBy.ASLEEP -> "you lay down to sleep"
        HerLog.EndedBy.SWITCHED_OFF -> "your own life was switched off"
        HerLog.EndedBy.BROKE_OFF -> "the app was stopped"
        HerLog.EndedBy.ERROR -> "something failed"
        HerLog.EndedBy.HIS_TALK -> HIS_TALK_ENDED
        // The rest as an outing's ending is said to her: the log's own words are about her, not to her.
        else -> words(ended)
    }
}
