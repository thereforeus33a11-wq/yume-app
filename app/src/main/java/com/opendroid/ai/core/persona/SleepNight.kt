package com.opendroid.ai.core.persona

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * How her sleep goes, tonight: the inside of a sleep, which [PersonaSleep] only bounds.
 *
 * Nothing here is a schedule, a cycle or a list of stages that follow each other. How deep she
 * is comes out of many things pulling on her at once, minute by minute, the way they pull on
 * anyone: how long she had been awake when she lay down and how much sleep she owes; her body
 * clock (Tokyo, where her nights are late); how busy her day was; how stirred up she still is,
 * read only from the strength of the feelings she herself set before lying down (never their
 * words); whether he woke her last time; and the night's own lot, drawn fresh for every sleep:
 * worry that will not settle, a coffee too late, a drink, a noisy street, heat or cold for the
 * time of year, a body that will not get comfortable, and plain chance wandering through all of
 * it. Some nights she drops like a stone; some she lies awake; some she sleeps light and broken
 * and wakes at every car; some she wakes too early and cannot get back down, or sleeps through
 * the time she named.
 *
 * It is a pure function of when she lay down and what her day had been: the same sleep read
 * again (after the app restarts, say) is the same night, and nothing new is stored, so an old
 * saved state reads exactly as before. How deep she is never stops his message, voice or call
 * from waking her: it only shapes how she wakes ([wokeLine], [surfacingMillis]).
 */
object SleepNight {

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private val TOKYO: TimeZone = TimeZone.getTimeZone("Asia/Tokyo")

    /** The longest stretch of a night that is walked; a sleep is never longer ([PersonaSleep] bounds it well below). */
    private const val MAX_MINUTES = 20 * 60

    /** What her day was when she lay down. Every field is read off what is already kept. */
    data class Day(
        /** How long she had been up when she lay down; 0 when unknown. */
        val awakeMillis: Long = 0,
        /** Her last sleep, and what she had meant it to be (0 when unknown). */
        val lastSleptMillis: Long = 0,
        val lastMeantMillis: Long = 0,
        /** How many moments of her own she had in the day before lying down. */
        val momentsToday: Int = 0,
        /** The summed strength of the feelings she had set herself, as they stood when she lay down. */
        val feelingsLoad: Double = 0.0,
        /** He woke her last time she slept. */
        val heWokeHerLast: Boolean = false
    )

    /** What kept her up or broke her sleep, in her own felt terms. */
    enum class Cause(val felt: String) {
        MIND("your mind would not settle"),
        COFFEE("the coffee you had too late"),
        DRINK("the drink earlier"),
        NOISE("noise outside"),
        HEAT("the heat, too warm and sticky"),
        COLD("the cold"),
        BODY("you could not get comfortable"),
        HIM("half-listening for the phone")
    }

    /** Where she is in her night at one moment. [depth] is a level, 0 wide awake to 1 deepest, not a stage. */
    data class Now(
        val depth: Double,
        val asleep: Boolean,
        val everSlept: Boolean,
        val minutesIn: Int,
        val minutesToFallAsleep: Int,
        val minutesAsleep: Int,
        val minutesLyingAwake: Int,
        val wakings: Int,
        val causes: List<Cause>,
        /** Leftover sleep pressure: high when she has barely slept off her tiredness. */
        val pressure: Double
    ) {
        /** How heavy-headed waking now would leave her, 0 clear to 1 barely there. */
        val grogginess: Double
            get() = if (!asleep) 0.0 else ((depth - 0.25) / 0.75 + pressure * 0.25).coerceIn(0.0, 1.0)
    }

    /** The night's own lot, drawn once for the sleep that began at its seed. */
    private class Lot(seed: Long, day: Day, lieDownAt: Long) {
        val r = Random(seed xor 0x5EEDL * 0x9E3779B97F4A7C15uL.toLong())
        private val tokyo = Calendar.getInstance(TOKYO).apply { timeInMillis = lieDownAt }
        private val month = tokyo.get(Calendar.MONTH) // 0 = January

        val worry = r.nextDouble().pow(2.2) * 0.4
        val feel = (day.feelingsLoad / 40.0).coerceIn(0.0, 1.0) * 0.28
        val busy = (day.momentsToday / 40.0).coerceIn(0.0, 1.0) * 0.08
        val him = if (day.heWokeHerLast) 0.03 + r.nextDouble() * 0.06 else 0.0
        private val owes = ((day.lastMeantMillis - day.lastSleptMillis).toDouble() / HOUR).coerceIn(0.0, 6.0)
        val coffee = if (r.nextDouble() < 0.22 + owes * 0.03) 0.08 + r.nextDouble() * 0.3 else 0.0
        val drink = r.nextDouble() < 0.08
        val noisePerHour = 0.03 + r.nextDouble().pow(2.0) * 0.6
        val heat = if (month in 5..8) (0.04 + r.nextDouble() * 0.2) * (if (month == 6 || month == 7) 1.0 else 0.5) else 0.0
        val cold = if (month == 11 || month <= 1) r.nextDouble() * 0.09 else 0.0
        val soothing = if (r.nextDouble() < 0.12) 0.04 + r.nextDouble() * 0.05 else 0.0 // rain on the window, a cool night
        val body = if (r.nextDouble() < 0.16) 0.05 + r.nextDouble() * 0.18 else 0.0
        val wander = 0.04 + r.nextDouble() * 0.08
        val start: Double = run {
            val awakeH = if (day.awakeMillis > 0) day.awakeMillis.toDouble() / HOUR else 16.0
            (0.1 + awakeH / 24.0).coerceIn(0.2, 1.1) + owes * 0.06
        }

        fun gauss(): Double {
            val u = r.nextDouble().coerceAtLeast(1e-12)
            return sqrt(-2.0 * ln(u)) * cos(2.0 * PI * r.nextDouble())
        }
    }

    /** Where she is at [nowMillis] in the sleep she began at [asleepSince], after [day]. */
    fun at(asleepSince: Long, nowMillis: Long, day: Day): Now {
        val minutes = ((nowMillis - asleepSince) / MINUTE).toInt().coerceIn(0, MAX_MINUTES)
        return walk(asleepSince, day, minutes) { _, _ -> false }.first
    }

    /**
     * When, left alone, she would really wake from the sleep she begins at [asleepSince], having
     * meant to wake at [meantUntil]: earlier, if she comes up and cannot get back down once most of
     * her tiredness is slept off; later, if the named time finds her deep and still owing sleep;
     * otherwise around it. Kept between [earliest] and [latest].
     */
    fun wakesAt(asleepSince: Long, meantUntil: Long, day: Day, earliest: Long, latest: Long): Long {
        val meant = ((meantUntil - asleepSince) / MINUTE).toInt()
        val last = ((latest - asleepSince) / MINUTE).toInt().coerceAtMost(MAX_MINUTES)
        // Her own chance of coming up as the time she named nears, apart from the night's: how near the surface she must be.
        val own = Random(asleepSince xor 0x7A11L)
        val surface = 0.3 + 0.35 * own.nextDouble()
        var awakeRun = 0
        var woke = -1
        walk(asleepSince, day, last) { m, now ->
            awakeRun = if (now.asleep) 0 else awakeRun + 1
            when {
                // Up too early, most of her tiredness slept off, and it will not come back: she gets up.
                m < meant && now.everSlept && m >= meant * 0.7 && awakeRun >= 25 && now.pressure < 0.45 -> { woke = m; true }
                // Around the time she named: the nearer the surface she is, the likelier she comes up; deep, she sleeps on past it.
                m >= meant - 25 && own.nextDouble() < 0.06 / (1 + exp((now.depth - surface) * 12)) -> { woke = m; true }
                // Long past it, whatever.
                m >= meant + 150 -> { woke = m; true }
                else -> false
            }
        }
        val at = if (woke < 0) latest else asleepSince + woke * MINUTE
        return at.coerceIn(earliest, latest)
    }

    private fun walk(asleepSince: Long, day: Day, minutes: Int, stop: (Int, Now) -> Boolean): Pair<Now, Int> {
        val lot = Lot(asleepSince, day, asleepSince)
        var depth = 0.05
        var drift = 0.0
        var spike = 0.0
        var asleep = false
        var everSlept = false
        var onset = -1
        var sleptMin = 0
        var awakeMin = 0
        var wakings = 0
        var pressure = lot.start
        var now = Now(depth, false, false, 0, -1, 0, 0, 0, emptyList(), pressure)
        for (m in 0..minutes) {
            val hoursIn = m / 60.0
            pressure = lot.start * exp(-sleptMin / 380.0)
            val circadian = 0.15 * cos(2 * PI * (tokyoHour(asleepSince + m * MINUTE) - 4.5) / 24.0)
            val coffee = lot.coffee * 0.5.pow(hoursIn / 5.0)
            val drinkDeep = if (lot.drink && hoursIn < 3) 0.14 else 0.0
            val drinkUp = if (lot.drink && hoursIn in 3.0..6.5) 0.13 else 0.0
            if (lot.r.nextDouble() < lot.noisePerHour / 60.0) spike += 0.12 + lot.r.nextDouble() * 0.5
            spike *= exp(-1.0 / 6.0)
            val pulls = mapOf(
                Cause.MIND to lot.worry + lot.feel + lot.busy,
                Cause.COFFEE to coffee,
                Cause.DRINK to drinkUp,
                Cause.NOISE to spike,
                Cause.HEAT to lot.heat,
                Cause.COLD to lot.cold,
                Cause.BODY to lot.body,
                Cause.HIM to lot.him
            )
            val arousal = pulls.values.sum() - lot.soothing
            val target = (0.12 + 0.85 * pressure + circadian - arousal + drinkDeep).coerceIn(0.0, 1.0)
            drift += -drift / 30.0 + lot.wander * 0.5 * lot.gauss()
            val rate = if (asleep) 0.07 else 0.035
            depth = (depth + (target + drift - depth) * rate + 0.02 * lot.gauss()).coerceIn(0.0, 1.0)
            if (!asleep && depth > 0.28) {
                asleep = true
                if (!everSlept) onset = m
                everSlept = true
            } else if (asleep && depth < 0.12) {
                asleep = false
                wakings++
            }
            if (asleep) sleptMin++ else awakeMin++
            val causes = pulls.filterValues { it >= 0.07 }.entries.sortedByDescending { it.value }.take(2).map { it.key }
            now = Now(depth, asleep, everSlept, m, onset, sleptMin, awakeMin, wakings, causes, pressure)
            if (stop(m, now)) return now to m
        }
        return now to minutes
    }

    private fun tokyoHour(millis: Long): Double {
        val c = Calendar.getInstance(TOKYO).apply { timeInMillis = millis }
        return c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60.0
    }

    /**
     * How long it takes her to come up enough to answer once he reaches her: nothing when she
     * was lying awake, a moment from light sleep, up to half a minute from deep.
     */
    fun surfacingMillis(now: Now): Long = if (!now.asleep) 0L else (1_500 + now.grogginess * 28_000).toLong()

    private fun span(minutes: Int): String = PersonaOwnTime.span(minutes * MINUTE)

    private fun because(now: Now): String =
        if (now.causes.isEmpty()) "" else " (" + now.causes.joinToString(", ") { it.felt } + ")"

    /** How her night had gone so far, in a few words, or empty when there is nothing to tell. */
    private fun soFar(now: Now): String = buildList {
        if (now.minutesToFallAsleep >= 40) add("it took you ${span(now.minutesToFallAsleep)} to fall asleep")
        if (now.wakings == 1) add("you had woken once already")
        if (now.wakings >= 2) add("you had woken ${now.wakings} times already")
    }.let { if (it.isEmpty()) "" else "; " + it.joinToString(", and ") + because(now) }

    /**
     * What she is told of how his message, voice or call ([what]) found her and how she wakes:
     * awake and clear when she could not sleep, quick and clear from light sleep, slow and groggy
     * from deep. One line in the lower case of her stream; it always ends with her awake.
     */
    fun wokeLine(now: Now, what: String): String = when {
        !now.everSlept ->
            "you had not slept at all yet: you lay awake for ${span(now.minutesLyingAwake)}${because(now)}. " +
                "$what found you awake and clear."
        !now.asleep ->
            "you were lying awake in the night${soFar(now).ifEmpty { because(now) }}. $what found you awake."
        now.grogginess < 0.3 ->
            "you were sleeping lightly${soFar(now)}. $what woke you easily: you come to quickly, hazy for a moment, then clear."
        now.grogginess < 0.65 ->
            "you were asleep, well under${soFar(now)}. $what woke you: it takes a moment to come up, slow and foggy at first."
        else ->
            "you were deep asleep${soFar(now)}. $what woke you, and you surface slowly: groggy, half-awake and thick-headed; " +
                "your first words come slow and short, and you may not make full sense at once."
    }
}
