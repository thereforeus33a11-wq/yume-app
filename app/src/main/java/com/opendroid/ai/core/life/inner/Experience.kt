package com.opendroid.ai.core.life.inner

import kotlin.math.max
import kotlin.math.pow

/**
 * What she has learned on the phone, kept per app on the phone (1.0.21), so she gets better at it over days: where things
 * were when a tap on them worked, which ways to a goal worked and which did not, and what keeps failing. It is plain
 * experience-based learning (a count of wins and tries per thing, as in Q-learning's value of an action, with recent
 * results weighing more), not a model of any kind: she consults it before and updates it after each step.
 *
 * The labels are other people's words (what the apps showed), kept only here, on the phone, and never sent.
 */
object Experience {

    /** Where a thing was, as a share of the screen, and how it went. */
    data class Spot(val x: Double, val y: Double, val hits: Int, val misses: Int, val atMillis: Long)

    /** A way to a goal: the verbs in order, and how often it got there. */
    data class Way(val steps: String, val wins: Int, val tries: Int, val atMillis: Long)

    data class App(
        val spots: Map<String, Spot> = emptyMap(),
        val ways: Map<String, List<Way>> = emptyMap(),
        /** What failed, by a short key ("tap:for you", "keyboard"), with how many times. */
        val failures: Map<String, Int> = emptyMap(),
        /** Typing on this keyboard's real keys: tries and failures. */
        val keyboardTries: Int = 0,
        val keyboardFails: Int = 0
    )

    const val MAX_SPOTS = 60
    const val MAX_WAYS_PER_GOAL = 4
    const val MAX_GOALS = 30
    /** After this many failed real-key typings in a row (of at least three tries) the keyboard is not tried for real again by her. */
    const val KEYBOARD_GIVE_UP_RATE = 0.6

    private fun label(s: String) = s.lowercase().trim().take(60)
    fun goalKey(words: String): String = Regex("[\\p{L}]{4,}").findAll(words.lowercase()).map { it.value }.toSortedSet().take(5).joinToString(" ")

    /** A tap on [name] at [x], [y] (shares of the screen, 0..1) that [worked], or did not. */
    fun tapped(a: App, name: String, x: Double, y: Double, worked: Boolean, now: Long): App {
        val k = label(name)
        if (k.isBlank()) return a
        val old = a.spots[k]
        val spot = if (worked) {
            // Recent results weigh more: the place follows where it has been lately.
            if (old == null) Spot(x, y, 1, 0, now) else Spot(old.x + 0.5 * (x - old.x), old.y + 0.5 * (y - old.y), old.hits + 1, old.misses, now)
        } else {
            old?.copy(misses = old.misses + 1, atMillis = now) ?: return a.copy(failures = a.failures.bump("tap:$k"))
        }
        val spots = (a.spots + (k to spot)).entries.sortedByDescending { it.value.atMillis }.take(MAX_SPOTS).associate { it.key to it.value }
        return a.copy(spots = spots, failures = if (worked) a.failures else a.failures.bump("tap:$k"))
    }

    /** A place held in mind fades with days as a trace does (a power law, d = 0.5) and is kept by the taps that worked there. */
    const val SPOT_KEPT = 0.35

    /** How well [s] is still remembered at [now]: the taps that worked there minus those that did not, faded by age. */
    fun spotStrength(s: Spot, now: Long): Double {
        val days = ((now - s.atMillis).coerceAtLeast(0)) / 86_400_000.0
        return (s.hits - s.misses) * (1.0 + days).pow(-0.5)
    }

    /**
     * Where [name] was the last times a tap on it worked, if it was reliable enough to try there (more hits than misses)
     * and, when [now] is given, not forgotten ([spotStrength] at least [SPOT_KEPT]).
     */
    fun whereWas(a: App, name: String, now: Long? = null): Pair<Double, Double>? =
        a.spots[label(name)]?.takeIf { it.hits > it.misses && (now == null || spotStrength(it, now) >= SPOT_KEPT) }?.let { it.x to it.y }

    /** In sleep the places she no longer remembers are let go ([spotStrength] below [SPOT_KEPT]). */
    fun consolidate(all: Map<String, App>, now: Long): Map<String, App> =
        all.mapValues { (_, a) -> a.copy(spots = a.spots.filterValues { spotStrength(it, now) >= SPOT_KEPT }) }

    /** The way [steps] for [goal] ended in [won] at [now]. */
    fun walked(a: App, goal: String, steps: String, won: Boolean, now: Long): App {
        val g = goalKey(goal)
        if (g.isBlank() || steps.isBlank()) return a
        val list = a.ways[g].orEmpty()
        val old = list.firstOrNull { it.steps == steps }
        val next = (list.filter { it.steps != steps } + Way(steps, (old?.wins ?: 0) + if (won) 1 else 0, (old?.tries ?: 0) + 1, now))
            .sortedWith(compareByDescending<Way> { it.wins.toDouble() / max(1, it.tries) }.thenByDescending { it.atMillis }).take(MAX_WAYS_PER_GOAL)
        val ways = (a.ways + (g to next)).entries.sortedByDescending { e -> e.value.maxOf { it.atMillis } }.take(MAX_GOALS).associate { it.key to it.value }
        return a.copy(ways = ways)
    }

    fun failed(a: App, what: String): App = a.copy(failures = a.failures.bump(label(what)))

    /** Typing on this app's keyboard by its real keys [worked] or did not. */
    fun typedOnKeys(a: App, worked: Boolean): App = a.copy(keyboardTries = a.keyboardTries + 1, keyboardFails = a.keyboardFails + if (worked) 0 else 1)

    /** Whether to try the real keys: yes until they have failed more often than not over at least three tries. */
    fun tryRealKeys(a: App): Boolean = a.keyboardTries < 3 || a.keyboardFails.toDouble() / a.keyboardTries < KEYBOARD_GIVE_UP_RATE

    /** The best known way to [goal], if one has won at least once and more than it lost. */
    fun bestWay(a: App, goal: String): Way? = a.ways[goalKey(goal)]?.firstOrNull { it.wins > 0 && it.wins * 2 > it.tries }

    /** What she is told of her own experience in this app for [goal], first person; empty when there is none worth saying. */
    fun lines(appName: String, a: App, goal: String): String {
        val parts = ArrayList<String>()
        bestWay(a, goal)?.let { parts += "last times you got to something like this here it went: ${it.steps} (${it.wins} of ${it.tries})" }
        a.ways[goalKey(goal)]?.firstOrNull { it.tries >= 2 && it.wins == 0 }?.let { parts += "this did not get you there before: ${it.steps} (${it.tries} tries)" }
        a.failures.entries.filter { it.value >= 2 && it.key.startsWith("tap:") }.sortedByDescending { it.value }.take(2).forEach { parts += "tapping \"${it.key.removePrefix("tap:")}\" has missed ${it.value} times here" }
        if (a.keyboardTries >= 3 && !tryRealKeys(a)) parts += "this keyboard's keys have not worked for you by touch"
        if (parts.isEmpty()) return ""
        return "from your own experience in $appName: " + parts.joinToString("; ") + "."
    }

    private fun Map<String, Int>.bump(k: String): Map<String, Int> = this + (k to ((this[k] ?: 0) + 1))

    // ── Keeping ────────────────────────────────────────────────────────────────────────

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = java.net.URLDecoder.decode(s, "UTF-8")

    fun encode(all: Map<String, App>): String = all.entries.joinToString("\n") { (pkg, a) ->
        listOf(
            "x1", enc(pkg), a.keyboardTries, a.keyboardFails,
            a.spots.entries.joinToString(",") { "${enc(it.key)}:${it.value.x}:${it.value.y}:${it.value.hits}:${it.value.misses}:${it.value.atMillis}" },
            a.ways.entries.joinToString(",") { (g, ws) -> enc(g) + "~" + ws.joinToString("^") { "${enc(it.steps)}:${it.wins}:${it.tries}:${it.atMillis}" } },
            a.failures.entries.joinToString(",") { "${enc(it.key)}:${it.value}" }
        ).joinToString("|")
    }

    fun decode(raw: String?): Map<String, App> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = HashMap<String, App>()
        for (line in raw.lines()) {
            try {
                val p = line.split("|")
                if (p.size < 7 || p[0] != "x1") continue
                out[dec(p[1])] = App(
                    spots = p[4].split(",").filter { it.isNotEmpty() }.associate { s -> val q = s.split(":"); dec(q[0]) to Spot(q[1].toDouble(), q[2].toDouble(), q[3].toInt(), q[4].toInt(), q[5].toLong()) },
                    ways = p[5].split(",").filter { it.isNotEmpty() }.associate { w ->
                        val (g, rest) = w.split("~", limit = 2)
                        dec(g) to rest.split("^").filter { it.isNotEmpty() }.map { x -> val q = x.split(":"); Way(dec(q[0]), q[1].toInt(), q[2].toInt(), q[3].toLong()) }
                    },
                    failures = p[6].split(",").filter { it.isNotEmpty() }.associate { f -> val q = f.split(":"); dec(q[0]) to q[1].toInt() },
                    keyboardTries = p[2].toInt(), keyboardFails = p[3].toInt()
                )
            } catch (e: Exception) {
                // A line that cannot be read is left out.
            }
        }
        return out
    }
}
