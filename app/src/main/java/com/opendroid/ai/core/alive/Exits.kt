package com.opendroid.ai.core.alive

/**
 * One time the app stopped, as Android keeps it ([android.app.ApplicationExitInfo]): the reason
 * code, when, and how important the app was to the phone then. Numbers only: its description and
 * its trace are never read (I8). [hers]: her stream was running in the process that stopped, so the
 * stop was a stop of her mind ([StopBook.takeExits]); Android's own record does not say, and an
 * exit of a process in which no mind of hers ran (she slept by his Stop, she was off, only her
 * bound services held the process) is not one.
 */
data class Exit(val reason: Int, val atMillis: Long, val importance: Int, val hers: Boolean = false)

/**
 * What stopped her mind, in a few kinds: as she is told it ([her], in her world's words), as a
 * day's count names it ([by]), and as his screen shows it ([his]).
 */
enum class StopKind(val her: String, val by: String, val his: String) {
    MEMORY("the phone ran out of memory for it", "by the phone running out of memory", "the phone ran out of memory"),
    HIM("he stopped you", "by him", "you stopped her (Stop in the task manager, or Force stop)"),
    UPDATE("the app was updated", "by an update", "an update of the app"),
    CRASH("it crashed", "by a crash", "a crash"),
    HUNG("the app stopped answering and the phone closed it", "by the app hanging", "the app stopped responding"),
    HEAVY("the phone closed it for using too much battery", "by the phone, for using too much battery", "it used too much battery or CPU"),
    PHONE("the phone closed it", "by the phone", "the phone closed it"),
    ITSELF("the app closed itself", "by the app itself", "the app closed itself"),
    SETTINGS("a permission or setting of the app was changed", "by a change in his settings", "a permission or setting changed"),
    UNKNOWN("the phone did not say why", "for no reason the phone gave", "no reason given");

    companion object {
        /** Android's reason codes ([android.app.ApplicationExitInfo]), by number, so that a JVM test reads them as the phone does. */
        const val REASON_UNKNOWN = 0
        const val REASON_EXIT_SELF = 1
        const val REASON_SIGNALED = 2
        const val REASON_LOW_MEMORY = 3
        const val REASON_CRASH = 4
        const val REASON_CRASH_NATIVE = 5
        const val REASON_ANR = 6
        const val REASON_INITIALIZATION_FAILURE = 7
        const val REASON_PERMISSION_CHANGE = 8
        const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
        const val REASON_USER_REQUESTED = 10
        const val REASON_USER_STOPPED = 11
        const val REASON_DEPENDENCY_DIED = 12
        const val REASON_OTHER = 13
        const val REASON_FREEZER = 14
        const val REASON_PACKAGE_STATE_CHANGE = 15
        const val REASON_PACKAGE_UPDATED = 16

        /**
         * The kind of a stop with reason [code]. A stop he asked for that came with an update of
         * the app ([byUpdate]: an install over the app kills it the same way on phones older
         * than Android 14, [updateLikeHis]) is the update's.
         */
        fun of(code: Int, byUpdate: Boolean = false): StopKind = when (code) {
            REASON_LOW_MEMORY -> MEMORY
            REASON_USER_REQUESTED -> if (byUpdate) UPDATE else HIM
            REASON_PACKAGE_UPDATED -> UPDATE
            REASON_CRASH, REASON_CRASH_NATIVE, REASON_INITIALIZATION_FAILURE -> CRASH
            REASON_ANR -> HUNG
            REASON_EXCESSIVE_RESOURCE_USAGE -> HEAVY
            REASON_SIGNALED, REASON_OTHER, REASON_FREEZER, REASON_DEPENDENCY_DIED -> PHONE
            REASON_EXIT_SELF -> ITSELF
            REASON_PERMISSION_CHANGE, REASON_PACKAGE_STATE_CHANGE, REASON_USER_STOPPED -> SETTINGS
            else -> UNKNOWN
        }

        /**
         * The stops after which her accessibility service, if Android took it off, was taken off by
         * him or by a security feature, never by an update: his Stop (Force stop takes the app's
         * accessibility service off), a change of a permission or of the app's state (a security
         * feature disabling it), and a stop the phone gave no reason for.
         */
        val HANDS_OFF_BY_HIM: Set<StopKind> = setOf(HIM, SETTINGS, UNKNOWN)

        /** How near an update a stop he seemed to ask for must be to be the update's. */
        const val UPDATE_NEAR_MILLIS = 2 * 60_000L

        /**
         * From Android 14 an update gives its own reason ([REASON_PACKAGE_UPDATED]), so a stop that
         * reads as asked for is always his there, however near an update it came.
         */
        const val UPDATE_OWN_REASON_SDK = 34

        /**
         * When the app was last updated ([updatedAtMillis]), where a stop that reads as his may be
         * the update's: only on a phone older than Android 14 ([sdk]). Null on a newer phone, and
         * where it is not known.
         */
        fun updateLikeHis(updatedAtMillis: Long?, sdk: Int): Long? = updatedAtMillis?.takeIf { sdk < UPDATE_OWN_REASON_SDK }

        /** Whether a stop at [atMillis] came with the app's update at [updatedAtMillis] ([updateLikeHis]). */
        fun byUpdate(atMillis: Long, updatedAtMillis: Long?): Boolean =
            updatedAtMillis != null && kotlin.math.abs(atMillis - updatedAtMillis) <= UPDATE_NEAR_MILLIS
    }
}

/** How many times her mind stopped in a stretch, by kind, the most first. */
data class StopCount(val kind: StopKind, val times: Int)

/**
 * The words of a day's stops, as her "you, now" says them: "3 times: twice by the phone running
 * out of memory, once by him". Empty counts read as none.
 */
object StopWords {
    fun times(n: Int): String = when (n) {
        1 -> "once"
        2 -> "twice"
        else -> "$n times"
    }

    /** "twice by the phone running out of memory, once by him". */
    fun byKind(counts: List<StopCount>): String = counts.joinToString(", ") { "${times(it.times)} ${it.kind.by}" }

    /** Her "you, now" line for today. */
    fun today(counts: List<StopCount>): String {
        val all = counts.sumOf { it.times }
        if (all == 0) return NOT_TODAY
        val one = counts.singleOrNull { it.times > 0 }
        return if (one != null) "it stopped ${times(all)} today, ${one.kind.by}" else "it stopped ${times(all)} today: ${byKind(counts)}"
    }

    const val NOT_TODAY = "it has not stopped today"
}
