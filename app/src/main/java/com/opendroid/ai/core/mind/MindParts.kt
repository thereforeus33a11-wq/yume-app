package com.opendroid.ai.core.mind

import com.opendroid.ai.core.persona.PersonaActionRows
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaSleep
import com.opendroid.ai.data.models.LLMConfig

/**
 * His choices for her stream (CONTINUOUS_PLAN §5), read off his settings. Each is the plan's
 * recommendation unless he changed it.
 */
data class MindSettings(
    /** Decisions 3 and 8: her budgets for talk and for her own time, and the slower pace on mobile data. */
    val governor: Governor.Settings = Governor.Settings(),
    /** Decision 5: she may speak aloud on her own, when he is with her and it fits. Otherwise her words go to the chat. */
    val speaksOnOwn: Boolean = true,
    /** Decision 5: at most this many times an hour. */
    val speaksOnOwnPerHour: Int = DEFAULT_SPEAKS_PER_HOUR,
    /** Decision 6: her `heard:` lines are her memories of him: his chat rows are written from them. */
    val keepsHeard: Boolean = true,
    /** Her own time is on: NEAR and ALONE beats run. Off, she thinks only while he is with her. */
    val ownTimeOn: Boolean = true,
    /** Her own life is on: `go:` and `wonder:` lines are hers to use. */
    val ownLife: Boolean = false,
    /** She may use the phone herself: a `>>` line is her command. */
    val actions: Boolean = true,
    /** Her rein: what a command of hers does on the phone, which the rules of her stream say. As his settings start: free, his approval off. */
    val rein: com.opendroid.ai.data.models.PersonaRein = com.opendroid.ai.data.models.PersonaRein.EVERYTHING,
    /**
     * His switch "show text in check-ins": a line she writes him while he is not reading her chat comes as a
     * notification with her words in it, or one that says only that she wrote. The rules of her stream say which.
     */
    val notificationShowsWords: Boolean = false
) {
    companion object {
        const val DEFAULT_SPEAKS_PER_HOUR = 6
        val SPEAKS_PER_HOUR_STEPS: List<Int> = listOf(1, 2, 4, 6, 10, 20)

        fun of(config: LLMConfig, ownTimeOn: Boolean, ownLife: Boolean): MindSettings = MindSettings(
            governor = Governor.Settings(
                talkUsdPerDay = config.mindTalkUsdPerDay.takeIf { it > 0.0 } ?: Governor.DEFAULT_TALK_USD,
                ownUsdPerDay = config.mindOwnUsdPerDay.takeIf { it > 0.0 } ?: Governor.DEFAULT_OWN_USD,
                slowOnMobileData = config.mindSlowOnMobileData
            ),
            speaksOnOwn = config.mindSpeaksOnOwn,
            speaksOnOwnPerHour = config.mindSpeaksOnOwnPerHour.coerceAtLeast(1),
            keepsHeard = config.mindKeepsHeard,
            ownTimeOn = ownTimeOn,
            ownLife = ownLife,
            actions = config.personaActionsEnabled,
            rein = config.personaRein,
            notificationShowsWords = config.checkInShowsText
        )
    }
}

/** What her body is doing now, read off the phone (CONTINUOUS_PLAN §2.3, stream 5). */
data class BodyFacts(
    val body: SelfModel.Body = SelfModel.Body(),
    val screenOnUnlocked: Boolean = false,
    val openOnStand: Boolean = false,
    val earbudsWithSession: Boolean = false,
    val chatInFront: Boolean = false,
    val sessionOpen: Boolean = false,
    val onMobileData: Boolean = false,
    val inCall: Boolean = false,
    val mediaPlaying: Boolean = false,
    /** His quiet hours: Do Not Disturb is on. */
    val quietHours: Boolean = false,
    /** Her ears are open: his voice reaches her. */
    val earsOpen: Boolean = true,
    /**
     * Whether her ears hear him while her voice plays, by where her voice comes out now (her
     * ears' own rule, [com.opendroid.ai.core.life.ears.HearingMode.hearsOverHerVoice]): on
     * earbuds yes; on the loudspeaker not until Phase 2's echo test passes. Null while her ears
     * do not say (closed, or no engine open): then her earbuds decide.
     */
    val hearsOverHerVoice: Boolean? = null,
    /** How the phone keeps her mind going ([SelfModel.Health]). */
    val health: SelfModel.Health = SelfModel.Health(),
    /** Her ears wait for his tap: after a start from the background the phone lets the app hold the microphone only once he opens it. */
    val earsWaitForHim: Boolean = false
)

/**
 * Wakes the phone for her next beat of her own time while it dozes ([com.opendroid.ai.core.service.HerClock]):
 * set to the time her next NEAR or ALONE beat (or her waking) is due, taken off with null. Her
 * mind's own timer still starts the beat; this only makes sure the phone is awake for it.
 */
fun interface MindAlarm {
    fun set(atMillis: Long?)

    companion object {
        val NONE = MindAlarm { }
    }
}

/** Her body, read when a beat starts and every little while between. */
fun interface MindBody {
    suspend fun now(): BodyFacts
}

/** Her standing choices, kept across restarts: numbers and choices only. */
data class Standing(
    val talkedOver: TalkedOverChoice? = null,
    val chosenGapMillis: Long? = null,
    val untilHeWrites: Boolean = false
)

/** Why her stream ended, as one of a few fixed reasons in the words she is told it in: never a word of anyone's. */
enum class StreamEnd(val words: String) {
    /** She went off: he switched her off in his settings, or took her card away. */
    SWITCHED_OFF("he put you to sleep from his settings"),

    /** The app's service was shut down, by the phone or by him. */
    APP_CLOSED("the app was closed"),

    /** Her mind's loop ended without being stopped. */
    BY_ITSELF("something in the app failed and it ended by itself")
}

/**
 * Her stream as it last ran on this phone: when it was last known to run, and, where it was
 * stopped with a word, when and why. A stream that broke off without one (the phone put the app
 * away, an update, a crash) leaves only [aliveAtMillis]. Beside it, when her last beat began
 * ([lastBeatAtMillis]), and what the phone kept of how it stopped ([stops]: the stop Android gave,
 * a sleep of his Stop, a restart of the phone). Times and fixed reasons only.
 */
data class LastStream(
    val aliveAtMillis: Long,
    val endedAtMillis: Long? = null,
    val why: StreamEnd? = null,
    val lastBeatAtMillis: Long? = null,
    val stops: com.opendroid.ai.core.alive.Stops = com.opendroid.ai.core.alive.Stops()
)

/** Her own prompt for a stretch of her stream, as her engine builds it. */
data class HerPrompt(
    val text: String,
    /** The recent talk, as compact rows. */
    val talk: String,
    /** The notes her prompt showed, by storage key: a note line of hers under one of them replaces it. */
    val shownNotes: Set<String> = emptySet(),
    /** The pages of her own files her prompt showed, by their labels: a page that fits later talk is given to her only if it is not among them. */
    val shownPages: Set<String> = emptySet()
)

/** What her stream is told about looking through the camera at his asking: the line of its rules, and the "sight" fact of "you, now". */
data class StreamLook(val rule: String, val sight: String)

/**
 * What a look at his asking came to, for her next beat: the [lines] she is told, and the
 * [pictures] (JPEG, base64) that ride on that one beat and are gone after it. A picture is in
 * here only after her ages check has passed it (kid protection, no switch); memory only (I6),
 * and counts only when printed (I8).
 */
class Looked(val lines: List<String>, val pictures: List<String> = emptyList()) {
    override fun toString(): String = "Looked(lines=${lines.size}, pictures=${pictures.size})"
}

/**
 * One feeling of hers as it stands at a moment, for the change lines of her stream: her [words]
 * for it, when and how strong she set it ([setAtMillis], [set]), how strong it stands now in the
 * word her prompt uses ([word]), how its fading is said ([fades]), and when it will have faded
 * away at the pace she gave it ([goneAtMillis]). Read off her store; nothing here sets a feeling.
 */
data class FeltNow(val words: String, val setAtMillis: Long, val set: String, val word: String, val fades: String, val goneAtMillis: Long) {
    override fun toString(): String = "FeltNow($word)"
}

/** Notes of hers as they are put in front of her in a beat: the lines, and the storage keys of the notes in them. */
data class HerNotes(val text: String, val keys: Set<String>) {
    override fun toString(): String = "HerNotes(${keys.size} notes)"
}

/** A page of her own files, as it is put in front of her: its label, and the page with its label on it. */
data class HerPage(val label: String, val text: String) {
    override fun toString(): String = "HerPage(${text.length} chars)"
}

/** What she keeps of a beat: her thoughts and the other lines of her own that go into her stores. */
data class Kept(
    val atMillis: Long,
    val moment: PersonaOwnTime.Moment,
    val drives: List<BeatParse.Act.Drive>,
    val shownNotes: Set<String>,
    /** Lines of hers in the beat that were not kept: a kid was in front of her, and they read as sexual (§1.4). Counted, never their words. */
    val kidLinesDropped: Int = 0
)

/** A line of hers, said aloud (and how much of it he heard) or written to him in the chat. */
data class HerLine(
    val atMillis: Long,
    /** What he heard of it, or the whole line where it was written. */
    val text: String,
    val aloud: Boolean,
    val trailedOff: Boolean = false
) {
    override fun toString(): String = "HerLine(at=$atMillis, chars=${text.length}, aloud=$aloud, trailedOff=$trailedOff)"
}

/**
 * One row of his talk to her for the chat: one settled stretch, stamped at its start. Written from
 * her `heard:` lines of it where she heard his voice herself, otherwise from the phone's settled
 * transcript. Overheard speech and other voices never become one.
 */
data class HisRow(
    val atMillis: Long,
    val text: String,
    val overHerVoice: Boolean,
    /** Written from the phone's transcript, not from her memory of it. */
    val fromTranscript: Boolean
) {
    override fun toString(): String = "HisRow(at=$atMillis, chars=${text.length}, over=$overHerVoice, transcript=$fromTranscript)"
}

/** An act of hers that the rest of the app carries out. */
sealed class MindAct {
    /**
     * `>> <command>`: through the planner, her rein and his approval wall, unchanged. [own]: written
     * in a beat of her own time (NEAR or ALONE), so nothing of it is read aloud. [outside]: the
     * words in front of her lately of a voice the phone could not be sure was his (his voice not
     * enrolled, or the phone locked): outside text, so that a command echoing them is shown to him
     * whatever her rein (I3). Memory only.
     */
    data class Command(val command: String, val own: Boolean = false, val outside: List<String> = emptyList()) : MindAct()

    /**
     * A `>>` line of hers that is not carried out, with why: not the last command of her beat, or
     * one the beat ended in the middle of. Kept as a row of the app's that is not spoken, as one
     * from a moment of her own is: nothing she tried to start vanishes.
     */
    data class NotRun(val command: String, val reason: PersonaActionRows.NotRun) : MindAct()

    /** `go:`: an outing of her own. */
    data class Go(val go: PersonaOwnTime.Go) : MindAct()

    /** `sleep:`: she lies down. */
    data class Sleep(val ask: PersonaSleep.Ask, val text: String) : MindAct()

    /**
     * A line of hers written to him in the chat and not said aloud (he is away, or speaking up
     * did not fit): the phone tells him with a notification, as it does for a line from a moment
     * of her own, unless her chat is in front of him.
     */
    data class Wrote(val text: String) : MindAct()

    /** Its kind only, never her words (I8): final, so that no act prints what it holds. */
    final override fun toString(): String = javaClass.simpleName
}

/**
 * Her persistent self as her stream reaches it: her prompt, her sleep, her standing choices,
 * and the stores what she keeps goes into. The app's own is [EngineMindSelf]; tests use fakes.
 */
interface MindSelf {
    suspend fun prompt(nowMillis: Long): HerPrompt

    /** When she wakes, or null while she is awake. */
    suspend fun asleepUntil(nowMillis: Long): Long?

    /** When she last woke, or null if not known. */
    suspend fun awakeSince(): Long?

    /**
     * What her sleep needs at [nowMillis]: her waking when her time has come, or her sleep pass
     * when it is due (a call of her own model that is not a beat of her stream). Her mind asks
     * at the time her sleep named, off its loop. Returns when her sleep next needs a look, or
     * null once she is awake.
     */
    suspend fun sleepRing(nowMillis: Long): Long? = null

    /**
     * She woke to his voice or a message of his that reached her while she slept (it woke her).
     * Returns the line her stream is told of it, or null when
     * she was not asleep after all.
     */
    suspend fun wokenByHim(nowMillis: Long): String? = null

    /** Whether what he says waits for her waking: never, his message always wakes her. Kept for selves written before. */
    suspend fun sleepsThrough(nowMillis: Long): Boolean = false

    /** How long she takes to come up enough to answer once he wakes her now: none awake or in light sleep, longer from deep. */
    suspend fun surfacingMillis(nowMillis: Long): Long = 0L

    /** The line her stream is told when his voice ([byVoice]) or a message of his reaches her asleep, or null where it cannot be read. */
    suspend fun stirred(nowMillis: Long, byVoice: Boolean): String? = null

    /**
     * The same, saying what woke her: his voice said to her ([byVoice]) or a message he typed. A
     * self that cannot tell them apart says it as it says [wokenByHim].
     */
    suspend fun wokenByHim(nowMillis: Long, byVoice: Boolean): String? = wokenByHim(nowMillis)

    /**
     * His call with his side button on his unlocked phone ([PhoneKinds.CALLED_UP]) reached her asleep: the line her stream is
     * told, or null where it cannot be read ([stirred] for his voice and his messages).
     */
    suspend fun stirredByCall(nowMillis: Long): String? = null

    /** She woke to his call with his side button: the line her stream is told ([wokenByHim] for his voice and his messages). */
    suspend fun wokenByHisCall(nowMillis: Long): String? = wokenByHim(nowMillis, byVoice = false)

    /**
     * Whether a kid was in front of her lately (an outing or a look of hers that met one ended a
     * short while ago), so that her lines in a beat starting now are checked (§1.4, §2.11).
     * Asked at every beat.
     */
    suspend fun kidInFront(nowMillis: Long): Boolean

    suspend fun standing(): Standing

    suspend fun saveStanding(standing: Standing)

    suspend fun keep(kept: Kept)

    suspend fun herLine(line: HerLine)

    suspend fun hisRows(rows: List<HisRow>)

    suspend fun act(act: MindAct)

    /** What of her notes and thoughts comes up for [words]: lines for her next beat. */
    suspend fun recall(words: String, nowMillis: Long): List<String>

    /**
     * A beat while he is with her did not go through ([failure]: a kind and its cause, never a word):
     * he is shown why in the chat, as he was when a reply failed. Her mind says so once, and
     * [beatsBack] once her beats come back; it tries again by itself meanwhile.
     */
    suspend fun beatFailed(failure: MindLinkException) {}

    /** Her beats come back after [beatFailed]: what he was shown is taken down. */
    suspend fun beatsBack() {}

    /**
     * How she feels at [nowMillis], as her prompt would show it: her own feelings as she set them,
     * those this route is given. Her stream tells her when one of them has faded across a strength
     * word or was set where it did not see ([StreamChanges.feelingLines]). Null where it cannot be read.
     */
    suspend fun feelings(nowMillis: Long): List<FeltNow>? = null

    /** Her own voice sections of her card, word for word ([com.opendroid.ai.core.persona.PersonaVoice.reminder]), for the end of her stream's rules; null where there are none. */
    suspend fun voice(): String? = null

    /**
     * A number that is another one whenever her notes have changed, whoever changed them. Her
     * stream builds its start again when they changed where it did not see: in her notebook pass,
     * her sleep or an outing. Null where it cannot be read.
     */
    suspend fun notesMark(): Long? = null

    /**
     * A page of her own files that fits the newest talk ([his] newest words to her first, [hers]
     * her own last line) and is not among [shown] (labels), or null when none does. Her card:
     * "After this page come more pages of your own files when they fit the moment".
     */
    suspend fun pageFor(his: List<String>, hers: String?, shown: Set<String>): HerPage? = null

    /**
     * Her notes that fit the newest talk (as for [pageFor]) and are not in front of her: live ones
     * not among [shown] (storage keys) and ones that wait in her archive since her notebook was
     * full, none of those that came up in the beat before ([before]), a few at most; or null when
     * none fits. They go into the same beat as a page of her files, ahead of it: what she thought
     * yesterday is in front of her when the subject comes back (HER_PRINCIPLES, "Steady").
     */
    suspend fun notesFor(his: List<String>, hers: String?, shown: Set<String>, before: Set<String>): HerNotes? = null

    /** What her stream is told about looking at his asking ([StreamLook]) as things are set now; null where she cannot use the phone herself. */
    suspend fun look(): StreamLook? = null

    /**
     * Takes the look he asked for ([at]; [command] as she wrote it after the two angle brackets):
     * one picture through the camera that faces that way, through the app's one look path
     * ([com.opendroid.ai.core.life.eyes.HisLooks]) with her ages check in front of every picture.
     * Runs beside her beats, never as one. What it came to is for her next beat.
     */
    suspend fun lookForHim(at: com.opendroid.ai.core.life.OutingKind.LookAt, command: String): Looked =
        Looked(listOf(com.opendroid.ai.core.life.eyes.HisLook.streamNotTaken("the camera is not within reach here")))

    /**
     * She wrote `>> look` ([command]) and no look was taken, because it was not at his asking
     * ([why], in the app's words): kept for the chat as a look from a reply that was not taken is.
     */
    suspend fun lookNotTaken(command: String, why: String) {}

    /** Her stream as it last ran before the one starting now ([LastStream]); null when none ran on this phone, or it cannot be read. */
    suspend fun lastStream(): LastStream? = null

    /**
     * Her stream runs at [atMillis]: kept, so that one that breaks off without a word still leaves
     * about when it last ran. Not suspending, as [streamEnded] is not: the two are never written across each other.
     */
    fun streamAlive(atMillis: Long) {}

    /** A beat of hers began at [atMillis]: kept in memory, and written with the next [streamAlive] or [streamEnded]. */
    fun beatStarted(atMillis: Long) {}

    /** What her stream that starts now was told of how the last one stopped ([LastStream.stops]): it is not told again. */
    fun stopsTold() {}

    /** Her stream is stopped at [atMillis], and [why]. Not suspending: her mind is stopped from whatever thread stops it. */
    fun streamEnded(atMillis: Long, why: StreamEnd) {}

    /**
     * The tail of a beat of her own time (NEAR or ALONE): the facts her blank page used to
     * give her about a moment of her own ([com.opendroid.ai.core.persona.PersonaOwnTime.streamTail]),
     * one per line, so that her mind tells her only the ones that changed since she was last told.
     */
    suspend fun ownTail(nowMillis: Long): List<String> = emptyList()

    /**
     * What her blank page told her about her own time that the rules of her stream say
     * ([PersonaOwnTime.StreamMarks]: a picture of herself, what she can go and do, how she sleeps),
     * read when the start of her stream is built and now and then after. Null where it cannot be
     * read: then the rules say only what is sure.
     */
    suspend fun ownMarks(nowMillis: Long): PersonaOwnTime.StreamMarks? = null

    /**
     * 1.0.19: one plain fact, told once on this phone, the first time her hands on his screen are connected and his apps are
     * offered to her: that they are. Null every other time, and until then.
     */
    suspend fun handsNews(nowMillis: Long): String? = null
}
