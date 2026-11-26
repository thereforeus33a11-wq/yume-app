package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.Compaction.Large
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small and large compactions of §2.4: sound goes for bytes and privacy, and no long fold while he talks. */
class CompactionTest {

    @Test
    fun `when he yields, sound older than the newest 10 s goes`() {
        assertEquals(setOf(0, 1), Compaction.smallDrops(listOf(2.0, 2.0, 0.0, 4.0, 4.0, 2.0), heYielded = true))
        // All of it fits in 10 s: nothing goes.
        assertEquals(emptySet<Int>(), Compaction.smallDrops(listOf(2.0, 2.0, 2.0), heYielded = true))
        assertEquals(emptySet<Int>(), Compaction.smallDrops(emptyList(), heYielded = true))
    }

    @Test
    fun `while he talks, sound goes only once more than 30 s of it is in the window`() {
        val twentyEight = List(14) { 2.0 }
        assertEquals(emptySet<Int>(), Compaction.smallDrops(twentyEight, heYielded = false))
        val thirtyTwo = List(16) { 2.0 }
        assertEquals((0 until 11).toSet(), Compaction.smallDrops(thirtyTwo, heYielded = false))
    }

    private fun facts(
        tokens: Int = 40_000,
        limit: Int = 35_000,
        state: Tempo.State = Tempo.State.WITH_HIM,
        talking: Boolean = false,
        speaking: Boolean = false,
        silence: Long? = 3_000,
        lastLargeAt: Long? = 0,
        pairs: Int = 40
    ) = Compaction.Facts(now = 10_000_000, tokens = tokens, limit = limit, state = state, hisSpeechNow = talking, herSpeaking = speaking, silenceMillis = silence, lastLargeAt = lastLargeAt, pairs = pairs)

    @Test
    fun `never a fold while he talks or she speaks`() {
        assertEquals(Large.NONE, Compaction.large(facts(talking = true, silence = null)))
        assertEquals(Large.NONE, Compaction.large(facts(speaking = true, silence = null)))
        assertEquals(Large.NONE, Compaction.large(facts(state = Tempo.State.ASLEEP)))
    }

    @Test
    fun `with him only a piece, in an open silence, the whole after a long silence or once he has gone`() {
        assertEquals(Large.PIECE, Compaction.large(facts()))
        assertEquals(Large.NONE, Compaction.large(facts(silence = 1_000)))
        assertEquals(Large.WHOLE, Compaction.large(facts(silence = 3 * 60_000L)))
        assertEquals(Large.WHOLE, Compaction.large(facts(state = Tempo.State.ALONE, silence = Long.MAX_VALUE)))
        assertEquals(Large.NONE, Compaction.large(facts(tokens = 20_000, lastLargeAt = 9_990_000)))
        // On the clock, once an hour, with enough in the window.
        assertEquals(Large.WHOLE, Compaction.large(facts(tokens = 8_000, state = Tempo.State.NEAR, lastLargeAt = 10_000_000 - 61 * 60_000L)))
        assertEquals(Large.NONE, Compaction.large(facts(tokens = 3_000, state = Tempo.State.NEAR, lastLargeAt = 0)))
    }

    @Test
    fun `a piece folds the oldest 10 minutes and never the newest pairs`() {
        val times = (0 until 40).map { it * 30_000L }
        assertEquals(0..19, Compaction.pieceRange(times))
        assertEquals(IntRange.EMPTY, Compaction.pieceRange((0 until 7).map { it * 1_000L }))
        assertEquals(0..1, Compaction.pieceRange((0 until 8).map { it * 3_600_000L }))
    }

    @Test
    fun `a piece starts past the stretches already kept, and a whole fold under the limit is the clock's alone`() {
        val times = (0 until 40).map { it * 30_000L }
        assertEquals(20..33, Compaction.pieceRange(times, start = 20))
        assertEquals(IntRange.EMPTY, Compaction.pieceRange(times, start = 33))
        assertTrue(Compaction.clockOnly(tokens = 8_000, limit = 35_000))
        assertFalse(Compaction.clockOnly(tokens = 40_000, limit = 35_000))
    }
}
