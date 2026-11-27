package com.opendroid.ai.core.life.vision

import com.opendroid.ai.core.life.phone.Box
import com.opendroid.ai.core.life.phone.Screen
import com.opendroid.ai.core.life.phone.ScreenNode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** What changed between two looks. */
data class Change(
    val kind: Kind,
    /** The share of the screen's cells that changed, 0..1. */
    val share: Double = 0.0,
    /** For a scroll: how many rows the content moved up (negative: down), and what share of the screen's height that is. */
    val dyRows: Int = 0,
    val dyShare: Double = 0.0,
    /** Where the change was, when it was local. */
    val where: Box? = null,
    /** How many looks in a row it has gone on in the same place (a video, a loader, an animation). */
    val streak: Int = 0
) {
    enum class Kind { FIRST, STILL, ANIMATING, SCROLLED, CHANGED, CUT }
}

/** Where her eyes are: a point in the window, the radius of what is sharp around it, and why it is there. */
data class Gaze(val x: Float, val y: Float, val radius: Float, val why: String)

/** One thing she saw a moment ago, in a few words. */
data class Moment(val atMillis: Long, val said: String)

/**
 * What she sees now: the change since the last look, where her eyes rest and what is sharp there (the fovea: the
 * labels nearest the gaze), a coarse account of the edge (the periphery), and whether the node tree is too poor for
 * her to go by it ([needsPixels]), with the region worth looking at in detail then ([region]).
 */
data class Percept(
    val atMillis: Long,
    val change: Change,
    val gaze: Gaze,
    val fovea: List<ScreenNode>,
    val periphery: List<String>,
    val labelled: Int,
    val needsPixels: Boolean,
    val region: Box?,
    val width: Int,
    val height: Int
)

/**
 * Her visual state (1.0.20): fed one [Glance] and the node tree at a time, a few times a second, it keeps what a
 * person's eyes keep. Change and motion are found against the look before: a scroll is the content shifting along the
 * screen (found by matching the rows of brightness), a video or an animation is a place that keeps changing without
 * shifting, a cut is the whole screen changing. Salience is contrast, colour, motion, text and what she is after
 * ([goal] words in labels); her gaze goes to the most salient place that is not one she has just looked at (inhibition
 * of return), stays while it still holds her (fixation), and goes where she acts or is told to look ([attend]).
 * A short memory keeps what was just there.
 *
 * Pure and deterministic: the same looks in the same order always give the same percepts.
 */
class VisualState(private val goal: Set<String> = emptySet()) {

    private var prev: Glance? = null
    private var gazeCell: Pair<Int, Int>? = null
    private var ior: DoubleArray = DoubleArray(0)

    /** What moved lately, per place, leaking away: a leaky integrate (the membrane idea of a spiking neuron), so a flash that is gone still draws the eye for a look or two. */
    private var trace: DoubleArray = DoubleArray(0)
    private var pendingAttend: Triple<Float, Float, String>? = null
    private var streak = 0
    private var lastWhere: Box? = null
    private var stillRun = 0
    private val memory = ArrayDeque<Moment>()

    /** The moments she can still recall, oldest first. */
    val moments: List<Moment> get() = memory.toList()

    /** Her eyes go to [x], [y] on the next look, for [why] (where she tapped, where something new opened). */
    fun attend(x: Float, y: Float, why: String) {
        pendingAttend = Triple(x, y, why)
    }

    fun take(glance: Glance, screen: Screen?): Percept {
        val before = prev
        val change = compare(before, glance)
        prev = glance
        val nodes = screen?.nodes.orEmpty().filter { it.shownLabel.isNotBlank() && !it.bounds.empty }
        if (ior.size != glance.cols * glance.rows) ior = DoubleArray(glance.cols * glance.rows)
        if (trace.size != ior.size) trace = DoubleArray(ior.size)
        for (i in ior.indices) ior[i] *= IOR_KEEP
        val salience = salience(glance, before, change, nodes, screen)
        val gaze = chooseGaze(glance, salience)
        val fovea = foveaOf(nodes, gaze)
        val labelled = nodes.size
        val unlabeled = unlabeledSalient(glance, nodes, salience)
        val needsPixels = labelled < SPARSE_LABELS || unlabeled != null || change.kind == Change.Kind.CUT && labelled < RICH_LABELS
        val region = if (!needsPixels) null else regionToLook(glance, gaze, unlabeled)
        val periphery = peripheryOf(glance, nodes, change, gaze, unlabeled)
        remember(glance.atMillis, change, fovea)
        return Percept(glance.atMillis, change, gaze, fovea, periphery, labelled, needsPixels, region, glance.widthPx, glance.heightPx)
    }

    // ── Change and motion ───────────────────────────────────────────────────────────────

    private fun compare(before: Glance?, now: Glance): Change {
        if (before == null) return Change(Change.Kind.FIRST)
        if (before.cols != now.cols || before.rows != now.rows) { streak = 0; return Change(Change.Kind.CUT, 1.0) }
        var changed = 0
        var minC = now.cols; var maxC = -1; var minR = now.rows; var maxR = -1
        for (r in 0 until now.rows) for (c in 0 until now.cols) {
            if (abs(now.lumaAt(c, r) - before.lumaAt(c, r)) >= LUMA_DELTA || abs(now.satAt(c, r) - before.satAt(c, r)) >= SAT_DELTA) {
                changed++
                minC = min(minC, c); maxC = max(maxC, c); minR = min(minR, r); maxR = max(maxR, r)
            }
        }
        val share = changed.toDouble() / (now.cols * now.rows)
        if (share < STILL_SHARE) {
            streak = 0
            lastWhere = null
            return Change(Change.Kind.STILL, share)
        }
        val where = Box(now.boxOf(minC, minR).left, now.boxOf(minC, minR).top, now.boxOf(maxC, maxR).right, now.boxOf(maxC, maxR).bottom)
        val dy = shift(before, now)
        if (dy != 0) {
            streak = 0
            lastWhere = null
            return Change(Change.Kind.SCROLLED, share, dy, dy.toDouble() / now.rows, where)
        }
        if (share >= CUT_SHARE) { streak = 0; lastWhere = null; return Change(Change.Kind.CUT, share, where = where) }
        val same = lastWhere?.let { overlap(it, where) > 0.5 } == true
        streak = if (same) streak + 1 else 1
        lastWhere = where
        return Change(if (streak >= ANIMATING_STREAK) Change.Kind.ANIMATING else Change.Kind.CHANGED, share, where = where, streak = streak)
    }

    /** How many rows the content moved up between [a] and [b] (negative: down), or 0 when it did not shift as a whole. */
    private fun shift(a: Glance, b: Glance): Int {
        val rows = a.rows
        val pa = DoubleArray(rows) { r -> (0 until a.cols).sumOf { c -> a.lumaAt(c, r) }.toDouble() / a.cols }
        val pb = DoubleArray(rows) { r -> (0 until b.cols).sumOf { c -> b.lumaAt(c, r) }.toDouble() / b.cols }
        fun err(s: Int): Double {
            var sum = 0.0
            var n = 0
            for (r in 0 until rows) {
                val q = r + s
                if (q < 0 || q >= rows) continue
                sum += abs(pb[r] - pa[q]); n++
            }
            return if (n < rows * MIN_OVERLAP) Double.MAX_VALUE else sum / n
        }
        val still = err(0)
        if (still < SCROLL_MIN_ERROR) return 0
        var best = 0
        var bestErr = still
        for (s in 1..rows / 2) for (sign in intArrayOf(1, -1)) {
            val e = err(s * sign)
            if (e < bestErr) { bestErr = e; best = s * sign }
        }
        return if (best != 0 && bestErr < still * SCROLL_FIT) best else 0
    }

    private fun overlap(a: Box, b: Box): Double {
        val w = min(a.right, b.right) - max(a.left, b.left)
        val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (w <= 0 || h <= 0) return 0.0
        return w.toDouble() * h / min(a.area, b.area).coerceAtLeast(1)
    }

    // ── Salience and the gaze ───────────────────────────────────────────────────────────

    private fun salience(g: Glance, before: Glance?, change: Change, nodes: List<ScreenNode>, screen: Screen?): DoubleArray {
        val out = DoubleArray(g.cols * g.rows)
        for (r in 0 until g.rows) for (c in 0 until g.cols) {
            val l = g.lumaAt(c, r)
            var around = 0
            var n = 0
            for ((dc, dr) in NEIGHBOURS) {
                val cc = c + dc; val rr = r + dr
                if (cc in 0 until g.cols && rr in 0 until g.rows) { around += g.lumaAt(cc, rr); n++ }
            }
            val contrast = if (n == 0) 0.0 else min(1.0, abs(l - around.toDouble() / n) / 64.0)
            val color = g.satAt(c, r) / 255.0
            val moved = if (before != null && change.kind != Change.Kind.SCROLLED &&
                (abs(l - before.lumaAt(c, r)) >= LUMA_DELTA || abs(g.satAt(c, r) - before.satAt(c, r)) >= SAT_DELTA)
            ) 1.0 else 0.0
            val i = r * g.cols + c
            trace[i] = Leak.step(trace[i], moved, TRACE_TAU)
            out[i] = W_CONTRAST * contrast + W_COLOR * color + W_MOTION * max(moved, trace[i])
        }
        val area = screen?.let { it.width.toLong() * it.height } ?: (g.widthPx.toLong() * g.heightPx)
        for (n in nodes) {
            if (n.bounds.area > area * TEXT_MAX_SHARE) continue
            val goalHit = goal.isNotEmpty() && goal.any { it in n.shownLabel.lowercase() }
            val (c0, r0) = g.cellOf(n.bounds.left.toFloat(), n.bounds.top.toFloat())
            val (c1, r1) = g.cellOf(n.bounds.right.toFloat() - 1, n.bounds.bottom.toFloat() - 1)
            for (r in r0..r1) for (c in c0..c1) out[r * g.cols + c] += W_TEXT + if (goalHit) W_GOAL else 0.0
        }
        return out
    }

    private fun chooseGaze(g: Glance, s: DoubleArray): Gaze {
        val radius = (g.widthPx * FOVEA_SHARE).toFloat()
        pendingAttend?.let { (x, y, why) ->
            pendingAttend = null
            val cell = g.cellOf(x, y)
            gazeCell = cell
            inhibit(g, cell)
            return Gaze(x.coerceIn(0f, g.widthPx.toFloat()), y.coerceIn(0f, g.heightPx.toFloat()), radius, why)
        }
        var best = -1.0
        var bestAt = 0
        for (i in s.indices) {
            val v = s[i] - ior[i]
            if (v > best) { best = v; bestAt = i }
        }
        val current = gazeCell
        // A fixation: she stays where she is while it still holds her nearly as much as the best place.
        val stay = current != null && s[current.second * g.cols + current.first] - ior[current.second * g.cols + current.first] >= best * STAY
        val cell = if (stay) current!! else (bestAt % g.cols) to (bestAt / g.cols)
        val moved = !stay
        gazeCell = cell
        if (moved) inhibit(g, cell)
        val box = g.boxOf(cell.first, cell.second)
        return Gaze(box.centerX, box.centerY, radius, if (stay) "still on what holds you" else "drawn to the most striking place")
    }

    /** A place just looked at is less attractive for a while (inhibition of return). */
    private fun inhibit(g: Glance, cell: Pair<Int, Int>) {
        val rc = max(2, (FOVEA_SHARE * g.cols).toInt())
        for (r in max(0, cell.second - rc)..min(g.rows - 1, cell.second + rc)) for (c in max(0, cell.first - rc)..min(g.cols - 1, cell.first + rc)) {
            if (hypot((c - cell.first).toDouble(), (r - cell.second).toDouble()) <= rc) ior[r * g.cols + c] += IOR_ADD
        }
    }

    private fun foveaOf(nodes: List<ScreenNode>, gaze: Gaze): List<ScreenNode> =
        nodes.map { it to hypot((it.bounds.centerX - gaze.x).toDouble(), (it.bounds.centerY - gaze.y).toDouble()) }
            .filter { (n, d) -> d <= gaze.radius * 1.3 || n.bounds.contains(gaze.x.toDouble(), gaze.y.toDouble()) }
            .sortedBy { it.second }
            .map { it.first }
            .take(MAX_FOVEA)

    // ── What is on the screen that the node tree does not say ───────────────────────────

    /** The bounding box of a large run of salient cells where no labelled node is: a picture, a video, a canvas, a game. */
    private fun unlabeledSalient(g: Glance, nodes: List<ScreenNode>, s: DoubleArray): Box? {
        val covered = BooleanArray(g.cols * g.rows)
        for (n in nodes) {
            val (c0, r0) = g.cellOf(n.bounds.left.toFloat(), n.bounds.top.toFloat())
            val (c1, r1) = g.cellOf(n.bounds.right.toFloat() - 1, n.bounds.bottom.toFloat() - 1)
            for (r in r0..r1) for (c in c0..c1) covered[r * g.cols + c] = true
        }
        var minC = g.cols; var maxC = -1; var minR = g.rows; var maxR = -1
        var count = 0
        for (r in 0 until g.rows) for (c in 0 until g.cols) {
            val i = r * g.cols + c
            if (!covered[i] && s[i] >= UNLABELED_SALIENCE) {
                count++
                minC = min(minC, c); maxC = max(maxC, c); minR = min(minR, r); maxR = max(maxR, r)
            }
        }
        if (count < g.cols * g.rows * UNLABELED_SHARE) return null
        return Box(g.boxOf(minC, minR).left, g.boxOf(minC, minR).top, g.boxOf(maxC, maxR).right, g.boxOf(maxC, maxR).bottom)
    }

    private fun regionToLook(g: Glance, gaze: Gaze, unlabeled: Box?): Box {
        val r = gaze.radius.toInt()
        var box = Box((gaze.x - r).toInt(), (gaze.y - r).toInt(), (gaze.x + r).toInt(), (gaze.y + r).toInt())
        if (unlabeled != null) box = Box(min(box.left, unlabeled.left), min(box.top, unlabeled.top), max(box.right, unlabeled.right), max(box.bottom, unlabeled.bottom))
        return Box(box.left.coerceAtLeast(0), box.top.coerceAtLeast(0), box.right.coerceAtMost(g.widthPx), box.bottom.coerceAtMost(g.heightPx))
    }

    // ── The edge: a coarse account of the rest ──────────────────────────────────────────

    private fun peripheryOf(g: Glance, nodes: List<ScreenNode>, change: Change, gaze: Gaze, unlabeled: Box?): List<String> {
        val lines = ArrayList<String>()
        val zones = HashMap<String, Int>()
        for (n in nodes) {
            if (hypot((n.bounds.centerX - gaze.x).toDouble(), (n.bounds.centerY - gaze.y).toDouble()) <= gaze.radius * 1.3) continue
            val z = zoneOf(n.bounds.centerX, n.bounds.centerY, g.widthPx, g.heightPx)
            zones[z] = (zones[z] ?: 0) + 1
        }
        if (zones.isNotEmpty()) {
            lines += "at the edge: " + zones.entries.sortedBy { ZONES.indexOf(it.key) }.joinToString(", ") { "${it.value} label${if (it.value > 1) "s" else ""} ${it.key}" }
        }
        unlabeled?.let { lines += "something with no words on it (a picture, a video or a drawn screen) fills ${share(it, g)}% of the screen, ${zoneOf(it.centerX, it.centerY, g.widthPx, g.heightPx)}" }
        change.where?.takeIf { change.kind == Change.Kind.ANIMATING || change.kind == Change.Kind.CHANGED }?.let {
            lines += (if (change.kind == Change.Kind.ANIMATING) "something keeps moving " else "something just changed ") + zoneOf(it.centerX, it.centerY, g.widthPx, g.heightPx)
        }
        return lines
    }

    private fun share(b: Box, g: Glance): Int = (100.0 * b.area / (g.widthPx.toLong() * g.heightPx)).toInt()

    // ── What was just there ─────────────────────────────────────────────────────────────

    private fun remember(at: Long, change: Change, fovea: List<ScreenNode>) {
        val label = fovea.firstOrNull()?.shownLabel?.lineSequence()?.firstOrNull()?.take(32)
        val said = when (change.kind) {
            Change.Kind.FIRST -> "you looked at the screen" + (label?.let { ", at \"$it\"" } ?: "")
            Change.Kind.STILL -> { stillRun++; if (stillRun % STILL_MEMORY != 0) return; "nothing moved" + (label?.let { ", you were on \"$it\"" } ?: "") }
            Change.Kind.SCROLLED -> "the screen scrolled ${if (change.dyRows > 0) "up" else "down"} about ${abs((change.dyShare * 100).toInt())}%"
            Change.Kind.CUT -> "the whole screen changed" + (label?.let { ", now at \"$it\"" } ?: "")
            Change.Kind.ANIMATING -> "something kept moving"
            Change.Kind.CHANGED -> "part of the screen changed"
        }
        if (change.kind != Change.Kind.STILL) stillRun = 0
        memory.addLast(Moment(at, said))
        while (memory.size > MEMORY) memory.removeFirst()
    }

    companion object {
        const val LUMA_DELTA = 16
        const val SAT_DELTA = 40
        const val STILL_SHARE = 0.008
        const val CUT_SHARE = 0.6
        const val ANIMATING_STREAK = 3
        const val MIN_OVERLAP = 0.4
        const val SCROLL_MIN_ERROR = 3.0
        const val SCROLL_FIT = 0.45
        const val W_CONTRAST = 0.35
        const val W_COLOR = 0.15
        const val W_MOTION = 0.6
        const val W_TEXT = 0.4
        const val W_GOAL = 1.5
        const val TEXT_MAX_SHARE = 0.12
        const val FOVEA_SHARE = 0.2
        const val IOR_KEEP = 0.8
        const val IOR_ADD = 0.9
        const val STAY = 0.8

        /** How slowly the memory of motion leaks: each look it moves 1/TRACE_TAU of the way to what is there now. */
        const val TRACE_TAU = 2.0
        const val MAX_FOVEA = 8
        const val SPARSE_LABELS = 3
        const val RICH_LABELS = 12
        const val UNLABELED_SALIENCE = 0.3
        const val UNLABELED_SHARE = 0.12
        const val MEMORY = 8
        const val STILL_MEMORY = 5

        private val NEIGHBOURS = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
        private val ZONES = listOf("top left", "top", "top right", "left", "middle", "right", "bottom left", "bottom", "bottom right")

        /** The ninth of the screen a point is in, in words. */
        fun zoneOf(x: Float, y: Float, width: Int, height: Int): String {
            val col = (x / width * 3).toInt().coerceIn(0, 2)
            val row = (y / height * 3).toInt().coerceIn(0, 2)
            return ZONES[row * 3 + col]
        }
    }
}

/**
 * The leaky integrate of a spiking neuron's membrane, the one idea of the neuron models in the BrainCog project (Apache-2.0),
 * written afresh here: `mem + (input - mem) / tau`. A value that is fed again and again climbs toward it, one that stops
 * being fed leaks away, and one that crosses [threshold] fires and starts again from nothing.
 */
object Leak {
    fun step(mem: Double, input: Double, tau: Double): Double = mem + (input - mem) / tau

    /** The membrane after [mem] has crossed [threshold]: back to rest. */
    fun after(mem: Double, threshold: Double): Double = if (mem >= threshold) 0.0 else mem
}
