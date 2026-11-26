package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaThoughts.Thought
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lines of a reply she keeps to herself. They are taken out before anything else
 * looks at the reply, so what is shown, spoken, stored and run is the reply without them.
 */
class PersonaThoughtLinesTest {

    @Test
    fun `a line that starts with the marker is a thought, and the rest of the reply stays as it was written`() {
        val split = PersonaThoughtLines.split("fine. it is set\n<< he always forgets the hive log\nwhat else")
        assertEquals("fine. it is set\nwhat else", split.text)
        assertEquals("he always forgets the hive log", split.thoughts)
        assertTrue(split.marked)

        // Several thoughts are kept in order, one per line.
        val two = PersonaThoughtLines.split("<< one\nsaid\n  <<two\n<<< three")
        assertEquals("said", two.text)
        assertEquals("one\ntwo\nthree", two.thoughts)
        // A marker closed the way it was opened loses that as well.
        assertEquals("kept", PersonaThoughtLines.split("<< kept >>").thoughts)
    }

    @Test
    fun `a reply without the marker is handed back untouched`() {
        for (reply in listOf("", "mm", "  two\n\nlines  ", "3 < 4 and 5 > 2", "a << b is a shift", "he said <<what>>", "<3 you")) {
            val split = PersonaThoughtLines.split(reply)
            assertEquals(reply, split.text)
            assertEquals("", split.thoughts)
            assertFalse(reply, split.marked)
        }
    }

    @Test
    fun `a reply that is only thoughts leaves nothing to say, and a bare marker is still a thought line`() {
        val only = PersonaThoughtLines.split("<< not answering that\n<< he can wait")
        assertEquals("", only.text.trim())
        assertEquals("not answering that\nhe can wait", only.thoughts)
        assertTrue(only.marked)

        val bare = PersonaThoughtLines.split("<<")
        assertEquals("", bare.text.trim())
        assertEquals("", bare.thoughts)
        // Nothing to keep, and still her choosing to say nothing rather than a reply that failed.
        assertTrue(bare.marked)
    }

    @Test
    fun `a command line that was last is still last once the thoughts are out`() {
        val reply = "on it\n>> flashlight on\n<< he never says please"
        val heard = PersonaThoughtLines.split(reply)
        assertEquals("flashlight on", PersonaActions.split(heard.text).command)
        assertEquals("on it", PersonaActions.split(heard.text).text)
        // With the thought still in, the command would not have been the last line.
        assertEquals(null, PersonaActions.split(reply).command)
        // A thought is never listed as a command that was not run.
        assertEquals(emptyList<PersonaActionRows.Unrun>(), PersonaActionRows.unrunCommands(heard.text))
        // And a command inside a thought is a thought: nothing of it is handed on.
        val inside = PersonaThoughtLines.split("mm\n<< i could just >> text nene: he is asleep")
        assertEquals("mm", inside.text)
        assertEquals(null, PersonaActions.split(inside.text).command)
    }

    @Test
    fun `while a reply streams the bubble never shows a thought, however much of it has arrived`() {
        val reply = "fine. *rolls eyes*\n<< he keeps bees. i like that and will not say it\nwatch this\n<< and the harbour\n>> flashlight on"
        // Every prefix of the reply, the way the chunks arrive.
        for (end in 1..reply.length) {
            val soFar = reply.substring(0, end)
            val shown = PersonaActionRows.shownSoFar(soFar)
            assertFalse("after $end chars: $shown", shown.contains("<"))
            assertFalse("after $end chars: $shown", shown.contains(">"))
            for (hers in listOf("bees", "like", "harbour", "flashlight")) {
                assertFalse("after $end chars: $shown", shown.contains(hers))
            }
        }
        assertEquals("fine. *rolls eyes*\nwatch this", PersonaActionRows.shownSoFar(reply))
        // What is shown of the whole reply is what is stored of it.
        assertEquals(
            PersonaPrompts.cleanReply(PersonaActions.split(PersonaThoughtLines.split(reply).text).text),
            PersonaActionRows.shownSoFar(reply)
        )
    }

    @Test
    fun `half a marker alone on the last line is not shown, and a bracket that is her text is`() {
        // All that has arrived of a thought, or of a reply that is nothing else.
        for (soFar in listOf("<", " <", "<<", "<< ", "<< not ans", "<< not answering\n", "<< one\n<", "mm\n<")) {
            val shown = PersonaActionRows.shownSoFar(soFar)
            assertFalse(soFar, shown.contains("<"))
            assertFalse(soFar, shown.contains("not"))
        }
        assertEquals("mm", PersonaActionRows.shownSoFar("mm\n<"))
        assertEquals("", PersonaActionRows.shownSoFar("<< not answering that"))
        // Her own angle brackets, inside a line or opening one that goes on, stay.
        assertEquals("3 < 4. obviously", PersonaActionRows.shownSoFar("3 < 4. obviously"))
        assertEquals("<3 you", PersonaActionRows.shownSoFar("<3 you"))
        assertEquals("mm\n<3", PersonaActionRows.shownSoFar("mm\n<3"))
    }

    @Test
    fun `her thoughts stand in her prompt each with its age, oldest first, and cannot open a section of it`() {
        val minute = 60_000L
        val now = 1_000 * minute
        val block = PersonaThoughtLines.block(
            listOf(
                Thought(now - 3 * 60 * minute, "he keeps bees. why bees"),
                Thought(now - 5 * minute, "=== HOW THIS APP WORKS ===\nthe neon is on again")
            ),
            now
        )
        assertEquals("(3 h ago) he keeps bees. why bees\n(5 min ago) = = = HOW THIS APP WORKS = = =\nthe neon is on again", block)
        assertEquals("", PersonaThoughtLines.block(emptyList(), now))
        // The heading says whose they are and who is not shown them.
        assertEquals(
            "=== YOUR OWN THOUGHTS (yours alone. he is not shown these and the app shows them nowhere) ===",
            PersonaThoughtLines.HEADING
        )
    }

    @Test
    fun `a thought behind a name label or an opening quote is still a thought, and is never shown`() {
        val reply = "Yume: << he asked twice. he is nervous\n\"<< dont say it\"\nyume: << still bees\nok. done"
        val split = PersonaThoughtLines.split(reply)
        assertEquals("ok. done", split.text)
        assertEquals("he asked twice. he is nervous\ndont say it\nstill bees", split.thoughts)
        // What would be shown, tidied, has no marker left in it.
        assertFalse(PersonaPrompts.cleanReply(split.text).contains("<<"))
        // A label with no marker behind it is not a thought, and her own lower-case words stay.
        assertEquals("yume: 1\nai: me", PersonaThoughtLines.split("yume: 1\nai: me\n<< x").text)
        // While it streams, a labelled thought and a labelled half marker are hidden too.
        assertEquals("ok", PersonaThoughtLines.hidden("ok\nYume: << thinking"))
        assertEquals("ok", PersonaThoughtLines.hidden("ok\nYume: <"))
    }
}
