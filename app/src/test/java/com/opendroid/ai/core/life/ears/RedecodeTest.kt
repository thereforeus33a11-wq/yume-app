package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What of his speech is read again, and when ([Redecode]): the trailing 6-10 s at each 2 s
 * chunk, never the whole stretch every 2 s; the whole stretch once, settled, at his pause; a
 * stretch past 30 s settled in parts at his breaths. On a fake clock, frame by frame.
 */
class RedecodeTest {

    @Test
    fun `a stretch of up to 10 s is read whole at each chunk`() {
        val w = Redecode.trailing(stretchFrom = 1_000, chunkFrom = 9_000, at = 11_000, gaps = emptyList())
        assertEquals(Redecode.Window(1_000, 11_000, 9_000, settled = false), w)
    }

    @Test
    fun `a longer one is read from his latest pause 6-10 s back, so no word is cut`() {
        val gaps = listOf(3_000L..3_400L, 9_000L..9_400L, 12_000L..12_300L, 17_000L..17_500L)
        val w = Redecode.trailing(stretchFrom = 0, chunkFrom = 18_000, at = 20_000, gaps = gaps)
        // Pauses whose middle lies 10-14 s in: 12.15 s is the latest.
        assertEquals(12_150L, w.from)
        assertEquals(20_000L, w.to)
        assertEquals(18_000L, w.newFrom)
        assertTrue(w.millis in Redecode.TRAIL_MIN_MILLIS..Redecode.TRAIL_MAX_MILLIS)
    }

    @Test
    fun `with no pause of his in reach it is the last 8 s`() {
        val w = Redecode.trailing(stretchFrom = 0, chunkFrom = 18_000, at = 20_000, gaps = listOf(2_000L..2_400L))
        assertEquals(12_000L, w.from)
    }

    @Test
    fun `the settled reading runs from where the part began to his last word, with a little quiet`() {
        val w = Redecode.settled(from = 1_000, lastWordEnd = 9_000, newFrom = 8_000)
        assertEquals(Redecode.Window(1_000, 9_000 + Redecode.END_PAD_MILLIS, 8_000, settled = true), w)
    }

    @Test
    fun `a long stretch is cut at its latest pause 20-30 s in, or where it is with none`() {
        val gaps = listOf(5_000L..5_400L, 21_000L..21_600L, 26_000L..26_400L)
        assertEquals(26_200L, Redecode.cutAt(from = 0, at = 30_000, gaps = gaps))
        assertEquals(30_000L, Redecode.cutAt(from = 0, at = 30_000, gaps = listOf(5_000L..5_400L)))
    }

    /**
     * The plan as it runs: a 20 s monologue with a breath at 9.0-9.6 s, then a pause. Each 2 s
     * the trailing window is read; never more than 10 s of it; each window ends where the chunk
     * ends; at his pause the whole stretch, once.
     */
    @Test
    fun `what is read when, through a monologue and his pause`() {
        val speech = listOf(1_000L..9_000L, 9_600L..21_000L)
        val stretch = HisStretch()
        val read = ArrayList<Pair<Long, Redecode.Window>>()
        var t = 0L
        while (t < 25_000) {
            t += FRAME_MS
            stretch.feed(FloatArray(HisStretchTest.FRAME), t, HisStretchTest.vadSays(t, speech)).forEach { read += t to it.window }
        }
        val start = read.first().second.from
        val trailing = read.filter { !it.second.settled }
        val settled = read.filter { it.second.settled }
        // A chunk every 2 s while he talks: about ten of them.
        assertEquals(10, trailing.size)
        trailing.zipWithNext().forEach { (a, b) -> assertTrue(b.first - a.first in 2_000L..2_100L) }
        for ((at, w) in trailing) {
            assertEquals("each window ends at its chunk", at, w.to)
            assertTrue("never more than 10 s read again", w.millis <= Redecode.TRAIL_MAX_MILLIS)
            assertTrue(w.newFrom in w.from..w.to)
        }
        // The first four (the stretch still under 10 s) read all of it so far; the later ones only the trailing part.
        assertTrue(trailing.take(4).all { it.second.from == start })
        val later = trailing.drop(4)
        assertTrue(later.all { it.second.from > start && it.second.millis >= Redecode.TRAIL_MIN_MILLIS })
        // Those that can reach his breath start in the middle of it, not inside a word.
        val fromBreath = later.filter { (at, _) -> at - 9_300 in Redecode.TRAIL_MIN_MILLIS..Redecode.TRAIL_MAX_MILLIS }
        assertTrue(fromBreath.isNotEmpty())
        fromBreath.forEach { (_, w) -> assertTrue("from ${w.from}", w.from in 9_000L..9_600L) }
        // At his pause, the stretch read whole, once, about a second after his last word.
        assertEquals(1, settled.size)
        val (at, whole) = settled.single()
        assertEquals(start, whole.from)
        assertTrue(whole.to in 21_000L..21_200L)
        assertTrue(at in 21_950L..22_100L)
    }

    companion object {
        private const val FRAME_MS = HisStretchTest.FRAME_MS
    }
}
