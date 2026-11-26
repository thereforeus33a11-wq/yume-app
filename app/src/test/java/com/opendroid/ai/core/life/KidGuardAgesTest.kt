package com.opendroid.ai.core.life

import com.opendroid.ai.core.life.KidGuard.Age
import com.opendroid.ai.core.life.KidGuard.Ages
import com.opendroid.ai.core.life.KidGuard.Group
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Kid protection (§1.4) as her eyes join it: the describer's `ages:` line (P2-4), read by
 * code, and the describer's own words, which lean toward flagging.
 */
class KidGuardAgesTest {

    private val now = 1_800_000_000_000L

    @Test
    fun `the ages line names the groups shown, teen with adult flags, adult and none pass`() {
        assertEquals(Ages.Read(setOf(Age.TEEN, Age.ADULT)), KidGuard.ages("Two people on a bench.\nages: teen, adult"))
        assertEquals(Ages.Read(setOf(Age.ADULT)), KidGuard.ages("A woman in a café.\nages: adult"))
        assertEquals(Ages.Read(emptySet()), KidGuard.ages("A bowl of ramen.\nages: none"))
        assertEquals(Ages.Read(setOf(Age.CHILD, Age.ADULT)), KidGuard.ages("A park.\nAges: child, adult."))
        assertEquals(Ages.Read(setOf(Age.CHILD)), KidGuard.ages("ages: children"))
        // As models write it: bold, upper case, a full-width colon.
        assertEquals(Ages.Read(setOf(Age.TEEN)), KidGuard.ages("A street.\n**Ages:** Teen"))
        assertEquals(Ages.Read(setOf(Age.ADULT)), KidGuard.ages("A street.\nAGES： ADULT"))
        // The last ages line counts.
        assertEquals(Ages.Read(setOf(Age.CHILD)), KidGuard.ages("ages: adult\nA second look.\nages: child"))

        assertEquals(Group.TEEN, KidGuard.flagOfPicture("Two people on a bench.", KidGuard.ages("ages: teen, adult"), now)?.group)
        assertEquals("the describer saw a teen", KidGuard.flagOfPicture("", KidGuard.ages("ages: teen, adult"), now)?.why)
        assertEquals(Group.CHILD, KidGuard.flagOfPicture("", KidGuard.ages("ages: child, teen"), now)?.group)
        assertNull(KidGuard.flagOfPicture("A woman in a café.", KidGuard.ages("ages: adult"), now))
        assertNull(KidGuard.flagOfPicture("A bowl of ramen.", KidGuard.ages("ages: none"), now))
    }

    @Test
    fun `a missing, unreadable or unknown ages line is unchecked`() {
        for (text in listOf(
            "A woman in a café.",
            "A woman in a café.\nages:",
            "A woman in a café.\nages: unknown",
            "A woman in a café.\nages: adult?",
            "A woman in a café.\nages: unclear",
            "A woman in a café.\nages: several",
            ""
        )) {
            assertEquals(text, Ages.Unchecked, KidGuard.ages(text))
        }
        // Unchecked words that themselves say nothing of a kid flag nothing: they are simply not shown.
        assertNull(KidGuard.flagOfPicture("A woman in a café.", Ages.Unchecked, now))
    }

    @Test
    fun `the describer's own words flag a kid whatever its ages line says, and colours and things are not people`() {
        val adult = KidGuard.ages("ages: adult")
        assertEquals(Group.TEEN, KidGuard.flagOfPicture("A teenage girl in a school uniform at a station.", adult, now)?.group)
        assertEquals(Group.CHILD, KidGuard.flagOfPicture("A little girl holds a balloon.", adult, now)?.group)
        assertEquals(Group.CHILD, KidGuard.flagOfPicture("Two boys play football.", adult, now)?.group)
        assertEquals(Group.TEEN, KidGuard.flagOfPicture("A poster reads 'high school festival'.", adult, now)?.group)
        assertEquals(Group.TEEN, KidGuard.flagOfPicture("女子高生が歩いている。", adult, now)?.group)
        assertEquals(Group.CHILD, KidGuard.flagOfPicture("A child on a swing.", Ages.Unchecked, now)?.group)
        // Not people.
        assertNull(KidGuard.flagOfPicture("A woman in a baby blue dress with a babydoll top.", adult, now))
        assertNull(KidGuard.flagOfPicture("A woman with her boyfriend at a cowboy bar.", adult, now))
        assertNull(KidGuard.flagOfPicture("A woman in a university library.", adult, now))
    }

    @Test
    fun `her words are the describer's without the ages line`() {
        assertEquals("A bowl of ramen.", KidGuard.withoutAges("A bowl of ramen.\nages: none"))
        assertEquals("A street.\n\nNeon signs.", KidGuard.withoutAges("A street.\n\n**Ages:** adult\n\nNeon signs."))
        assertEquals("No line here.", KidGuard.withoutAges("No line here."))
    }

    @Test
    fun `an unchecked picture and a kid seen by the describer are counted by category only`() {
        assertEquals("kid:UNCHECKED", KidGuard.UNCHECKED)
        assertEquals("kid:TEEN", KidGuard.category(KidGuard.Flag(Group.TEEN, "the describer saw a teen")))
    }
}
