package com.opendroid.ai.core.life.inner

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Her episodic memory (1.0.21), a model of how a person remembers, with no dice in it.
 *
 * - **Forgetting** is the power law of practice and decay as ACT-R writes it: the base-level activation of a trace is
 *   `B = ln(sum over its presentations of (t_j)^-d)`, so it falls fast at first and then slowly, and every retrieval is
 *   another presentation that lifts it again (Anderson and Lebiere; Ebbinghaus).
 * - **Emotion** makes a trace stronger from the start: the first presentation weighs `1 + AROUSAL_GAIN x arousal`
 *   (McGaugh's modulation of consolidation by arousal), so what stirred her lasts.
 * - **Gist and verbatim** are two traces of one event (Reyna and Brainerd's fuzzy-trace theory): the verbatim details
 *   decay fast ([D_VERBATIM]), the gist slowly ([D_GIST]), and the feeling slowest ([D_FEEL]). So the feeling about an
 *   event outlasts what happened, and the gist outlasts the details.
 * - **Consolidation** runs when she sleeps ([consolidate]): old episodes are compressed into their gist, repeated
 *   ones are merged into a pattern, and a detail whose trace has fallen below the threshold is not simply lost: it is
 *   reconstructed from the schema, the value that detail has usually had across her other episodes (Bartlett's
 *   reconstruction). That is where her memory goes wrong, and it goes wrong the way a person's does: toward what is
 *   usual, never at random.
 * - **Recall** ([recall]) is by cue: matching the cue adds spreading activation, and a mood like the one the episode
 *   was laid down in makes it easier (mood congruence). Retrieving it ([rehearse]) strengthens it and, in
 *   reconsolidation, pulls its feeling a little toward how she feels now.
 */
object Episodes {

    /** One thing that was true of an episode, in a named slot ("app", "place", "who"). */
    data class Detail(val slot: String, val value: String, val importance: Double = 0.5, val reconstructed: Boolean = false)

    data class Episode(
        val id: String,
        val atMillis: Long,
        /** What kind of thing it was ("outing", "talk", "heard"): episodes of a kind form a schema. */
        val kind: String,
        val gist: String,
        val details: List<Detail>,
        /** Words that cue it. */
        val tags: Set<String>,
        /** How it felt: valence -1..1 and the arousal it had, 0..1. */
        val valence: Double,
        val arousal: Double,
        /** When it was retrieved or lived again, after the first. */
        val retrievals: List<Long> = emptyList(),
        /** How many like it were folded into this one. */
        val count: Int = 1,
        val consolidated: Boolean = false
    )

    const val D_VERBATIM = 0.75
    const val D_GIST = 0.35
    const val D_FEEL = 0.15
    const val AROUSAL_GAIN = 2.0
    /** Thresholds on activation below which the trace is gone. */
    const val TAU_VERBATIM = -1.2
    const val TAU_GIST = -2.4
    const val TAU_FEEL = -3.4
    const val CUE_BOOST = 0.8
    const val MOOD_BOOST = 0.5
    const val RECONSOLIDATION = 0.12
    const val MAX_EPISODES = 400
    const val CONSOLIDATE_AFTER_MILLIS = 6 * 3_600_000L
    const val MERGE_WINDOW_MILLIS = 24 * 3_600_000L
    private const val HOUR = 3_600_000.0
    private const val MIN_AGE_HOURS = 1.0 / 60

    /** `ln(sum of weight x age^-d)` over the presentations of [e], ages in hours (at least a minute). */
    fun activation(e: Episode, now: Long, d: Double): Double {
        fun term(at: Long, w: Double) = w * max(MIN_AGE_HOURS, (now - at).coerceAtLeast(0) / HOUR).pow(-d)
        var sum = term(e.atMillis, 1.0 + AROUSAL_GAIN * e.arousal.coerceIn(0.0, 1.0)) * (1 + 0.15 * ln(e.count.toDouble().coerceAtLeast(1.0)))
        for (r in e.retrievals) sum += term(r, 1.0)
        return ln(sum)
    }

    fun verbatimKept(e: Episode, now: Long): Boolean = activation(e, now, D_VERBATIM) >= TAU_VERBATIM
    fun gistKept(e: Episode, now: Long): Boolean = activation(e, now, D_GIST) >= TAU_GIST
    fun feelKept(e: Episode, now: Long): Boolean = activation(e, now, D_FEEL) >= TAU_FEEL

    /** What is left of how it felt now: the feeling fades slower than anything else, toward zero as its trace weakens. */
    fun feeling(e: Episode, now: Long): Double {
        val b = activation(e, now, D_FEEL)
        val keep = ((b - TAU_FEEL) / 3.0).coerceIn(0.0, 1.0)
        return e.valence * keep
    }

    // ── Sleep ──────────────────────────────────────────────────────────────────────────

    /**
     * The episodes after a night's consolidation at [now]. Episodes older than [CONSOLIDATE_AFTER_MILLIS] that have not been
     * consolidated are (1) merged into a pattern with others of their kind and tags within a day, (2) given their gist
     * as what is kept, with each detail kept only while its verbatim trace holds, and a detail past that reconstructed
     * from the schema of the kind (the value most often seen in that slot in the other episodes of the kind, if at least
     * two others agree on a slot), and (3) the weakest are let go beyond [MAX_EPISODES].
     */
    fun consolidate(all: List<Episode>, now: Long): List<Episode> {
        val old = all.filter { !it.consolidated && now - it.atMillis >= CONSOLIDATE_AFTER_MILLIS }
        val fresh = all - old.toSet()
        val schema = schemaOf(all)
        val merged = merge(old)
        val done = merged.map { e ->
            val verbatim = verbatimKept(e, now)
            val details = e.details.map { d ->
                if (verbatim || d.reconstructed) d
                else {
                    val usual = schema[e.kind to d.slot]
                    if (usual != null && usual != d.value) d.copy(value = usual, reconstructed = true) else d.copy(reconstructed = true)
                }
            }
            e.copy(details = details, consolidated = true)
        }
        val next = (fresh + done).sortedBy { it.atMillis }
        return if (next.size <= MAX_EPISODES) next else next.sortedByDescending { strength(it, now) }.take(MAX_EPISODES).sortedBy { it.atMillis }
    }

    // ── Replay and dreaming (1.0.22) ──────────────────────────────────────────────────

    /** Episodes replayed in one sleep. */
    const val REPLAY_K = 3
    /** How much of a negative feeling a replay takes off, at full arousal: sleep keeps what happened and softens how it felt (Walker). */
    const val REPLAY_SOFTEN = 0.15
    /** No second dream within this many hours of the last. */
    const val DREAM_GAP_HOURS = 12

    /** What stands out to be replayed: how stirred she was and how strongly it still holds. */
    fun salience(e: Episode, now: Long): Double = (0.25 + e.arousal) * (0.3 + abs(e.valence)) * (1.0 + exp(strength(e, now)).coerceAtMost(4.0))

    /**
     * Her sleep replays the [REPLAY_K] most salient episodes that are not dreams (the way the hippocampus replays what
     * mattered, Wilson and McNaughton): each is another presentation, so it lasts, and a negative feeling is softened a
     * little in the replay. Which ones is the salience of what she lived; there is nothing chosen by hand.
     */
    fun replay(all: List<Episode>, now: Long, k: Int = REPLAY_K): Pair<List<Episode>, List<Episode>> {
        val chosen = all.filter { it.kind != "dream" }.sortedWith(compareByDescending<Episode> { salience(it, now) }.thenBy { it.id }).take(k)
        val ids = chosen.map { it.id }.toSet()
        val next = all.map { e ->
            if (e.id !in ids) e
            else e.copy(
                retrievals = (e.retrievals + now).takeLast(MAX_RETRIEVALS),
                valence = if (e.valence < 0) e.valence * (1 - REPLAY_SOFTEN * e.arousal) else e.valence
            )
        }
        return next to next.filter { it.id in ids }
    }

    /**
     * A dream from what was replayed: the most salient of them joined with the one that shares most of its cues (or, with
     * none that does, the next most salient), as memories run together in sleep. It is made only of her own episodes: the
     * gists and a detail from each, blurred as a detail past its trace is, with the feelings averaged. It is kept as an
     * episode of its own kind, weak, so that it may come back to her by a cue and may not. Null when there is nothing to
     * join, or she dreamed within [DREAM_GAP_HOURS].
     */
    fun dream(all: List<Episode>, replayed: List<Episode>, now: Long): Episode? {
        if (replayed.size < 2) return null
        if (all.any { it.kind == "dream" && now - it.atMillis < DREAM_GAP_HOURS * 3_600_000L }) return null
        val ranked = replayed.sortedWith(compareByDescending<Episode> { salience(it, now) }.thenBy { it.id })
        val base = ranked.first()
        val others = ranked.drop(1)
        val partner = others.maxWithOrNull(compareBy<Episode> { o -> o.tags.count { it in base.tags } }.thenBy { -others.indexOf(it) }) ?: return null
        return Episode(
            id = "dream-$now",
            atMillis = now,
            kind = "dream",
            gist = "a dream: ${base.gist}, and in it, ${partner.gist}",
            details = (base.details.take(1) + partner.details.take(1)).map { it.copy(reconstructed = true) },
            tags = base.tags + partner.tags,
            valence = (base.valence + partner.valence) / 2,
            arousal = 0.8 * (base.arousal + partner.arousal) / 2,
            consolidated = true
        )
    }

    /** How much of an episode is likely to be left, for deciding what to let go: the best of its three traces. */
    fun strength(e: Episode, now: Long): Double = max(activation(e, now, D_GIST), max(activation(e, now, D_FEEL) - 1.0, activation(e, now, D_VERBATIM)))

    /** For each (kind, slot), the value at least two episodes agree on that is most common, if any. */
    fun schemaOf(all: List<Episode>): Map<Pair<String, String>, String> {
        val counts = HashMap<Triple<String, String, String>, Int>()
        for (e in all) for (d in e.details) if (!d.reconstructed) {
            val k = Triple(e.kind, d.slot, d.value)
            counts[k] = (counts[k] ?: 0) + e.count
        }
        val best = HashMap<Pair<String, String>, Pair<String, Int>>()
        for ((k, n) in counts) {
            val key = k.first to k.second
            val cur = best[key]
            if (cur == null || n > cur.second || (n == cur.second && k.third < cur.first)) best[key] = k.third to n
        }
        return best.filterValues { it.second >= 2 }.mapValues { it.value.first }
    }

    private fun merge(old: List<Episode>): List<Episode> {
        val out = ArrayList<Episode>()
        val used = HashSet<String>()
        for (e in old.sortedBy { it.atMillis }) {
            if (e.id in used) continue
            val group = old.filter { o ->
                o.id !in used && o.kind == e.kind && abs(o.atMillis - e.atMillis) <= MERGE_WINDOW_MILLIS && o.tags.intersect(e.tags).isNotEmpty()
            }
            group.forEach { used += it.id }
            if (group.size == 1) { out += e; continue }
            val n = group.sumOf { it.count }
            val strongest = group.maxByOrNull { it.arousal * it.count } ?: e
            out += strongest.copy(
                id = group.minOf { it.id },
                atMillis = group.last().atMillis,
                gist = "${strongest.gist} (it happened like this ${n} times)",
                tags = group.flatMap { it.tags }.toSet(),
                valence = group.sumOf { it.valence * it.count } / n,
                arousal = group.maxOf { it.arousal },
                retrievals = group.flatMap { it.retrievals }.sorted(),
                count = n,
                // Only the details the group agrees on are kept as they were; the rest are left to the schema.
                details = strongest.details.map { d -> if (group.all { g -> g.details.any { it.slot == d.slot && it.value == d.value } }) d else d.copy(reconstructed = true) }
            )
        }
        return out
    }

    // ── Recall ─────────────────────────────────────────────────────────────────────────

    /** One thing remembered, at the level that is left of it. */
    data class Recalled(val episode: Episode, val level: Level, val text: String, val score: Double)
    enum class Level { VERBATIM, GIST, FEELING }

    /**
     * The up-to-[k] episodes that come to mind for [cue] words at [now] while she feels [moodValence], strongest first.
     * An episode comes to mind when its gist trace (plus the cue and the mood) is above threshold; it comes as the
     * details if their trace holds, as the gist if not, and as the feeling alone if only that is left.
     */
    fun recall(all: List<Episode>, cue: Set<String>, now: Long, moodValence: Double, k: Int = 3): List<Recalled> {
        val words = cue.map { it.lowercase() }.filter { it.length > 2 }.toSet()
        val out = ArrayList<Recalled>()
        for (e in all) {
            val hits = e.tags.count { it in words }
            val mood = MOOD_BOOST * (1 - abs(e.valence - moodValence) / 2) * abs(moodValence).coerceAtMost(1.0)
            val boost = CUE_BOOST * min(3, hits) + mood
            val g = activation(e, now, D_GIST) + boost
            val f = activation(e, now, D_FEEL) + boost
            val level = when {
                activation(e, now, D_VERBATIM) + boost >= TAU_VERBATIM && g >= TAU_GIST -> Level.VERBATIM
                g >= TAU_GIST -> Level.GIST
                f >= TAU_FEEL -> Level.FEELING
                else -> continue
            }
            val text = when (level) {
                Level.VERBATIM -> e.gist + e.details.joinToString("") { "; ${it.slot}: ${it.value}" + if (it.reconstructed) " (as it usually is, you are not sure)" else "" }
                Level.GIST -> e.gist + if (e.details.any { it.reconstructed }) " (the details have blurred)" else ""
                Level.FEELING -> "you do not remember what happened, only that it left you ${feelWord(feeling(e, now))}"
            }
            out += Recalled(e, level, text, max(g, f))
        }
        return out.sortedWith(compareByDescending<Recalled> { it.score }.thenBy { it.episode.id }).take(k)
    }

    fun feelWord(v: Double): String = when {
        v >= 0.5 -> "very warm"
        v >= 0.15 -> "good"
        v <= -0.5 -> "very low"
        v <= -0.15 -> "uneasy"
        else -> "with a faint feeling"
    }

    /** [all] after the episodes [ids] were brought to mind at [now] in [moodValence]: each is strengthened and its feeling is pulled toward the present. */
    fun rehearse(all: List<Episode>, ids: Set<String>, now: Long, moodValence: Double): List<Episode> =
        all.map { e ->
            if (e.id !in ids) e
            else e.copy(retrievals = (e.retrievals + now).takeLast(MAX_RETRIEVALS), valence = (e.valence + RECONSOLIDATION * (moodValence - e.valence)).coerceIn(-1.0, 1.0))
        }

    const val MAX_RETRIEVALS = 30

    // ── Keeping ────────────────────────────────────────────────────────────────────────

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = java.net.URLDecoder.decode(s, "UTF-8")

    fun encode(all: List<Episode>): String = all.joinToString("\n") { e ->
        listOf(
            "e1", enc(e.id), e.atMillis, enc(e.kind), enc(e.gist),
            e.details.joinToString(",") { "${enc(it.slot)}:${enc(it.value)}:${it.importance}:${it.reconstructed}" },
            e.tags.joinToString(",") { enc(it) }, e.valence, e.arousal, e.retrievals.joinToString(","), e.count, e.consolidated
        ).joinToString("|")
    }

    fun decode(raw: String?): List<Episode> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            try {
                val p = line.split("|")
                if (p.size < 12 || p[0] != "e1") return@mapNotNull null
                Episode(
                    id = dec(p[1]), atMillis = p[2].toLong(), kind = dec(p[3]), gist = dec(p[4]),
                    details = p[5].split(",").filter { it.isNotEmpty() }.map { d -> val q = d.split(":"); Detail(dec(q[0]), dec(q[1]), q[2].toDouble(), q[3].toBoolean()) },
                    tags = p[6].split(",").filter { it.isNotEmpty() }.map { dec(it) }.toSet(),
                    valence = p[7].toDouble(), arousal = p[8].toDouble(),
                    retrievals = p[9].split(",").filter { it.isNotEmpty() }.map { it.toLong() },
                    count = p[10].toInt(), consolidated = p[11].toBoolean()
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}
