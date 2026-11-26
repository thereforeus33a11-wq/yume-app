package com.opendroid.ai.core.persona.measure

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's rolling transcript of his recording, for a brain that cannot hear: each stretch
 * of speech whole once he pauses, the newest seconds of the one he is in read again at each
 * beat, quiet said as quiet, and nothing of it in a log line.
 */
class TalkWordsTest {

    private val rate = 16_000

    /** A recogniser that writes down where in the talk the samples it was given came from: their first value is their place. */
    private val reads = ArrayList<FloatArray>()
    private val write: (FloatArray) -> String = { part ->
        reads += part
        "words ${part.first().toInt() / rate}-${(part.first().toInt() + part.size) / rate}"
    }

    /** A talk of [seconds] whose every sample holds its own place, so a read says where it was cut from. */
    private fun talk(seconds: Int) = FloatArray(seconds * rate) { it.toFloat() }

    @Test
    fun `each stretch comes whole once he pauses, and the one he is in is read again at each beat`() = runBlocking {
        val samples = talk(10)
        // He talks from 0.5 s to 5 s, is quiet, then talks from 7 s to 10 s.
        val speech = listOf(8_000 until 80_000, 112_000 until 160_000)
        val ends = ListeningBeats.ends(samples.size, rate)
        assertEquals(listOf(32_000, 64_000, 96_000, 128_000, 160_000), ends)
        val progress = ArrayList<Pair<Int, Int>>()
        val words = TalkWords.write(samples, rate, ends, { speech }, write) { done, total -> progress += done to total }
        assertEquals(2, words.stretchCount)
        // Two stretches, and re-reads at 2 s, 4 s and 8 s, where he was still talking.
        assertEquals(5, reads.size)
        assertEquals((1..5).map { it to 5 }, progress)

        assertEquals(listOf("[00:00.5] he, aloud, still talking, transcript of the newest 1.5 s: words 0-2"), words.lines(0, 32_000))
        assertEquals(listOf("[00:00.5] he, aloud, still talking, transcript of the newest 3.5 s: words 0-4"), words.lines(32_000, 64_000))
        assertEquals(listOf("[00:00.5] he, aloud, 4.5 s, transcript: words 0-5"), words.lines(64_000, 96_000))
        assertEquals(listOf("[00:07.0] he, aloud, still talking, transcript of the newest 1.0 s: words 7-8"), words.lines(96_000, 128_000))
        assertEquals(listOf("[00:07.0] he, aloud, 3.0 s, transcript: words 7-10"), words.lines(128_000, 160_000))
        // A beat that carries several stretches gets every one that ended in it.
        assertEquals(listOf("[00:00.5] he, aloud, 4.5 s, transcript: words 0-5", "[00:07.0] he, aloud, 3.0 s, transcript: words 7-10"), words.lines(32_000, 160_000))
        // Every copy the recogniser was handed is zeroed; the talk itself is not touched.
        assertTrue(reads.all { r -> r.all { it == 0f } })
        assertEquals(12_345f, samples[12_345])
    }

    @Test
    fun `only the newest seconds of a long stretch are read again, and quiet is said as quiet`() = runBlocking {
        val samples = talk(14)
        val words = TalkWords.write(samples, rate, ListeningBeats.ends(samples.size, rate), { listOf(0 until 14 * rate) }, write)
        assertEquals(listOf("[00:04.0] he, aloud, still talking, transcript of the newest 6.0 s: words 4-10"), words.lines(144_000, 160_000))
        assertEquals(6.0, TalkWords.RE_READ_SECONDS, 0.0)
        val quiet = TalkWords.write(samples, rate, ListeningBeats.ends(samples.size, rate), { emptyList() }, write)
        assertEquals(listOf("[00:02.0] he is quiet, 2.0 s"), quiet.lines(32_000, 64_000))
        val mumbled = TalkWords.write(samples, rate, listOf(14 * rate), { listOf(0 until 2 * rate) }, write = { "  " })
        assertEquals(listOf("[00:00.0] he, aloud, 2.0 s, transcript: ${TalkWords.NO_WORDS}"), mumbled.lines(0, 14 * rate))
    }

    @Test
    fun `stretches past the talk are cut to it, and the words never reach a log line`() = runBlocking {
        val samples = talk(4)
        val words = TalkWords.write(samples, rate, ListeningBeats.ends(samples.size, rate), { listOf(32_000 until 90_000, 70_000 until 70_000) }, write)
        assertEquals(1, words.stretchCount)
        assertEquals(listOf("[00:02.0] he, aloud, 2.0 s, transcript: words 2-4"), words.lines(32_000, 64_000))
        assertFalse(words.toString().contains("words"))
    }
}
