package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.inner.Attention
import com.opendroid.ai.core.life.vision.Change
import com.opendroid.ai.core.life.vision.Percept

/**
 * Her sight as a percept for the gate ([Attention]) (1.0.21): how much changed on the screen is the bottom-up part (a cut to
 * another screen is a lot, a scroll or a loader less, a still screen next to nothing) and the words are the labels where
 * she looks and those at the edge, which the gate matches against what she is after and what she cares about.
 */
object SightGate {

    fun percept(p: Percept): Attention.Percept {
        val salience = when (p.change.kind) {
            Change.Kind.CUT -> 0.9
            Change.Kind.FIRST -> 0.7
            Change.Kind.CHANGED -> (0.25 + p.change.share * 2.0).coerceAtMost(0.9)
            Change.Kind.SCROLLED -> 0.45
            Change.Kind.ANIMATING -> 0.3
            Change.Kind.STILL -> 0.05
        }
        val words = (p.fovea.flatMap { listOf(it.text, it.desc) } + p.periphery).filter { it.isNotBlank() }.joinToString(" ").take(600)
        return Attention.Percept(Attention.Sense.SIGHT, "sight:" + p.change.kind.name.lowercase(), salience, words)
    }

    /** How taken up she is by an outing that has gone [steps] steps: it grows as she gets into it and stays below full. */
    fun load(steps: Int): Double = (0.45 + 0.1 * steps.coerceAtMost(4)).coerceAtMost(0.85)
}
