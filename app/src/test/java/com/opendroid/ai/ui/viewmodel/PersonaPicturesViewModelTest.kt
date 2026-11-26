package com.opendroid.ai.ui.viewmodel

import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.persona.PictureReading
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the screen with her pictures tells the owner in words. Kept on this phone is one
 * thing and shown to her model is another: the screen has to say truthfully where a
 * picture goes on the route her replies take, and why a button did nothing.
 */
class PersonaPicturesViewModelTest {

    private val custom = "Custom OpenAI Compatible"

    private val hosted = LLMConfig(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "some-vision-model"),
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1"),
        personaChatSeesImages = true
    )

    private fun says(config: LLMConfig) = PersonaPicturesViewModel.whereAPictureGoes(config)

    @Test
    fun `a hosted model's provider can see a picture she is shown, and the screen says so`() {
        val line = says(hosted)
        assertTrue(line, line.contains("is hosted"))
        assertTrue(line, line.contains("its provider can read what it is sent, the picture included"))
        // Private mode keeps his details back there, not her pictures: the line is the same.
        assertEquals(line, says(hosted.copy(privateMode = true)))
        assertEquals(line, says(hosted.copy(privateMode = false)))
    }

    @Test
    fun `on his own hardware the picture stays his`() {
        val ownNetwork = says(hosted.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1")))
        assertTrue(ownNetwork, ownNetwork.contains("on your own network"))
        assertTrue(ownNetwork, ownNetwork.contains("stays on your own machine"))
        assertFalse(ownNetwork, ownNetwork.contains("hosted"))

        // A model server running on the phone itself, behind the OpenAI-compatible provider.
        val onPhone = says(hosted.copy(customEndpoints = mapOf(custom to "http://127.0.0.1:8080/v1")))
        assertTrue(onPhone, onPhone.contains("on this phone"))
        assertTrue(onPhone, onPhone.contains("It does not leave the phone."))
    }

    @Test
    fun `a provider that cannot pass a picture on is named, and nothing is claimed to be sent`() {
        val inApp = says(LLMConfig(activeProvider = "On-Device AI", personaChatSeesImages = true))
        assertTrue(inApp, inApp.contains("(On-Device AI) cannot pass a picture on to its model"))
        assertTrue(inApp, inApp.contains("from the captions"))
        assertFalse(inApp, inApp.contains("It does not leave the phone."))

        // The Ollama provider carries pictures: a model on his own machine is said to stay his.
        val ollama = says(hosted.copy(personaChatProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434"))
        assertFalse(ollama, ollama.contains("cannot pass a picture on"))
    }

    @Test
    fun `where no picture is sent the screen says that she is told in words instead`() {
        val encrypted = says(hosted.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p"))
        assertTrue(encrypted, encrypted.contains("end to end encrypted"))
        assertTrue(encrypted, encrypted.contains("carries no pictures"))
        assertTrue(encrypted, encrypted.contains("from the captions"))

        val switchedOff = says(hosted.copy(personaChatSeesImages = false))
        assertTrue(switchedOff, switchedOff.contains("is not set to read images"))
        assertTrue(switchedOff, switchedOff.contains("\"Her model sees pictures\""))
        assertTrue(switchedOff, switchedOff.contains("from the captions"))
        assertFalse(switchedOff, switchedOff.contains("is sent to"))
    }

    @Test
    fun `a route his privacy setting refuses gets no picture, and the screen says that instead`() {
        val refused = says(hosted.copy(routePolicy = RoutePolicy.ENCRYPTED))
        assertTrue(refused, refused.contains("a route your privacy setting refuses"))
        assertTrue(refused, refused.contains("nothing is sent to it"))
        assertFalse(refused, refused.contains("is sent to the model"))

        // Own hardware only: an encrypted model is refused as well.
        val encryptedRefused = says(
            hosted.copy(routePolicy = RoutePolicy.OWN_HARDWARE, personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p")
        )
        assertTrue(encryptedRefused, encryptedRefused.contains("a route your privacy setting refuses"))
    }

    private fun why(config: LLMConfig) = PersonaPicturesViewModel.whyNoPicture(config)

    @Test
    fun `the reason under a disabled button is the one that holds for the settings as they are`() {
        // Sent pictures: there is no reason to give.
        assertEquals(null, why(hosted))

        // The encrypted route carries none, whatever the switch says.
        val encrypted = why(hosted.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p"))!!
        assertTrue(encrypted, encrypted.contains("end to end encrypted, and that route carries no pictures"))
        assertFalse(encrypted, encrypted.contains("Her model sees pictures"))

        // A vision model on his own machine with the switch off, as it is on a fresh
        // install: the route carries pictures, and nothing may say that it does not.
        val ownMachine = hosted.copy(
            customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"),
            personaChatSeesImages = false
        )
        val switchedOff = why(ownMachine)!!
        assertTrue(switchedOff, switchedOff.startsWith("\"Her model sees pictures\" under HER OWN SENSES in Settings is off"))
        assertTrue(switchedOff, switchedOff.contains("Switch it on if her model reads images"))
        assertFalse(switchedOff, switchedOff.contains("route"))
        assertFalse(switchedOff, switchedOff.contains("encrypted"))
        // Switched on, both buttons work and nothing is said.
        assertEquals(null, why(ownMachine.copy(personaChatSeesImages = true)))

        // A provider that hands its model text only is named.
        val inApp = why(LLMConfig(activeProvider = "On-Device AI", personaChatSeesImages = true))!!
        assertTrue(inApp, inApp.contains("(On-Device AI) cannot pass a picture on to its model"))
        assertFalse(inApp, inApp.contains("encrypted"))

        // Each tells him the one thing that is always open to him.
        for (reason in listOf(encrypted, switchedOff, inApp)) assertTrue(reason, reason.contains("ype the words yourself"))
    }

    @Test
    fun `it is given exactly when the buttons are off, and for the same reason the top of the screen gives`() {
        val configs = listOf(
            hosted,
            hosted.copy(personaChatSeesImages = false),
            hosted.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p"),
            hosted.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p", personaChatSeesImages = false),
            hosted.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1")),
            LLMConfig(activeProvider = "On-Device AI", personaChatSeesImages = true),
            LLMConfig()
        )
        for (config in configs) {
            val reason = why(config)
            // The buttons hang on the same question the engine asks before it attaches a picture.
            assertEquals(config.toString(), !PersonaEngine.imagesReachChatModel(config), reason != null)
            if (reason == null) continue
            val top = says(config)
            when {
                // A route his privacy setting refuses is named first up there: nothing at all is sent to it.
                top.contains("a route your privacy setting refuses") -> Unit
                reason.contains("end to end encrypted") -> assertTrue(top, top.contains("end to end encrypted"))
                reason.contains("is off") -> assertTrue(top, top.contains("\"Her model sees pictures\" under HER OWN SENSES in Settings is off"))
                else -> assertTrue(top, top.contains("cannot pass a picture on to its model"))
            }
        }
    }

    @Test
    fun `the line under a disabled button names the button and never blames a route it does not know to be the reason`() {
        val reason = why(hosted.copy(personaChatSeesImages = false))!!
        assertEquals("\"Let her look\" is off: $reason", PersonaPicturesViewModel.buttonIsOffLine("Let her look", reason))
        // Before the settings are read there is no reason to give, and none is made up.
        val unknown = PersonaPicturesViewModel.buttonIsOffLine("Read the picture into the text", "")
        assertEquals("\"Read the picture into the text\" is off: as things are set her model is sent no pictures.", unknown)
        assertFalse(unknown, unknown.contains("encrypted"))
    }

    @Test
    fun `what the screen says about the background picture is what the app does with it`() {
        val note = PersonaPicturesViewModel.BACKGROUND_NOTE
        // The picture itself is never read for her prompt.
        assertTrue(note, note.contains("is never shown to her"))
        assertTrue(note, note.contains("What lies under her awareness is the text in the box below, not the picture"))
        assertTrue(note, note.contains("the text from her files, until you save a wording of your own"))
        assertTrue(note, note.contains("Nothing of the picture is in it until you type it in, or press \"Read the picture into the text\" and then Save"))
        assertFalse(note, note.contains("What it says goes into her prompt"))
        // And what is not known to her is what was done to her, as the heading of that block says.
        assertTrue(note, note.contains("What that text says was done to her she cannot recall or talk about"))

        val added = PersonaPicturesViewModel.BACKGROUND_ADDED_LINE
        assertTrue(added, added.contains("She is never shown it"))
        assertTrue(added, added.contains("nothing of it is in her prompt until the text below says it"))
    }

    @Test
    fun `after she looked he is told where her words are and that the caption is still his`() {
        val over = PersonaPicturesViewModel.lookedLine(hadCaption = true)
        assertTrue(over, over.startsWith("She looked. What she said stands under the picture."))
        assertTrue(over, over.contains("It is not the caption yet: \"Keep what she said\" makes it the caption"))
        assertTrue(over, over.endsWith("until then the caption you have is unchanged."))

        val first = PersonaPicturesViewModel.lookedLine(hadCaption = false)
        assertTrue(first, first.endsWith("\"Keep what she said\" makes it the caption."))
        assertFalse(first, first.contains("the caption you have"))

        val cut = PersonaPicturesViewModel.lookedLine(hadCaption = false, cutOff = true)
        assertTrue(cut, cut.contains("cut short where her model reached its length limit"))
    }

    @Test
    fun `a look that came to nothing is told in one plain line that says nothing was changed`() {
        fun line(reason: PictureReading.Reason) =
            PersonaPicturesViewModel.failureLine(PictureReading.Failed(reason), "The caption is unchanged.")

        val lines = PictureReading.Reason.entries.associateWith(::line)
        for ((reason, text) in lines) {
            assertTrue("$reason: $text", text.endsWith(" The caption is unchanged."))
            assertFalse("$reason: $text", text.contains('\n'))
        }
        // Each reason reads differently, so he can tell them apart.
        assertEquals(lines.size, lines.values.toSet().size)
        assertTrue(lines.getValue(PictureReading.Reason.DECLINED).contains("declined to look"))
        assertTrue(lines.getValue(PictureReading.Reason.TOOK_TOO_LONG).contains("took too long"))
        assertTrue(lines.getValue(PictureReading.Reason.EMPTY).contains("sent nothing back"))
        assertTrue(lines.getValue(PictureReading.Reason.SHE_IS_OFF).contains("switched off"))
        assertTrue(lines.getValue(PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE).contains("Not sent"))
        // Without the settings at hand it blames neither a route nor a switch.
        assertFalse(lines.getValue(PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE).contains("encrypted"))
        // With them it gives the reason that holds.
        val switchedOff = PersonaPicturesViewModel.failureLine(
            PictureReading.Failed(PictureReading.Reason.NO_PICTURES_ON_THIS_ROUTE),
            "The caption is unchanged.",
            why(hosted.copy(personaChatSeesImages = false))
        )
        assertTrue(switchedOff, switchedOff.startsWith("Not sent: \"Her model sees pictures\" under HER OWN SENSES in Settings is off"))
        assertTrue(switchedOff, switchedOff.endsWith(" The caption is unchanged."))
    }

    @Test
    fun `a route his privacy setting refuses is named as that, with what to do about it`() {
        val refused = PictureReading.Failed(
            PictureReading.Reason.CALL_FAILED,
            LLMErrorMapper.privateRouteRequired("OpenAI", "gpt-4o")
        )

        val line = PersonaPicturesViewModel.failureLine(refused, "The text below is unchanged.")

        assertTrue(line, line.startsWith("Not sent: OpenAI could read it."))
        assertTrue(line, line.contains("Your privacy setting does not allow this model's route."))
        assertTrue(line, line.endsWith(" The text below is unchanged."))
    }

    @Test
    fun `once her model has turned a picture down the screen no longer says she is sent one`() {
        val line = PersonaPicturesViewModel.whereAPictureGoes(hosted, refusedByHerModel = true)
        assertTrue(line, line.contains("would not take the last picture of her it was sent"))
        assertTrue(line, line.contains("wrote that reply without it"))
        assertTrue(line, line.contains("she is told in words what is on them, from the captions"))
        // What he can do about it, either way.
        assertTrue(line, line.contains("\"Her model sees pictures\""))
        assertTrue(line, line.contains("\"Let her look\""))
        assertFalse(line, line.contains("When she is shown a picture of herself"))
        // The same on his own hardware: it is about the model, not about who can read it.
        val ownNetwork = hosted.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"))
        assertEquals(line, PersonaPicturesViewModel.whereAPictureGoes(ownNetwork, refusedByHerModel = true))
        // Without it the line is the one about the route, as before.
        assertEquals(says(hosted), PersonaPicturesViewModel.whereAPictureGoes(hosted, refusedByHerModel = false))

        // Where no picture is sent anyway, that reason comes first: it is the one that holds.
        val encrypted = hosted.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p")
        assertEquals(says(encrypted), PersonaPicturesViewModel.whereAPictureGoes(encrypted, refusedByHerModel = true))
        val switchedOff = hosted.copy(personaChatSeesImages = false)
        assertEquals(says(switchedOff), PersonaPicturesViewModel.whereAPictureGoes(switchedOff, refusedByHerModel = true))
    }

    @Test
    fun `the line after Save says whether the text reaches her, which hangs on the switch`() {
        fun saved(ownWording: Boolean, herFilesHaveText: Boolean = true, inHerPrompt: Boolean) =
            PersonaPicturesViewModel.savedLine(ownWording, herFilesHaveText, inHerPrompt)

        assertEquals(
            "Saved. This is what lies under her awareness from her next reply on.",
            saved(ownWording = true, inHerPrompt = true)
        )
        val off = saved(ownWording = true, inHerPrompt = false)
        assertEquals(
            "Saved. It is left out of her prompt while \"Keep this under her awareness in every reply\" is off.",
            off
        )
        // With the switch off nothing may claim that the text lies under her awareness or applies.
        assertFalse(off, off.contains("lies under her awareness"))

        // An empty text is not a wording: saving it removes his.
        assertEquals(
            "An empty text was saved. Your wording is removed. The text from her files applies again.",
            saved(ownWording = false, inHerPrompt = true)
        )
        val emptyAndOff = saved(ownWording = false, inHerPrompt = false)
        assertTrue(emptyAndOff, emptyAndOff.contains("is the one kept"))
        assertTrue(emptyAndOff, emptyAndOff.contains("is off"))
        assertFalse(emptyAndOff, emptyAndOff.contains("applies again"))
        val nothingLeft = saved(ownWording = false, herFilesHaveText = false, inHerPrompt = true)
        assertTrue(nothingLeft, nothingLeft.contains("nothing lies under her awareness"))
    }

    @Test
    fun `the line after going back to the text from her files says the same true thing`() {
        assertEquals(
            "Your wording is removed. The text from her files applies again.",
            PersonaPicturesViewModel.removedLine(herFilesHaveText = true, inHerPrompt = true)
        )
        val off = PersonaPicturesViewModel.removedLine(herFilesHaveText = true, inHerPrompt = false)
        assertTrue(off, off.startsWith("Your wording is removed. The text from her files is the one kept."))
        assertTrue(off, off.contains("is off"))
        assertFalse(off, off.contains("applies again"))
        // A build without such a text has nothing under her awareness, whatever the switch says.
        for (inHerPrompt in listOf(true, false)) {
            val none = PersonaPicturesViewModel.removedLine(herFilesHaveText = false, inHerPrompt = inHerPrompt)
            assertTrue(none, none.contains("nothing lies under her awareness"))
        }
    }

    @Test
    fun `after a reading he is told that what he had typed can be brought back`() {
        val overTyping = PersonaPicturesViewModel.readLine(replacedUnsavedTyping = true)
        assertTrue(overTyping, overTyping.contains("nothing is saved until you press Save"))
        assertTrue(overTyping, overTyping.contains("What you had typed is not lost"))
        assertTrue(overTyping, overTyping.contains("\"Undo the reading\""))

        val overSaved = PersonaPicturesViewModel.readLine(replacedUnsavedTyping = false)
        assertTrue(overSaved, overSaved.contains("\"Undo the reading\" puts back what the box held before"))
        assertFalse(overSaved, overSaved.contains("What you had typed"))
        assertTrue(overSaved, overSaved.startsWith("Read into the box below. Check it"))
    }

    @Test
    fun `a page the model did not get to the end of is not handed over as the whole page`() {
        val cut = PersonaPicturesViewModel.readLine(replacedUnsavedTyping = false, cutOff = true)
        assertTrue(cut, cut.startsWith("Read into the box below, but not to the end:"))
        assertTrue(cut, cut.contains("the model stopped at its length limit, so the page says more than the box does"))
        assertTrue(cut, cut.contains("Type in what is missing."))
        // The rest of the line is what it always is.
        assertTrue(cut, cut.contains("nothing is saved until you press Save"))
        assertTrue(cut, cut.contains("\"Undo the reading\""))
        assertFalse(PersonaPicturesViewModel.readLine(replacedUnsavedTyping = true).contains("length limit"))
    }

    @Test
    fun `before the screen is left he is told what would be lost, one sentence for each thing`() {
        fun line(underText: Boolean = false, captions: Int = 0, herWords: Int = 0, working: Boolean = false) =
            PersonaPicturesViewModel.leavingLine(PersonaPicturesViewModel.Unsaved(underText, captions, herWords, working))

        assertEquals("The text under her awareness has changes that are not saved.", line(underText = true))
        assertEquals("A caption you changed is not saved.", line(captions = 1))
        assertEquals("3 captions you changed are not saved.", line(captions = 3))
        assertEquals("What she said about a picture is not kept yet, and is let go when you leave.", line(herWords = 1))
        assertTrue(line(herWords = 2).startsWith("What she said about 2 pictures is not kept yet"))
        assertTrue(line(working = true).contains("Its answer is thrown away when you leave."))
        // Several things are said one after the other, and nothing is said that is not so.
        val both = line(underText = true, captions = 1)
        assertEquals("The text under her awareness has changes that are not saved. A caption you changed is not saved.", both)
        assertFalse(both, both.contains("What she said"))
        assertEquals("", line())
    }

    @Test
    fun `only what he typed is offered to be saved on the way out`() {
        val nothing = PersonaPicturesViewModel.Unsaved(underText = false, captions = 0, herWords = 0, working = false)
        assertTrue(nothing.nothing)
        assertFalse(nothing.hisTyping)
        // Her words are not his typing: leaving lets go of them, and Save is not offered for them.
        val herWordsOnly = nothing.copy(herWords = 1)
        assertFalse(herWordsOnly.nothing)
        assertFalse(herWordsOnly.hisTyping)
        assertFalse(nothing.copy(working = true).nothing)
        assertTrue(nothing.copy(captions = 1).hisTyping)
        assertTrue(nothing.copy(underText = true).hisTyping)
    }

    @Test
    fun `the question before a picture is removed says what goes and what stays`() {
        val picture = PersonaPicturesViewModel.REMOVE_PICTURE_QUESTION
        assertTrue(picture, picture.contains("The copy in the app's storage is deleted, and its caption goes with it"))
        assertTrue(picture, picture.contains("Your original is not touched"))
        val background = PersonaPicturesViewModel.REMOVE_BACKGROUND_QUESTION
        assertTrue(background, background.contains("The copy in the app's storage is deleted"))
        // The text in the box is not made from the picture and does not go with it.
        assertTrue(background, background.contains("The text under her awareness stays as it is"))
    }

    @Test
    fun `a text that could not be written is said to be still in the box`() {
        val notSaved = PersonaPicturesViewModel.NOT_SAVED_LINE
        assertTrue(notSaved, notSaved.contains("could not be saved"))
        assertTrue(notSaved, notSaved.contains("It is still in the box"))
        assertFalse(notSaved, notSaved.contains("lies under her awareness"))
        val notRemoved = PersonaPicturesViewModel.NOT_REMOVED_LINE
        assertTrue(notRemoved, notRemoved.contains("could not be removed"))
        assertTrue(notRemoved, notRemoved.contains("it still applies"))
    }

    @Test
    fun `white space he adds to a caption is not a change to save`() {
        val stored = "nails,\ngold tips"
        for (same in listOf(stored, "nails,\ngold tips ", " nails,\ngold tips", "nails,\ngold tips\n", "nails,\n\ngold tips\n\n", "nails,  \n  gold tips")) {
            assertFalse(same, PersonaPicturesViewModel.captionChanged(same, stored))
        }
        for (other in listOf("nails, gold tips", "nails,\ngold tips!", "", "Nails,\ngold tips")) {
            assertTrue(other, PersonaPicturesViewModel.captionChanged(other, stored))
        }
        // No caption yet, and only white space typed: nothing to save.
        assertFalse(PersonaPicturesViewModel.captionChanged("  \n", ""))
        assertTrue(PersonaPicturesViewModel.captionChanged("x", ""))
    }
}
