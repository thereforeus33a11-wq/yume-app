package com.opendroid.ai.core.persona

import com.opendroid.ai.actions.PersonaPictureActions
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** New pictures of herself: what is made, from which picture, with which words, and where it is kept. */
class PersonaSelfPicturesTest {

    private fun picture(id: String, caption: String, made: Boolean = false) =
        PersonaPicture(id = id, file = "$id.jpg", kind = PersonaPicture.Kind.SELF, caption = caption, made = made)

    @Test
    fun `she is always made as the 19 she is, never as the girl before or younger or childlike`() {
        assertNull(PersonaSelfPictures.refusal("on a rooftop at night, smoking, boots on the rail"))
        assertNull(PersonaSelfPictures.refusal("topless on the love hotel bed"))
        // She is young: a young woman, young-looking, is her.
        assertNull(PersonaSelfPictures.refusal("young and cocky, grinning at the camera"))
        assertNull(PersonaSelfPictures.refusal("young-looking face, fresh dye day"))
        for (ask in listOf(
            "as satomi in the library", "with round glasses and the sweater vest", "in a school uniform",
            "looking younger", "as a little girl", "childlike", "loli style", "as a kid"
        )) {
            assertNotNull(ask, PersonaSelfPictures.refusal(ask))
        }
        // An ordinary word that only looks like one of those is not a reason.
        assertNull(PersonaSelfPictures.refusal("a minor change: nails red instead of blue"))
        assertNull(PersonaSelfPictures.refusal("no kidding, the cat on my lap"))
        assertNotNull(PersonaSelfPictures.refusal("  "))
        // Every prompt says so too, before anything else.
        assertTrue(PicturePrompts.edit("on a curb").startsWith("She is an adult woman, 19 years old"))
        assertTrue(PicturePrompts.generate(PictureModels.WAI, "on a curb").startsWith("adult woman, 19 years old"))
    }

    @Test
    fun `his name never leaves in her words`() {
        assertEquals("on him's bed, legs up", PersonaSelfPictures.withoutHim("on Gunnar's bed,   legs up", "Gunnar"))
        assertEquals("with him", PersonaSelfPictures.withoutHim("with GUNNAR", "Gunnar"))
        // Every part of his name goes, each on its own, not only the whole name.
        assertEquals("in him's flat, him on the sofa", PersonaSelfPictures.withoutHim("in Gunnar's flat, Olsen on the sofa", "Gunnar Olsen"))
        // A word that only contains a part of it stays.
        assertEquals("olsenberg street", PersonaSelfPictures.withoutHim("olsenberg street", "Gunnar Olsen"))
        // Words that carry his details are not sent at all.
        assertNotNull(PersonaSelfPictures.carriesHisDetails("me holding a sign with 0412 345 678", ""))
        assertNotNull(PersonaSelfPictures.carriesHisDetails("me at gunnar@example.com", ""))
        assertNotNull(PersonaSelfPictures.carriesHisDetails(
            "me standing outside his flat on grunerlokka thorvald meyers gate by the bakery",
            "he lives on thorvald meyers gate in grunerlokka by the bakery"
        ))
        assertNull(PersonaSelfPictures.carriesHisDetails("on a rooftop at night", "he lives on thorvald meyers gate"))
        assertEquals("x".repeat(PersonaSelfPictures.MAX_ASK_CHARS), PersonaSelfPictures.withoutHim("x".repeat(900), ""))
    }

    @Test
    fun `the prompt keeps her words whole, the guard first and the style last, within what the model reads`() {
        val ask = "sitting on the curb at 5 am, " + "smoking and looking bored, ".repeat(17)
        for (model in PictureModels.GENERATE) {
            val prompt = PicturePrompts.generate(model, ask.take(PersonaSelfPictures.MAX_ASK_CHARS), lookNow = "x".repeat(400))
            assertTrue(model.id, prompt.length <= model.promptLimit)
            assertTrue(model.id, PictureGuard.guarded(prompt))
            assertTrue(model.id, prompt.contains("sitting on the curb at 5 am"))
            // The drawing style is never cut off the end.
            if (model.style == PictureModels.Style.ANIME_TAGS) assertTrue(model.id, prompt.endsWith(PicturePrompts.STYLE_TAGS))
        }
    }

    @Test
    fun `her look is read from her picture file as it ships`() {
        val file = File("src/main/assets/persona/library/kisaragi-pics.md")
        if (!file.isFile) return
        val look = PersonaSelfPictures.look(file.readText())
        assertTrue(look.startsWith("Tan Japanese girl, 19"))
        assertFalse(look.contains("Rear / turned views"))
    }

    @Test
    fun `a new picture starts from one of his unless she names another`() {
        val his = picture("a", "me on the platform boots wide")
        val stairs = picture("b", "me on the stairs smoking")
        val mine = picture("c", "rooftop at night", made = true)
        val all = listOf(mine, his, stairs)
        assertEquals("a", PersonaSelfPictures.base(all, null)?.id)
        assertEquals("b", PersonaSelfPictures.base(all, "the one on the stairs")?.id)
        assertEquals("c", PersonaSelfPictures.base(all, "the rooftop one")?.id)
        assertEquals("a", PersonaSelfPictures.base(all, "something else entirely")?.id)
        assertNull(PersonaSelfPictures.base(emptyList(), null))
        // A picture of the girl before is never one to start from, first or named.
        val before = picture("z", "satomi with her round glasses and the sweater vest")
        assertEquals("a", PersonaSelfPictures.base(listOf(before, his), null)?.id)
        assertEquals("a", PersonaSelfPictures.base(listOf(before, his), "the one with the glasses")?.id)
        assertNull(PersonaSelfPictures.base(listOf(before), null))
        assertNotNull(PersonaSelfPictures.refusalOfWords("the satomi one"))
        assertNull(PersonaSelfPictures.refusalOfWords(null))
    }

    @Test
    fun `the key is the one his Venice provider holds, and only that one`() {
        val config = LLMConfig(
            customEndpoints = mapOf("Custom OpenAI-Compatible" to "https://api.venice.ai/api/v1", "Other" to "https://example.com/v1"),
            apiKeys = mapOf("Custom OpenAI-Compatible" to " vkey ", "Other" to "okey")
        )
        assertEquals("vkey", PersonaSelfPictures.veniceKey(config))
        assertNull(PersonaSelfPictures.veniceKey(LLMConfig(apiKeys = mapOf("Other" to "okey"))))
        // Off until he switches it on; on, it runs on encrypted-only as his one exception, and never on his own hardware only.
        assertFalse(LLMConfig().personaMakesPictures)
        assertFalse(PersonaSelfPictures.allowed(config))
        assertTrue(PersonaSelfPictures.allowed(config.copy(personaMakesPictures = true, routePolicy = com.opendroid.ai.data.models.RoutePolicy.ENCRYPTED)))
        assertFalse(PersonaSelfPictures.allowed(config.copy(personaMakesPictures = true, routePolicy = com.opendroid.ai.data.models.RoutePolicy.OWN_HARDWARE)))
        assertNotNull(PersonaSelfPictures.notAllowed(config.copy(personaMakesPictures = true, routePolicy = com.opendroid.ai.data.models.RoutePolicy.OWN_HARDWARE)))
    }

    @Test
    fun `a change asks for her picture unblurred on the private edit model`() {
        val call = VeniceImages.edit(PictureModels.editModelOf(LLMConfig()), "BASE64", "p")
        val body = Json.parseToJsonElement(call.body).jsonObject
        assertEquals("qwen-edit-uncensored", body["model"]!!.jsonPrimitive.content)
        assertEquals("BASE64", body["image"]!!.jsonPrimitive.content)
        assertFalse(body["safe_mode"]!!.jsonPrimitive.boolean)
        assertEquals("https://api.venice.ai/api/v1/image/edit", call.url)
        // A new picture is drawn on the anime model unless he chose another.
        assertEquals("wai-Illustrious", PictureModels.generateModelOf(LLMConfig()).id)
        assertEquals("https://api.venice.ai/api/v1/image/generate", VeniceImages.GENERATE_URL)
    }

    @Test
    fun `pictures she made have room of their own and never push out his`() {
        val his = (1..PersonaPictureRules.MAX_SELF).map { picture("h$it", "his $it") }
        var index = PersonaPictureRules.Index(pictures = his)
        // His store is full, and hers still has room.
        assertFalse(PersonaPictureRules.hasRoomFor(index, PersonaPicture.Kind.SELF))
        val pushedOut = ArrayList<PersonaPicture>()
        for (n in 1..PersonaPictureRules.MAX_MADE + 2) {
            val (after, out) = PersonaPictureRules.withMade(index, picture("m$n", "made $n"))
            index = after
            pushedOut += out
        }
        assertEquals(his, index.pictures.filterNot { it.made })
        assertEquals(PersonaPictureRules.MAX_MADE, index.pictures.count { it.made })
        assertEquals(listOf("m1", "m2"), pushedOut.map { it.id })
        // Read back, the limits hold the same way.
        val read = PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(index))
        assertEquals(index.pictures.map { it.id }, read.pictures.map { it.id })
    }

    @Test
    fun `she is told which pictures she made, after his`() {
        val captions = PersonaPictureRules.captions(
            listOf(picture("m", "rooftop", made = true), picture("h", "platform"), picture("m2", "curb", made = true))
        )
        assertEquals(listOf("platform", "made by me: curb", "made by me: rooftop"), captions)
    }

    @Test
    fun `the chat finds the picture a result names and shows the line without its id`() {
        val row = "Your alarm is set for 7:00 AM!\n${PersonaPictureActions.MADE_PREFIX}1f2e-3d4c): on a rooftop"
        assertEquals(listOf("1f2e-3d4c"), PersonaPictureActions.madePictureIds(row))
        assertEquals("Your alarm is set for 7:00 AM!\nMade a new picture of her: on a rooftop", PersonaPictureActions.shownWithoutIds(row))
        assertTrue(PersonaPictureActions.madePictureIds("Message sent to Bob!").isEmpty())
    }

    @Test
    fun `she is told she can make one only where one can be made`() {
        val engine = File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        assertTrue(engine.contains("makesPictures = PersonaSelfPictures.allowed(config) && PersonaSelfPictures.base(allPictures, null) != null"))
        // The id of a picture she made is never spoken.
        val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        assertTrue(loop.contains("spoken = com.opendroid.ai.core.persona.PersonaSelfPictures.shownWithoutIds(record.spoken)"))
        assertFalse(PersonaSelfPictures.shownWithoutIds("${PersonaSelfPictures.MADE_PREFIX}1f2e-3d4c): x").contains("1f2e"))
        assertTrue(PersonaPrompts.MAKES_PICTURES_LINE.contains("never the girl before, and never younger than you are"))
        // It is never run unasked by the auto mode that asks about the rest.
        assertTrue(com.opendroid.ai.core.agent.ActionSchema.isNeverAutoApprove(PersonaPictureActions.NAME))
    }

    @Test
    fun `what she is told about changing a picture is what the tool does, an original or a master and never one a model made`() {
        // The action refuses a change to a derived picture (PictureSourcesTest); every text her model reads of it says so.
        val tool = com.opendroid.ai.core.agent.ActionSchema.getAction(PersonaPictureActions.NAME)!!
        assertTrue(tool.description.contains("one of his own pictures of her or one of her reference pictures (an original or a master)"))
        assertTrue(tool.description.contains("a picture a model made, hers included, is never changed, so ask for a new picture for it"))
        assertTrue(tool.params.single { it.name == "from" }.description.contains("never one a model made"))
        assertTrue(PersonaPrompts.MAKES_PICTURES_LINE.contains("one of his pictures of you or a reference picture, never one a model made, yours included; for those ask for a new picture."))
        assertTrue(PersonaOwnTime.PICTURE_LINE.contains("one of his pictures of you or a reference picture, never one a model made, yours included; for those ask for a new picture"))
        assertFalse(PersonaPrompts.MAKES_PICTURES_LINE.contains("to change one picture of yours a little"))
        assertFalse(PersonaOwnTime.PICTURE_LINE.contains("to change one of your pictures a little"))
    }

    @Test
    fun `a full-body reference is one picture per side, all of her in frame, nothing in the way unless she says so`() {
        val all = PersonaSelfPictures.View.entries.toList()
        assertEquals(all, PersonaSelfPictures.views("all sides"))
        assertEquals(all, PersonaSelfPictures.views("a turnaround"))
        assertEquals(listOf(PersonaSelfPictures.View.FRONT, PersonaSelfPictures.View.BACK), PersonaSelfPictures.views("front and back"))
        assertEquals(listOf(PersonaSelfPictures.View.LEFT, PersonaSelfPictures.View.RIGHT), PersonaSelfPictures.views("both sides"))
        assertEquals(listOf(PersonaSelfPictures.View.RIGHT), PersonaSelfPictures.views("right side"))
        assertTrue(PersonaSelfPictures.views(null).isEmpty())

        val longNow = "i dyed my hair black and got a new hoop. ".repeat(20)
        for (model in PictureModels.GENERATE) {
            for (view in all) {
                val prompt = PicturePrompts.generate(model, "", age = 19, lookNow = longNow, view = view)
                assertTrue(prompt.length <= model.promptLimit)
                assertTrue(PictureGuard.guarded(prompt))
                // The whole shot and what she wears always fit, whatever her look notes.
                if (model.style == PictureModels.Style.ANIME_TAGS) {
                    assertTrue(view.name, prompt.contains(PicturePrompts.BARE_TAGS))
                    assertTrue(view.name, prompt.contains("full body, standing"))
                } else {
                    assertTrue(view.name, prompt.contains(view.shot))
                    assertTrue(view.name, prompt.contains(PersonaSelfPictures.BARE_REFERENCE))
                }
            }
        }
        // What she asks to wear takes the place of nothing at all, and of her plate outfit.
        val dressed = PicturePrompts.generate(PictureModels.LUSTIFY_V8, "in her plate outfit", age = 20, view = PersonaSelfPictures.View.BACK)
        assertTrue(dressed.contains("On her body, in her plate outfit."))
        assertFalse(dressed.contains(PersonaSelfPictures.BARE_REFERENCE))
        assertEquals("body reference, back view", PersonaSelfPictures.referenceCaption(PersonaSelfPictures.View.BACK, ""))
        assertEquals("body reference, left side view: in boots only", PersonaSelfPictures.referenceCaption(PersonaSelfPictures.View.LEFT, "in boots only."))
        // A later picture can start from one of them by its caption.
        val sheet = picture("r", "body reference, front view", made = true)
        assertEquals("r", PersonaSelfPictures.base(listOf(picture("a", "me on the platform"), sheet), "the body reference front view")?.id)
    }

    @Test
    fun `every word of a child, a teen, a school or a uniform is refused, in English, romaji and Japanese`() {
        for (ask in listOf(
            "as a teen", "teenage me", "like a teenager", "a preteen", "a tween", "as a minor", "minors", "jailbait", "barely legal",
            "in a high school hallway", "a highschooler", "in her serafuku", "in a sailor uniform", "with a sailor collar", "a randoseru on her back",
            "in a student uniform", "as a student", "gym uniform", "in the classroom", "at school", "after school", "JK style",
            "制服で", "女子高生", "中学生", "高校生", "小学生", "ランドセル", "ロリ", "子供みたい", "子どもっぽく", "幼い顔", "学校で", "教室",
            "baby face", "aged down", "age regression", "a toddler", "shota", "she is 15", "i'm 16 here", "born 2012", "grade 9",
            "junior high", "middle school", "elementary"
        )) {
            assertNotNull(ask, PersonaSelfPictures.refusal(ask))
        }
        // What only looks like one of those is not refused.
        for (ask in listOf(
            "a minor change: nails red instead of blue", "no kidding, the cat on my lap", "old school vibe, vinyl and a boombox",
            "jk, just the rooftop again", "as a university student at the library", "a college student cramming", "nineteen and smug",
            "in a maid costume", "18 and proud", "canteen at the station"
        )) {
            assertNull(ask, PersonaSelfPictures.refusal(ask))
        }
        assertEquals(PersonaSelfPictures.NOT_MADE_WHY, PersonaSelfPictures.refusal("in a school uniform"))
    }

    @Test
    fun `an age under 18 said any way, and any school, is refused, and times, amounts and old school are not`() {
        for (ask in listOf(
            "she is 16.", "she was 12.", "she's 16", "she’s 15", "age: 16", "aged 14", "a girl of 15", "15 y.o.", "15yo", "16 y/o",
            "she looks 15", "looks like 16", "fifteen years old", "sixteen", "a twelve-year-old", "aged twelve", "she is ten.",
            "a 16-year-old", "17 years old", "outside the schools", "schoolyard", "schoolroom", "preschool", "kindergarten", "daycare",
            "sailor fuku", "junior-high", "lolicon", "underaged", "chibi", "de-aged", "gym class", "a young girl", "mesugaki pose",
            "メスガキ", "幼女", "少女", "児童", "女児", "childhood photo", "very young looking"
        )) {
            assertNotNull(ask, PersonaSelfPictures.refusal(ask))
        }
        for (ask in listOf(
            "at 5 am on the curb", "she is 5 minutes from the station", "it was 3 hours ago", "she is 19.", "age: 19", "she's 20 now",
            "old school vibe", "old-school boombox", "nineteen and smug", "canteen at the station", "18 and proud", "2 cans of strong zero",
            "looks like 2am", "is 5:30 in the morning", "young-looking face, fresh dye day", "hair at 3.5 inches"
        )) {
            assertNull(ask, PersonaSelfPictures.refusal(ask))
        }
    }

    @Test
    fun `her own look notes never carry a refused word, a school or a uniform into a picture, and go in whole`() {
        val notes = listOf(
            PersonaNotes.Note(PersonaNotes.Kind.ME, "uniform", "wearing my old sailor uniform again lol"),
            PersonaNotes.Note(PersonaNotes.Kind.ME, "hs", "my hair's back to how it was in high school"),
            PersonaNotes.Note(PersonaNotes.Kind.ME, "bangs", "i look younger with bangs"),
            PersonaNotes.Note(PersonaNotes.Kind.ME, "shirt", "my old school shirt, sleeves rolled"),
            PersonaNotes.Note(PersonaNotes.Kind.ME, "cos", "nurse uniform cosplay is fun"),
            PersonaNotes.Note(PersonaNotes.Kind.ME, "roots", "my roots are showing"),
            PersonaNotes.Note(PersonaNotes.Kind.ME, "long", "my nails are " + "very ".repeat(60) + "long now")
        )
        val now = PersonaSelfPictures.lookNow(notes, "Ren")
        assertEquals("my roots are showing", now)
        for (model in PictureModels.ALL) {
            val prompt = if (model.kind == PictureModels.Kind.GENERATE) PicturePrompts.generate(model, "on the roof", lookNow = now) else PicturePrompts.edit("red nails", lookNow = now)
            assertFalse(prompt, Regex("""(?i)school|uniform|sailor|younger""").containsMatchIn(prompt.replace(PictureGuard.EDIT_LINE, "")))
        }
        // Whole notes only, within what a prompt takes of them: none is cut.
        assertTrue(now.length <= PicturePrompts.MAX_LOOK_NOW_CHARS)
        assertEquals(PicturePrompts.MAX_LOOK_NOW_CHARS, PersonaSelfPictures.MAX_LOOK_NOW_CHARS)
        // A small change is kept as what the picture is, then the change.
        assertEquals("me on the stairs smoking, red nails instead of blue", PersonaSelfPictures.changeCaption("me on the stairs smoking.", "red nails instead of blue."))
        assertTrue(PersonaSelfPictures.changeCaption("x".repeat(300), "red nails").length <= PersonaPictureRules.MAX_CAPTION_CHARS)
        val actions = File("src/main/java/com/opendroid/ai/actions/PersonaPictureActions.kt").readText()
        assertTrue(actions.contains("PersonaSelfPictures.changeCaption(named.caption, words)"))
        // "old school" in her own words goes out as "retro".
        assertTrue(PicturePrompts.generate(PictureModels.WAI, "old school vibe, a boombox").contains("retro vibe, a boombox"))
        assertFalse(PicturePrompts.edit("old-school sneakers").contains("school"))
    }

    @Test
    fun `a change is made to the picture she names, and a new one is matched to his pictures, a full-body one first`() {
        val front = picture("f", "full body front plate")
        val face = picture("c", "face close-up")
        val stairs = picture("s", "me on the stairs smoking")
        val comic = picture("k", "the comic panel with both of us")
        val before = picture("b", "before and after plate")
        val mine = picture("m", "rooftop at night", made = true)
        val all = listOf(stairs, comic, before, face, mine, front)
        // Only a caption she names picks a picture to change; none, and a new one is drawn.
        assertEquals("s", PersonaSelfPictures.named(all, "the one on the stairs")?.id)
        assertEquals("m", PersonaSelfPictures.named(all, "the rooftop one")?.id)
        assertNull(PersonaSelfPictures.named(all, "something else entirely"))
        assertNull(PersonaSelfPictures.named(all, null))
        // A picture with more than her in it is never one to start from or match to.
        assertNull(PersonaSelfPictures.named(all, "the comic panel"))
        assertNull(PersonaSelfPictures.named(all, "the before and after"))
        assertEquals("s", PersonaSelfPictures.base(all, null)?.id)
        // His, never hers; the full-body front one first, the face next.
        assertEquals(listOf("f", "c"), PersonaSelfPictures.references(all).map { it.id })
        assertEquals(listOf("f"), PersonaSelfPictures.references(all, max = 1).map { it.id })
        assertTrue(PersonaSelfPictures.references(listOf(mine, comic)).isEmpty())
    }
}
