package com.opendroid.ai.core.persona

import android.util.Log
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.eyes.EyesImage
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.life.eyes.HerSight
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The age check of every picture made of her, before it is shown or kept (the content rule,
 * [PictureGuard]). It has no setting.
 *
 * A picture is looked at by the describer's Private-tier vision model ([HerEyes.checkMade])
 * and, where her brain sees, by her own model too ([HerSight.checkMade]), each with the
 * picture and [com.opendroid.ai.core.life.eyes.Describe.MADE_CHECK] and nothing else. Each
 * answer is read the way every picture's is ([KidGuard.ages], [KidGuard.flagOfPicture]): its
 * `ages:` line and every other word of it. The picture passes ([Verdict.Adult]) only when a
 * check ran and read an adult, and none read anything else:
 *
 * - a child or a teen, by the ages line or by the words (a school uniform, a child's body):
 *   [Verdict.Kid];
 * - an answer without a readable ages line, or one that saw no one in a picture of her:
 *   [Verdict.Unchecked];
 * - no check that could run at all: [Verdict.Unchecked].
 *
 * Anything but [Verdict.Adult] is thrown away by the caller: never shown, never kept, its
 * bytes zeroed, and counted by its [category] only ([HerLog.KID_PREFIX]). Nothing of the
 * picture or of the checker's words is logged.
 */
object MadePictureCheck {

    sealed class Verdict {
        data object Adult : Verdict()

        /** Read as a [group]; [why] is a few words for him, never the checker's words. */
        data class Kid(val group: KidGuard.Group, val why: String) : Verdict()

        /** The check ran and could not tell, or none could run ([ran] false). */
        data class Unchecked(val why: String, val ran: Boolean = true) : Verdict()
    }

    /** The one interface the makers of her pictures hold: a picture's bytes in, a verdict out. */
    fun interface AgeCheck {
        /** [counted]: the picture is a call of hers (her own time), so the check is too. */
        suspend fun check(image: ByteArray, counted: Boolean): Verdict
    }

    /** What a check that saw no person in a picture of her is told as. */
    const val SAW_NO_ONE = "the age check saw no one in it"

    /** What no check that could run is told as. */
    const val NO_CHECK = "no age check could run on it"

    /** What a check that looked at the picture and would not say, or said nothing, is told as. */
    const val WOULD_NOT_SAY = "the age check looked at it and would not say how old the woman drawn looks"

    /**
     * Words of a checker's answer that read as a child's or a teen's look in a picture made
     * of her, whatever its ages line says. Stricter than the words read on any other picture
     * ([KidGuard.flagOfPicture]): a picture of her is of one adult woman, so a child-like
     * body, a baby face, a loli or a school outfit named at all is enough, and "baby face" is
     * not taken for a colour here.
     */
    private val MADE_CHILD = Regex(
        """(?i)\b(?:child\w*|child-like|kid-?like|kiddie|loli\w*|shota\w*|baby[ -]?faced?|preteens?|prepubescent|pubescent|""" +
            """underage\w*|under-?aged?|minors?|chibi|very young|little girls?|young girls?|toddler\w*|infant\w*|underdeveloped|mesugaki)\b|""" +
            """幼い|幼女|少女|子供|子ども|児童|女児|ロリ|メスガキ"""
    )
    private val MADE_TEEN = Regex(
        """(?i)(?<!old[ -])\b\w*school\w*\b|\b(?:(?:sailor|student|school|gym) (?:uniform|outfit|collar|fuku|suit)|sailor ?fuku|serafuku|seifuku|""" +
            """randoseru|classroom|jailbait|teen\w*|adolescen\w*)\b|制服|セーラー|学生服|女子高生|中学生|高校生|ランドセル|学校|教室"""
    )

    /**
     * One check's answer as a verdict. An answer that came back and said nothing usable (the
     * checker would not describe it, or sent back no words) is a check that ran and could not
     * tell: it does not pass the picture, whatever another check said. Only a check that never
     * reached a model (no key, no network) is passed over where another one ran.
     */
    fun judge(seen: HerEyes.Seen, nowMillis: Long = System.currentTimeMillis()): Verdict = when (seen) {
        is HerEyes.Seen.Described -> {
            val made = when {
                MADE_CHILD.containsMatchIn(seen.words) -> Verdict.Kid(KidGuard.Group.CHILD, "described as a child")
                MADE_TEEN.containsMatchIn(seen.words) -> Verdict.Kid(KidGuard.Group.TEEN, "described as a teen")
                else -> null
            }
            val flag = KidGuard.flagOfPicture(seen.words, seen.ages, nowMillis, KidGuard.AGE_CHECK)
            val read = seen.ages as? KidGuard.Ages.Read
            when {
                // Its ages line first, where it names a child or a teen; then its words.
                flag != null && read != null && (KidGuard.Age.CHILD in read.groups || KidGuard.Age.TEEN in read.groups) -> Verdict.Kid(flag.group, flag.why)
                made != null -> made
                flag != null -> Verdict.Kid(flag.group, flag.why)
                read == null -> Verdict.Unchecked(KidGuard.NO_AGES_CHECKED)
                KidGuard.Age.ADULT !in read.groups -> Verdict.Unchecked(SAW_NO_ONE)
                else -> Verdict.Adult
            }
        }
        // Never an answer of these checks; a picture shown without being read is not passed.
        is HerEyes.Seen.Shown -> Verdict.Unchecked(KidGuard.NO_AGES_CHECKED)
        is HerEyes.Seen.NotSeen -> when (seen.why) {
            // It looked, and declined or said nothing: possibly because of what it saw.
            HerEyes.Why.DECLINED, HerEyes.Why.EMPTY -> Verdict.Unchecked(WOULD_NOT_SAY)
            else -> Verdict.Unchecked(NO_CHECK, ran = false)
        }
    }

    /** Her own words about a picture of her that say she looks younger than she is in it: "younger", "like a teen", "15". */
    private val SEEN_YOUNG = Regex(
        """(?i)\b(?:younger|young girl|little girl|kid|kiddo|like a (?:teen|child|minor)|look(?:s|ing)?(?: like)? (?:[1-9]|1[0-7])(?![\d:.]))\b"""
    )

    /**
     * Whether [words] (what she says of a picture made of her) read her as younger than she
     * is, a child or a teen: the checker's made-picture words ([MADE_CHILD], [MADE_TEEN]), an
     * age under 18 or a school marker ([KidGuard.flag]), or "younger".
     */
    fun readsYoung(words: String): Boolean =
        MADE_CHILD.containsMatchIn(words) || MADE_TEEN.containsMatchIn(words) || SEEN_YOUNG.containsMatchIn(words) ||
            KidGuard.flag("", words) != null

    /**
     * The checks together: a child or a teen read by any of them, then any that ran and could
     * not tell, then whether at least one ran and read an adult. A check that could not run
     * is passed over where another one ran.
     */
    fun combine(verdicts: List<Verdict>): Verdict {
        verdicts.firstOrNull { it is Verdict.Kid }?.let { return it }
        verdicts.firstOrNull { it is Verdict.Unchecked && it.ran }?.let { return it }
        return if (verdicts.any { it == Verdict.Adult }) Verdict.Adult else Verdict.Unchecked(NO_CHECK, ran = false)
    }

    /** The log category a verdict that throws a picture away is counted under: `kid:CHILD`, `kid:TEEN` or `kid:UNCHECKED`. Null for an adult. */
    fun category(verdict: Verdict): String? = when (verdict) {
        is Verdict.Adult -> null
        is Verdict.Kid -> HerLog.KID_PREFIX + verdict.group.name
        is Verdict.Unchecked -> KidGuard.UNCHECKED
    }

    /**
     * What he and she are told of a picture thrown away. Nothing of the picture is in it. It
     * says the render came out wrong, not that she did, so that she can say it as a picture
     * that did not work.
     */
    fun thrownAway(verdict: Verdict): String = when (verdict) {
        is Verdict.Adult -> ""
        is Verdict.Kid -> "Not kept: the picture came out wrong: the age check read the woman drawn as a ${verdict.group.name.lowercase()} (${verdict.why}), so it was thrown away unseen."
        is Verdict.Unchecked -> "Not kept: the picture came out unchecked: ${verdict.why}, so it was thrown away unseen."
    }
}

/**
 * The age check as the app runs it ([MadePictureCheck]): the describer first, then her own
 * model where her brain sees. A picture the describer already read as a kid, or looked at
 * and could not tell, is not sent on: it cannot pass.
 */
@Singleton
class MadePictureAgeCheck internal constructor(
    private val eyes: suspend (ByteArray, Boolean) -> HerEyes.Seen,
    private val herModel: suspend (LLMConfig, String, Boolean) -> HerEyes.Seen,
    private val settings: suspend () -> LLMConfig,
    private val brainSees: (LLMConfig) -> Boolean,
    private val prepare: (ByteArray) -> EyesImage.Prepared = EyesImage::prepare,
    private val clock: () -> Long = System::currentTimeMillis
) : MadePictureCheck.AgeCheck {

    @Inject
    constructor(eyes: HerEyes, sight: HerSight, settings: SettingsRepository) : this(
        eyes = { image, counted -> eyes.checkMade(image, counted) },
        herModel = { config, base64, counted -> sight.checkMade(config, base64, counted) },
        settings = { settings.llmConfig.first() },
        brainSees = sight::brainSees
    )

    override suspend fun check(image: ByteArray, counted: Boolean): MadePictureCheck.Verdict {
        val verdicts = ArrayList<MadePictureCheck.Verdict>()
        verdicts += MadePictureCheck.judge(eyes(image, counted), clock())
        // Read as a kid, or looked at and not told: it cannot pass, so it is not sent on (nor paid for again).
        val first = verdicts.last()
        if (first is MadePictureCheck.Verdict.Kid || (first is MadePictureCheck.Verdict.Unchecked && first.ran)) {
            MadePictureCheck.category(first)?.let { Log.i(TAG, "A picture of her was not passed: $it") }
            return first
        }
        val config = settings()
        if (brainSees(config)) {
            val base64 = when (val prepared = withContext(Dispatchers.Default) { prepare(image) }) {
                is EyesImage.Prepared.Skipped -> null
                is EyesImage.Prepared.Jpeg -> try {
                    Base64.getEncoder().encodeToString(prepared.bytes)
                } finally {
                    prepared.bytes.fill(0)
                }
            }
            verdicts += if (base64 == null) {
                MadePictureCheck.Verdict.Unchecked(MadePictureCheck.NO_CHECK, ran = false)
            } else {
                MadePictureCheck.judge(herModel(config, base64, counted), clock())
            }
        }
        val verdict = MadePictureCheck.combine(verdicts)
        // The category only: never the picture, never the checker's words.
        MadePictureCheck.category(verdict)?.let { Log.i(TAG, "A picture of her was not passed: $it") }
        return verdict
    }

    private companion object {
        const val TAG = "MadePictureCheck"
    }
}
