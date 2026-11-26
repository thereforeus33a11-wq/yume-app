package com.opendroid.ai.core.life.ears

/**
 * Her ears, as an engine: the microphone, speech found in it, and words made of the speech,
 * all on the phone (OWN_LIFE_PLAN phase 3). What it hears is handed to a [HearingEngine.Listener]
 * and kept nowhere: no file, no database, no log line holds a transcript or a sample (I6).
 * Where the words go next (to her as his talk, to what she overheard, or to counts only) is
 * decided by whoever listens, not here.
 */
interface HearingEngine {

    /** True while the microphone is open for her. */
    val isOpen: Boolean

    /**
     * Opens the microphone and starts listening; what is heard goes to [listener], from a
     * thread of the engine's own. Null when it opened; otherwise why it could not.
     */
    fun open(listener: Listener): Closed?

    /** Lets go of the microphone for a while (push-to-talk, an approval listen), keeping what is loaded. */
    fun pause()

    /** Takes the microphone back after [pause]. */
    fun resume()

    /** Closes the microphone, lets go of the models, and clears every buffer. */
    fun close()

    /**
     * What the engine tells whoever listens. Called on a thread of the engine's (or, for
     * [silenced], the main thread); nothing here may block long.
     */
    interface Listener {
        /** A stretch of speech, and what came of it. */
        fun heard(heard: Heard)

        /** Speech that was let go of without words, and why: for counts only. */
        fun dropped(why: Dropped, millis: Long) {}

        /**
         * His voice came in over hers, by the rule for where her voice comes out
         * ([HearingMode]). Without her mind live she is cut off, as the wake phrase does; with
         * it, her mind's one reflex decides from [hisSpeech] and her standing choice.
         */
        fun overHer() {}

        /**
         * True while whoever listens takes his speech as it comes ([piece]): her mind is live.
         * Asked as the ears hear, so it may change while they are open. False: only whole
         * stretches, settled at his pauses, are handed on ([heard]).
         */
        val continuous: Boolean get() = false

        /** A reading of his speech as it comes ([continuous]): a trailing window read again, or a settled stretch. */
        fun piece(piece: HeardPiece) {}

        /** Whether his voice is coming in now ([HisVoiceNow]), each time that changes. */
        fun hisSpeech(now: Boolean) {}

        /** The rules the ears now go by, chosen by where her voice comes out ([HearingMode]), each time they change. */
        fun mode(mode: HearingMode) {}

        /** Another app or a call holds the microphone ([silenced] true), or gave it back. */
        fun silenced(silenced: Boolean) {}

        /** The engine stopped by itself and is closed. */
        fun failed(why: Closed) {}
    }

    /** Why the ears are closed, or could not open. */
    enum class Closed(val words: String) {
        NO_MODELS("the models for her ears are not on the phone yet"),
        NO_PERMISSION("the app may not use the microphone"),
        MIC_UNAVAILABLE("the microphone could not be opened"),
        LOAD_FAILED("the speech models could not be loaded"),
        NOT_ON_DEVICE("the phone has no recogniser that stays on the phone"),
    }
}

/** Whose voice a stretch of speech was, as far as the phone can tell. */
enum class Voice {
    /** His enrolled voice. */
    HIM,

    /** Another voice than his enrolled one. */
    OTHER,

    /** No voice of his is enrolled, so nobody's can be told apart. */
    NOT_ENROLLED,

    /** A sound too short, or too little like speech, to tell whose it was. */
    UNSURE,
}

/** Why a stretch of speech was let go of without words. Counts only. */
enum class Dropped {
    /** Under [HearingRules.MIN_SEGMENT_MILLIS]. */
    TOO_SHORT,

    /** It fell while the phone was speaking, or just after, or it was the phone's own line. */
    HER_VOICE,

    /** Under [HearingRules.MIN_WORDS] words. */
    FEW_WORDS,

    /** A call or another app held the microphone. */
    SILENCED,

    /** A sound came faster than the phone could name it. His speech is never let go of for this: it waits ([DecodeQueue]). */
    BUSY,

    /** A sound that was not speech, and not one the recogniser could name (a door, a clatter). */
    NOISE,
}

/** What a [Heard] is: speech, or a sound a person or a room makes that is not speech. */
enum class Kind {
    /** Speech; its words are in [Heard.text] when they were written down. */
    SPEECH,

    /** A laugh, a cough, crying, applause or music, with no words: [Heard.sound] says which. */
    SOUND,
}

/**
 * One stretch of speech, or one sound, the ears heard. In memory only: it is handed on and
 * forgotten, and nothing in it is ever written down (I6).
 *
 * [startedAt] and [endedAt] are on [HearingRules.now]'s clock. [text] is null when the
 * words were not written down at all: another voice than his, while others may not talk
 * to her, and always for a [Kind.SOUND]. [similarity] is the cosine to his voiceprint, null
 * with none enrolled. [overHer] is true when this is the speech that cut her off.
 *
 * [sound] is how it sounded ([HowItSounded]): for his voice (or any, before his is enrolled)
 * the recogniser's tone and sound tags and the phone's measures; for another voice not
 * written down, only the sounds the recogniser named (laughing, music), never its tone; null
 * when nothing could be told. For a [Kind.SOUND] the voice of a laugh or a cough is told
 * less surely than that of speech ([voice] is [Voice.NOT_ENROLLED] when it was too short to
 * tell at all).
 */
class Heard(
    val startedAt: Long,
    val endedAt: Long,
    val voice: Voice,
    val similarity: Float?,
    val text: String?,
    val language: String?,
    val overHer: Boolean,
    val sound: HowItSounded? = null,
    val kind: Kind = Kind.SPEECH,
    /**
     * The speech itself, 16 kHz mono, for a model of hers that hears ([HeardClip]): only his
     * voice (or any, before his is enrolled), only speech, at most [HeardClip.MAX_MILLIS], and
     * only while the engine is asked to keep clips. In memory only (I6): whoever is done with
     * it zeroes it.
     */
    val clip: FloatArray? = null,
    /**
     * How long the voice talked: [startedAt] to [endedAt], or less when pieces of a stretch were
     * joined around sound that was not this voice's (another voice, or her voice in the room).
     * What is counted as "someone talked for 12 s".
     */
    val millis: Long = endedAt - startedAt,
) {
    // A transcript must never end up in a log by way of toString, nor how it sounded.
    override fun toString(): String = "Heard($kind, ${millis}ms, $voice, words=${text != null})"
}

/**
 * A reading of his speech as it comes, for her mind (CONTINUOUS_PLAN Phase 1): the window
 * [from] until [to] read again, of which the part from [newFrom] had not been read before;
 * [settled] when this is the stretch read whole at his pause. [text] is what the recogniser
 * wrote of the spans that were his ([PiecePlan]): null when none of it was his (her voice,
 * another's, silence), and empty when it was his voice with no words made out. [others] are
 * the spans of another voice in it not told before: counted, and never written down unless he
 * lets others talk to her: then a settled stretch also carries what the recogniser wrote of the
 * other voice in it ([othersText]), for her ears to route as another voice's words, never as his.
 * [overHer] when his words fell while her voice played. On [HearingRules.now]'s clock. In memory
 * only (I6).
 *
 * A settled stretch also carries how it sounded ([sound]), as a stretch said to her did before
 * her mind took his speech as it comes. And where her brain hears, a reading carries his voice
 * itself for the seconds of it not handed on before ([clip], from [clipFrom] until [to]).
 */
class HeardPiece(
    /** Which stretch of his speech it is of ([HisStretch.id]). */
    val stretch: Long,
    val from: Long,
    val to: Long,
    val newFrom: Long,
    val text: String?,
    val language: String?,
    val settled: Boolean,
    val overHer: Boolean,
    /** [Voice.HIM] with his voice enrolled, [Voice.NOT_ENROLLED] before. */
    val voice: Voice,
    val others: List<LongRange>,
    /** How much of the window was his. */
    val hisMillis: Long,
    /**
     * Only in a settled stretch, with his voice enrolled, and only while he lets others talk to
     * her: what another voice said in it, as the recogniser wrote it. Null otherwise.
     */
    val othersText: String? = null,
    /** The recogniser's tag for the language of [othersText]. */
    val othersLanguage: String? = null,
    /**
     * Only in a settled stretch with his voice in it: how it sounded ([HowItSounded]), the
     * recogniser's tone and sound tags and the phone's measures, against his usual with his
     * voice enrolled. Null in a reading that is not settled, and where nothing could be told.
     */
    val sound: HowItSounded? = null,
    /**
     * His voice itself from [clipFrom] until [to], 16 kHz mono, for a brain of hers that hears
     * ([HeardClip]): only with his voice enrolled, only where every second of it was his and
     * his voiceprint took the clip whole for his, at most [HeardClip.MAX_MILLIS], and only while
     * the engine is asked to keep clips. In memory only (I6): whoever is done with it zeroes it.
     */
    val clip: FloatArray? = null,
    /** Where [clip] begins: the end of the clip before it in this stretch, or the reading's start. */
    val clipFrom: Long = to,
) {
    // A transcript must never end up in a log by way of toString, nor how it sounded, nor his voice.
    override fun toString(): String =
        "HeardPiece(${to - from}ms, settled=$settled, $voice, words=${text != null}, others=${others.size}, othersWords=${othersText != null}, notes=${sound != null}, clip=${clip != null})"
}
