package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/** Sounds that are not speech, cut out beside the VAD: a laugh comes through, speech and clicks do not. */
class SoundGateTest {

    private val frame = SherpaPipeline.WINDOW
    private val room = Random(3)

    private fun quiet(frames: Int) = FloatArray(frames * frame) { (room.nextGaussian() * 0.0005).toFloat() }

    private fun loud(frames: Int) = FloatArray(frames * frame) { (0.1 * sin(2 * PI * 150 * it / 16_000.0)).toFloat() }

    /** Feeds [audio] frame by frame from [startAt] ms; [speechAt] says when the VAD hears speech. */
    private fun run(
        gate: SoundGate,
        audio: FloatArray,
        startAt: Long = 0,
        speechAt: (Long) -> Boolean = { false },
    ): List<SoundGate.Clip> {
        val out = ArrayList<SoundGate.Clip>()
        var at = startAt
        var i = 0
        while (i < audio.size) {
            val f = audio.copyOfRange(i, i + frame)
            i += frame
            at += 32
            gate.feed(f, at, speechAt(at))?.let { out += it }
        }
        return out
    }

    @Test
    fun `a sound over the room's noise comes out once, with a little of what came before`() {
        val gate = SoundGate()
        val audio = quiet(31) + loud(19) + quiet(47)
        val clips = run(gate, audio)
        assertEquals(1, clips.size)
        val c = clips.single()
        // The sound began at 992 ms; the clip takes 100 ms before it.
        assertEquals(892.0, c.startedAt.toDouble(), 33.0)
        // It ended at 1,600 ms, and the clip after 400 ms of quiet.
        assertEquals(2_000.0, c.endedAt.toDouble(), 40.0)
        val from = 31 * frame - 1_600
        assertArrayEquals(audio.copyOfRange(from, from + c.samples.size), c.samples, 0f)
        assertEquals(c.samples.size * 1000.0 / 16_000, c.millis.toDouble(), 40.0)
    }

    @Test
    fun `what the VAD takes for speech is not a sound, while it lasts or just after`() {
        // Speech while the sound is on.
        assertTrue(run(SoundGate(), quiet(31) + loud(19) + quiet(47)) { it in 1_200L..1_400L }.isEmpty())
        // Speech heard only once the sound has ended, while the clip waits.
        assertTrue(run(SoundGate(), quiet(31) + loud(19) + quiet(47)) { it in 2_020L..2_100L }.isEmpty())
        // Speech well after the clip came out takes nothing back.
        assertEquals(1, run(SoundGate(), quiet(31) + loud(19) + quiet(47)) { it > 2_400L }.size)
    }

    @Test
    fun `a click is too short to be a sound`() {
        assertTrue(run(SoundGate(), quiet(31) + loud(5) + quiet(40)).isEmpty())
        // A quiet sound in a quiet room is still under the floor's margin, or under -55 dB.
        val faint = FloatArray(19 * frame) { (0.001 * sin(2 * PI * 150 * it / 16_000.0)).toFloat() }
        assertTrue(run(SoundGate(), quiet(31) + faint + quiet(40)).isEmpty())
    }

    @Test
    fun `a long sound is cut at 4 s, and goes on in a clip of its own`() {
        val clips = run(SoundGate(), quiet(31) + loud(200) + quiet(40))
        assertTrue(clips.size >= 2)
        assertTrue(clips.first().millis <= SoundGate.MAX_CLIP_MILLIS + 150)
        assertTrue(clips[1].startedAt >= clips[0].endedAt)
    }

    @Test
    fun `the floor follows the room down at once and up slowly`() {
        val gate = SoundGate()
        run(gate, quiet(31))
        val floor = gate.floorDb!!
        assertEquals(-66.0, floor.toDouble(), 2.0)
        // Ten seconds of a loud sound lift it by about 5 dB, not to the sound.
        run(gate, loud(312), startAt = 1_000)
        assertEquals(floor + 5.0, gate.floorDb!!.toDouble(), 1.0)
        run(gate, quiet(20), startAt = 11_000)
        assertEquals(floor.toDouble(), gate.floorDb!!.toDouble(), 2.0)
        gate.reset()
        assertNull(gate.floorDb)
    }

    @Test
    fun `after a reset nothing gathered before it comes out`() {
        val gate = SoundGate()
        run(gate, quiet(31) + loud(10))
        gate.reset()
        // After a reset nothing that was gathered comes out.
        assertTrue(run(gate, quiet(40), startAt = 2_000).isEmpty())
        val clips = run(gate, quiet(31) + loud(19) + quiet(47), startAt = 5_000)
        assertNotNull(clips.singleOrNull())
    }
}
