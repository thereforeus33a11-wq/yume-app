package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.life.OutingRules

/**
 * When her ears are open (OWN_LIFE_PLAN phase 3, §1.1). Pure: the phone's state goes in, and
 * what the ears are to do comes out.
 *
 * Open only while all of these hold: her own life on and `personaOpenMic` on; she is awake
 * (I9); the app may use the microphone; the service holds the microphone type (after a start
 * from the background it waits for his tap on Eyes and ears); not muted from the
 * notification; and, with `personaOpenMicOnlyCharging`, the phone charging. They close, and
 * let go of the models, when one of these stops holding; when she lies down to sleep or her
 * ears are switched off, what they overheard is cleared with them.
 *
 * Paused (the microphone let go of, the models kept) during a phone call, with the battery
 * under [OutingRules.EARS_BATTERY_PERCENT] and not charging, and with the phone too hot
 * ([OutingRules.THERMAL_SEVERE] or worse).
 */
object EarsGate {

    /** The phone's state, as the service reads it. */
    data class Input(
        /** Her own life is on (her own time with it) and he switched her ears on. */
        val switchedOn: Boolean,
        val awake: Boolean,
        /** The app may use the microphone (RECORD_AUDIO). */
        val permitted: Boolean,
        /** The service holds the microphone type now. */
        val micHeld: Boolean,
        /** Muted from the notification until then (wall clock); 0 for not muted. */
        val mutedUntil: Long = 0L,
        val nowMillis: Long = 0L,
        /** Only while charging (`personaOpenMicOnlyCharging`). */
        val onlyCharging: Boolean = false,
        val charging: Boolean = true,
        val batteryPercent: Int = 100,
        val thermalStatus: Int = 0,
        /** A phone call is ringing or going on, or another app's call holds the audio. */
        val inCall: Boolean = false,
    )

    /** Why the ears are closed. */
    enum class Closed(val words: String, val clears: Boolean = false) {
        SWITCHED_OFF("switched off", clears = true),
        ASLEEP("she is asleep", clears = true),
        NO_PERMISSION("the app may not use the microphone"),
        NEEDS_TAP("needs one tap (Eyes and ears, on the app's notification)"),
        MUTED("muted from the notification"),
        NOT_CHARGING("only while charging, and the phone is not"),
        SERVICE_DOWN("the app is not running"),
    }

    /** Why the ears are paused: the microphone let go of for a while. */
    enum class Paused(val words: String) {
        CALL("a phone call"),
        BATTERY("the battery is under ${OutingRules.EARS_BATTERY_PERCENT}%"),
        HOT("the phone is too hot"),
        MIC_LENT("you are talking to the phone with the button"),
        SILENCED("another app or a call has the microphone"),
    }

    /** What the ears are to do. */
    sealed class Want {
        data object Open : Want()

        data class Pause(val why: Paused) : Want()

        data class Close(val why: Closed) : Want()
    }

    /** What [input] asks of the ears, the strongest reason first. */
    fun decide(input: Input): Want = when {
        !input.switchedOn -> Want.Close(Closed.SWITCHED_OFF)
        !input.awake -> Want.Close(Closed.ASLEEP)
        !input.permitted -> Want.Close(Closed.NO_PERMISSION)
        !input.micHeld -> Want.Close(Closed.NEEDS_TAP)
        input.mutedUntil > input.nowMillis -> Want.Close(Closed.MUTED)
        input.onlyCharging && !input.charging -> Want.Close(Closed.NOT_CHARGING)
        input.inCall -> Want.Pause(Paused.CALL)
        OutingRules.earsPowerLow(input.batteryPercent) && !input.charging -> Want.Pause(Paused.BATTERY)
        input.thermalStatus >= OutingRules.THERMAL_SEVERE -> Want.Pause(Paused.HOT)
        else -> Want.Open
    }

    /** How long "Mute 1 h" on the notification keeps them closed. */
    const val MUTE_MILLIS = 60 * 60_000L
}

/**
 * What her ears did in one day, in counts only (I8): kept in memory and added to the day's
 * [com.opendroid.ai.core.life.HerLog.Kind.EARS_DAY] entry from time to time. No word, no
 * name, no sound of anything heard: only how many and how long.
 */
class EarsDay {
    private val counts = LinkedHashMap<String, Int>()
    private val sinceFlush = LinkedHashMap<String, Int>()

    @Synchronized
    fun bump(key: String, by: Int = 1) {
        if (by <= 0) return
        counts[key] = (counts[key] ?: 0) + by
        sinceFlush[key] = (sinceFlush[key] ?: 0) + by
    }

    @Synchronized
    fun count(key: String): Int = counts[key] ?: 0

    /** What was counted since the last call, for the log; empty when nothing was. */
    @Synchronized
    fun flush(): Map<String, Int> {
        val out = LinkedHashMap(sinceFlush)
        sinceFlush.clear()
        return out
    }

    /** A new day: the counts start over (what was not flushed is handed back first). */
    @Synchronized
    fun newDay(): Map<String, Int> {
        val out = LinkedHashMap(sinceFlush)
        sinceFlush.clear()
        counts.clear()
        return out
    }

    companion object {
        /** His voice said to her: a message to her. Before his voice is enrolled, any voice said to her. */
        const val TO_HER = "said to her"

        /** His voice not said to her, overheard. */
        const val OVERHEARD = "overheard"

        /** His laughs, coughs and the like. */
        const val HIS_SOUNDS = "his sounds"

        /** A sound near the phone, right after her line, whose voice could not be told. */
        const val NEAR_SOUNDS = "sounds near her"

        /** Another voice that talked to her, while he lets others talk to her. */
        const val OTHERS_TO_HER = "others to her"

        /** Seconds of other voices than his, counted only. */
        const val OTHERS_SECONDS = "others, seconds"

        /** Seconds of talk not to her before his voice was enrolled, counted only. */
        const val ANYONE_SECONDS = "talk not to her, seconds"

        /** Sounds counted only (another voice's, or nobody's). */
        const val SOUNDS_COUNTED = "sounds counted"

        /** He came in over her and she was cut off. */
        const val CUT_HER_OFF = "cut her off"

        /** His voice came in over hers, with her mind live: her own reflex and choice decide what her voice does. */
        const val OVER_HER = "his voice over hers"

        /** A trailing window of his speech read again for her mind as he talked. */
        const val READ_AGAIN = "read again"

        /** Clips of his voice itself handed to her mind as sound, for a brain of hers that hears. */
        const val HIS_VOICE_AS_SOUND = "his voice as sound"

        /** Minutes the microphone was open. */
        const val OPEN_MINUTES = "minutes open"

        /** What was let go of, by why ([Dropped]). */
        fun dropped(why: Dropped): String = "dropped: " + why.name.lowercase().replace('_', ' ')

        /**
         * A day of her ears in a few words, for "Her day": "14 said to her, 3 overheard, his
         * sounds 2, others 6 min, 380 minutes open". Counts only.
         */
        fun text(counts: Map<String, Int>): String = buildList {
            fun n(key: String) = counts[key] ?: 0
            if (n(TO_HER) > 0) add("${n(TO_HER)} said to her")
            if (n(OVERHEARD) > 0) add("${n(OVERHEARD)} overheard")
            if (n(HIS_SOUNDS) > 0) add("his sounds ${n(HIS_SOUNDS)}")
            if (n(NEAR_SOUNDS) > 0) add("sounds near her ${n(NEAR_SOUNDS)}")
            if (n(OTHERS_TO_HER) > 0) add("others to her ${n(OTHERS_TO_HER)}")
            if (n(OTHERS_SECONDS) > 0) add("others ${minutes(n(OTHERS_SECONDS))}, not kept")
            if (n(ANYONE_SECONDS) > 0) add("talk not to her ${minutes(n(ANYONE_SECONDS))}, not kept")
            if (n(CUT_HER_OFF) > 0) add("cut her off ${n(CUT_HER_OFF)}")
            if (n(OVER_HER) > 0) add("his voice over hers ${n(OVER_HER)}")
            if (n(READ_AGAIN) > 0) add("read again as he talked ${n(READ_AGAIN)}")
            if (n(HIS_VOICE_AS_SOUND) > 0) add("his voice to her as sound ${n(HIS_VOICE_AS_SOUND)}")
            if (n(OPEN_MINUTES) > 0) add("${n(OPEN_MINUTES)} minutes open")
        }.joinToString(", ")

        /** Seconds as "40 s" or "6 min". */
        fun minutes(seconds: Int): String = if (seconds < 60) "$seconds s" else "${(seconds + 30) / 60} min"
    }
}
