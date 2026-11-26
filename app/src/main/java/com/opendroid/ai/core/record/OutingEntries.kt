package com.opendroid.ai.core.record

import java.util.UUID

/**
 * The entry of one outing of hers on his screen, lent ([Starter.HER_OUTING]): she was in one of
 * his apps, logged in as him, and only looked. The phone did what her outing did there, so the
 * record holds it beside what he and his macros did: which app, how she got the screen (his
 * setting or his yes), every kind of move with its count, each search with her words as they
 * were typed into the app, the taps the look-only guard refused, and how the screen was given
 * back.
 *
 * What it never holds: what was on his screen (posts, captions, comments, pictures, what her
 * eyes said of them), her thoughts, and her lines. A label she tapped is not kept either: the
 * record keeps what the phone did, not what it showed.
 *
 * The record is read to her, in the tail of her own time, so the words it keeps of her are said to her: "you".
 */
object OutingEntries {

    /** One outing on his screen, as it ended. */
    data class PhoneTime(
        /** The app's name: "TikTok". */
        val app: String,
        /** Her go: words, cut short, for "why". */
        val words: String,
        val startedAt: Long,
        val endedAt: Long,
        /** He let her on the question his settings asked; otherwise his setting let it start. */
        val hisYes: Boolean,
        /** Her app was launched on his screen. */
        val opened: Boolean,
        /** It came to the front: an app launched that never showed is an outing that failed. */
        val arrived: Boolean = opened,
        val scrolls: Int = 0,
        val taps: Int = 0,
        val tabs: Int = 0,
        val backs: Int = 0,
        val watchedMillis: Long = 0L,
        /** Her search words, as they were typed into the app's search box, in order. */
        val searches: List<String> = emptyList(),
        /** Searches whose words were held back: they would have carried something about him. */
        val searchesHeldBack: Int = 0,
        /** Taps the look-only guard refused, by what they would have been ("a like or a dislike"). */
        val refused: Map<String, Int> = emptyMap(),
        /** How it ended, in her words as she is told it ([com.opendroid.ai.core.life.OutingEnded.onHisScreen]): "he took his phone back". */
        val ended: String,
        /** How the screen was given back: "home", "his app", or why it was not touched. */
        val gaveBack: String,
        /** Ended early: by his hand, a call, a lock, a rule; not by her being done. */
        val early: Boolean
    )

    fun phoneTime(run: PhoneTime): PhoneLogEntry {
        val steps = ArrayList<PhoneLogStep>()
        fun step(line: String, kind: String, end: StepEnd = StepEnd.DONE, words: List<SentWords> = emptyList(), reason: String? = null) {
            steps += PhoneLogStep(line = line, kind = kind, app = run.app, words = words, end = end, reason = reason)
        }
        if (run.opened) step("opened ${run.app} on his screen", "Open app") else step("opened ${run.app} on his screen", "Open app", StepEnd.FAILED)
        if (run.opened && !run.arrived) step("${run.app} did not come to the front", "Open app", StepEnd.FAILED)
        if (run.scrolls > 0) step("scrolled ${times(run.scrolls)}", "Scroll")
        if (run.taps > 0) step("tapped into ${count(run.taps, "post, video, profile or comments", "posts, videos, profiles or comments")}", "Tap")
        if (run.tabs > 0) step("switched tabs ${times(run.tabs)}", "Switch tab")
        if (run.backs > 0) step("went back ${times(run.backs)}", "Back")
        for (words in run.searches) step("searched ${run.app}", "Search", words = listOf(SentWords("search", words)))
        if (run.searchesHeldBack > 0) {
            step(
                "searches not typed: ${run.searchesHeldBack}", "Search", StepEnd.NOT_RUN,
                reason = "your words would have carried something about him"
            )
        }
        if (run.watchedMillis > 0) step("watched for ${duration(run.watchedMillis)}", "Watch")
        for ((what, n) in run.refused) {
            step("not tapped: ${count(n, what, what)}", "Look only", StepEnd.NOT_RUN, reason = "you have no account of your own and only look")
        }
        step("gave the screen back: ${run.gaveBack}", "Give back", if (run.gaveBack.startsWith("not ")) StepEnd.NOT_RUN else StepEnd.DONE)
        return PhoneLogEntry(
            id = "outing-${UUID.randomUUID()}",
            at = run.startedAt,
            endedAt = run.endedAt,
            who = Starter.HER_OUTING,
            why = run.words.takeIf { it.isNotBlank() }?.let { "go: $it; it ended: ${run.ended}" } ?: "it ended: ${run.ended}",
            letThrough = if (run.hisYes) LetThrough.HIS_YES else LetThrough.HIS_SETTING,
            steps = steps,
            outcome = when {
                !run.opened || !run.arrived -> Outcome.FAILED
                run.early -> Outcome.STOPPED
                else -> Outcome.DONE
            }
        ).bounded()
    }

    private fun times(n: Int): String = if (n == 1) "once" else "$n times"

    private fun count(n: Int, one: String, many: String): String = if (n == 1) "1 $one" else "$n $many"

    private fun duration(millis: Long): String {
        val seconds = (millis + 500) / 1_000
        return if (seconds < 60) "$seconds s" else "${seconds / 60} min ${seconds % 60} s"
    }
}
