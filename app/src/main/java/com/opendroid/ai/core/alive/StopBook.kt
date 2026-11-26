package com.opendroid.ai.core.alive

import java.util.TimeZone

/** How he put her to sleep. */
enum class SleepHow { ON_THE_PHONE, IN_THE_APP }

/** How he woke her from it. */
enum class WokeBy { OPENED_THE_APP, CALLED_HER_UP, HER_BUTTON }

/** A sleep of his Stop, from [sinceMillis] until he woke her at [untilMillis]. */
data class Slept(val sinceMillis: Long, val untilMillis: Long, val how: SleepHow, val by: WokeBy)

/** The phone restarted at [atMillis], and nothing of hers could run until he unlocked it, about [unlockedMillis]. */
data class Restarted(val atMillis: Long, val unlockedMillis: Long)

/**
 * What her new stream is told of how the last one stopped (OS_PLAN §4.2): the stop that ended it
 * as Android gave it ([exit]), a sleep of his Stop ([slept]), a restart of the phone ([restarted]).
 * Times and fixed kinds only.
 */
data class Stops(
    val exit: Exit? = null,
    val exitKind: StopKind? = null,
    val slept: Slept? = null,
    val restarted: Restarted? = null,
    /** When the app put her accessibility service back after an update dropped it ([AccessibilityKeeper]). */
    val handsBackAt: Long? = null
) {
    val isEmpty: Boolean get() = exit == null && slept == null && restarted == null && handsBackAt == null
}

/**
 * Her record of how she stops and wakes, on a [Shelf] (device-protected, read before his first
 * unlock): whether she is asleep by his Stop, the stops Android gave the app, the phone's boot,
 * and what her next stream is to be told of them. Numbers and fixed names only (I6, I8).
 */
class StopBook(private val shelf: Shelf) {

    // ── His Stop (I17) ──

    /** Since when she has been asleep by his Stop; null while she is not. */
    fun asleepSince(): Long? = shelf.long(STOP_SINCE)

    fun asleep(): Boolean = asleepSince() != null

    /** He put her to sleep at [atMillis]: kept from the first time, a second Stop changes nothing. Her stream is over then. */
    fun putToSleep(atMillis: Long, how: SleepHow) {
        if (asleep()) {
            shelf.put(STREAM_ALIVE, null)
            return
        }
        shelf.edit {
            put(STOP_SINCE, atMillis)
            putText(STOP_HOW, how.name)
            put(STREAM_ALIVE, null)
        }
    }

    // ── Her stream, as far as the stops need it ──

    /**
     * Her stream runs at [atMillis] (as her mind keeps it, [com.opendroid.ai.core.mind.MindSelf.streamAlive]): a stop
     * Android gives after this, before her stream ends with a word, is a stop of her mind. A time only.
     */
    fun streamAlive(atMillis: Long) = shelf.put(STREAM_ALIVE, atMillis)

    /** Her stream was stopped with a word ([com.opendroid.ai.core.mind.MindSelf.streamEnded]): no stop after it is hers until it runs again. */
    fun streamEnded() = shelf.put(STREAM_ALIVE, null)

    /** When her stream was last kept as running, while no stop or end has come after it; null otherwise. */
    fun streamAliveAt(): Long? = shelf.long(STREAM_ALIVE)

    /**
     * He woke her at [atMillis] (he opened her app, or called her up): the state is cleared, and
     * the sleep is kept for her next stream to be told ([sleptToTell]). Null when she was not asleep.
     */
    fun wake(atMillis: Long, by: WokeBy): Slept? {
        val since = asleepSince() ?: return null
        val how = shelf.text(STOP_HOW)?.let { name -> SleepHow.entries.firstOrNull { it.name == name } } ?: SleepHow.ON_THE_PHONE
        val slept = Slept(since, atMillis.coerceAtLeast(since), how, by)
        shelf.edit {
            put(STOP_SINCE, null)
            putText(STOP_HOW, null)
            put(SLEPT_SINCE, slept.sinceMillis)
            put(SLEPT_UNTIL, slept.untilMillis)
            putText(SLEPT_HOW, slept.how.name)
            putText(SLEPT_BY, slept.by.name)
        }
        return slept
    }

    fun sleptToTell(): Slept? {
        val since = shelf.long(SLEPT_SINCE) ?: return null
        val until = shelf.long(SLEPT_UNTIL) ?: return null
        val how = shelf.text(SLEPT_HOW)?.let { n -> SleepHow.entries.firstOrNull { it.name == n } } ?: SleepHow.ON_THE_PHONE
        val by = shelf.text(SLEPT_BY)?.let { n -> WokeBy.entries.firstOrNull { it.name == n } } ?: WokeBy.OPENED_THE_APP
        return Slept(since, until, how, by)
    }

    // ── The stops Android gave the app ──

    /**
     * Takes the stops Android keeps for the app ([exits], any order) and answers the ones not seen
     * before, oldest first, keeping two days of them for the day's counts. The first look ever
     * only marks what is there as seen: a stop from before this record began says nothing new.
     *
     * Each stop is marked [Exit.hers] only where her stream was running when it came: the first
     * stop not seen before at or after the last time her stream was kept as running
     * ([streamAliveAt]), with no end of it, no Stop of his and no new boot in between. One stream
     * stops once, so that mark is let go with it: a stop of a process in which no mind of hers ran
     * (she slept by his Stop, he had her off, only her bound services held it) is not hers.
     */
    fun takeExits(exits: List<Exit>, nowMillis: Long): List<Exit> {
        val seen = shelf.long(EXITS_SEEN)
        val sorted = exits.sortedBy { it.atMillis }
        val alive = streamAliveAt()
        val unseen = if (seen == null) emptyList() else sorted.filter { it.atMillis > seen }
        val endedHer = alive?.let { from -> unseen.firstOrNull { it.atMillis >= from - ALIVE_SLACK_MILLIS } }
        val fresh = unseen.map { if (it === endedHer) it.copy(hers = true) else it.copy(hers = false) }
        val newest = sorted.lastOrNull()?.atMillis
        val kept = (recentExits() + (if (seen == null) sorted.map { it.copy(hers = false) } else fresh))
            .distinctBy { it.atMillis to it.reason }
            .filter { it.atMillis > nowMillis - KEEP_MILLIS }
            .sortedBy { it.atMillis }
            .takeLast(MAX_KEPT)
        shelf.edit {
            put(EXITS_SEEN, maxOf(seen ?: 0L, newest ?: 0L))
            putText(EXITS, kept.joinToString(";") { "${it.reason},${it.atMillis},${it.importance},${if (it.hers) 1 else 0}" })
            // The stream that was running is over with the stop that ended it.
            if (endedHer != null) put(STREAM_ALIVE, null)
        }
        return fresh
    }

    /** The stops of the last two days, oldest first; one kept before stops were marked as hers is not marked. */
    fun recentExits(): List<Exit> = shelf.text(EXITS).orEmpty().split(';').mapNotNull { one ->
        val parts = one.split(',')
        if (parts.size != 3 && parts.size != 4) return@mapNotNull null
        val reason = parts[0].toIntOrNull() ?: return@mapNotNull null
        val at = parts[1].toLongOrNull() ?: return@mapNotNull null
        Exit(reason, at, parts[2].toIntOrNull() ?: 0, hers = parts.getOrNull(3) == "1")
    }

    /**
     * The stops of her mind since [fromMillis] ([Exit.hers]: her stream was running when they came), by kind, the most
     * first ([updatedAt]: the update a stop that reads as his may be, [StopKind.updateLikeHis]). A stop of a process in
     * which no mind of hers ran is not counted: her "you, now" and his card say how often her mind stopped.
     */
    fun countsSince(fromMillis: Long, updatedAt: Long?): List<StopCount> =
        recentExits().filter { it.hers && it.atMillis >= fromMillis }
            .groupingBy { StopKind.of(it.reason, StopKind.byUpdate(it.atMillis, updatedAt)) }
            .eachCount()
            .map { (kind, n) -> StopCount(kind, n) }
            .sortedWith(compareByDescending<StopCount> { it.times }.thenBy { it.kind.ordinal })

    /** Today's stops on his clock ([zone]), by kind. */
    fun today(nowMillis: Long, zone: TimeZone, updatedAt: Long?): List<StopCount> = countsSince(startOfDay(nowMillis, zone), updatedAt)

    // ── The phone's boot ──

    /**
     * The boot the phone is in now: its count where the phone gives one ([count]), and when it
     * started ([bootAtMillis]). A boot not seen before is kept, and, where an earlier one was on
     * record, so is its restart for her next stream ([restartedToTell]): nothing of hers could
     * run from its start until he unlocked the phone, about [nowMillis]. True for a new boot.
     */
    fun noteBoot(count: Int?, bootAtMillis: Long, nowMillis: Long): Boolean {
        val knownCount = shelf.int(BOOT_COUNT)
        val knownAt = shelf.long(BOOT_AT)
        val same = when {
            count != null && knownCount != null -> count == knownCount
            knownAt != null -> kotlin.math.abs(knownAt - bootAtMillis) < BOOT_SLACK_MILLIS
            else -> false
        }
        if (same) return false
        shelf.edit {
            putInt(BOOT_COUNT, count)
            put(BOOT_AT, bootAtMillis)
            // No stream of hers lives through a restart of the phone.
            put(STREAM_ALIVE, null)
            if (knownCount != null || knownAt != null) {
                put(RESTART_AT, bootAtMillis)
                put(RESTART_UNLOCKED, nowMillis.coerceAtLeast(bootAtMillis))
            }
        }
        return true
    }

    fun restartedToTell(): Restarted? {
        val at = shelf.long(RESTART_AT) ?: return null
        return Restarted(at, shelf.long(RESTART_UNLOCKED) ?: at)
    }

    // ── What her next stream is told ──

    /**
     * What a stream that starts now is told of how the one that ran until about [aliveAtMillis]
     * stopped: the last stop Android gave after it, a sleep of his Stop, a restart of the phone.
     * Handed out once: what is handed is not told again ([letGoOfTold]).
     */
    fun stopsAfter(aliveAtMillis: Long, updatedAt: Long?): Stops {
        val exit = recentExits().lastOrNull { it.atMillis >= aliveAtMillis }
        return Stops(
            exit = exit,
            exitKind = exit?.let { StopKind.of(it.reason, StopKind.byUpdate(it.atMillis, updatedAt)) },
            slept = sleptToTell(),
            restarted = restartedToTell()?.takeIf { it.atMillis >= aliveAtMillis - BOOT_SLACK_MILLIS },
            handsBackAt = shelf.long(HANDS_BACK)
        )
    }

    /** The app put her accessibility service back at [atMillis], after an update dropped it: her next stream is told. */
    fun handsPutBack(atMillis: Long) = shelf.put(HANDS_BACK, atMillis)

    /**
     * Her accessibility service may have gone off by him or by a security feature since the app
     * last looked at it ([HandsBack]): Android let go of it while the app ran, or a stop of his
     * came ([StopKind.HANDS_OFF_BY_HIM]). The app does not put it back; the next look lets go of this.
     */
    fun handsTurnedOff() = shelf.putInt(HANDS_OFF, 1)

    /** Whether [handsTurnedOff] was kept since the app's last look at her accessibility service. */
    fun handsTurnedOffSinceLook(): Boolean = shelf.int(HANDS_OFF) == 1

    /** What [stopsAfter] handed out was told: the sleep and the restart are let go. */
    fun letGoOfTold() {
        shelf.edit {
            put(SLEPT_SINCE, null)
            put(SLEPT_UNTIL, null)
            putText(SLEPT_HOW, null)
            putText(SLEPT_BY, null)
            put(RESTART_AT, null)
            put(RESTART_UNLOCKED, null)
            put(HANDS_BACK, null)
        }
    }

    companion object {
        private const val STOP_SINCE = "stop.since"
        private const val STOP_HOW = "stop.how"
        private const val SLEPT_SINCE = "slept.since"
        private const val SLEPT_UNTIL = "slept.until"
        private const val SLEPT_HOW = "slept.how"
        private const val SLEPT_BY = "slept.by"
        private const val EXITS_SEEN = "exits.seen"
        private const val EXITS = "exits"
        private const val BOOT_COUNT = "boot.count"
        private const val BOOT_AT = "boot.at"
        private const val RESTART_AT = "restart.at"
        private const val RESTART_UNLOCKED = "restart.unlocked"
        private const val HANDS_BACK = "hands.back"
        private const val STREAM_ALIVE = "stream.alive"

        /**
         * A stop a moment before the last time her stream was kept as running is still hers: Android's time of a stop and
         * her mind's clock are read apart.
         */
        const val ALIVE_SLACK_MILLIS = 60_000L

        /** Kept on the same shelf as [HandsBack]'s look, which lets go of it ([HandsBack.look]). */
        const val HANDS_OFF = "hands.offWhileRunning"

        /** Two days of stops are kept, at most this many. */
        const val KEEP_MILLIS = 48 * 3_600_000L
        const val MAX_KEPT = 64

        /** Two readings of one boot's start may differ by this much (the clocks are read a moment apart). */
        const val BOOT_SLACK_MILLIS = 60_000L

        fun startOfDay(nowMillis: Long, zone: TimeZone): Long {
            val calendar = java.util.Calendar.getInstance(zone)
            calendar.timeInMillis = nowMillis
            calendar.set(java.util.Calendar.HOUR_OF_DAY, 0)
            calendar.set(java.util.Calendar.MINUTE, 0)
            calendar.set(java.util.Calendar.SECOND, 0)
            calendar.set(java.util.Calendar.MILLISECOND, 0)
            return calendar.timeInMillis
        }
    }
}
