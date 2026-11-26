package com.opendroid.ai.core.life

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The log of what she did on her own, for him to look at ("Her day") and for the status
 * card. Each entry is one outing, one own-time command, one day of her ears, or a `go:`
 * that did not start, with times, where, a few titles, counts and how it ended.
 *
 * What it never holds (I8): her thoughts, the text of her notes, her feel lines, page
 * text, descriptions or transcripts. Nothing here takes free text from a step of hers: an
 * entry is filled through [Tally], whose only text inputs are the titles of what she
 * opened, her search words, the accounts she followed, muted or blocked and her own `>>`
 * text, each cut short. Everything else is counted.
 *
 * One small JSON file in the app's own storage, at most [MAX_ENTRIES] entries, none older
 * than [KEEP_MILLIS].
 */
@Singleton
class HerLog internal constructor(
    private val file: () -> File,
    private val clock: () -> Long
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        { File(File(context.filesDir, DIRECTORY), FILE) },
        System::currentTimeMillis
    )

    /** What an entry is about. */
    enum class Kind(val word: String) {
        READ("reading"),
        NEWS("news"),
        LOOK("looking"),
        CHECK("checking"),
        SCROLL("scrolling"),
        WATCH("watching"),
        /** Looking around one of his apps on his screen, lent (`go: look <app>`). */
        BROWSE("looking around an app"),
        LEND("on his screen"),
        COMMAND("a command"),
        EARS_DAY("ears"),
        PICTURES_DAY("her pictures"),
        NOT_STARTED("did not start")
    }

    /** How an entry ended. RUNNING while it runs. */
    enum class EndedBy(val words: String) {
        RUNNING("still running"),
        DONE("she was done"),
        HIS_MESSAGE("he wrote"),
        STOP("he pressed stop"),
        TAKEOVER("he took the phone back"),
        TIME("its time ran out"),
        STEPS("its steps ran out"),
        BUDGET("calls on her own ran low"),
        SCREEN_OFF("the screen went off"),
        CALL("a phone call"),
        ASLEEP("she lay down to sleep"),
        GUARD("too many refusals"),
        POWER("the battery ran low or the phone was too hot"),
        SWITCHED_OFF("her own life was switched off"),
        ERROR("something failed"),
        /**
         * His voice or a message of his came while a step's call was out, in an earlier build that cut the step for him:
         * no outing ends this way now, and the value is kept so that the record of one that did still reads.
         */
        HIS_TALK("his voice or a message of his came while a step was under way"),
        BROKE_OFF("broke off: the app was stopped"),
        /** On his screen, lent: a notification, the shade or a system dialog came over the app. */
        NOTIFICATION("a notification came up"),
        /** On his screen, lent: a sign-in, a payment, a permission or the store came up, which is his to answer. */
        NEEDS_HIM("a screen that is his to answer came up")
    }

    /** Why a `go:` did not start (a [Kind.NOT_STARTED] entry). */
    enum class NotStarted(val words: String) {
        NOT_READ("the app could not read the go: line"),
        BUSY("another outing was running"),
        NO_SPACE("that space of hers is not set up"),
        BUDGET("calls on her own ran low"),
        ASLEEP("she was asleep"),
        SERVICE_DOWN("her space was not awake: the app was not running"),
        POWER("the battery was low or the phone too hot"),
        SEVERAL("a later go: in the same moment counted"),
        WAITING("another go: of hers was still waiting for his yes"),
        HE_SAID_NO("he was asked first and said not now"),
        NOT_ANSWERED("he was asked first and did not answer in time"),
        SCREEN_OFF("a camera look: his screen was off or locked"),
        CALL("a camera look: a phone call was going on"),
        TALKING("a camera look: he was talking to her"),
        LOOKS_USED_UP("a camera look: none were left today"),
        CAMERA_BUSY("a camera look: another app was using the camera"),
        FRONT_OFF("a camera look: the front camera is not allowed"),
        FOLDED("a camera look: the phone was folded and no camera faced that way"),
        FOLD_UNKNOWN("a camera look: the app could not tell how the phone was folded"),
        NO_HANDS("his screen: the app's accessibility service was off"),
        SCREEN_LOCKED("his screen: it was off or locked"),
        ON_A_CALL("his screen: a phone call was going on"),
        HIS_SOUND("his screen: his music or a video of his was playing"),
        IN_HIS_HAND("his screen: he was using the phone"),
        NO_APP("his screen: that app is not on his phone"),
        PHONE_TIME_USED_UP("his screen: no phone time was left today")
    }

    /** One entry. Text fields hold only what [Tally] lets in. */
    @Serializable
    data class Entry(
        val id: String,
        val startedAt: Long,
        val endedAt: Long? = null,
        val kind: Kind,
        val where: String = "",
        val what: List<String> = emptyList(),
        val counts: Map<String, Int> = emptyMap(),
        val calls: Int = 0,
        val endedBy: EndedBy = EndedBy.RUNNING,
        val notStarted: NotStarted? = null,
        /** Refusals and skips by category: guard refusals, robots, kid skips (counts only). */
        val refusals: Map<String, Int> = emptyMap()
    )

    private val lock = Any()
    private var held: List<Entry>? = null
    private val changes = MutableStateFlow(0)

    /** Counts up whenever the log changes, for a screen that shows it. */
    val changed: StateFlow<Int> = changes

    /** Every entry, oldest first. Empty when the log cannot be read. */
    fun entries(): List<Entry> = synchronized(lock) { read().orEmpty() }

    /** Minutes of her outings on his screen in the 24 hours before [now] ([phoneMinutes]). */
    fun phoneMinutes(now: Long): Int = phoneMinutes(entries(), now)

    /** Starts an entry for what she is doing now and returns its id. It is RUNNING until [end]. */
    fun start(kind: Kind, where: String): String {
        val entry = Entry(id = UUID.randomUUID().toString(), startedAt = clock(), kind = kind, where = short(where, MAX_WHERE_CHARS))
        change { it + entry }
        return entry.id
    }

    /** Puts what [tally] holds into the entry [id], still running. */
    fun update(id: String, tally: Tally) {
        change { all -> all.map { if (it.id == id) tally.into(it) else it } }
    }

    /** Ends the entry [id] with what [tally] holds. */
    fun end(id: String, endedBy: EndedBy, tally: Tally? = null) {
        val now = clock()
        change { all ->
            all.map { entry ->
                if (entry.id != id) entry else (tally?.into(entry) ?: entry).copy(endedAt = now, endedBy = endedBy)
            }
        }
    }

    /** A `go:` (or an outing of another kind) that did not start, and why. */
    fun notStarted(why: NotStarted, where: String = "") {
        val now = clock()
        change {
            it + Entry(
                id = UUID.randomUUID().toString(), startedAt = now, endedAt = now, kind = Kind.NOT_STARTED,
                where = short(where, MAX_WHERE_CHARS), endedBy = EndedBy.DONE, notStarted = why
            )
        }
    }

    /**
     * Lines of hers about a kid not kept in the moment after an outing or a look that met
     * one (§1.4): counted on that outing's entry, the newest that ended. Counts only.
     */
    fun droppedAfter(count: Int) {
        if (count <= 0) return
        change { all ->
            val last = all.indexOfLast { it.kind in OUTING_KINDS && it.endedBy != EndedBy.RUNNING }
            if (last < 0) all else all.mapIndexed { index, entry ->
                if (index != last) entry else entry.copy(refusals = entry.refusals + (KID_LINE_DROPPED to (entry.refusals[KID_LINE_DROPPED] ?: 0) + count))
            }
        }
    }

    /** An own-time command of hers and how it came out. Only her own `>>` text, cut short. */
    fun command(text: String, outcome: String, calls: Int) {
        val now = clock()
        change {
            it + Entry(
                id = UUID.randomUUID().toString(), startedAt = now, endedAt = now, kind = Kind.COMMAND,
                what = listOf(short(text, MAX_WHAT_CHARS)), counts = mapOf(short(outcome, 40) to 1), calls = calls,
                endedBy = EndedBy.DONE
            )
        }
    }

    /**
     * Adds [delta] to the day's entry of her ears ([Kind.EARS_DAY]), the day that began at
     * [dayStartMillis], making it when there is none: one entry a day, counts only (I8). The
     * keys are the ears' own fixed words ([com.opendroid.ai.core.life.ears.EarsDay]); nothing
     * that was heard is ever among them.
     */
    fun earsCounts(dayStartMillis: Long, delta: Map<String, Int>) {
        val counted = delta.filterValues { it > 0 }
        if (counted.isEmpty()) return
        val now = clock()
        change { all ->
            val at = all.indexOfLast { it.kind == Kind.EARS_DAY && it.startedAt >= dayStartMillis && it.startedAt < dayStartMillis + DAY }
            if (at < 0) {
                all + Entry(
                    id = UUID.randomUUID().toString(), startedAt = maxOf(now, dayStartMillis), endedAt = now, kind = Kind.EARS_DAY,
                    counts = counted.mapKeys { short(it.key, 40) }, endedBy = EndedBy.DONE
                )
            } else {
                all.mapIndexed { index, entry ->
                    if (index != at) entry else {
                        val merged = LinkedHashMap(entry.counts)
                        counted.forEach { (key, n) -> merged[short(key, 40)] = (merged[short(key, 40)] ?: 0) + n }
                        entry.copy(endedAt = now, counts = merged)
                    }
                }
            }
        }
    }

    /**
     * One picture made of her (SelfPictureMaker, beside her engine), on the day's
     * entry of her pictures ([Kind.PICTURES_DAY], made when there is none): [kept], or thrown
     * away under [category] (`kid:CHILD`, `kid:TEEN`, `kid:UNCHECKED`, or Venice's flag). Counts
     * only: never the picture, its caption or what the age check said (I8).
     */
    fun picture(kept: Boolean, category: String? = null) {
        val now = clock()
        val dayStart = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val key = if (kept) PICTURES_KEPT else short(category ?: KID_PREFIX + "UNCHECKED", 40)
        change { all ->
            val at = all.indexOfLast { it.kind == Kind.PICTURES_DAY && it.startedAt >= dayStart && it.startedAt < dayStart + DAY }
            val entry = if (at < 0) {
                Entry(id = UUID.randomUUID().toString(), startedAt = now, endedAt = now, kind = Kind.PICTURES_DAY, endedBy = EndedBy.DONE)
            } else {
                all[at]
            }
            val updated = if (kept) {
                entry.copy(endedAt = now, counts = entry.counts + (key to (entry.counts[key] ?: 0) + 1))
            } else {
                entry.copy(endedAt = now, refusals = entry.refusals + (key to (entry.refusals[key] ?: 0) + 1))
            }
            if (at < 0) all + updated else all.mapIndexed { index, it -> if (index == at) updated else it }
        }
    }

    /**
     * Closes an entry left RUNNING by an app that was stopped mid-outing, as
     * [EndedBy.BROKE_OFF]. Called when the service starts, off the main thread. The file
     * is written only when there was such an entry: an ordinary start reads it and no more.
     */
    fun closeLeftovers(): Int {
        var closed = 0
        val now = clock()
        change { all ->
            closed = all.count { it.endedBy == EndedBy.RUNNING }
            if (closed == 0) null else all.map { entry ->
                if (entry.endedBy != EndedBy.RUNNING) entry else entry.copy(endedAt = now, endedBy = EndedBy.BROKE_OFF)
            }
        }
        return closed
    }

    /**
     * Clears the log ("Her day", Clear). An entry still running stays, so the outing that
     * runs now is still written down when it ends; everything else goes, a log that was
     * set aside unread ([change]) too.
     */
    fun clear() {
        change { all -> all.filter { it.endedBy == EndedBy.RUNNING } }
        synchronized(lock) {
            try {
                setAside().forEach { it.delete() }
            } catch (e: Exception) {
                Log.w(TAG, "A log set aside could not be deleted: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Applies [transform] and writes the log; a transform that answers null changes
     * nothing and nothing is written. A file there that cannot be read (damaged, or
     * written by a later version) is never written over: it is set aside next to the log
     * first, and where it cannot be, nothing is written.
     */
    private fun change(transform: (List<Entry>) -> List<Entry>?) {
        synchronized(lock) {
            val before = read()
            val changed = transform(before.orEmpty()) ?: return
            val all = bounded(changed, clock())
            if (before == null && !moveAside()) return
            held = all
            write(all)
        }
        changes.value = changes.value + 1
    }

    /** The logs set aside unread, oldest first. */
    private fun setAside(): List<File> {
        val target = file()
        return target.parentFile?.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith(target.name + UNREAD_INFIX) }
            .sortedBy { it.name.substringAfterLast('-').toLongOrNull() ?: 0L }
    }

    /** Moves the log that could not be read aside, keeping at most [MAX_SET_ASIDE] such files. True when it is out of the way. */
    private fun moveAside(): Boolean = try {
        val target = file()
        if (!target.exists()) {
            true
        } else {
            setAside().dropLast(MAX_SET_ASIDE - 1).forEach { it.delete() }
            val folder = target.parentFile ?: throw IOException("No directory")
            val free = generateSequence(clock()) { it + 1 }.map { File(folder, target.name + UNREAD_INFIX + it) }.first { !it.exists() }
            target.renameTo(free).also { moved ->
                if (moved) Log.w(TAG, "Her log could not be read and was set aside") else Log.w(TAG, "Her log could not be read or set aside")
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Her log could not be set aside: ${e.javaClass.simpleName}")
        false
    }

    private fun read(): List<Entry>? {
        held?.let { return it }
        val target = file()
        return try {
            val read = if (!target.isFile) emptyList() else JSON.decodeFromString(ListSerializer(Entry.serializer()), target.readText())
            held = read
            read
        } catch (e: Exception) {
            Log.w(TAG, "Her log could not be read: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun write(all: List<Entry>) {
        try {
            val target = file()
            val folder = target.parentFile ?: throw IOException("No directory")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
            val draft = File(folder, target.name + ".tmp")
            try {
                FileOutputStream(draft).use { out ->
                    out.write(JSON.encodeToString(ListSerializer(Entry.serializer()), all).toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                if (!draft.renameTo(target)) throw IOException("The log could not be put in place")
            } finally {
                draft.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Her log could not be written: ${e.javaClass.simpleName}")
        }
    }

    /**
     * What one outing of hers comes to, gathered while it runs: counts, and the few
     * kinds of text the log may hold. A step of hers goes in through [step], which takes
     * counts only: her thoughts, notes, feel and wonder lines and what she said to him
     * are counted and never kept.
     */
    class Tally {
        private val what = LinkedHashSet<String>()
        private val counts = LinkedHashMap<String, Int>()
        private val refusals = LinkedHashMap<String, Int>()
        private var calls = 0
        private var where = ""

        /** A page or an item she opened, by its title and where it is. */
        fun opened(title: String, site: String) {
            add(title)
            if (site.isNotBlank()) where = site
            bump(OPENED)
        }

        /** Where what she is doing is: a camera of a look ("back camera"). */
        fun at(place: String) {
            if (place.isNotBlank()) where = place
        }

        /** Her search words. */
        fun searched(words: String) {
            add(SEARCHED_PREFIX + words)
            bump(SEARCHES)
        }

        /** An account she followed, muted or blocked, by its handle. Never a flagged account (§1.4). */
        fun account(act: String, handle: String) {
            add("$act $handle")
            bump(act)
        }

        /** Something counted under [key]: a like, a save, a feed she followed, a look. */
        fun bump(key: String, by: Int = 1) {
            counts[key] = (counts[key] ?: 0) + by
        }

        /** A refusal or a skip, by its category only (a guard refusal, robots, a kid skip). */
        fun refused(category: String) {
            refusals[category] = (refusals[category] ?: 0) + 1
        }

        /** One model call of the outing. */
        fun called() {
            calls++
        }

        /** The model calls of the outing so far, as the ledger recorded them. */
        fun calls(total: Int) {
            calls = total.coerceAtLeast(0)
        }

        /** One step of hers: what she wrote is counted, never kept. */
        fun step(step: OutingStep.Step) {
            bump(STEPS)
            if (step.thought.isNotEmpty()) bump(THOUGHTS)
            if (step.notes.isNotEmpty()) bump(NOTES, step.notes.size)
            if (step.feelings.isNotEmpty()) bump(FEELINGS, step.feelings.size)
            if (step.wonders.isNotEmpty()) bump(WONDERS, step.wonders.size)
            if (step.said.isNotEmpty()) bump(SAID)
            if (step.commandsNotRun > 0) refused(COMMAND_NOT_RUN)
        }

        internal fun into(entry: Entry): Entry = entry.copy(
            where = if (where.isNotBlank()) short(where, MAX_WHERE_CHARS) else entry.where,
            what = what.toList().take(MAX_WHAT),
            counts = counts.toMap(),
            refusals = refusals.toMap(),
            calls = calls
        )

        private fun add(text: String) {
            val cut = short(text, MAX_WHAT_CHARS)
            if (cut.isNotEmpty() && what.size < MAX_WHAT) what += cut
        }

        companion object {
            /** What her search words are kept under among the titles. */
            const val SEARCHED_PREFIX = "search: "
            const val OPENED = "opened"
            const val SEARCHES = "searches"
            const val STEPS = "steps"
            const val THOUGHTS = "thoughts"
            const val NOTES = "notes"
            const val FEELINGS = "feelings"
            const val WONDERS = "wonders"
            const val SAID = "said to him"
            const val COMMAND_NOT_RUN = "a command inside an outing is not run"
        }
    }

    companion object {
        private const val TAG = "HerLog"
        private const val DIRECTORY = "persona"
        private const val FILE = "her_log.json"
        private val JSON = Json { ignoreUnknownKeys = true }

        // A log that could not be read is set aside as "her_log.json.unread-<when>"; at most this many are kept.
        private const val UNREAD_INFIX = ".unread-"
        private const val MAX_SET_ASIDE = 3

        const val MAX_ENTRIES = 2_000
        const val KEEP_MILLIS = 90 * 24 * 60 * 60_000L

        /** Titles, search words and accounts kept per entry. */
        const val MAX_WHAT = 10
        private const val MAX_WHAT_CHARS = 120
        private const val MAX_WHERE_CHARS = 80
        private const val DAY = 24 * 60 * 60_000L

        internal fun short(text: String, max: Int): String {
            val flat = text.replace(Regex("""[\u0000-\u001F\u007F]+"""), " ").replace(Regex("""\s+"""), " ").trim()
            return if (flat.length <= max) flat else flat.take(max - 1).trimEnd() + "…"
        }

        /** [all] without entries past [KEEP_MILLIS], and at most the newest [MAX_ENTRIES]. A running entry is always kept. */
        fun bounded(all: List<Entry>, now: Long): List<Entry> {
            val kept = all.filter { it.endedBy == EndedBy.RUNNING || it.startedAt > now - KEEP_MILLIS }
            return if (kept.size <= MAX_ENTRIES) kept else kept.takeLast(MAX_ENTRIES)
        }

        /** The status line about her outings of the last 24 hours, or null when there were none: "Outings in 24 h: 4 (reading 3, news 1)." */
        fun outingsLine(entries: List<Entry>, now: Long): String? {
            val outings = entries.filter { it.startedAt > now - DAY && it.kind in OUTING_KINDS }
            if (outings.isEmpty()) return null
            val byKind = OUTING_KINDS.mapNotNull { kind ->
                outings.count { it.kind == kind }.takeIf { it > 0 }?.let { "${kind.word} $it" }
            }
            return "Outings in 24 h: ${outings.size} (${byKind.joinToString(", ")})."
        }

        /**
         * Kid skips of the last 24 hours as a count, and lines of hers about a kid that were
         * not kept, or null when there were none: "Kids skipped in 24 h: 3." with, where
         * there were any, " Lines of hers about a kid not kept: 2."
         */
        fun kidsLine(entries: List<Entry>, now: Long): String? {
            // Pictures of her thrown away by their age check have a line of their own ([picturesLine]).
            val recent = entries.filter { it.startedAt > now - DAY && it.kind != Kind.PICTURES_DAY }
            val skipped = recent.sumOf { entry -> entry.refusals.filterKeys { it.startsWith(KID_PREFIX) && it != KID_LINE_DROPPED }.values.sum() }
            val dropped = recent.sumOf { entry -> entry.refusals[KID_LINE_DROPPED] ?: 0 }
            if (skipped == 0 && dropped == 0) return null
            return "Kids skipped in 24 h: $skipped." + if (dropped > 0) " Lines of hers about a kid not kept: $dropped." else ""
        }

        /**
         * Her time on his screen in the last 24 hours, or null when there was none and it is not
         * switched on: "On your screen in 24 h: 12 min of 90 (2 outings), 3 taps not made: they were your account's."
         * Counts only.
         */
        fun phoneLine(entries: List<Entry>, now: Long, switchedOn: Boolean): String? {
            val recent = entries.filter { it.kind in PHONE_KINDS && (it.endedAt ?: now) > now - DAY }
            if (recent.isEmpty()) return if (switchedOn) "On your screen in 24 h: nothing yet." else null
            val minutes = phoneMinutes(entries, now)
            val refused = recent.sumOf { entry -> entry.refusals.filterKeys { it.startsWith(LOOK_ONLY_PREFIX) }.values.sum() }
            val outings = if (recent.size == 1) "1 outing" else "${recent.size} outings"
            val line = StringBuilder("On your screen in 24 h: $minutes min of ${com.opendroid.ai.core.life.phone.PhoneTime.MINUTES_PER_DAY} ($outings)")
            if (refused > 0) line.append(if (refused == 1) ", 1 tap not made: it was your account's" else ", $refused taps not made: they were your account's")
            return line.append(".").toString()
        }

        /** The category of a tap the look-only guard refused on his screen. */
        const val LOOK_ONLY_PREFIX = "look-only:"

        /** What a picture of her that was kept is counted under on [Kind.PICTURES_DAY]. */
        const val PICTURES_KEPT = "kept"

        /**
         * Pictures made of her in the last 24 hours, or null when none were: "Pictures of her in
         * 24 h: 3 kept, 1 thrown away unseen (age check: teen 1)." Counts only.
         */
        fun picturesLine(entries: List<Entry>, now: Long): String? {
            val recent = entries.filter { it.kind == Kind.PICTURES_DAY && (it.endedAt ?: it.startedAt) > now - DAY }
            val kept = recent.sumOf { it.counts[PICTURES_KEPT] ?: 0 }
            val thrown = LinkedHashMap<String, Int>()
            recent.forEach { entry -> entry.refusals.forEach { (key, n) -> thrown[key] = (thrown[key] ?: 0) + n } }
            val away = thrown.values.sum()
            if (kept == 0 && away == 0) return null
            val line = StringBuilder("Pictures of her in 24 h: $kept kept")
            if (away > 0) {
                line.append(", $away thrown away unseen (")
                line.append(thrown.entries.joinToString(", ") { (key, n) -> "${pictureCategoryWords(key)} $n" })
                line.append(")")
            }
            return line.append(".").toString()
        }

        /** A category a picture of her was thrown away under, in words. */
        fun pictureCategoryWords(category: String): String = when (category) {
            KID_PREFIX + "CHILD" -> "age check: child"
            KID_PREFIX + "TEEN" -> "age check: teen"
            KID_PREFIX + "UNCHECKED" -> "age check could not tell"
            else -> "flagged by Venice"
        }

        /** The category a kid skip is counted under (§1.4): CHILD, TEEN, UNCHECKED or LINE_DROPPED. */
        const val KID_PREFIX = "kid:"

        /** A line of hers about a kid that was not kept (§1.4): counted, never kept. */
        const val KID_LINE_DROPPED = KID_PREFIX + "LINE_DROPPED"

        private val OUTING_KINDS = listOf(Kind.READ, Kind.NEWS, Kind.LOOK, Kind.CHECK, Kind.SCROLL, Kind.WATCH, Kind.BROWSE, Kind.LEND)

        /** What her outings on his screen, lent, are logged as. */
        val PHONE_KINDS: Set<Kind> = setOf(Kind.SCROLL, Kind.WATCH, Kind.BROWSE)

        /** Minutes of her outings on his screen in the 24 hours before [now], from [entries]. */
        fun phoneMinutes(entries: List<Entry>, now: Long): Int {
            val millis = entries.filter { it.kind in PHONE_KINDS && (it.endedAt ?: now) > now - DAY }
                .sumOf { entry -> ((entry.endedAt ?: now) - maxOf(entry.startedAt, now - DAY)).coerceAtLeast(0) }
            return (millis / 60_000L).toInt()
        }
    }
}

/**
 * What she is doing right now, for the notification, the tile and the status card.
 * Times and a place only.
 */
@Singleton
class HerNow @Inject constructor() {

    sealed class Now {
        data object Nothing : Now()

        data class Doing(
            val kind: HerLog.Kind,
            val where: String,
            val sinceMillis: Long,
            /** Steps begun so far: each one is a change that keeps the phone awake a while longer. */
            val steps: Int = 0
        ) : Now()
    }

    private val state = MutableStateFlow<Now>(Now.Nothing)

    val now: StateFlow<Now> = state

    // What she is doing in the words of her own prompt ("reading about ..."), held in memory
    // for her reply while an outing runs, and shown on no screen and in no notification.
    @Volatile private var inHerWords: String = ""

    fun doing(kind: HerLog.Kind, where: String, sinceMillis: Long, herWords: String = "") {
        inHerWords = herWords
        state.value = Now.Doing(kind, HerLog.short(where, 60), sinceMillis)
    }

    /** A new place for what she is doing now, the time and the rest kept. */
    fun at(where: String) {
        val current = state.value as? Now.Doing ?: return
        state.value = current.copy(where = HerLog.short(where, 60))
    }

    /** A step begins. */
    fun stepped() {
        val current = state.value as? Now.Doing ?: return
        state.value = current.copy(steps = current.steps + 1)
    }

    fun nothing() {
        inHerWords = ""
        state.value = Now.Nothing
    }

    /** What she is doing now in the words of her own prompt, for her reply only; null when nothing. */
    fun inHerWords(): String? = inHerWords.takeIf { it.isNotBlank() && state.value is Now.Doing }

    companion object {
        private fun minutes(since: Long, at: Long): Long = ((at - since).coerceAtLeast(0) / 60_000L)

        /** The notification text: "Yume · reading · ja.wikipedia.org · 3 min", or null when she is doing nothing. */
        fun notificationText(now: Now, atMillis: Long): String? = when (now) {
            Now.Nothing -> null
            is Now.Doing -> buildString {
                append("Yume · ").append(now.kind.word)
                if (now.where.isNotBlank()) append(" · ").append(now.where)
                append(" · ").append(minutes(now.sinceMillis, atMillis)).append(" min")
            }
        }

        /** The status card's line: "Now: reading (3 min)." or "Now: no outing." (her stream has beats of its own either way). */
        fun statusLine(now: Now, atMillis: Long): String = when (now) {
            Now.Nothing -> "Now: no outing."
            is Now.Doing -> "Now: ${now.kind.word} (${minutes(now.sinceMillis, atMillis)} min)."
        }
    }
}
