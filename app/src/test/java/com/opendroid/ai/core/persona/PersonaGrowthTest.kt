package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * She grows. Her past stays as her files tell it; who she is now is where she started,
 * and her own notes are newer than any page. She changes them herself, in her notebook
 * and in her own time, from what is said and from what she does and makes. She gets
 * older, and is never younger than she is.
 */
class PersonaGrowthTest {

    private val tokyo = TimeZone.getTimeZone("Asia/Tokyo")

    private fun at(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance(tokyo).apply { clear(); set(year, month - 1, day, 12, 0) }.timeInMillis

    @Test
    fun `her notes hold over her card and files for who she is now, and the past does not move`() {
        val rule = PersonaPrompts.NOTES_OVER_FILES
        assertTrue(rule.contains("You are not frozen"))
        assertTrue(rule.contains("your note holds"))
        // 1.0.16: the core of her card is her base; details shift slowly, in a human way, and the past stays what happened.
        assertTrue(rule.contains("What happened to you stays as your files tell it, even where you remember it differently now."))
        assertTrue(rule.contains("The core of your card stays your base, written there and never rewritten"))
        assertTrue(rule.contains("a memory goes fuzzy or comes back told a little differently, a taste turns, a habit fades"))
        assertTrue(rule.contains("never younger than your age"))
        val prompt = PersonaPrompts.chatSystemPrompt(
            card = "card", ownerName = "Sam", autoModeLabel = "OFF", relevantContext = "", notes = "",
            deviceActivity = emptyList(), screenshotAttached = false, ageNow = 20
        )
        assertTrue(prompt.contains("- $rule"))
        assertTrue(prompt.contains("You are 20 today (born 19 august 2007)."))
        // Her pages say what they are: her past, and where she started.
        assertTrue(PersonaPrompts.LIBRARY_HEADING.contains("who you are in them is where you started"))
        assertTrue(PersonaPrompts.UNDER_HEADING.contains("as your card has them to begin with, and as your own notes have them where you have changed"))
        // The notebook pass is told so too, and no longer that her look and who she is do not move.
        val pass = PersonaPrompts.REFLECTION_SYSTEM_PROMPT
        assertFalse(pass.contains("your age, your look, your ring, who you are"))
        assertTrue(pass.contains("Your age, your ring and what happened to you do not move: no note changes them. Who you are now can change, and it is you who changes it"))
        assertTrue(pass.contains("Longing for the girl before"))
    }

    @Test
    fun `she gets older on her birthday and is never younger than the 19 her files were written at`() {
        assertEquals(19, PersonaAge.on(at(2026, 11, 17), tokyo))
        assertEquals(19, PersonaAge.on(at(2027, 8, 18), tokyo))
        assertEquals(20, PersonaAge.on(at(2027, 8, 19), tokyo))
        assertEquals(21, PersonaAge.on(at(2028, 12, 1), tokyo))
        assertEquals(19, PersonaAge.on(at(2020, 1, 1), tokyo))
        // A picture of her is of her age.
        assertTrue(PicturePrompts.edit("on a curb", age = 20).startsWith("She is an adult woman, 20 years old"))
        assertTrue(PicturePrompts.edit("on a curb", age = 12).startsWith("She is an adult woman, 19 years old"))
        assertTrue(PicturePrompts.generate(PictureModels.WAI, "on a curb", age = 20).startsWith("adult woman, 20 years old"))
        assertTrue(PicturePrompts.generate(PictureModels.WAI, "on a curb", age = 12).startsWith("adult woman, 19 years old"))
    }

    @Test
    fun `who she is now is always on the page she can change it on, with its key and its age`() {
        val notes = (1..30).map { Note(Kind.THREAD, "thread-$it", "a long thread about something going on ".repeat(8) + "| open") } +
            Note(Kind.ME, "hair", "i dyed my hair black, red got boring") +
            Note(Kind.OPINION, "rain", "rain is fine actually")
        val times = PersonaNotes.Times(mapOf("yume.me.hair" to 0L), nowMillis = 3 * 24 * 60 * 60_000L)
        val review = PersonaNotes.review(notes, maxChars = 2000, times = times)
        assertTrue(review.text.lines().first().startsWith("me | hair | i dyed my hair black"))
        assertTrue(review.text.contains("(written 3 days ago)"))
        assertTrue("yume.me.hair" in review.shownKeys && "yume.opinion.rain" in review.shownKeys)

        val keyed = PersonaNotes.renderKeyed(notes, maxChars = 2000)
        assertTrue(keyed.text.contains("- me | hair | i dyed my hair black, red got boring"))
        assertTrue(keyed.text.contains("Who you are now (your own call, newer than your files; you change it when you change):"))
        assertTrue("yume.me.hair" in keyed.shownKeys)
        // A line under a key she was shown replaces that note; under any other it goes beside.
        val changed = PersonaNotes.besideUnseen(
            listOf(Note(Kind.ME, "hair", "back to red, black was a phase")), notes, leftOut = null, shownKeys = keyed.shownKeys
        )
        assertEquals(listOf(Note(Kind.ME, "hair", "back to red, black was a phase")), changed)
    }

    @Test
    fun `her own time lets her look at herself and change her mind, and keeps the past as it was`() {
        val engine = File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        assertTrue(engine.contains("inOwnTime = true, nowMillis = nowMillis, shownNotes = { shownKeys = it }"))
        assertTrue(engine.contains("val placed = PersonaNotes.besideUnseen(moment.notes, memory.notes(), unseen, shownKeys = shownKeys)\n                    memory.apply(placed)"))
        val block = File("src/main/java/com/opendroid/ai/core/persona/PersonaOwnTime.kt").readText()
        assertTrue(block.contains("a note line under the key of a note shown above replaces that note: that is how you change your mind."))
        assertTrue(block.contains("what happened to you stays as it happened: a note changes who you are now, never what was."))
    }

    @Test
    fun `her notebook learns from what she did and made, not only from what was said`() {
        val command = ChatMessage("c", "Yume's own command: \"play usseewa loud\"", Sender.AGENT, modelBadge = PersonaActions.COMMAND_BADGE)
        val act = PersonaNotebookTalk.asHerOwnAct(command)!!
        assertEquals(PersonaNotebookTalk.DID_LABEL + "play usseewa loud", act.text)
        assertTrue(PersonaPrompts.isHers(act))
        // Where a host could read the pass, a command of hers can name someone of his, and stays out.
        assertNull(PersonaNotebookTalk.asHerOwnAct(command, commands = false))
        // The row as the chat writes it now is read the same way.
        val written = ChatMessage("c2", PersonaActions.commandRecord(PersonaPrompts.BADGE, "play usseewa loud"), Sender.AGENT, modelBadge = PersonaActions.COMMAND_BADGE)
        assertEquals(PersonaNotebookTalk.DID_LABEL + "play usseewa loud", PersonaNotebookTalk.asHerOwnAct(written)!!.text)

        val made = ChatMessage("p", "Done: alarm.\n${PersonaSelfPictures.MADE_PREFIX}ab12-cd): on the rooftop, boots on the rail", Sender.AGENT, modelBadge = "System")
        assertEquals(PersonaNotebookTalk.MADE_LABEL + "on the rooftop, boots on the rail", PersonaNotebookTalk.asHerOwnAct(made, commands = false)!!.text)

        // Words that may be someone else's, his rows and the app's other rows are not her acts.
        assertNull(PersonaNotebookTalk.asHerOwnAct(command.copy(modelBadge = PersonaActions.BORROWED_BADGE)))
        assertNull(PersonaNotebookTalk.asHerOwnAct(ChatMessage("s", "Message sent to Bob!", Sender.AGENT, modelBadge = "System")))
        assertNull(PersonaNotebookTalk.asHerOwnAct(ChatMessage("u", "Yume's own command: \"x\"", Sender.USER, modelBadge = PersonaActions.COMMAND_BADGE)))

        val shaped = PersonaNotebookTalk.shaped(
            listOf(ChatMessage("h", "pick something to play", Sender.USER, modelBadge = PersonaPrompts.OWNER_COMMAND_BADGE), command),
            heldBack = false
        )
        assertTrue(shaped.any { it.text.contains(PersonaNotebookTalk.DID_LABEL + "play usseewa loud") })
        assertTrue(PersonaPrompts.REFLECTION_SYSTEM_PROMPT.contains(PersonaNotebookTalk.DID_LABEL.trim()))
    }

    @Test
    fun `the pictures she makes follow her look as she has noted it, and nothing of his`() {
        val notes = listOf(
            Note(Kind.ME, "hair", "i dyed my hair black, red got boring"),
            Note(Kind.ME, "with-him", "he likes my hair long"),
            Note(Kind.ME, "rain", "rain is fine actually"),
            Note(Kind.ME, "nails", "street story: nails done at a salon in shibuya"),
            Note(Kind.OPINION, "boots", "my boots look better scuffed")
        )
        assertEquals("i dyed my hair black, red got boring", PersonaSelfPictures.lookNow(notes, "Sam"))
        val prompt = PicturePrompts.edit("on a curb", lookNow = "i dyed my hair black")
        assertTrue(prompt.contains("Her look now, in her own words: i dyed my hair black."))
        // Drawn new, her own words about her hair take the place of the red of her files.
        val drawn = PicturePrompts.generate(PictureModels.WAI, "on a curb", lookNow = "i dyed my hair black")
        assertTrue(drawn.contains("(i dyed my hair black)"))
        assertFalse(drawn.contains("red hair"))
        assertTrue(PicturePrompts.generate(PictureModels.WAI, "on a curb").contains("red hair"))
        val photo = PicturePrompts.generate(PictureModels.LUSTIFY_V8, "on a curb", lookNow = "i dyed my hair black")
        assertTrue(photo.contains("Her look now, in her own words: i dyed my hair black."))
        assertFalse(photo.contains("vivid red hair"))
    }

    @Test
    fun `her files say where she started, and that she grows from there`() {
        val files = File("src/main/assets/persona/library").listFiles().orEmpty()
        if (files.isEmpty()) return
        val card = File("src/main/assets/persona/card.md").readText()
        assertTrue(card.contains("they are newer than this page and your files, so where they say who you are now differs, they hold. You grow."))
        val index = File("src/main/assets/persona/library_index.txt").readText()
        assertTrue(index.contains("Where your own notes say you look different now, your notes hold."))
    }
}
