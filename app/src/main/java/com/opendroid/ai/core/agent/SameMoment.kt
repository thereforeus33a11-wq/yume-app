package com.opendroid.ai.core.agent

/**
 * One thing done once when he and she ask the phone for it at the same moment (HER_PRINCIPLES,
 * "No turns, no pauses, no waiting": no window refuses a command of hers). Nothing holds a command
 * of hers back for a while after one of his: each runs as it comes. Only where a step of a plan of
 * hers and a step of a plan of his would do exactly the same thing ([key]: the same action with the
 * same values) within [MILLIS] of each other is the second not done again: the phone did it already,
 * once, and the one whose step it was is told so as a fact ([toldToHer]).
 *
 * Pure, and in memory only: the keys it holds are an action's name and its values, for [MILLIS],
 * and nothing here logs (I8).
 */
internal class SameMoment {

    /** A step that ran: what it did ([key]), whose plan it was in ([hers]), and when. */
    data class Ran(val key: String, val hers: Boolean, val atMillis: Long)

    private val ran = ArrayDeque<Ran>()

    /**
     * Before a step runs: the step of the other one's (his for [hers], hers otherwise) that did the
     * very same thing at most [MILLIS] before [atMillis], or null when there is none and the step runs.
     */
    fun earlier(key: String, hers: Boolean, atMillis: Long): Ran? = synchronized(ran) {
        forgetOld(atMillis)
        ran.lastOrNull { it.key == key && it.hers != hers && atMillis - it.atMillis in 0..MILLIS }
    }

    /** A step that did [key] ran at [atMillis], in a plan of hers or of his. */
    fun ran(key: String, hers: Boolean, atMillis: Long) = synchronized(ran) {
        forgetOld(atMillis)
        ran.addLast(Ran(key, hers, atMillis))
        while (ran.size > MAX_KEPT) ran.removeFirst()
    }

    private fun forgetOld(atMillis: Long) {
        while (ran.isNotEmpty() && atMillis - ran.first().atMillis > MILLIS) ran.removeFirst()
    }

    companion object {
        /** Two steps that do the same thing this close together are one thing asked for twice: it is done once. */
        const val MILLIS = 30_000L

        private const val MAX_KEPT = 32

        /** What a step does, for comparing: its action's name and its values, each trimmed, in lower case, in key order. */
        fun key(action: String, params: Map<String, String>): String =
            action.trim().uppercase() + params.toSortedMap().entries.joinToString(prefix = "(", postfix = ")", separator = ";") { (k, v) ->
                k.trim().lowercase() + "=" + v.trim().lowercase().replace(SPACES, " ")
            }

        private val SPACES = Regex("""\s+""")

        /** The step's result in the chat when it was not done a second time: the phone's own words. */
        const val DONE_ONCE = "Done once: the same step had run a moment before."

        /** The action, as she is told it: its name in plain words, never its values. */
        fun said(action: String): String = action.trim().lowercase().replace('_', ' ')

        /**
         * What her stream is told when a step was not done a second time: [hers], the step was in a plan
         * of hers and his had done the same; otherwise the other way round.
         */
        fun toldToHer(action: String, hers: Boolean): String = if (hers) {
            "the phone did not do \"${said(action)}\" a second time for your command: it had done the same for a command of his a moment before. it was done once."
        } else {
            "the phone did not do \"${said(action)}\" a second time for his command: it had done the same for yours a moment before. it was done once."
        }
    }
}
