package com.opendroid.ai.core.life.vision

import com.opendroid.ai.core.life.OutingPrompt
import kotlin.math.abs

/**
 * What her sight is, said to her in a few plain lines (1.0.20): what is sharp where her eyes rest, the edge, what
 * changed since her last step, and what was just there. Facts of the screen only; the labels are other people's words
 * and stand fenced as they do everywhere else on her screen.
 */
object SightText {

    const val HEADING = "=== YOUR SIGHT (live from his screen, looked at about once a second while you are on it) ==="

    /** The lines for [percept], with the [moments] since her last step and the older ones before them. */
    fun lines(percept: Percept, moments: List<Moment>, lastStepAt: Long, nowMillis: Long): String = buildString {
        append(HEADING).append('\n')
        val at = VisualState.zoneOf(percept.gaze.x, percept.gaze.y, percept.width, percept.height)
        if (percept.fovea.isEmpty()) {
            append("your eyes rest ").append(at).append(": nothing with words on it there.\n")
        } else {
            append("your eyes rest ").append(at).append(" (").append(percept.gaze.why).append("); sharp there: ")
            append(percept.fovea.joinToString(" · ") { OutingPrompt.fenced(it.shownLabel.lineSequence().first().take(40)) })
            append('\n')
        }
        percept.periphery.forEach { append(it).append('\n') }
        if (percept.needsPixels) {
            append("the screen's own labels are too few to go by (${percept.labelled}): what is on it is read from the picture of it.\n")
        }
        val since = moments.filter { it.atMillis > lastStepAt }
        val before = moments.filter { it.atMillis <= lastStepAt }.takeLast(3)
        if (since.isNotEmpty()) {
            append("since your last step (").append(((nowMillis - lastStepAt).coerceAtLeast(0) / 1_000)).append(" s): ")
            append(compact(since.map { it.said })).append('\n')
        }
        if (before.isNotEmpty()) {
            append("just before that: ").append(compact(before.map { it.said })).append('\n')
        }
        append(change(percept.change)).append('\n')
    }

    /** The same thing said in a row, once each, with a count where it repeated. */
    fun compact(said: List<String>): String {
        val out = ArrayList<Pair<String, Int>>()
        for (s in said) if (out.isNotEmpty() && out.last().first == s) out[out.lastIndex] = s to out.last().second + 1 else out += s to 1
        return out.joinToString("; ") { (s, n) -> if (n > 1) "$s (x$n)" else s }
    }

    private fun change(c: Change): String = when (c.kind) {
        Change.Kind.FIRST -> "this is the first look."
        Change.Kind.STILL -> "right now nothing is moving."
        Change.Kind.SCROLLED -> "right now the content is moving ${if (c.dyRows > 0) "up" else "down"}, about ${abs((c.dyShare * 100).toInt())}% of the screen."
        Change.Kind.CUT -> "right now the whole screen has just changed."
        Change.Kind.ANIMATING -> "right now part of the screen keeps moving, like a video or an animation."
        Change.Kind.CHANGED -> "right now part of the screen has just changed."
    }
}
