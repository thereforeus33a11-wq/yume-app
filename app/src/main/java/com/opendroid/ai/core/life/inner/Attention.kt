package com.opendroid.ai.core.life.inner

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The gate between her senses and her mind (1.0.21). Her eyes and ears are always on, and that must never make her answer
 * everything: a person misses most of what passes and is moved by a little of it. Every percept is scored against who she
 * is and what she is in the middle of, and has one of three fates:
 *
 * - [Fate.FILTERED]: never reaches her (below the floor of attention).
 * - [Fate.ABSORBED]: taken in without notice: it can colour her mood a little and be kept by her memory, but it is not
 *   put in front of her thinking.
 * - [Fate.ATTENDED]: enters her deliberation as something she noticed. Even then it is only told to her as noticed: what
 *   to do about it, or whether to do anything, is hers. Ignoring is a valid outcome, and a noticed percept never sends
 *   a message by itself.
 *
 * The scoring joins four well-established ideas, deterministically (no dice):
 * - **Perceptual load** (Lavie): the more she is taken up by what she is doing, the less of what is not part of it gets
 *   in ([Mind.load]). What belongs to her task or her concerns is not blocked by load.
 * - **Habituation** (Sokolov, Thompson): a stimulus that repeats fades, and comes back after a while without it.
 * - **The cocktail-party effect** (Moray): his voice and his name get in through load, since they matter to her.
 * - **Top-down relevance** (Corbetta and Shulman; Posner): what she is after, what she is worried about, what she cares
 *   about and who matters to her sets what is relevant. Mood tunes it: bored, she notices more; tired, less; keyed up,
 *   more of what is unpleasant.
 */
class Attention(private val capacity: Int = CAPACITY) {

    enum class Sense { SIGHT, HEARING }
    enum class Fate { FILTERED, ABSORBED, ATTENDED }

    /** What one sense reports. [salience] is the bottom-up part, 0 to 1 (how much changed, how loud). */
    data class Percept(
        val sense: Sense,
        /** Tells one kind of stimulus from another, for habituation ("sight:scrolled", "hear:voice:his"). */
        val key: String,
        val salience: Double,
        /** Words that go with it (the labels where she looks, what was said), for matching against what she is after. */
        val words: String = "",
        val hisVoice: Boolean = false,
        val hisName: Boolean = false,
        /** Pleasant (+) or unpleasant (-), -1 to 1, where it is known. */
        val valence: Double = 0.0,
        /** How keyed up it is (his tension, a sudden change), 0 to 1. */
        val arousal: Double = 0.0
    )

    /** Where she is as the percept arrives. */
    data class Mind(
        /** How taken up she is by what she is doing, 0 to 1. */
        val load: Double = 0.0,
        val goalWords: Set<String> = emptySet(),
        /** What else is on her mind: several at once. */
        val concerns: Set<String> = emptySet(),
        val identity: Identity = Identity(),
        val moodValence: Double = 0.0,
        val moodArousal: Double = 0.3,
        val fatigue: Double = 0.0,
        val bored: Double = 0.0,
        val curious: Double = 0.0,
        /** The need for him, 0 to 1. */
        val social: Double = 0.0
    )

    /** What she cares about and who matters to her, read from her own card ([Identity.fromCard]). */
    data class Identity(val cares: Set<String> = emptySet(), val whoMatters: Set<String> = emptySet())

    data class Verdict(val fate: Fate, val score: Double, val relevance: Double, val why: String)

    private class Habit(var strength: Double, var at: Long)

    private val habits = HashMap<String, Habit>()
    private val recent = ArrayDeque<Long>()

    /** How worn the stimulus [key] is by now, 0 to 1 (1: heard it over and over just now). */
    fun worn(key: String, now: Long): Double {
        val h = habits[key] ?: return 0.0
        return 1 - exp(-(h.strength * exp(-(now - h.at).coerceAtLeast(0) / RECOVER_MILLIS)) * HAB_K)
    }

    /** Scores [p] for [mind] at [now] and records that it was met (it wears the next one like it). */
    fun judge(p: Percept, mind: Mind, now: Long): Verdict {
        val wear = worn(p.key, now)
        val h = habits.getOrPut(p.key) { Habit(0.0, now) }
        h.strength = h.strength * exp(-(now - h.at).coerceAtLeast(0) / RECOVER_MILLIS) + 1.0
        h.at = now
        val bottomUp = p.salience.coerceIn(0.0, 1.0) * (1 - wear)

        val text = p.words.lowercase()
        val onTask = mind.goalWords.isNotEmpty() && mind.goalWords.any { it.length > 2 && it in text }
        val onConcern = mind.concerns.any { it.length > 2 && it in text }
        val aboutCare = mind.identity.cares.any { it in text }
        val aboutHim = p.hisVoice || p.hisName || mind.identity.whoMatters.any { it in text }
        var relevance = 0.0
        if (onTask) relevance = max(relevance, REL_TASK)
        if (onConcern) relevance = max(relevance, REL_CONCERN)
        if (aboutCare) relevance = max(relevance, REL_CARE)
        if (aboutHim) relevance = max(relevance, if (p.hisName) REL_NAME else REL_HIM)
        // His voice reaches her more when she has been missing him; being bored makes anything new more welcome.
        if (p.hisVoice || p.hisName) relevance = min(1.0, relevance + 0.2 * mind.social)
        relevance = min(1.0, relevance + 0.15 * mind.bored * (1 - wear) + 0.1 * mind.curious * (1 - wear))

        // Load blocks what is not hers to attend to; his voice and name, her task and her concerns come through it.
        val blocks = LOAD_BLOCK * mind.load.coerceIn(0.0, 1.0)
        val through = when {
            p.hisName -> 0.85
            p.hisVoice -> 0.9
            onTask -> 1.0
            onConcern -> 0.5
            else -> 0.0
        }
        val loadFactor = 1 - blocks * (1 - through)
        val tired = 1 - TIRED_BLUNT * mind.fatigue.coerceIn(0.0, 1.0)
        // Keyed up and low, she is quicker to catch what is unpleasant.
        val threat = if (p.valence < 0) 0.25 * max(0.0, mind.moodArousal - 0.3) * -p.valence else 0.0
        val raw = (W_BOTTOM * bottomUp + W_TOP * relevance + threat) * loadFactor * tired

        val bar = (ATTEND_BAR - BORED_EASE * mind.bored + LOAD_RAISE * mind.load).coerceIn(0.25, 0.8)
        var fate = when {
            raw >= bar -> Fate.ATTENDED
            raw >= ABSORB_BAR -> Fate.ABSORBED
            else -> Fate.FILTERED
        }
        // Her mind holds only so much at once.
        if (fate == Fate.ATTENDED) {
            while (recent.isNotEmpty() && now - recent.first() > CAPACITY_WINDOW_MILLIS) recent.removeFirst()
            if (recent.size >= capacity && !p.hisName) fate = Fate.ABSORBED else recent.addLast(now)
        }
        val why = buildString {
            append(if (aboutHim) "it was about him" else if (onTask) "it was what i am after" else if (onConcern) "it touched something on my mind" else if (aboutCare) "it touched something i care about" else "it stood out")
            if (wear > 0.5) append(", but i have met it again and again")
            if (mind.load > 0.6 && through < 0.5) append(", and i was taken up")
        }
        return Verdict(fate, raw, relevance, why)
    }

    companion object {
        const val CAPACITY = 3
        const val CAPACITY_WINDOW_MILLIS = 60_000L
        const val RECOVER_MILLIS = 120_000.0
        const val HAB_K = 0.5
        const val REL_TASK = 0.8
        const val REL_CONCERN = 0.65
        const val REL_CARE = 0.55
        const val REL_HIM = 0.8
        const val REL_NAME = 1.0
        const val LOAD_BLOCK = 0.85
        const val TIRED_BLUNT = 0.4
        const val W_BOTTOM = 0.45
        const val W_TOP = 0.55
        const val ATTEND_BAR = 0.45
        const val ABSORB_BAR = 0.12
        const val BORED_EASE = 0.15
        const val LOAD_RAISE = 0.1
    }
}

/** Her identity as the gate uses it, read from her own card at the time and never held as text of its own. */
object IdentityWords {
    private val STOP = setOf(
        "that", "this", "with", "have", "from", "your", "you're", "they", "them", "then", "than", "what", "when", "where", "which", "while",
        "there", "their", "about", "would", "could", "should", "will", "just", "like", "into", "over", "only", "also", "even", "more", "most",
        "some", "such", "very", "much", "make", "made", "does", "doesn't", "don't", "never", "always", "every", "being", "been", "were", "here",
        "each", "other", "after", "before", "because", "still", "back", "know", "want", "need", "feel", "say", "said", "give", "take", "keep"
    )

    /**
     * Headings of her card whose words say what she cares about; others are about how she writes. A card an owner saved
     * before 1.0.23 is headed in the second person (YOU); the one that ships now is headed in the first (I).
     */
    private val ABOUT = listOf("WHAT I AM", "WHAT YOU ARE", "WANT", "GIRL I USED", "GIRL YOU USED", "MONEY", "RING", "TRUE THINGS")

    /**
     * The words she cares about and the names that matter to her, from the card's own sections: the words that recur most
     * in the sections about who she is and what she wants, and the capitalised names in them, with [ownerName].
     */
    fun fromCard(card: String, sections: List<Pair<String, String>>, ownerName: String?): Attention.Identity {
        val body = sections.filter { (h, _) -> ABOUT.any { it in h } }.joinToString("\n") { it.second }
        val count = HashMap<String, Int>()
        for (w in Regex("[A-Za-z']{4,}").findAll(body.lowercase()).map { it.value.trim('\'') }) {
            if (w in STOP) continue
            count[w] = (count[w] ?: 0) + 1
        }
        val cares = count.entries.filter { it.value >= 2 }.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(MAX_CARES).map { it.key }.toSet()
        val names = HashSet<String>()
        Regex("(?<![.!?]\\s)(?<!^)\\b([A-Z][a-z]{2,})\\b").findAll(body).forEach { m ->
            val n = m.groupValues[1]
            if (n.lowercase() !in STOP) names += n.lowercase()
        }
        ownerName?.takeIf { it.isNotBlank() }?.let { o -> o.lowercase().split(' ').filter { it.length > 2 }.forEach { names += it } }
        return Attention.Identity(cares, names.take(MAX_NAMES).toSet() + names.intersect(ownerName.orEmpty().lowercase().split(' ').toSet()))
    }

    const val MAX_CARES = 40
    const val MAX_NAMES = 20
}
