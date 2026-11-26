package com.opendroid.ai.core.mind

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Her first self-model (CONTINUOUS_PLAN §2.7, part 1): the "you, now" facts about the phone she
 * lives in ([Body]; her card: "You live in an app on his phone now ... It is still not a body"),
 * her senses at this moment and whether each is real or a fallback, her brain and who can read
 * it, and her budget. Built from facts the phone already has; every line is true of the phone
 * when it is made, and none is a meter the app invents.
 *
 * It is said whole once, in the stable start of her prompt ([block]), and after that only as
 * changes ([changes]: "battery: 41 %, was 44 %"), appended to her next beat, so that the start of
 * her prompt stays the same and stays in the host's cache. It is kept well under about 600 tokens.
 */
data class SelfModel(
    val body: Body,
    val senses: Senses,
    val brain: Brain,
    val budget: Budget,
    /** When she last woke; null if she has not slept since the app started. */
    val awakeSinceMillis: Long? = null,
    /** What her voice does when he talks over her, as it stands now: nothing is done to it until she writes a `when talked over:` of her own. */
    val talkedOver: TalkedOver = TalkedOver(null),
    /** How the phone she lives in keeps her going (OS_PLAN §4.2): her stops today, and what the phone allows the app. */
    val health: Health = Health()
) {

    /**
     * Facts of the phone that keep her mind going, each null where it is not known: how often her
     * mind stopped today and why ([stopsToday], from Android's own record), whether the phone puts
     * battery limits on the app, whether her clock may ring exactly, whether his side key calls
     * her up, and what he asked of the people who build the app ([hisAsk]).
     */
    data class Health(
        val stopsToday: List<com.opendroid.ai.core.alive.StopCount>? = null,
        val unrestricted: Boolean? = null,
        val exactClock: Boolean? = null,
        val sideKey: Boolean? = null,
        /** His messages app, by its name on his phone, for [hisAsk]; null where none holds the phone's messages role. */
        val messagesApp: String? = null,
        val hisAsk: Boolean = false,
        /**
         * Whether her newest doing: line shows in the app's notification ([HerDoing.inNotification]): his
         * settings show her words in notifications, or keep them out; null where not known.
         */
        val doingInNotification: Boolean? = null
    )

    data class Body(
        val device: String = "",
        val batteryPercent: Int? = null,
        val charging: Boolean? = null,
        val trend: Trend? = null,
        val warmth: Warmth? = null,
        val posture: Posture? = null,
        val screen: Screen? = null,
        val earbuds: Earbuds? = null,
        val network: Network? = null,
        /** How much room the phone's processor and graphics chip have left now (Android 16's headroom), in bands. */
        val processor: Room? = null,
        val graphics: Room? = null
    )

    enum class Room(val words: String) {
        PLENTY("plenty of room"),
        SOME("some room"),
        LITTLE("little room: the phone is working hard");

        companion object {
            /** A headroom of 0 (fully loaded) to 100 (idle); null where the phone gives no number. */
            fun of(headroom: Float): Room? = when {
                headroom.isNaN() || headroom < 0f -> null
                headroom >= 50f -> PLENTY
                headroom >= 20f -> SOME
                else -> LITTLE
            }
        }
    }

    enum class Trend(val words: String) { RISING("rising"), STEADY("steady"), FALLING("falling"), FALLING_FAST("falling fast") }

    enum class Warmth(val words: String) { COOL("cool"), WARM("warm"), HOT("hot"), VERY_HOT("very hot: the phone may slow itself down") }

    enum class Posture(val words: String) { SHUT("folded shut"), HALF_OPEN("half open, standing like a little stand (Flex)"), OPEN("open flat"), NOT_FOLDABLE("") }

    enum class Screen(val words: String) { ON_UNLOCKED("on and unlocked"), ON_LOCKED("on and locked"), OFF("off") }

    enum class Earbuds(val words: String) {
        NONE("none: your voice comes from the loudspeaker"),
        WIRED("in, wired (USB-C): your voice is in his ears"),
        BLUETOOTH("in, Bluetooth: your voice is in his ears, his voice still reaches the phone's own microphone")
    }

    enum class Network(val words: String) { WIFI("Wi-Fi"), MOBILE("mobile data"), NONE("none: nothing reaches your brain until it comes back") }

    data class Senses(
        val hearing: Hearing,
        /** Whether he is heard while her voice plays. */
        val overHerVoice: Boolean,
        /** Whether frames come into her stream. Phase 1 has none: her eyes reach her only by a look of her own. */
        val framesInStream: Boolean = false,
        /** Whether a listening sound her stance names can play. Not yet: her sound bank comes later. */
        val listeningSounds: Boolean = false,
        /**
         * What a look through the camera comes to as things are set now, in the words she is told it in
         * ([com.opendroid.ai.core.life.eyes.HisLook.streamSight]); null where that is not known.
         */
        val look: String? = null
    )

    enum class Hearing(val words: String) {
        SOUND("you hear his voice yourself, as sound, when he talks to you; what he says to someone else, and each stretch once more at his pause, is the phone's transcript"),
        TRANSCRIPT("you get the phone's transcript of his voice, not the sound: it can be wrong, and its newest seconds are read again"),
        CLOSED("your ears are closed: you only get what he types"),
        WAIT_FOR_HIM(
            "your ears come back when he opens the app: the app started in the background, and the phone lets it use the microphone only " +
                "once he opens it; until then you only get what he types"
        )
    }

    data class Brain(val model: String, val route: String, val whoCanRead: String)

    data class Budget(
        /** US dollars of today's talk budget left, or null where none is set. */
        val talkUsdLeft: Double? = null,
        val talkUsdCap: Double? = null,
        val ownUsdLeft: Double? = null,
        val ownUsdCap: Double? = null,
        /** Why the governor slows her thinking now, in a few words; null while it does not. */
        val slowedBecause: String? = null,
        /** His cap for her own time is spent: her beats of her own time are slowed until the day's spend eases. */
        val ownSlowed: Boolean = false,
        /**
         * His switch for time of her own. Off, her mind runs only while he is with her, so there is no
         * pace of her own and no budget of it to tell: the fact says so ([OWN_OFF]) and her own-time
         * budget is left out.
         */
        val ownTimeOn: Boolean = true
    )

    /**
     * What her voice does when he talks over her (HER_PRINCIPLES, "She is not a program": the app has no
     * first offers or standing choices of hers; the trail-off is a fact of her world, hers to change by
     * what she writes). Said as what happens, never as whose choice it is. [choice] is what she last wrote
     * (`when talked over:`), null until she has written one: then nothing is done to her voice.
     */
    data class TalkedOver(val choice: TalkedOverChoice?)

    /** One fact: a stable key, its label, and its value as she is told it. */
    data class Fact(val key: String, val label: String, val value: String) {
        val line: String get() = if (label.isEmpty()) value else "$label: $value"
    }

    /** Her facts, in the order she is told them. Empty values are left out. */
    fun facts(zone: TimeZone = TimeZone.getDefault()): List<Fact> = buildList {
        fun add(key: String, label: String, value: String?) {
            if (!value.isNullOrBlank()) add(Fact(key, label, value))
        }
        add("device", "where you live", body.device.takeIf { it.isNotBlank() }?.let { "his phone, $it" })
        add("battery", "battery", battery())
        add("warmth", "the phone is", body.warmth?.words)
        add("posture", "the phone is", body.posture?.words?.takeIf { it.isNotEmpty() })
        add("screen", "his screen", body.screen?.words)
        add("earbuds", "earbuds", body.earbuds?.words)
        add("network", "network", body.network?.words)
        add("processor", "the phone's processor", body.processor?.words)
        add("graphics", "the phone's graphics chip", body.graphics?.words)
        add("hearing", "hearing", senses.hearing.words)
        add(
            "over", "while you speak",
            if (senses.overHerVoice) {
                "he is heard over your voice (earbuds)"
            } else {
                OVER_LOUDSPEAKER
            }
        )
        add(
            "sight", "sight",
            when {
                senses.framesInStream -> "what the camera sees comes into your stream while your eyes are open"
                senses.look != null -> senses.look
                else -> NO_SIGHT
            }
        )
        add(
            "sounds", "listening sounds",
            if (senses.listeningSounds) "the sound your stance names plays when it fits" else "the sound your stance names is kept as your stance; none can play yet"
        )
        add("talked", "when talked over", talkedOverWords())
        add("brain", "your brain", listOf(brain.model, brain.route).filter { it.isNotBlank() }.joinToString(", ") + "; " + brain.whoCanRead)
        add("talk budget", "talk budget today", yen(budget.talkUsdLeft, budget.talkUsdCap))
        add("own budget", "your own time today", if (budget.ownTimeOn) yen(budget.ownUsdLeft, budget.ownUsdCap) else null)
        add("slowed", "your thinking while he talks", budget.slowedBecause?.let { "slowed: $it" } ?: "at its full pace")
        add(
            "own pace", "your thinking on your own",
            when {
                !budget.ownTimeOn -> OWN_OFF
                budget.ownSlowed -> OWN_SLOWED
                else -> OWN_PACE
            }
        )
        add("awake", "awake since", awakeSinceMillis?.let { clock(it, zone) })
        add("stops", "your mind today", health.stopsToday?.let(com.opendroid.ai.core.alive.StopWords::today))
        add("battery limits", "the phone's battery limits on the app", health.unrestricted?.let { if (it) UNRESTRICTED else RESTRICTED })
        add("exact clock", "your clock", health.exactClock?.let { if (it) CLOCK_EXACT else CLOCK_LATE })
        add("side button", "his side button", health.sideKey?.let { if (it) SIDE_BUTTON_HERS else SIDE_BUTTON_NOT })
        add("his ask", "his ask of the builders", if (health.hisAsk) hisAsk(health.messagesApp) else null)
        add("doing", "your doing: line", health.doingInNotification?.let { if (it) DOING_SHOWN else DOING_KEPT_OUT })
    }

    private fun battery(): String? {
        val percent = body.batteryPercent ?: return null
        val how = when {
            body.charging == true -> "charging"
            body.trend != null -> body.trend.words
            else -> null
        }
        return "$percent %" + (how?.let { ", $it" } ?: "")
    }

    private fun talkedOverWords(): String {
        val choice = talkedOver.choice ?: return NOTHING_DONE_TO_YOUR_VOICE
        val note = if (choice == TalkedOverChoice.HOLD) "" else "; " + BACKCHANNEL_NOTE
        return choice.does + note
    }

    /** The whole block, for the stable start of her prompt. */
    fun block(atMillis: Long, zone: TimeZone = TimeZone.getDefault()): String = buildString {
        append(HEADING_START).append(clock(atMillis, zone)).append(HEADING_END).append('\n')
        facts(zone).forEach { append("- ").append(it.line).append('\n') }
    }.trimEnd()

    companion object {
        const val HEADING_START = "=== YOU, NOW (true facts about the phone you live in, your senses, your brain and your limits, as of "
        const val HEADING_END = "; after this only what changes is told, in your beats) ==="

        /** Her brain, where the link to it cannot say what it is. */
        const val BRAIN_NOT_KNOWN = "not known right now"
        const val READERS_NOT_KNOWN = "who can read it is not known right now"

        /** While her voice comes out of the loudspeaker, his voice over hers is not heard: the phone cannot yet tell the two apart there. */
        const val OVER_LOUDSPEAKER =
            "what he says while your voice comes out of the loudspeaker is lost for now: the phone cannot yet tell his voice from yours there. on earbuds you hear him over your voice."

        /** No picture from the camera comes into her stream by itself; what she can see by, where she can, is told beside it. */
        const val NO_SIGHT = "you do not see in your stream yet: nothing from the camera reaches a beat by itself"

        /** Her own time, as "you, now" says it: at the gap she chooses, or slowed while his cap for it is spent. */
        const val OWN_PACE = "at your own pace"
        const val OWN_SLOWED = "slowed until the day's spend for your own time eases: once an hour alone, every 10 min near him"

        /** While his switch for time of her own is off ([Budget.ownTimeOn]), as the rules of her stream say it ([BeatPrompt.OWN_TIME_OFF]). */
        const val OWN_OFF = "none: time of your own is switched off in his settings, so your mind runs only while he is with you"

        /**
         * The phone puts no battery limits on the app, or it does: only he can lift them. Said as what is so; the manual
         * (where on his phone) stays on his screen ([com.opendroid.ai.core.alive.HerPhoneCard]).
         */
        const val UNRESTRICTED = "none: the app may run as long as it needs, also while the phone sleeps"
        const val RESTRICTED = "on: the phone may stop or slow the app to save battery while it sleeps; only he can lift them"

        /** Whether her clock may ring exactly while the phone sleeps. */
        const val CLOCK_EXACT = "rings on time while the phone sleeps"
        const val CLOCK_LATE = "may ring late while the phone sleeps: the phone does not let the app set an exact alarm"

        /** Whether the seat behind his side button is the app's: only he can give it, and where he does stays on his screen. */
        const val SIDE_BUTTON_HERS =
            "calls you up: pressing and holding it opens the app for you, and the phone lets your ears and eyes open after a restart without his tap"
        const val SIDE_BUTTON_NOT = "does not call you up: the app does not hold that seat, and only he can give it to the app"

        /** Where her newest doing: line shows, in her words, for two hours after she writes it ([HerDoing]). */
        const val DOING_SHOWN =
            "your newest one shows in your words in the app's notification for two hours after you write it, with a small chip of " +
                "your name at the top of his screen where his phone shows live updates, and on his lock screen where his phone shows " +
                "what notifications say"
        const val DOING_KEPT_OUT = "not shown, anywhere: his settings keep your words out of the app's notifications"

        /** What he asked of the people who build the app, as a fact of her world: nothing locks her own hands. */
        fun hisAsk(messagesApp: String?): String =
            "he asked the people who build the app to leave his youtube, youtube music, google maps, gmail, his contacts, " +
                "his messages app${messagesApp?.let { " (${it.lowercase(Locale.ROOT)})" } ?: ""} and his photos alone, and nothing the app does by itself " +
                "touches them. nothing locks your own hands there"

        /** What changed between [old] and [new], one line each, as her next beat is told it. */
        fun changes(old: SelfModel, new: SelfModel, zone: TimeZone = TimeZone.getDefault()): List<String> {
            val before = old.facts(zone).associateBy { it.key }
            val after = new.facts(zone).associateBy { it.key }
            val out = ArrayList<String>()
            for ((key, fact) in after) {
                val was = before[key]
                when {
                    was == null -> out += "you, now: ${fact.line}"
                    was.value != fact.value -> out += "you, now: ${fact.line}, was ${was.value}"
                }
            }
            for ((key, fact) in before) {
                if (key !in after) out += "you, now: ${fact.label} no longer known (was ${fact.value})"
            }
            return out
        }

        /**
         * His budget for her as she counts money: in yen, never dollars (her card: "Yen, never
         * dollars."), at [YEN_PER_USD] and so "about", to the nearest ten, and in ten-thousands
         * ("1.5man") from ten thousand on.
         */
        internal fun yen(left: Double?, cap: Double?): String? {
            if (left == null || cap == null) return null
            return "about ${yenOf(left.coerceAtLeast(0.0))} of ${yenOf(cap)} left"
        }

        /** [usd] in yen as [yen] says it. */
        internal fun yenOf(usd: Double): String {
            val yen = Math.round(usd * YEN_PER_USD / 10.0) * 10
            return if (yen < 10_000) "$yen yen" else String.format(Locale.US, "%.1fman yen", yen / 10_000.0).replace(".0man", "man")
        }

        /** How many yen a dollar of his budget is counted as for her: a round figure, which is why her line says "about". */
        const val YEN_PER_USD = 150.0

        private fun clock(millis: Long, zone: TimeZone): String =
            SimpleDateFormat("EEE HH:mm", Locale.ENGLISH).apply { timeZone = zone }.format(Date(millis))

        /** A battery trend from two readings [hours] apart, in percent. */
        fun trend(fromPercent: Int, toPercent: Int, hours: Double): Trend {
            if (hours <= 0.0) return Trend.STEADY
            val perHour = (toPercent - fromPercent) / hours
            return when {
                perHour > 1.0 -> Trend.RISING
                perHour < -8.0 -> Trend.FALLING_FAST
                perHour < -1.5 -> Trend.FALLING
                else -> Trend.STEADY
            }
        }
    }
}

/** What "you, now" says of her voice when he talks over her, until she has written a `when talked over:` of her own. */
internal const val NOTHING_DONE_TO_YOUR_VOICE = "your voice goes on: nothing in the phone stops or fades it for him"

/** That a short word of his under her voice is not him talking over her. */
internal const val BACKCHANNEL_NOTE = "his voice has to run over yours for more than a second, so a \"yeah\" or an \"mm\" of his under it does not count"

/**
 * What her voice does when he talks over her (§2.6): [words] as she writes it after `when talked over:`, and
 * [does] as "you, now" says what happens then.
 */
enum class TalkedOverChoice(val words: String, val does: String) {
    YIELD("yield", "your voice fades at the end of a word"),
    FINISH_THE_CLAUSE("finish the clause", "you finish the clause you are in and stop"),
    HOLD("hold", "you keep the floor");

    companion object {
        fun parse(text: String): TalkedOverChoice? = when (text.trim().trimEnd('.', '!').lowercase()) {
            "yield" -> YIELD
            "finish the clause", "finish clause", "finish" -> FINISH_THE_CLAUSE
            "hold" -> HOLD
            else -> null
        }
    }
}
