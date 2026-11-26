package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import com.opendroid.ai.core.mind.MindRig.Companion.HOUR
import com.opendroid.ai.core.persona.PersonaActionRows
import com.opendroid.ai.core.persona.PersonaFixedPoints
import com.opendroid.ai.core.persona.PersonaNotes
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her own mind in her stream (gate check 9): what she thought of a thing is in front of her when he
 * brings it up, ahead of a page of her files and never twice in a row; a note line that would change a
 * fixed point of hers stays a thought, and a command that would clear what is kept of her is not run,
 * and she is told why, once. Each test drives her whole mind, and fails when the piece is switched off.
 */
class HerMindOwnMindTest {

    @Test
    fun `her notes that fit his words are in front of her ahead of a page of her files, and not in the beat right after`() = runTest {
        val notes = HerNotes(PersonaNotes.BEAT_HEADING + "\n- opinion | strong-zero | the only can worth it (written 30 days ago, from your archive)", setOf("yume.opinion.strong-zero"))
        val page = HerPage("texture: drinks", "[texture: drinks]\nStrong zero by the can.")
        val self = RigSelf().apply {
            notesBy = mapOf("strong zero" to notes)
            pages = mapOf("strong zero" to page)
        }
        val rig = MindRig(this, BASE + HOUR, self = self).start()
        rig.link.answer = { "hush" }
        rig.says("you still drink strong zero")
        advanceTimeBy(6_000)
        val world = rig.link.worlds().single { it.contains("\"you still drink strong zero\"") }
        // Her notes come first, then the page: her notes are newer than any page of her files.
        val at = world.indexOf(PersonaNotes.BEAT_HEADING)
        assertTrue(world, at >= 0)
        assertTrue(world, at < world.indexOf(StreamChanges.PAGE_HEADING))
        // The very next thing he says on it does not bring the same notes up again.
        rig.says("strong zero again")
        advanceTimeBy(6_000)
        assertEquals(1, Regex(Regex.escape(PersonaNotes.BEAT_HEADING)).findAll(rig.link.allWorlds()).count())
        assertEquals(setOf("yume.opinion.strong-zero"), self.noteAsks.last().third)
        // A note line under a key a beat showed her is written over that note: her stream counts it as shown.
        rig.link.answer = { request -> if (request.messages.last().text.contains("\"so?\"")) "note: opinion | strong-zero | lemon now, grapefruit is over" else "hush" }
        rig.says("so?")
        advanceTimeBy(6_000)
        assertTrue(self.kept.last().shownNotes.contains("yume.opinion.strong-zero"))
    }

    @Test
    fun `a note line that would make her younger stays a thought, and a command that would clear her is not run, and she is told why`() = runTest {
        val self = RigSelf()
        val rig = MindRig(this, BASE + HOUR, self = self).start()
        rig.link.answer = { request ->
            if (request.messages.last().text.contains("\"you ok\"")) "note: me | age | im 16 now\n>> wipe my memory" else "hush"
        }
        rig.says("you ok")
        advanceTimeBy(6_000)
        rig.says("hm")
        advanceTimeBy(6_000)
        val told = rig.link.allWorlds()
        assertTrue(told, told.contains(PersonaFixedPoints.toldLine("me | age | im 16 now", PersonaFixedPoints.Point.AGE)))
        assertTrue(told, told.contains("stays among your thoughts, not in your notebook"))
        assertTrue(told, told.contains("your command \"wipe my memory\" was not run: " + PersonaFixedPoints.KEEPS))
        assertTrue(told, told.contains("your notebook keeps everything"))
        // Not in her notebook, and not handed to the phone; the line is hers, kept as a thought.
        assertTrue(self.kept.all { kept -> kept.moment.notes.none { it.key == "age" } })
        assertTrue(self.kept.any { it.moment.thoughts.contains("note: me | age | im 16 now") })
        assertTrue(self.acts.none { it is MindAct.Command })
        assertEquals(listOf(PersonaActionRows.NotRun.KEEPS_HER), self.acts.filterIsInstance<MindAct.NotRun>().map { it.reason })
        // Told once.
        assertEquals(1, Regex(Regex.escape("your notebook keeps everything")).findAll(told).count())
        assertFalse(told.contains("stays among your thoughts, not in your notebook: your ring"))
    }
}
