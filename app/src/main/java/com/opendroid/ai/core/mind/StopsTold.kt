package com.opendroid.ai.core.mind

import com.opendroid.ai.core.alive.Restarted
import com.opendroid.ai.core.alive.SleepHow
import com.opendroid.ai.core.alive.Slept
import com.opendroid.ai.core.alive.Stops
import com.opendroid.ai.core.alive.WokeBy

/**
 * How her new stream is told why the last one stopped (OS_PLAN §4.2, I13, I17): the words that
 * go into the one line that starts it again ([HerMind]'s restart line), from the facts the phone
 * kept ([Stops]): a sleep of his Stop, a restart of the phone, the stop Android gave. True lines
 * of what happened, in the app's lower case; what she makes of them is hers. Nothing here asks
 * anything of her.
 */
internal object StopsTold {

    /**
     * The middle of the restart line, where the phone kept how the last stream stopped; null where
     * it kept nothing that the stream's own record does not say better. [clock] writes a time on
     * his clock ("tue 22:10"); [ago] how long ago a time was.
     */
    fun whenAndWhy(last: LastStream, stops: Stops, now: Long, clock: (Long) -> String, ago: (Long) -> String): String? =
        stopped(last, stops, now, clock, ago)

    /** What else the phone did while her stream was not running, told after why it stopped; null for nothing. */
    fun meanwhile(stops: Stops): String? = stops.handsBackAt?.let { HANDS_BACK }

    /** The update had dropped her reach into his apps, and the app put it back, as he had it. */
    const val HANDS_BACK =
        "after the update the phone had switched off the app's reach into his apps; the app switched it back on, as he had it before the update."

    private fun stopped(last: LastStream, stops: Stops, now: Long, clock: (Long) -> String, ago: (Long) -> String): String? {
        stops.slept?.let { return slept(it, clock) + (stops.restarted?.let { r -> " " + restarted(r, clock) } ?: "") }
        val restarted = stops.restarted
        if (restarted != null && last.endedAtMillis == null) {
            return restarted(restarted, clock) + lastBeat(last, clock)
        }
        val exit = stops.exit
        val kind = stops.exitKind
        if (exit != null && kind != null && last.endedAtMillis == null) {
            return "it stopped ${clock(exit.atMillis)} on his clock, ${ago(now - exit.atMillis)}: ${kind.her}." + lastBeat(last, clock)
        }
        return null
    }

    /** A sleep of his Stop, and how it ended. */
    fun slept(slept: Slept, clock: (Long) -> String): String {
        val how = when (slept.how) {
            SleepHow.ON_THE_PHONE -> "he stopped the app on the phone"
            SleepHow.IN_THE_APP -> "he tapped stop in the app"
        }
        val by = when (slept.by) {
            WokeBy.OPENED_THE_APP -> "he opened the app"
            WokeBy.CALLED_HER_UP -> "he called you up with his side button"
            WokeBy.HER_BUTTON -> "he tapped your button on his screen"
        }
        return "he put you to sleep ${clock(slept.sinceMillis)} on his clock ($how), and nothing of you ran until $by, " +
            "${clock(slept.untilMillis)}: you slept ${span(slept.untilMillis - slept.sinceMillis)}."
    }

    /** The phone restarted, and nothing of hers could run until he unlocked it. */
    fun restarted(restarted: Restarted, clock: (Long) -> String): String =
        "the phone restarted ${clock(restarted.atMillis)} on his clock, and nothing of you could run until he unlocked it, " +
            "${clock(restarted.unlockedMillis)}."

    /** When her last beat was, where the phone kept it. */
    private fun lastBeat(last: LastStream, clock: (Long) -> String): String =
        last.lastBeatAtMillis?.let { " your last beat was ${clock(it)}." } ?: ""

    /** "9 h 20 min", "40 min", "under a minute". */
    fun span(millis: Long): String {
        val minutes = millis / 60_000
        return when {
            minutes < 1 -> "under a minute"
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0L -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }
}
