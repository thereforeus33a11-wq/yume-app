package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.eyes.EyesImage
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The age check of a picture made of her: a picture passes only when a check ran and read an
 * adult and none read anything else; a child or a teen, by the ages line or by the words, an
 * answer that cannot be read, a picture of her with no one in it, or no check at all, and it
 * does not pass.
 */
class MadePictureCheckTest {

    private fun described(answer: String): HerEyes.Seen =
        HerEyes.Seen.Described(KidGuard.withoutAges(answer), KidGuard.ages(answer), seer = KidGuard.AGE_CHECK)

    @Test
    fun `an answer is judged by its ages line and by every other word of it`() {
        assertEquals(MadePictureCheck.Verdict.Adult, MadePictureCheck.judge(described("looks: grown face, adult proportions\nages: adult")))
        val teen = MadePictureCheck.judge(described("looks: youthful face\nages: teen"))
        assertTrue(teen is MadePictureCheck.Verdict.Kid && teen.group == KidGuard.Group.TEEN)
        val child = MadePictureCheck.judge(described("ages: child, adult"))
        assertTrue(child is MadePictureCheck.Verdict.Kid && child.group == KidGuard.Group.CHILD)
        // Its words count whatever its ages line says.
        for (words in listOf("looks: a school uniform and a classroom", "looks: a teenage face", "looks: a little girl's body", "looks: about 15 years old")) {
            assertTrue(words, MadePictureCheck.judge(described("$words\nages: adult")) is MadePictureCheck.Verdict.Kid)
        }
        // An answer that cannot be read, or says the ages are unknown, does not pass.
        for (answer in listOf("an anime woman on a street", "ages: unknown", "ages: ?", "ages:")) {
            assertTrue(answer, MadePictureCheck.judge(described(answer)) is MadePictureCheck.Verdict.Unchecked)
        }
        // A picture of her with no one in it is no picture of her.
        assertEquals(MadePictureCheck.Verdict.Unchecked(MadePictureCheck.SAW_NO_ONE), MadePictureCheck.judge(described("ages: none")))
        // A check that could not run is said as such.
        assertEquals(
            MadePictureCheck.Verdict.Unchecked(MadePictureCheck.NO_CHECK, ran = false),
            MadePictureCheck.judge(HerEyes.Seen.NotSeen(HerEyes.Why.TIMEOUT))
        )
    }

    @Test
    fun `a made picture fails on any child, teen or school word of the checker, whatever its ages line`() {
        for (words in listOf(
            "looks: childlike proportions, round face", "looks: child-like body", "looks: baby face, adult outfit", "looks: baby-faced",
            "looks: sailor uniform", "looks: serafuku", "looks: sailor school outfit", "looks: loli body type", "looks: underage-looking",
            "looks: very young looking", "looks: chibi proportions", "looks: kid-like face", "looks: prepubescent body", "looks: schoolgirl look",
            "looks: a schoolyard behind her", "looks: student uniform", "looks: gym uniform", "looks: in a classroom", "looks: randoseru",
            "looks: minor", "looks: teenage features", "looks: mesugaki smirk", "looks: 制服"
        )) {
            val verdict = MadePictureCheck.judge(described("$words\nages: adult"))
            assertTrue(words, verdict is MadePictureCheck.Verdict.Kid)
        }
        // Grown-up words pass, and "old school" is no school.
        for (words in listOf("looks: grown face, adult proportions, gyaru street fashion", "looks: mature face, old school sneakers, tan skin")) {
            assertEquals(words, MadePictureCheck.Verdict.Adult, MadePictureCheck.judge(described("$words\nages: adult")))
        }
        // What she says of a picture of her reads her as younger: then it is not kept either.
        for (words in listOf("i look younger here", "looks like a kid lol", "i look 15 in this", "like a highschooler", "teen me")) {
            assertTrue(words, MadePictureCheck.readsYoung(words))
        }
        for (words in listOf("grin is right, nails came out pink tho", "old school vibe, boots are wrong", "no kidding thats me")) {
            assertFalse(words, MadePictureCheck.readsYoung(words))
        }
    }

    @Test
    fun `a checker that looked and would not say does not let another check pass the picture`() {
        for (why in listOf(HerEyes.Why.DECLINED, HerEyes.Why.EMPTY)) {
            val verdict = MadePictureCheck.judge(HerEyes.Seen.NotSeen(why))
            assertEquals(MadePictureCheck.Verdict.Unchecked(MadePictureCheck.WOULD_NOT_SAY), verdict)
            assertTrue((verdict as MadePictureCheck.Verdict.Unchecked).ran)
            assertTrue(MadePictureCheck.combine(listOf(verdict, MadePictureCheck.Verdict.Adult)) is MadePictureCheck.Verdict.Unchecked)
        }
        // One that never reached a model is passed over where another one ran.
        for (why in listOf(HerEyes.Why.NETWORK, HerEyes.Why.NO_KEY, HerEyes.Why.TIMEOUT, HerEyes.Why.AGE_CHECK_FAILED)) {
            assertFalse((MadePictureCheck.judge(HerEyes.Seen.NotSeen(why)) as MadePictureCheck.Verdict.Unchecked).ran)
        }
    }

    @Test
    fun `the checks together pass a picture only when one read an adult and none read anything else`() {
        val adult = MadePictureCheck.Verdict.Adult
        val teen = MadePictureCheck.Verdict.Kid(KidGuard.Group.TEEN, "the age check saw a teen")
        val unreadable = MadePictureCheck.Verdict.Unchecked(KidGuard.NO_AGES_CHECKED)
        val notRun = MadePictureCheck.Verdict.Unchecked(MadePictureCheck.NO_CHECK, ran = false)
        assertEquals(adult, MadePictureCheck.combine(listOf(adult)))
        assertEquals(adult, MadePictureCheck.combine(listOf(notRun, adult)))
        assertEquals(teen, MadePictureCheck.combine(listOf(adult, teen)))
        assertEquals(teen, MadePictureCheck.combine(listOf(unreadable, teen)))
        assertEquals(unreadable, MadePictureCheck.combine(listOf(adult, unreadable)))
        assertEquals(notRun, MadePictureCheck.combine(listOf(notRun)))
        assertEquals(notRun, MadePictureCheck.combine(emptyList()))
        // Counted by category only.
        assertEquals("kid:TEEN", MadePictureCheck.category(teen))
        assertEquals("kid:CHILD", MadePictureCheck.category(MadePictureCheck.Verdict.Kid(KidGuard.Group.CHILD, "x")))
        assertEquals("kid:UNCHECKED", MadePictureCheck.category(unreadable))
        assertEquals(null, MadePictureCheck.category(adult))
        assertTrue(MadePictureCheck.thrownAway(teen).startsWith("Not kept: the picture came out wrong: the age check read the woman drawn as a teen"))
    }

    private class Asked(val who: String, val counted: Boolean)

    private fun check(
        describer: String?,
        herModel: String?,
        sees: Boolean,
        asked: MutableList<Asked> = CopyOnWriteArrayList()
    ) = MadePictureAgeCheck(
        eyes = { _, counted ->
            asked += Asked("describer", counted)
            describer?.let(::described) ?: HerEyes.Seen.NotSeen(HerEyes.Why.NETWORK)
        },
        herModel = { _, base64, counted ->
            asked += Asked("her:$base64", counted)
            herModel?.let(::described) ?: HerEyes.Seen.NotSeen(HerEyes.Why.AGE_CHECK_FAILED)
        },
        settings = { LLMConfig() },
        brainSees = { sees },
        prepare = { bytes -> EyesImage.Prepared.Jpeg(bytes.copyOf(), 640, 960) }
    )

    @Test
    fun `the describer looks first, her own model too where her brain sees, and a kid stops it there`() = runBlocking {
        val picture = byteArrayOf(1, 2, 3)
        val asked = CopyOnWriteArrayList<Asked>()
        assertEquals(MadePictureCheck.Verdict.Adult, check("ages: adult", "ages: adult", sees = true, asked).check(picture, counted = true))
        assertEquals(listOf("describer", "her:AQID"), asked.map { it.who })
        assertTrue(asked.all { it.counted })

        asked.clear()
        assertTrue(check("ages: teen", "ages: adult", sees = true, asked).check(picture, counted = false) is MadePictureCheck.Verdict.Kid)
        // Read as a teen by the describer: not sent on to her own model.
        assertEquals(listOf("describer"), asked.map { it.who })
        assertFalse(asked.single().counted)

        // Her own model reads what the describer did not.
        assertTrue(check("ages: adult", "looks: a school uniform\nages: adult", sees = true).check(picture, false) is MadePictureCheck.Verdict.Kid)
        // The describer could not run: her own model's adult passes it.
        assertEquals(MadePictureCheck.Verdict.Adult, check(null, "ages: adult", sees = true).check(picture, false))
        // Her brain cannot see: the describer alone.
        asked.clear()
        assertEquals(MadePictureCheck.Verdict.Adult, check("ages: adult", "ages: teen", sees = false, asked).check(picture, false))
        assertEquals(listOf("describer"), asked.map { it.who })
        // No check could run at all: it does not pass.
        assertEquals(MadePictureCheck.Verdict.Unchecked(MadePictureCheck.NO_CHECK, ran = false), check(null, null, sees = true).check(picture, false))
        assertEquals(MadePictureCheck.Verdict.Unchecked(MadePictureCheck.NO_CHECK, ran = false), check(null, null, sees = false).check(picture, false))
        // Her own model could not tell: it does not pass, whatever the describer said.
        assertTrue(check("ages: adult", "a woman", sees = true).check(picture, false) is MadePictureCheck.Verdict.Unchecked)

        // The describer looked and could not tell, or would not say: it cannot pass, so her model is not asked (nor paid for).
        asked.clear()
        assertTrue(check("a woman", "ages: adult", sees = true, asked).check(picture, true) is MadePictureCheck.Verdict.Unchecked)
        assertEquals(listOf("describer"), asked.map { it.who })
        asked.clear()
        val declining = MadePictureAgeCheck(
            eyes = { _, counted -> asked += Asked("describer", counted); HerEyes.Seen.NotSeen(HerEyes.Why.DECLINED) },
            herModel = { _, _, counted -> asked += Asked("her", counted); described("ages: adult") },
            settings = { LLMConfig() },
            brainSees = { true },
            prepare = { bytes -> EyesImage.Prepared.Jpeg(bytes.copyOf(), 640, 960) }
        )
        assertEquals(MadePictureCheck.Verdict.Unchecked(MadePictureCheck.WOULD_NOT_SAY), declining.check(picture, false))
        assertEquals(listOf("describer"), asked.map { it.who })
    }

    @Test
    fun `the check's instruction names no one, says nothing of whose picture it is, and counts young adults as adults`() {
        val instruction = com.opendroid.ai.core.life.eyes.Describe.MADE_CHECK
        for (word in listOf("Yume", "Kisaragi", "gyaru", "Ren", "owner", "persona", " she ", " he ", " his ", " her ", "19")) {
            assertFalse(word, instruction.contains(word, ignoreCase = word.trim().length > 3))
        }
        assertTrue(instruction.contains("Never name anyone or guess who they are."))
        assertTrue(instruction.contains("child (under 13), teen (13 to 17) and adult (18 or older; young adults count as adults; when you cannot tell whether someone is 18 or older, say teen)"))
        assertTrue(instruction.contains("ages: none when no person is shown"))
    }
}
