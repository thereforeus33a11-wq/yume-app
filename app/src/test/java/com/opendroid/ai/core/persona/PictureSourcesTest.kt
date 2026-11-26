package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaPicture.Kind
import com.opendroid.ai.core.persona.PersonaPicture.Origin
import com.opendroid.ai.core.persona.PersonaPicture.Provenance
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The rule of her masters: only an original or a master of her is ever sent to an image model
 * to work from, never a picture a model made. Each way a picture could get there is held here:
 * what is picked, what can be made into a source at all, what the requests take, and which
 * code may send a picture to an image model to work from.
 */
class PictureSourcesTest {

    private fun picture(
        id: String,
        caption: String = "",
        origin: Origin = Origin.ADDED,
        provenance: Provenance = Provenance.ORIGINAL,
        made: Boolean = false,
        view: String = "",
        kind: Kind = Kind.SELF,
        sheetLook: String = ""
    ) = PersonaPicture(
        id = id, file = "$id.png", kind = kind, caption = caption, made = made, origin = origin, provenance = provenance,
        view = view, sheetLook = sheetLook
    )

    /** Every kind of picture of her a model made, by every way it can come. */
    private val derived = listOf(
        picture("hers", "full body front plate", origin = Origin.HER, provenance = Provenance.DERIVED, made = true),
        picture("sheet", "reference sheet, her outfit, front view", origin = Origin.SHEET, provenance = Provenance.DERIVED, view = "full body, front"),
        picture("marked", "full body front plate", origin = Origin.ADDED, provenance = Provenance.DERIVED),
        picture("untrusted", "reference picture: full body, front", origin = Origin.BUNDLED, provenance = Provenance.DERIVED, view = "full body, front")
    )

    @Test
    fun `a derived picture is never a source, whatever it is and wherever it came from`() {
        for (picture in derived) {
            assertFalse(picture.id, PictureSources.mayBeSource(picture))
            assertNull(picture.id, SourceImage.of(picture, "BYTES"))
        }
        assertTrue(PictureSources.sources(derived).isEmpty())
        // Originals and masters are, from him, from the app, or approved.
        assertTrue(PictureSources.mayBeSource(picture("his")))
        assertTrue(PictureSources.mayBeSource(picture("render", origin = Origin.BUNDLED)))
        assertTrue(PictureSources.mayBeSource(picture("approved", origin = Origin.SHEET, provenance = Provenance.MASTER)))
        assertNotNull(SourceImage.of(picture("his"), "BYTES"))
        // The background picture is not a picture of her, and no picture without bytes is a source.
        assertFalse(PictureSources.mayBeSource(picture("page", kind = Kind.BACKGROUND)))
        assertNull(SourceImage.of(picture("his"), ""))
    }

    @Test
    fun `a picture she made is derived from the start, and an entry from before the masters gets its provenance from who made it`() {
        assertEquals(Provenance.DERIVED, PersonaPicture(id = "m", file = "m.jpg", kind = Kind.SELF, made = true).provenance)
        assertEquals(Origin.HER, PersonaPicture(id = "m", file = "m.jpg", kind = Kind.SELF, made = true).origin)
        val old = PersonaPictureRules.parseIndex(
            """{"pictures":[{"id":"a","file":"a.jpg","kind":"SELF","made":false},{"id":"b","file":"b.jpg","kind":"SELF","made":true}]}"""
        ).pictures
        assertEquals(listOf(Provenance.ORIGINAL, Provenance.DERIVED), old.map { it.provenance })
        assertEquals(listOf(Origin.ADDED, Origin.HER), old.map { it.origin })
        assertEquals(listOf(false, false), old.map { it.asGiven })
        // Kept with each picture, and read back as it was written.
        val written = Index(derived + picture("his") + picture("render", origin = Origin.BUNDLED, provenance = Provenance.MASTER, view = "full body, back"))
        assertEquals(written.pictures, PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(written)).pictures)
    }

    private fun Index(pictures: List<PersonaPicture>) = PersonaPictureRules.Index(pictures = pictures)

    @Test
    fun `nothing a model made is ever picked to match to or to start from, even where its caption would rank it first`() {
        val face = picture("face", "face close-up")
        val stairs = picture("stairs", "me on the stairs")
        val all = derived + stairs + face
        assertEquals(listOf("face", "stairs"), PersonaSelfPictures.references(all).map { it.id })
        assertEquals("stairs", PersonaSelfPictures.editStart(all)?.id)
        assertTrue(PersonaSelfPictures.references(derived).isEmpty())
        assertNull(PersonaSelfPictures.editStart(derived))
        // A master is a base; an original is started from before it.
        val master = picture("master", "reference sheet, her outfit, front view", origin = Origin.SHEET, provenance = Provenance.MASTER, view = "full body, front")
        assertEquals("master", PersonaSelfPictures.editStart(derived + master)?.id)
        assertEquals("stairs", PersonaSelfPictures.editStart(derived + master + stairs)?.id)
        // A full-body front first, a face next, a back or side view last.
        val back = picture("back", "reference picture: full body, back", origin = Origin.BUNDLED, view = "full body, back")
        val front = picture("front", "reference picture: full body, front", origin = Origin.BUNDLED, view = "full body, front")
        val faceFront = picture("faceFront", "reference picture: face close-up, front", origin = Origin.BUNDLED, view = "face close-up, front")
        assertEquals(listOf("front", "faceFront"), PersonaSelfPictures.references(listOf(back, faceFront, front)).map { it.id })
        // A sheet in the plain base layer is never matched to: the match carries her outfit over.
        val baseLayer = picture(
            "base", "reference sheet, plain fitted base layer, front view", origin = Origin.SHEET, provenance = Provenance.MASTER,
            view = "full body, front", sheetLook = ReferenceSheets.Look.BASE_LAYER.name
        )
        assertEquals(listOf("faceFront"), PersonaSelfPictures.references(listOf(baseLayer, faceFront)).map { it.id })
    }

    @Test
    fun `an original or a master captioned as the girl before, younger, at a school or with someone else is never a base`() {
        val guarded = listOf(
            picture("before", "Satomi, before look, full body front"),
            picture("younger", "full body front, when I was 15"),
            picture("withHim", "me side by side with him, full body side"),
            picture("school", "full body back at school", origin = Origin.SHEET, provenance = Provenance.MASTER)
        )
        val stairs = picture("stairs", "me on the stairs")
        assertEquals(listOf("stairs"), PersonaSelfPictures.bases(guarded + stairs).map { it.id })
        assertTrue(PersonaSelfPictures.bases(guarded).isEmpty())
        assertTrue(PersonaSelfPictures.references(guarded).isEmpty())
        assertNull(PersonaSelfPictures.editStart(guarded))
        // And never one a model made, whatever its caption.
        assertTrue(PersonaSelfPictures.bases(derived).isEmpty())
    }

    @Test
    fun `what he can change about a picture, and nothing else`() {
        val his = picture("his")
        assertEquals(Provenance.DERIVED, PictureSources.changed(his, Provenance.DERIVED)?.provenance)
        assertNull(PictureSources.changed(his, Provenance.MASTER))
        assertEquals(Provenance.ORIGINAL, PictureSources.changed(his.copy(provenance = Provenance.DERIVED), Provenance.ORIGINAL)?.provenance)
        val sheet = derived[1]
        assertEquals(Provenance.MASTER, PictureSources.changed(sheet, Provenance.MASTER)?.provenance)
        assertNull(PictureSources.changed(sheet, Provenance.ORIGINAL))
        assertEquals(Provenance.DERIVED, PictureSources.changed(sheet.copy(provenance = Provenance.MASTER), Provenance.DERIVED)?.provenance)
        val render = picture("render", origin = Origin.BUNDLED)
        assertEquals(Provenance.DERIVED, PictureSources.changed(render, Provenance.DERIVED)?.provenance)
        assertEquals(Provenance.MASTER, PictureSources.changed(render.copy(provenance = Provenance.DERIVED), Provenance.MASTER)?.provenance)
        // A picture she made stays derived: it is never approved into a base.
        for (to in Provenance.entries) assertNull(to.name, PictureSources.changed(derived[0], to))
        // Nothing but the provenance changes, and the change is marked as his, so the app never sets it back.
        assertEquals(sheet.copy(provenance = Provenance.MASTER, provenanceByOwner = true), PictureSources.changed(sheet, Provenance.MASTER))
        // Through the index too, by id, and not for an id that is not there.
        val index = Index(listOf(sheet, his))
        assertEquals(Provenance.MASTER, PersonaPictureRules.withProvenance(index, "sheet", Provenance.MASTER)!!.pictures.first().provenance)
        assertNull(PersonaPictureRules.withProvenance(index, "nobody", Provenance.MASTER))
        assertNull(PersonaPictureRules.withProvenance(index, "hers", Provenance.MASTER))
    }

    @Test
    fun `where her pictures are listed each says what it is, and offers the one change he can make`() {
        assertEquals("Original · kept as you gave it", PictureSources.line(picture("his").copy(asGiven = true)))
        assertEquals("Original · stored smaller (added before this build)", PictureSources.line(picture("his")))
        assertEquals("Original · came with the app", PictureSources.line(picture("r", origin = Origin.BUNDLED)))
        assertEquals("Master · came with the app", PictureSources.line(picture("r", origin = Origin.BUNDLED, provenance = Provenance.MASTER)))
        assertEquals("Derived · you took it out of the bases", PictureSources.line(PictureSources.changed(picture("r", origin = Origin.BUNDLED), Provenance.DERIVED)!!))
        assertEquals(PictureSources.RETIRED_LINE, PictureSources.line(picture("r", origin = Origin.BUNDLED, provenance = Provenance.DERIVED)))
        assertEquals("Master · approved by you", PictureSources.line(PictureSources.changed(picture("r", origin = Origin.BUNDLED, provenance = Provenance.DERIVED), Provenance.MASTER)!!))
        assertEquals("Master · approved by you", PictureSources.line(picture("s", origin = Origin.SHEET, provenance = Provenance.MASTER)))
        assertEquals("Derived · she made it", PictureSources.line(derived[0]))
        assertEquals("Derived · reference sheet, waiting for your approval", PictureSources.line(derived[1]))
        assertEquals(PictureSources.Choice(PictureSources.APPROVE, Provenance.MASTER), PictureSources.choice(derived[1]))
        assertEquals(PictureSources.Choice(PictureSources.MADE_BY_A_MODEL, Provenance.DERIVED), PictureSources.choice(picture("his")))
        assertEquals(PictureSources.Choice(PictureSources.IS_ORIGINAL, Provenance.ORIGINAL), PictureSources.choice(derived[2]))
        assertNull(PictureSources.choice(derived[0]))
        // Every offered change is one he can make.
        for (p in derived + picture("his") + picture("r", origin = Origin.BUNDLED, provenance = Provenance.MASTER)) {
            PictureSources.choice(p)?.let { assertNotNull(p.id, PictureSources.changed(p, it.to)) }
        }
    }

    @Test
    fun `the requests that send her pictures to work from take only sources, and a match without any says so`() {
        val plan = SelfPicturePlans.newPicture(PictureModels.WAI, "on a rooftop at night", refs("R1", "R2"), match = true, seed = 5)
        val matched = Json.parseToJsonElement(plan.match!!.invoke("NEW").body).jsonObject
        assertEquals(listOf("NEW", "R1", "R2"), matched["images"]!!.jsonArray.map { it.jsonPrimitive.content })
        // With the match on and no original or master, it is drawn from words and kept with a plain note.
        val alone = SelfPicturePlans.newPicture(PictureModels.WAI, "on a rooftop at night", emptyList(), match = true, seed = 5)
        assertNull(alone.match)
        assertEquals("It was not matched to her own pictures: she has no original or master picture to match it to.", alone.note)
        assertTrue(alone.note.startsWith(SelfPictureMaker.NOT_MATCHED_PREFIX))
        assertEquals("", SelfPicturePlans.newPicture(PictureModels.WAI, "x", emptyList(), match = false, seed = 5).note)
        val change = SelfPicturePlans.change(PictureModels.QWEN_EDIT, src("HIS"), "red nails")
        assertEquals("HIS", Json.parseToJsonElement(change.first.body).jsonObject["image"]!!.jsonPrimitive.content)
    }

    private val main = File("src/main/java/com/opendroid/ai")

    @Test
    fun `only the requests that take sources send a picture of her to an image model to work from`() {
        // The only calls of the edit endpoints, which take pictures to work from.
        val callers = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""VeniceImages\.(?:edit|multiEdit)\(""").containsMatchIn(it.readText()) }
            .map { it.relativeTo(main).path.replace('\\', '/') }
            .toSet()
        assertEquals(setOf("core/persona/SelfPicturePlans.kt", "core/persona/ReferenceSheets.kt"), callers)
        // And there, the pictures they send are sources: only the new picture of a match is not.
        val plans = File(main, "core/persona/SelfPicturePlans.kt").readText()
        assertTrue(plans.contains("references: List<SourceImage>,"))
        assertTrue(plans.contains("source: SourceImage,"))
        assertTrue(plans.contains("fun trial(model: PictureModels.Model, references: List<SourceImage>, source: SourceImage?,"))
        assertTrue(plans.contains("VeniceImages.multiEdit(PictureModels.MATCH, listOf(made) + theirs, matchPrompt, shape.ratio)"))
        assertTrue(plans.contains("val theirs = references.take(PictureModels.MATCH_IMAGES - 1).map { it.base64 }"))
        val sheets = File(main, "core/persona/ReferenceSheets.kt").readText()
        assertTrue(sheets.contains("fun call(sheet: Sheet, source: SourceImage, also: List<SourceImage>, age: Int = PersonaAge.AGE_IN_FILES): VeniceImages.Call {"))
        // A source is made in one place in the app: the store, from the picture as it holds it now.
        val makers = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("SourceImage.of(") }
            .map { it.relativeTo(main).path.replace('\\', '/') }
            .toSet()
        assertEquals(setOf("core/persona/PersonaPictures.kt"), makers)
        val store = File(main, "core/persona/PersonaPictures.kt").readText()
        assertTrue(store.contains("val (picture, file) = lock.withLock { entryOf(id) }?.takeIf { (picture, _) -> PictureSources.mayBeSource(picture) }"))
        // Her action, the try and the sheets read their pictures to work from there and nowhere else.
        val actions = File(main, "actions/PersonaPictureActions.kt").readText()
        assertTrue(actions.contains("PersonaSelfPictures.references(all).mapNotNull { pictures.source(it.id) }"))
        assertTrue(actions.contains("val source = pictures.source(named.id) ?: return ActionResult("))
        assertTrue(actions.contains("if (!com.opendroid.ai.core.persona.PictureSources.mayBeSource(named)) {"))
        assertTrue(actions.contains("return ActionResult(false, null, PersonaSelfPictures.NOT_A_BASE_WHY)"))
        val trial = File(main, "ui/viewmodel/PictureModelsViewModel.kt").readText()
        assertTrue(trial.contains("source = { id -> pictures.source(id) },"))
        assertTrue(trial.contains("val start = PersonaSelfPictures.editStart(all)?.let { source(it.id) }"))
    }
}
