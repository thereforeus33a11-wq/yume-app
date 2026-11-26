package com.opendroid.ai.core.persona

import com.opendroid.ai.actions.PersonaPictureActions
import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.eyes.HerEyes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The content rule's last step: every picture made of her is age-checked before it is shown
 * or kept, and one read as a child or a teen, or one the check could not read, is thrown away,
 * never shown, never kept, its bytes zeroed, and counted by its category with nothing of its
 * content logged.
 */
class SelfPictureMakerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val log by lazy { HerLog({ File(folder.root, "her_log.json") }, { now }) }

    /** A PNG as Venice would send one, by its first bytes. */
    private fun png(mark: Int): ByteArray = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, mark.toByte())

    private val sent = CopyOnWriteArrayList<VeniceImages.Call>()
    private val kept = CopyOnWriteArrayList<Pair<ByteArray, String>>()
    private val checked = CopyOnWriteArrayList<ByteArray>()

    /** The age check as the describer would answer [answer], read as the app reads it. */
    private fun checker(answer: String?): MadePictureCheck.AgeCheck = MadePictureCheck.AgeCheck { image, _ ->
        checked += image
        val seen = answer?.let { HerEyes.Seen.Described(KidGuard.withoutAges(it), KidGuard.ages(it), seer = KidGuard.AGE_CHECK) }
            ?: HerEyes.Seen.NotSeen(HerEyes.Why.NETWORK)
        MadePictureCheck.combine(listOf(MadePictureCheck.judge(seen, now)))
    }

    private fun maker(answer: String?, replies: List<VeniceImages.Made>): SelfPictureMaker {
        val queue = ArrayDeque(replies)
        return SelfPictureMaker(
            send = { call -> sent += call; queue.removeFirst() },
            check = checker(answer),
            counts = PersonaPictureActions.logCounts(log)
        )
    }

    private val keep: suspend (ByteArray, String) -> PersonaPictures.Added = { bytes, caption ->
        kept += bytes.copyOf() to caption
        PersonaPictures.Added.Stored(PersonaPicture(id = "m1", file = "m1.jpg", kind = PersonaPicture.Kind.SELF, caption = caption, made = true))
    }

    private val caption = "SENTINEL_CAPTION on the rooftop"

    private fun plan(match: Boolean = false) = SelfPicturePlans.newPicture(
        PictureModels.WAI, "on the rooftop", if (match) refs("REF") else emptyList(), match = match, seed = 3
    )

    private fun day(): HerLog.Entry? = log.entries().singleOrNull { it.kind == HerLog.Kind.PICTURES_DAY }

    @Test
    fun `a picture read as a teen is thrown away unseen, never kept, zeroed and counted, and nothing of it is logged`() = runBlocking {
        val picture = png(7)
        val made = maker("looks: youthful face\nages: teen", listOf(VeniceImages.Made.Picture(picture))).make(plan(), caption, counted = false, keep = keep)
        assertTrue(made is SelfPictureMaker.Outcome.NotKept)
        assertTrue((made as SelfPictureMaker.Outcome.NotKept).why.startsWith("Not kept: the picture came out wrong: the age check read the woman drawn as a teen"))
        assertTrue(kept.isEmpty())
        // Its bytes are gone from memory too.
        assertTrue(picture.all { it == 0.toByte() })
        assertEquals(mapOf("kid:TEEN" to 1), day()!!.refusals)
        assertNull(day()!!.counts[HerLog.PICTURES_KEPT])
        // No caption, no prompt, no words of the check in the log.
        val written = File(folder.root, "her_log.json").readText()
        for (text in listOf("SENTINEL", "rooftop", "youthful", "teen face")) assertFalse(text, written.contains(text))
        assertEquals("Pictures of her in 24 h: 0 kept, 1 thrown away unseen (age check: teen 1).", HerLog.picturesLine(log.entries(), now))
        // Not told as a kid skip of her outings: it has its own line.
        assertNull(HerLog.kidsLine(log.entries(), now))
    }

    @Test
    fun `an answer that cannot be read, a child, a school uniform in its words, or no check at all, and it is never kept`() = runBlocking {
        for ((answer, category) in listOf(
            "a woman on a street" to "kid:UNCHECKED",
            "ages: child" to "kid:CHILD",
            "looks: a school uniform\nages: adult" to "kid:TEEN",
            "ages: none" to "kid:UNCHECKED",
            null to "kid:UNCHECKED"
        )) {
            kept.clear()
            val made = maker(answer, listOf(VeniceImages.Made.Picture(png(1)))).make(plan(), caption, counted = false, keep = keep)
            assertTrue("$answer", made is SelfPictureMaker.Outcome.NotKept)
            assertTrue("$answer", kept.isEmpty())
            assertTrue(day()!!.refusals.containsKey(category))
        }
        assertEquals(mapOf("kid:UNCHECKED" to 3, "kid:CHILD" to 1, "kid:TEEN" to 1), day()!!.refusals)
        // A check that throws does not pass the picture either.
        val throwing = SelfPictureMaker(
            send = { VeniceImages.Made.Picture(png(2)) },
            check = { _, _ -> throw IllegalStateException("x") },
            counts = PersonaPictureActions.logCounts(log)
        )
        assertTrue(throwing.make(plan(), caption, false, keep) is SelfPictureMaker.Outcome.NotKept)
        assertTrue(kept.isEmpty())
    }

    @Test
    fun `a picture read as an adult is kept with her caption and counted as kept`() = runBlocking {
        val picture = png(5)
        val made = maker("looks: grown face, adult proportions\nages: adult", listOf(VeniceImages.Made.Picture(picture))).make(plan(), caption, counted = true, keep = keep)
        assertTrue(made is SelfPictureMaker.Outcome.Kept)
        assertEquals(caption, kept.single().second)
        assertEquals(5.toByte(), kept.single().first.last())
        // The age check saw the very picture that was kept.
        assertEquals(1, checked.size)
        // Zeroed once it was kept: the store has its own copy.
        assertTrue(picture.all { it == 0.toByte() })
        assertEquals(1, day()!!.counts[HerLog.PICTURES_KEPT])
        assertEquals("Pictures of her in 24 h: 1 kept.", HerLog.picturesLine(log.entries(), now))
    }

    @Test
    fun `the matched picture is the one checked and kept, and the new one stands where the match fails`() = runBlocking {
        val first = png(1)
        val matched = png(2)
        val made = maker("ages: adult", listOf(VeniceImages.Made.Picture(first), VeniceImages.Made.Picture(matched))).make(plan(match = true), caption, false, keep)
        assertTrue(made is SelfPictureMaker.Outcome.Kept)
        assertEquals(listOf(VeniceImages.Endpoint.GENERATE, VeniceImages.Endpoint.MULTI_EDIT), sent.map { it.endpoint })
        assertEquals(2.toByte(), kept.single().first.last())
        assertTrue(first.all { it == 0.toByte() })

        sent.clear(); kept.clear()
        val fallback = maker("ages: adult", listOf(VeniceImages.Made.Picture(png(3)), VeniceImages.Made.Failed("The image service is busy."))).make(plan(match = true), caption, false, keep)
        assertTrue(fallback is SelfPictureMaker.Outcome.Kept)
        assertEquals(3.toByte(), kept.single().first.last())
        assertEquals("It was not matched to her own pictures: the image service is busy.", (fallback as SelfPictureMaker.Outcome.Kept).note)

        // Venice flags the match: nothing is kept, the first picture is zeroed too.
        kept.clear()
        val again = png(4)
        val flagged = maker("ages: adult", listOf(VeniceImages.Made.Picture(again), VeniceImages.Made.Blocked)).make(plan(match = true), caption, false, keep)
        assertEquals(SelfPictureMaker.BLOCKED_WHY, (flagged as SelfPictureMaker.Outcome.NotKept).why)
        assertTrue(kept.isEmpty())
        assertTrue(again.all { it == 0.toByte() })
        assertEquals(1, day()!!.refusals[SelfPictureMaker.BLOCKED])
    }

    @Test
    fun `a drawn picture that is not passed is never sent on to the match with his pictures`() = runBlocking {
        val first = png(1)
        val made = maker("looks: childlike proportions\nages: adult", listOf(VeniceImages.Made.Picture(first), VeniceImages.Made.Picture(png(2))))
            .make(plan(match = true), caption, false, keep)
        assertTrue(made is SelfPictureMaker.Outcome.NotKept)
        // Only the drawing went out: the match, with his pictures of her, never did.
        assertEquals(listOf(VeniceImages.Endpoint.GENERATE), sent.map { it.endpoint })
        assertEquals(1, checked.size)
        assertTrue(first.all { it == 0.toByte() })
        assertTrue(kept.isEmpty())
        assertEquals(mapOf("kid:CHILD" to 1), day()!!.refusals)

        // Passed, it is matched, and the matched picture is checked again before it is kept.
        sent.clear(); checked.clear()
        val passed = maker("ages: adult", listOf(VeniceImages.Made.Picture(png(3)), VeniceImages.Made.Picture(png(4)))).make(plan(match = true), caption, false, keep)
        assertTrue(passed is SelfPictureMaker.Outcome.Kept)
        assertEquals(listOf(VeniceImages.Endpoint.GENERATE, VeniceImages.Endpoint.MULTI_EDIT), sent.map { it.endpoint })
        assertEquals(2, checked.size)
    }

    @Test
    fun `where she can see it, she looks at the kept picture first, and one she reads as younger is not kept`() = runBlocking {
        val looked = CopyOnWriteArrayList<String>()
        val dropped = CopyOnWriteArrayList<String>()
        val seen = maker("ages: adult", listOf(VeniceImages.Made.Picture(png(5)))).make(
            plan(), caption, counted = false, keep = keep,
            look = { picture -> looked += picture.id; "grin is right. nails came out pink tho" },
            drop = { picture -> dropped += picture.id }
        )
        assertTrue(seen is SelfPictureMaker.Outcome.Kept)
        seen as SelfPictureMaker.Outcome.Kept
        assertTrue(seen.seenByHer)
        assertEquals("grin is right. nails came out pink tho", seen.picture.caption)
        assertEquals(PersonaPicture.CaptionBy.HER, seen.picture.captionBy)
        assertEquals(listOf("m1"), looked.toList())
        assertTrue(dropped.isEmpty())
        assertEquals(1, day()!!.counts[HerLog.PICTURES_KEPT])
        // Her words about it are what she is told she made, on one line, with the note for him after.
        val line = PersonaSelfPictures.keptLine("m1", "grin is right.\nnails came out pink tho", "")
        assertEquals("Made a new picture of her (picture m1): grin is right. nails came out pink tho", line)
        assertEquals(listOf("grin is right. nails came out pink tho"), PersonaSelfPictures.madePictureCaptions(line))

        // She reads herself in it as younger: it came out wrong, is taken out again and counted, never kept.
        val young = maker("ages: adult", listOf(VeniceImages.Made.Picture(png(6)))).make(
            plan(), caption, counted = false, keep = keep,
            look = { "lol i look like a kid in this one" },
            drop = { picture -> dropped += picture.id }
        )
        assertEquals(SelfPictureMaker.SEEN_YOUNG_WHY, (young as SelfPictureMaker.Outcome.NotKept).why)
        assertEquals(listOf("m1"), dropped.toList())
        assertEquals(1, day()!!.counts[HerLog.PICTURES_KEPT])
        assertEquals(1, day()!!.refusals["kid:UNCHECKED"])

        // A look that fails costs the look, never the picture.
        val failed = maker("ages: adult", listOf(VeniceImages.Made.Picture(png(7)))).make(plan(), caption, false, keep, look = { throw IllegalStateException("x") })
        assertEquals(caption, (failed as SelfPictureMaker.Outcome.Kept).picture.caption)
        assertFalse(failed.seenByHer)
    }

    @Test
    fun `the note that a picture was not matched is for him, in the phone's row`() {
        val row = PersonaSelfPictures.keptLine("m9", "me on the roof", SelfPictureMaker.notMatched("The image service is busy."))
        assertTrue(row.contains("It was not matched to her own pictures: the image service is busy."))
        assertTrue(PersonaSelfPictures.shownWithoutIds(row).startsWith("Made a new picture of her: me on the roof"))
    }

    @Test
    fun `a request that fails keeps nothing and counts nothing, and is said as it failed`() = runBlocking {
        val made = maker("ages: adult", listOf(VeniceImages.Made.Failed("The Venice balance is too low to make a picture."))).make(plan(), caption, false, keep)
        assertEquals("The Venice balance is too low to make a picture.", (made as SelfPictureMaker.Outcome.NotKept).why)
        assertTrue(kept.isEmpty())
        assertTrue(checked.isEmpty())
        assertNull(day())
        // Flagged by Venice on the first request: thrown away and counted, never checked or kept.
        val flagged = maker("ages: adult", listOf(VeniceImages.Made.Blocked)).make(plan(), caption, false, keep)
        assertTrue(flagged is SelfPictureMaker.Outcome.NotKept)
        assertTrue(checked.isEmpty())
        assertEquals(mapOf(SelfPictureMaker.BLOCKED to 1), day()!!.refusals)
        // A store that cannot keep it says so.
        val full = maker("ages: adult", listOf(VeniceImages.Made.Picture(png(9)))).make(plan(), caption, false, keep = { _, _ -> PersonaPictures.Added.Unreadable })
        assertEquals("A picture came back but could not be kept on the phone.", (full as SelfPictureMaker.Outcome.NotKept).why)
    }
}
