package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.persona.PersonaPicture.Origin
import com.opendroid.ai.core.persona.PersonaPicture.Provenance
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * "Make her reference sheets": front, back and side in two looks, each made from one of her
 * originals or masters, each age-checked before it is kept, kept as derived; nothing without
 * an original or a master.
 */
class ReferenceSheetsTest {

    private fun picture(id: String, view: String, origin: Origin = Origin.BUNDLED, provenance: Provenance = Provenance.ORIGINAL, caption: String = "reference picture: $view", made: Boolean = false) =
        PersonaPicture(id = id, file = "$id.png", kind = PersonaPicture.Kind.SELF, caption = caption, made = made, origin = origin, provenance = provenance, view = view)

    /** The round-7 renders as the list would bring them. */
    private val renders = listOf(
        picture("full_front", "full body, front"),
        picture("full_back", "full body, back"),
        picture("full_side_left", "full body, her left side (camera on her left)"),
        picture("full_side_right", "full body, her right side (camera on her right)"),
        picture("full_threequarter_front", "full body, front three-quarter from her right (45 deg)"),
        picture("face_front", "face close-up, front"),
        picture("face_threequarter", "face close-up, three-quarter from her right (35 deg)"),
        picture("face_side", "face close-up, side (her right: lip ring and right ear hoop side)")
    )

    @Test
    fun `without an original or a master of a side, nothing is made and he is told so`() {
        val made = listOf(
            picture("hers", "full body, front", origin = Origin.HER, provenance = Provenance.DERIVED, made = true),
            picture("sheet", "full body, back", origin = Origin.SHEET, provenance = Provenance.DERIVED)
        )
        for (pictures in listOf(emptyList(), made, listOf(picture("face", "face close-up, front")))) {
            val planned = ReferenceSheets.plan(pictures)
            assertTrue(planned is ReferenceSheets.Planned.Nothing)
            assertEquals(ReferenceSheets.NO_BASES_WHY, (planned as ReferenceSheets.Planned.Nothing).why)
        }
    }

    @Test
    fun `from her renders front, back and her right side, each in the base layer and in her outfit, with her face to match`() {
        val planned = ReferenceSheets.plan(renders) as ReferenceSheets.Planned.Sheets
        assertEquals(6, planned.sheets.size)
        assertTrue(planned.missing.isEmpty())
        assertEquals(
            listOf(
                "BASE_LAYER FRONT full_front", "BASE_LAYER BACK full_back", "BASE_LAYER SIDE full_side_right",
                "OUTFIT FRONT full_front", "OUTFIT BACK full_back", "OUTFIT SIDE full_side_right"
            ),
            planned.sheets.map { "${it.look} ${it.side} ${it.source.id}" }
        )
        // The others for her face and look: the full front and the face front, never the sheet's own picture.
        assertEquals(listOf("face_front", "face_threequarter"), planned.sheets[0].also.map { it.id })
        assertEquals(listOf("full_front", "face_front"), planned.sheets[1].also.map { it.id })
        assertEquals("reference sheet, plain fitted base layer, front view", planned.sheets[0].caption)
        assertEquals("full body, her right side (camera on her right)", planned.sheets[2].view)
        assertEquals(0.24, ReferenceSheets.cost(planned.sheets.size), 1e-9)
        // A side she has no original or master of is not made, and said.
        val noBack = ReferenceSheets.plan(renders.filterNot { it.id == "full_back" }) as ReferenceSheets.Planned.Sheets
        assertEquals(4, noBack.sheets.size)
        assertEquals(listOf(ReferenceSheets.Side.BACK), noBack.missing)
        assertEquals("No sheet of her back: she has no original or master of that side.", ReferenceSheets.missingLine(noBack.missing))
    }

    @Test
    fun `a derived picture is never what a sheet is made from, nor one it is matched to`() {
        val derivedFront = picture("made_front", "full body, front", origin = Origin.HER, provenance = Provenance.DERIVED, made = true)
        val derivedFace = picture("made_face", "face close-up, front", origin = Origin.SHEET, provenance = Provenance.DERIVED)
        val his = picture("his", "", origin = Origin.ADDED, caption = "full body front plate")
        val planned = ReferenceSheets.plan(listOf(derivedFront, derivedFace, his)) as ReferenceSheets.Planned.Sheets
        assertTrue(planned.sheets.all { it.source.id == "his" && it.also.isEmpty() })
        assertEquals(listOf(ReferenceSheets.Side.BACK, ReferenceSheets.Side.SIDE), planned.missing)
        // The bundled one before his, and his before an approved sheet.
        val approved = picture("approved", "full body, front", origin = Origin.SHEET, provenance = Provenance.MASTER)
        assertEquals("his", (ReferenceSheets.plan(listOf(approved, his)) as ReferenceSheets.Planned.Sheets).sheets[0].source.id)
        assertEquals("full_front", (ReferenceSheets.plan(listOf(approved, his) + renders) as ReferenceSheets.Planned.Sheets).sheets[0].source.id)
    }

    @Test
    fun `each request is one edit of its original or master, guarded, in the look asked, and nothing else changed`() {
        val sheets = (ReferenceSheets.plan(renders) as ReferenceSheets.Planned.Sheets).sheets
        val base = ReferenceSheets.call(sheets[1], src("BACK"), refs("FRONT", "FACE", "MORE"), age = 20)
        assertEquals(VeniceImages.Endpoint.MULTI_EDIT, base.endpoint)
        assertEquals(PictureModels.MATCH.id, base.model)
        val body = Json.parseToJsonElement(base.body).jsonObject
        assertEquals(listOf("BACK", "FRONT", "FACE"), body["images"]!!.jsonArray.map { it.jsonPrimitive.content })
        // Its own shape: no ratio is asked for.
        assertNull(body["aspect_ratio"])
        val prompt = body["prompt"]!!.jsonPrimitive.content
        assertTrue(PictureGuard.guarded(prompt))
        assertTrue(prompt.contains("20 years old"))
        assertTrue(prompt.contains(PictureGuard.EDIT_LINE))
        assertTrue(prompt.contains(PicturePrompts.BASE_LAYER_PROSE))
        assertTrue(prompt.contains("images 2 to 3"))
        assertTrue(prompt.contains("keep her facing away"))
        assertTrue(prompt.contains("Keep everything else exactly as it is in image 1"))
        assertTrue(prompt.length <= PictureModels.MATCH.promptLimit)
        // Not nude: simple fitted clothing.
        assertFalse(Regex("""(?i)\b(?:nude|naked|nothing at all)\b""").containsMatchIn(prompt))
        val outfit = Json.parseToJsonElement(ReferenceSheets.call(sheets[3], src("FRONT"), emptyList()).body).jsonObject["prompt"]!!.jsonPrimitive.content
        assertTrue(outfit.contains(PicturePrompts.outfitSheetProse()))
        assertTrue(outfit.contains("white shirt tied high"))
        assertFalse(outfit.contains("image 2"))
        assertTrue(outfit.length <= PictureModels.MATCH.promptLimit)
        // Never a school or anything younger in it.
        for (text in listOf(prompt, outfit)) {
            assertFalse(text, Regex("""(?i)school|uniform|sailor|younger|teen|child""").containsMatchIn(text.replace(PictureGuard.EDIT_LINE, "")))
        }
    }

    @Test
    fun `a picture captioned as the girl before, younger, at a school or with someone else is never what a sheet is made from`() {
        val guarded = listOf(
            picture("before", "", origin = Origin.ADDED, caption = "Satomi, before look, full body front"),
            picture("younger", "", origin = Origin.ADDED, caption = "full body front, when I was 15"),
            picture("withHim", "", origin = Origin.ADDED, caption = "me side by side with him, full body side"),
            picture("school", "", origin = Origin.ADDED, caption = "full body back at school")
        )
        // Each would be read as a side of her, and each is an original.
        assertEquals(listOf(ReferenceSheets.Side.FRONT, ReferenceSheets.Side.FRONT, ReferenceSheets.Side.SIDE, ReferenceSheets.Side.BACK), guarded.map { ReferenceSheets.sideOf(it) })
        assertTrue(guarded.all { PictureSources.mayBeSource(it) })
        // Alone they make nothing.
        assertEquals(ReferenceSheets.NO_BASES_WHY, (ReferenceSheets.plan(guarded) as ReferenceSheets.Planned.Nothing).why)
        // Added before his plate, none of them is taken before it, for the sheet or for her face.
        val his = picture("his", "", origin = Origin.ADDED, caption = "full body front plate")
        val planned = ReferenceSheets.plan(guarded + his) as ReferenceSheets.Planned.Sheets
        assertTrue(planned.sheets.isNotEmpty())
        assertTrue(planned.sheets.all { it.source.id == "his" && it.also.isEmpty() })
        assertEquals(listOf(ReferenceSheets.Side.BACK, ReferenceSheets.Side.SIDE), planned.missing)
        // Beside her renders too: no sheet's pictures are ever any of them.
        val all = ReferenceSheets.plan(guarded + renders) as ReferenceSheets.Planned.Sheets
        val used = all.sheets.flatMap { listOf(it.source) + it.also }.map { it.id }.toSet()
        assertTrue(used.none { id -> guarded.any { it.id == id } })
    }

    @Test
    fun `a sheet in her outfit is never made from a sheet in the plain base layer, and he is told which side is missing it`() {
        val baseFront = picture("baseFront", "full body, front", origin = Origin.SHEET, provenance = Provenance.MASTER, caption = "reference sheet, plain fitted base layer, front view")
            .copy(sheetLook = ReferenceSheets.Look.BASE_LAYER.name)
        val back = picture("full_back", "full body, back")
        val planned = ReferenceSheets.plan(listOf(baseFront, back)) as ReferenceSheets.Planned.Sheets
        assertEquals(listOf("BASE_LAYER FRONT baseFront", "BASE_LAYER BACK full_back", "OUTFIT BACK full_back"), planned.sheets.map { "${it.look} ${it.side} ${it.source.id}" })
        assertEquals(listOf(ReferenceSheets.Side.SIDE), planned.missing)
        assertEquals(listOf(ReferenceSheets.Side.FRONT), planned.outfitMissing)
        assertEquals(
            "No sheet of her side: she has no original or master of that side. " +
                "No sheet of her front in her outfit: her only original or master of that side is a sheet in the plain base layer.",
            ReferenceSheets.missingLine(planned)
        )
        // With another front of hers, the outfit sheet is made from that.
        val his = picture("his", "", origin = Origin.ADDED, caption = "full body front plate")
        val both = ReferenceSheets.plan(listOf(baseFront, back, his)) as ReferenceSheets.Planned.Sheets
        assertEquals("his", both.sheets.single { it.look == ReferenceSheets.Look.OUTFIT && it.side == ReferenceSheets.Side.FRONT }.source.id)
        assertTrue(both.outfitMissing.isEmpty())
    }

    @Test
    fun `a sheet in her outfit keeps the print, the toy and the tally from her own pictures, where they show`() {
        val front = PicturePrompts.sheet(ReferenceSheets.Look.OUTFIT, ReferenceSheets.Side.FRONT, others = 2)
        assertTrue(front.contains("Keep as in image 1 and images 2 to 3, where they show: the print across her bandeau"))
        assertTrue(front.contains("the pink egg under the white band of her left thigh-high with its pink wire and controller"))
        assertTrue(front.contains("the tally on the front of her right thigh"))
        assertTrue(PicturePrompts.sheet(ReferenceSheets.Look.OUTFIT, ReferenceSheets.Side.SIDE, others = 0).contains("Keep as in image 1, where they show: the print"))
        // From behind only a bit of the egg shows; the print and the tally are on her front.
        val back = PicturePrompts.sheet(ReferenceSheets.Look.OUTFIT, ReferenceSheets.Side.BACK, others = 1)
        assertTrue(back.contains("Keep the bit of the pink egg that shows on the inside of her left thigh as in image 1 and image 2."))
        assertTrue(back.contains("Her face, the print and the tally are on her front and stay unseen."))
        assertTrue(back.contains("keep her facing away"))
        // The plain base layer has none of them.
        val base = PicturePrompts.sheet(ReferenceSheets.Look.BASE_LAYER, ReferenceSheets.Side.FRONT, others = 2)
        assertFalse(Regex("""(?i)\b(?:egg|tally|print)\b""").containsMatchIn(base))
        // Every sheet's prompt fits what the edit model reads whole, so nothing at its end is cut.
        for (look in ReferenceSheets.Look.entries) for (side in ReferenceSheets.Side.entries) for (others in 0..2) {
            val prompt = PicturePrompts.sheet(look, side, others, age = 29)
            assertTrue("$look $side $others: ${prompt.length}", prompt.length <= PictureModels.MATCH.promptLimit)
        }
    }

    @Test
    fun `of two sets that came with the app, the newer one is what a sheet is made from`() {
        val older = renders.map { it.copy(id = "old_" + it.id, addedAt = 1L) }
        val newer = renders.map { it.copy(id = "new_" + it.id, addedAt = 2L) }
        val planned = ReferenceSheets.plan(older + newer) as ReferenceSheets.Planned.Sheets
        assertTrue(planned.sheets.all { it.source.id.startsWith("new_") })
        assertEquals("new_full_side_right", planned.sheets.single { it.look == ReferenceSheets.Look.OUTFIT && it.side == ReferenceSheets.Side.SIDE }.source.id)
        // And the first she is matched to, for the match as for her face on a sheet.
        assertEquals("new_full_front", PersonaSelfPictures.references(older + newer).first().id)
        assertEquals("new_face_front", PersonaSelfPictures.references((older + newer).filter { "face" in it.id }).first().id)
        // Pictures that did not come with the app keep the order they were added in, after those that did.
        val his = listOf(picture("his1", "", origin = Origin.ADDED, caption = "full body front plate"), picture("his2", "", origin = Origin.ADDED, caption = "full body front plate"))
        assertEquals(listOf("new_full_front", "old_full_front", "his1", "his2"), PersonaSelfPictures.references(his + older + newer, max = 4).map { it.id })
    }

    private fun png(mark: Int) = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), mark.toByte())

    @Test
    fun `each sheet is age-checked before it is kept, one that does not pass is thrown away unseen, and his act is never counted as hers`() = runBlocking {
        val sheets = (ReferenceSheets.plan(renders) as ReferenceSheets.Planned.Sheets).sheets.take(3)
        val sent = CopyOnWriteArrayList<VeniceImages.Call>()
        val notKept = CopyOnWriteArrayList<String>()
        var n = 0
        val maker = SelfPictureMaker(
            send = { call -> sent += call; VeniceImages.Made.Picture(png(++n)) },
            check = { image, counted ->
                assertFalse("his act, never counted as hers", counted)
                // The second sheet reads as a teen.
                val answer = if (image[4] == 2.toByte()) "ages: teen" else "ages: adult"
                MadePictureCheck.judge(HerEyes.Seen.Described("", KidGuard.ages(answer), seer = KidGuard.AGE_CHECK))
            },
            counts = object : SelfPictureMaker.Counts {
                override fun kept() = Unit
                override fun notKept(category: String) { notKept += category }
            }
        )
        val kept = CopyOnWriteArrayList<String>()
        val read = CopyOnWriteArrayList<String>()
        val run = ReferenceSheetRun(
            maker = maker,
            // The side picture cannot be read.
            source = { id -> read += id; if (id == "full_side_right") null else src("B64-$id") },
            keep = { bytes, caption, view, look ->
                kept += "$caption | $view | $look | ${bytes[4]}"
                PersonaPictures.Added.Stored(
                    PersonaPicture(id = "k${kept.size}", file = "k.png", kind = PersonaPicture.Kind.SELF, origin = Origin.SHEET, provenance = Provenance.DERIVED, caption = caption)
                )
            }
        )
        val entries = CopyOnWriteArrayList<ReferenceSheetRun.Entry>()
        run.run(sheets, age = 19) { entries += it }

        assertEquals(listOf("reference sheet, plain fitted base layer, front view | full body, front | BASE_LAYER | 1"), kept)
        assertEquals(Provenance.DERIVED, entries[0].kept!!.provenance)
        assertNull(entries[1].kept)
        assertTrue(entries[1].why.startsWith("Not kept: the picture came out wrong: the age check read the woman drawn as a teen"))
        assertEquals(listOf("kid:TEEN"), notKept)
        assertEquals(ReferenceSheetRun.NOT_READ, entries[2].why)
        // Two requests: the side was never sent, for want of its picture.
        assertEquals(2, sent.size)
        assertTrue(sent.all { it.endpoint == VeniceImages.Endpoint.MULTI_EDIT })
        assertEquals("B64-full_front", Json.parseToJsonElement(sent[0].body).jsonObject["images"]!!.jsonArray.first().jsonPrimitive.content)
        // Every picture a sheet works from is read as a source, never by any other door.
        assertTrue(read.containsAll(listOf("full_front", "face_front", "full_back", "full_side_right")))
    }
}
