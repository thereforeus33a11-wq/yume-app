package com.opendroid.ai.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPiecesTest {

    @Test
    fun `a line that fits is one piece, as it stands`() {
        assertEquals(listOf("mm. what now"), SpeechPieces.split("mm. what now", 1000))
        assertEquals(listOf("exactly ten"), SpeechPieces.split("exactly ten", 11))
        assertEquals(emptyList<String>(), SpeechPieces.split("   ", 10))
    }

    @Test
    fun `a long line is cut where sentences end, and no word is lost or moved`() {
        val line = "the first one is short. the second one runs a little longer than that! and a third? yes... a fourth too."

        val pieces = SpeechPieces.split(line, 50)

        assertEquals(
            listOf(
                "the first one is short.",
                "the second one runs a little longer than that!",
                "and a third? yes... a fourth too."
            ),
            pieces
        )
        assertEquals(line, pieces.joinToString(" "))
    }

    @Test
    fun `as many sentences as fit go into one piece`() {
        val line = "one. two. three. four. five. six."
        assertEquals(listOf("one. two. three.", "four. five. six."), SpeechPieces.split(line, 17))
    }

    @Test
    fun `a sentence longer than a piece is cut between words, and a line break counts as an ending`() {
        val runOn = "and then and then and then and then and then"
        val pieces = SpeechPieces.split(runOn, 20)
        assertEquals(runOn, pieces.joinToString(" "))
        assertTrue(pieces.all { it.length <= 20 })
        assertFalse("no piece ends inside a word", pieces.any { it.endsWith("an") || it.endsWith("the") })

        assertEquals(listOf("first line", "second line"), SpeechPieces.split("first line\nsecond line", 15))
    }

    @Test
    fun `only a single word longer than a whole piece is cut inside, and never through one character`() {
        val pieces = SpeechPieces.split("a".repeat(25), 10)
        assertEquals(listOf("a".repeat(10), "a".repeat(10), "a".repeat(5)), pieces)

        // An emoji is two units; the cut falls in front of it, not through it.
        val withEmoji = "a".repeat(9) + "🐝" + "b".repeat(5)
        val cut = SpeechPieces.split(withEmoji, 10)
        assertEquals(withEmoji, cut.joinToString(""))
        assertFalse(cut.any { Character.isHighSurrogate(it.last()) })
    }

    @Test
    fun `no piece is ever longer than the limit`() {
        val text = (1..200).joinToString(" ") { "sentence number $it has a few words in it." }
        for (limit in listOf(1, 7, 40, 333, 1000)) {
            val pieces = SpeechPieces.split(text, limit)
            assertTrue("limit $limit", pieces.all { it.length <= limit })
            assertEquals("limit $limit", text.filterNot(Char::isWhitespace), pieces.joinToString("").filterNot(Char::isWhitespace))
        }
    }

    @Test
    fun `the last piece carries the line's own id and the others get ids no other line has`() {
        assertEquals(listOf("line-1"), SpeechPieces.ids("line-1", 1))

        val ids = SpeechPieces.ids("line-1", 3)
        assertEquals(3, ids.toSet().size)
        assertEquals("line-1", ids.last())
        assertTrue(ids.dropLast(1).all { it.startsWith("line-1") && it != "line-1" })
        assertTrue(SpeechPieces.ids("line-2", 3).intersect(ids.toSet()).isEmpty())
    }

    @Test
    fun `pieces are handed over in order, the first in place of what the engine held, the rest behind it`() {
        val handed = mutableListOf<String>()
        val taken = SpeechPieces.queue(listOf("one.", "two.", "three."), listOf("a", "b", "c")) { text, flush, id ->
            handed += "$id:$text:${if (flush) "flush" else "add"}"
            true
        }
        assertTrue(taken)
        assertEquals(listOf("a:one.:flush", "b:two.:add", "c:three.:add"), handed)
    }

    @Test
    fun `a piece the engine refuses means the line was not said, and nothing more is handed over`() {
        val handed = mutableListOf<String>()
        val taken = SpeechPieces.queue(listOf("one.", "two.", "three."), listOf("a", "b", "c")) { _, _, id ->
            handed += id
            id != "b"
        }
        assertFalse(taken)
        assertEquals(listOf("a", "b"), handed)

        // The engine's answer for a text over its limit, on the first piece.
        assertFalse(SpeechPieces.queue(listOf("too long"), listOf("a")) { _, _, _ -> false })
    }
}
