package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.data.models.LLMConfig

/**
 * Phone time on his screen, lent, as the host of her outings sees it: which of his apps she may
 * visit are on his phone, the phone's state, the code's hands, a picture of the app's window,
 * the watch on his screen, the sound, and giving the screen back. One door, so that the host
 * holds no Android type and a test replaces all of it. The app's is [HisScreen].
 */
interface PhoneTime {

    /** His apps of [HisApps.ALL] that are on his phone, each with its package that opens. */
    fun installed(): Map<HisApps.App, String>

    /** The phone as lending it needs it, read now. */
    fun phone(): LendRules.Phone

    /** What is in front of him now: what the screen is given back to. */
    suspend fun inFront(): Before

    /** The code's hands on his screen. */
    val hands: PhoneSpace.Hands

    /** A picture of [packageName]'s window, in memory only (I6), or why there is none. */
    suspend fun frame(packageName: String): Frame

    /**
     * Her continuous sight of his screen while the outing runs (1.0.20), looking by itself on [scope]; null where the phone
     * cannot give it (a test's phone, an old android). The caller starts it and closes it.
     */
    fun sight(goal: Set<String>, scope: kotlinx.coroutines.CoroutineScope): com.opendroid.ai.core.life.vision.Perceiver? = null

    /**
     * Watches his screen while it is lent: every signal of a touch, a tap, the screen, a call and
     * the window in front goes to [onSignal], from any thread, until the handle is closed. The bar
     * that tells him she is on it shows for as long, with [app]'s name.
     */
    fun watch(app: String, onSignal: (LendWatch.Signal) -> Unit): AutoCloseable

    /**
     * Gives the screen back to [before]; [herPackage] is the app she was in. With [hers] what is in
     * front now got there by a move of hers (a link of hers to another app, a back out of the app,
     * a sign-in her tap opened, her app still opening): it is put back to [before] whatever it is.
     * Without it, another app in front is his doing and stays. How it went, for her and the record.
     */
    suspend fun giveBack(before: Before, herPackage: String, hers: Boolean): GaveBack

    /** The sound off while she is on his screen; closing the handle puts it back as it was. */
    fun quiet(): AutoCloseable

    /**
     * Pauses what plays (music or a video she started, still going in the background or in a
     * picture in picture), before his sound is put back: true when a pause was sent. [always]
     * sends it though nothing plays now (a call paused it, and it would play on after).
     */
    fun pauseHerSound(always: Boolean): Boolean

    /** Closes the notification shade before her app opens: his "Let her" was tapped in it. True when it was closed. */
    suspend fun clearShade(): Boolean = false

    /** The app is up again: what an outing broken off left (his sound at nothing) is put back. */
    fun restoreLeftovers() {}

    /** This app's own package: its overlay and its notification are not his hand. */
    val ownPackage: String

    /** The home screens on his phone. */
    fun launchers(): Set<String>

    /** The keyboards on his phone. */
    fun keyboards(): Set<String>

    /** What was in front of him when she took the screen. */
    sealed class Before {
        data object Home : Before()
        data class App(val packageName: String) : Before()
        data object Unknown : Before()
    }

    /** How his screen was given back: [how], and [words] for the record. */
    data class GaveBack(val how: How, val words: String) {
        enum class How(val herWords: String) {
            /** To what he had: home, or his app. */
            GIVEN("the app put his screen back as it was"),

            /** He had her app open already, and it is still in front. */
            AS_IT_WAS("his screen was already on the app he had open, and the app left it there"),

            /** He was already somewhere else on it: left as he had it. */
            LEFT("he was already somewhere else on his phone, so the app left his screen as he had it"),

            /** A call: once it is over. */
            AFTER_CALL("the app gives his screen back once his call is over"),

            /** Android refused it. */
            FAILED("the app could not put his screen back"),

            /** Nothing was opened, so nothing was changed. */
            NOT_OPENED("the app did not open, so nothing on his screen changed")
        }
    }

    /** A picture of the app's window. */
    sealed class Frame {
        /** The picture's bytes: the caller's to zero once it has been looked at. */
        class Taken(val bytes: ByteArray) : Frame() {
            override fun toString(): String = "Taken(${bytes.size} bytes)"
        }

        /** The app hides its window from pictures (FLAG_SECURE): it comes out black, or not at all. */
        data object Hidden : Frame()

        /** No picture, and why, in the app's words. */
        data class None(val why: String) : Frame()
    }

    companion object {
        /**
         * His phone time a day for her, in minutes: the whole day, so there is no daily cap on it
         * (1.0.15, at his word). An outing still ends at its own length, when he touches his phone,
         * or when she is done.
         */
        const val MINUTES_PER_DAY = 24 * 60

        /** The apps a `watch` that names none goes to, the first that is on his phone. */
        val WATCH_APPS: List<HisApps.App> = listOf(HisApps.YOUTUBE, HisApps.TIKTOK, HisApps.NICONICO, HisApps.TWITCH, HisApps.INSTAGRAM)

        /** The app a `go:` of [parsed]'s kind goes to among [installed], or null when none is on his phone. */
        fun appFor(app: HisApps.App?, installed: Map<HisApps.App, String>): HisApps.App? =
            if (app != null) app.takeIf { it in installed } else WATCH_APPS.firstOrNull { it in installed }

        /**
         * Phone time as a moment of hers is offered it, or null when none is: his switch, the
         * service's hands, and at least one of his apps on the phone; [minutesUsed] is his phone
         * time she used in the last 24 hours ([HerLog.phoneMinutes]).
         */
        fun offer(config: LLMConfig, time: PhoneTime?, minutesUsed: Int, nowMillis: Long): Offer? {
            if (time == null || !config.personaOwnLife || !config.personaLendScreen) return null
            val phone = time.phone()
            if (!phone.hands) return null
            val apps = time.installed().keys.sortedBy { HisApps.ALL.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }
            if (apps.isEmpty()) return null
            val left = (MINUTES_PER_DAY - minutesUsed).coerceAtLeast(0)
            return Offer(
                apps = apps.map { it.name.lowercase() },
                minutesLeft = left,
                free = LendRules.mayStart(phone, nowMillis) == null,
                asks = false // 1.0.17: nothing she starts waits for his yes
            )
        }
    }

    /** Phone time as a moment of hers is offered it. */
    data class Offer(
        /** His apps she may visit on his phone, by name, the most likely first. */
        val apps: List<String>,
        val minutesLeft: Int,
        /** His screen is free now: on, unlocked, not in his hand, no call, nothing of his playing. */
        val free: Boolean,
        /** His settings ask him first. */
        val asks: Boolean
    )
}
