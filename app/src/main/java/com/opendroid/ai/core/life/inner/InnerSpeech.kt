package com.opendroid.ai.core.life.inner

import kotlin.math.max
import kotlin.math.min

/**
 * Her inner speech (1.0.21): before a line she drafted goes out, she can reread it against how she is, what she is doing
 * and where things stand between them, and then send it, say it again differently, hold it back, or blurt it as it is.
 * Which one is decided by her state, not by dice and not by a list of words: its features are the shape of the draft
 * (how long, how strong, how like what she just said) and her state, never what the draft says. It adds no wording of its
 * own and no filter on content.
 *
 * Drawn from the self-monitoring account of speech (Levelt's perceptual loop: speakers listen to their own inner
 * speech and can interrupt it) and from dual-process accounts of impulse control (strength model, Baumeister: control is
 * a resource that tiredness and arousal drain, so the drafts that would have been held back get through).
 */
object InnerSpeech {

    enum class Act { SEND, REVISE, WITHHOLD, BLURT }

    data class Draft(
        val text: String,
        /** He spoke to her and this answers; false when she started it. */
        val answering: Boolean,
        val recentSent: List<String> = emptyList(),
        /** Minutes since she last spoke to him. */
        val minutesSinceSpoke: Double = 999.0
    )

    data class State(
        val arousal: Double = 0.3,
        val valence: Double = 0.0,
        val fatigue: Double = 0.0,
        /** How taken up she is by what she is doing, 0..1. */
        val load: Double = 0.0,
        val socialNeed: Double = 0.0,
        val fedUp: Double = 0.0
    )

    /** How the draft sits with her, each 0..1 (1: it does not sit well). */
    data class Appraisal(val mood: Double, val goal: Double, val relationship: Double, val redundancy: Double, val intensity: Double)

    data class Verdict(val act: Act, val appraisal: Appraisal, val impulsivity: Double, val why: String)

    const val BLURT_AT = 0.7
    const val HOLD_AT = 0.55
    const val REVISE_AT = 0.35
    /** An answer to him is not held back for being unprompted; it is judged on how it fits. */
    private const val UNPROMPTED_WEIGHT = 0.35

    /** How strong the shape of the text is: exclamations and capitals and length, 0..1. */
    fun intensity(text: String): Double {
        val letters = text.count { it.isLetter() }.coerceAtLeast(1)
        val caps = text.count { it.isUpperCase() }.toDouble() / letters
        val marks = text.count { it == '!' || it == '?' } / 6.0
        val long = min(1.0, text.length / 600.0)
        return min(1.0, 0.45 * min(1.0, caps * 3) + 0.35 * min(1.0, marks) + 0.2 * long)
    }

    /** Word overlap with what she last said, 0..1 (Jaccard on words of four letters or more). */
    fun redundancy(text: String, recent: List<String>): Double {
        fun words(s: String) = Regex("[\\p{L}']{4,}").findAll(s.lowercase()).map { it.value }.toSet()
        val a = words(text)
        if (a.isEmpty()) return 0.0
        return recent.takeLast(5).maxOfOrNull { r -> val b = words(r); if (b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size } ?: 0.0
    }

    /** Impulsivity: control is drained by tiredness and arousal and by a wish to say it, 0..1. */
    fun impulsivity(s: State): Double = (0.45 * s.arousal + 0.4 * s.fatigue + 0.15 * s.socialNeed).coerceIn(0.0, 1.0)

    fun appraise(d: Draft, s: State): Appraisal {
        val intensity = intensity(d.text)
        // A line stronger than she is (low or flat, a loud line), or a very flat one while she is keyed up, is a poor fit with how she is.
        val fits = (0.35 + 0.5 * s.arousal + 0.2 * max(0.0, s.valence)).coerceIn(0.0, 1.0)
        val tooStrong = max(0.0, intensity - fits)
        val tooFlat = max(0.0, s.arousal - 0.7) * 0.5 * (1 - intensity)
        val mood = min(1.0, 1.5 * tooStrong + tooFlat)
        // Speaking up while she is absorbed in something is out of step with what she is doing; an answer less so.
        val goal = (s.load * (if (d.answering) 0.3 else 1.0)).coerceIn(0.0, 1.0)
        // Starting it herself: she has just spoken, or she is fed up with him, or has little need of him.
        val soon = if (d.answering) 0.0 else (1 - min(1.0, d.minutesSinceSpoke / 30.0))
        val relationship = if (d.answering) (0.4 * s.fedUp).coerceIn(0.0, 1.0)
        else ((UNPROMPTED_WEIGHT + 0.65 * s.fedUp) * (0.5 + 0.5 * soon) + 0.25 * soon - 0.4 * s.socialNeed).coerceIn(0.0, 1.0)
        return Appraisal(mood, goal, relationship, redundancy(d.text, d.recentSent), intensity)
    }

    fun decide(d: Draft, s: State): Verdict {
        val a = appraise(d, s)
        val imp = impulsivity(s)
        val misfit = max(max(a.goal, a.relationship), max(a.redundancy, a.mood))
        // Drained control lets it through as it is, whatever it was going to be judged as.
        if (imp >= BLURT_AT && misfit >= REVISE_AT) return Verdict(Act.BLURT, a, imp, "you did not stop to reread it: you were too wound up or too tired to hold it")
        val effective = misfit * (1 - 0.6 * imp)
        return when {
            effective >= HOLD_AT && (a.relationship >= a.mood || a.goal >= a.mood || a.redundancy >= a.mood) ->
                Verdict(Act.WITHHOLD, a, imp, whyHold(a))
            effective >= REVISE_AT -> Verdict(Act.REVISE, a, imp, whyRevise(a))
            else -> Verdict(Act.SEND, a, imp, "it sat right with you")
        }
    }

    // ── Not quite rational (1.0.23) ──
    // Rereading ends the way a person's does: what she held back for being busy goes out anyway when she wants it said now
    // (present bias), and what she held back for having just said it goes out again when she is fed up and digging in
    // (stubbornness). Both are worked out from her state ([Bias]); neither looks at what the line says.

    /** [v] after her leanings have had their say; the same verdict and state always give the same answer. */
    fun leaned(v: Verdict, m: Bias.Mind): Verdict {
        if (v.act != Act.WITHHOLD) return v
        val a = v.appraisal
        val busyOnly = a.goal >= a.relationship && a.goal >= a.redundancy
        val repeatOnly = a.redundancy >= a.goal && a.redundancy >= a.relationship
        if (busyOnly && Bias.prefersNow(now = 0.4 + 0.6 * m.social, later = 0.6, hoursAway = 1.0, m = m)) {
            return v.copy(act = Act.SEND, why = "it could have waited, but you wanted it said now")
        }
        if (repeatOnly && Bias.contrary(m) >= CONTRARY_REPEATS_AT) {
            return v.copy(act = Act.SEND, why = "you had just said it, and you are not backing down")
        }
        return v
    }

    /** How stubborn she must be to say it again (see [Bias.contrary]). */
    const val CONTRARY_REPEATS_AT = 0.35

    // ── Saying it again (1.0.22) ──────────────────────────────────────────────────────
    // REVISE is a second request to the model on her own route, in her own voice (her card is the system prompt, as in her
    // sleep pass): it gets her draft and her own reason for not being satisfied with it, and writes the line again. There is
    // no wording of what the line should be and no check of what it says; only a failed or empty or cut-off answer falls back to
    // the draft she wrote.

    /** What is added to her card for rereading a draft: that it is hers, not yet sent, and that what comes back is the line alone. */
    const val REVISE_SYSTEM =
        "this is a line of yours that has not gone out yet. you reread it before it does. say it the way you would say it: " +
            "the line only, no quotes, no notes, nothing about what you changed."

    /** The one turn of the request: her draft and what she felt about it ([Verdict.why]). */
    fun revisePage(draft: String, why: String, answering: Boolean): String =
        "you wrote this " + (if (answering) "in answer to him" else "on your own, to say to him") + ":\n" + draft.trim() +
            "\n\nyou reread it and felt: " + why + ".\nsay it again the way it should be, in your own voice. " +
            "if on a second look you would send it as it is, send it as it is."

    const val REVISE_MAX_TOKENS = 600

    /** What she sends: the line she wrote again, or her [draft] where the answer is empty or was cut off. Nothing else is judged. */
    fun readRevision(answer: String?, cutOff: Boolean, draft: String): String {
        val line = answer?.trim().orEmpty()
        return if (line.isEmpty() || cutOff) draft else line
    }

    private fun whyHold(a: Appraisal): String = when {
        a.redundancy >= max(a.goal, a.relationship) -> "you had just said nearly this"
        a.goal >= a.relationship -> "you are in the middle of something and it can wait"
        else -> "it was not the moment to start it with him"
    }

    private fun whyRevise(a: Appraisal): String = when {
        a.mood >= max(a.goal, max(a.relationship, a.redundancy)) -> "it came out stronger or flatter than you are"
        a.redundancy >= a.relationship -> "it was close to what you said a moment ago"
        else -> "it did not quite fit where things are"
    }
}
