package com.opendroid.ai.core.life.eyes

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.data.models.CameraWhich
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A look he asks for (OWN_LIFE_PLAN phase 2, at his order): in a reply of hers, when he asks
 * her to look at him or at something, she ends the reply with `>> look` (the front camera,
 * which faces him; [OutingKind.LookAt.FRONT]) or `>> look back` (the back camera, away from
 * him). The app takes one frame through the camera that faces that way as the phone is folded,
 * only while his screen is on and unlocked, and the frame reaches her in a turn right after
 * ([HisLooks]): her own model sees it where her brain sees, else the describer's words.
 *
 * It is his act, not her own time: nothing of it is written in her ledger (I10) and her looks
 * of the day do not limit it. He is told each time where his settings say so. Where the camera
 * or her eyes are off, she is told in an app fact exactly what he would switch on ([whyNot]),
 * so that she can say it.
 *
 * "look" is seeing what is really there now. It is never a picture of herself: that is
 * `>> make a picture of me`, made from a picture of her, which shows nothing of what is real.
 */
object HisLook {

    /** The commands that are a look, by what they say, after the two angle brackets. */
    private val FRONT = Regex("""^(?:look|look at (?:you|him|me|his face|your boyfriend)|look front|look forward|look with the front camera|look through the front camera)$""")
    private val BACK = Regex("""^(?:look back|look behind|look away|look out|look with the back camera|look through the back camera)$""")
    private val AROUND = Regex("""^look around$""")

    /**
     * The look [command] asks for, or null when it is no look (a search such as "look up the
     * weather" is not one): `look` faces him, `look back` faces away, `look around` is one of each.
     */
    fun parse(command: String): OutingKind.LookAt? {
        val words = command.trim().lowercase(Locale.ROOT).trimEnd('.', '!', '?', ' ').replace(Regex("""\s+"""), " ")
        return when {
            FRONT.matches(words) -> OutingKind.LookAt.FRONT
            BACK.matches(words) -> OutingKind.LookAt.BACK
            AROUND.matches(words) -> OutingKind.LookAt.AROUND
            else -> null
        }
    }

    /**
     * Why a look he asks for cannot be had now: [words], the plain fact, as she is told it; [row], the same for the phone's
     * row to him in the chat, with what he would do about it (the switch, the card, the button) where there is something.
     * The manual stays in his row and on his screen: what she is told is what is so.
     */
    enum class Why(val words: String, val row: String = words) {
        OWN_LIFE_OFF("your own life is off in his settings", "\"Her own life\" or \"Her own time\" is off: both are switched on in the HER OWN LIFE settings"),
        CAMERA_OFF("camera looks are off in his settings", "\"Camera looks\" is off: it is switched on in the HER OWN LIFE settings"),
        EYES_OFF("your eyes are off in his settings", "\"Her eyes\" is off, or its consent sheet is not taken: both are in the HER OWN LIFE settings"),
        OWN_HARDWARE(
            "his privacy setting keeps everything on his own hardware, so no picture goes out",
            "the privacy setting keeps everything on your own hardware, so no picture goes out: another privacy setting lets one out"
        ),
        NO_CAMERA_PERMISSION("the app may not use the camera", "the app may not use the camera: it is allowed for the app in Android's settings"),
        NEEDS_A_TAP("the camera needs one tap of his after the phone restarted", "the camera needs one tap after the phone restarted: \"Eyes and ears\" in the app's notification"),
        SCREEN_OFF("his screen is off or locked: a look happens only while his screen is on and unlocked, so he sees the camera light"),
        CALL("a phone call is going on"),
        IN_USE("another app is using the camera"),
        FRONT_OFF(
            "his settings let you look through the back camera only",
            "the settings allow the back camera only: \"Front and back\" under Camera looks allows the one that faces you"
        ),
        FOLDED_NO_BACK(FoldState.Refusal.FOLDED_NO_BACK.words),
        FOLD_UNKNOWN(FoldState.Refusal.UNKNOWN.words),
        NO_EYES_NOW("you cannot see pictures yourself with the brain he set, and the describer that looks for you is not set up in his settings"),
        EYES_RESTING("you cannot see pictures yourself with the brain he set, and the describer that looks for you is resting a few minutes: its service was busy"),
        EYES_STOPPED("you cannot see pictures yourself with the brain he set, and the describer that looks for you is stopped until he looks at its settings")
    }

    /** Why no picture can reach her, by why her eyes' gate is shut ([HerEyes.gate]); not set up where it does not say. */
    fun noEyes(eyes: HerEyes.Why?): Why = when (eyes) {
        HerEyes.Why.RESTING -> Why.EYES_RESTING
        HerEyes.Why.STOPPED -> Why.EYES_STOPPED
        else -> Why.NO_EYES_NOW
    }

    /**
     * Why a picture of a look did not reach her, in her world's words ([HerEyes.Why] is said in the
     * builders' terms of the describer's service). Each says what happened, and what he would do where
     * that is his.
     */
    fun eyesWords(why: HerEyes.Why): String = when (why) {
        HerEyes.Why.OFF -> "your eyes are switched off in his settings"
        HerEyes.Why.OWN_HARDWARE -> HerEyes.Why.OWN_HARDWARE.words
        HerEyes.Why.NO_KEY -> "the describer that looks for you is not set up in his settings"
        HerEyes.Why.MODEL_REFUSED -> "the describer set in his settings is not one that keeps what it looks at private"
        HerEyes.Why.STOPPED -> "the describer that looks for you is stopped until he looks at its settings"
        HerEyes.Why.RESTING -> "the describer that looks for you is resting a few minutes: its service was busy"
        HerEyes.Why.DAY_USED_UP -> HerEyes.Why.DAY_USED_UP.words
        HerEyes.Why.CALLS_LOW -> "what is left of your own time today is too little for it"
        HerEyes.Why.TOO_SMALL, HerEyes.Why.NOT_A_PICTURE, HerEyes.Why.TOO_LARGE, HerEyes.Why.UNREADABLE,
        HerEyes.Why.DECLINED, HerEyes.Why.EMPTY, HerEyes.Why.TIMEOUT, HerEyes.Why.FAILED -> why.words
        HerEyes.Why.KEY_REFUSED -> "the describer's service turned the app away, so your eyes are switched off and he is told"
        HerEyes.Why.BALANCE -> "what he keeps paid in at the describer's service has run too low"
        HerEyes.Why.BUSY -> "the describer's service is busy, so your eyes rest 10 minutes"
        HerEyes.Why.UNSUPPORTED -> "the describer could not take this picture"
        HerEyes.Why.NETWORK -> "the describer's service could not be reached"
        HerEyes.Why.LOST -> "the connection to the describer broke off after the picture went out"
        HerEyes.Why.AGE_CHECK_FAILED -> "the age check on it failed, so the app does not show it to you"
        HerEyes.Why.TOO_MANY -> "your brain takes fewer pictures at a time than this look took, so this one was left off"
    }

    /**
     * Why a look at [at] cannot be had as things stand, or null when it can. [phone] is the
     * phone now, [ready] whether the app may use a camera, [armed] whether the service holds
     * the camera type, [eyesReady] whether a picture can reach her at all (her own model sees,
     * or the describer is ready), [plan] the cameras the fold allows, [eyes] why her eyes' gate
     * is shut where it is ([noEyes]).
     */
    fun whyNot(
        config: LLMConfig,
        at: OutingKind.LookAt,
        phone: CameraLook.Phone,
        ready: Boolean,
        armed: Boolean,
        eyesReady: Boolean,
        plan: CameraLook.Plan?,
        eyes: HerEyes.Why? = null
    ): Why? = when {
        // A look is something of her own life: with that off, the camera is not hers to open.
        !config.personaOwnLife || !PersonaOwnTime.isOn(config) -> Why.OWN_LIFE_OFF
        !config.personaCameraLooks -> Why.CAMERA_OFF
        !config.personaEyes || !HerEyes.consentCovers(config) -> Why.EYES_OFF
        config.routePolicy == RoutePolicy.OWN_HARDWARE -> Why.OWN_HARDWARE
        !ready -> Why.NO_CAMERA_PERMISSION
        !armed -> Why.NEEDS_A_TAP
        at == OutingKind.LookAt.FRONT && config.personaCameraWhich != CameraWhich.FRONT_AND_BACK -> Why.FRONT_OFF
        !eyesReady -> noEyes(eyes)
        !phone.screenOn || !phone.unlocked -> Why.SCREEN_OFF
        phone.inCall -> Why.CALL
        phone.cameraInUse -> Why.IN_USE
        plan is CameraLook.Plan.Refused -> when (plan.why) {
            FoldState.Refusal.FRONT_OFF -> Why.FRONT_OFF
            FoldState.Refusal.FOLDED_NO_BACK -> Why.FOLDED_NO_BACK
            FoldState.Refusal.UNKNOWN -> Why.FOLD_UNKNOWN
        }
        else -> null
    }

    /**
     * Her app fact about looking, in every reply where she can use the phone (P2-1 for his
     * looks): what `>> look` does, that she has seen nothing until the picture comes, that it
     * is not a picture of herself (and not `>> make a picture of me`, named only where she can
     * make one, [makesPictures]), and, when it does not work now, exactly what he would switch
     * on ([standing]).
     */
    fun factLine(standing: Why?, ownEyes: Boolean, tellsHim: Boolean, frontToo: Boolean, makesPictures: Boolean = false): String = buildString {
        append("- When he asks you to look at him or at something, whether you can see him, or what you see, you can look for real through the phone's camera: ")
        append(if (frontToo) ">> look   (the front camera, which faces him)   or   >> look back   (the back camera, away from him). " else ">> look back   (the back camera, away from him; his settings keep the front one off). ")
        append("The app takes one picture and it reaches you in a turn right after this reply")
        append(if (ownEyes) ", and you see it yourself" else ": a describer that is not you looks at it, and you get its words")
        append(". Until it comes you have seen nothing, so say nothing yet about what is there. Nothing of it is kept. ")
        append("A look at his asking is not taken from your own time or your looks of the day. ")
        append("Android shows its camera light")
        if (tellsHim) append(", and the app tells him each time")
        append(". ")
        append(
            if (makesPictures) {
                "Looking is not a picture of yourself: >> make a picture of me makes a new picture of you from one you have, and shows nothing of what is really there."
            } else {
                "Looking is seeing what is really there now; it is not a picture of yourself."
            }
        )
        if (standing != null) append(" Right now a look does not work, because ").append(standing.words).append(". If he asks you to look, that is why none comes; whether you say so, and how, is yours.")
        append('\n')
    }

    /** Her app fact in the turn right after a look, in [factLine]'s place: she has just looked, and one look goes with each message of his (said once). */
    const val JUST_LOOKED_LINE =
        "- You just looked, at his asking: what came of it is in the line about the look below. One look goes with each message of his.\n"

    /**
     * Why a look was not taken because of who asked: the message was not surely his (another
     * voice, a voice heard before his is enrolled, or heard while the phone was locked).
     */
    const val NOT_HIS_ASKING =
        "the voice that asked could not be told for his, so no look goes on it: he asks in the chat, or with his enrolled voice while the phone is unlocked"

    /** The one turn a look's picture rides on: nobody wrote it, and it says so. */
    const val TURN =
        "(not from him, and not a message: this is what you saw through the camera just now. a picture has to ride on a turn, " +
            "so the app puts it here. the app's lines above say which camera and when.)"

    /** The turn after a look that brought no picture to her: nobody wrote it either, and it says so. */
    const val TURN_WITHOUT_PICTURE =
        "(not from him, and not a message: you looked at his asking, and the app's lines above say what came of it. what you do with it is yours.)"

    /** The row the chat keeps of a look: the camera and the time, never what was seen (I6). */
    fun row(name: String, camera: String, atMillis: Long, clock: (Long) -> String = ::hhmm): String =
        "$name looked through the $camera at ${clock(atMillis)}, at his asking. The picture is not kept."

    /** The row the chat keeps of a look that was not taken, and why. */
    fun notTakenRow(why: String): String = "The app did not look through the camera: $why."

    /**
     * Her prompt's line about the frame of a look, for the turn right after: where she sees
     * it herself, that it is attached; where the describer looked, its words (fenced, in memory
     * only); a kid frame as kid only; what else came of it in the app's words.
     */
    fun sawLine(camera: String, facesHim: Boolean, atMillis: Long, result: CameraLook.Result, clock: (Long) -> String = ::hhmm): String = buildString {
        append("At his asking you looked through the ").append(camera)
        if (facesHim) append(", which faces him,")
        append(" at ").append(clock(atMillis)).append(". ")
        when (result) {
            is CameraLook.Result.Shown -> append("The picture is attached to the last turn: you see it yourself, as the camera took it. If you say anything of it, say only what is really in it. Nothing of it is kept.")
            is CameraLook.Result.Described -> when {
                result.kid != null -> append("kid: the app marks what the camera saw kid (").append(result.kid.why.replace("===", "= = =")).append("), so it does not show it to you or say what is in it.")
                result.ages !is KidGuard.Ages.Read -> append(KidGuard.noAges(result.seer).replaceFirstChar { it.uppercase() }).append(", so the app does not show it to you.")
                else -> {
                    val words = result.words.replace(Regex("""\s*\n\s*"""), " ").trim().trimEnd('.').replace('"', '\'').replace("===", "= = =")
                    append("A describer that is not you looked at the picture and wrote: \"").append(words).append(".\" You do not see it, and its words can be wrong: what they do not say is not known.")
                }
            }
            is CameraLook.Result.Dark -> append("It was ").append(CameraLook.DARK_WORDS)
            CameraLook.Result.Blank -> append("It was ").append(CameraLook.BLANK_WORDS)
            is CameraLook.Result.NotSeen -> append("The picture did not reach you: ").append(eyesWords(result.why)).append('.')
            is CameraLook.Result.Failed -> append("No picture was taken: ").append(result.why.words).append('.')
        }
    }

    private fun hhmm(millis: Long): String = SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(millis))

    // ── In her stream (CONTINUOUS_PLAN Phase 1): no reply and no turn, so the picture rides on her next beat ──

    /** What her stream is told about looking at his asking: the line of its rules, and the "sight" fact of "you, now". */
    data class Stream(val rule: String, val sight: String)

    /** He spoke or wrote to her this recently before the beat she wrote `>> look` in: the look is at his asking. */
    const val ASKED_WITHIN_SECONDS = 20

    /**
     * The line of her stream's rules about looking ([factLine], for a stream that has no reply
     * and no turn): what `>> look` does, that the picture is in front of her in her next beat,
     * that she has seen nothing until then, when it counts as his asking, and that it is not a
     * picture of herself. What holds a look right now is not said here: this line is kept for many
     * beats, and what stands in the way is in "you, now" ([streamSight]) and in what she is told
     * when she looks.
     */
    fun streamRule(ownEyes: Boolean, tellsHim: Boolean, frontToo: Boolean, makesPictures: Boolean, ownLooks: Boolean): String = buildString {
        append("- looking: when he asks you to look at him or at something, whether you can see him, or what you see, you can look for real through the phone's camera. ")
        append("write it as the last line of a beat: ")
        append(if (frontToo) ">> look   (the front camera, which faces him)   or   >> look back   (the back camera, away from him). " else ">> look back   (the back camera, away from him; his settings keep the front one off). ")
        append("the app takes one picture, only while his screen is on and unlocked, and it is in front of you in your next beat")
        append(if (ownEyes) ": you see it yourself. " else ": a describer that is not you looks at it, and you get its words. ")
        append("until then you have seen nothing, so say nothing yet about what is there. nothing of it is kept. ")
        append("it is at his asking only: he spoke or wrote to you in the $ASKED_WITHIN_SECONDS s before that beat, and one look goes with each time he asks. ")
        append("it is not taken from your own time or your looks of the day")
        append(if (ownLooks) "; on your own it is go: look. " else ". ")
        append("android shows its camera light")
        if (tellsHim) append(", and the app tells him each time")
        append(". ")
        append(
            if (makesPictures) {
                "looking is not a picture of yourself: >> make a picture of me makes a new picture of you from one you have, and shows nothing of what is really there."
            } else {
                "looking is seeing what is really there now; it is not a picture of yourself."
            }
        )
    }

    /** The "sight" fact of "you, now" in her stream: what works, or what holds a look as his settings and the phone's grants stand. */
    fun streamSight(standing: Why?, ownLooks: Boolean): String =
        if (standing != null) {
            "a look does not work now, because ${standing.words}"
        } else {
            "you see when you look: >> look when he asks you to" + if (ownLooks) ", go: look on your own" else ""
        }

    /** One picture of a look at his asking, as her stream is told it in the beat it reaches her in. */
    fun streamSaw(camera: String, facesHim: Boolean, result: CameraLook.Result): String = buildString {
        append("you looked through the ").append(camera)
        if (facesHim) append(", which faces him,")
        append(" at his asking. ")
        when (result) {
            is CameraLook.Result.Shown ->
                append("the picture is in front of you in this beat, as the camera took it: you see it yourself. if you say anything of it, say only what is really in it. it is not kept: after this beat it is gone.")
            is CameraLook.Result.Described -> when {
                result.kid != null -> append("kid: the app marks what the camera saw kid (").append(result.kid.why.replace("===", "= = ="))
                    .append("), so it does not show it to you or say what is in it.")
                result.ages !is KidGuard.Ages.Read -> append(KidGuard.noAges(result.seer)).append(", so the app does not show it to you.")
                else -> {
                    val words = result.words.replace(Regex("""\s*\n\s*"""), " ").trim().trimEnd('.').replace('"', '\'').replace("===", "= = =")
                    append("a describer that is not you looked at the picture and wrote: \"").append(words)
                        .append(".\" you do not see it, and its words can be wrong. the picture is not kept.")
                }
            }
            is CameraLook.Result.Dark -> append("it was ").append(CameraLook.DARK_WORDS)
            CameraLook.Result.Blank -> append("it was ").append(CameraLook.BLANK_WORDS)
            is CameraLook.Result.NotSeen -> append("the picture did not reach you: ").append(eyesWords(result.why)).append('.')
            is CameraLook.Result.Failed -> append("no picture was taken: ").append(result.why.words).append('.')
        }
    }

    /** Why no picture was taken when the camera failed in the middle of a look. */
    const val BROKE_OFF = "the camera broke off"

    /** What her stream is told when she asked to look and no picture was taken, with why. */
    fun streamNotTaken(why: String): String = "you asked to look, but no picture was taken: $why."

    /**
     * What a look he asked for comes to in her stream: the [lines] her next beat is told, and the
     * [pictures] that ride on that beat and no other. In memory only (I6); counts only when printed (I8).
     */
    class StreamSeen(val lines: List<String>, val pictures: List<String>) {
        override fun toString(): String = "StreamSeen(lines=${lines.size}, pictures=${pictures.size})"
    }

    /**
     * [outcome] of [HisLooks.look] for her stream (null: the camera broke off). The only pictures
     * it hands on are those the look came back with as shown ([CameraLook.Result.Shown]), which
     * is only ever after her ages check has passed them ([HerSight]); a picture marked kid, one
     * whose ages could not be read, and one the describer looked at reach her as words or as the
     * kid line, never as a picture. No more pictures than her brain takes at once ([takes]).
     */
    fun forStream(outcome: HisLooks.Outcome?, takes: Int): StreamSeen = when (outcome) {
        null -> StreamSeen(listOf(streamNotTaken(BROKE_OFF)), emptyList())
        is HisLooks.Outcome.NotTaken -> StreamSeen(listOf(streamNotTaken(outcome.why.words)), emptyList())
        is HisLooks.Outcome.Took -> {
            var shown = 0
            val results = outcome.frames.map { frame ->
                val result = frame.result
                if (result is CameraLook.Result.Shown && ++shown > takes) CameraLook.Result.NotSeen(HerEyes.Why.TOO_MANY) else result
            }
            StreamSeen(
                lines = outcome.frames.zip(results).map { (frame, result) -> streamSaw(frame.use.words, frame.use.side == FoldState.Side.FRONT, result) },
                pictures = results.mapNotNull { (it as? CameraLook.Result.Shown)?.jpegBase64 }
            )
        }
    }
}

/** A look he asked for, as the app takes it ([HisLook]): one frame per camera, to her only. */
@Singleton
class HisLooks internal constructor(
    private val sight: suspend (ByteArray) -> HerEyes.Seen,
    /** Why her eyes' gate is shut for a look of his ([HerEyes.gate]), or null when a picture can reach her. */
    private val eyesShut: (LLMConfig) -> HerEyes.Why?,
    private val shutter: Shutter,
    private val phoneNow: () -> CameraLook.Phone,
    private val posture: suspend () -> FoldState.Posture,
    private val near: suspend () -> Boolean?,
    private val ready: () -> Boolean,
    private val armed: () -> Boolean,
    private val settings: suspend () -> LLMConfig,
    private val clock: () -> Long
) {
    @Inject
    constructor(sight: HerSight, eyes: HerEyes, camera: HerCamera, fold: FoldState, arm: CameraArm, settings: SettingsRepository) : this(
        sight = { jpeg -> sight.see(jpeg, Describe.Source.CAMERA, forHim = true) },
        eyesShut = { config ->
            if (sight.brainSees(config)) eyes.gate(config, brainSees = true, forHim = true) else eyes.gate(config, forHim = true)
        },
        shutter = camera,
        phoneNow = camera::phone,
        posture = fold::posture,
        near = camera::near,
        ready = camera::ready,
        armed = { arm.held.value },
        settings = { settings.llmConfig.first() },
        clock = System::currentTimeMillis
    )

    /**
     * Who is told each time a look is taken, where his settings say so: the service's silent
     * "Yume looked through the front camera" notification, by the camera's words.
     */
    @Volatile var tellHim: ((String) -> Unit)? = null

    /** What a look came to. */
    sealed class Outcome {
        /** No frame, and why, with what he would do about it. */
        data class NotTaken(val why: HisLook.Why) : Outcome()

        /** One frame per camera, in order. */
        data class Took(val frames: List<CameraLook.Frame>) : Outcome()
    }

    /** Why a look at [at] cannot be had now, or null when it can. */
    suspend fun whyNot(config: LLMConfig, at: OutingKind.LookAt): HisLook.Why? {
        val eyes = eyesShut(config)
        val early = HisLook.whyNot(config, at, phoneNow(), ready(), armed(), eyes == null, plan = null, eyes = eyes)
        if (early != null) return early
        return HisLook.whyNot(config, at, phoneNow(), ready(), armed(), eyes == null, CameraLook.plan(at, posture(), CameraLook.frontToo(config)), eyes)
    }

    /** Why a look does not work right now, for her app fact, or null when it does; read without waiting. */
    fun standing(config: LLMConfig, at: OutingKind.LookAt): HisLook.Why? {
        val eyes = eyesShut(config)
        return HisLook.whyNot(config, at, phoneNow(), ready(), armed(), eyes == null, plan = null, eyes = eyes)
    }

    /**
     * Her app fact about looks he asks for ([HisLook.factLine]), in a reply where she can use the
     * phone; null where she cannot. Her reply in the chat and a try of her brain ("Try her brain")
     * both ask here, so the two are told the same. [makesPictures] is whether she can make a
     * picture of herself as things are set.
     */
    fun replyFact(config: LLMConfig, makesPictures: Boolean): String? {
        if (!config.personaActionsEnabled) return null
        val frontToo = CameraLook.frontToo(config)
        val at = if (frontToo) OutingKind.LookAt.FRONT else OutingKind.LookAt.BACK
        return HisLook.factLine(
            standing = standing(config, at),
            ownEyes = com.opendroid.ai.core.persona.PersonaEngine.imagesReachChatModel(config),
            tellsHim = config.personaCameraTellMe,
            frontToo = frontToo,
            makesPictures = makesPictures
        )
    }

    /**
     * What her stream is told about looks he asks for ([HisLook.Stream]): the line of its rules and
     * the "sight" fact of "you, now"; null where she cannot use the phone herself. The fact says
     * what holds a look as his settings and the phone's grants stand; his screen going off, a call
     * or another app at the camera is for the moment, and is said when she looks.
     */
    fun streamFacts(config: LLMConfig, makesPictures: Boolean): HisLook.Stream? {
        if (!config.personaActionsEnabled) return null
        val frontToo = CameraLook.frontToo(config)
        val at = if (frontToo) OutingKind.LookAt.FRONT else OutingKind.LookAt.BACK
        val calm = phoneNow().copy(screenOn = true, unlocked = true, inCall = false, cameraInUse = false)
        val eyes = eyesShut(config)
        val standing = HisLook.whyNot(config, at, calm, ready(), armed(), eyes == null, plan = null, eyes = eyes)
        // A look of her own (go: look) has the same switches behind it.
        val ownLooks = standing == null
        return HisLook.Stream(
            rule = HisLook.streamRule(
                ownEyes = com.opendroid.ai.core.persona.PersonaEngine.imagesReachChatModel(config),
                tellsHim = config.personaCameraTellMe,
                frontToo = frontToo,
                makesPictures = makesPictures,
                ownLooks = ownLooks
            ),
            sight = HisLook.streamSight(standing, ownLooks)
        )
    }

    /**
     * One look at [at], as he asked: each camera the fold allows, one frame each, in memory;
     * a dark or flat frame goes nowhere; the rest go to her ([HerSight.see], his act). Every
     * frame is zeroed once it is done with.
     */
    suspend fun look(at: OutingKind.LookAt): Outcome {
        val config = settings()
        whyNot(config, at)?.let { return Outcome.NotTaken(it) }
        val plan = CameraLook.plan(at, posture(), CameraLook.frontToo(config)) as? CameraLook.Plan.Takes
            ?: return Outcome.NotTaken(HisLook.Why.FOLD_UNKNOWN)
        val frames = ArrayList<CameraLook.Frame>()
        for (use in plan.uses) {
            if (near() == true) {
                frames += CameraLook.Frame(use, clock(), taken = false, result = CameraLook.Result.Dark(near = true))
                continue
            }
            when (val shot = shutter.take(use.lens) { phoneNow().let { it.screenOn && it.unlocked && !it.inCall } }) {
                is Shot.Failed -> frames += CameraLook.Frame(use, clock(), taken = false, result = CameraLook.Result.Failed(shot.why))
                is Shot.Taken -> try {
                    val takenAt = clock()
                    if (config.personaCameraTellMe) tellHim?.invoke(use.words)
                    val result = when {
                        shot.light.dark -> CameraLook.Result.Dark(near = false)
                        shot.light.blank -> CameraLook.Result.Blank
                        else -> resultOf(sight(shot.jpeg), takenAt)
                    }
                    frames += CameraLook.Frame(use, takenAt, taken = true, result = result)
                } finally {
                    shot.jpeg.fill(0)
                }
            }
        }
        return Outcome.Took(frames)
    }

    private fun resultOf(seen: HerEyes.Seen, atMillis: Long): CameraLook.Result = when (seen) {
        is HerEyes.Seen.Shown -> CameraLook.Result.Shown(seen.jpegBase64)
        is HerEyes.Seen.Described ->
            CameraLook.Result.Described(seen.words, seen.ages, seen.cutOff, KidGuard.flagOfPicture(seen.words, seen.ages, atMillis, seen.seer), seen.seer)
        is HerEyes.Seen.NotSeen -> CameraLook.Result.NotSeen(seen.why)
    }
}
