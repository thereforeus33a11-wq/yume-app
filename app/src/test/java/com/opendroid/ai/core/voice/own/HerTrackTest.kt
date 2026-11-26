package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Her one track: sized for the fast path (a small buffer, small blocks, whole bursts),
 * written block by block, and read back as what he actually heard, from the track's own
 * timestamps: a fake timestamp source stands in for the phone's.
 */
class HerTrackTest {

    @Test
    fun `the track is sized in whole bursts, blocks of 10-20 ms and a buffer of 40-80 ms`() {
        for ((rate, burst) in listOf(48_000 to 192, 48_000 to 240, 48_000 to 96, 44_100 to 441, 48_000 to 960)) {
            val s = TrackSizing.of(rate, burst, minBufferFrames = 0)
            val blockMs = s.blockFrames * 1000.0 / rate
            val bufferMs = s.bufferFrames * 1000.0 / rate
            assertEquals(0, s.blockFrames % burst)
            assertEquals(0, s.bufferFrames % burst)
            assertTrue("$rate/$burst: block $blockMs ms", blockMs in 10.0..20.0)
            assertTrue("$rate/$burst: buffer $bufferMs ms", bufferMs in 40.0..80.0)
            assertTrue(s.bufferFrames >= 2 * s.blockFrames)
        }
        // 48 kHz with 192-frame bursts: blocks of 576 (12 ms), a buffer of 2880 (60 ms).
        val s = TrackSizing.of(48_000, 192, 0)
        assertEquals(576, s.blockFrames)
        assertEquals(2880, s.bufferFrames)
    }

    @Test
    fun `a phone that says nothing gets 48 kHz, and the platform's minimum is kept`() {
        val s = TrackSizing.of(null, null, minBufferFrames = 8_000)
        assertEquals(48_000, s.rate)
        assertEquals(8_000, s.capacityFrames)
        assertTrue(s.bufferFrames < s.capacityFrames)
        assertEquals(48_000, TrackSizing.of(-1, 0, 0).rate)
    }

    @Test
    fun `the block writer hands over at most one block at a time, gives the rest of a part-taken one, and stops between blocks`() {
        val taken = ArrayList<Float>()
        val sizes = ArrayList<Int>()
        val r = Random(3)
        val sink = FrameSink { frames, offset, count ->
            sizes += count
            val n = 1 + r.nextInt(count)
            for (i in 0 until n) taken += frames[offset + i]
            n
        }
        val writer = BlockWriter(480, sink)
        val data = FloatArray(5_000) { it.toFloat() }
        assertEquals(5_000, writer.write(data))
        assertEquals(data.toList(), taken)
        assertTrue(sizes.all { it <= 480 })

        // A stop is seen between two blocks.
        var calls = 0
        val stopping = BlockWriter(100, FrameSink { _, _, count -> calls++; count })
        val wrote = stopping.write(FloatArray(1_000)) { calls >= 3 }
        assertEquals(300, wrote)
        // A sink that fails stops the writing.
        assertEquals(0, BlockWriter(100, FrameSink { _, _, _ -> -6 }).write(FloatArray(500)))
    }

    @Test
    fun `heard frames come from the track's timestamp, carried forward to now while it plays`() {
        val truth = PlaybackTruth(48_000)
        val t0 = 5_000_000_000L
        // 1000 frames left the speaker at t0; 10 ms later, 480 more have.
        assertEquals(1_480L, truth.heard(PlaybackTruth.Stamp(1_000, t0), head = 900, playing = true, written = 4_000, nowNanos = t0 + 10_000_000))
        // Never past what was written.
        assertEquals(4_000L, truth.heard(PlaybackTruth.Stamp(1_000, t0), head = 900, playing = true, written = 4_000, nowNanos = t0 + 1_000_000_000))
    }

    @Test
    fun `a paused track is not carried forward, a reading that says less unsays nothing, and with no timestamp the head stands in`() {
        val truth = PlaybackTruth(48_000)
        val t0 = 1_000_000_000L
        assertEquals(2_000L, truth.heard(PlaybackTruth.Stamp(2_000, t0), head = 0, playing = false, written = 9_000, nowNanos = t0 + 500_000_000))
        assertEquals(2_000L, truth.heard(PlaybackTruth.Stamp(1_500, t0), head = 0, playing = false, written = 9_000, nowNanos = t0))
        // No timestamp yet (the first moments of a track): the head position.
        val fresh = PlaybackTruth(48_000)
        assertEquals(700L, fresh.heard(null, head = 700, playing = true, written = 9_000, nowNanos = t0))
        // A stale timestamp from before the track was emptied says more than was written: not taken.
        assertEquals(800L, fresh.heard(PlaybackTruth.Stamp(50_000, t0), head = 800, playing = true, written = 9_000, nowNanos = t0))
        fresh.reset()
        assertEquals(0L, fresh.last())
    }

    @Test
    fun `heard-until follows the fake timestamps word by word, as he heard them`() {
        val rate = 48_000
        val tape = VoiceTape(rate)
        val truth = PlaybackTruth(rate)
        // "so I went home": words end at 200, 320, 600 and 900 ms of the clause, after 60 ms of lead-in.
        val text = "so I went home"
        val marks = listOf(200 to 2, 320 to 4, 600 to 9, 900 to 14).map { (ms, c) -> VoiceTape.Mark(rate * ms / 1000, c) }
        tape.filler(rate * 60 / 1000)
        tape.add(VoiceTape.Piece(1, FloatArray(rate), VoiceTape.Kind.VOICE, marks, endsLine = true))
        val buf = FloatArray(576)
        while (tape.next(buf) > 0) Unit
        val start = 2_000_000_000L
        // The track's timestamps: it started playing at `start`, and runs at its rate.
        fun at(ms: Int): Pair<Long, String> {
            val now = start + ms * 1_000_000L
            // The platform reports a timestamp a little behind now, as it does.
            val stampNanos = now - 7_000_000
            val stampFrames = ((stampNanos - start) * rate / 1_000_000_000L).coerceAtLeast(0)
            val heard = truth.heard(PlaybackTruth.Stamp(stampFrames, stampNanos), head = 0, playing = true, written = tape.written, nowNanos = now)
            val h = tape.heardAt(heard)
            return heard to text.substring(0, h?.charEnd ?: 0)
        }
        assertEquals("", at(100).second)
        assertEquals("", at(259).second)
        assertEquals("so", at(261).second)
        assertEquals("so I", at(400).second)
        assertEquals("so I went", at(700).second)
        assertEquals("so I went home", at(1_000).second)
        assertEquals(listOf(1L), tape.endedBy(at(1_061).first))
    }
}
