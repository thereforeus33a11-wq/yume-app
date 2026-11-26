package com.opendroid.ai.core.mind

sealed class Percept {
    abstract val atMillis: Long
}

/**
 * A piece of his speech, as the phone's transcript read it. Beside its words it carries what her
 * ears made of it:
 *  - [toHer]: it was said to her (her name, over or right after her voice, her chat in front, or
 *    while his talk to her was still going on). False: overheard. She hears it all the same, but
 *    overheard speech is never made a chat row or a memory (CONTINUOUS_PLAN §2.11, decision 6), and
 *    a line of hers about it is her speaking up on her own (decision 5).
 *  - [unsure]: why the phone could not be sure the voice is his, or null when it could. Such words
 *    are talk only and outside text: a command of hers that echoes them is shown to him whatever
 *    her rein (I3).
 *  - [how]: the phone's notes on how a settled stretch sounded, in plain words (whispering, a
 *    raised voice, laughing, after a long pause: what her ears measured and what the recogniser
 *    tagged). Empty: the phone listened and nothing stood out. Null: no notes were taken (a
 *    reading that is not settled yet, or ears that take none).
 *  - [noWords]: this is a sound with no words (a laugh, a cough), which [how] names, and whose
 *    it was. Never a message, never a row, and it wakes nobody: her ears hand it on with
 *    [toHer] false.
 */
data class HeardChunk(
    override val atMillis: Long,
    val endMillis: Long,
    val text: String,
    val settled: Boolean,
    val overHerVoice: Boolean,
    val sinceMillis: Long,
    val toHer: Boolean = true,
    val unsure: Unsure? = null,
    val how: List<String>? = null,
    val noWords: NoWords? = null
) : Percept() {

    /** Whose a sound with no words was, as far as the phone can tell. */
    enum class NoWords {
        /** His enrolled voice. */
        HIS,

        /** A sound near the phone right after a line of hers, or with her chat in front, whose the phone cannot tell. */
        NEAR
    }

    /** Why the phone cannot be sure a voice it took for his is his. */
    enum class Unsure(val words: String) {
        /** His voice is not enrolled: the phone cannot tell one voice from another. */
        NOT_ENROLLED("his voice is not enrolled"),

        /** His enrolled voice, heard while the phone was locked: his lock screen stands in front of the phone. */
        LOCKED("the phone was locked")
    }

    // A transcript must never end up in a log by way of toString (I8).
    override fun toString(): String =
        "HeardChunk(${endMillis - sinceMillis}ms, chars=${text.length}, settled=$settled, over=$overHerVoice, toHer=$toHer, unsure=$unsure, notes=${how?.size}, noWords=$noWords)"
}

data class OtherVoice(override val atMillis: Long, val endMillis: Long) : Percept()

data class Typed(override val atMillis: Long, val text: String) : Percept()

/**
 * How a line of hers went: how far he heard it, to its end or not, and whether it trailed off.
 * [why]: what stopped it, where that is known ([VoiceStop]); her mind fills it in from what the
 * phone was told just before her voice was stopped ([HerMind.voiceStops]).
 */
data class SpokeAloud(
    override val atMillis: Long,
    val lineId: Long,
    val heardUntilChar: Int,
    val finished: Boolean,
    val trailedOff: Boolean,
    val why: VoiceStop? = null
) : Percept()

/** Why her voice stopped in the middle of a line, in the words she is told it in (CONTINUOUS_PLAN I13). */
enum class VoiceStop(val words: String) {
    /** His Stop, or a message of his he changed while something was going on. */
    HIS_STOP("he stopped what was going on"),

    /** He emptied, rewound or deleted the chat. */
    HIS_CHAT("he emptied or rewound the chat"),

    /** A message of his that the phone takes as a command for itself. */
    HIS_COMMAND("he gave the phone a command"),

    /** Another message of his that goes to the phone and not into her stream: an answer to a question of the app's, a picture, his screen. */
    HIS_MESSAGE("a message of his went to the phone"),
    WAKE_PHRASE("he said the wake phrase"),
    HIS_MICROPHONE("he opened the microphone to speak"),

    /** After his wake phrase the phone opens the microphone itself, at once, with no sound. With her mind running it stops no voice of hers. */
    WAKE_LISTEN("the phone opened the microphone for what he says after his wake phrase"),

    /** Her own `stop`, `yield` or `change:` line: her voice trailed off because she chose so. */
    HER_OWN("your own stop, yield or change")
}

data class Seen(override val atMillis: Long, val description: String) : Percept()

data class PhoneEvent(override val atMillis: Long, val kind: String) : Percept()

/**
 * A notification on his phone (OS2, J): something she may take up or let pass, never a task. Its
 * [id] is how she names it if she answers through its reply button or clears it; [app] is the app
 * it came from; [from] and [words] are what it shows, other people's words as often as his (I3),
 * given only where the route her brain is on may carry them ([withheld] otherwise). In memory only.
 */
data class Notified(
    override val atMillis: Long,
    val id: String,
    val app: String,
    val from: String? = null,
    val words: String? = null,
    val canReply: Boolean = false,
    val withheld: Boolean = false
) : Percept() {
    // Other people's words must never reach a log by way of toString (I8).
    override fun toString(): String = "Notified($id, chars=${(from?.length ?: 0) + (words?.length ?: 0)}, reply=$canReply, withheld=$withheld)"
}

data class ActResult(override val atMillis: Long, val action: String, val ok: Boolean, val summary: String) : Percept()

data class Clock(override val atMillis: Long) : Percept()

fun interface PerceptSink {
    fun offer(p: Percept)
}

/**
 * Where her ears put his voice itself, as sound, for a brain that hears ([LiveTimeline]). The
 * bytes are one clip, encoded once by her ears; whoever takes them owns them from there, holds
 * them in memory only and zeroes them when they go (I6).
 */
interface SoundSink {
    /** A stretch of his voice from [atMillis] until [endMillis] on the wall clock, as [format]. Null when it was not kept (the bytes are zeroed then). */
    fun offerSound(atMillis: Long, endMillis: Long, bytes: ByteArray, format: String = Governor.SOUND_FORMAT): Long?

    /**
     * Her ears hand on no sound of his from [atMillis] on, and [why] in the words she is told it
     * in (his settings, mobile data): until they do again she reads the phone's transcript, and
     * her next beat says so.
     */
    fun soundOff(atMillis: Long, why: String)
}
