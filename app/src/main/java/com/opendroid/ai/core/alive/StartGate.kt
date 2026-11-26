package com.opendroid.ai.core.alive

/**
 * The one gate every start of hers passes first (OS_PLAN §4.2, I17), before any foreground
 * service, microphone, camera, voice or beat: a boot, an update, every ring of her clock and of
 * her heartbeat, the backstop of her own time, a restart of her service by Android, her service's
 * own start, and her seat behind his side key.
 *
 * Each look ([look]) first reads what Android says of how the app last stopped: a stop he asked
 * for (Stop in the task manager, Force stop) puts her to sleep by his Stop, from the moment it
 * happened, unless it came with an update on a phone that gives an update's stop as his (older
 * than Android 14, [StopKind.updateLikeHis]). Then:
 *  - before his first unlock after a reboot her sealed stores cannot be read: nothing starts
 *    ([Decision.LOCKED]), and her next stream is told how long she was asleep until he unlocked;
 *  - while she sleeps by his Stop nothing of hers starts ([Decision.ASLEEP]): no watchdog, alarm,
 *    job, boot or update brings her back;
 *  - otherwise she may start ([Decision.GO]).
 *
 * Only he wakes her ([heCalls]): he opens her app, presses her button, or calls her up with the
 * side key while the phone is unlocked. Pure: the phone is behind [Phone], and the record is a [StopBook].
 */
class StartGate(private val book: StopBook, private val phone: Phone, private val clock: () -> Long = System::currentTimeMillis) {

    /** What the phone says, read at each look. */
    interface Phone {
        /** He has unlocked the phone since it last started. */
        fun unlocked(): Boolean

        /** The stops Android keeps for the app: numbers only. */
        fun exits(): List<Exit>

        /** When the app was last installed or updated; null where not known. */
        fun updatedAt(): Long?

        /** The phone's Android, as its SDK number. */
        fun sdk(): Int

        /** The phone's count of its boots, where it gives one. */
        fun bootCount(): Int?

        /** When the phone last started, on the wall clock. */
        fun bootAt(): Long
    }

    /**
     * Where a start comes from: a name for the log and the tests, never anyone's words. [CALLED_UP_LOCKED] is his side
     * button held behind his lock screen, which proves nothing of who holds the phone, so it wakes nothing ([heCalls] is
     * only for the button with the phone unlocked).
     */
    enum class Path {
        BOOT, UPDATE, CLOCK, HEARTBEAT, TIME_CHANGED, BACKSTOP, SERVICE, STICKY_RESTART, MIND, SEAT_CREATE, SEAT_READY, CALLED_UP_LOCKED
    }

    enum class Decision { GO, ASLEEP, LOCKED }

    /**
     * Whether a start by [path] may go on. Before his first unlock only the device-protected
     * record is touched, and nothing is read of how the app stopped.
     */
    fun mayStart(path: Path): Decision {
        if (!phone.unlocked()) return Decision.LOCKED
        look()
        return if (book.asleep()) Decision.ASLEEP else Decision.GO
    }

    /** Whether she sleeps by his Stop now, after a look at how the app last stopped. */
    fun asleep(): Boolean {
        if (!phone.unlocked()) return true
        look()
        return book.asleep()
    }

    /**
     * He opened her app or called her up ([by]): a sleep of his Stop ends here, and her next stream
     * is told it. Before his first unlock nothing can run, his call included.
     */
    fun heCalls(by: WokeBy): Decision {
        if (!phone.unlocked()) return Decision.LOCKED
        look()
        book.wake(clock(), by)
        return Decision.GO
    }

    /** He tapped her Stop in the app: she sleeps from now until he opens her or calls her up. */
    fun hisStop() {
        book.putToSleep(clock(), SleepHow.IN_THE_APP)
    }

    /**
     * Reads how the app last stopped and which boot the phone is in, into the record. A stop he
     * asked for, among the ones not seen before, puts her to sleep from when it happened. Such a
     * stop, or one that came with a change of his settings, may have taken her accessibility
     * service off with it (Android does so on his Force stop, after the app is gone): the record
     * keeps that it went off by him or by a security feature, so the app never puts it back (I20).
     */
    fun look() {
        val now = clock()
        val updatedAt = updateLikeHis()
        val fresh = book.takeExits(phone.exits(), now).map { it to StopKind.of(it.reason, StopKind.byUpdate(it.atMillis, updatedAt)) }
        fresh.firstOrNull { (_, kind) -> kind == StopKind.HIM }?.let { (exit, _) -> book.putToSleep(exit.atMillis, SleepHow.ON_THE_PHONE) }
        if (fresh.any { (_, kind) -> kind in StopKind.HANDS_OFF_BY_HIM }) book.handsTurnedOff()
        book.noteBoot(phone.bootCount(), phone.bootAt(), now)
    }

    /** The update a stop that reads as his may belong to, on this phone ([StopKind.updateLikeHis]). */
    fun updateLikeHis(): Long? = StopKind.updateLikeHis(phone.updatedAt(), phone.sdk())
}
