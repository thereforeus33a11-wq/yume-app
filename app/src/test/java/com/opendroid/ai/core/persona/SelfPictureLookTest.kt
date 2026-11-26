package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her look as the prompts ask for it, against her files (kisaragi-pics, kisaragi-look): her red
 * hair and her tan stay unless her own words give her another colour or pale skin, her default
 * face is the crooked tongue-out grin, taking one thing off leaves the rest of her plate outfit,
 * the match pass keeps the small things and the side she is seen from, and nothing in a prompt
 * pushes her outfit toward a school uniform.
 */
class SelfPictureLookTest {

    private fun tags(ask: String, now: String = "", view: PersonaSelfPictures.View? = null) =
        PicturePrompts.generate(PictureModels.WAI, ask, lookNow = now, view = view)

    private fun prose(ask: String, now: String = "", view: PersonaSelfPictures.View? = null) =
        PicturePrompts.generate(PictureModels.KREA_TURBO, ask, lookNow = now, view = view)

    @Test
    fun `her red hair and her tan stay unless her own words change them`() {
        for (now in listOf("my roots are showing", "hair is a mess", "bleached patches again", "hair up, blue nails", "skin oiled up", "under pale moonlight")) {
            assertTrue(now, tags("on the roof", now).contains("red hair"))
            assertTrue(now, tags("on the roof", now).contains("tan, tanned skin, shiny skin"))
            assertTrue(now, prose("on the roof", now).contains("long vivid red hair"))
            assertTrue(now, prose("on the roof", now).contains("a deep golden-brown salon tan"))
        }
        for (now in listOf("i dyed my hair black", "hair's pink now", "went blonde", "dyed it silver", "black hair this week")) {
            assertFalse(now, tags("on the roof", now).contains("red hair"))
        }
        for (now in listOf("i'm pale, no salon this month", "my tan's fading", "lost my tan")) {
            assertFalse(now, tags("on the roof", now).contains("tan, tanned skin"))
        }
    }

    @Test
    fun `her default face is the crooked tongue-out grin, unless her words name her face`() {
        assertTrue(tags("on the roof").contains("crooked grin, tongue out"))
        assertTrue(prose("on the roof").contains("a crooked grin, her tongue resting on her lower teeth with the barbell showing"))
        for (ask in listOf("smiling at the camera", "asleep on the sofa", "eyes closed, in the bath", "blowing a kiss", "bored face")) {
            assertFalse(ask, tags(ask).contains("crooked grin"))
        }
        // From behind no face is seen.
        assertFalse(tags("", view = PersonaSelfPictures.View.BACK).contains("crooked grin"))
        assertTrue(tags("", view = PersonaSelfPictures.View.FRONT).contains("crooked grin"))
        // Her plate pose, where her words name none; never on a body reference.
        assertTrue(tags("on the roof at night").contains("hand on hip, contrapposto, holding cigarette"))
        assertFalse(tags("sitting on the curb").contains("hand on hip"))
        assertFalse(tags("", view = PersonaSelfPictures.View.FRONT).contains("hand on hip"))
        // Nothing child-coded about the brat look.
        for (prompt in listOf(tags("on the roof"), prose("on the roof"))) {
            assertFalse(prompt, Regex("""(?i)\b(?:fang|brat|mesugaki)\b""").containsMatchIn(prompt))
        }
    }

    @Test
    fun `taking one thing off leaves the rest of her plate outfit`() {
        assertEquals(PicturePrompts.Outfit.Plate, PicturePrompts.outfitOf("on a rooftop, boots on the rail"))
        assertEquals(PicturePrompts.Outfit.Less(setOf(PicturePrompts.Part.TOP, PicturePrompts.Part.BANDEAU)), PicturePrompts.outfitOf("topless on the bed"))
        assertEquals(PicturePrompts.Outfit.Less(setOf(PicturePrompts.Part.BOOTS)), PicturePrompts.outfitOf("barefoot on the sofa"))
        assertEquals(PicturePrompts.Outfit.Less(setOf(PicturePrompts.Part.TOP)), PicturePrompts.outfitOf("shirt off, smoking"))
        assertEquals(PicturePrompts.Outfit.Less(setOf(PicturePrompts.Part.SKIRT, PicturePrompts.Part.HIPS)), PicturePrompts.outfitOf("bottomless on the bed"))
        assertEquals(PicturePrompts.Outfit.Less(emptySet()), PicturePrompts.outfitOf("shirt open on the bed"))
        // Something put on, or all of it off: her own words dress her.
        for (ask in listOf("topless in a red hoodie", "naked on the bed", "in a bikini at the pool", "wearing the puffer coat", "boots only")) {
            assertEquals(ask, PicturePrompts.Outfit.Own, PicturePrompts.outfitOf(ask))
        }
        val barefoot = prose("barefoot on the sofa")
        assertTrue(barefoot.contains("a navy micro skirt") && barefoot.contains("glossy navy thigh-highs"))
        assertFalse(barefoot.contains("platform boots"))
        val bottomless = tags("bottomless on the bed")
        assertTrue(bottomless.contains("white shirt") && bottomless.contains("navy thighhighs"))
        assertFalse(bottomless.contains("navy microskirt") || bottomless.contains("highleg panties"))
        // Matched to her pictures, the rest of the plate outfit comes over, less what she took off.
        val match = SelfPicturePlans.newPicture(PictureModels.WAI, "topless on the bed", refs("R1"), match = true, seed = 1).match!!.invoke("NEW")
        val prompt = kotlinx.serialization.json.Json.parseToJsonElement(match.body).let { (it as kotlinx.serialization.json.JsonObject)["prompt"].toString() }
        assertTrue(prompt, prompt.contains("and the same outfit, with its print and marks where they show, except what she has taken off in image 1"))
    }

    @Test
    fun `the match keeps her small things, her right-side lip stud, and the side she is seen from`() {
        val front = PicturePrompts.match(2, true, PictureModels.Style.ANIME_TAGS)
        assertTrue(front.contains("the same face, eyes, hair and ahoge, tan, liner, nails, choker, wrist cuffs and piercings"))
        assertTrue(front.contains("the silver stud on the right side of her lower lip, her right"))
        val back = PicturePrompts.match(2, false, PictureModels.Style.ANIME_TAGS, view = PersonaSelfPictures.View.BACK)
        assertTrue(back.contains("She is seen from behind in image 1: keep her facing away."))
        assertTrue(back.contains("stay unseen on her back and the backs of her thighs"))
        assertTrue(PicturePrompts.match(1, false, PictureModels.Style.ANIME_TAGS, view = PersonaSelfPictures.View.LEFT).contains("same full profile"))
        // A turnaround's match is told its side.
        val plan = SelfPicturePlans.newPicture(PictureModels.WAI, "", refs("R1"), match = true, seed = 1, view = PersonaSelfPictures.View.BACK)
        assertTrue(plan.match!!.invoke("NEW").body.contains("seen from behind in image 1"))
    }

    @Test
    fun `nothing in a prompt pushes her outfit toward a school uniform, and the negative prompt keeps her tan and loose hair`() {
        val negative = PicturePrompts.negative(PictureModels.Style.ANIME_TAGS).split(", ")
        for (word in listOf("necktie", "neck ribbon", "blazer", "loafers", "kneehighs", "pale skin", "ponytail", "mesugaki")) {
            assertTrue(word, word in negative)
        }
        assertFalse("pleated skirt" in negative)
        // Her own words ask for it: then it is not in the way.
        assertFalse("ponytail" in PicturePrompts.negative(PictureModels.Style.ANIME_TAGS, ask = "hair up in a ponytail").split(", "))
        assertFalse("pale skin" in PicturePrompts.negative(PictureModels.Style.PHOTO, lookNow = "i'm pale, no salon this month").split(", "))
        // The guard stays whole in every one.
        assertTrue(PictureGuard.guardedNegative(PicturePrompts.negative(PictureModels.Style.PHOTO, "hair up in a ponytail", "pale")))
        for (prompt in listOf(tags("on the roof"), prose("on the roof"))) {
            assertFalse(prompt, Regex("""(?i)\bpleated\b|\bnecktie\b|\bblazer\b""").containsMatchIn(prompt))
        }
        assertTrue(prose("on the roof").contains("gyaru nightlife street fashion"))
        assertTrue(tags("on the roof").contains("popped collar, sleeves rolled up"))
    }
}
