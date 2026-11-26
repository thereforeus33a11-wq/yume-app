package com.opendroid.ai.core.voice

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What the phone says out loud, as her ears are told it: when, and for how long it is remembered. */
class VoiceOutTest {

    private var now = 0L

    @Before
    fun clock() {
        VoiceOut.clear()
        VoiceOut.clock = { now }
    }

    @After
    fun reset() {
        VoiceOut.clear()
        VoiceOut.clock = { System.nanoTime() / 1_000_000 }
    }

    @Test
    fun `a line is playing from its start to its end, and then remembered for a minute`() {
        now = 1_000
        VoiceOut.started("a", "nee, kiite")
        assertTrue(VoiceOut.playing)
        assertEquals(1_000L, VoiceOut.playingSince())
        now = 3_000
        VoiceOut.ended("a")
        assertFalse(VoiceOut.playing)
        val s = VoiceOut.since(2_000).single()
        assertEquals(1_000L to 3_000L, s.startedAt to s.endedAt)
        assertTrue(VoiceOut.since(3_001).isEmpty())
        now = 3_000 + VoiceOut.KEEP_MILLIS + 1
        assertTrue(VoiceOut.since(0).isEmpty())
    }

    @Test
    fun `an end for a line it never heard of is ignored, and his voice cuts only the line being said`() {
        now = 0
        VoiceOut.ended("nobody")
        VoiceOut.started("a", "one")
        now = 500
        VoiceOut.ended("a")
        VoiceOut.started("b", "two")
        now = 900
        VoiceOut.cutByHim(800)
        val (a, b) = VoiceOut.since(0)
        assertNull(a.cutByHimAt)
        assertEquals(800L, b.cutByHimAt)
    }

    @Test
    fun `her own voice tells where each word ends and how far he heard, only ever further on`() {
        now = 1_000
        VoiceOut.started("her:1", "so I went home", heardUntil = 0)
        VoiceOut.marked("her:1", listOf(VoiceOut.WordMark(2, 1_200), VoiceOut.WordMark(4, 1_320)))
        VoiceOut.marked("her:1", listOf(VoiceOut.WordMark(9, 1_600)))
        VoiceOut.heard("her:1", 4)
        VoiceOut.heard("her:1", 2)
        val s = VoiceOut.since(0).single()
        assertEquals(listOf(2, 4, 9), s.marks.map { it.charEnd })
        assertEquals(4, s.heardUntil)
        assertEquals("so I", s.heardText())
        // Once it has ended, what was heard of it stays; no new words come.
        now = 1_700
        VoiceOut.ended("her:1")
        VoiceOut.marked("her:1", listOf(VoiceOut.WordMark(14, 1_900)))
        val ended = VoiceOut.since(0).single()
        assertEquals(3, ended.marks.size)
        assertEquals("so I", ended.heardText())
        // His voice coming in keeps all of it.
        VoiceOut.started("her:2", "wait, what", heardUntil = 0)
        VoiceOut.cutByHim(1_750)
        val cut = VoiceOut.since(0).last()
        assertEquals(1_750L, cut.cutByHimAt)
        assertEquals(0, cut.heardUntil)
        // The phone's own voice cannot tell: all of its line counts.
        VoiceOut.started("plain", "Camera opened")
        assertNull(VoiceOut.since(0).last().heardUntil)
        assertEquals("Camera opened", VoiceOut.since(0).last().heardText())
    }

    @Test
    fun `a line that never reported its end does not keep the ears deaf for good`() {
        now = 0
        VoiceOut.started("stuck", "never ends")
        now = VoiceOut.LONGEST_LINE_MILLIS + 1
        assertFalse(VoiceOut.playing)
        now = VoiceOut.LONGEST_LINE_MILLIS + VoiceOut.KEEP_MILLIS + 1
        assertTrue(VoiceOut.since(0).isEmpty())
    }
}
