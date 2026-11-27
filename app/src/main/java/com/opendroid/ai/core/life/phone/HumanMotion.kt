package com.opendroid.ai.core.life.phone

import java.util.Random
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * How her finger moves on his screen (1.0.19, rebuilt): each verb of hers turned into touches and waits by a model of a
 * thumb ([MotorModel]), not by a table of dice. Her body ([MotorModel.Body]: sleep pressure, practice in the app,
 * hurry, how keyed up or low she is) and the real size of the screen set how long a reach takes (Fitts's law), how
 * far from the target it lands (noise that grows with the speed of the reach), how the thumb's arc runs, where the
 * hand has to shift, and how many corrections she affords. A miss is where the noise falls outside the target, and
 * [PhoneSpace] sees it on the screen and corrects, as a person does.
 *
 * Nothing here varies for show. The only random thing is the motor noise of [MotorModel.Noise], drawn from the
 * [random] a test seeds, or none at all: with [MotorModel.Noise.NONE] the same body on the same screen always makes
 * the same movement.
 *
 * This is how she moves, not a disguise: she has no account of her own to protect from anyone, she only looks, and
 * every act is in her log and the phone's record.
 *
 * Pure apart from [random]; nothing here touches Android. The accessibility service plays a [Touch] as a chain of
 * continued strokes, one per [Part].
 */
class HumanMotion(random: Random? = null, private val noise: MotorModel.Noise = random?.let { MotorModel.Noise.of(it) } ?: MotorModel.Noise.NONE) {

    data class Point(val x: Float, val y: Float)

    /** One stretch of a finger's movement: its points, a smooth curve, run through in [durationMillis]. */
    data class Part(val points: List<Point>, val durationMillis: Long) {
        val length: Double get() = points.zipWithNext { a, b -> dist(a, b) }.sum()
    }

    /** One touch: down at the first point, through every part in turn, up at the end. A tap is one part. */
    data class Touch(val parts: List<Part>) {
        val start: Point get() = parts.first().points.first()
        val end: Point get() = parts.last().points.last()
        val durationMillis: Long get() = parts.sumOf { it.durationMillis }
        val points: List<Point> get() = parts.flatMap { it.points }
        val length: Double get() = parts.sumOf { it.length }
    }

    sealed class Move {
        data class Wait(val millis: Long) : Move()
        data class Press(val touch: Touch) : Move()
    }

    /** What her hand did that was not what she meant, from the model: the consequences, for the tests and the log's counts. */
    enum class Quirk {
        /** The stroke went further than meant. */
        OVERSHOT,

        /** The stroke fell short of what was meant (or of the page turn). */
        SHORT,

        /** The first reach landed off the target and a correction followed. */
        CORRECTED,

        /** The hand had to shift to reach. */
        REGRIPPED
    }

    /** What one verb comes to: waits and touches in order, and what her hand did on the way. */
    data class Plan(
        val moves: List<Move>,
        val quirks: Set<Quirk> = emptySet(),
        /** The strokes of a scroll, as made. */
        val strokes: List<MotorModel.Stroke> = emptyList(),
        /** The aim of a tap, as made. */
        val aim: MotorModel.Aim? = null
    ) {
        val touches: List<Touch> get() = moves.filterIsInstance<Move.Press>().map { it.touch }
        val waitMillis: Long get() = moves.filterIsInstance<Move.Wait>().sumOf { it.millis }
        val totalMillis: Long get() = waitMillis + touches.sumOf { it.durationMillis }
    }

    /** The screen a plan is for, in pixels; [density] its pixels to a dp, or 0 for a phone's about [Screen.PHONE_DP_WIDE] dp wide. */
    data class Area(val width: Int, val height: Int, val density: Float = 0f) {
        val pxPerDp: Double get() = if (density > 0f) density.toDouble() else (width / Screen.PHONE_DP_WIDE).coerceAtLeast(1.0)
    }

    // ── Scrolls ─────────────────────────────────────────────────────────────────────────

    /**
     * One scroll of a thumb, [down] on to what comes next (the thumb moves up) or back up, in an app of [shape], with
     * [body]; [bit] a short one. She means a stroke of [FEED_SHARE] of the screen's height in a feed, [PAGER_SHARE]
     * on a pager (which turns the page only past [TURN_SHARE]), [BIT_SHARE] for a bit. What the thumb reaches
     * and the noise of its speed make of that is in [Plan.strokes]: [Quirk.SHORT] where the stroke came short.
     */
    fun scroll(area: Area, down: Boolean, shape: HisApps.Shape, body: MotorModel.Body, bit: Boolean = false): Plan {
        val heightMm = area.height / MotorModel.pxPerMm(area)
        val pager = shape == HisApps.Shape.PAGER
        val share = when {
            bit -> BIT_SHARE
            pager -> PAGER_SHARE
            else -> FEED_SHARE
        }
        val stroke = MotorModel.swipe(area, up = down, intendedMm = share * heightMm, body = body, noise = noise)
        val quirks = HashSet<Quirk>()
        val turned = stroke.actualMm >= TURN_SHARE * heightMm
        if (stroke.actualMm < 0.7 * stroke.intendedMm || (pager && !turned)) quirks += Quirk.SHORT
        if (stroke.actualMm > 1.3 * stroke.intendedMm) quirks += Quirk.OVERSHOT
        val moves = listOf(Move.Wait(lead(body, 2).waitMillis), Move.Press(stroke.touch))
        return Plan(moves, quirks, strokes = listOf(stroke))
    }

    // ── Taps ────────────────────────────────────────────────────────────────────────────

    /** A tap on [target]: the choice among [choices] things, then the press ([press]). Null where no spot of it is free. */
    fun tap(area: Area, target: Box, body: MotorModel.Body, keepOff: List<Box> = emptyList(), from: Point = MotorModel.rest(area), choices: Int = 4, blocked: (Double, Double) -> Boolean = { _, _ -> false }): Plan? {
        val lead = lead(body, choices)
        val pressed = press(area, target, body, keepOff, from, blocked) ?: return null
        return Plan(lead.moves + Move.Press(pressed.touch), pressed.quirks, aim = pressed.aim)
    }

    /** What comes before a tap's press: she picks among [choices] things (Hick's law). A wait only. */
    fun lead(body: MotorModel.Body, choices: Int): Plan =
        Plan(listOf(Move.Wait(max(1L, (MotorModel.reactionSeconds(choices, body) * 1_000).roundToLong()))))

    /** A press and how the finger came to it. */
    data class Pressed(val touch: Touch, val aim: MotorModel.Aim, val quirks: Set<Quirk>)

    /**
     * The press of a tap on [target], the finger coming from [from]: [MotorModel.aim], with the other controls inside or
     * over the target ([keepOff]) and the margin round them as places a touch is not accepted, so a landing on one
     * is a spot she corrects from. When her corrections run out on one, she aims again, slower; and when that
     * fails, she puts the finger on the free spot of the target nearest its centre, deliberately (nothing is
     * pressed on another control, ever). The press is held [MotorModel.contactMillis]. Null when no spot of the target is free.
     */
    fun press(area: Area, target: Box, body: MotorModel.Body, keepOff: List<Box> = emptyList(), from: Point = MotorModel.rest(area), blocked: (Double, Double) -> Boolean = { _, _ -> false }): Pressed? {
        val margin = KEEP_OFF_DP * area.pxPerDp
        val near = keepOff.filter { it.overlaps(target) }
        fun free(x: Double, y: Double): Boolean = !blocked(x, y) && near.none { box ->
            x >= box.left - margin && x <= box.right + margin && y >= box.top - margin && y <= box.bottom + margin
        }
        var at = body
        var aim: MotorModel.Aim? = null
        for (attempt in 0 until AIM_TRIES) {
            val tried = MotorModel.aim(area, target, from, at, noise) { x, y -> free(x, y) }
            if (tried.accepted) {
                aim = tried
                break
            }
            // She takes it slower: the hurry goes.
            at = at.hurried(-0.4)
        }
        if (aim == null) {
            val spot = deliberate(target, margin, ::free) ?: return null
            aim = MotorModel.aim(area, Box(spot.first.toInt(), spot.second.toInt(), spot.first.toInt() + 1, spot.second.toInt() + 1), from, at.hurried(-1.0), MotorModel.Noise.NONE)
                .copy(inside = true, accepted = true)
        }
        val x = aim.x.toFloat()
        val y = aim.y.toFloat()
        val held = MotorModel.contactMillis(body)
        // The finger arrives moving: the last stretch of the touch carries it a hair on, from where it came.
        val lean = if (from.x < x) 0.4f else -0.4f
        val touch = Touch(listOf(Part(listOf(Point(x, y), Point((x + lean).coerceIn(1f, area.width - 1f), y)), held)))
        val quirks = buildSet {
            if (aim.submovements > 1) add(Quirk.CORRECTED)
            if (aim.regrip) add(Quirk.REGRIPPED)
        }
        return Pressed(touch, aim, quirks)
    }

    /** The free spot of [target] nearest its centre, on a grid; null where every spot is under something. */
    private fun deliberate(target: Box, margin: Double, free: (Double, Double) -> Boolean): Pair<Double, Double>? {
        val w = target.width.toDouble()
        val h = target.height.toDouble()
        val left = if (w < 6) target.centerX.toDouble() else target.left + TAP_INSET * w
        val right = if (w < 6) target.centerX.toDouble() else target.right - TAP_INSET * w
        val top = if (h < 6) target.centerY.toDouble() else target.top + TAP_INSET * h
        val bottom = if (h < 6) target.centerY.toDouble() else target.bottom - TAP_INSET * h
        val steps = FREE_GRID
        return (0..steps).flatMap { i -> (0..steps).map { j -> left + (right - left) * i / steps to top + (bottom - top) * j / steps } }
            .filter { (x, y) -> free(x, y) }
            .minByOrNull { (x, y) -> (x - target.centerX) * (x - target.centerX) + (y - target.centerY) * (y - target.centerY) }
    }

    // ── Pauses ──────────────────────────────────────────────────────────────────────────

    /** How long the screen is let settle after a move before she looks again: the app animates, which is the app's, not her body's. */
    fun settle(@Suppress("UNUSED_PARAMETER") body: MotorModel.Body): Long = SETTLE_MILLIS

    /** The beat before a step back: the choice between going back and staying (two things), by [MotorModel.reactionSeconds]. */
    fun beat(body: MotorModel.Body): Long = max(1L, (MotorModel.reactionSeconds(2, body) * 1_000).roundToLong())

    /**
     * How long it takes her to read [chars] characters of what is on the screen, [japanese] the share of them in
     * Japanese (read at about 9 a second, English skimmed at about 24): at least [READ_MILLIS] first, at most its
     * last. Fatigue and a low mood slow her reading and hurry quickens it.
     */
    fun reading(chars: Int, japanese: Double, body: MotorModel.Body): Long {
        val share = japanese.coerceIn(0.0, 1.0)
        val perSecond = 24.0 * (1 - share) + 9.0 * share
        val pace = (1.0 + 0.35 * body.fatigue + 0.15 * body.lowMood) * (1.0 - 0.2 * body.hurry)
        val millis = (500.0 + chars.coerceAtLeast(0) / perSecond * 1_000) * pace
        return max(1L, millis.coerceIn(READ_MILLIS.first.toDouble(), READ_MILLIS.last.toDouble()).roundToLong())
    }

    /** [text] typed on the keyboard in [kb]: [MotorModel.typing] on this screen with her noise. */
    fun typing(text: String, kb: Box, area: Area, body: MotorModel.Body): MotorModel.Typing = MotorModel.typing(text, kb, area, body, noise)

    /** How long she stays on what holds her when she said [seconds]: that long, a person keeps time, a little longer when tired. */
    fun watch(seconds: Int, body: MotorModel.Body): Long {
        val millis = seconds.coerceIn(PhoneVerb.WATCH_MIN_SECONDS, PhoneVerb.WATCH_MAX_SECONDS) * 1_000.0 * (1.0 + 0.05 * body.fatigue)
        return max(1L, millis.coerceIn(WATCH_MILLIS.first.toDouble(), WATCH_MILLIS.last.toDouble()).roundToLong())
    }

    companion object {
        /** The bottom corners of the screen, as shares: a touch that starts there can be taken for the phone's assistant gesture. */
        const val CORNER_X = 0.16
        const val CORNER_Y = 0.07
        /** The top edge, where a downward touch pulls the shade. */
        const val TOP_EDGE_Y = 0.02

        /** Whether [touch] starts where the phone's own gestures begin (a bottom corner swipe is the assistant; the top edge, the shade). */
        fun startsOnGestureEdge(touch: Touch, width: Int, height: Int): Boolean {
            if (width <= 0 || height <= 0) return false
            val p = touch.start
            val inCorner = p.y > height * (1 - CORNER_Y) && (p.x < width * CORNER_X || p.x > width * (1 - CORNER_X))
            return inCorner || p.y < height * TOP_EDGE_Y
        }

        /**
         * [touch] moved off the phone's gesture edges (1.0.21): a touch that would start in a bottom corner or on the top edge is
         * shifted in, whole, so that her swipes and taps never begin where the phone starts the assistant or the shade.
         */
        fun clearOfGestureEdges(touch: Touch, width: Int, height: Int): Touch {
            if (!startsOnGestureEdge(touch, width, height)) return touch
            val p = touch.start
            val w = width.toFloat()
            val h = height.toFloat()
            var dx = 0f
            var dy: Float
            if (p.y > h * (1 - CORNER_Y.toFloat())) {
                dy = (h * (1 - CORNER_Y.toFloat()) - 1f) - p.y
                if (p.x < w * CORNER_X.toFloat()) dx = w * CORNER_X.toFloat() + 1f - p.x else if (p.x > w * (1 - CORNER_X.toFloat())) dx = w * (1 - CORNER_X.toFloat()) - 1f - p.x
            } else {
                dy = h * TOP_EDGE_Y.toFloat() + 1f - p.y
            }
            return Touch(touch.parts.map { part -> part.copy(points = part.points.map { Point((it.x + dx).coerceIn(0f, width - 1f), (it.y + dy).coerceIn(0f, height - 1f)) }) })
        }

        /** What a scroll means: the share of the screen's height in a feed, on a pager, and a bit; and the share a pager turns at. */
        const val FEED_SHARE = 0.38
        const val PAGER_SHARE = 0.45
        const val BIT_SHARE = 0.15
        const val TURN_SHARE = 0.20

        /** A press keeps this far off every other control inside its target, in dp. */
        const val KEEP_OFF_DP = 2.0

        /** A deliberate press lands inside this much of its target's edge at the least. */
        const val TAP_INSET = 0.15

        /** How often she aims again, slower, where her corrections ran out on another control; the grid a free spot is then looked for on. */
        private const val AIM_TRIES = 3
        private const val FREE_GRID = 16

        const val SETTLE_MILLIS = 700L

        val READ_MILLIS = 400L..12_000L
        val WATCH_MILLIS = 2_500L..66_000L

        /** The minimum-jerk profile: how far along a smooth reach is at [t] of its time, 0 to 1. */
        fun minimumJerk(t: Double): Double {
            val x = t.coerceIn(0.0, 1.0)
            return x * x * x * (10 - 15 * x + 6 * x * x)
        }

        internal fun dist(a: Point, b: Point): Double {
            val dx = (a.x - b.x).toDouble()
            val dy = (a.y - b.y).toDouble()
            return sqrt(dx * dx + dy * dy)
        }
    }
}
