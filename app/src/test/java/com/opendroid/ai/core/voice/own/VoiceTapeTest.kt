package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Her voice on its way to the speaker: handed out in blocks, in order; trailing off at the
 * end of a word with a fade of 100-150 ms that never clicks; and every frame he heard
 * belonging to the word it was in.
 */
class VoiceTapeTest {

    private val rate = 48_000
    private fun ms(n: Int) = rate * n / 1000

    /** A voiced stretch of [millis]: a steady tone about as loud as her speech. */
    private fun voice(millis: Int, hz: Double = 220.0) =
        FloatArray(ms(millis)) { (0.3 * sin(2 * PI * hz * it / rate)).toFloat() }

    /** Hands out everything waiting in [block]-frame blocks; all of it, in order. */
    private fun drain(tape: VoiceTape, block: Int = ms(12)): FloatArray {
        val out = ArrayList<Float>()
        val buf = FloatArray(block)
        while (true) {
            val n = tape.next(buf, block)
            if (n == 0) break
            assertTrue("a block of $n frames", n <= block)
            for (i in 0 until n) out += buf[i]
        }
        return out.toFloatArray()
    }

    private fun steps(x: FloatArray): Float {
        var worst = 0f
        for (i in 1 until x.size) worst = maxOf(worst, abs(x[i] - x[i - 1]))
        return worst
    }

    @Test
    fun `her pieces are handed out in blocks, whole and in order`() {
        val tape = VoiceTape(rate)
        val a = voice(100); val gap = FloatArray(ms(50)); val b = voice(200, 330.0)
        tape.add(VoiceTape.Piece(1, a, VoiceTape.Kind.VOICE))
        tape.add(VoiceTape.Piece(1, gap, VoiceTape.Kind.SILENCE))
        tape.add(VoiceTape.Piece(1, b, VoiceTape.Kind.VOICE, endsLine = true))
        assertEquals((a.size + gap.size + b.size).toLong(), tape.pendingFrames())
        val out = drain(tape)
        assertEquals((a + gap + b).toList(), out.toList())
        assertEquals(out.size.toLong(), tape.written)
        assertFalse(tape.hasPending())
        assertEquals(listOf(1L), tape.takeStarted())
        // Not over until it has been heard to its end.
        assertTrue(tape.endedBy(out.size - 1L).isEmpty())
        assertEquals(listOf(1L), tape.endedBy(out.size.toLong()))
    }

    @Test
    fun `silence the writer gives counts, and her next line starts after it`() {
        val tape = VoiceTape(rate)
        tape.filler(ms(60))
        tape.add(VoiceTape.Piece(2, voice(50), VoiceTape.Kind.VOICE, endsLine = true))
        drain(tape)
        assertEquals(ms(60).toLong(), tape.startOf(2))
        assertNull(tape.heardAt(ms(30).toLong()))
        assertEquals(VoiceTape.Heard(2, 0), tape.heardAt(ms(70).toLong()))
    }

    @Test
    fun `the word he heard last is the one whose end the track has played`() {
        val tape = VoiceTape(rate)
        // "so I went" : words end at 200, 300 and 600 ms of the clause.
        val marks = listOf(VoiceTape.Mark(ms(200), 2), VoiceTape.Mark(ms(300), 4), VoiceTape.Mark(ms(600), 9))
        tape.add(VoiceTape.Piece(7, voice(650), VoiceTape.Kind.VOICE, marks, endsLine = true))
        drain(tape)
        assertEquals(VoiceTape.Heard(7, 0), tape.heardAt(ms(150).toLong()))
        assertEquals(VoiceTape.Heard(7, 2), tape.heardAt(ms(200).toLong()))
        assertEquals(VoiceTape.Heard(7, 4), tape.heardAt(ms(450).toLong()))
        assertEquals(VoiceTape.Heard(7, 9), tape.heardAt(ms(650).toLong()))
        assertEquals(3, tape.takePlaced().size)
    }

    @Test
    fun `trailing off fades out at the end of the next word, over 100 to 150 ms, with no click`() {
        val tape = VoiceTape(rate)
        val clause = voice(1_000)
        // Words end at 180, 420, 700 ms.
        val marks = listOf(VoiceTape.Mark(ms(180), 3), VoiceTape.Mark(ms(420), 8), VoiceTape.Mark(ms(700), 14))
        tape.add(VoiceTape.Piece(3, clause, VoiceTape.Kind.VOICE, marks, endsLine = true))
        val buf = FloatArray(ms(12))
        val head = ArrayList<Float>()
        // 240 ms handed out: the next word ends at 420 ms, 180 ms on.
        while (tape.written < ms(240)) { val n = tape.next(buf); for (i in 0 until n) head += buf[i] }
        val w = tape.written
        val fade = tape.trailOff(ms(Fades.MIN_MILLIS), ms(Fades.MAX_MILLIS), ms(Fades.REACH_MILLIS))
        assertNotNull(fade)
        fade!!
        assertEquals("at the end of the word", ms(420).toLong(), fade.until)
        val length = fade.until - fade.from
        assertTrue("a fade of ${length * 1000 / rate} ms", length in ms(100)..ms(150))
        assertTrue(fade.from >= w)
        assertEquals("he heard up to the word's end", 8, fade.charEnd)
        val tail = drain(tape)
        val out = (head + tail.toList()).toFloatArray()
        assertEquals("nothing after the word", ms(420), out.size)
        // Full voice up to the fade, then a smooth fall to nothing.
        for (i in w.toInt() until fade.from.toInt()) assertEquals(clause[i], out[i], 0f)
        val natural = steps(clause)
        assertTrue("no step over the voice's own (${steps(out)} against $natural)", steps(out) <= natural * 1.001f)
        assertTrue("the last frame is all but silent: ${out.last()}", abs(out.last()) < 1e-3f)
        // The envelope only falls.
        var last = 1f
        for (f in fade.from until fade.until) {
            val g = Fades.gain(f, fade.from, fade.until)
            assertTrue(g <= last)
            last = g
        }
        assertEquals(listOf(3L), tape.endedBy(ms(420).toLong()))
        assertTrue(tape.isClosed(3))
        assertFalse("nothing more of it is taken", tape.add(VoiceTape.Piece(3, voice(100), VoiceTape.Kind.VOICE)))
    }

    @Test
    fun `with no word ending within reach it fades from where it is`() {
        val tape = VoiceTape(rate)
        // One long word: its end is 900 ms away.
        tape.add(VoiceTape.Piece(4, voice(1_000), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(950), 5)), endsLine = true))
        val buf = FloatArray(ms(12))
        while (tape.written < ms(48)) tape.next(buf)
        val w = tape.written
        val fade = tape.trailOff(ms(Fades.MIN_MILLIS), ms(Fades.MAX_MILLIS), ms(Fades.REACH_MILLIS))!!
        assertEquals(w, fade.from)
        assertEquals(w + ms(Fades.MAX_MILLIS), fade.until)
        assertEquals("no word of it was heard whole", 0, fade.charEnd)
        val tail = drain(tape)
        assertEquals(ms(Fades.MAX_MILLIS), tail.size)
        assertTrue(abs(tail.last()) < 1e-3f)
    }

    @Test
    fun `a clause about to end by itself ends there, in its own pause`() {
        val tape = VoiceTape(rate)
        tape.add(VoiceTape.Piece(5, voice(300), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(290), 6))))
        tape.add(VoiceTape.Piece(5, FloatArray(ms(300)), VoiceTape.Kind.SILENCE))
        tape.add(VoiceTape.Piece(5, voice(400), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(380), 12)), endsLine = true))
        val buf = FloatArray(ms(12))
        while (tape.written < ms(252)) tape.next(buf)
        val fade = tape.trailOff(ms(Fades.MIN_MILLIS), ms(Fades.MAX_MILLIS), ms(Fades.REACH_MILLIS))!!
        assertEquals(ms(300).toLong(), fade.until)
        assertEquals("no fade over a clause's own end", fade.until, fade.from)
        assertEquals(6, fade.charEnd)
        drain(tape)
        assertEquals(ms(300).toLong(), tape.written)
    }

    @Test
    fun `in a pause or a breath she is quiet at once`() {
        val tape = VoiceTape(rate)
        tape.add(VoiceTape.Piece(6, voice(200), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(190), 4))))
        tape.add(VoiceTape.Piece(6, voice(300, 90.0), VoiceTape.Kind.BREATH))
        tape.add(VoiceTape.Piece(6, voice(400), VoiceTape.Kind.VOICE, endsLine = true))
        val buf = FloatArray(ms(12))
        while (tape.written < ms(240)) tape.next(buf)
        val w = tape.written
        val fade = tape.trailOff(ms(Fades.MIN_MILLIS), ms(Fades.MAX_MILLIS), ms(Fades.REACH_MILLIS))!!
        assertEquals(w, fade.from)
        assertTrue(fade.until - w <= ms(Fades.MIN_MILLIS))
        assertEquals(4, fade.charEnd)
        val tail = drain(tape)
        assertTrue(steps(tail) < 0.02f)
        assertEquals(fade.until, tape.written)
    }

    @Test
    fun `a trail-off drops every line still waiting after hers`() {
        val tape = VoiceTape(rate)
        tape.add(VoiceTape.Piece(8, voice(600), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(300), 3), VoiceTape.Mark(ms(590), 7)), endsLine = true))
        tape.add(VoiceTape.Piece(9, voice(600), VoiceTape.Kind.VOICE, endsLine = true))
        tape.next(FloatArray(ms(12)))
        tape.trailOff(ms(Fades.MIN_MILLIS), ms(Fades.MAX_MILLIS), ms(Fades.REACH_MILLIS))
        assertTrue(tape.isClosed(9))
        drain(tape)
        assertEquals(ms(300).toLong(), tape.written)
        assertEquals(listOf(8L), tape.takeStarted())
    }

    @Test
    fun `a stop says, for each open line, the word he heard last, and starts the tape again`() {
        val tape = VoiceTape(rate)
        tape.add(VoiceTape.Piece(10, voice(500), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(200), 4), VoiceTape.Mark(ms(480), 9)), endsLine = true))
        tape.add(VoiceTape.Piece(11, voice(500), VoiceTape.Kind.VOICE, endsLine = true))
        val buf = FloatArray(ms(12))
        while (tape.written < ms(360)) tape.next(buf)
        val heard = tape.stop(ms(300).toLong())
        assertEquals(listOf(VoiceTape.Heard(10, 4), VoiceTape.Heard(11, 0)), heard)
        assertEquals(0L, tape.written)
        assertFalse(tape.hasPending())
        assertTrue(tape.isClosed(10) && tape.isClosed(11))
    }

    @Test
    fun `a line with nothing more coming ends where it stands`() {
        val tape = VoiceTape(rate)
        tape.add(VoiceTape.Piece(12, voice(100), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(90), 2))))
        drain(tape)
        // Its next clause failed to be made: it ends with what was handed out.
        assertTrue(tape.noMore(12))
        assertEquals(listOf(12L), tape.endedBy(ms(100).toLong()))
        assertFalse(tape.noMore(99))
    }

    @Test
    fun `trailing off between two clauses not yet made ends the line where it is`() {
        val tape = VoiceTape(rate)
        tape.add(VoiceTape.Piece(13, voice(100), VoiceTape.Kind.VOICE, listOf(VoiceTape.Mark(ms(90), 2))))
        drain(tape)
        assertNull("nothing waiting to fade", tape.trailOff(ms(100), ms(150), ms(300)))
        assertTrue(tape.endNow(13))
        assertFalse(tape.add(VoiceTape.Piece(13, voice(100), VoiceTape.Kind.VOICE)))
        assertEquals(listOf(13L), tape.endedBy(ms(100).toLong()))
    }

    @Test
    fun `the fade starts and ends with no step`() {
        val from = 1_000L
        val until = from + ms(120)
        assertEquals(1f, Fades.gain(from - 1, from, until), 0f)
        assertEquals(1f, Fades.gain(from, from, until), 0f)
        assertEquals(0f, Fades.gain(until, from, until), 0f)
        // Its slope is zero at both ends: the first and last steps are far below a frame's worth of the whole fall.
        val first = 1f - Fades.gain(from + 1, from, until)
        val last = Fades.gain(until - 1, from, until)
        assertTrue(first < 1e-5f && last < 1e-5f)
    }
}
