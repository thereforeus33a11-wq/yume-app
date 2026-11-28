package com.opendroid.ai.core.life.phone

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How a thumb moves on a phone, as a model of a hand, not a table of dice (1.0.19). Everything here is a function of
 * her body ([Body]: fatigue, familiarity, hurry, arousal and low mood), the real geometry of the screen and of the
 * keyboard, and, where it is the physics itself, motor noise ([Noise]). Nothing varies for show: given a body, a
 * screen and a noise source, the same movement comes out, and an error is a consequence of the model.
 *
 * - **Movement time** is Fitts's law: `MT = (a + b log2(D/W + 1))`, D the distance to the target and W its width
 *   (its smaller side). Her body scales it ([slowness]).
 * - **Endpoint spread** is signal-dependent: `sd = sd0 + k v`, where `v` is the peak speed of a minimum-jerk reach
 *   (`1.875 D / MT`). A fast move is less precise; hurry shortens MT and so raises v; fatigue and arousal raise sd0;
 *   familiarity lowers it. A tap lands at the target plus a small systematic bias plus that noise, and is a miss
 *   where it falls outside the target.
 * - **Corrections** are Woodworth's: while the finger is over the wrong place she makes another, shorter, slower
 *   movement; how many she affords is set by hurry. Where the budget is spent the finger comes down where it is.
 * - **Reach** is the thumb's: it pivots from where the hand holds the phone (bottom, on the side of the hand that holds it: [Grip]), reaches about
 *   [REACH_MM] comfortably, and beyond that the hand has to shift ([REGRIP_SECONDS], less stable).
 * - **Swipes** are one stroke in the thumb's joint space (the angle and the length from the pivot change together),
 *   which makes the fingertip's path the arc a thumb makes; along it the speed follows a sigma-lognormal profile.
 * - **Typing** presses the keys of the real keyboard window: each press is a Fitts movement from the last key, lands
 *   with the same noise, and is the key it lands nearest. A wrong key is a typo; she notices after a delay that her
 *   body sets, and backspaces and retypes.
 * - **Choice reaction** is Hick's law: `RT = a + b log2(n + 1)` for the n things on the screen.
 * - **Fatigue** is the homeostatic sleep pressure of Borbely's two-process model, from how long she has been awake
 *   and how long she slept ([fatigue]); **familiarity** is the power law of practice, from what she has really done
 *   in that app ([familiarity]).
 *
 * Pure. Documented in NOTES-1.0.19.md.
 */
object MotorModel {

    /** Standard-normal noise: the physics of motor variability, and the only random thing in the model. */
    fun interface Noise {
        fun gauss(): Double

        companion object {
            /** No noise at all: the movement the model intends. */
            val NONE = Noise { 0.0 }

            /** Noise from [random], held to three standard deviations. */
            fun of(random: java.util.Random) = Noise { random.nextGaussian().coerceIn(-3.0, 3.0) }
        }
    }

    /** Her body as it moves her hand, each 0 to 1. */
    data class Body(
        /** Sleep pressure ([fatigue]). */
        val fatigue: Double = 0.0,
        /** Practice in this app ([familiarity]). */
        val familiarity: Double = 0.0,
        /** Time pressure ([hurry]). */
        val hurry: Double = 0.0,
        /** How keyed up she feels, from her emotions. */
        val arousal: Double = 0.0,
        /** How low her mood is, from her emotions. */
        val lowMood: Double = 0.0
    ) {
        init {
            require(fatigue in 0.0..1.0 && familiarity in 0.0..1.0 && hurry in 0.0..1.0 && arousal in 0.0..1.0 && lowMood in 0.0..1.0) { "a body is 0 to 1" }
        }

        /** The same body in more or less of a hurry. */
        fun hurried(by: Double): Body = copy(hurry = (hurry + by).coerceIn(0.0, 1.0))
    }

    // ── What sets the body ──────────────────────────────────────────────────────────────

    /** Hours of sleep she needs; the less she slept, the higher her pressure starts. */
    const val SLEEP_NEED_HOURS = 8.0

    /** The time constant of rising sleep pressure while awake, in hours (Borbely and Achermann). */
    const val PRESSURE_TAU_HOURS = 18.2

    /**
     * Sleep pressure, 0 to 1, after [awakeMillis] awake following a sleep of [sleptMillis]: it starts higher after a
     * short sleep and rises toward 1 the longer she stays up (`S = 1 - (1 - S0) exp(-t / tau)`).
     */
    fun fatigue(awakeMillis: Long, sleptMillis: Long): Double {
        val awake = max(0L, awakeMillis) / 3_600_000.0
        val slept = max(0L, sleptMillis) / 3_600_000.0
        val s0 = 0.10 + 0.45 * (1.0 - (slept / SLEEP_NEED_HOURS).coerceIn(0.0, 1.0))
        return (1.0 - (1.0 - s0) * exp(-awake / PRESSURE_TAU_HOURS)).coerceIn(0.0, 1.0)
    }

    /** Actions in an app that make her fully practised, about: `1 - exp(-n / tau)` (practice saturates). */
    const val PRACTICE_TAU_ACTIONS = 250.0

    /** Familiarity, 0 to 1, after [actions] real taps, scrolls and searches in the app. */
    fun familiarity(actions: Int): Double = (1.0 - exp(-max(0, actions) / PRACTICE_TAU_ACTIONS)).coerceIn(0.0, 1.0)

    /**
     * Time pressure, 0 to 1: half of how much of the outing's steps or minutes are gone ([pressure]), moved by her own
     * word for pace ([paceShift], plus for quick and minus for slow).
     */
    fun hurry(pressure: Double, paceShift: Double = 0.0): Double = (0.5 * pressure.coerceIn(0.0, 1.0) + paceShift).coerceIn(0.0, 1.0)

    // ── The law of the hand ─────────────────────────────────────────────────────────────

    /** Thumb pointing, seconds: the intercept and the slope per bit (MacKenzie's range for thumbs on touchscreens). */
    const val FITTS_A = 0.10
    const val FITTS_B = 0.13

    /** The shortest a movement takes, seconds. */
    const val MIN_MOVE_S = 0.08

    /** Endpoint spread at rest and per mm/s of peak speed (sd0 in mm; k in seconds). */
    const val SD0_MM = 1.0
    const val SD_PER_SPEED = 0.004

    /** How far a touch lands below where it is aimed: the pad is below what the eye sees (parallax), mm. */
    const val PARALLAX_MM = 0.8

    /** A reach undershoots its target by this share of its distance (people stop a little short). */
    const val UNDERSHOOT = 0.03

    /** The thumb's comfortable reach from its pivot and its furthest, mm. */
    const val REACH_MM = 62.0
    const val REACH_MAX_MM = 95.0

    /** Where the thumb pivots: past the edge of the screen on the side of the holding hand ([Grip.hand]), a little above its bottom (the hand holds the phone low), mm. */
    const val PIVOT_RIGHT_MM = 6.0
    const val PIVOT_ABOVE_BOTTOM_MM = 12.0

    /** The hand shifts for a target beyond comfortable reach: it takes this long, seconds, and the aim is less stable. */
    const val REGRIP_SECONDS = 0.35
    const val REGRIP_SPREAD = 1.4

    /** Nominal width of the swipe's target, mm, and its law's intercept and slope. */
    const val SWIPE_W_MM = 10.0
    const val SWIPE_A = 0.08
    const val SWIPE_B = 0.06

    /** How long a finger rests on the glass in a tap, seconds, before fatigue. */
    const val CONTACT_S = 0.08

    /** The factor her body puts on every movement time: fatigue and low mood slow it, hurry and arousal quicken it. */
    fun slowness(body: Body): Double =
        ((1.0 + 0.30 * body.fatigue + 0.25 * body.lowMood) * (1.0 - 0.15 * body.familiarity) * (1.0 - 0.30 * body.hurry) * (1.0 - 0.10 * body.arousal))
            .coerceAtLeast(0.4)

    /** Fitts's law: seconds to move [distMm] to a target [widthMm] wide. */
    fun movementSeconds(distMm: Double, widthMm: Double, body: Body, a: Double = FITTS_A, b: Double = FITTS_B): Double {
        val index = log2(max(0.0, distMm) / max(widthMm, 1.0) + 1.0)
        return max(MIN_MOVE_S, (a + b * index) * slowness(body))
    }

    /** The peak speed of a minimum-jerk reach of [distMm] in [seconds], mm per second. */
    fun peakSpeed(distMm: Double, seconds: Double): Double = 1.875 * distMm / max(seconds, 1e-3)

    /** Signal-dependent noise: the endpoint's standard deviation, mm, for a reach whose peak speed is [speed]. */
    fun endpointSd(speed: Double, body: Body, regrip: Boolean = false): Double {
        // Fatigue and arousal raise the whole noise (tremor, poorer force control); a practised hand has a better internal
        // model of its own thumb and lowers it. Her slowing in tiredness is smaller than this, so she is less exact tired.
        val control = (1.0 + 1.2 * body.fatigue + 0.4 * body.arousal) * (1.0 - 0.5 * body.familiarity)
        return (SD0_MM + SD_PER_SPEED * speed) * control * (if (regrip) REGRIP_SPREAD else 1.0)
    }

    /** Hick's law: seconds to choose among [choices] things, slowed by fatigue and low mood and shortened by practice. */
    fun reactionSeconds(choices: Int, body: Body): Double =
        (0.18 + 0.15 * log2(max(1, choices) + 1.0)) * (1.0 + 0.35 * body.fatigue + 0.15 * body.lowMood) * (1.0 - 0.15 * body.familiarity)

    /** How many corrections she affords before a touch comes down where it is: 1 in a rush, 3 at ease. */
    fun corrections(body: Body): Int = 1 + (2.0 * (1.0 - body.hurry)).roundToLong().toInt()

    // ── Geometry ────────────────────────────────────────────────────────────────────────

    /** Pixels per millimetre of a screen. */
    fun pxPerMm(area: HumanMotion.Area): Double = area.pxPerDp / (25.4 / 160.0)

    /** The thumb's pivot, in pixels. */
    fun pivot(area: HumanMotion.Area, hand: Hand = Grip.hand): HumanMotion.Point {
        val s = pxPerMm(area)
        val x = if (hand == Hand.RIGHT) area.width + PIVOT_RIGHT_MM * s else -PIVOT_RIGHT_MM * s
        return HumanMotion.Point(x.toFloat(), (area.height - PIVOT_ABOVE_BOTTOM_MM * s).toFloat())
    }

    /** Millimetres from the pivot to [p]. */
    fun reachMm(area: HumanMotion.Area, p: HumanMotion.Point, hand: Hand = Grip.hand): Double = HumanMotion.dist(pivot(area, hand), p) / pxPerMm(area)

    /** Whether [p] is beyond the thumb's comfortable reach, so the hand must shift. */
    fun needsRegrip(area: HumanMotion.Area, p: HumanMotion.Point, hand: Hand = Grip.hand): Boolean = reachMm(area, p, hand) > REACH_MM

    /** Where the thumb rests: three fifths of its comfortable reach from the pivot, up and to the left, 55 degrees above the horizontal. */
    fun rest(area: HumanMotion.Area, hand: Hand = Grip.hand): HumanMotion.Point = onArc(area, 0.6 * REACH_MM * pxPerMm(area), 55.0 * PI / 180.0, hand)

    // The arc leans away from the holding hand: up and to the left for the right thumb, up and to the right for the left.
    private fun onArc(area: HumanMotion.Area, radius: Double, angle: Double, hand: Hand): HumanMotion.Point {
        val p = pivot(area, hand)
        val dx = radius * cos(angle) * (if (hand == Hand.RIGHT) -1 else 1)
        return HumanMotion.Point((p.x + dx).toFloat(), (p.y - radius * sin(angle)).toFloat())
    }

    // ── A tap ───────────────────────────────────────────────────────────────────────────

    /** Where a touch comes down, and what it cost. [inside] is whether it is on the target. */
    data class Aim(
        val x: Double,
        val y: Double,
        val millis: Long,
        val submovements: Int,
        val sdMm: Double,
        val regrip: Boolean,
        val inside: Boolean,
        /** Whether the last point was one [aim] could accept (not over another control). */
        val accepted: Boolean,
        /** Millimetres from the centre of the target, to the right and downward. */
        val dxMm: Double,
        val dyMm: Double,
        val distMm: Double,
        val widthMm: Double
    )

    /**
     * The aim of one tap on [target], the finger coming from [from]: a first reach, and while the finger is not on the
     * target, or [accept] says the spot is not one to touch (another control is under it), another shorter and
     * slower one, as many as her hurry affords ([corrections]). Where the budget is spent it comes down where it is.
     */
    fun aim(
        area: HumanMotion.Area,
        target: Box,
        from: HumanMotion.Point,
        body: Body,
        noise: Noise,
        accept: (Double, Double) -> Boolean = { _, _ -> true }
    ): Aim {
        val s = pxPerMm(area)
        val cx = target.centerX.toDouble()
        val cy = target.centerY.toDouble()
        val widthMm = max(2.0, min(target.width, target.height) / s)
        val regrip = needsRegrip(area, HumanMotion.Point(cx.toFloat(), cy.toFloat()))
        var x = from.x.toDouble()
        var y = from.y.toDouble()
        var seconds = if (regrip) REGRIP_SECONDS * (1.0 + body.fatigue) else 0.0
        var moves = 0
        var sd = 0.0
        var distFirst = 0.0
        var inside = false
        var accepted = false
        val allowed = corrections(body)
        while (moves < allowed) {
            val dx = cx - x
            val dy = cy - y
            val distMm = sqrt(dx * dx + dy * dy) / s
            if (moves == 0) distFirst = distMm
            val mt = movementSeconds(distMm, widthMm, body)
            sd = endpointSd(peakSpeed(distMm, mt), body, regrip && moves == 0)
            // The reach stops a little short on the first movement; the parallax puts every touch a little low.
            val short = if (moves == 0 && distMm > 0) UNDERSHOOT * distMm else 0.0
            val ux = if (distMm > 0) dx / (distMm * s) else 0.0
            val uy = if (distMm > 0) dy / (distMm * s) else 0.0
            x = cx - ux * short * s + noise.gauss() * sd * s
            y = cy - uy * short * s + (PARALLAX_MM + noise.gauss() * sd) * s
            seconds += mt
            moves++
            inside = target.contains(x, y)
            accepted = accept(x, y)
            if (inside && accepted) break
        }
        x = x.coerceIn(1.0, area.width - 1.0)
        y = y.coerceIn(1.0, area.height - 1.0)
        return Aim(
            x = x, y = y, millis = (seconds * 1_000).roundToLong(), submovements = moves, sdMm = sd, regrip = regrip,
            inside = target.contains(x, y), accepted = accepted, dxMm = (x - cx) / s, dyMm = (y - cy) / s, distMm = distFirst, widthMm = widthMm
        )
    }

    /** How long the finger stays on the glass in a tap, milliseconds. */
    fun contactMillis(body: Body): Long = (CONTACT_S * (1.0 + 0.25 * body.fatigue) * 1_000).roundToLong()

    // ── A swipe ─────────────────────────────────────────────────────────────────────────

    /**
     * One swipe, as the thumb makes it. [intendedMm] is the stroke she means along the screen; [actualMm] what the
     * thumb's reach and noise made of it, signed positive in the direction meant.
     */
    data class Stroke(
        val touch: HumanMotion.Touch,
        val intendedMm: Double,
        val actualMm: Double,
        val millis: Long,
        val sdMm: Double,
        val reachLimited: Boolean
    )

    /** Parts a swipe is played as: the speed is one per part, along the arc. */
    const val PARTS = 6
    private const val SAMPLES_PER_PART = 4

    /** The sigma-lognormal profile's shape and the share of the time at which its speed peaks. */
    private const val PROFILE_SIGMA = 0.35
    private const val PROFILE_MEDIAN = 0.42
    private const val PROFILE_T0 = 0.02

    /**
     * A stroke of the thumb up the screen ([up]: the content moves up, the thumb moves up) of about [intendedMm]
     * along the screen. The start is where the thumb rests (up) or where it reaches furthest (down); the end is
     * where the stroke is meant to go, moved by the endpoint noise of its own speed.
     */
    fun swipe(area: HumanMotion.Area, up: Boolean, intendedMm: Double, body: Body, noise: Noise): Stroke {
        val s = pxPerMm(area)
        val pv = pivot(area)
        val start = if (up) rest(area) else onArc(area, 0.9 * REACH_MAX_MM * s, 62.0 * PI / 180.0, Grip.hand)
        var length = max(5.0, intendedMm) * s
        var limited = false
        var endY = if (up) start.y - length else start.y + length
        val endX = start.x.toDouble()
        if (up) {
            // The thumb cannot extend beyond its furthest reach: the stroke is cut where it can go.
            val dx = (pv.x - endX)
            val room = (REACH_MAX_MM * s) * (REACH_MAX_MM * s) - dx * dx
            val topY = pv.y - sqrt(max(0.0, room))
            if (endY < topY) {
                endY = topY
                length = start.y - topY
                limited = true
            }
        } else if (endY > area.height - 2) {
            endY = area.height - 2.0
            length = endY - start.y
            limited = true
        }
        val lengthMm = max(1.0, length / s)
        val mt = max(MIN_MOVE_S, (SWIPE_A + SWIPE_B * log2(1.0 + lengthMm / SWIPE_W_MM)) * slowness(body)).coerceAtMost(0.9)
        val sd = endpointSd(peakSpeed(lengthMm, mt), body)
        val noisyX = (endX + noise.gauss() * sd * s).coerceIn(2.0, area.width - 2.0)
        val noisyY = (endY + noise.gauss() * sd * s).coerceIn(2.0, area.height - 2.0)
        val r0 = HumanMotion.dist(pv, start)
        val a0 = atan2((pv.y - start.y).toDouble(), (pv.x - start.x).toDouble())
        val end = HumanMotion.Point(noisyX.toFloat(), noisyY.toFloat())
        val r1 = HumanMotion.dist(pv, end)
        val a1 = atan2((pv.y - noisyY), (pv.x - noisyX))
        val total = PARTS * SAMPLES_PER_PART
        val points = (0..total).map { i ->
            val f = profile(i.toDouble() / total)
            val r = r0 + (r1 - r0) * f
            val a = a0 + (a1 - a0) * f
            HumanMotion.Point((pv.x - r * cos(a)).toFloat(), (pv.y - r * sin(a)).toFloat())
        }
        val partMillis = max(1L, (mt * 1_000 / PARTS).roundToLong())
        val parts = (0 until PARTS).map { i ->
            val slice = points.subList(i * SAMPLES_PER_PART, (i + 1) * SAMPLES_PER_PART + 1)
            HumanMotion.Part(if (HumanMotion.dist(slice.first(), slice.last()) < 0.01) listOf(slice.first(), HumanMotion.Point(slice.first().x, slice.first().y - 0.01f)) else slice, partMillis)
        }
        val moved = (start.y - noisyY) * (if (up) 1.0 else -1.0) / s
        return Stroke(HumanMotion.Touch(parts), lengthMm, moved, (mt * 1_000).roundToLong(), sd, limited)
    }

    /** How far along a stroke the finger is at [u] of its time: the sigma-lognormal position profile, 0 to 1. */
    fun profile(u: Double): Double {
        val x = u.coerceIn(0.0, 1.0)
        if (x <= 0.0) return 0.0
        if (x >= 1.0) return 1.0
        fun cdf(t: Double) = phi((ln(t + PROFILE_T0) - ln(PROFILE_MEDIAN + PROFILE_T0)) / PROFILE_SIGMA)
        val lo = cdf(0.0)
        val hi = cdf(1.0)
        return ((cdf(x) - lo) / (hi - lo)).coerceIn(0.0, 1.0)
    }

    /** The standard normal distribution function. */
    internal fun phi(z: Double): Double {
        // Abramowitz and Stegun 7.1.26 for erf.
        val t = 1.0 / (1.0 + 0.3275911 * abs(z) / sqrt(2.0))
        val poly = ((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592
        val erf = 1.0 - poly * t * exp(-z * z / 2.0)
        return if (z >= 0) 0.5 * (1.0 + erf) else 0.5 * (1.0 - erf)
    }

    // ── Typing ──────────────────────────────────────────────────────────────────────────

    /** Typing's own Fitts constants: the keys are close, so the intercept and the slope are smaller. */
    const val KEY_A = 0.06
    const val KEY_B = 0.10

    /** Her notice of a wrong key takes this long after it, seconds, before fatigue. */
    const val NOTICE_S = 0.4

    /** The most rounds of correction she makes of one text before she leaves what is left. */
    const val MAX_ROUNDS = 3

    /** One state of the text in the box and the time that passed before it. */
    data class KeyEvent(
        val text: String,
        val delayMillis: Long,
        val typo: Boolean,
        /** Where the thumb landed for this press (screen px), when the event is a press of a key; null for a pause or a key the model does not place. */
        val x: Double? = null,
        val y: Double? = null
    )

    data class Typing(val events: List<KeyEvent>, val typos: Int, val corrections: Int, val finalText: String, val totalMillis: Long)

    private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    /** The symbols layer the "?123" key opens, in the usual phone layout: digits, then marks in two rows. */
    private val SYMBOL_ROWS = listOf("1234567890", "@#\$_&-+()/", "*\"':;!?")

    enum class Layer { LETTERS, SYMBOLS }

    /** Where a character is on the keyboard: on which layer, where, and whether shift is pressed first. */
    class Place(val layer: Layer, val x: Double, val y: Double, val shift: Boolean)

    /** Which layer a character is on, or null where the keyboard here has no key for it (typed another way). */
    fun layerOf(c: Char): Layer? = when {
        c == ' ' || c == ',' || c == '.' || (c in 'a'..'z') || (c in 'A'..'Z') -> Layer.LETTERS
        SYMBOL_ROWS.any { c in it } -> Layer.SYMBOLS
        else -> null
    }

    /**
     * A real keyboard's key positions in a box [kb]: the letters in their three rows, the space bar, comma and period on the
     * bottom row, shift at the left of the last row and backspace at its right; the "?123" key at the bottom left opens the
     * symbols layer (digits in the top row, marks below), where the same place is "ABC" and brings the letters back.
     * Keyboards differ; a press that does not do what she meant is read back in the box and typed the other way.
     */
    class Keys(val kb: Box) {
        val keyW = kb.width / 10.0
        val keyH = kb.height / 4.0
        private fun rowY(i: Int) = kb.top + keyH * (i + 0.5)
        val space = Pair(kb.left + kb.width * 0.5, rowY(3))
        val backspace = Pair(kb.left + kb.width * 0.93, rowY(2))
        val shift = Pair(kb.left + keyW * 0.75, rowY(2))
        /** "?123" on the letters layer, "ABC" on the symbols layer: the same place. */
        val layerKey = Pair(kb.left + keyW * 0.75, rowY(3))
        private val comma = Pair(kb.left + keyW * 1.8, rowY(3))
        private val period = Pair(kb.left + keyW * 8.3, rowY(3))
        private val letters: Map<Char, Pair<Double, Double>> = buildMap {
            ROWS.forEachIndexed { r, row ->
                val offset = when (r) { 0 -> 0.5; 1 -> 1.0; else -> 1.5 }
                row.forEachIndexed { i, c -> put(c, Pair(kb.left + keyW * (i + offset), rowY(r))) }
            }
        }
        private val symbols: Map<Char, Pair<Double, Double>> = buildMap {
            SYMBOL_ROWS.forEachIndexed { r, row ->
                val offset = if (r == 2) 1.5 else 0.5
                row.forEachIndexed { i, c -> put(c, Pair(kb.left + keyW * (i + offset), rowY(r))) }
            }
        }

        fun center(c: Char): Pair<Double, Double>? = if (c == ' ') space else letters[c.lowercaseChar()]

        /** Where [c] is: its layer, its key, and whether shift comes first; null where this keyboard has no key for it. */
        fun place(c: Char): Place? {
            val layer = layerOf(c) ?: return null
            return when {
                c == ' ' -> Place(layer, space.first, space.second, false)
                c == ',' -> Place(layer, comma.first, comma.second, false)
                c == '.' -> Place(layer, period.first, period.second, false)
                layer == Layer.LETTERS -> letters[c.lowercaseChar()]?.let { Place(layer, it.first, it.second, c.isUpperCase()) }
                else -> symbols[c]?.let { Place(layer, it.first, it.second, false) }
            }
        }

        /** The key nearest [x], [y] on [layer]: a letter or a mark, the space bar, comma, period or backspace. */
        fun nearest(x: Double, y: Double, layer: Layer = Layer.LETTERS): Char {
            var best = ' '
            var bestD = Double.MAX_VALUE
            val keys = (if (layer == Layer.LETTERS) letters else symbols) + (' ' to space) + (',' to comma) + ('.' to period) + ('\b' to backspace)
            for ((c, p) in keys) {
                val d = (p.first - x) * (p.first - x) + (p.second - y) * (p.second - y)
                if (d < bestD) { bestD = d; best = c }
            }
            return best
        }
    }

    /**
     * [text] typed on the keyboard in [kb] (its real window, or the lowest part of the screen where none was read).
     * Each key press is a Fitts movement from the last key with the endpoint noise of its speed; the key it lands
     * nearest is the key typed, so a wrong key is a consequence of her spread against the key's width. She notices
     * a wrong key [NOTICE_S] (slowed by fatigue) after it, backspaces to it and types on; a keystroke outside the
     * letters and the space is typed as it is, at the cost of a reach.
     */
    fun typing(text: String, kb: Box, area: HumanMotion.Area, body: Body, noise: Noise): Typing {
        val keys = Keys(kb)
        val s = pxPerMm(area)
        val keyMm = max(2.0, min(keys.keyW, keys.keyH) / s)
        val noticeMs = (NOTICE_S * (1.0 + body.fatigue) * 1_000)
        val events = ArrayList<KeyEvent>()
        val buffer = StringBuilder()
        var at: Pair<Double, Double> = keys.space
        var lastX = 0.0
        var lastY = 0.0
        var errorAt = -1
        var errorSince = 0.0
        var clock = 0.0
        var typos = 0
        var corrections = 0
        var rounds = 0
        var i = 0
        var layer = Layer.LETTERS
        fun delayNow(): Long = ((clock - events.sumOf { it.delayMillis } / 1_000.0) * 1_000).roundToLong().coerceAtLeast(1L)
        // One reach to [target] and where the thumb came down.
        fun reach(target: Pair<Double, Double>): Pair<Double, Double> {
            val distMm = sqrt((target.first - at.first) * (target.first - at.first) + (target.second - at.second) * (target.second - at.second)) / s
            val mt = movementSeconds(distMm, keyMm, body, KEY_A, KEY_B)
            val sd = endpointSd(peakSpeed(distMm, mt), body)
            clock += mt
            return (target.first + noise.gauss() * sd * s) to (target.second + (PARALLAX_MM + noise.gauss() * sd) * s)
        }
        // A key that changes what the keyboard shows (shift, "?123", "ABC"): a press of its own, big and not mistaken for another.
        fun pressChange(target: Pair<Double, Double>) {
            val landed = reach(target)
            at = target
            events += KeyEvent(buffer.toString(), delayNow(), false, landed.first, landed.second)
        }
        fun press(wanted: Char): Char {
            val place = keys.place(wanted)
            if (place == null) {
                // A key this keyboard here has no place for: one reach, typed as it is.
                val mt = movementSeconds(3 * keyMm, keyMm, body, KEY_A, KEY_B) + 0.3 * slowness(body)
                clock += mt
                return wanted
            }
            if (place.layer != layer) {
                pressChange(keys.layerKey)
                layer = place.layer
            }
            if (place.shift) pressChange(keys.shift)
            val landed = reach(place.x to place.y)
            val hit = keys.nearest(landed.first, landed.second, layer)
            lastX = landed.first
            lastY = landed.second
            at = if (hit == '\b') keys.backspace else keys.place(hit)?.let { it.x to it.y } ?: landed
            return hit
        }
        var landX = 0.0
        var landY = 0.0
        var guard = 0
        while (i < text.length && guard++ < text.length * 6 + 24) {
            val wanted = text[i]
            val hit = press(wanted)
            landX = lastX
            landY = lastY
            if (hit == '\b') {
                // Backspace landed where a letter was meant: it deletes the last character.
                if (buffer.isNotEmpty()) buffer.setLength(buffer.length - 1)
                if (errorAt >= buffer.length) errorAt = -1
                events += KeyEvent(buffer.toString(), (movementSeconds(keyMm, keyMm, body, KEY_A, KEY_B) * 1_000).roundToLong(), true, landX, landY)
                typos++
                // The letter before it is gone: it is typed again.
                if (i > 0 && buffer.length < i) i = buffer.length
                continue
            }
            val placed = keys.place(wanted)
            val typed = if (wanted.lowercaseChar() == hit || placed == null) wanted else if (placed.shift) hit.uppercaseChar() else hit
            val wrong = placed != null && wanted.lowercaseChar() != hit
            buffer.append(typed)
            events += KeyEvent(buffer.toString(), (if (events.isEmpty()) clock else (clock - events.sumOf { it.delayMillis } / 1_000.0)).times(1_000).roundToLong().coerceAtLeast(1L), wrong, landX.takeIf { placed != null }, landY.takeIf { placed != null })
            if (wrong) {
                typos++
                if (errorAt < 0) { errorAt = buffer.length - 1; errorSince = clock }
            }
            i++
            val noticed = errorAt >= 0 && (clock - errorSince) * 1_000 >= noticeMs
            val atEnd = i >= text.length && errorAt >= 0
            if ((noticed || atEnd) && rounds < MAX_ROUNDS) {
                // She sees it: a pause to take it in, then a backspace for every character from the wrong one.
                clock += noticeMs / 1_000.0
                events += KeyEvent(buffer.toString(), noticeMs.roundToLong(), false)
                var back = buffer.length - errorAt
                val toKey = keys.backspace
                while (back > 0) {
                    val distMm = sqrt((toKey.first - at.first) * (toKey.first - at.first) + (toKey.second - at.second) * (toKey.second - at.second)) / s
                    val mt = movementSeconds(distMm, keyMm, body, KEY_A, KEY_B)
                    clock += mt
                    at = toKey
                    buffer.setLength(buffer.length - 1)
                    events += KeyEvent(buffer.toString(), (mt * 1_000).roundToLong(), false, toKey.first + noise.gauss() * keys.keyW * 0.08, toKey.second + noise.gauss() * keys.keyH * 0.08)
                    back--
                }
                corrections++
                rounds++
                i = errorAt
                errorAt = -1
            }
        }
        return Typing(events, typos, corrections, buffer.toString(), (clock * 1_000).roundToLong())
    }
}
