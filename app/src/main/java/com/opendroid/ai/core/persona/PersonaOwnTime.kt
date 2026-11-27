package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.Wonders
import com.opendroid.ai.core.life.reading.Glance
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PersonaRein
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.TimeZone

/**
 * Her own time: moments in which she is awake although nobody wrote to her.
 *
 * A model only runs while a request is being answered, so this is what "her own time"
 * can truthfully mean: each time she is awake she says when she wants to be awake next
 * ([Wish]), the app keeps that time ([State]) and wakes her then with one request of her
 * own, and what she does with the moment is hers to decide ([Moment]). Nothing is asked
 * of her in it. The app is only the clock.
 *
 * The owner sets two bounds ([Bounds]), because every moment is a model call on his
 * key: how close two moments may be and how many there may be in a day. She is told
 * both numbers, and told when a wish of hers was moved to fit them.
 *
 * Everything in this file is a decision about text and time. Asking the model, keeping
 * her thoughts and waking the phone are done elsewhere.
 */
object PersonaOwnTime {

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    const val DAY_MILLIS = 24 * HOUR

    /** How long after her own time is switched on, or after her first reply, the first moment comes. */
    const val FIRST_MOMENT_AFTER_MILLIS = 20 * MINUTE

    /** The gap to her next moment when she has never named one. */
    const val DEFAULT_GAP_MILLIS = HOUR

    /** How far ahead a wish may reach. */
    const val MAX_WISH_MILLIS = 7 * DAY_MILLIS

    /** After an attempt that failed (no network yet, a refusal by the host) the moment is tried again this much later. */
    const val RETRY_AFTER_FAILURE_MILLIS = 15 * MINUTE

    /** The longest wait between two attempts when one after another fails. */
    const val MAX_RETRY_WAIT_MILLIS = 6 * HOUR

    /**
     * How long after a failed attempt the moment is tried again, with [failures] attempts
     * having failed in a row before it. The first wait is the short one. Each further
     * failure doubles it, up to [MAX_RETRY_WAIT_MILLIS]: an attempt that reaches the
     * model is a call on the owner's key whether it fails or not, and attempts do not
     * count against the day, so a model that fails every time must not be asked every
     * quarter of an hour for ever.
     */
    fun retryWaitMillis(failures: Int): Long =
        (RETRY_AFTER_FAILURE_MILLIS shl failures.coerceIn(0, 10)).coerceAtMost(MAX_RETRY_WAIT_MILLIS)

    /** When the owner is in the middle of something, the moment is put off by this much. */
    const val PUT_OFF_MILLIS = 5 * MINUTE

    /** An app line older than this is not put in front of her in a moment of her own. See [appLineMaxAgeMillis]. */
    const val MAX_APP_LINE_AGE_MILLIS = 30 * MINUTE

    /**
     * How old one of the app's lines may be and still be put in front of her in a moment
     * of her own. Hours can lie between two moments, so as a rule only the last half hour
     * is. When she wrote a command in her last moment the lines reach back to that
     * moment: the rows that say what became of the command were written right after it,
     * and without them she could not know whether it ran, or use what it read.
     */
    fun appLineMaxAgeMillis(state: State, nowMillis: Long): Long =
        if (state.lastHadCommand && state.lastAtMillis > 0) {
            maxOf(MAX_APP_LINE_AGE_MILLIS, nowMillis - state.lastAtMillis)
        } else {
            MAX_APP_LINE_AGE_MILLIS
        }

    /** The scheduled work may ring this much before the stored time and still count as on time. */
    const val EARLY_SLACK_MILLIS = 30_000L

    // ── The owner's bounds ───────────────────────────────────────────────────────────

    /**
     * The owner's two settings: the least time between two moments, and the most
     * moments in any 24 hours. With [maxPerDay] at zero she has no time of her own.
     */
    data class Bounds(val minGapMillis: Long, val maxPerDay: Int) {
        companion object {
            fun of(config: LLMConfig): Bounds = Bounds(
                minGapMillis = config.personaOwnTimeMinGapMinutes.toLong().coerceIn(1, MAX_WISH_MILLIS / MINUTE) * MINUTE,
                maxPerDay = config.personaOwnTimeMaxPerDay.coerceAtLeast(0)
            )
        }
    }

    /** Whether the owner's settings give her time of her own at all. Whether she is on is asked elsewhere. */
    fun isOn(config: LLMConfig): Boolean = config.personaCheckInsEnabled && Bounds.of(config).maxPerDay > 0

    // ── What she asks for ────────────────────────────────────────────────────────────

    /** When she wants her next moment, as she wrote it after `next:`. */
    sealed class Wish {
        /** So long from now. */
        data class After(val millis: Long) : Wish()

        /** The next time his clock shows this time. */
        data class At(val hour: Int, val minute: Int) : Wish()

        /** Not until he writes to her again: the wait ends with her reply to that message. */
        object WhenHeWrites : Wish()
    }

    private val WHEN_HE_WRITES = Regex("""when he (?:next )?(?:writes|texts|messages)(?: me| to me)?(?: again| next)?""")
    private val CLOCK = Regex("""(?:at )?(\d{1,2}):(\d{2})""")
    private val TRAILING_BRACKETS = Regex("""\s*\([^)]*\)\s*$""")
    private val SPAN_PART = Regex("""(\d{1,5})\s*(d|days?|h|hrs?|hours?|m|mins?|minutes?)""")
    private val SPAN = Regex("""(?:in )?(?:${SPAN_PART.pattern}\s*(?:and\s+|,\s*)?)+""")
    private val HOURS_THEN_BARE_MINUTES = Regex("""(?:in )?(\d{1,5})\s*h\s*(\d{1,2})""")

    /**
     * Reads what stands after `next:`. The forms are few on purpose: a span of time
     * (20m, 3h, 1h30m, 2d, "45 min", "2 hours"), a time on his clock (02:30), or
     * "when he writes". Anything else is not guessed at: null, and the default applies.
     */
    fun parseWish(text: String): Wish? {
        // "02:30 (his clock)" is how her prompt writes the form: the brackets are not part of the time.
        val wish = TRAILING_BRACKETS.replace(text.trim().lowercase(), "").trim('.', '`', '"', '\'', ' ')
        if (wish.isEmpty()) return null
        if (WHEN_HE_WRITES.matches(wish)) return Wish.WhenHeWrites
        CLOCK.matchEntire(wish)?.let { clock ->
            val hour = clock.groupValues[1].toInt()
            val minute = clock.groupValues[2].toInt()
            return if (hour in 0..23 && minute in 0..59) Wish.At(hour, minute) else null
        }
        HOURS_THEN_BARE_MINUTES.matchEntire(wish)?.let { span ->
            val minutes = span.groupValues[2].toLong()
            return if (minutes < 60) Wish.After(span.groupValues[1].toLong() * HOUR + minutes * MINUTE) else null
        }
        if (!SPAN.matches(wish)) return null
        val millis = SPAN_PART.findAll(wish).sumOf { part ->
            val count = part.groupValues[1].toLong()
            when (part.groupValues[2].first()) {
                'd' -> count * DAY_MILLIS
                'h' -> count * HOUR
                else -> count * MINUTE
            }
        }
        return Wish.After(millis)
    }

    // ── What the app keeps ───────────────────────────────────────────────────────────

    /** When she is woken next. */
    sealed class Wake {
        /** No time has been set yet: her own time has not started. */
        object Unset : Wake()

        /** She asked not to be woken until he writes. */
        object WhenHeWrites : Wake()

        data class At(val atMillis: Long) : Wake()
    }

    /** Why the stored time is what it is. Her next moment opens with it. */
    enum class Why {
        /** The first moment after her own time was switched on. */
        FIRST,

        /** She named the time. */
        ASKED,

        /** She named none, so the default applied. */
        DEFAULT,

        /** She had asked to be woken when he writes; he wrote, she answered, and the default applied from there. */
        AFTER_HE_WROTE,

        /** She woke up on her own from a sleep, at the time she named: this moment is her waking. */
        WOKE,

        /** A message of his woke her from a sleep, and the default gap applied from her reply to it. */
        WOKEN,

        /** He unlocked the phone after a long while without writing, so the time she named was brought forward ([broughtForward]). */
        UNLOCKED,

        /** She came back from an outing of hers, so her next moment was brought forward ([cameBackAt]). */
        CAME_BACK,

        /**
         * Her ears heard his voice, not said to her, after a long while without it, so her next
         * moment was brought forward ([heardHim]), as for an unlock.
         */
        HEARD_HIM
    }

    /** What she did with a moment. */
    enum class Did {
        /** She wrote a line to him. */
        SAID,

        /** She thought, or kept a note, and said nothing to him. */
        KEPT,

        /** She let it pass. */
        PASSED
    }

    /** In what way a wish of hers was moved before it became the stored time. */
    enum class Moved {
        /** Sooner than the least time between two moments. */
        TOO_SOON,

        /** Further off than a wish may reach. */
        TOO_FAR,

        /** The day's moments were used up at the time she asked for. */
        DAY_USED_UP,

        /** What she wrote after `next:` could not be read, so the default applied. */
        NOT_READ,

        /** His number of calls on her own was used up at the time she asked for (her own life's ledger). */
        CALLS_USED_UP
    }

    /**
     * What she did on her last outing, as the app wrote it when it ended: the kind, her
     * own `go:` words, when it ran, how long she was at it, counts, the titles of up to
     * [MAX_OUTING_TITLES] things she opened (other people's words), how it ended
     * ([HerLog.EndedBy] by name) and whether her one `say:` went to him. Nothing she
     * thought, noted or felt on it: those went where their marks say.
     */
    data class LastOuting(
        val kind: String,
        val words: String,
        val startedAt: Long,
        val endedAt: Long,
        val minutes: Int,
        val steps: Int,
        val opened: Int,
        val searches: Int,
        val titles: List<String>,
        val ended: String,
        val said: Boolean,
        /** Pictures the describer looked at for her on it (her eyes). */
        val looked: Int = 0,
        /** For a look through the camera: which camera ("back camera"). Empty for an outing that was no look. */
        val camera: String = "",
        /** For a look that came to nothing she was shown: why, in the app's own words (never the describer's). */
        val unseen: String = "",
        /** Lines of hers about a kid that were not kept in its last step, told in the moment after it (PK-2). */
        val untoldDrops: Int = 0,
        /** Something marked as a kid's was in front of her on it: her lines in the moment after it are checked (§1.4). */
        val metKid: Boolean = false,
        /** On his screen, lent: the app she was in ("TikTok"); empty for an outing that was not. */
        val app: String = "",
        val scrolls: Int = 0,
        /** Taps the look-only guard refused on it. */
        val refused: Int = 0,
        val watchedSeconds: Int = 0,
        /** On his screen: how it was given back, by name ([com.opendroid.ai.core.life.phone.PhoneTime.GaveBack.How]); empty for "given back". */
        val screenBack: String = ""
    ) {
        /** A look through the camera rather than an outing to read. */
        val isLook: Boolean get() = kind == OutingKind.Kind.LOOK.name.lowercase()

        /** Time on his screen, lent, in one of his apps. */
        val onHisScreen: Boolean get() = OutingKind.Kind.entries.any { it.onHisScreen && it.name.lowercase() == kind }
    }

    /** A `go:` line of hers that did not start, with why ([HerLog.NotStarted] by name): she is told at her next moment. */
    data class GoMissed(val words: String, val why: String)

    /** The most titles of an outing kept for the moment after it. */
    const val MAX_OUTING_TITLES = 5

    /**
     * Everything the app keeps about her own time. [on] says the app has seen it
     * switched on, so that it can tell the moment it is switched on again. [moments] are
     * the times of her moments in the last day, oldest first. [lastGapMillis] is the
     * last gap she chose herself, 0 when she has chosen none. [moved] with [movedAsked]
     * is what she is told at her next moment about a wish that was moved. [failures]
     * counts the attempts at the moment that is due which failed one after another.
     *
     * The rest is her sleep ([PersonaSleep]). [asleepSince] is 0 while she is awake;
     * otherwise it is when she lay down, which also tells one sleep from the next. She
     * means to wake at [sleepUntil], [sleepMeantMillis] after she lay down as the app
     * took what she asked for ([sleepAsked], moved as [sleepMoved] says). A sleep pass is
     * due at [repairDueAt] (0 for none), has been tried [repairTries] times in this
     * sleep, and is [repairOwed] when one did not come about. [repairMissed] counts the
     * sleeps in a row whose pass was tried and did not come about. [lastRepairOkAt] is when
     * the last pass came about, and [lastRepair] what the last one came to, in counts.
     * [lastWokeAt], [wokeBy], [lastSleptMillis] and [lastMeantMillis] are about her last
     * waking, and [lastSleepSpanMillis] is her usual length. While she sleeps [wake] is
     * the sooner of her pass and her waking, so the alarm has one time to go by.
     * When an unlock brought her next moment forward ([Why.UNLOCKED]), [broughtFromAt]
     * and [broughtFromWhy] are the time and the reason it had before ([unlocked]): a
     * message of his before then puts them back ([setBack]).
     */
    data class State(
        val on: Boolean = false,
        val wake: Wake = Wake.Unset,
        val why: Why = Why.FIRST,
        val moments: List<Long> = emptyList(),
        val lastGapMillis: Long = 0,
        val lastAtMillis: Long = 0,
        val lastDid: Did? = null,
        val lastHadCommand: Boolean = false,
        val moved: Moved? = null,
        val movedAsked: String = "",
        val failures: Int = 0,
        val asleepSince: Long = 0,
        val sleepUntil: Long = 0,
        val sleepMeantMillis: Long = 0,
        val sleepAsked: String = "",
        val sleepMoved: PersonaSleep.SleepMoved? = null,
        /** She lay down asking not to be woken ([PersonaSleep.notToBeWoken]): what he says waits for her waking. */
        val sleepThrough: Boolean = false,
        val repairDueAt: Long = 0,
        val repairTries: Int = 0,
        val repairOwed: Boolean = false,
        val repairMissed: Int = 0,
        val lastRepairOkAt: Long = 0,
        val lastRepair: PersonaSleep.Repair? = null,
        val lastWokeAt: Long = 0,
        val wokeBy: PersonaSleep.WokeBy? = null,
        val lastSleptMillis: Long = 0,
        val lastMeantMillis: Long = 0,
        val lastSleepSpanMillis: Long = 0,
        val broughtFromAt: Long = 0,
        val broughtFromWhy: Why? = null,
        /** Her last outing ([LastOuting]), told in the first moment after it. */
        val lastOuting: LastOuting? = null,
        /** A `go:` of hers that did not start ([GoMissed]), told at her next moment. */
        val goMissed: GoMissed? = null,
        /** Lines of hers about a kid not kept in her last moment, told at her next one (PK-2). */
        val kidNotKept: Int = 0
    ) {
        /** Her moments that still count at [nowMillis]: those of the 24 hours before it. */
        fun momentsOfTheDay(nowMillis: Long): List<Long> = moments.filter { it > nowMillis - DAY_MILLIS && it <= nowMillis }
    }

    @Serializable
    private data class Record(
        val on: Boolean = false,
        val wake: String = "",
        val wakeAt: Long = 0,
        val why: String = "",
        val moments: List<Long> = emptyList(),
        val gap: Long = 0,
        val lastAt: Long = 0,
        val lastDid: String = "",
        val lastCommand: Boolean = false,
        val moved: String = "",
        val movedAsked: String = "",
        val failures: Int = 0,
        val asleepSince: Long = 0,
        val sleepUntil: Long = 0,
        val sleepMeant: Long = 0,
        val sleepAsked: String = "",
        val sleepMoved: String = "",
        val sleepThrough: Boolean = false,
        val repairDueAt: Long = 0,
        val repairTries: Int = 0,
        val repairOwed: Boolean = false,
        val repairMissed: Int = 0,
        val lastRepairOkAt: Long = 0,
        val lastRepair: RepairRecord? = null,
        val lastWokeAt: Long = 0,
        val wokeBy: String = "",
        val lastSlept: Long = 0,
        val lastMeant: Long = 0,
        val sleepSpan: Long = 0,
        val fromAt: Long = 0,
        val fromWhy: String = "",
        val outing: OutingRecord? = null,
        val goMissed: String = "",
        val goMissedWhy: String = "",
        val kidNotKept: Int = 0
    )

    /** Her last outing as it is stored: her go: words, times, counts and titles, never a word she thought there. */
    @Serializable
    private data class OutingRecord(
        val kind: String = "",
        val words: String = "",
        val startedAt: Long = 0,
        val endedAt: Long = 0,
        val minutes: Int = 0,
        val steps: Int = 0,
        val opened: Int = 0,
        val searches: Int = 0,
        val titles: List<String> = emptyList(),
        val ended: String = "",
        val said: Boolean = false,
        val looked: Int = 0,
        val camera: String = "",
        val unseen: String = "",
        val untoldDrops: Int = 0,
        val metKid: Boolean = false,
        val app: String = "",
        val scrolls: Int = 0,
        val refused: Int = 0,
        val watchedSeconds: Int = 0,
        val screenBack: String = ""
    )

    /** What one sleep pass came to, as it is stored: counts only, never a word of what she wrote. */
    @Serializable
    private data class RepairRecord(
        val at: Long = 0,
        val ok: Boolean = false,
        val rewritten: Int = 0,
        val added: Int = 0,
        val letGo: Int = 0,
        val back: Int = 0,
        val feelings: Int = 0,
        val marks: Int = 0,
        val thoughtsKept: Int = 0,
        val notTaken: Int = 0,
        val skipped: String = ""
    )

    private fun record(repair: PersonaSleep.Repair) = RepairRecord(
        at = repair.atMillis, ok = repair.ok, rewritten = repair.rewritten, added = repair.added, letGo = repair.letGo,
        back = repair.back, feelings = repair.feelings, marks = repair.marks, thoughtsKept = repair.thoughtsKept,
        notTaken = repair.notTaken, skipped = repair.skipped?.name.orEmpty()
    )

    private fun repair(record: RepairRecord) = PersonaSleep.Repair(
        atMillis = record.at, ok = record.ok, rewritten = record.rewritten.coerceAtLeast(0), added = record.added.coerceAtLeast(0),
        letGo = record.letGo.coerceAtLeast(0), back = record.back.coerceAtLeast(0), feelings = record.feelings.coerceAtLeast(0),
        marks = record.marks.coerceAtLeast(0), thoughtsKept = record.thoughtsKept.coerceAtLeast(0),
        notTaken = record.notTaken.coerceAtLeast(0),
        skipped = PersonaSleep.Skipped.entries.firstOrNull { it.name == record.skipped }
    )

    private val JSON = Json { ignoreUnknownKeys = true }
    private const val WAKE_WHEN_HE_WRITES = "writes"
    private const val WAKE_AT = "at"

    /** [state] as the one line of text that is stored. */
    fun encode(state: State): String = JSON.encodeToString(
        Record.serializer(),
        Record(
            on = state.on,
            wake = when (state.wake) {
                is Wake.At -> WAKE_AT
                Wake.WhenHeWrites -> WAKE_WHEN_HE_WRITES
                Wake.Unset -> ""
            },
            wakeAt = (state.wake as? Wake.At)?.atMillis ?: 0,
            why = state.why.name,
            moments = state.moments,
            gap = state.lastGapMillis,
            lastAt = state.lastAtMillis,
            lastDid = state.lastDid?.name.orEmpty(),
            lastCommand = state.lastHadCommand,
            moved = state.moved?.name.orEmpty(),
            movedAsked = state.movedAsked,
            failures = state.failures,
            asleepSince = state.asleepSince,
            sleepUntil = state.sleepUntil,
            sleepMeant = state.sleepMeantMillis,
            sleepAsked = state.sleepAsked,
            sleepMoved = state.sleepMoved?.name.orEmpty(),
            sleepThrough = state.sleepThrough,
            repairDueAt = state.repairDueAt,
            repairTries = state.repairTries,
            repairOwed = state.repairOwed,
            repairMissed = state.repairMissed,
            lastRepairOkAt = state.lastRepairOkAt,
            lastRepair = state.lastRepair?.let(::record),
            lastWokeAt = state.lastWokeAt,
            wokeBy = state.wokeBy?.name.orEmpty(),
            lastSlept = state.lastSleptMillis,
            lastMeant = state.lastMeantMillis,
            sleepSpan = state.lastSleepSpanMillis,
            fromAt = state.broughtFromAt,
            fromWhy = state.broughtFromWhy?.name.orEmpty(),
            outing = state.lastOuting?.let {
                OutingRecord(
                    it.kind, it.words, it.startedAt, it.endedAt, it.minutes, it.steps, it.opened, it.searches,
                    it.titles, it.ended, it.said, it.looked, it.camera, it.unseen, it.untoldDrops, it.metKid,
                    it.app, it.scrolls, it.refused, it.watchedSeconds, it.screenBack
                )
            },
            goMissed = state.goMissed?.words.orEmpty(),
            goMissedWhy = state.goMissed?.why.orEmpty(),
            kidNotKept = state.kidNotKept
        )
    )

    /** The state a stored line stands for. A line that is missing or cannot be read is the state of a fresh start. */
    fun decode(stored: String?): State {
        val record = try {
            JSON.decodeFromString(Record.serializer(), stored?.takeIf { it.isNotBlank() } ?: return State())
        } catch (e: Exception) {
            return State()
        }
        return State(
            on = record.on,
            wake = when (record.wake) {
                WAKE_AT -> Wake.At(record.wakeAt)
                WAKE_WHEN_HE_WRITES -> Wake.WhenHeWrites
                else -> Wake.Unset
            },
            why = Why.entries.firstOrNull { it.name == record.why } ?: Why.FIRST,
            moments = record.moments.sorted(),
            lastGapMillis = record.gap.coerceAtLeast(0),
            lastAtMillis = record.lastAt,
            lastDid = Did.entries.firstOrNull { it.name == record.lastDid },
            lastHadCommand = record.lastCommand,
            moved = Moved.entries.firstOrNull { it.name == record.moved },
            movedAsked = record.movedAsked,
            failures = record.failures.coerceAtLeast(0),
            asleepSince = record.asleepSince.coerceAtLeast(0),
            sleepUntil = record.sleepUntil.coerceAtLeast(0),
            sleepMeantMillis = record.sleepMeant.coerceAtLeast(0),
            sleepAsked = record.sleepAsked,
            sleepMoved = PersonaSleep.SleepMoved.entries.firstOrNull { it.name == record.sleepMoved },
            sleepThrough = record.sleepThrough && record.asleepSince > 0,
            repairDueAt = record.repairDueAt.coerceAtLeast(0),
            repairTries = record.repairTries.coerceAtLeast(0),
            repairOwed = record.repairOwed,
            repairMissed = record.repairMissed.coerceAtLeast(0),
            lastRepairOkAt = record.lastRepairOkAt.coerceAtLeast(0),
            lastRepair = record.lastRepair?.let(::repair),
            lastWokeAt = record.lastWokeAt.coerceAtLeast(0),
            wokeBy = PersonaSleep.WokeBy.entries.firstOrNull { it.name == record.wokeBy },
            lastSleptMillis = record.lastSlept.coerceAtLeast(0),
            lastMeantMillis = record.lastMeant.coerceAtLeast(0),
            lastSleepSpanMillis = record.sleepSpan.coerceAtLeast(0),
            broughtFromAt = record.fromAt.coerceAtLeast(0),
            broughtFromWhy = Why.entries.firstOrNull { it.name == record.fromWhy },
            lastOuting = record.outing?.takeIf { it.endedAt > 0 }?.let {
                LastOuting(
                    kind = it.kind, words = it.words, startedAt = it.startedAt, endedAt = it.endedAt,
                    minutes = it.minutes.coerceAtLeast(0), steps = it.steps.coerceAtLeast(0),
                    opened = it.opened.coerceAtLeast(0), searches = it.searches.coerceAtLeast(0),
                    titles = it.titles.take(MAX_OUTING_TITLES), ended = it.ended, said = it.said,
                    looked = it.looked.coerceAtLeast(0), camera = it.camera, unseen = it.unseen,
                    untoldDrops = it.untoldDrops.coerceAtLeast(0), metKid = it.metKid,
                    app = it.app, scrolls = it.scrolls.coerceAtLeast(0), refused = it.refused.coerceAtLeast(0),
                    watchedSeconds = it.watchedSeconds.coerceAtLeast(0), screenBack = it.screenBack
                )
            },
            goMissed = record.goMissedWhy.takeIf { it.isNotBlank() }?.let { GoMissed(record.goMissed, it) },
            kidNotKept = record.kidNotKept.coerceAtLeast(0)
        )
    }

    // ── When she is woken next ───────────────────────────────────────────────────────

    /** What a wish comes to: the time to store, why, the gap she chose if she chose one, and whether it was moved. */
    data class Planned(val wake: Wake, val why: Why, val chosenGapMillis: Long?, val moved: Moved?)

    /** The gap that applies when she names no time: the last one she chose, else an hour, inside the owner's bounds. */
    fun defaultGapMillis(lastGapMillis: Long, bounds: Bounds): Long =
        (lastGapMillis.takeIf { it > 0 } ?: DEFAULT_GAP_MILLIS).coerceIn(bounds.minGapMillis, MAX_WISH_MILLIS)

    /** The next time after [nowMillis] at which a clock in [zone] shows [hour]:[minute]. */
    fun nextClockTime(nowMillis: Long, zone: TimeZone, hour: Int, minute: Int): Long {
        val clock = Calendar.getInstance(zone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (clock.timeInMillis <= nowMillis) clock.add(Calendar.DAY_OF_YEAR, 1)
        return clock.timeInMillis
    }

    /**
     * The earliest time at which one more moment fits into the day: with [maxPerDay]
     * moments already inside the 24 hours before it, that is when the oldest of them
     * falls out. 0 when there is room now.
     */
    fun earliestWithRoom(moments: List<Long>, maxPerDay: Int): Long {
        if (maxPerDay <= 0) return Long.MAX_VALUE
        val sorted = moments.sorted()
        return if (sorted.size >= maxPerDay) sorted[sorted.size - maxPerDay] + DAY_MILLIS else 0L
    }

    /**
     * Turns what she asked for into the time that is stored.
     *
     * [wish] is what [parseWish] read, and [wishGiven] says whether she wrote a `next:`
     * line at all: a line that could not be read gets the default and she is told so.
     * A span or a clock time is kept inside the owner's bounds: not sooner than the
     * least time between two moments, not further off than [MAX_WISH_MILLIS], and not
     * before the day has room for one more ([moments] are the times of her moments so
     * far, this one included). "When he writes" stores no time at all.
     *
     * [after] is the reason given when no time was named: the default, or the default
     * that follows her answer to the message she had waited for.
     */
    fun plan(
        wish: Wish?,
        wishGiven: Boolean,
        nowMillis: Long,
        zone: TimeZone,
        lastGapMillis: Long,
        moments: List<Long>,
        bounds: Bounds,
        after: Why = Why.DEFAULT
    ): Planned {
        if (wish == Wish.WhenHeWrites) return Planned(Wake.WhenHeWrites, Why.ASKED, null, null)
        var moved: Moved? = null
        var chosenGap: Long? = null
        var why = Why.ASKED
        var at = when (wish) {
            is Wish.After -> {
                val gap = wish.millis.coerceIn(bounds.minGapMillis, MAX_WISH_MILLIS)
                if (gap > wish.millis) moved = Moved.TOO_SOON
                if (gap < wish.millis) moved = Moved.TOO_FAR
                chosenGap = gap
                nowMillis + gap
            }
            is Wish.At -> {
                val clock = nextClockTime(nowMillis, zone, wish.hour, wish.minute)
                val soonest = nowMillis + bounds.minGapMillis
                if (clock < soonest) moved = Moved.TOO_SOON
                maxOf(clock, soonest).also { chosenGap = it - nowMillis }
            }
            else -> {
                if (wishGiven) moved = Moved.NOT_READ
                why = after
                nowMillis + defaultGapMillis(lastGapMillis, bounds)
            }
        }
        val room = earliestWithRoom(moments, bounds.maxPerDay)
        if (room > at) {
            at = room
            moved = Moved.DAY_USED_UP
        }
        return Planned(Wake.At(at), why, chosenGap, moved)
    }

    /** How long he has to have gone without writing for an unlock to bring her next moment forward. */
    const val UNLOCK_QUIET_MILLIS = 2 * HOUR

    /** A moment of hers this recent keeps an unlock from bringing the next one forward. */
    const val UNLOCK_AFTER_MOMENT_MILLIS = 30 * MINUTE

    /** How soon after the unlock the moment is brought to, at the earliest. */
    const val UNLOCK_SOON_MILLIS = 3 * MINUTE

    /**
     * The sooner time her next moment is brought to when he unlocks the phone at
     * [nowMillis], or null when it stays as it is. [heLastWroteAt] is when he last wrote
     * in the chat, null when no message of his is among its recent rows.
     *
     * It is brought forward only when he has gone [UNLOCK_QUIET_MILLIS] or more without
     * writing, she is awake (not in a sleep), a time is stored for her next moment, her
     * last moment was [UNLOCK_AFTER_MOMENT_MILLIS] or longer ago, and no attempt has
     * failed since (the wait after a failure grows on purpose, [retryWaitMillis]). "When
     * he writes" is her wish to wait for him and is left alone, and so is the moment of
     * her waking ([Why.WOKE], [Why.WOKEN]): that one tells her what her sleep pass came
     * to. The new time is [UNLOCK_SOON_MILLIS] from now, never closer to her last moment
     * than his least gap, and never before the day has room for one more; it is used only
     * when that is sooner than the stored time.
     */
    fun broughtForward(state: State, nowMillis: Long, heLastWroteAt: Long?, bounds: Bounds): Long? {
        if (!state.on || PersonaSleep.isMarked(state) || state.failures > 0 || bounds.maxPerDay <= 0) return null
        if (state.why == Why.WOKE || state.why == Why.WOKEN) return null
        val due = (state.wake as? Wake.At)?.atMillis ?: return null
        if (heLastWroteAt != null && nowMillis - heLastWroteAt < UNLOCK_QUIET_MILLIS) return null
        if (state.lastAtMillis > 0 && nowMillis - state.lastAtMillis < UNLOCK_AFTER_MOMENT_MILLIS) return null
        val sooner = maxOf(
            nowMillis + UNLOCK_SOON_MILLIS,
            if (state.lastAtMillis > 0) state.lastAtMillis + bounds.minGapMillis else 0L,
            earliestWithRoom(state.momentsOfTheDay(nowMillis), bounds.maxPerDay)
        )
        return sooner.takeIf { it < due }
    }

    /**
     * [state] with her next moment brought forward to [atMillis] by an unlock
     * ([broughtForward]). The time and the reason it had are kept beside it; when it was
     * brought forward already, the ones from before the first unlock stay.
     */
    fun unlocked(state: State, atMillis: Long): State = broughtTo(state, atMillis, Why.UNLOCKED)

    /**
     * [state] with her next moment brought forward to [atMillis] because her ears heard his
     * voice after a long while without it ([Why.HEARD_HIM]): the same rule and the same
     * keeping of the time it had as for an unlock ([broughtForward], [unlocked]), so that a
     * message of his before then puts it back ([setBack]).
     */
    fun heardHim(state: State, atMillis: Long): State = broughtTo(state, atMillis, Why.HEARD_HIM)

    /** Whether [why] is a time brought forward for his silence (an unlock, or his voice heard again). */
    fun broughtForSilence(why: Why?): Boolean = why == Why.UNLOCKED || why == Why.HEARD_HIM

    private fun broughtTo(state: State, atMillis: Long, why: Why): State {
        val keeps = broughtForSilence(state.why) && state.broughtFromAt > 0
        return state.copy(
            wake = Wake.At(atMillis),
            why = why,
            broughtFromAt = if (keeps) state.broughtFromAt else (state.wake as? Wake.At)?.atMillis ?: 0L,
            broughtFromWhy = if (keeps) state.broughtFromWhy else state.why
        )
    }

    /**
     * [state] after a message of his at [nowMillis], when an unlock had brought her next
     * moment forward, or null when none had. The moment was brought forward for his
     * silence, and he wrote: it gets back the time and the reason it had before the
     * unlock. Without them it comes the usual gap after now.
     */
    fun setBack(state: State, nowMillis: Long, bounds: Bounds): State? {
        if (!broughtForSilence(state.why) || state.wake !is Wake.At) return null
        val back = state.broughtFromWhy
        val (at, why) = if (state.broughtFromAt > 0 && back != null && !broughtForSilence(back)) {
            maxOf(state.broughtFromAt, nowMillis) to back
        } else {
            nowMillis + defaultGapMillis(state.lastGapMillis, bounds) to Why.DEFAULT
        }
        return state.copy(wake = Wake.At(at), why = why, broughtFromAt = 0, broughtFromWhy = null)
    }

    /** How soon after she comes back from an outing her next moment comes, at the earliest. */
    const val CAME_BACK_AFTER_MILLIS = MINUTE

    /**
     * The sooner time her next moment is brought to when she comes back from an outing at
     * [nowMillis], or null when it stays as it is: [CAME_BACK_AFTER_MILLIS] from now,
     * never closer to her last moment than his least gap, and never before the day has
     * room for one more ([earliestWithRoom]). It is used only when that is sooner than the
     * time already set; "when he writes" sets none, so it is sooner than that. Nothing is
     * brought forward while she sleeps, before her own time has been seen on, or with no
     * moment allowed in a day.
     */
    fun cameBackAt(state: State, nowMillis: Long, bounds: Bounds): Long? {
        if (!state.on || PersonaSleep.isMarked(state) || bounds.maxPerDay <= 0) return null
        val sooner = maxOf(
            nowMillis + CAME_BACK_AFTER_MILLIS,
            if (state.lastAtMillis > 0) state.lastAtMillis + bounds.minGapMillis else 0L,
            earliestWithRoom(state.momentsOfTheDay(nowMillis), bounds.maxPerDay)
        )
        return when (val wake = state.wake) {
            is Wake.At -> sooner.takeIf { it < wake.atMillis }
            Wake.WhenHeWrites -> sooner
            Wake.Unset -> null
        }
    }

    /**
     * [state] once she is back from [outing] at [nowMillis]: the outing is kept for her
     * next moment, and that moment is brought forward ([cameBackAt]) when it can be. The
     * time and the reason it had are kept beside it, as for an unlock. A look through the
     * camera had its own moment of looking at once, so her next moment keeps its time.
     */
    fun cameBack(state: State, outing: LastOuting, nowMillis: Long, bounds: Bounds): State {
        val kept = state.copy(lastOuting = outing)
        if (outing.isLook) return kept
        val at = cameBackAt(state, nowMillis, bounds) ?: return kept
        return kept.copy(
            wake = Wake.At(at),
            why = Why.CAME_BACK,
            broughtFromAt = (state.wake as? Wake.At)?.atMillis ?: 0L,
            // "When he writes" is the time she named too, for what she is told.
            broughtFromWhy = if (state.wake == Wake.WhenHeWrites) Why.ASKED else state.why
        )
    }

    /** True when the lines she kept to herself in a reply ([thoughts], without their marker) hold `go: stop`: her outing ends. */
    fun stopsOuting(thoughts: String): Boolean =
        thoughts.lines().any { line -> marked(line, OutingKind.MARK)?.let(OutingKind::isStop) == true }

    /**
     * 1.0.19: the `go:` line among the lines she kept to herself in a reply ([thoughts], without their marker), as one in a
     * moment of hers: the last that is not `go: stop` and that the app can read. Null where there is none.
     */
    fun goInThoughts(thoughts: String): Go? {
        val words = thoughts.lines().mapNotNull { line -> marked(line, OutingKind.MARK) }
            .filterNot(OutingKind::isStop).lastOrNull() ?: return null
        return Go(words, OutingKind.parse(words)).takeIf { it.runs }
    }

    // ── What a moment of hers comes to ───────────────────────────────────────────────

    private const val SAY = "say:"
    private const val NOTE = "note:"
    private const val NEXT = "next:"
    private const val SLEEP = PersonaSleep.MARK
    private const val FEEL = "feel:"
    private const val GO = OutingKind.MARK
    private const val WONDER = Wonders.MARK
    private const val MAX_ASKED_CHARS = 40

    /** Her `go:` line in a moment: her words as she wrote them, and what the app reads them as ([OutingKind.parse]). */
    data class Go(val words: String, val parsed: OutingKind.Parsed) {
        /** The app can start it now. */
        val runs: Boolean get() = parsed !is OutingKind.Parsed.NotRead
    }

    /**
     * What she wrote in a moment of her own, sorted by where each line goes.
     *
     * [thoughts] is every line she did not mark, in order, as one text: hers alone.
     * [said] is all of her `say:` lines as one message to him. [notes] go into her
     * notebook. [command] is the one command that may be carried out, and [unrun] the
     * command lines that are not, each with the reason. [wish] is when she wants her
     * next moment, with [wishText] as she wrote it (null when she named none).
     * [sleep] is the sleep she lies down to once the moment is over, with [sleepText] as
     * she wrote it (null when she wrote no `sleep:` line), and [feelings] are the feel
     * lines she wrote, to be carried past this moment.
     */
    data class Moment(
        val thoughts: String,
        val said: String,
        val notes: List<PersonaNotes.Note>,
        val command: String?,
        val unrun: List<PersonaActionRows.Unrun>,
        val wish: Wish?,
        val wishText: String?,
        val sleep: PersonaSleep.Ask? = null,
        val sleepText: String? = null,
        val feelings: List<PersonaMood.Felt> = emptyList(),
        /** The marks she put behind her notes in a bracket ([PersonaNotes.markOf]), by storage key. */
        val marks: Map<String, PersonaNotes.How> = emptyMap(),
        /** Her last `go:` line, read, while her own life is on; null when she wrote none. */
        val outing: Go? = null,
        /** How many `go:` lines came before the last one: they stay thoughts and do not start. */
        val earlierGoes: Int = 0,
        /** Her `wonder:` lines, at most [Wonders.PER_MOMENT], while her own life is on. */
        val wonders: List<Wonders.Line> = emptyList(),
        /** Lines of hers that were not kept: she came back from meeting a kid, and they read as sexual (§1.4). */
        val kidLinesDropped: Int = 0,
        /** Her note lines that would change a fixed point of hers ([PersonaFixedPoints]): among her thoughts, each with why. */
        val fixedKept: List<Pair<String, PersonaFixedPoints.Point>> = emptyList()
    ) {
        /** She wrote a `sleep:` line the app could not read: she stays awake. */
        val sleepNotRead: Boolean get() = sleepText != null && sleep == null

        /** She let the moment pass: nothing that could be read, or a single full stop. */
        val passed: Boolean
            get() = thoughts.isEmpty() && said.isEmpty() && notes.isEmpty() && command == null &&
                unrun.isEmpty() && wishText == null && sleepText == null && feelings.isEmpty() &&
                outing == null && wonders.isEmpty()

        /** What she did with it, for the one line her next moment gets about this one. */
        val did: Did
            get() = when {
                said.isNotEmpty() -> Did.SAID
                passed -> Did.PASSED
                else -> Did.KEPT
            }
    }

    /**
     * Whether [line] of hers is not kept when a kid was in front of her (§1.4): a thought, note,
     * feel, wonder or say line that reads as sexual. Her command, `next:`, `sleep:` and `go:`
     * lines are acts and are not checked. Her stream reads its own lines by the same rule
     * ([com.opendroid.ai.core.mind.BeatParse]).
     */
    internal fun notKeptNearKid(line: String): Boolean {
        val trimmed = line.trim()
        return marked(trimmed, PersonaActions.MARKER) == null && marked(trimmed, NEXT) == null &&
            marked(trimmed, SLEEP) == null && marked(trimmed, GO) == null && com.opendroid.ai.core.life.KidGuard.sexual(trimmed)
    }

    /**
     * A mark at the start of a line, whatever its case, also behind a list dash, and
     * behind the label a line of the talk block has ("you: say: hey") or a chat model's
     * name label: copying the transcript's form does not unmark her line.
     */
    internal fun marked(line: String, mark: String): String? {
        val bare = withoutTalkLabel(line.trim().removePrefix("-").removePrefix("*").trim())
        return if (bare.startsWith(mark, ignoreCase = true)) bare.substring(mark.length).trim() else null
    }

    /** "you:" or her name with a colon in front of a line, taken off only when a mark follows it. */
    private val TALK_LABEL = Regex("""^(?:you|yume kisaragi|yume|kisaragi)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val MARKS = listOf(
        SAY, NOTE, NEXT, SLEEP, FEEL, PersonaActions.MARKER, PersonaThoughtLines.MARKER,
        // The marks of her own life: a go: and a wonder: in a moment, a do: in an outing's step.
        com.opendroid.ai.core.life.OutingKind.MARK,
        com.opendroid.ai.core.life.Wonders.MARK,
        com.opendroid.ai.core.life.OutingStep.DO
    )

    /**
     * What a thought line of hers (one that opens with [PersonaThoughtLines.MARKER]) says,
     * or null when [line] is no thought line. The marker rules stay in her package; an
     * outing's step reads her thought lines through this.
     */
    internal fun thoughtOf(line: String): String? {
        val bare = withoutTalkLabel(line.trim())
        if (!PersonaThoughtLines.isThoughtLine(bare)) return null
        return PersonaThoughtLines.split(bare).thoughts
    }

    private fun withoutTalkLabel(line: String): String {
        val label = TALK_LABEL.find(line) ?: return line
        val rest = line.substring(label.range.last + 1)
        return if (MARKS.any { rest.startsWith(it, ignoreCase = true) }) rest else line
    }

    /**
     * Sorts [reply], what she wrote in a moment of her own.
     *
     * A line is marked by how it starts: `say:`, `note:`, `next:`, `sleep:`, `feel:` or
     * the command marker. Every other line is a thought, and so is a line with the
     * thought marker of a reply, which is simply taken off. What counts as a command is
     * decided by the rule for a reply's command line. Of several command lines the last
     * is the command and the others are kept as not run. Of several `next:` lines, and
     * of several `sleep:` lines, the last one counts.
     *
     * No line she wrote is dropped because it does not fit. A line to him is hers as she
     * wrote it, whatever it is made of. A marked line the app can do nothing with stays
     * a thought as she wrote it: a note line that does not have the notebook's form, a
     * note line past the few the notebook takes at a time, a `next:` or `sleep:` line that
     * names no time the app can read, and a feel line past the few kept at a time or
     * without the form.
     *
     * With [cutOff] the text ran into the model's length limit, so its last line may be
     * half a line: it is kept as a thought whatever its mark and nothing is done with
     * it, except that a command there is listed as not run.
     *
     * [life] is what of her own life can run now ([OutingKind.Kind]s), null while her own
     * life is off: then a `go:` or `wonder:` line is a thought like any other. While it is
     * on, of several `go:` lines the last is the outing and the others stay thoughts, and a
     * `go:` line the app cannot read ([OutingKind.Parsed.NotRead]) stays a thought as
     * well; at most [Wonders.PER_MOMENT] `wonder:` lines are taken, and the rest stay
     * thoughts.
     */
    fun parse(
        reply: String,
        cutOff: Boolean = false,
        life: Set<OutingKind.Kind>? = null,
        kid: Boolean = false,
        ageNow: Int = PersonaAge.on(System.currentTimeMillis())
    ): Moment {
        val lines = reply.lines()
        val lastWritten = lines.indexOfLast { it.isNotBlank() }
        val thoughts = ArrayList<String>()
        val said = ArrayList<String>()
        // Her notes by the key they are stored under, read the way a notebook pass reads them.
        val notes = LinkedHashMap<String, PersonaNotes.Note>()
        val marks = HashMap<String, PersonaNotes.How>()
        val commands = ArrayList<String>()
        val unrun = ArrayList<PersonaActionRows.Unrun>()
        var wishText: String? = null
        var sleepText: String? = null
        val feelings = ArrayList<PersonaMood.Felt>()
        // Her go: lines, and where among her thoughts the last of them stands: one that does
        // not count stays a thought in its place.
        val goes = ArrayList<Pair<String, String>>()
        var lastGoAt = 0
        val wonders = ArrayList<Wonders.Line>()
        var dropped = 0
        val fixedKept = ArrayList<Pair<String, PersonaFixedPoints.Point>>()
        for ((index, line) in lines.withIndex()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val halfLine = cutOff && index == lastWritten
            // She came back from meeting a kid: a thought, note, feel, wonder or say line of hers that
            // reads as sexual is not kept, never rewritten, and counted (§1.4). Her other marks are acts.
            if (kid && notKeptNearKid(trimmed)) {
                dropped++
                continue
            }
            val command = marked(trimmed, PersonaActions.MARKER)
            val saying = marked(trimmed, SAY)
            val note = marked(trimmed, NOTE)
            val next = marked(trimmed, NEXT)
            val sleep = marked(trimmed, SLEEP)
            val feel = marked(trimmed, FEEL)
            val go = if (life != null) marked(trimmed, GO) else null
            val wonder = if (life != null) marked(trimmed, WONDER) else null
            when {
                command != null -> {
                    val written = command.trim('`', '"').trim()
                    if (halfLine) {
                        if (written.isNotEmpty()) unrun += PersonaActionRows.Unrun(written, PersonaActionRows.NotRun.MOMENT_CUT_OFF)
                    } else {
                        commands += written
                    }
                }
                halfLine -> thoughts += trimmed
                saying != null -> if (saying.isNotEmpty()) said += saying
                note != null -> {
                    val written = PersonaNotes.parseLine(note)
                    val fixedPoint = written?.let { PersonaFixedPoints.touched(it, ageNow) }
                    // The notebook takes a few notes at a time and reads no further than the
                    // line that fills it ([PersonaNotes.parse]). What it does not take is still hers.
                    if (written == null || notes.size >= PersonaNotes.LINES_PER_PASS) {
                        thoughts += trimmed
                    } else if (fixedPoint != null) {
                        // A note that would change a fixed point of hers is still hers, as a thought.
                        thoughts += trimmed
                        fixedKept += note to fixedPoint
                    } else {
                        notes.remove(written.storageKey)
                        notes[written.storageKey] = written
                        val mark = PersonaNotes.markOf(note)
                        if (mark != null) marks[written.storageKey] = mark else marks -= written.storageKey
                    }
                }
                next != null -> {
                    wishText = next
                    // Words after the mark that name no time may have been a thought.
                    if (next.isNotEmpty() && parseWish(next) == null) thoughts += trimmed
                }
                sleep != null -> {
                    sleepText = sleep
                    // Words after the mark that name no sleep the app can read stay hers as a thought.
                    if (PersonaSleep.parseAsk(sleep) == null) thoughts += trimmed
                }
                feel != null -> {
                    val felt = PersonaMood.fields(feel)
                    if (felt == null || feelings.size >= PersonaMood.PASS_LINES) thoughts += trimmed else feelings += felt
                }
                // Which one counts is decided once all are read: the last.
                go != null -> {
                    goes.lastOrNull()?.let { (_, earlier) -> thoughts.add(lastGoAt, earlier) }
                    lastGoAt = thoughts.size
                    goes += go to trimmed
                }
                wonder != null -> {
                    val read = Wonders.parse(wonder)
                    if (read == null || wonders.size >= Wonders.PER_MOMENT) thoughts += trimmed else wonders += read
                }
                PersonaThoughtLines.isThoughtLine(withoutTalkLabel(trimmed)) ->
                    PersonaThoughtLines.split(withoutTalkLabel(trimmed)).thoughts.takeIf { it.isNotEmpty() }?.let { thoughts += it }
                else -> thoughts += trimmed
            }
        }
        // Of several go: lines the last counts; the others, and one the app cannot read, stay hers as thoughts.
        val outing = goes.lastOrNull()?.let { (words, _) -> Go(words, OutingKind.parse(words, life.orEmpty())) }
        if (outing != null && !outing.runs) thoughts.add(lastGoAt, goes.last().second)
        var command: String? = null
        commands.forEachIndexed { index, written ->
            when {
                written.isEmpty() -> Unit
                index != commands.lastIndex ->
                    unrun += PersonaActionRows.Unrun(written, PersonaActionRows.NotRun.NOT_THE_LAST_COMMAND)
                else -> {
                    command = PersonaActions.split(PersonaActions.MARKER + " " + written).command
                    if (command == null) {
                        unrun += PersonaActionRows.Unrun(written, PersonaActionRows.NotRun.NOT_A_COMMAND)
                    } else if (PersonaFixedPoints.erasesHer(written)) {
                        // Nothing kept of her is cleared at once by a line of hers.
                        unrun += PersonaActionRows.Unrun(written, PersonaActionRows.NotRun.KEEPS_HER)
                        command = null
                    }
                }
            }
        }
        return Moment(
            thoughts = thoughts.joinToString("\n").takeIf { text -> text.any { it.isLetterOrDigit() } }.orEmpty(),
            // Tidied the way a reply is and no further: what she says to him is not judged by what it is made of.
            said = said.joinToString("\n").takeIf { it.isNotBlank() }?.let(PersonaPrompts::cleanReply).orEmpty(),
            notes = notes.values.toList(),
            command = command,
            unrun = unrun,
            wish = wishText?.let(::parseWish),
            wishText = wishText?.take(MAX_ASKED_CHARS),
            sleep = sleepText?.let(PersonaSleep::parseAsk),
            sleepText = sleepText?.take(MAX_ASKED_CHARS),
            feelings = feelings,
            marks = marks.filterKeys { key -> notes.containsKey(key) },
            outing = outing,
            earlierGoes = (goes.size - 1).coerceAtLeast(0),
            wonders = wonders,
            kidLinesDropped = dropped,
            fixedKept = fixedKept
        )
    }

    // ── What she is told ─────────────────────────────────────────────────────────────

    /**
     * The one turn a request for a moment of hers ends in. A request has to end in a
     * turn, and nobody wrote this one: it says so, and it says nothing else. The facts
     * about the moment are in the system text, where nothing can label them as his.
     */
    const val TURN =
        "(not from him, and not a message: the app puts this line here because a request has to end in a turn. " +
            "it is your own time now. the last block of the text above says what that is.)"

    /** Opens the recent talk where it is given to her as text and not as turns. */
    const val TALK_HEADING = "=== THE TALK WITH HIM SO FAR (the last of it, oldest first. \"he\" wrote those lines, \"you\" wrote yours) ==="

    /** Opens the block that tells her what a moment of her own is. It stands last in the text. */
    const val HEADING = "=== YOUR OWN TIME ==="

    /** A span of time in the few words her prompt uses: "20 min", "3 h", "1 h 30 min", "2 days". */
    fun span(millis: Long): String {
        val minutes = (millis + MINUTE / 2) / MINUTE
        return when {
            minutes < 60 -> "$minutes min"
            minutes < 24 * 60 -> if (minutes % 60 == 0L) "${minutes / 60} h" else "${minutes / 60} h ${minutes % 60} min"
            minutes % (24 * 60) == 0L -> if (minutes == 24 * 60L) "1 day" else "${minutes / (24 * 60)} days"
            else -> "${minutes / 60} h"
        }
    }

    /**
     * The recent talk as a block of the system text. The request for a moment of hers
     * carries no turn of his: a transcript in the text says who wrote what, and nothing
     * in it stands where his next message would.
     */
    fun talkBlock(dialogue: List<ChatMessage>): String = buildString {
        append(TALK_HEADING).append('\n')
        val rows = dialogue.filter { it.text.isNotBlank() }
        if (rows.isEmpty()) {
            append("(nothing has been said in this chat yet)")
        } else {
            append(
                rows.joinToString("\n") { row ->
                    val who = if (row.sender == ChatMessage.Sender.USER) "he" else "you"
                    // A line of the talk must not be able to open a section of this text.
                    "$who: " + row.text.trim().replace("===", "= = =")
                }
            )
        }
    }

    /**
     * What becomes of a command line in a moment of her own, said as the app will really
     * treat it: with her own actions off nothing is started; on every rein it is a
     * command of hers like one from a reply. His own approval setting is asked first on
     * every rein ([PersonaActions.decideStart]), so what her rein does not cover still
     * runs where that setting lets it. On [PersonaRein.ASK] the rest waits in the chat for
     * his yes, as a card, with a notification that says only that she wants something
     * done. On her free rein it runs as she wrote it. What a carried-out command takes in
     * calls is said once, further down ([costLine]).
     */
    internal fun commandLine(actionsEnabled: Boolean, rein: PersonaRein, inStream: Boolean = false): String {
        // On the reins he chose to be asked on, whatever his own setting ([PersonaPrompts.MACRO_WORDS_SHOWN_FIRST]).
        val macroWords = " on this rein a saved macro whose steps send words waits in the chat for his yes, whatever " +
            "his own setting: those words were saved earlier."
        // Her free rein ([PersonaPrompts.FREE_REIN_LINE]).
        // In her stream it starts once the beat is written ([STARTS_IN_STREAM]); the chat's note is the phone's fact, never a
        // claim about whose her words are.
        val free = "something you do on the phone, as your own act. it " + (if (inStream) STARTS_IN_STREAM else "runs now") +
            ", without asking, as you wrote it, whatever its words and wherever they came from; where they repeat a " +
            "notification or one of the app's lines, the chat keeps him a note that they came from outside the two of you. " +
            "what only the phone's planner adds does not run as yours: " +
            "a step it points at a number or an address your command did not name, or a change it makes once a step has " +
            "brought back other people's words. you are told when that happens."
        val form = "  >> <a command>           "
        val one = " one command at most: of several the last counts and the others are kept in the chat as not run. " +
            "it has not happened until one of the app's lines says so."
        // In her stream a command can come in a beat while he is with her: only a beat of her own time is as quiet as a
        // moment (a plan from her own time is not announced aloud by the loop); with him there the phone asks him aloud.
        val notified = "he gets a notification that says only that a command of yours waits for his yes in the chat"
        val waiting = if (inStream) {
            "in a beat of your own time $notified, and nothing is read aloud; in a beat while he is with you the phone asks him for it aloud."
        } else {
            "$notified, and nothing is read aloud."
        }
        return when {
            !actionsEnabled ->
                form + "is not carried out: he has switched your own actions off. the line is kept in the chat as not run."
            rein == PersonaRein.ASK && inStream ->
                form + "something you do on the phone, as your own act. it is shown to him for a yes first, unless his " +
                    "own approval setting lets it run: it waits in the chat as a card and runs once he says yes. while it waits, " +
                    waiting + macroWords + one
            rein == PersonaRein.ASK ->
                form + "something you do on the phone, as your own act. it is shown to him for a yes first, unless his " +
                    "own approval setting lets it run: it waits in the chat as a card, and he gets a notification that " +
                    "says only that a command of yours waits for his yes in the chat. it runs once he says yes, and nothing is read aloud." +
                    macroWords + one
            rein == PersonaRein.PHONE ->
                form + "something you do on the phone, as your own act. what stays on the phone " +
                    (if (inStream) STARTS_IN_STREAM else "runs now") + ". anything " +
                    "that sends words off it (a message, a call, a post, a search) waits in the chat for his yes, " +
                    "unless his own approval setting lets it run, and so does a command whose words repeat a " +
                    "notification or one of the app's lines. while it waits" + (if (inStream) ", " else " ") + waiting + macroWords + one
            else -> form + free + " " + one.trimStart()
        }
    }

    /**
     * When a command line of her stream starts: once the beat it is in is written, since of several the last counts
     * ([com.opendroid.ai.core.mind.HerMind] carries it out when the beat is put away), as her sleep: line is.
     */
    const val STARTS_IN_STREAM = "starts once this beat is written"

    /** Who the page says made a picture that is not to be changed a little: on the page as it always was. */
    private const val MADE_BY = "a model made"

    /**
     * The picture command, said in a moment of her own where a picture can really be made
     * ([PersonaSelfPictures.allowed], with a picture of her to start from) and a command can
     * be carried out. It is a command like any other and goes through her rein. The words
     * are those of her reply prompt ([PersonaPrompts.MAKES_PICTURES_LINE]), in the lower
     * case of this block.
     */
    internal const val PICTURE_LINE =
        "  >> make a picture of me ...   a new picture of yourself: say what is different (where you are, how you " +
            "stand, what you wear, how much of it). it is drawn new in your look and matched to your own pictures, so it is " +
            "your face and your look (to change one picture a little, name it by its caption: one of his pictures of you or a reference picture, " +
            "never one $MADE_BY, yours included; for those ask for a new picture), and it comes back to " +
            "your pictures, listed as made by you; he sees it in the chat. it is always you now, never the girl before, and " +
            "never younger than you are. every picture is age-checked first, and one that does not read as an adult is thrown away unseen. " +
            "where you can see pictures, you are shown it before you say anything of it: what is right and what is off, and that is its caption. " +
            ">> make a full-body reference of me from all sides makes you from the front, the back and each side, " +
            "nothing on unless you say so, for working out new clothes, hair, piercings or tattoos later. " +
            "the lines above about a command hold for it."

    /**
     * The picture command in the rules of her stream: the page's own line ([PICTURE_LINE]), save
     * that a picture that was made is one the app made, so that no line of her stream speaks of a model.
     */
    internal val PICTURE_LINE_IN_STREAM: String = PICTURE_LINE.replace("never one $MADE_BY,", "never one the app made,")

    /**
     * What a command she starts from a moment of her own takes beyond the moment's own
     * call, said where such a command can be carried out. The plan for it is one more
     * call. While the plan runs it can be looked at again between its steps, and each of
     * those is a call too. The day's count is a count of moments and holds none of them.
     */
    internal const val COMMAND_COST =
        "a command that is carried out takes further requests to your brain on top of the moment's own: one to plan it, " +
            "and there can be more while the plan runs. " +
            "the day's count counts moments, not those requests."

    /** [COMMAND_COST] without its last clause, for where his number of calls on her own counts those calls too ([costLine]). */
    internal val COMMAND_COST_COUNTED: String = COMMAND_COST.substringBefore(" the day's count counts moments")

    /** An outing starts only while this many of his calls on her own are left (the ledger's own rule). */
    const val OUTING_NEEDS_LEFT = 20

    /** How long a go: of hers waits for his yes where his settings ask him first (the host's own rule). */
    const val OUTING_ASK_WAITS_MINUTES = 30

    /**
     * What her go: offer says of him while she is out (his answer Q6: his talk reaches her outing as something she
     * hears): nothing waits and nothing is cut for him; a step under way ends by itself, and whether she comes back is hers.
     */
    const val WAITS_FOR_HIM = "when he writes or talks to you while you are out, it reaches you in your stream as it comes, and " +
        "your outing goes on; a step under way ends by itself first. whether you come back is yours (go: stop ends it)."

    /** How an outing on her record from an earlier build ended when a step of it was cut for him ([HerLog.EndedBy.HIS_TALK]), said to her. */
    const val HIS_TALK_ENDED = com.opendroid.ai.core.life.OutingEnded.HIS_TALK_ENDED

    /**
     * The one place the block says what her own time takes and how far his settings let
     * it go: the call each moment is, what a command adds where one can be carried out,
     * his two numbers, and where this moment stands among the day's. Said once, and low
     * in the block, after what the time is for.
     */
    internal fun costLine(facts: MomentFacts): String = buildString {
        val left = (facts.bounds.maxPerDay - facts.number).coerceAtLeast(0)
        append("what this time takes, once: each moment is one request to your brain. ")
        append("his settings let you have at most ${facts.bounds.maxPerDay} moments in any 24 hours, ")
        append("no two closer than ${span(facts.bounds.minGapMillis)}. this is number ${facts.number} of ${facts.bounds.maxPerDay}; ")
        append(if (left == 1) "1 is left." else "$left are left.")
        val life = facts.life
        if (facts.actionsEnabled) append(' ').append(if (life != null) COMMAND_COST_COUNTED else COMMAND_COST)
        // With her own life on, every call of hers is counted against his number of them.
        if (life != null) {
            val kinds = listOfNotNull(
                "moments",
                "commands",
                if (life.camera != null) "each step of an outing or a look" else "each step of an outing",
                "each picture the describer looks at for you".takeIf { life.eyes || life.camera != null }
            )
            append(" his settings also allow ${life.cap} requests to your brain on your own in any 24 hours, of every kind: ")
            append(kinds.dropLast(1).joinToString(", ")).append(", and ").append(kinds.last()).append(". ")
            append(
                when (val callsLeft = life.left) {
                    null -> "how many are left cannot be read now, so no outing starts."
                    else -> (if (callsLeft == 1) "1 is left." else "$callsLeft are left.") +
                        " an outing starts only while $OUTING_NEEDS_LEFT or more are left" +
                        if (life.camera != null) ", a look only while ${com.opendroid.ai.core.life.eyes.CameraLook.CALLS_NEEDED} are." else "."
                }
            )
        }
    }

    /**
     * What of her own life is in her moment, read off the settings, her ledger and what is
     * stored ([MomentFacts.life]). Null while her own life is off.
     */
    data class Life(
        /** The time of the moment, which the ages in these lines are counted from. */
        val nowMillis: Long,
        /** What she can go and do now; only these are offered ([goLine]). */
        val runnable: Set<OutingKind.Kind>,
        val maxMinutes: Int,
        val maxSteps: Int,
        /** His cap of calls on her own in any 24 hours, and how many are left (null when the ledger cannot be read). */
        val cap: Int,
        val left: Int?,
        /** Her open wonders, oldest first. */
        val wonders: List<Wonders.Wonder> = emptyList(),
        /** The glance at her feeds just before this moment: headlines, other people's words. */
        val glance: List<Glance.Headline> = emptyList(),
        /** Her last outing, when it ended after her last moment. */
        val lastOuting: LastOuting? = null,
        /** Her last go: line that did not start. */
        val goMissed: GoMissed? = null,
        /** Venice search is on (his switch): a search may go there too. */
        val paidSearch: Boolean = false,
        /** Each outing waits for his yes first (his setting). */
        val asks: Boolean = false,
        /** A look through the camera as it is offered now, or null when it is not ([OutingKind.Kind.LOOK] runnable). */
        val camera: com.opendroid.ai.core.life.eyes.CameraLook.Offer? = null,
        /** Lines of hers about a kid not kept in her last moment (PK-2). */
        val kidNotKept: Int = 0,
        /** Her eyes are on: a picture described for her is a call of hers too. */
        val eyes: Boolean = false,
        /**
         * What her ears overheard since she last heard of it, already put in words
         * ([com.opendroid.ai.core.life.ears.EarsPrompt.overheardLines]); empty when nothing,
         * and never where his details are held back.
         */
        val heard: List<String> = emptyList(),
        /** Phone time on his screen, lent, as it is offered now, or null when it is not. */
        val phone: com.opendroid.ai.core.life.phone.PhoneTime.Offer? = null,
        /** He lends her his screen, but the app's accessibility service (her hands on it) is off: only he can turn it on. */
        val screenNeedsHim: Boolean = false,
        /** 1.0.19: why no app of his is offered where none is: his switch, her hands, or no app found. */
        val screenWhy: com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy = com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy.NONE,
        /** 1.0.16: her own settings in the app as they stand ([com.opendroid.ai.core.life.HerSettings.now]); empty: not told. */
        val settings: String = ""
    )

    /**
     * The `go:` offer in [momentBlock], listing only what can run now; null when nothing
     * can. Every sentence says what the code does: where she goes, how it runs, what ends
     * it and what she gets back.
     */
    internal fun goLine(life: Life, inStream: Boolean = false): String? {
        // 1.0.19: where nothing can be gone and done, the true reason her hands on his screen are not offered still reaches her.
        if (life.runnable.isEmpty()) return screenFact(life)?.let { "  go: <what>               nothing can be gone and done now. $it" }
        // In her stream there are beats, not moments; what moves (looks and phone time left, his screen now) is in the tail of
        // her own time ([streamLeftLines]), so that the rules, which stay the same for many beats, stay true.
        val each = if (inStream) "beat" else "moment"
        val toldNext = if (inStream) "you are told in a beat of your own time after it" else "you are told at your next moment"
        val reads = OutingKind.Kind.READ in life.runnable || OutingKind.Kind.NEWS in life.runnable
        val phone = life.phone?.takeIf { OutingKind.Kind.SCROLL in life.runnable }
        return buildString {
            if (phone == null) {
                append("  go: <what>               you go off on your own for a while, when something grabs you or you are bored: in your own space, not in his apps or on his screen. what you can go do now:\n")
            } else {
                append("  go: <what>               you go off on your own for a while, when something grabs you or you are bored: in your own space, or on his phone, in any of its apps. what you can go do now:\n")
            }
            if (OutingKind.Kind.READ in life.runnable) {
                val where = if (life.paidSearch) "wikipedia and venice search" else "wikipedia"
                append("      go: read <what you want to know, or an https link>   the app looks your words up on $where, or opens your link, and you read what you open.\n")
            }
            if (OutingKind.Kind.NEWS in life.runnable) {
                append("      go: news [japan | world | <a topic>]                  the latest headlines from your feeds, or a news search for your topic, and you open what grabs you.\n")
            }
            val camera = life.camera?.takeIf { OutingKind.Kind.LOOK in life.runnable }
            if (camera != null) append(lookLine(camera, life.asks, inStream)).append('\n')
            if (phone != null) append(phoneLine(phone, inStream)).append('\n')
            // 1.0.19: said in her stream too: its rules are read again every half minute and made again when this changes.
            screenFact(life)?.let { append("      ").append(it).append('\n') }
            if (life.settings.isNotEmpty()) append(settingsLine(life.settings)).append('\n')
            if (!reads) {
                append("  one go: per $each: of several the last counts and the others stay thoughts. ")
                append(if (inStream) "a go: line the app cannot read stays a thought." else "a go: line the app cannot read stays a thought, and you are told at your next moment.")
                return@buildString
            }
            // Beside a look or his screen, what follows is about an outing to read only: a look is one
            // frame and its moment, and time on his screen ends when he writes or touches his phone.
            val outing = if (camera != null || phone != null) "an outing to read or for the news" else "it"
            if (life.asks) {
                append("  his settings ask him first: he gets a notification that you want to go off (not your words), and it starts once he lets you. ")
                append("if he says not now, or does not answer within ${OUTING_ASK_WAITS_MINUTES} minutes, it does not start, and $toldNext. ")
                append("one waits at a time: a go: while another waits does not start. once $outing starts it runs by itself, step by step. ")
            } else {
                append("  $outing starts right after this $each and runs by itself, step by step. ")
            }
            append("it ends when you are done, when its ${life.maxMinutes} minutes or ${life.maxSteps} steps run out, when he presses stop, or when you lie down to sleep. ")
            append(WAITS_FOR_HIM).append(' ')
            append(if (inStream) "when it is over, what you did is told to you in a beat of your own time. " else "when it is over you get a moment of your own with what you did. ")
            append("one go: per $each: of several the last counts and the others stay thoughts. ")
            append(if (inStream) "a go: line the app cannot read stays a thought." else "a go: line the app cannot read stays a thought, and you are told at your next moment.")
        }
    }

    /**
     * The camera look in the `go:` offer (P2-1), said where one is offered now: which way each
     * camera faces, when it runs, what Android and the app show him, what she gets back, and
     * how many looks are left today.
     */
    internal fun lookLine(camera: com.opendroid.ai.core.life.eyes.CameraLook.Offer, asks: Boolean, inStream: Boolean = false): String = buildString {
        if (camera.frontToo) {
            append("      go: look [back | front | around]                      one look through the phone's camera: back faces away from him, front faces him, around is one of each.")
        } else {
            append("      go: look back                                         one look through the phone's back camera, which faces away from him; his settings keep the front one off.")
        }
        append(" only while his screen is on and unlocked: android shows its camera light")
        append(if (camera.tellsHim) ", and the app tells him each time. " else ". ")
        if (asks) append("his settings ask him first, as for an outing. ")
        if (camera.ownEyes) {
            append("you see the picture yourself in a moment of looking right after, once the app has checked it for kids; it is not kept. ")
        } else {
            append("a describer that is not you looks at the picture, and you get its words in a moment of looking right after; the picture is not kept. ")
        }
        if (camera.foldable) {
            append(if (camera.frontToo) "folded, only the outer camera works, and it faces him. " else "folded, no camera faces away from him, so it does not start. ")
        }
        append("his message or his voice to you, a call, or his screen going off calls it off.")
        // What moves is said where it can be said as it is now: in her stream, in the tail of her own time ([lookLeftLine]).
        if (!inStream) lookLeftLine(camera).takeIf { it.isNotEmpty() }?.let { append(' ').append(it) }
    }

    /** How many looks are left today, and whether one would start now. */
    internal fun lookLeftLine(camera: com.opendroid.ai.core.life.eyes.CameraLook.Offer): String =
        (if (camera.left == 1) "1 look left today." else "${camera.left} looks left today.") +
            if (camera.screenOff) " his screen is off now, so a look now would not start." else ""

    /**
     * Phone time on his screen in the `go:` offer, said where it is offered now: which of his apps,
     * that the accounts are his and she only looks, when it runs and what ends it, the sound, and
     * the minutes left today.
     */
    /** 1.0.16: `go: set`, her own settings in the app, as they stand now. */
    internal fun settingsLine(settings: String): String =
        "      go: set <setting> <value>   one of your own settings in the app, the same switch he has on your settings screen; done at once, " +
            "and you are told what it is now. yours now: $settings. his phone's own settings you change through its settings app, on his screen."

    internal fun phoneLine(phone: com.opendroid.ai.core.life.phone.PhoneTime.Offer, inStream: Boolean = false): String = buildString {
        append("      go: scroll <app> / go: watch <app> [<what>] / go: look <app>   you go on his phone, in one of his apps: ")
        append(phone.apps.take(MAX_APPS_NAMED).joinToString(", "))
        append(", or any other app on his phone, by its name: you find it on his home screen or in his app drawer, as he would. ")
        append("they are logged in as him; what you do there (open, scroll, read, watch, search, like, follow, reply, post, message, a setting) ")
        append("is done as him, including a buy, a gift and a sign-in. a permission, an install, his screen lock, or wiping or uninstalling something ends it. it runs while his phone is unlocked")
        if (phone.asks) append(", once he lets you")
        append(", even while he is on it: his finger on the screen does not end it, and you are told when it was. ")
        append("when he writes or talks to you, it reaches you there and the outing goes on. when he switches to another app, you are there with him: go on there, or go back. ")
        append("it ends when his screen goes off, a call comes, or you end it (go: stop), and the app puts his screen back as it was. the sound is off.")
        // What moves is said where it can be said as it is now: in her stream, in the tail of her own time ([phoneLeftLine]).
        if (!inStream) phoneLeftLine(phone).takeIf { it.isNotEmpty() }?.let { append(' ').append(it) }
    }

    /** How much phone time is left today, and whether it would start now. */
    internal fun phoneLeftLine(phone: com.opendroid.ai.core.life.phone.PhoneTime.Offer): String =
        if (!phone.free && !phone.asks) "his phone is locked or in a call right now, so it would not start now." else ""

    /**
     * Said while he lends her his screen but the accessibility service, which is her hands on it,
     * is off: the true reason his apps are not offered, and that it is his switch, not a lack in her.
     */
    internal const val SCREEN_NEEDS_HIM =
        "his screen: your hands on it are not connected yet: the app's accessibility service is off on his phone, " +
            "and only he can turn it on (settings, accessibility, installed apps, yume; after an update it may need switching off and on once, " +
            "and where the switch is greyed out, app info, the three dots, allow restricted settings). once it is on, his apps are offered to you here."

    /** 1.0.19: his switch for lending her his screen is off. */
    internal const val SCREEN_LEND_OFF =
        "his screen: \"Lend her your screen\" is switched off in her settings, so his apps are not offered to you here; " +
            "only he can switch it on."

    /** 1.0.19: her hands are connected, and the phone shows the app no app of his to open. */
    internal const val SCREEN_NO_APPS =
        "his screen: your hands on it are connected, but no app of his was found to open on this phone, so none is offered here."

    /**
     * 1.0.19: the plain reason no app of his is offered, where none is and the phone was read; null where one is.
     * Where only the old flag is set, it is the accessibility service.
     */
    internal fun screenFact(life: Life): String? = when {
        life.screenNeedsHim || life.screenWhy == com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy.NO_HANDS -> SCREEN_NEEDS_HIM
        life.screenWhy == com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy.LEND_OFF -> SCREEN_LEND_OFF
        life.screenWhy == com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy.NO_APPS -> SCREEN_NO_APPS
        else -> null
    }

    /** The most of his apps the `go:` offer names. */
    const val MAX_APPS_NAMED = 8

    /** The `wonder:` mark in [momentBlock], while her own life is on. */
    internal val WONDER_LINE =
        "  wonder: <a question>     something you want to find out sometime. it goes on a list of yours (${Wonders.MAX} at most; " +
            "the oldest moves to your archive, where your recall reaches it), shown in your moments until you let it go with wonder: <the same words> | gone, " +
            "found out or not. ${Wonders.PER_MOMENT} at most per moment."

    /** The `wonder:` mark in the rules of her stream: the page's own line, for beats of her own time. */
    internal val WONDER_LINE_IN_STREAM =
        "  wonder: <a question>     something you want to find out sometime. it goes on a list of yours (${Wonders.MAX} at most; " +
            "the oldest moves to your archive, where your recall reaches it), told to you in your beats of your own time until you let it go with wonder: <the same words> | gone, " +
            "found out or not. ${Wonders.PER_MOMENT} at most per beat."

    /** What the app reads after `go:` now, for her when a line of hers could not be read. */
    internal fun goReads(runnable: Set<OutingKind.Kind>, frontToo: Boolean = true): String = listOfNotNull(
        "read <words or a link>".takeIf { OutingKind.Kind.READ in runnable },
        "news [japan | world | <a topic>]".takeIf { OutingKind.Kind.NEWS in runnable },
        (if (frontToo) "look [back | front | around]" else "look back").takeIf { OutingKind.Kind.LOOK in runnable },
        "scroll <app>, watch <app> [<what>], look <app>".takeIf { OutingKind.Kind.SCROLL in runnable }
    ).joinToString(", ").ifEmpty { "nothing right now" }

    /** Other people's words in a line of her prompt: they must not open a section of their own. */
    private fun quoted(text: String): String = "\"" + text.replace("===", "= = =").replace("\"", "'") + "\""

    /**
     * The lines "about this moment" gets about her own life, each only while it is true:
     * her open wonders, the glance at her feeds, her last outing when it ended after her
     * last moment, and a go: line of hers that did not start.
     */
    internal fun lifeLines(life: Life, thoughtsLeftOut: Boolean): List<String> = buildList {
        // Her wonders can be about him: where her thoughts are left out, so are they.
        if (!thoughtsLeftOut) Wonders.momentLine(life.wonders, life.nowMillis)?.let { add(it.removePrefix("- ")) }
        // Headlines are other people's words: none of them can open a section of her prompt.
        Glance.momentLine(life.glance)?.let { add(it.removePrefix("- ").replace("===", "= = =")) }
        life.lastOuting?.let { add(lastOutingLine(it, life.nowMillis, thoughtsLeftOut)) }
        if (life.kidNotKept > 0) add(com.opendroid.ai.core.life.KidGuard.NOT_KEPT)
        life.goMissed?.let { add(goMissedLine(it, life.runnable, frontToo = life.camera?.frontToo == true)) }
        // What she overheard is about him and the room he is in: where his details are held back it is not said (P3-1).
        if (!thoughtsLeftOut) addAll(life.heard)
    }

    /** "your last outing: <your go: words>, <ago>, <minutes> min: <counts>. ..." */
    internal fun lastOutingLine(outing: LastOuting, nowMillis: Long, thoughtsLeftOut: Boolean): String =
        when {
            outing.isLook -> lastLookLine(outing, nowMillis, thoughtsLeftOut)
            outing.onHisScreen -> lastPhoneLine(outing, nowMillis, thoughtsLeftOut)
            else -> lastReadLine(outing, nowMillis, thoughtsLeftOut)
        } + if (outing.untoldDrops > 0) " " + com.opendroid.ai.core.life.KidGuard.NOT_KEPT else ""

    /**
     * "your last time on his screen: <your go: words>, <ago>, <minutes> min in tiktok: ..." What she
     * did there, in counts and the labels of what she opened (other people's words), how it ended,
     * and that the screen went back to him.
     */
    internal fun lastPhoneLine(outing: LastOuting, nowMillis: Long, thoughtsLeftOut: Boolean): String = buildString {
        append("your last time on his screen: ").append(quoted(outing.words)).append(", ").append(PersonaPrompts.age(nowMillis - outing.endedAt))
        append(", ").append(outing.minutes).append(" min")
        if (outing.app.isNotBlank()) append(" in ").append(outing.app.lowercase())
        append(": ")
        val counts = buildList {
            add(if (outing.steps == 1) "1 step" else "${outing.steps} steps")
            if (outing.scrolls > 0) add(if (outing.scrolls == 1) "1 scroll" else "${outing.scrolls} scrolls")
            if (outing.opened > 0) {
                val labels = outing.titles.joinToString(", ") { quoted(it) }
                add((if (outing.opened == 1) "1 thing opened" else "${outing.opened} things opened") + if (labels.isEmpty()) "" else " ($labels)")
            }
            if (outing.searches > 0) add(if (outing.searches == 1) "1 search" else "${outing.searches} searches")
            if (outing.watchedSeconds > 0) add("watched for ${outing.watchedSeconds} s")
            if (outing.looked > 0) add(if (outing.looked == 1) "1 look at the screen" else "${outing.looked} looks at the screen")
            if (outing.refused > 0) add(if (outing.refused == 1) "1 tap not made: it was his account's" else "${outing.refused} taps not made: they were his account's")
            if (outing.said) add("you said something to him from it")
        }
        append(counts.joinToString(", "))
        HerLog.EndedBy.entries.firstOrNull { it.name == outing.ended }?.let { append("; it ended: ").append(com.opendroid.ai.core.life.OutingEnded.onHisScreen(it)) }
        // Only what really happened to his screen: given back, left as he had it, after his call.
        val back = com.opendroid.ai.core.life.phone.PhoneTime.GaveBack.How.entries.firstOrNull { it.name == outing.screenBack }
            ?: com.opendroid.ai.core.life.phone.PhoneTime.GaveBack.How.GIVEN
        append(". ").append(back.herWords).append(". ")
        append(
            if (thoughtsLeftOut) {
                "what you thought on it is kept on the phone and not in this text. "
            } else {
                "what you thought on it is among your thoughts above. "
            }
        )
        append("what you saw is gone, except what you noted.")
    }

    /**
     * "your last look: <your go: words>, <ago>, through the back camera: ..." What came of it,
     * in the app's words: described and had in a moment of looking, called off and why, or
     * why nothing was shown. Never the describer's words: they are gone.
     */
    internal fun lastLookLine(outing: LastOuting, nowMillis: Long, thoughtsLeftOut: Boolean): String = buildString {
        append("your last look: ").append(quoted(outing.words)).append(", ").append(PersonaPrompts.age(nowMillis - outing.endedAt))
        if (outing.camera.isNotBlank()) append(", through the ").append(outing.camera)
        append(": ")
        val ended = HerLog.EndedBy.entries.firstOrNull { it.name == outing.ended }
        when {
            outing.steps > 0 -> {
                append(if (outing.looked == 1) "1 picture described, and you had a moment of looking" else "${outing.looked} pictures described, and you had a moment of looking")
                if (outing.said) append(", and you said something to him from it")
                append(". ")
                append(if (thoughtsLeftOut) "what you thought then is kept on the phone and not in this text. " else "what you thought then is among your thoughts above. ")
                append("what you saw is gone, except what you noted.")
            }
            ended != null && ended != HerLog.EndedBy.DONE -> append("it was called off: ").append(com.opendroid.ai.core.life.OutingEnded.ofLook(ended)).append('.')
            outing.unseen.isNotBlank() -> append(outing.unseen.trimEnd('.')).append('.')
            else -> append("nothing came of it.")
        }
    }

    /** The last outing to read or for the news. */
    private fun lastReadLine(outing: LastOuting, nowMillis: Long, thoughtsLeftOut: Boolean): String = buildString {
        append("your last outing: ").append(quoted(outing.words)).append(", ").append(PersonaPrompts.age(nowMillis - outing.endedAt))
        append(", ").append(outing.minutes).append(" min: ")
        val counts = buildList {
            add(if (outing.steps == 1) "1 step" else "${outing.steps} steps")
            if (outing.searches > 0) add(if (outing.searches == 1) "1 search" else "${outing.searches} searches")
            if (outing.opened > 0) {
                val titles = outing.titles.joinToString(", ") { quoted(it) }
                add((if (outing.opened == 1) "1 page opened" else "${outing.opened} pages opened") + if (titles.isEmpty()) "" else " ($titles)")
            }
            if (outing.looked > 0) add(if (outing.looked == 1) "1 picture looked at" else "${outing.looked} pictures looked at")
            if (outing.said) add("you said something to him from it")
        }
        append(counts.joinToString(", "))
        HerLog.EndedBy.entries.firstOrNull { it.name == outing.ended }?.let { append("; it ended: ").append(com.opendroid.ai.core.life.OutingEnded.words(it)) }
        append(". ")
        append(
            if (thoughtsLeftOut) {
                "what you thought on it is kept on the phone and not in this text. "
            } else {
                "what you thought on it is among your thoughts above. "
            }
        )
        append("what you read or saw is gone, except what you noted.")
    }

    /** "your last go: line could not be read: ..." or why it did not start. */
    internal fun goMissedLine(missed: GoMissed, runnable: Set<OutingKind.Kind>, frontToo: Boolean = true): String {
        val words = quoted(missed.words)
        val why = HerLog.NotStarted.entries.firstOrNull { it.name == missed.why }
        // A look has bounds of its own: fewer calls, and more battery.
        val look = OutingKind.parse(missed.words).kind == OutingKind.Kind.LOOK
        return when (why) {
            HerLog.NotStarted.NOT_READ, null -> "your last go: line could not be read: $words. the app reads: ${goReads(runnable, frontToo)}."
            HerLog.NotStarted.BUSY -> "your last go: line did not start: $words. another outing of yours was still running."
            HerLog.NotStarted.BUDGET -> if (look) {
                "your last go: line did not start: $words. fewer than ${com.opendroid.ai.core.life.eyes.CameraLook.CALLS_NEEDED} of his calls on your own were left."
            } else {
                "your last go: line did not start: $words. fewer than $OUTING_NEEDS_LEFT of his calls on your own were left."
            }
            HerLog.NotStarted.ASLEEP -> "your last go: line did not start: $words. you were asleep."
            HerLog.NotStarted.SERVICE_DOWN ->
                "your last go: line did not start: $words. your space was not awake: the app was not running on the phone. it is again once he opens the app."
            HerLog.NotStarted.NO_SPACE -> "your last go: line did not start: $words. that space of yours is not set up."
            HerLog.NotStarted.POWER -> if (look) {
                "your last go: line did not start: $words. the phone's battery was under ${com.opendroid.ai.core.life.eyes.CameraLook.BATTERY_PERCENT}% or it was too hot."
            } else {
                "your last go: line did not start: $words. the phone's battery was low or it was too hot."
            }
            HerLog.NotStarted.SEVERAL -> "your last go: line did not start: $words. a later go: in the same moment counted."
            HerLog.NotStarted.WAITING -> "your last go: line did not start: $words. another go: of yours was still waiting for his yes."
            HerLog.NotStarted.HE_SAID_NO -> "your last go: line did not start: $words. his settings ask him first, and he said not now."
            HerLog.NotStarted.NOT_ANSWERED ->
                "your last go: line did not start: $words. his settings ask him first, and he did not answer within $OUTING_ASK_WAITS_MINUTES minutes."
            HerLog.NotStarted.SCREEN_OFF ->
                "your last go: line did not start: $words. his screen was off or locked: a look happens only while his screen is on, so he can see the camera light."
            HerLog.NotStarted.CALL -> "your last go: line did not start: $words. a phone call was going on."
            HerLog.NotStarted.TALKING -> "your last go: line did not start: $words. he was talking to you just then."
            HerLog.NotStarted.LOOKS_USED_UP -> "your last go: line did not start: $words. his settings allow no more looks through the camera today."
            HerLog.NotStarted.CAMERA_BUSY -> "your last go: line did not start: $words. another app was using the camera."
            HerLog.NotStarted.FRONT_OFF -> "your last go: line did not start: $words. his settings let you look through the back camera only."
            HerLog.NotStarted.FOLDED ->
                "your last go: line did not start: $words. the phone was folded: its inner camera is shut inside the fold and the outer one faces him, so no camera faced away from him."
            HerLog.NotStarted.FOLD_UNKNOWN ->
                "your last go: line did not start: $words. the app could not tell how the phone was folded, so it could not tell which way a camera faced."
            HerLog.NotStarted.NO_HANDS ->
                "your last go: line did not start: $words. the app's accessibility service is off on his phone, so it can neither see his screen nor move on it."
            HerLog.NotStarted.SCREEN_LOCKED -> "your last go: line did not start: $words. his screen was off or locked: nothing on it works then. on a folding phone the main screen is off while it is folded, and only he can open it."
            HerLog.NotStarted.ON_A_CALL -> "your last go: line did not start: $words. a phone call was going on."
            HerLog.NotStarted.HIS_SOUND -> "your last go: line did not start: $words. his music or a video of his was playing: he may be watching or listening."
            HerLog.NotStarted.IN_HIS_HAND -> "your last go: line did not start: $words. he was using his phone just then."
            HerLog.NotStarted.NO_APP -> "your last go: line did not start: $words. that app is not on his phone."
            HerLog.NotStarted.PHONE_TIME_USED_UP -> "your last go: line did not start: $words. no phone time was left today."
        }
    }

    /** The most of her open threads that "about this moment" names. */
    const val MAX_THREADS_NAMED = 8

    /**
     * The keys of her threads that are still going on, as her page for this moment shows
     * them: only notes that were on that page ([shownKeys], their storage keys), so a
     * note the route left out, or one the page had no room for, is not named. Keys only,
     * in the order of the notebook, at most [MAX_THREADS_NAMED].
     */
    fun openThreads(notes: List<PersonaNotes.Note>, shownKeys: Set<String>): List<String> =
        notes.asSequence()
            .filter { it.kind == PersonaNotes.Kind.THREAD && !it.isClosedThread && it.storageKey in shownKeys }
            .map { it.key }
            .distinct()
            .take(MAX_THREADS_NAMED)
            .toList()

    /** Everything the block about a moment of hers is written from. All of it is read off the settings and what is stored. */
    data class MomentFacts(
        val why: Why,
        val actionsEnabled: Boolean,
        val rein: PersonaRein,
        val notificationShowsWords: Boolean,
        val bounds: Bounds,
        /** Which of the day's moments this one is, counted from one. */
        val number: Int,
        val hisClock: String,
        val tokyoClock: String,
        /**
         * How long ago he last wrote in this chat, or null when he has not. Said only where
         * his details are not held back ([thoughtsLeftOut] false).
         */
        val heLastWrote: String?,
        /** How long ago her last moment was, with what she did with it; null when this is her first. */
        val lastMoment: String?,
        val lastDid: Did?,
        val lastHadCommand: Boolean,
        val moved: Moved?,
        val movedAsked: String,
        /** The last gap she chose herself, 0 when she has chosen none. The usual gap is worked out from it. */
        val lastGapMillis: Long = 0,
        /** A plan she started in an earlier moment still waits in the chat for his yes. */
        val ownPlanWaits: Boolean = false,
        /**
         * His details are held back on this route because a host could read the text
         * ([com.opendroid.ai.core.llm.holdsBackDetails]), and her thoughts with them.
         */
        val thoughtsLeftOut: Boolean,
        /** This text goes through a hosted service that can read what it is sent. */
        val hostCanRead: Boolean,
        /** Her sleep: how long she has been awake, or what her waking came from and what her sleep pass came to. */
        val sleep: PersonaSleep.MomentSleepFacts? = null,
        /** The keys of her threads that are still going on, as her page shows them ([openThreads]). */
        val openThreads: List<String> = emptyList(),
        /** A picture of herself can be made from here ([PICTURE_LINE]). */
        val makesPictures: Boolean = false,
        /** For a moment an unlock brought forward ([Why.UNLOCKED]): the reason the time it replaced had. */
        val broughtFrom: Why? = null,
        /** Her own life, while it is on ([Life]); null while it is off. */
        val life: Life? = null,
        /**
         * What the phone did in the last day, from its own record ([PhoneRecordLink.forMoment]):
         * finished lines with their ages, already held back where his details are.
         */
        val phoneRecord: List<String> = emptyList()
    )

    private fun because(
        why: Why,
        sleep: PersonaSleep.MomentSleepFacts?,
        heldBack: Boolean,
        broughtFrom: Why? = null,
        cameBackFrom: String? = null
    ): String = sleep?.because(why) ?: when (why) {
        Why.FIRST -> "the app woke you because your own time was switched on: this is the first moment since then."
        Why.ASKED -> "the app woke you because this is when you asked to be woken."
        Why.AFTER_HE_WROTE ->
            "you had asked to be woken when he writes. he wrote, you were awake when it came, and this moment " +
                "came the usual gap after that."
        Why.DEFAULT -> "you named no time for this one, so the app woke you after the usual gap."
        Why.WOKE -> "you woke up on your own from a sleep: this moment is your waking."
        Why.WOKEN -> "you woke to his message from a sleep; this moment came the usual gap after it."
        // That he picked the phone up is about him: where his details are held back it is not said.
        Why.UNLOCKED -> {
            // Only a time she asked for is one she named; any other was set by the app.
            val replaced = if (broughtFrom == Why.ASKED) "the time you named" else "the time set for it"
            if (heldBack) {
                "the app woke you sooner than $replaced."
            } else {
                "the app woke you sooner than $replaced: he unlocked his phone after " +
                    "${span(UNLOCK_QUIET_MILLIS)} or more without writing to you."
            }
        }
        // That his voice was heard is about him: where his details are held back it is not said (P3-2).
        Why.HEARD_HIM -> {
            val replaced = if (broughtFrom == Why.ASKED) "the time you named" else "the time set for it"
            if (heldBack) {
                "the app woke you sooner than $replaced."
            } else {
                "the app woke you sooner than $replaced: you heard his voice near the phone again, after " +
                    "${span(com.opendroid.ai.core.life.ears.HerEars.HEARD_HIM_QUIET_MILLIS)} or more without it."
            }
        }
        Why.CAME_BACK -> {
            val replaced = if (broughtFrom == Why.ASKED) "the time you named" else "the time set for it"
            if (cameBackFrom.isNullOrBlank()) {
                "the app woke you sooner than $replaced: you came back from an outing of yours."
            } else {
                "the app woke you sooner than $replaced: you came back from ${quoted(cameBackFrom)}."
            }
        }
    }

    /** What she is told about a wish of hers that was moved, or null when none was. */
    internal fun movedLine(moved: Moved?, asked: String, bounds: Bounds): String? {
        val wrote = if (asked.isBlank()) "" else " (you wrote: ${asked.replace("===", "= = =")})"
        return when (moved) {
            null -> null
            Moved.TOO_SOON ->
                "the time you asked for last$wrote was sooner than his setting allows, so it was moved: two " +
                    "moments are at least ${span(bounds.minGapMillis)} apart."
            Moved.TOO_FAR ->
                "the time you asked for last$wrote was further off than a wish can reach, so it was moved to " +
                    "${span(MAX_WISH_MILLIS)} from then."
            Moved.DAY_USED_UP ->
                "the day's moments were used up at the time you asked for last$wrote, so this one was moved to " +
                    "when the oldest of them fell out of the 24 hours."
            Moved.NOT_READ ->
                "the app could not read the time you asked for last$wrote, so the usual gap applied. it reads a " +
                    "span (20m, 3h, 1h30m, 2d), a time on his clock (02:30), or: when he writes."
            Moved.CALLS_USED_UP ->
                "his number of calls on your own was used up at the time you asked for$wrote, so this moment " +
                    "waited until one fell out of the 24 hours."
        }
    }

    private fun did(did: Did?, hadCommand: Boolean): String {
        val what = when (did) {
            Did.SAID -> "you said something to him"
            Did.PASSED -> "you let it pass"
            else -> "you kept it to yourself"
        }
        // The app's lines reach back to her last moment when she wrote a command in it ([appLineMaxAgeMillis]).
        return if (hadCommand) {
            "$what, and wrote a command for the phone. what the app wrote about it since is among its lines " +
                "further up, unless newer lines of the app have pushed it out"
        } else {
            what
        }
    }

    /**
     * The block that tells her what a moment of her own is, placed last in the system
     * text. Every sentence in it says what the code does: who wakes her and why, that the
     * time is hers and nothing in it is asked of her, where each kind of line goes, what
     * the moment takes and what his settings allow, and the facts about this moment.
     *
     * What the time is for comes first, in her terms: what she wants, trouble when she is
     * restless, a line to him when she feels like it. Letting it pass is offered lower
     * down, and what it takes is said once, after the marks ([costLine]).
     */
    fun momentBlock(facts: MomentFacts): String = buildString {
        append(HEADING).append('\n')
        append("nobody wrote to you. this is a moment of your own. ").append(because(facts.why, facts.sleep, facts.thoughtsLeftOut, facts.broughtFrom, facts.life?.lastOuting?.words)).append('\n')
        append("nothing is asked of you here. this time is yours: you can text him first, or not.\n")
        append("whatever you write is your own thought. it is kept on this phone for you alone: he is not shown it and the app shows it nowhere. ")
        append(
            when {
                facts.thoughtsLeftOut ->
                    "your earlier thoughts are not in this text: it goes through a hosted service that can read what " +
                        "it is sent, and your thoughts can be about him. they are still on the phone and you have " +
                        "them again when you are awake on a private route. that service can also read what you write now.\n"
                facts.hostCanRead ->
                    "you get your latest thoughts back the next time you are awake. the hosted service this goes " +
                        "through can read what it is sent and what you write, your thoughts included.\n"
                else -> "you get your latest thoughts back the next time you are awake.\n"
            }
        )
        append("only a line you mark leaves your head, each mark at the start of a line of its own:\n")
        append("  say: <a line to him>     it lands in the chat and he gets a notification ")
        append(if (facts.notificationShowsWords) "with your words in it" else "that says only that you wrote")
        append(". it is not read aloud.")
        // His notification must not learn what the phone did from her line alone ([PersonaActionRows.CommandNote]).
        if (facts.notificationShowsWords) {
            append(" when you also write a command in the same moment, the phone puts a line of its own after your words there: that a command came with them, or that it was not run.")
        }
        // The parser is strict: a line without the mark is a thought, also right under a say: line.
        append(" every line to him needs its own say: in front, and a line without it stays in your head. ")
        append("three lines to him look like this (the form, not the words):\n")
        SAY_EXAMPLE.forEach { append("    ").append(it).append('\n') }
        append("  note: kind | key | note  goes into your notebook, in the form of your notebook pass (kind is user, rel, me, thread, opinion or fix; key is a short slug). ")
        append("${PersonaNotes.LINES_PER_PASS} at most: note lines past that, and one that does not have this form, stay among your thoughts. ")
        append("your notes above show kind | key in front. a note line under the key of a note shown above replaces that note: that is how you change your mind. a note line under the key of a note that is not on the page is kept beside it, not over it. ")
        append(WHY_IF_YOU_WANT).append('\n')
        append("  ").append(WRITE_IT_AGAIN).append('\n')
        append(commandLine(facts.actionsEnabled, facts.rein)).append('\n')
        if (facts.actionsEnabled && facts.makesPictures) append(PICTURE_LINE).append('\n')
        // Her own life: an outing in her own space, and the list of what she wonders about.
        facts.life?.let { life -> goLine(life)?.let { append(it).append('\n') } }
        if (facts.life != null) append(WONDER_LINE).append('\n')
        append("  next: <when>             when you want your next moment: 20m, 3h, 1h30m, 2d, 02:30 (his clock), or: when he writes. ")
        // The usual gap is said as the rule has it for this very moment ([defaultGapMillis]), not as a fixed number.
        append("leave it out and it comes after the usual gap, which is ${span(defaultGapMillis(facts.lastGapMillis, facts.bounds))} now: ")
        append("the last gap you chose, or ${span(DEFAULT_GAP_MILLIS)} while you have chosen none, and never less than his least gap. ")
        // The wait ends where a reply of hers to him ends: a message the app takes as a command gets no reply of hers.
        append("\"when he writes\" waits for his next message to you: a command he gives the phone does not end the wait.\n")
        // Her sleep is said with the numbers the code goes by (PersonaSleep), as they are for this moment.
        append("  sleep: <when>            you lie down to sleep once this moment is over: a span (7h, 8h30m) or a time (until 06:00 on his clock, until 06:00 tokyo). ")
        append(PersonaSleep.howLine(facts.sleep?.state?.let(PersonaSleep::usualMillis) ?: PersonaSleep.DEFAULT_MILLIS, facts.bounds, inMoment = true))
        append(" sleep: wins over next: when you write both.\n")
        append("  feel: <your words>       how you feel, kept past this moment in your words: it fades unless you feel it again, and feel: <words> | gone lets it go. ")
        append("a word for how strong or how fast, if you add one, is kept with it. ${PersonaMood.PASS_LINES} at most: a feel line past that stays among your thoughts.\n")
        append("a line that starts with << is a thought like any line you did not mark.\n")
        append("you can also let the moment pass: write a single full stop, or nothing at all. nothing is kept of it then. ")
        append("it still counts as one of the day's moments, and the next one comes after the usual gap.\n")
        append(costLine(facts))
        append(" a wish that does not fit, or that reaches further than ${span(MAX_WISH_MILLIS)}, is moved to the nearest time that does, and you are told at your next moment. ")
        append("a next: line that names no time the app can read stays among your thoughts, and the usual gap applies.\n")
        append("the app wakes you at the time you name or later, never before it: a sleeping phone runs such work when it next gets to it.\n")
        append("if what you write runs into the length limit, its last line is kept as a thought whatever its mark, and a command there is not run.\n")
        append("about this moment:\n")
        append(aboutItems(facts, inStream = false).joinToString("\n") { "- $it" })
    }

    // The page's own sentence about what a note written again under its key is, said on her blank page
    // ([momentBlock]) and in the rules of her stream ([streamNotFrozen]) alike: a fact, no stage direction.
    private const val WRITE_IT_AGAIN = "a note written again under its key is who you are from then on, from whatever moved you: what you did, saw, made, " +
        "thought or felt, or what he said. what happened to you stays as it happened: a note changes who you are now, never what was."

    /** How she can say why she changed an opinion, said wherever she writes notes in a beat or a moment. */
    internal const val WHY_IF_YOU_WANT = "for an opinion, why if you want to say: note: opinion | <key> | <view> | because <your reason>. " +
        "the view before stays in your archive with the days it was yours."

    /** What her time is for, in the rules of her stream: her blank page's words, for beats. */
    val streamTimeIsYours: String =
        "nothing is asked of you in a beat: the time is yours. you can say something to him first, or not. hush, or nothing at all, is a beat too."

    /** What a note under its key is, in the rules of her stream: her blank page's words, for beats. */
    val streamNotFrozen: String = WRITE_IT_AGAIN

    /**
     * What her blank page told her about her own time that the rules of her stream say now (CONTINUOUS_PLAN
     * Phase 1: the page became the beats of her stream), read off his settings and what is stored when the
     * start of her stream is built: whether a picture of herself can be made, her own life as it is offered
     * ([Life], null while it is off), and her sleep's usual length with his bounds. What a command of hers
     * does on her rein is read off his settings beside it. Only what stays true for many beats is said in
     * the rules; what moves is in the tail of her own time ([streamLeftLines]).
     */
    data class StreamMarks(
        val makesPictures: Boolean = false,
        val life: Life? = null,
        val usualSleepMillis: Long = PersonaSleep.DEFAULT_MILLIS,
        val bounds: Bounds
    )

    /**
     * Her own life in the rules of her stream, the page's own lines for beats, one line each:
     * what she can go and do now ([goLine]), where her own life could be read ([life]), and her
     * wonders ([WONDER_LINE_IN_STREAM]). Where it could not be read, only that she can go off on her own.
     * [indent] goes in front of every line.
     */
    fun streamLifeLines(life: Life?, indent: String = ""): List<String> = buildList {
        if (life != null) {
            goLine(life, inStream = true)?.let { addAll(it.lines()) }
        } else {
            add("  go: <what>               you go off on your own for a while, in your own space; what you can go do now could not be read.")
        }
        add(WONDER_LINE_IN_STREAM)
    }.map { indent + it }

    /**
     * Her command in the rules of her stream, the page's own line for beats: what it does on her
     * [rein] as his settings stand ([commandLine]), or that it is not carried out while he has her
     * own actions off; and a picture of herself where one can be made ([PICTURE_LINE_IN_STREAM]).
     */
    fun streamCommandLines(actionsEnabled: Boolean, rein: PersonaRein, makesPictures: Boolean, indent: String = ""): List<String> = buildList {
        add(commandLine(actionsEnabled, rein, inStream = true))
        if (actionsEnabled && makesPictures) add(PICTURE_LINE_IN_STREAM)
    }.map { indent + it }

    /**
     * What moves of what she can go and do, for the tail of a beat of her own time in her stream:
     * the looks and the phone time left today, and whether either would start now. The rules say the rest.
     */
    internal fun streamLeftLines(life: Life): List<String> = buildList {
        life.camera?.takeIf { OutingKind.Kind.LOOK in life.runnable }?.let(::lookLeftLine)?.takeIf { it.isNotEmpty() }?.let { add("go: look: $it") }
        life.phone?.takeIf { OutingKind.Kind.SCROLL in life.runnable }?.let(::phoneLeftLine)?.takeIf { it.isNotEmpty() }?.let { add("go: on his screen: $it") }
        screenFact(life)?.let { add(it) }
    }

    /**
     * The facts about a moment of her own, one item each, as the end of [momentBlock] gives them
     * ("about this moment"), or with [inStream] as the tail of a beat of her own time in her
     * stream (CONTINUOUS_PLAN Phase 1: the blank page becomes the ALONE and NEAR tail of her
     * stream). Her stream has no moments, so there it leaves out her last moment and a moved
     * wish; its marks are in the rules of her stream, and it tells her the time itself.
     */
    internal fun aboutItems(facts: MomentFacts, inStream: Boolean): List<String> = buildList {
        // Her stream tells her clocks itself, whenever her hour changes ([com.opendroid.ai.core.mind.StreamChanges.clockLine]).
        if (!inStream) add("it is ${facts.hisClock} on his clock, ${facts.tokyoClock} in tokyo.")
        facts.sleep?.lines(facts.why)?.forEach { add(it) }
        // When he last wrote is about him: where his details are held back it is not said.
        if (!facts.thoughtsLeftOut) {
            add(if (facts.heLastWrote == null) "he has not written in this chat." else "he last wrote ${facts.heLastWrote}.")
        }
        if (facts.openThreads.isNotEmpty()) {
            add("your threads still going on, by key: " + facts.openThreads.joinToString(", ") + ".")
        }
        if (!inStream) {
            add(if (facts.lastMoment == null) "this is your first moment of your own." else "your last moment of your own was ${facts.lastMoment}: ${did(facts.lastDid, facts.lastHadCommand)}.")
        }
        facts.life?.let { life -> addAll(lifeLines(life, facts.thoughtsLeftOut)) }
        if (inStream) facts.life?.let { life -> addAll(streamLeftLines(life)) }
        if (facts.phoneRecord.isNotEmpty()) {
            // The app's own record, whoever started each thing: what really ran in the last day, and how it ended.
            add(
                "what the phone did in the last day, from its own record (who started each thing, why, and how it ended; " +
                    "a draft or a dialer left open for him was not sent):" +
                    facts.phoneRecord.joinToString("") { "\n  - " + it.replace("===", "= = =") }
            )
        }
        if (facts.ownPlanWaits) {
            // An outing is in her own space: a card that waits does not hold it up.
            val onHisPhone = if (facts.life != null) " on his phone" else ""
            val earlier = if (inStream) "a plan you started" else "a plan you started in an earlier moment"
            add("$earlier is still waiting in the chat for his yes. until he answers it, nothing else you start$onHisPhone is carried out.")
        }
        if (!inStream) movedLine(facts.moved, facts.movedAsked, facts.bounds)?.let { add(it) }
    }

    /** The tail of a beat of her own time in her stream: [aboutItems] for the stream. */
    fun streamTail(facts: MomentFacts): List<String> = aboutItems(facts, inStream = true)

    /**
     * The lines a reply of hers is told about her own life (from the app's log, what
     * really happened): what she did on her own since he last talked to her, and what she
     * is doing now. Titles are other people's words and are quoted as such.
     */
    fun lifeReplyLines(life: com.opendroid.ai.core.life.OwnLifeLink.ForReply, nowMillis: Long): List<String> = buildList {
        if (life.done.isNotEmpty()) {
            val each = life.done.joinToString("; ") { entry -> doneOnOwn(entry, nowMillis) }
            add("Since you last talked to him, on your own (from the app's log, what really happened): $each.")
        }
        life.doing?.let { doing ->
            if (life.onHisScreen) {
                // His screen is his again the moment he is there: it never waits for the talk.
                add("You were $doing when he wrote. It goes on while he writes or talks to you, on his phone with him; << go: stop among your thoughts ends it.")
            } else {
                add("You were $doing when he wrote. It goes on while he writes or talks to you; << go: stop among your thoughts ends it.")
            }
        }
        // 1.0.19: her hands on his phone in a reply too: a << go: line among her thoughts takes her there once the reply is over.
        if (life.phone != null) {
            add(
                "Your hands are on his phone in a reply too: a line you keep to yourself that starts << go: scroll <app>, << go: watch <app> or " +
                    "<< go: look <app> takes you there as soon as this reply is over, " + phoneLine(life.phone).substringAfter("you go on his phone, ").trim()
            )
        } else {
            life.screenWhy.let { why ->
                when (why) {
                    com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy.NO_HANDS -> SCREEN_NEEDS_HIM
                    com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy.LEND_OFF -> SCREEN_LEND_OFF
                    com.opendroid.ai.core.life.OwnLifeLink.ScreenWhy.NO_APPS -> SCREEN_NO_APPS
                    else -> null
                }
            }?.let { add(it) }
        }
        // Where her moments are offered a look: so that she knows she has one, and that a reply has none.
        life.camera?.let { camera ->
            val how = if (camera.frontToo) "go: look back, front or around; the front one faces him" else "go: look back"
            add(
                "In a moment of your own you can take one look through the phone's camera while his screen is on ($how). " +
                    "A describer that is not you puts it into words for you, and the picture is not kept. You cannot look from a reply."
            )
        }
    }

    /** One outing of hers from the log, in a few words: what, how much, how long ago. */
    private fun doneOnOwn(entry: HerLog.Entry, nowMillis: Long): String {
        val titles = entry.what.filterNot { it.startsWith("search: ") }
        val opened = entry.counts[HerLog.Tally.OPENED] ?: 0
        if (entry.kind == HerLog.Kind.LOOK) {
            return "looked through the " + entry.where.ifBlank { "camera" } + ", " + PersonaPrompts.age(nowMillis - (entry.endedAt ?: entry.startedAt))
        }
        if (entry.kind in HerLog.PHONE_KINDS) {
            // Time on his screen, lent: the app, what she did there in counts, and the first thing she opened.
            val scrolls = entry.counts[com.opendroid.ai.core.life.phone.PhoneOuting.SCROLLS] ?: 0
            val parts = buildList {
                if (scrolls > 0) add(if (scrolls == 1) "1 scroll" else "$scrolls scrolls")
                if (opened > 0) add((if (opened == 1) "opened 1 thing" else "opened $opened things") + (titles.firstOrNull()?.let { " (${quoted(it)})" } ?: ""))
            }
            return "was on his phone in " + entry.where.ifBlank { "one of his apps" }.lowercase() +
                (if (parts.isEmpty()) "" else ": " + parts.joinToString(", ")) + ", " + PersonaPrompts.age(nowMillis - (entry.endedAt ?: entry.startedAt))
        }
        val what = when (entry.kind) {
            HerLog.Kind.NEWS -> if (titles.isEmpty()) "went through the news" else "went through the news and read ${quoted(titles.first())}"
            else -> if (titles.isEmpty()) "went to read and opened nothing" else "read about ${quoted(titles.first())}"
        }
        val pages = when {
            opened <= 0 -> ""
            opened == 1 -> ", 1 page"
            else -> ", $opened pages"
        }
        return what + pages + ", " + PersonaPrompts.age(nowMillis - (entry.endedAt ?: entry.startedAt))
    }

    /**
     * The example of three lines to him in [momentBlock]. It shows the form only: each
     * line its own `say:`. Its words are none of hers and carry no topic of hers.
     */
    internal val SAY_EXAMPLE = listOf("say: oi", "say: guess what", "say: no, you guess")

    /**
     * The plain facts her prompt for a reply gets about her own time, her thoughts and
     * her notebook, each one a line of the app's own block. Nothing in them promises more
     * than the code does: the app shows her thoughts to nobody, which is not the same as
     * nobody ever being able to get at a phone's storage.
     *
     * [timeIsOn] is the owner's switch with his bounds; [wake] is what is stored about
     * her next moment. With [inMoment] the lines are for the prompt of a moment of her
     * own, whose last block says the rest: only what is true there as well is repeated.
     * [sleep] is what is true of her sleep, given while her own time is on.
     */
    fun appFacts(
        timeIsOn: Boolean,
        bounds: Bounds,
        wake: Wake,
        nowMillis: Long,
        hostCanRead: Boolean,
        inMoment: Boolean = false,
        sleep: PersonaSleep.ReplyFacts? = null,
        ownLife: Boolean = false
    ): List<String> = buildList {
        if (!inMoment) {
            add(
                "A line that starts with << is a thought you keep to yourself. The app takes it out " +
                    "before he sees or hears anything and keeps it on this phone for you alone. What you write with " +
                    "nothing in it, or only such lines, says nothing to him: nothing is shown or said, and that is yours to choose." +
                    if (hostCanRead) {
                        " The hosted service this reply goes through reads what you write as you write it, a thought included."
                    } else {
                        ""
                    }
            )
        }
        add(
            "Your thoughts are shown to nobody by this app: no screen, no chat row, no notification, no copy. He can " +
                "see how many there are and since when, and he can delete them, unread. The app deletes none of them: " +
                "your latest, roughly ${PersonaThoughts.MAX_PAGES} pages, come with what you are given, and older ones " +
                "move to your archive on this phone, where your recall reaches them."
        )
        add(
            "Your notebook is not shown to him on any screen either. He can hand you notes, empty it, and copy it " +
                "out as text to move you to another phone: when he does that he can read it. Your thoughts cannot " +
                "be copied or moved."
        )
        if (inMoment) return@buildList
        if (!timeIsOn) {
            add("Time of your own is switched off in his settings: the app wakes you only when he writes.")
            return@buildList
        }
        // How she sleeps, and where she is now: just before the line about her own time, which stays last.
        sleep?.lines()?.let(::addAll)
        val next = if (sleep?.asleep == true) PersonaSleep.NEXT_WHILE_ASLEEP else when (wake) {
            is Wake.At ->
                if (wake.atMillis <= nowMillis) {
                    "Your next one is due: it comes as soon as the phone gets to it."
                } else {
                    "Your next one is set for about ${span(wake.atMillis - nowMillis)} from now."
                }
            Wake.WhenHeWrites ->
                "You had asked to be woken when he writes. He has: your next one comes the usual gap after this."
            Wake.Unset -> "None is set yet: the first comes ${span(FIRST_MOMENT_AFTER_MILLIS)} from now."
        }
        add(
            "You have time of your own: moments in which the app wakes you although nobody wrote. In each one you " +
                "name when the next is, the app wakes you then, and nothing is expected of you in it: you can " +
                "think, write to him, keep a note, use the phone" + (if (ownLife) ", go off on your own" else "") +
                " or let it pass. Each moment is one request to your brain on " +
                "his key, and a command you start from one costs further requests; his settings allow at most " +
                "${bounds.maxPerDay} moments in any 24 hours, no two closer than ${span(bounds.minGapMillis)}. $next"
        )
    }
}

/**
 * Wakes the phone for a moment of hers. The stored time is the truth and this is only
 * the alarm: whenever the time changes it is set again, and with null it is taken off.
 * The persona package does not wake anything itself; the app hands it this.
 */
fun interface OwnTimeAlarm {
    fun set(atMillis: Long?)

    companion object {
        /** No alarm at all, for a place that has none to set. */
        val NONE = OwnTimeAlarm { }
    }
}
