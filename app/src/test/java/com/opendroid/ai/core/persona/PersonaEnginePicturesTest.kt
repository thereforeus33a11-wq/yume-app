package com.opendroid.ai.core.persona

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.core.persona.PersonaPicture.CaptionBy
import com.opendroid.ai.core.persona.PersonaPicture.Kind
import com.opendroid.ai.data.db.MigrationTestApplication
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.MemoryRepository
import com.opendroid.ai.data.repository.SettingsRepository
import java.io.File
import java.net.InetAddress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The engine as the app builds it, with her files in the app's storage and her model
 * behind a local socket, so that what is asserted is what a request really carries:
 *
 *  - what lies under her awareness goes into her chat prompt and into no other request;
 *  - her own picture is put in front of her where her model reads images, on any route,
 *    and is told to her in words where it does not;
 *  - the background picture never reaches her.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaEnginePicturesTest {

    private val custom = PersonaEngineTestSetup.CUSTOM
    private val encryptedModel = "e2ee-gemma-4-26b-a4b-uncensored-p"

    // An invented text. It stands for what lies under her awareness and for nothing real.
    private val under = "She grew up above a harbour and left it at night. {{owner}} knows; she calls him {{owner_lc}}."
    private val underMark = "above a harbour"

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val endpoint = server.url("/v1").toString()

    private lateinit var database: OpenDroidDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var store: PersonaStore
    private lateinit var pictures: PersonaPictures
    private lateinit var library: PersonaLibrary
    private lateinit var engine: PersonaEngine
    private val profile = PersonaEngineTestSetup.ProfileNamed("Sam")

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = PersonaEngineTestSetup.settings()
        store = PersonaStore(context)
        // Her card as the owner saved it, so that the test does not hang on files a build may or may not carry.
        store.saveCard("You are Yume. {{owner}} built you.")
        pictures = PersonaPictures(context)
        library = PersonaLibrary(context)
        engine = PersonaEngine(
            store = store,
            memory = PersonaMemory(
                MemoryRepository(
                    memoryDao = database.memoryDao(),
                    taskHistoryDao = database.taskHistoryDao(),
                    macroDao = database.macroDao()
                )
            ),
            library = library,
            settingsRepository = settings,
            llmProviderFactory = PersonaEngineTestSetup.factory(settings),
            userProfileStore = profile,
            pictures = pictures,
            memoryManager = PersonaEngineTestSetup.memoryManager(context, database, profile),
            thoughts = testThoughts(java.io.File(context.filesDir, "persona"))
        )
        configure { ownNetwork(it) }
    }

    @After
    fun tearDown() {
        server.close()
        database.close()
        File(context.filesDir, "persona").deleteRecursively()
    }

    // ── Configurations ───────────────────────────────────────────────────────────────

    /** Her model on his own machine, reading images. Her files beyond the card stay out of the way. */
    private fun ownNetwork(config: LLMConfig) = config.copy(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "her-vision-model"),
        customEndpoints = mapOf(custom to endpoint),
        personaChatSeesImages = true,
        personaLibraryChars = 0
    )

    /** The same switch, but her replies are end to end encrypted: that route carries no image. */
    private fun encrypted(config: LLMConfig) = ownNetwork(config).copy(
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1"),
        personaChatModel = encryptedModel
    )

    /** A plain hosted model whose provider can read what it is sent, with private mode on. */
    private fun hosted(config: LLMConfig) = ownNetwork(config).copy(
        customEndpoints = mapOf(custom to "https://api.example.com/v1"),
        privateMode = true
    )

    private fun configure(change: (LLMConfig) -> LLMConfig): LLMConfig = runBlocking {
        settings.updateConfig(change)
        settings.llmConfig.first()
    }

    private fun config(): LLMConfig = runBlocking { settings.llmConfig.first() }

    // ── Helpers ──────────────────────────────────────────────────────────────────────

    private fun reply(text: String) = MockResponse.Builder()
        .code(200)
        .setHeader("Content-Type", "application/json")
        .body("""{"choices":[{"message":{"content":${quoted(text)}}}],"usage":{"total_tokens":7}}""")
        .build()

    private fun quoted(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun sentBody(): String = server.takeRequest().body?.utf8().orEmpty()

    private var nextId = 0
    private fun he(text: String, image: String? = null) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, imageBase64 = image)
    private fun she(text: String) =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, modelBadge = PersonaPrompts.BADGE)

    private fun app(text: String, badge: String = "System") =
        ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, modelBadge = badge)

    /**
     * Her picture for the reply to the last of [rows], asked the way the chat asks: with
     * the newest rows of the chat (at most [window] of them), his newest message as he
     * wrote it, and the whole chat on request.
     */
    private fun pictureFor(config: LLMConfig, rows: List<ChatMessage>, window: Int = 16): OwnPicture? = runBlocking {
        wholeChatReads = 0
        engine.ownPictureFor(config, rows.takeLast(window), rows.last().text) {
            wholeChatReads++
            rows
        }
    }

    private var wholeChatReads = 0

    private fun chatPrompt(config: LLMConfig = config(), ownPicture: OwnPicture? = null): String = runBlocking {
        engine.chatSystemPrompt(
            config = config,
            relevantContext = "[Current Date & Time]\nDate: Monday",
            deviceActivity = emptyList(),
            screenshotAttached = false,
            ownPicture = ownPicture
        )
    }

    /**
     * Puts pictures into the app's storage the way the store keeps them. The bytes are
     * not a real image: nothing here decodes one, a request only carries them.
     */
    private fun stored(vararg entries: PersonaPicture) {
        val directory = File(File(context.filesDir, "persona"), "pictures")
        directory.mkdirs()
        entries.forEach { File(directory, it.file).writeBytes("picture ${it.id}".toByteArray()) }
        File(directory, "index.json").writeText(
            PersonaPictureRules.encodeIndex(PersonaPictureRules.Index(pictures = entries.toList()))
        )
    }

    private fun self(id: String, caption: String = "", by: CaptionBy = CaptionBy.OWNER) =
        PersonaPicture(id = id, file = "$id.jpg", kind = Kind.SELF, caption = caption, captionBy = by)

    private fun background(id: String, caption: String = "") =
        PersonaPicture(id = id, file = "$id.jpg", kind = Kind.BACKGROUND, caption = caption)

    private fun base64Of(id: String) = java.util.Base64.getEncoder().encodeToString("picture $id".toByteArray())

    // ── Under her awareness ──────────────────────────────────────────────────────────

    @Test
    fun `his saved wording goes into her chat prompt right after the card, with his name filled in`() {
        store.saveUnderText(under)

        val prompt = chatPrompt()

        val heading = prompt.indexOf(PersonaPrompts.UNDER_HEADING)
        assertTrue(prompt.startsWith("You are Yume. Sam built you.\n\n" + PersonaPrompts.UNDER_HEADING + "\n"))
        assertTrue(
            prompt.contains(
                PersonaPrompts.UNDER_HEADING +
                    "\nShe grew up above a harbour and left it at night. Sam knows; she calls him sam.\n\n"
            )
        )
        assertTrue(prompt.indexOf(PersonaPrompts.APP_FACTS_HEADING) > heading)
        assertFalse(prompt.contains(PersonaPrompts.OWNER_PLACEHOLDER))
        assertFalse(prompt.contains(PersonaLibraryText.OWNER_LOWERCASE_PLACEHOLDER))
    }

    @Test
    fun `switched off, nothing of it is in her prompt, and the saved text is kept`() {
        store.saveUnderText(under)

        val prompt = chatPrompt(configure { it.copy(personaUnderEnabled = false) })

        assertFalse(prompt.contains(PersonaPrompts.UNDER_HEADING))
        assertFalse(prompt.contains(underMark))
        assertEquals(under, store.savedUnderText()!!.trim())
    }

    @Test
    fun `without a saved wording the text from her own files applies, and only when there is one`() {
        // What this build's files say, if it carries any. The test holds either way.
        val fromFiles = runBlocking { library.bundledUnderText() }

        val prompt = chatPrompt()

        if (fromFiles.isBlank()) {
            assertFalse(prompt.contains(PersonaPrompts.UNDER_HEADING))
        } else {
            val block = prompt.substringAfter(PersonaPrompts.UNDER_HEADING + "\n").substringBefore("\n\n" + PersonaPrompts.APP_FACTS_HEADING)
            assertEquals(PersonaEngine.underWithOwner(fromFiles, "Sam").trim().replace("===", "= = ="), block)
        }

        // His own wording takes the place of it, whole.
        store.saveUnderText(under)
        val own = chatPrompt().substringAfter(PersonaPrompts.UNDER_HEADING + "\n").substringBefore("\n\n" + PersonaPrompts.APP_FACTS_HEADING)
        assertEquals("She grew up above a harbour and left it at night. Sam knows; she calls him sam.", own)
    }

    @Test
    fun `the notebook pass never carries what lies under her awareness`() {
        store.saveUnderText(under)
        // The same engine does put it into her chat prompt: the notebook pass is the one that must not.
        assertTrue(chatPrompt().contains(underMark))
        server.enqueue(reply("NONE"))

        runBlocking {
            engine.reflect(
                listOf(he("do boats calm you"), she("no. why would they"), he("just asking. i keep bees by the way"), she("ok"))
            )
        }

        assertEquals(1, server.requestCount)
        val body = sentBody()
        // It is the notebook request: her notebook prompt and the talk are in it.
        assertTrue(body.contains("This is your own notebook"))
        assertTrue(body.contains("i keep bees by the way"))
        assertFalse(body.contains(underMark))
        assertFalse(body.contains("UNDER YOU"))
        assertFalse(body.contains("below your own awareness"))
        assertFalse(body.contains("left it at night"))
    }

    // ── Let her look ─────────────────────────────────────────────────────────────────

    @Test
    fun `let her look sends her card and the picture through the gate, and nothing from under her awareness`() {
        store.saveUnderText(under)
        server.enqueue(reply("red hair down. gold hoops"))

        val reading = runBlocking { engine.describeOwnPicture("aGVyLXBpY3R1cmVz") }

        assertEquals(PictureReading.Read("red hair down. gold hoops"), reading)
        val body = sentBody()
        assertTrue(body.contains("You are Yume. Sam built you."))
        assertTrue(body.contains("The app is showing you a picture of yourself."))
        assertTrue(body.contains("data:image/jpeg;base64,aGVyLXBpY3R1cmVz"))
        assertTrue(body.contains("\"model\":\"her-vision-model\""))
        assertFalse(body.contains(underMark))
        assertFalse(body.contains("UNDER YOU"))
    }

    @Test
    fun `on the encrypted route she is not asked to look, because no picture would arrive`() {
        configure { encrypted(it) }

        val reading = runBlocking { engine.describeOwnPicture("aGVyLXBpY3R1cmVz") }

        assertEquals(PictureReading.Failed(PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE), reading)
        assertEquals(0, server.requestCount)

        // The same when her model was never said to read images, and when her provider cannot carry one.
        val others = listOf<(LLMConfig) -> LLMConfig>(
            { ownNetwork(it).copy(personaChatSeesImages = false) },
            { ownNetwork(it).copy(personaChatProvider = "On-Device AI") }
        )
        for (other in others) {
            configure(other)
            assertEquals(
                PictureReading.Failed(PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE),
                runBlocking { engine.describeOwnPicture("aGVyLXBpY3R1cmVz") }
            )
            assertEquals(
                PictureReading.Failed(PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE),
                runBlocking { engine.readBackgroundPicture("dGhlLXBhZ2Uh") }
            )
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `switched off, there is nobody to look`() {
        configure { it.copy(personaEnabled = false) }
        assertEquals(
            PictureReading.Failed(PictureReading.Reason.SHE_IS_OFF),
            runBlocking { engine.describeOwnPicture("aGVyLXBpY3R1cmVz") }
        )
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a look on a route his privacy setting refuses sends nothing and says why`() {
        // A plain hosted model while only his own hardware or an encrypted route is allowed.
        configure { hosted(it).copy(routePolicy = RoutePolicy.ENCRYPTED) }

        val reading = runBlocking { engine.describeOwnPicture("aGVyLXBpY3R1cmVz") } as PictureReading.Failed

        assertEquals(PictureReading.Reason.CALL_FAILED, reading.reason)
        assertEquals(LLMError.PrivateRouteRequired, reading.failure?.error)
        assertEquals(0, server.requestCount)
    }

    // ── Read the background picture into the text ────────────────────────────────────

    @Test
    fun `the background picture is read by a request without her card, and nothing is saved by it`() {
        store.saveUnderText(under)
        server.enqueue(reply("She is nineteen. She left the harbour town at night."))

        val reading = runBlocking { engine.readBackgroundPicture("dGhlLXBhZ2Uh") }

        assertEquals(PictureReading.Read("She is nineteen. She left the harbour town at night."), reading)
        val body = sentBody()
        assertTrue(body.contains("Write down what this page says and shows"))
        assertTrue(body.contains("data:image/jpeg;base64,dGhlLXBhZ2Uh"))
        // Not her: no card, no name of hers, and nothing that already lies under her awareness.
        assertFalse(body.contains("You are Yume"))
        assertFalse(body.contains("Yume"))
        assertFalse(body.contains(underMark))
        // What came back is for the owner to check. His saved text is what it was.
        assertEquals(under, store.savedUnderText()!!.trim())
    }

    @Test
    fun `the background picture is not sent where no picture can arrive`() {
        configure { encrypted(it) }
        assertEquals(
            PictureReading.Failed(PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE),
            runBlocking { engine.readBackgroundPicture("dGhlLXBhZ2Uh") }
        )
        assertEquals(0, server.requestCount)
    }

    // ── Her own picture in front of her ──────────────────────────────────────────────

    @Test
    fun `on her first reply she is shown the next picture in turn, and another one the next time`() {
        stored(self("a", "black coat, fur collar"), background("page", "morning"), self("b"), self("c", "nails, gold tips"))

        val shown = (1..4).map {
            val picture = pictureFor(config(), listOf(he("morning")))
            assertNotNull(picture)
            picture!!.base64
        }

        assertEquals(listOf(base64Of("a"), base64Of("b"), base64Of("c"), base64Of("a")), shown)
        // The count is kept on the phone, so a restart does not start over with the first picture.
        assertEquals(4, runBlocking { PersonaPictures(context).turn() })
    }

    @Test
    fun `when he talks about how she looks she is shown the picture that fits, with its caption`() {
        stored(self("a", "black coat, fur collar"), self("c", "nails, gold tips", CaptionBy.HER))
        val dialogue = listOf(he("morning"), she("mm"), he("show me the nails"))

        val picture = pictureFor(config(), dialogue)!!

        assertEquals(base64Of("c"), picture.base64)
        assertEquals("nails, gold tips", picture.caption)
        // Picked by its caption: the turn stays where it was.
        assertEquals(0, runBlocking { pictures.turn() })

        // Her prompt says so, and the request carries it on his first message.
        val prompt = chatPrompt(ownPicture = picture)
        assertTrue(prompt.contains("- A picture of you is attached to the first message below: your own picture, kept on this phone. Its caption: nails, gold tips. It is you, not his screen."))
        assertTrue(prompt.contains("- You cannot see his screen in this reply: no screenshot came with his last message."))
        assertFalse(prompt.contains(PersonaPrompts.PICTURES_HEADING))
        val sent = PersonaPictureRules.withOwnPicture(dialogue, picture)
        assertEquals(base64Of("c"), sent.first().imageBase64)
        assertEquals(dialogue.map { it.text }, sent.map { it.text })
    }

    @Test
    fun `in ordinary talk, and next to a screenshot, no picture of her is sent`() {
        stored(self("a", "black coat"))

        assertNull(pictureFor(config(), listOf(he("morning"), she("mm"), he("the bees swarmed"))))
        assertNull(pictureFor(config(), listOf(he("how do i look in this", image = "c2NyZWVu"))))
        assertNull(pictureFor(config(), listOf(he("hi"), she("mm"), he("what are you wearing", image = "c2NyZWVu"))))
        assertEquals(0, runBlocking { pictures.turn() })
    }

    @Test
    fun `her pictures are hers and are not held back on a route that holds his details back`() {
        stored(self("a", "black coat"))
        val config = configure { hosted(it) }
        // His details are held back on this route.
        assertTrue(config.privateMode)
        assertTrue(chatPrompt(config).contains("what you have noted about him, and what you saw on his screen, is left out this time"))

        val picture = pictureFor(config, listOf(he("morning")))

        assertNotNull(picture)
        assertEquals(base64Of("a"), picture!!.base64)
    }

    @Test
    fun `where her model cannot be sent a picture none is attached and she is told in words what is on them`() {
        stored(
            self("a", "black coat, fur collar"),
            self("b"),
            background("page", "the page with the harbour story"),
            self("c", "nails,\ngold tips", CaptionBy.HER)
        )

        val noImagesArrive = listOf<(LLMConfig) -> LLMConfig>(
            ::encrypted,
            { ownNetwork(it).copy(personaChatSeesImages = false) },
            // The switch is on, but a model inside the app has no place for an image in what it is handed.
            { ownNetwork(it).copy(personaChatProvider = "On-Device AI") }
        )
        for (noImages in noImagesArrive) {
            val config = configure(noImages)

            assertNull(pictureFor(config, listOf(he("who are you"))))
            // Nothing is read to find that out: no picture can go, whichever reply this is.
            assertEquals(0, wholeChatReads)
            val prompt = chatPrompt(config)
            assertTrue(
                prompt.contains(
                    PersonaPrompts.PICTURES_HEADING + "\n- black coat, fur collar\n- nails, gold tips\n\n" +
                        PersonaPrompts.APP_FACTS_HEADING
                )
            )
            assertFalse(prompt.contains("A picture of you is attached"))
            assertFalse(prompt.contains("harbour story"))
        }
        assertEquals(0, runBlocking { pictures.turn() })
    }

    @Test
    fun `the background picture is never put in front of her and never told to her`() {
        stored(background("page", "who are you: the page with the harbour story"))

        // Shown: there is no picture of her, so there is nothing to show, whatever he asks.
        assertNull(pictureFor(config(), listOf(he("who are you"))))
        assertNull(pictureFor(config(), listOf(he("tell me the harbour story"))))
        assertFalse(chatPrompt().contains("harbour story"))
        assertFalse(chatPrompt().contains(PersonaPrompts.PICTURES_HEADING))

        // Told in words: not listed, and with nothing else to list there is no block at all.
        val told = chatPrompt(configure { encrypted(it) })
        assertFalse(told.contains(PersonaPrompts.PICTURES_HEADING))
        assertFalse(told.contains("harbour story"))
    }

    @Test
    fun `a picture whose file is gone costs her the picture, not the reply`() {
        stored(self("a", "black coat"))
        runBlocking { pictures.list() }
        File(File(File(context.filesDir, "persona"), "pictures"), "a.jpg").delete()

        assertNull(pictureFor(config(), listOf(he("morning"))))
        // Her prompt is built all the same, and claims no picture.
        assertFalse(chatPrompt().contains("A picture of you is attached"))
    }

    // ── Which reply is her first ─────────────────────────────────────────────────────

    @Test
    fun `a chat that opens with a command still has her first reply ahead of it`() {
        stored(self("a", "black coat"))
        // The app ran his command and she said what came of it. That line is not a reply.
        val rows = listOf(he("flashlight on"), app("Flashlight's on!"), she("lights on. happy"), he("hi"))

        val picture = pictureFor(config(), rows)

        assertNotNull(picture)
        assertEquals(base64Of("a"), picture!!.base64)
    }

    @Test
    fun `a run of commands does not make a later message her first reply again`() {
        stored(self("a", "black coat"))
        // She answered him once, then he gave the phone nine commands the app answered by itself.
        val commands = (1..9).flatMap { listOf(he("alarm at $it"), app("Alarm set for $it")) }
        val rows = listOf(he("morning"), she("mm")) + commands + he("thanks")
        // Her one reply is no longer among the rows her prompt is built from.
        assertFalse(PersonaPictureRules.holdsReplyOfHers(rows.takeLast(16)))

        assertNull(pictureFor(config(), rows))
        // That was found out from the whole chat, which is read once and only for this.
        assertEquals(1, wholeChatReads)
        assertEquals(0, runBlocking { pictures.turn() })

        // Where the newest rows already hold a reply of hers, nothing more is read.
        assertNull(pictureFor(config(), listOf(he("morning"), she("mm"), he("the bees swarmed"))))
        assertEquals(0, wholeChatReads)

        // A chat of commands alone, however long, still has her first reply ahead of it.
        assertNotNull(pictureFor(config(), commands + he("thanks")))
    }

    @Test
    fun `only the message she is answering is read for what he is talking about`() {
        stored(self("a", "black coat"))
        val before = listOf(he("morning"), she("mm"), he("take a photo of the receipt"), app("Photo saved to the gallery"))

        // His command to the phone said "photo". His message to her does not.
        assertNull(pictureFor(config(), before + he("thanks")))
        // When he does talk about her picture, she is shown one.
        assertNotNull(pictureFor(config(), before + he("thanks. nice photo of you by the way")))
    }

    // ── Told in words whenever no picture is in front of her ─────────────────────────

    @Test
    fun `where her model reads images she is still told what is on her pictures in every reply that carries none`() {
        stored(self("a", "black coat, fur collar"), background("page", "the page with the harbour story"), self("c", "nails, gold tips"))
        val list = PersonaPrompts.PICTURES_HEADING + "\n- black coat, fur collar\n- nails, gold tips\n\n" +
            PersonaPrompts.APP_FACTS_HEADING

        // A later reply about something else: no picture goes with it, so the words do.
        assertNull(pictureFor(config(), listOf(he("morning"), she("mm"), he("is that the fur collar one"))))
        assertTrue(chatPrompt().contains(list))
        // The same next to a screenshot of his screen.
        val withScreenshot = runBlocking {
            engine.chatSystemPrompt(config(), "", emptyList(), screenshotAttached = true)
        }
        assertTrue(withScreenshot.contains(list))
        assertTrue(withScreenshot.contains("- A screenshot of his screen is attached to his last message."))

        // With her picture in front of her the list would be untrue ("you cannot see them"), and is left out.
        val shown = chatPrompt(ownPicture = OwnPicture(base64Of("a"), "black coat, fur collar"))
        assertFalse(shown.contains(PersonaPrompts.PICTURES_HEADING))
        assertTrue(shown.contains("A picture of you is attached"))
        assertFalse(shown.contains("harbour story"))
    }

    // ── A model that will not take her picture ───────────────────────────────────────

    private fun failing(failure: Throwable): Flow<String> = flow { throw failure }

    private fun rejected(): LLMException = LLMErrorMapper.requestInvalid(custom, "her-vision-model")

    @Test
    fun `a model that will not take her picture costs her the picture, not the reply`() {
        stored(self("a", "black coat, fur collar"))
        val config = config()
        assertFalse(engine.pictureRefused(config))
        var secondTries = 0

        val said = runBlocking {
            engine.orWithoutPicture(config, failing(rejected())) {
                secondTries++
                flowOf("mm", ". morning")
            }.toList()
        }

        assertEquals(listOf("mm", ". morning"), said)
        assertEquals(1, secondTries)

        // The model is remembered: her next replies do not each begin with a request that fails.
        assertTrue(engine.pictureRefused(config))
        assertNull(pictureFor(config, listOf(he("morning"))))
        assertNull(pictureFor(config, listOf(he("hi"), she("mm"), he("what are you wearing"))))
        assertEquals(0, runBlocking { pictures.turn() })
        // And she is told in words what is on her pictures instead.
        assertTrue(chatPrompt(config).contains(PersonaPrompts.PICTURES_HEADING + "\n- black coat, fur collar\n"))

        // It is that model which is remembered, not her: on another one she is shown herself again.
        val otherModel = config.copy(personaChatModel = "another-vision-model")
        assertFalse(engine.pictureRefused(otherModel))
        assertNotNull(pictureFor(otherModel, listOf(he("morning"))))
        val otherAddress = config.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"))
        assertFalse(engine.pictureRefused(otherAddress))
    }

    @Test
    fun `a picture he has her look at by hand, and that is read, ends it`() {
        stored(self("a", "black coat"))
        runBlocking { engine.orWithoutPicture(config(), failing(rejected())) { flowOf("mm") }.toList() }
        assertTrue(engine.pictureRefused(config()))

        // A look that fails changes nothing.
        server.enqueue(MockResponse.Builder().code(400).body("""{"error":{"message":"no image input"}}""").build())
        assertEquals(PictureReading.Reason.CALL_FAILED, (runBlocking { engine.describeOwnPicture("aGVy") } as PictureReading.Failed).reason)
        assertTrue(engine.pictureRefused(config()))

        // A look that comes back read shows that her model takes pictures after all.
        server.enqueue(reply("black coat. me"))
        assertEquals(PictureReading.Read("black coat. me"), runBlocking { engine.describeOwnPicture("aGVy") })
        assertFalse(engine.pictureRefused(config()))
        assertNotNull(pictureFor(config(), listOf(he("morning"))))
    }

    @Test
    fun `every failure a picture can be the reason for gets the second try`() {
        val failures = listOf(
            rejected(),
            LLMException(LLMError.ModelUnavailable, custom, "her-vision-model", status = 404),
            LLMException(LLMError.ServerError, custom, "her-vision-model", status = 500, retryable = true),
            LLMException(LLMError.Unknown, custom, "her-vision-model")
        )
        for (failure in failures) {
            val said = runBlocking { engine.orWithoutPicture(config(), failing(failure)) { flowOf("mm") }.toList() }
            assertEquals(failure.error.code, listOf("mm"), said)
        }
        // An empty or unreadable answer says nothing about the picture: her reply is not asked again without it.
        var askedAgain = false
        val empty = LLMErrorMapper.malformed(custom, "her-vision-model", transient = true)
        val thrown = runCatching {
            runBlocking { engine.orWithoutPicture(config(), failing(empty)) { askedAgain = true; flowOf("mm") }.toList() }
        }.exceptionOrNull()
        assertEquals(LLMError.MalformedResponse, (thrown as? LLMException)?.error)
        assertFalse(askedAgain)
    }

    @Test
    fun `a server that broke, an empty reply or a refusal of her words does not switch her pictures off`() {
        stored(self("a", "black coat, fur collar"))
        val config = config()
        val saysNothingAboutThePicture = listOf(
            // The server was loading, or something upstream of it hiccuped.
            LLMException(LLMError.ServerError, custom, "her-vision-model", status = 503, retryable = true),
            // The model opened with a refusal of the words.
            LLMErrorMapper.providerRefused(custom, "her-vision-model"),
            LLMException(LLMError.Unknown, custom, "her-vision-model")
        )
        for (failure in saysNothingAboutThePicture) {
            val said = runBlocking { engine.orWithoutPicture(config, failing(failure)) { flowOf("mm", ". morning") }.toList() }

            // She still gets her reply out of the second try.
            assertEquals(failure.error.code, listOf("mm", ". morning"), said)
            // But nothing was learned about the picture: the next reply that carries one is sent it.
            assertFalse(failure.error.code, engine.pictureRefused(config))
            assertNotNull(failure.error.code, pictureFor(config, listOf(he("morning"))))
            assertNotNull(failure.error.code, pictureFor(config, listOf(he("hi"), she("mm"), he("what are you wearing"))))
        }
        // A model that has no such thing as an image input says so for the request, and is remembered.
        val noSuchModel = LLMException(LLMError.ModelUnavailable, custom, "her-vision-model", status = 404)
        runBlocking { engine.orWithoutPicture(config, failing(noSuchModel)) { flowOf("mm") }.toList() }
        assertTrue(engine.pictureRefused(config))
    }

    @Test
    fun `nothing is sent a second time when the picture cannot be why it failed`() {
        val notThePicture = listOf(
            // Refused on the phone: nothing was sent, and nothing must be.
            LLMErrorMapper.privateRouteRequired(custom, "her-vision-model"),
            LLMErrorMapper.plainHttpRefused(custom, "her-vision-model"),
            LLMErrorMapper.authMissing(custom, "her-vision-model"),
            LLMException(LLMError.AuthInvalid, custom, "her-vision-model", status = 401),
            LLMException(LLMError.RateLimited, custom, "her-vision-model", status = 429, retryable = true),
            LLMException(LLMError.QuotaExhausted, custom, "her-vision-model", status = 402),
            LLMErrorMapper.fromThrowable(custom, "her-vision-model", java.net.SocketTimeoutException("timeout")),
            // Not a provider's answer at all.
            IllegalStateException("anything else")
        )
        for (failure in notThePicture) {
            var secondTries = 0
            val thrown = runCatching {
                runBlocking {
                    engine.orWithoutPicture(config(), failing(failure)) {
                        secondTries++
                        flowOf("mm")
                    }.toList()
                }
            }.exceptionOrNull()
            assertSame(failure.toString(), failure, thrown)
            assertEquals(failure.toString(), 0, secondTries)
        }
        assertFalse(engine.pictureRefused(config()))
    }

    @Test
    fun `a reply that broke off after she had begun is not asked for again`() {
        var secondTries = 0
        val heard = mutableListOf<String>()
        val failure = rejected()

        val thrown = runCatching {
            runBlocking {
                engine.orWithoutPicture(config(), flow { emit("mm. "); throw failure }) {
                    secondTries++
                    flowOf("again")
                }.collect { heard += it }
            }
        }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(listOf("mm. "), heard)
        assertEquals(0, secondTries)
        assertFalse(engine.pictureRefused(config()))
    }

    @Test
    fun `when the second try fails too its failure is passed on and nothing is remembered`() {
        val second = LLMException(LLMError.ServerError, custom, "her-vision-model", status = 503, retryable = true)

        val thrown = runCatching {
            runBlocking { engine.orWithoutPicture(config(), failing(rejected())) { failing(second) }.toList() }
        }.exceptionOrNull()

        assertSame(second, thrown)
        // It was not the picture, or not only: she is sent one again next time.
        assertFalse(engine.pictureRefused(config()))
    }

    @Test
    fun `a reply that comes through with her picture is passed on untouched`() {
        var secondTries = 0

        val said = runBlocking {
            engine.orWithoutPicture(config(), flowOf("thats ", "me")) {
                secondTries++
                flowOf("no")
            }.toList()
        }

        assertEquals(listOf("thats ", "me"), said)
        assertEquals(0, secondTries)
        assertFalse(engine.pictureRefused(config()))
    }

    @Test
    fun `a failure of the app's own while it stores her words is not taken for the model's`() {
        var secondTries = 0
        val storing = LLMErrorMapper.requestInvalid(custom, "her-vision-model")

        // An empty first piece, so that she has not yet said anything when the failure comes:
        // only where it came from tells it apart from a model turning the picture down.
        val thrown = runCatching {
            runBlocking {
                engine.orWithoutPicture(config(), flowOf("", "mm")) {
                    secondTries++
                    flowOf("again")
                }.collect { throw storing }
            }
        }.exceptionOrNull()

        assertSame(storing, thrown)
        assertEquals(0, secondTries)
    }

    @Test
    fun `the model her replies go to is told apart by provider, model and address`() {
        val base = config()
        val key = PersonaEngine.chatModelKey(base)
        assertTrue(key.contains(custom))
        assertTrue(key.contains("her-vision-model"))
        assertTrue(key.contains(endpoint))
        // Settings that do not change where her replies go do not change it.
        assertEquals(key, PersonaEngine.chatModelKey(base.copy(privateMode = true, personaLibraryChars = 4000)))
        assertEquals(key, PersonaEngine.chatModelKey(base.copy(personaChatModel = "  ")))
        for (other in listOf(
            base.copy(personaChatModel = "another-model"),
            base.copy(selectedModels = mapOf(custom to "another-model")),
            base.copy(customEndpoints = mapOf(custom to "https://api.example.com/v1")),
            base.copy(personaChatProvider = "OpenAI")
        )) {
            assertFalse(key == PersonaEngine.chatModelKey(other))
        }
    }

    // ── Off the main thread ──────────────────────────────────────────────────────────

    @Test
    fun `a look started from the screen reads his name off the main thread`() {
        server.enqueue(reply("red hair down. gold hoops"))
        val readsBefore = profile.readCount
        // Robolectric runs a test on the main thread, which is where the screen calls from.
        assertSame(android.os.Looper.getMainLooper(), android.os.Looper.myLooper())

        val reading = runBlocking { engine.describeOwnPicture("aGVyLXBpY3R1cmVz") }

        assertEquals(PictureReading.Read("red hair down. gold hoops"), reading)
        assertTrue(profile.readCount > readsBefore)
        assertEquals(0, profile.readsOnMainThread)
        assertTrue(sentBody().contains("You are Yume. Sam built you."))
    }
}
