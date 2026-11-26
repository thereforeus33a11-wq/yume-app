package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The chunker of his speech ([HisStretch]) on a fake clock: frames of 32 ms fed with the VAD's
 * "speech" as Silero gives it (on 250 ms into speech, off 500 ms after it ends). His speech is
 * one stretch with his short pauses in it; it is never cut into messages; 2 s chunks come while
 * he talks; the stretch is settled whole at his pause of a second, and past 30 s at a pause.
 */
class HisStretchTest {

    /**
     * Feeds [until] ms of frames, with his actual speech during [speech], and gathers what the
     * stretch says. Each frame is filled with its own number (its end over 32 ms), and each
     * event's window is copied at once, as the ears do, into [copies].
     */
    private class Run(val speech: List<LongRange>) {
        val stretch = HisStretch()
        val events = ArrayList<Pair<Long, HisStretch.Event>>()
        val copies = ArrayList<Pair<HisStretch.Event, FloatArray>>()
        var t = 0L

        fun until(end: Long): Run {
            while (t + FRAME_MS <= end) {
                t += FRAME_MS
                val frame = FloatArray(FRAME) { (t / FRAME_MS).toFloat() }
                stretch.feed(frame, t, vadSays(t, speech)).forEach {
                    events += t to it
                    copies += it to stretch.copy(it.window.from, it.window.to)
                }
            }
            return this
        }

        val chunks get() = events.map { it.second }.filterIsInstance<HisStretch.Event.Chunk>()
        val settles get() = events.map { it.second }.filterIsInstance<HisStretch.Event.Settle>()
    }

    private fun near(expected: Long, actual: Long, slack: Long = 40) =
        assertTrue("expected about $expected, was $actual", abs(expected - actual) <= slack)

    @Test
    fun `quiet opens nothing`() {
        val run = Run(emptyList()).until(5_000)
        assertTrue(run.events.isEmpty())
        assertFalse(run.stretch.isOpen)
    }

    @Test
    fun `a short pause of his is not the end of anything, and his long pause settles the whole stretch once`() {
        // 1.0-4.0 s, a 0.6 s breath, then 4.6-8.0 s, then quiet.
        val run = Run(listOf(1_000L..4_000L, 4_600L..8_000L)).until(12_000)
        assertEquals("one stretch, settled once", 1, run.settles.size)
        val settle = run.settles.single()
        assertTrue(settle.closed)
        assertTrue(settle.window.settled)
        assertEquals(1L, settle.stretch)
        // From a little before the VAD heard him (its 0.25 s onset and the 0.4 s kept before it)...
        near(1_250 - Redecode.PREROLL_MILLIS - FRAME_MS, settle.window.from)
        // ...to his last word, with a little quiet after it.
        near(8_000 + Redecode.END_PAD_MILLIS, settle.window.to)
        // Settled a second into his pause, not at his breath.
        val settledAt = run.events.first { it.second is HisStretch.Event.Settle }.first
        near(9_000, settledAt)
        // Every chunk is of the one stretch, every 2 s, while he talks: at 2, 4, 6 and 8 s into it.
        assertTrue(run.chunks.all { it.stretch == 1L && !it.window.settled })
        assertEquals(4, run.chunks.size)
        assertFalse(run.stretch.isOpen)
    }

    @Test
    fun `his breath is kept as a pause inside the stretch`() {
        val run = Run(listOf(1_000L..4_000L, 4_600L..8_000L)).until(7_000)
        val pause = run.stretch.pauses.single()
        near(4_000, pause.first)
        near(4_600 - FRAME_MS, pause.last, slack = 40)
    }

    @Test
    fun `a new stretch begins when he talks again after his pause`() {
        val run = Run(listOf(1_000L..3_000L, 6_000L..8_000L)).until(11_000)
        assertEquals(listOf(1L, 2L), run.settles.map { it.stretch })
        near(6_250 - Redecode.PREROLL_MILLIS - FRAME_MS, run.settles[1].window.from)
    }

    @Test
    fun `a monologue past 30 s with no long pause is settled in parts, cut at a breath of his`() {
        // Speech in 5 s runs with 0.6 s breaths, 1 s to 46 s.
        val speech = (0 until 8).map { i -> (1_000L + i * 5_600L)..(1_000L + i * 5_600L + 5_000L) }
        val run = Run(speech).until(50_000)
        val parts = run.settles
        assertEquals(2, parts.size)
        val first = parts[0]
        assertFalse(first.closed)
        val start = first.window.from
        // Cut in the middle of a breath that lies 20-30 s in.
        val cut = first.window.to
        assertTrue(cut - start in Redecode.MIN_SETTLE_CUT_MILLIS..Redecode.MAX_SETTLE_MILLIS)
        assertTrue("cut inside a breath", speech.none { cut in (it.first + 50)..(it.last - 50) })
        // The rest is settled at his pause, from the cut on: nothing is read twice, nothing missed.
        assertEquals(cut, parts[1].window.from)
        assertTrue(parts[1].closed)
        near(speech.last().last + Redecode.END_PAD_MILLIS, parts[1].window.to)
        // Settled readings are never longer than 30 s.
        assertTrue(parts.all { it.window.millis <= Redecode.MAX_SETTLE_MILLIS + Redecode.END_PAD_MILLIS })
    }

    @Test
    fun `every reading of a monologue past 30 s holds the sound fed, its first settled part too`() {
        // Speech in 5 s runs with 0.6 s breaths, 1 s to 46 s: its first part is settled at a breath, while he talks on.
        val speech = (0 until 8).map { i -> (1_000L + i * 5_600L)..(1_000L + i * 5_600L + 5_000L) }
        val run = Run(speech).until(50_000)
        assertEquals(2, run.settles.size)
        assertTrue(run.copies.size > run.settles.size)
        for ((event, copy) in run.copies) {
            assertEquals("$event", (event.window.millis * SAMPLES_PER_MS).toInt(), copy.size)
            // Sample i is at window.from + i / 16 ms, in the frame that ended at the next multiple of 32 ms.
            val first = event.window.from * SAMPLES_PER_MS
            val wrong = copy.indices.count { i -> copy[i] != ((first + i) / FRAME + 1).toFloat() }
            assertEquals("$event: samples that are not the sound fed (silence where it was let go of too soon)", 0, wrong)
        }
    }

    @Test
    fun `his next word after a pause just under a second is read from its start`() {
        // He talks 1.0-3.0 s, pauses 0.85 s, and talks again from 3.85 s: the first stretch settles
        // at 4.0 s, before the VAD hears his next word (250 ms into it).
        val run = Run(listOf(1_000L..3_000L, 3_850L..6_000L)).until(9_000)
        assertEquals(listOf(1L, 2L), run.settles.map { it.stretch })
        val second = run.settles[1]
        assertTrue("the second stretch is read from ${second.window.from}, after his word began", second.window.from <= 3_850)
        // What it reads before his word is the quiet after the first stretch's settled end, fed as it was.
        assertTrue(second.window.from >= run.settles[0].window.to)
        val (_, copy) = run.copies.last { it.first === second }
        val first = second.window.from * SAMPLES_PER_MS
        assertTrue(copy.indices.all { i -> copy[i] == ((first + i) / FRAME + 1).toFloat() })
    }

    @Test
    fun `the sound held is what a window can still need, and is let go of zeroed`() {
        val speech = listOf(1_000L..60_000L)
        val run = Run(speech).until(45_000)
        // At most the part still to settle (under 30 s) plus nothing older than the longest trailing window.
        val heldMillis = run.stretch.heldSamples * 1000 / SherpaPipeline.SAMPLE_RATE
        assertTrue("held $heldMillis ms", heldMillis <= Redecode.MAX_SETTLE_MILLIS + 200)
        run.stretch.release()
        assertEquals(0L, run.stretch.heldSamples)
        assertFalse(run.stretch.isOpen)
    }

    @Test
    fun `a copy holds the sound of exactly the times asked for`() {
        val run = Run(listOf(1_000L..9_000L)).until(6_000)
        val copy = run.stretch.copy(2_000, 3_000)
        assertEquals(16_000, copy.size)
        // Each frame was filled with its own number, its end over 32 ms.
        assertEquals((2_000 / FRAME_MS + 1).toFloat(), copy.first())
        assertEquals(((3_000 - 1) / FRAME_MS + 1).toFloat(), copy.last())
        // Before the stretch there is nothing: silence.
        val before = run.stretch.copy(0, 500)
        assertTrue(before.all { it == 0f })
    }

    @Test
    fun `a settled stretch can still be copied on the frame that settled it`() {
        val stretch = HisStretch()
        val speech = listOf(1_000L..3_000L)
        var t = 0L
        var settled: HisStretch.Event.Settle? = null
        var copy = FloatArray(0)
        while (settled == null) {
            t += FRAME_MS
            val e = stretch.feed(FloatArray(FRAME) { 0.5f }, t, vadSays(t, speech))
            settled = e.filterIsInstance<HisStretch.Event.Settle>().firstOrNull()
            settled?.let { copy = stretch.copy(it.window.from, it.window.to) }
        }
        assertTrue(copy.isNotEmpty())
        assertTrue(copy.take(copy.size - 4_000).all { it == 0.5f })
        assertFalse(stretch.isOpen)
        // The next frame lets it go.
        stretch.feed(FloatArray(FRAME), t + FRAME_MS, false)
        assertEquals(0L, stretch.heldSamples)
    }

    @Test
    fun `ending a stretch where it is settles what he said so far`() {
        val run = Run(listOf(1_000L..20_000L)).until(7_000)
        val end = run.stretch.end().single() as HisStretch.Event.Settle
        assertTrue(end.closed)
        near(7_000, end.window.to - Redecode.END_PAD_MILLIS)
        assertTrue(run.stretch.end().isEmpty())
    }

    @Test
    fun `each second of his voiceprint is due once it is heard whole, with the speech in it`() {
        val run = Run(listOf(1_000L..5_000L)).until(4_000)
        val due = run.stretch.printsDue()
        assertTrue(due.isNotEmpty())
        assertEquals(due.indices.toList(), due.map { it.index })
        assertTrue(due.all { it.range.last + 1 <= run.stretch.now() })
        // The first second holds the 0.4 s before the VAD heard him; the next ones are speech throughout.
        assertTrue(due.drop(1).all { it.speechMillis >= 900 })
        assertTrue(run.stretch.printsDue().isEmpty())
    }

    companion object {
        const val FRAME = SherpaPipeline.WINDOW
        const val FRAME_MS = FRAME * 1000L / SherpaPipeline.SAMPLE_RATE
        const val SAMPLES_PER_MS = SherpaPipeline.SAMPLE_RATE / 1000L

        /** Silero's "speech now" for his actual [speech]: on 250 ms into it, off 500 ms after it ends. */
        fun vadSays(t: Long, speech: List<LongRange>): Boolean =
            speech.any { t >= it.first + Redecode.ONSET_LAG_MILLIS && t <= it.last + Redecode.VAD_HANG_MILLIS }
    }
}
