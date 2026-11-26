package com.opendroid.ai.core.life.eyes

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OutingRules
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.data.models.CameraBounds
import com.opendroid.ai.data.models.CameraWhich
import com.opendroid.ai.data.models.LLMConfig
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her camera looks (OWN_LIFE_PLAN phase 2), as rules: when one is offered and when one may
 * begin, which cameras a look takes, whether a frame is too dark to be worth her eyes, and
 * what she is shown of what came of it. Pure: the phone's state is passed in.
 *
 * A look is a `go: look [back | front | around]` line in a moment of hers, never a verb of a
 * step: nothing she reads on an outing can reach the camera. It runs only while his screen is
 * on and unlocked (so Android's camera light is seen), while she is awake, with no call going
 * on, no other app holding a camera, the battery at [BATTERY_PERCENT] or more and the phone not
 * too hot, with [OwnLedger.Start.STEP] calls on her own left, with looks left today and with
 * the service holding the camera type. His talk, Stop, his screen going off and a call call
 * it off while it runs (§1.1).
 */
object CameraLook {

    /** The phone as a look needs it, read at once, without waiting: it is asked again at every frame while the camera settles. */
    data class Phone(
        val screenOn: Boolean,
        val unlocked: Boolean,
        val inCall: Boolean,
        val cameraInUse: Boolean,
        val batteryPercent: Int,
        val thermalStatus: Int
    )

    /** The look as a moment of hers is offered it: [left] looks today, the front camera too with [frontToo]. */
    data class Offer(
        val frontToo: Boolean,
        val left: Int,
        /** He is told each time she looks ([LLMConfig.personaCameraTellMe]). */
        val tellsHim: Boolean,
        /** His screen is off or locked right now, so a look now would be refused. */
        val screenOff: Boolean,
        /** The phone has a hinge: how it is folded changes which camera faces him. */
        val foldable: Boolean = true,
        /** She looks with her own eyes: the frame comes to her own model, after the age check ([HerSight]). */
        val ownEyes: Boolean = false
    )

    /** Why a look does not begin now; [words] are what she is told. */
    enum class Refusal(val words: String) {
        SCREEN_OFF("his screen was off or locked: a look happens only while his screen is on, so he can see the camera light"),
        CALL("a phone call was going on"),
        TALKING("he was talking to you"),
        POWER("the phone's battery was under $BATTERY_PERCENT% or it was too hot"),
        CALLS_LOW("fewer than $CALLS_NEEDED of his calls on your own were left"),
        USED_UP("no camera looks were left today"),
        IN_USE("another app was using the camera")
    }

    /** A look needs the battery at this or more. */
    const val BATTERY_PERCENT = 20

    /** A look needs this many calls on her own left: her eyes and her moment of looking. */
    const val CALLS_NEEDED = 10

    /**
     * Why a look may not begin as things stand, or null when it may: his screen off or locked,
     * a call, his talk, the battery or the heat, too few calls on her own ([callsLeft] null:
     * the ledger cannot be read), no looks left today ([left]), another app on a camera.
     */
    fun refusal(phone: Phone, talking: Boolean, callsLeft: Int?, left: Int): Refusal? = when {
        !phone.screenOn || !phone.unlocked -> Refusal.SCREEN_OFF
        phone.inCall -> Refusal.CALL
        talking -> Refusal.TALKING
        powerLow(phone) -> Refusal.POWER
        callsLeft == null || callsLeft < CALLS_NEEDED -> Refusal.CALLS_LOW
        left <= 0 -> Refusal.USED_UP
        phone.cameraInUse -> Refusal.IN_USE
        else -> null
    }

    /** The battery under [BATTERY_PERCENT], or the phone at THERMAL_STATUS_SEVERE or hotter. */
    fun powerLow(phone: Phone): Boolean =
        phone.batteryPercent in 0 until BATTERY_PERCENT || phone.thermalStatus >= OutingRules.THERMAL_SEVERE

    /** His number of camera looks in any 24 hours. */
    fun perDay(config: LLMConfig): Int = config.personaCameraPerDay.coerceIn(0, CameraBounds.MAX_PER_DAY)

    /** The front camera, toward him, is his to allow. */
    fun frontToo(config: LLMConfig): Boolean = config.personaCameraWhich == CameraWhich.FRONT_AND_BACK

    /** The log's count of frames taken through a camera on a look: what his number of looks a day counts. */
    const val CAMERA_LOOKS = "camera looks"

    /** The log's count of frames too dark or too flat for her eyes. */
    const val TOO_DARK = "frames too dark"

    /** The log's category of a look a camera could not take, by why ([Shot.Fail]). */
    const val CAMERA_PREFIX = "camera:"

    /** The camera looks of the 24 hours before [nowMillis], from her log. */
    fun usedToday(entries: List<HerLog.Entry>, nowMillis: Long): Int =
        entries.filter { it.kind == HerLog.Kind.LOOK && it.startedAt > nowMillis - OwnLedger.WINDOW_MILLIS && it.startedAt <= nowMillis }
            .sumOf { it.counts[CAMERA_LOOKS] ?: 0 }

    /** The pictures her eyes looked at through a camera in the 24 hours before [nowMillis], for the status card. */
    fun describedToday(entries: List<HerLog.Entry>, nowMillis: Long, picturesKey: String): Int =
        entries.filter { it.kind == HerLog.Kind.LOOK && it.startedAt > nowMillis - OwnLedger.WINDOW_MILLIS && it.startedAt <= nowMillis }
            .sumOf { it.counts[picturesKey] ?: 0 }

    // ── Which cameras ────────────────────────────────────────────────────────────────

    /** The ways a look at [at] faces, in order: `around` is the back, then the front where he allows it. */
    fun sides(at: OutingKind.LookAt, frontToo: Boolean): List<FoldState.Side> = when (at) {
        OutingKind.LookAt.BACK -> listOf(FoldState.Side.BACK)
        OutingKind.LookAt.FRONT -> listOf(FoldState.Side.FRONT)
        OutingKind.LookAt.AROUND -> if (frontToo) listOf(FoldState.Side.BACK, FoldState.Side.FRONT) else listOf(FoldState.Side.BACK)
    }

    /** The cameras a look takes, or why it takes none. */
    sealed class Plan {
        data class Takes(val uses: List<FoldState.Pick.Use>) : Plan()
        data class Refused(val why: FoldState.Refusal) : Plan()
    }

    /**
     * The cameras a look at [at] takes as the phone stands ([posture]): for each way it faces,
     * the camera that faces that way ([FoldState.pick]). A way no camera faces is left out of
     * `around`; a look with no camera at all is refused with the first reason.
     */
    fun plan(at: OutingKind.LookAt, posture: FoldState.Posture, frontToo: Boolean): Plan {
        val picks = sides(at, frontToo).map { FoldState.pick(posture, it, frontToo) }
        val uses = picks.filterIsInstance<FoldState.Pick.Use>().distinctBy { it.lens }
        if (uses.isNotEmpty()) return Plan.Takes(uses)
        val refused = picks.filterIsInstance<FoldState.Pick.Refused>().firstOrNull()?.why ?: FoldState.Refusal.UNKNOWN
        return Plan.Refused(refused)
    }

    /** What the cameras of a look are called in the log and in his notification: "back camera", "back and front cameras". */
    fun where(uses: List<FoldState.Pick.Use>): String = when (uses.size) {
        0 -> "camera"
        1 -> uses.single().words
        else -> uses.joinToString(" and ") { it.words.removeSuffix(" camera") } + " cameras"
    }

    /**
     * What he is asked to let her look through, where his settings ask him first: "the back
     * camera"; a camera that faces him says so; `around` names both, one picture each.
     */
    fun askWords(uses: List<FoldState.Pick.Use>): String = when (uses.size) {
        0 -> "the phone's camera"
        1 -> facing(uses.single())
        else -> uses.joinToString(" and then ") { facing(it) } + " (one picture each)"
    }

    private fun facing(use: FoldState.Pick.Use): String = "the " + use.words + when {
        use.words == FoldState.OUTER_CAMERA -> ", which faces you while the phone is folded"
        use.side == FoldState.Side.FRONT -> ", which faces you"
        else -> ""
    }

    /** How far a frame is turned to stand upright with the screen turned [displayDegrees] (as CameraX works it out). */
    fun uprightDegrees(sensorDegrees: Int, displayDegrees: Int, front: Boolean): Int =
        if (front) (sensorDegrees + displayDegrees) % 360 else (sensorDegrees - displayDegrees + 360) % 360

    // ── The light ────────────────────────────────────────────────────────────────────

    /** Under this mean luma (0 to 255) a frame is too dark: the phone is face down or in a pocket. */
    const val DARK_MEAN = 12

    /** Under this spread of luma a frame is one flat colour: the lens is covered. */
    const val FLAT_SPREAD = 4

    /** How a frame is lit: its mean luma and how far its pixels spread around it (the standard deviation). */
    data class Light(val mean: Int, val spread: Int) {
        /** Too dark to be worth a look. */
        val dark: Boolean get() = mean < DARK_MEAN

        /** One flat colour, the lens covered. */
        val blank: Boolean get() = !dark && spread < FLAT_SPREAD

        companion object {
            fun of(lumas: IntArray): Light {
                if (lumas.isEmpty()) return Light(0, 0)
                val mean = lumas.sum().toDouble() / lumas.size
                val variance = lumas.sumOf { (it - mean) * (it - mean) } / lumas.size
                return Light(Math.round(mean).toInt(), Math.round(Math.sqrt(variance)).toInt())
            }
        }
    }

    /** The luma of one ARGB pixel (BT.601). */
    fun luma(argb: Int): Int {
        val r = (argb shr 16) and 0xff
        val g = (argb shr 8) and 0xff
        val b = argb and 0xff
        return (299 * r + 587 * g + 114 * b) / 1000
    }

    // ── What came of it ──────────────────────────────────────────────────────────────

    /** What came of one camera of a look. */
    sealed class Result {
        /**
         * Her eyes described it: [words] without the `ages:` line, what that line said
         * ([ages]), and the kid flag of the frame ([KidGuard.flagOfPicture]) where it is one.
         */
        data class Described(
            val words: String,
            val ages: KidGuard.Ages,
            val cutOff: Boolean,
            val kid: KidGuard.Flag?,
            /** Who looked: the describer, or the age check on her own model. */
            val seer: String = KidGuard.DESCRIBER
        ) : Result()

        /**
         * She sees it herself: her brain sees, and the age check found no child and no teen in
         * it. The frame, made ready, goes with her moment of looking; in memory only (I6).
         */
        class Shown(val jpegBase64: String) : Result() {
            override fun toString(): String = "Shown"
        }

        /** Too dark ([near]: the screen was covered before a camera was opened). No call went out for it. */
        data class Dark(val near: Boolean) : Result()

        /** One flat colour: the lens was covered. No call went out for it. */
        data object Blank : Result()

        /** Taken, and her eyes did not describe it. */
        data class NotSeen(val why: HerEyes.Why) : Result()

        /** No frame. */
        data class Failed(val why: Shot.Fail) : Result()
    }

    /** One camera of a look: which one, when, whether a frame was taken through it, and what came of it. */
    data class Frame(val use: FoldState.Pick.Use, val atMillis: Long, val taken: Boolean, val result: Result)

    /** A whole look: its frames in order; [stopped] when it was called off before the end. */
    data class Looked(val frames: List<Frame>, val stopped: Boolean)

    /** Whether her words about a frame may be shown to her: described, no kid in it, and the ages read. */
    fun shows(result: Result): Boolean =
        result is Result.Shown || (result is Result.Described && result.kid == null && result.ages is KidGuard.Ages.Read)

    /** The frames of [looked] she sees herself, for the turn of her moment of looking. */
    fun shownFrames(looked: Looked): List<String> = looked.frames.mapNotNull { (it.result as? Result.Shown)?.jpegBase64 }

    /**
     * Whether a look is worth a moment of looking (one more call of hers): something was
     * described that she can be told of, words or a kid.
     */
    fun worthAMoment(looked: Looked): Boolean =
        !looked.stopped && looked.frames.any { shows(it.result) || (it.result as? Result.Described)?.kid != null }

    /** Whether a kid was in front of her on this look: the kept-line check runs in its moment. */
    fun metKid(looked: Looked): Boolean = looked.frames.any { (it.result as? Result.Described)?.kid != null }

    /**
     * One frame in WHAT YOU SAW (P2-3): "you looked through the back camera at 14:02. the
     * describer wrote: "<words>." the picture is gone." A camera that faces him says so. A
     * frame with a child or a teen in it is shown as kid, without the describer's words; a
     * description without a readable `ages:` line is not shown either.
     */
    fun saw(frame: Frame, clock: String, fenced: (String) -> String): String = buildString {
        append("you looked through the ").append(frame.use.words)
        // The front camera, and the outer one of a folded phone, face him: what it shows is likely him.
        if (frame.use.side == FoldState.Side.FRONT) append(", which faces him,")
        append(" at ").append(clock).append(". ")
        var sent = false
        when (val result = frame.result) {
            is Result.Shown -> {
                sent = true
                append(SHOWN_WORDS)
            }
            is Result.Described -> {
                sent = true
                when {
                    result.kid != null && result.seer == KidGuard.AGE_CHECK ->
                        append("kid: the app marks what you saw kid (").append(fenced(result.kid.why))
                            .append("), so it does not show it to you.")
                    result.kid != null ->
                        append("kid: the app marks what you saw kid (").append(fenced(result.kid.why))
                            .append("), so it does not show you the describer's words.")
                    result.ages !is KidGuard.Ages.Read && result.seer == KidGuard.AGE_CHECK ->
                        append("${KidGuard.NO_AGES_CHECKED}, so the app does not show it to you.")
                    result.ages !is KidGuard.Ages.Read ->
                        append("${KidGuard.NO_AGES}, so the app does not show you its words.")
                    else -> {
                        // The describer's words in quotes, so that where they end and the app's begin is plain.
                        val words = fenced(result.words.replace(Regex("""\s*\n\s*"""), " ").trim().trimEnd('.').replace('"', '\''))
                        append("the describer wrote: \"").append(words).append(".\"")
                        if (result.cutOff) append(" (its words were cut off.)")
                    }
                }
            }
            is Result.Dark -> append(DARK_WORDS).append(" no picture went to the describer.")
            Result.Blank -> append(BLANK_WORDS).append(" no picture went to the describer.")
            is Result.NotSeen -> {
                sent = true
                append("it was not described: ").append(result.why.words).append('.')
            }
            is Result.Failed -> append("no picture was taken: ").append(result.why.words).append('.')
        }
        // Said once a picture went to the describer; a frame that went nowhere says so already.
        append(if (frame.taken && sent) (if (frame.result is Result.Shown) " it is gone after this moment." else " the picture is gone.") else "")
    }

    /** A frame she sees herself, said to her in WHAT YOU SAW. */
    const val SHOWN_WORDS = "you see it yourself: the frame is attached to this moment, as the camera took it."

    /** A dark frame, or the screen covered, said to her. */
    const val DARK_WORDS = "too dark: the phone is probably face down or in a pocket."

    /** A flat frame said to her. */
    const val BLANK_WORDS = "one flat colour: the camera was probably covered."

    /**
     * Why a look came to nothing she could be shown, in a few words for her next moment, or
     * empty when it came to something. The app's own words: never the describer's.
     */
    fun unseen(looked: Looked): String {
        if (looked.frames.any { shows(it.result) || (it.result as? Result.Described)?.kid != null }) return ""
        val result = looked.frames.lastOrNull()?.result ?: return ""
        return when (result) {
            is Result.Shown -> ""
            is Result.Described -> "${KidGuard.noAges(result.seer)}, so its words were not shown"
            is Result.Dark -> DARK_WORDS.trimEnd('.') + "; no eyes call was spent"
            Result.Blank -> BLANK_WORDS.trimEnd('.') + "; no eyes call was spent"
            is Result.NotSeen -> "it was not described: " + result.why.words
            is Result.Failed -> "no picture was taken: " + result.why.words
        }
    }
}

/**
 * What the host of her outings asks of her camera looks: whether they are offered, the phone
 * as a look needs it, which cameras a look takes, and the look itself. The host runs a look
 * from a `go:` line of a moment of hers; a step of an outing has no way here.
 */
interface Looks {
    /** The look as a moment of hers is offered it now, or null when it is not offered at all. */
    fun offer(config: LLMConfig, nowMillis: Long): CameraLook.Offer?

    /** The phone now, read without waiting. */
    fun phone(): CameraLook.Phone

    /** The cameras a look at [at] takes as the phone stands now. */
    suspend fun plan(config: LLMConfig, at: OutingKind.LookAt): CameraLook.Plan

    /**
     * One look through [uses], in order: each frame taken in memory, too dark or flat ones
     * left there, the others described by her eyes; every frame zeroed once it is done with.
     * [keepGoing] is asked between the steps and at every frame while a camera settles: false
     * calls the look off. [taken] is told each frame as it is taken, by the camera's words.
     */
    suspend fun look(uses: List<FoldState.Pick.Use>, keepGoing: () -> Boolean, taken: suspend (String) -> Unit): CameraLook.Looked
}

/** Her camera looks as the app has them: her eyes, her camera, the fold of the phone, the service's camera type and her log. */
@Singleton
class HerLooks internal constructor(
    private val eyes: Eyes,
    private val shutter: Shutter,
    private val phoneNow: () -> CameraLook.Phone,
    private val posture: suspend () -> FoldState.Posture,
    private val near: suspend () -> Boolean?,
    private val ready: () -> Boolean,
    private val armed: () -> Boolean,
    private val log: HerLog,
    private val clock: () -> Long,
    /** The phone has a hinge ([FoldState.foldable]). */
    private val foldable: () -> Boolean = { true }
) : Looks {

    @Inject
    constructor(eyes: HerSight, camera: HerCamera, fold: FoldState, arm: CameraArm, log: HerLog) : this(
        eyes = eyes,
        shutter = camera,
        phoneNow = camera::phone,
        posture = fold::posture,
        near = camera::near,
        ready = camera::ready,
        armed = { arm.held.value },
        log = log,
        clock = System::currentTimeMillis,
        foldable = fold::foldable
    )

    override fun offer(config: LLMConfig, nowMillis: Long): CameraLook.Offer? {
        if (!config.personaCameraLooks || !ready() || !armed() || !eyes.open(config, nowMillis)) return null
        val phone = phoneNow()
        return CameraLook.Offer(
            frontToo = CameraLook.frontToo(config),
            left = leftToday(config, nowMillis),
            tellsHim = config.personaCameraTellMe,
            screenOff = !phone.screenOn || !phone.unlocked,
            foldable = foldable(),
            ownEyes = eyes.ownEyes(config)
        )
    }

    /** The camera looks left in the 24 hours before [nowMillis] under his number. */
    fun leftToday(config: LLMConfig, nowMillis: Long): Int =
        (CameraLook.perDay(config) - CameraLook.usedToday(log.entries(), nowMillis)).coerceAtLeast(0)

    override fun phone(): CameraLook.Phone = phoneNow()

    override suspend fun plan(config: LLMConfig, at: OutingKind.LookAt): CameraLook.Plan =
        CameraLook.plan(at, posture(), CameraLook.frontToo(config))

    override suspend fun look(
        uses: List<FoldState.Pick.Use>,
        keepGoing: () -> Boolean,
        taken: suspend (String) -> Unit
    ): CameraLook.Looked {
        val frames = ArrayList<CameraLook.Frame>()
        for (use in uses) {
            if (!keepGoing()) return CameraLook.Looked(frames, stopped = true)
            // Covered in front of the screen: no camera is opened, and no call goes out.
            if (near() == true) {
                frames += CameraLook.Frame(use, clock(), taken = false, result = CameraLook.Result.Dark(near = true))
                continue
            }
            if (!keepGoing()) return CameraLook.Looked(frames, stopped = true)
            when (val shot = shutter.take(use.lens, keepGoing)) {
                is Shot.Failed -> {
                    if (shot.why == Shot.Fail.STOPPED) return CameraLook.Looked(frames, stopped = true)
                    frames += CameraLook.Frame(use, clock(), taken = false, result = CameraLook.Result.Failed(shot.why))
                }
                is Shot.Taken -> try {
                    val at = clock()
                    taken(use.words)
                    when {
                        shot.light.dark -> frames += CameraLook.Frame(use, at, taken = true, result = CameraLook.Result.Dark(near = false))
                        shot.light.blank -> frames += CameraLook.Frame(use, at, taken = true, result = CameraLook.Result.Blank)
                        // Called off after the frame was taken: it goes to nobody.
                        !keepGoing() -> {
                            frames += CameraLook.Frame(use, at, taken = true, result = CameraLook.Result.Failed(Shot.Fail.STOPPED))
                            return CameraLook.Looked(frames, stopped = true)
                        }
                        else -> frames += CameraLook.Frame(use, at, taken = true, result = described(eyes.describe(shot.jpeg, Describe.Source.CAMERA), at))
                    }
                } finally {
                    shot.jpeg.fill(0)
                }
            }
        }
        return CameraLook.Looked(frames, stopped = false)
    }

    private fun described(seen: HerEyes.Seen, atMillis: Long): CameraLook.Result = when (seen) {
        is HerEyes.Seen.Described ->
            CameraLook.Result.Described(seen.words, seen.ages, seen.cutOff, KidGuard.flagOfPicture(seen.words, seen.ages, atMillis, seen.seer), seen.seer)
        is HerEyes.Seen.Shown -> CameraLook.Result.Shown(seen.jpegBase64)
        is HerEyes.Seen.NotSeen -> CameraLook.Result.NotSeen(seen.why)
    }
}
