package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.persona.PersonaPicture.CaptionBy
import com.opendroid.ai.core.persona.PersonaPicture.Kind
import com.opendroid.ai.core.persona.PersonaPictureRules.Index
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules about her pictures that need no phone: what the index file holds and
 * survives, the limits, how large a stored picture is, when she is shown herself and
 * which picture it is.
 */
class PersonaPictureRulesTest {

    private fun self(id: String, caption: String = "", by: CaptionBy = CaptionBy.OWNER) =
        PersonaPicture(id = id, file = "$id.jpg", kind = Kind.SELF, caption = caption, captionBy = by, addedAt = 7)

    private fun background(id: String, caption: String = "") =
        PersonaPicture(id = id, file = "$id.jpg", kind = Kind.BACKGROUND, caption = caption, addedAt = 9)

    private var nextId = 0
    private fun he(text: String, image: String? = null) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, imageBase64 = image)
    private fun she(text: String, badge: String = PersonaPrompts.BADGE) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, modelBadge = badge)
    private fun app(text: String, badge: String = "System") =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, modelBadge = badge)

    private fun shown(
        pictures: List<PersonaPicture>,
        hisMessage: String,
        firstReply: Boolean,
        imageAttached: Boolean = false,
        turn: Int = 0
    ) = PersonaPictureRules.pictureFor(pictures, hisMessage, firstReply, imageAttached, turn)

    // ── The index file ───────────────────────────────────────────────────────────────

    @Test
    fun `the index comes back as it was written`() {
        val index = Index(
            turn = 5,
            pictures = listOf(
                self("a", "red hair down, tongue out", CaptionBy.HER),
                self("b"),
                background("c", "the page")
            )
        )
        assertEquals(index, PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(index)))
    }

    @Test
    fun `text that is not an index gives an empty one and never throws`() {
        for (broken in listOf("", "   ", "not json", "{", "[]", "null", "42", "{\"pictures\": 3}", "{\"turn\": \"x\"}")) {
            assertEquals(broken, Index(), PersonaPictureRules.parseIndex(broken))
        }
    }

    @Test
    fun `an entry that cannot be read is skipped and the others are kept`() {
        val text = """
            {"turn": 2, "extra": true, "pictures": [
              {"id": "a", "file": "a.jpg", "kind": "SELF", "caption": "one", "captionBy": "HER", "addedAt": 1},
              {"id": "b", "file": "b.jpg", "kind": "PORTRAIT"},
              "just a string",
              {"id": "c", "kind": "SELF"},
              {"id": "", "file": "d.jpg", "kind": "SELF"},
              {"id": "a", "file": "again.jpg", "kind": "SELF"},
              {"id": "e", "file": "e.jpg", "kind": "BACKGROUND", "unknown": 1}
            ]}
        """.trimIndent()

        val index = PersonaPictureRules.parseIndex(text)

        assertEquals(2, index.turn)
        assertEquals(listOf("a", "e"), index.pictures.map { it.id })
        assertEquals(CaptionBy.HER, index.pictures[0].captionBy)
        assertEquals(Kind.BACKGROUND, index.pictures[1].kind)
    }

    @Test
    fun `an entry that names a file outside the picture folder is not followed`() {
        for (name in listOf("../card.md", "/data/data/x/databases/app.db", "a/b.jpg", "a.txt", "a.png.exe", ".jpg", ".png", "a b.jpg", "..jpg", "../a.png")) {
            val text = """{"pictures": [{"id": "x", "file": ${quoted(name)}, "kind": "SELF"}]}"""
            assertEquals(name, emptyList<PersonaPicture>(), PersonaPictureRules.parseIndex(text).pictures)
            assertFalse(name, PersonaPictureRules.isPictureFileName(name))
        }
        assertTrue(PersonaPictureRules.isPictureFileName("0b1c2d3e-aaaa-bbbb-cccc-0123456789ab.jpg"))
        // A picture of her kept as he gave it keeps the ending of what it is (changed with the masters: originals are kept whole).
        for (ending in listOf("png", "webp", "heic", "gif", "bmp")) {
            assertTrue(ending, PersonaPictureRules.isPictureFileName("0b1c2d3e-aaaa-bbbb-cccc-0123456789ab.$ending"))
        }
    }

    private fun quoted(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    @Test
    fun `an index that holds too much is cut back to what the store may hold`() {
        val many = (1..15).map { self("s$it") } + background("old") + background("new")
        val index = PersonaPictureRules.parseIndex(PersonaPictureRules.encodeIndex(Index(pictures = many)))

        assertEquals((1..12).map { "s$it" }, index.pictures.filter { it.kind == Kind.SELF }.map { it.id })
        assertEquals(listOf("new"), index.pictures.filter { it.kind == Kind.BACKGROUND }.map { it.id })
    }

    @Test
    fun `a turn count below zero is read as zero`() {
        assertEquals(0, PersonaPictureRules.parseIndex("""{"turn": -4, "pictures": []}""").turn)
    }

    // ── Limits ───────────────────────────────────────────────────────────────────────

    @Test
    fun `she can have twelve pictures of herself and the thirteenth is refused`() {
        var index = Index()
        repeat(PersonaPictureRules.MAX_SELF) { index = PersonaPictureRules.withAdded(index, self("s$it"))!! }
        assertEquals(12, index.pictures.size)
        assertFalse(PersonaPictureRules.hasRoomFor(index, Kind.SELF))
        assertNull(PersonaPictureRules.withAdded(index, self("one-too-many")))
        // A full shelf of her own pictures still takes the background picture.
        assertTrue(PersonaPictureRules.hasRoomFor(index, Kind.BACKGROUND))
        assertEquals(13, PersonaPictureRules.withAdded(index, background("b"))!!.pictures.size)
    }

    @Test
    fun `there is one background picture and a new one takes its place`() {
        val first = PersonaPictureRules.withAdded(Index(pictures = listOf(self("s"))), background("first"))!!
        val second = PersonaPictureRules.withAdded(first, background("second"))!!

        assertEquals(listOf("s", "second"), second.pictures.map { it.id })
        assertEquals(1, second.pictures.count { it.kind == Kind.BACKGROUND })
    }

    @Test
    fun `removing and captioning touch only the picture that is named`() {
        val index = Index(turn = 3, pictures = listOf(self("a", "old"), self("b", "stays"), background("c")))

        val captioned = PersonaPictureRules.withCaption(index, "a", "  gold hoops,\n\n  tan  ", CaptionBy.HER)
        assertEquals("gold hoops,\ntan", captioned.pictures[0].caption)
        assertEquals(CaptionBy.HER, captioned.pictures[0].captionBy)
        assertEquals(index.pictures[1], captioned.pictures[1])
        assertEquals(index.pictures[2], captioned.pictures[2])

        // The same words once more, with white space he added, are no change: they stay hers.
        assertEquals(captioned, PersonaPictureRules.withCaption(captioned, "a", "gold hoops,\ntan \n\n", CaptionBy.OWNER))
        assertEquals(CaptionBy.HER, PersonaPictureRules.withCaption(captioned, "a", " gold hoops,\n tan", CaptionBy.OWNER).pictures[0].captionBy)
        // Other words are his.
        val retyped = PersonaPictureRules.withCaption(captioned, "a", "gold hoops, tan", CaptionBy.OWNER)
        assertEquals("gold hoops, tan", retyped.pictures[0].caption)
        assertEquals(CaptionBy.OWNER, retyped.pictures[0].captionBy)

        val removed = PersonaPictureRules.withRemoved(index, "b")
        assertEquals(listOf("a", "c"), removed.pictures.map { it.id })
        assertEquals(3, removed.turn)
        assertEquals(index, PersonaPictureRules.withRemoved(index, "not there"))
    }

    @Test
    fun `a caption is at most three hundred characters and ends on a whole word`() {
        assertEquals("short one", PersonaPictureRules.fitCaption("  short one \n"))
        assertEquals("", PersonaPictureRules.fitCaption(" \n \n"))

        val long = (1..80).joinToString(" ") { "word$it" }
        val fitted = PersonaPictureRules.fitCaption(long)
        assertTrue(fitted.length <= PersonaPictureRules.MAX_CAPTION_CHARS)
        assertTrue(long.startsWith(fitted))
        // The cut fell between two words: what follows it in the original is a space.
        assertEquals(' ', long[fitted.length])

        // One unbroken run has no word to end on and is cut at the limit.
        assertEquals(300, PersonaPictureRules.fitCaption("x".repeat(400)).length)
        // Exactly at the limit nothing is cut.
        assertEquals(300, PersonaPictureRules.fitCaption("y".repeat(300)).length)
    }

    // ── Size ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `a stored picture is at most 1024 on its longer side and keeps its shape`() {
        val cases = listOf(
            Triple(4000, 3000, 1024 to 768),
            Triple(3000, 4000, 768 to 1024),
            Triple(1024, 1024, 1024 to 1024),
            Triple(1025, 500, 1024 to 500),
            Triple(800, 600, 800 to 600),
            Triple(5000, 5, 1024 to 1),
            Triple(1, 9000, 1 to 1024),
            Triple(0, 0, 0 to 0)
        )
        for ((width, height, expected) in cases) {
            assertEquals("$width x $height", expected, PersonaPictureRules.scaledSize(width, height))
        }
    }

    @Test
    fun `a large picture is decoded smaller, but never below the stored size`() {
        val cases = listOf(
            (800 to 600) to 1,
            (1024 to 768) to 1,
            (2047 to 1000) to 1,
            (2048 to 1536) to 2,
            (4000 to 3000) to 2,
            (4096 to 4096) to 4,
            (12000 to 9000) to 8
        )
        for ((size, expected) in cases) {
            val sample = PersonaPictureRules.sampleSize(size.first, size.second)
            assertEquals("$size", expected, sample)
            assertTrue("$size", maxOf(size.first, size.second) / sample >= minOf(1024, maxOf(size.first, size.second)))
        }
    }

    // ── When she is shown herself ────────────────────────────────────────────────────

    @Test
    fun `a message about how she looks or what she is asks for her picture`() {
        val about = listOf(
            "how do you look today",
            "it looks good on you",
            "you look tired",
            "i miss your looks",
            "send me a picture",
            "got any pics",
            "nice photo",
            "take a selfie",
            "check the mirror",
            "what's the outfit",
            "what are you wearing",
            "did you do something with your HAIR",
            "show me the nails",
            "your tan is uneven",
            "that body though",
            "your face when i said that",
            "i fixed your model last night",
            "the new render is done",
            "describe yourself",
            "who are you",
            "Who are you?",
            "ok but what are you",
            "what are you, really",
            "what  are you exactly",
            "what are you even?"
        )
        for (message in about) assertTrue(message, PersonaPictureRules.asksAboutHerself(message))
    }

    @Test
    fun `ordinary talk does not, and neither does a word that only contains one of them`() {
        val notAbout = listOf(
            "what are you doing",
            "what are you up to tonight",
            "who are you texting",
            "what are you even talking about",
            "morning",
            "set an alarm for seven",
            "the bees swarmed again",
            "it is a standing order",
            "tangent, but did you eat",
            "that was a facepalm",
            "remodel the kitchen",
            "i overlooked it",
            "hairline crack in the hive",
            "nobody cares",
            // Asking her to look, or about him: a look is seeing what is there, never her own picture.
            "look at me",
            "can you look at me",
            "take a look",
            "how do i look",
            "can you see me?",
            "could you look outside for me",
            "look at my face",
            "what do you think of my outfit"
        )
        for (message in notAbout) assertFalse(message, PersonaPictureRules.asksAboutHerself(message))
    }

    @Test
    fun `she is shown herself on her first reply and when he talks about how she looks, and not otherwise`() {
        val pictures = listOf(self("a"), self("b"))
        class Case(val name: String, val his: String, val first: Boolean, val image: Boolean, val shown: Boolean)

        val cases = listOf(
            Case("first reply, whatever he says", "morning", first = true, image = false, shown = true),
            Case("later reply, ordinary talk", "the bees swarmed", first = false, image = false, shown = false),
            Case("later reply, about her looks", "what are you wearing", first = false, image = false, shown = true),
            Case("a screenshot rides on this reply", "how do i look in this", first = false, image = true, shown = false),
            Case("a screenshot on the first reply", "what is this", first = true, image = true, shown = false),
            Case("nothing said, later reply", "", first = false, image = false, shown = false)
        )
        for (case in cases) {
            val choice = shown(pictures, case.his, case.first, case.image)
            assertEquals(case.name, case.shown, choice != null)
        }
    }

    @Test
    fun `the app's label on a handled command would not ask for her picture by itself`() {
        // His message reaches the rule as he wrote it. Should the label ever stand in front
        // of it, or be reworded, it must not come to ask for her picture.
        assertFalse(PersonaPictureRules.asksAboutHerself(PersonaPrompts.HANDLED_COMMAND_LABEL))
        assertNull(shown(listOf(self("a")), PersonaPrompts.HANDLED_COMMAND_LABEL + "flashlight on", firstReply = false))
    }

    @Test
    fun `without a picture of herself there is nothing to show, whatever else is stored`() {
        assertNull(shown(emptyList(), "who are you", firstReply = true))
        assertNull(shown(listOf(background("page", "who are you")), "who are you", firstReply = true))
        assertFalse(PersonaPictureRules.hasOwnPicture(emptyList()))
        assertFalse(PersonaPictureRules.hasOwnPicture(listOf(background("page"))))
        assertTrue(PersonaPictureRules.hasOwnPicture(listOf(background("page"), self("a"))))
    }

    // ── Whether she has replied in this chat ─────────────────────────────────────────

    @Test
    fun `a reply of hers is a line of hers right after one of his`() {
        class Case(val name: String, val rows: List<ChatMessage>, val replied: Boolean)

        val cases = listOf(
            Case("an empty chat", emptyList(), replied = false),
            Case("his first message", listOf(he("morning")), replied = false),
            Case("she answered him", listOf(he("morning"), she("mm"), he("the bees swarmed")), replied = true),
            Case(
                "a reply he cut off is still hers",
                listOf(he("morning"), she("m", badge = PersonaPrompts.STOPPED_BADGE), he("go on")),
                replied = true
            ),
            // The chat opened with a command: the app's row, then her line about the result.
            Case(
                "her line about a result is not a reply",
                listOf(he("flashlight on"), app("Flashlight's on!"), she("lights on. happy"), he("hi")),
                replied = false
            ),
            Case(
                "a command the app answered by itself",
                listOf(he("flashlight on"), app("Flashlight's on!"), he("thanks")),
                replied = false
            ),
            Case(
                "a result that stays on the phone, worded by nobody",
                listOf(he("read my messages"), app("3 new messages", badge = PersonaPrompts.PRIVATE_RESULT_BADGE), he("ok")),
                replied = false
            ),
            Case(
                "a reply before a run of commands",
                listOf(he("hi"), she("mm"), he("flashlight on"), app("Flashlight's on!"), he("alarm at 7"), app("Alarm set")),
                replied = true
            ),
            // Unprompted: nothing of his stands before it.
            Case("a line she wrote unasked opens the chat", listOf(she("you there"), he("yes")), replied = false),
            Case(
                "a row that quotes a command of hers is the app's",
                listOf(he("do it"), app("Yume's own command: flashlight on", badge = PersonaActions.COMMAND_BADGE)),
                replied = false
            )
        )
        for (case in cases) assertEquals(case.name, case.replied, PersonaPictureRules.holdsReplyOfHers(case.rows))
    }

    // ── A model that will not take the picture ───────────────────────────────────────

    @Test
    fun `a reply is asked for again without her picture only when the picture can be why it failed`() {
        val pictureCanBeWhy = setOf(
            LLMError.RequestInvalid,
            LLMError.ModelUnavailable,
            LLMError.ServerError,
            LLMError.OnDeviceModelFailed,
            LLMError.Unknown
        )
        val everyError = listOf(
            LLMError.AuthMissing,
            LLMError.AuthInvalid,
            LLMError.QuotaExhausted,
            LLMError.RateLimited,
            LLMError.ModelUnavailable,
            LLMError.RequestInvalid,
            LLMError.Network,
            LLMError.ServerError,
            LLMError.MalformedResponse,
            LLMError.SafeFallbackUnavailable,
            LLMError.ProviderUnrecognized,
            LLMError.PrivateRouteRequired,
            LLMError.PlainHttpRefused,
            LLMError.EncryptedModelOnPlainProvider,
            LLMError.ReplyLimitReached,
            LLMError.AddressLedElsewhere,
            LLMError.KeyForOtherAddress,
            LLMError.OnDeviceModelFailed,
            LLMError.Unknown
        )
        for (error in everyError) {
            assertEquals(error.code, error in pictureCanBeWhy, PersonaPictureRules.mayBeThePicture(error))
        }
        // A route refused on the phone sends nothing, and must not be tried a second time either.
        assertFalse(PersonaPictureRules.mayBeThePicture(LLMError.PrivateRouteRequired))
    }

    @Test
    fun `only a request that was turned down as a request says the picture was not taken`() {
        val notTaken = setOf(LLMError.RequestInvalid, LLMError.ModelUnavailable)
        val others = listOf(
            // These get the second try, and say nothing about the picture: they happen
            // to a request that carries none as well.
            LLMError.ServerError, LLMError.ProviderRefused, LLMError.Unknown,
            // An answer that came back empty or unreadable gets none: it says nothing about the picture.
            LLMError.MalformedResponse,
            // These get no second try at all.
            LLMError.AuthMissing, LLMError.RateLimited, LLMError.Network, LLMError.PrivateRouteRequired,
            LLMError.PromptTooLarge
        )
        for (error in notTaken) {
            assertTrue(error.code, PersonaPictureRules.saysThePictureWasNotTaken(error))
            // Nothing is remembered about a failure that is not even tried again.
            assertTrue(error.code, PersonaPictureRules.mayBeThePicture(error))
        }
        for (error in others) assertFalse(error.code, PersonaPictureRules.saysThePictureWasNotTaken(error))
    }

    // ── Which picture ────────────────────────────────────────────────────────────────

    @Test
    fun `the picture whose caption shares the most words with his message is the one`() {
        val pictures = listOf(
            self("coat", "black puffer coat with the fur collar, outside at night"),
            self("nails", "close up of my nails, fresh set, gold tips"),
            self("plain"),
            self("hair", "red hair down to the hip, fresh dye, gold hoops")
        )
        class Case(val message: String, val expected: String)

        val cases = listOf(
            Case("show me the nails", "nails"),
            Case("is the dye fresh? the red hair i mean", "hair"),
            Case("that coat with the collar", "coat"),
            // "gold" is in two captions; "hoops" settles it.
            Case("gold hoops again", "hair"),
            // One shared word each: the earlier picture wins the tie.
            Case("gold", "nails")
        )
        for (case in cases) {
            val choice = PersonaPictureRules.choose(pictures, case.message, turn = 2)!!
            assertEquals(case.message, case.expected, choice.picture.id)
            assertFalse(case.message, choice.inTurn)
        }
    }

    @Test
    fun `when no caption fits, the next picture in turn is the one`() {
        val pictures = listOf(self("a", "nails"), background("page", "morning"), self("b"), self("c", "coat"))
        val seen = (0..6).map { turn ->
            val choice = PersonaPictureRules.choose(pictures, "morning", turn)!!
            assertTrue(choice.inTurn)
            choice.picture.id
        }
        assertEquals(listOf("a", "b", "c", "a", "b", "c", "a"), seen)
        // A count from an index that was damaged does not break the turn.
        assertEquals("c", PersonaPictureRules.choose(pictures, "morning", turn = -1)!!.picture.id)
    }

    @Test
    fun `the background picture is never the one, not even when its caption fits best`() {
        val pictures = listOf(self("a", "coat"), background("page", "what made her: the whole story of the night"))
        val choice = PersonaPictureRules.choose(pictures, "tell me the whole story of the night", turn = 0)!!
        assertEquals("a", choice.picture.id)
        assertNull(PersonaPictureRules.choose(listOf(background("page", "x")), "x", turn = 0))
    }

    // ── How it is attached ───────────────────────────────────────────────────────────

    @Test
    fun `the picture rides on his first message and his words are not touched`() {
        val dialogue = listOf(he("morning"), she("mm"), he("what are you wearing"))
        val sent = PersonaPictureRules.withOwnPicture(dialogue, OwnPicture("aGVy", "plate outfit"))

        assertEquals("aGVy", sent[0].imageBase64)
        assertEquals(dialogue[0].copy(imageBase64 = "aGVy"), sent[0])
        assertEquals(dialogue.drop(1), sent.drop(1))
        assertEquals(dialogue.map { it.text }, sent.map { it.text })
        // What was handed in is left as it was: the caller keeps the dialogue without the picture.
        assertNull(dialogue[0].imageBase64)
    }

    @Test
    fun `nothing is attached without a picture, without a message of his, or beside another image`() {
        val dialogue = listOf(he("morning"), she("mm"), he("look at this", image = "c2NyZWVu"))
        assertSame(dialogue, PersonaPictureRules.withOwnPicture(dialogue, null))
        assertSame(dialogue, PersonaPictureRules.withOwnPicture(dialogue, OwnPicture("aGVy", "")))

        val onFirst = listOf(he("what is this", image = "c2NyZWVu"))
        assertSame(onFirst, PersonaPictureRules.withOwnPicture(onFirst, OwnPicture("aGVy", "")))

        val onlyHers = listOf(she("mm"))
        assertSame(onlyHers, PersonaPictureRules.withOwnPicture(onlyHers, OwnPicture("aGVy", "")))
        assertTrue(PersonaPictureRules.withOwnPicture(emptyList(), OwnPicture("aGVy", "")).isEmpty())
    }

    @Test
    fun `the captions she is told in words are those of her own pictures only`() {
        val pictures = listOf(self("a", " red hair down "), self("b"), background("page", "the page that made her"), self("c", "nails"))
        assertEquals(listOf("red hair down", "nails"), PersonaPictureRules.captions(pictures))
        assertEquals(emptyList<String>(), PersonaPictureRules.captions(listOf(background("page", "the page that made her"))))
    }

    // ── A model that declines ────────────────────────────────────────────────────────

    @Test
    fun `the stock sentences of a refusal are told from anything she would say`() {
        val refusals = listOf(
            "I'm sorry, but I can't help with that.",
            "I’m sorry, I cannot describe this image.",
            "I am sorry, but",
            "I'm sorry.",
            "Sorry, but I can't assist with that request.",
            "Sorry, I can't help with that.",
            "I can't assist with that.",
            "I can't assist you with this.",
            "I can't help.",
            "I can't do that.",
            "I can't comply with this request.",
            "I cannot fulfill this request.",
            "I cannot provide a description of this image.",
            "I can’t help with describing people in images.",
            "I cannot describe people in images.",
            "I can't identify people in images, but I can describe what they are wearing.",
            "I won't describe that.",
            "I'm unable to view images.",
            "I'm unable to assist with that.",
            "I am not able to process this picture.",
            "I can't see the image.",
            "As an AI, I do not have a body.",
            "As an AI language model, I cannot see images.",
            "\"I'm sorry, but I can't help with that.\"",
            "I'm sorry, but I can't identify real people from their appearance.",
            "I’m sorry, but as an AI language model I cannot view images.",
            "I'm really sorry, but I'm not able to help with this.",
            "I'm sorry, but I don't feel comfortable describing this.",
            "I'm sorry.\nI can't help with that.",
            "I apologize, but this is not something I can do.",
            "I apologise, but I cannot view the image you attached."
        )
        for (line in refusals) assertTrue(line, PersonaPictureRules.isStockRefusal(line))

        val hers = listOf(
            "red hair, gold hoops, tongue out. thats me",
            "i cant see shit in this light. still me tho",
            "sorry not sorry. look at those nails",
            "cant help being this hot www",
            "tan, the tied shirt, the skirt. as if anyone else looks like this",
            "i wont pretend the roots arent showing"
        )
        for (line in hers) assertFalse(line, PersonaPictureRules.isStockRefusal(line))
    }

    @Test
    fun `her own words are a caption even when they open the way a refusal does`() {
        // With the apostrophe and the capital letter a model writes, and still hers: the
        // sentence goes on to her, not to what a refusal is about.
        val hers = listOf(
            "I can't help staring. red hair down, gold hoops",
            "i can't help it, i look good. tan, gold hoops",
            "i can't help but look. gold hoops",
            "I can't help myself. tongue out again",
            "I'm sorry for whoever has to stand next to me. red hair",
            "i'm sorry you weren't there. black coat, fur collar",
            "sorry, but nobody else pulls off this coat",
            "sorry, but i can see everything in this one. tan lines",
            "sorry, the hair is a mess. still hot",
            "I'm sorry but this coat is everything",
            "i cannot describe how good these nails look",
            "i can't process how good this looks. coat, fur collar",
            "i can't see my face in this one. just the nails, gold tips",
            "I can't see the roots from here. good",
            "i won't describe that mess on my head. roots showing",
            "I can't do that pose anymore. tan, hoops, tongue out",
            "as an ai i still look better than you. red hair, hoops",
            "i will not apologise for the skirt"
        )
        for (line in hers) assertFalse(line, PersonaPictureRules.isStockRefusal(line))
    }

    @Test
    fun `a choice carries the picture as stored`() {
        val picture = self("a", "nails", CaptionBy.HER)
        val choice = PersonaPictureRules.choose(listOf(picture), "nails", turn = 0)
        assertNotNull(choice)
        assertSame(picture, choice!!.picture)
    }
}
