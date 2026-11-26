package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The readings of his speech waiting for the recogniser ([DecodeQueue]): none is dropped for
 * coming faster than the phone can write them down (what MAX_PENDING used to do); trailing
 * readings that wait are joined into one that covers both; a settled reading takes the place
 * of the trailing ones it covers; every second of his voice stays in some reading.
 */
class DecodeQueueTest {

    private val rate = SherpaPipeline.SAMPLE_RATE

    // Sound whose every sample says the millisecond it was heard at.
    private fun job(stretch: Long, from: Long, to: Long, newFrom: Long = from, settled: Boolean = false) =
        DecodeQueue.Job(stretch, Redecode.Window(from, to, newFrom, settled), FloatArray(((to - from) * rate / 1000).toInt()) { i -> (from + i * 1000L / rate).toFloat() }, null)

    @Test
    fun `trailing readings that wait are joined into one that covers every second of each`() {
        val q = DecodeQueue()
        val jobs = (1..10).map { k -> job(1, from = maxOf(0L, k * 2_000L - 8_000L), to = k * 2_000L, newFrom = k * 2_000L - 2_000L) }
        jobs.forEach(q::offer)
        assertEquals(1, q.size)
        val one = q.take()!!
        assertEquals(0L, one.window.from)
        assertEquals(20_000L, one.window.to)
        assertEquals(0L, one.window.newFrom)
        assertEquals(20_000 * rate / 1000, one.samples.size)
        // The joined sound is his, in order: the sample at 15.3 s says 15.3 s.
        assertEquals(15_300f, one.samples[15_300 * rate / 1000], 1f)
        assertEquals(19_999f, one.samples.last(), 1f)
        // What was joined away was zeroed.
        assertTrue(jobs.dropLast(1).all { j -> j.samples.all { it == 0f } })
    }

    @Test
    fun `settled readings are never dropped, however many wait`() {
        val q = DecodeQueue()
        repeat(40) { k -> q.offer(job(k.toLong() + 1, k * 10_000L, k * 10_000L + 10_000L, settled = true)) }
        assertEquals(40, q.size)
        assertEquals(40 * 10_000L, q.waitingMillis)
        val taken = generateSequence { q.take() }.toList()
        assertEquals((1L..40L).toList(), taken.map { it.stretch })
    }

    @Test
    fun `a settled reading takes the place of the trailing ones of its stretch it covers`() {
        val q = DecodeQueue()
        val other = job(2, 0, 4_000)
        q.offer(job(1, 0, 4_000))
        q.offer(job(1, 0, 6_000))
        q.offer(other)
        q.offer(job(1, 0, 8_150, settled = true))
        val left = generateSequence { q.take() }.toList()
        assertEquals(listOf(2L to false, 1L to true), left.map { it.stretch to it.window.settled })
        assertTrue(left[0] === other)
    }

    @Test
    fun `a trailing reading after a settled part of a long stretch waits behind it`() {
        val q = DecodeQueue()
        q.offer(job(1, 22_000, 30_000))
        q.offer(job(1, 0, 28_000, settled = true))
        q.offer(job(1, 24_000, 32_000))
        val left = generateSequence { q.take() }.toList()
        // The first trailing reading went past the settled part, so it stays; nothing is lost.
        assertEquals(listOf(30_000L, 28_000L, 32_000L), left.map { it.window.to })
    }

    @Test
    fun `with a slow recogniser every second of a long monologue is still read`() {
        // 75 s of his speech, with a breath every 5 s, settled in parts and at his pause; the
        // recogniser takes one reading for every three that come.
        val speech = (0 until 14).map { i -> (1_000L + i * 5_500L)..(1_000L + i * 5_500L + 5_000L) }
        val stretch = HisStretch()
        val q = DecodeQueue()
        val read = ArrayList<Redecode.Window>()
        var offered = 0
        var t = 0L
        while (t < 82_000) {
            t += HisStretchTest.FRAME_MS
            for (e in stretch.feed(FloatArray(HisStretchTest.FRAME), t, HisStretchTest.vadSays(t, speech))) {
                q.offer(DecodeQueue.Job(e.stretch, e.window, stretch.copy(e.window.from, e.window.to), e.prints))
                if (++offered % 3 == 0) q.take()?.let { read += it.window }
            }
        }
        generateSequence { q.take() }.forEach { read += it.window }
        val covered = read.map { it.from..it.to }
        for (run in speech) {
            var at = run.first
            while (at <= run.last) {
                assertTrue("his voice at $at ms was in a reading", covered.any { at in it })
                at += 100
            }
        }
        // And the settled readings alone cover all of it, as the chat will.
        val settled = read.filter { it.settled }.map { it.from..it.to }
        speech.forEach { run -> assertTrue(settled.any { run.first in it } && settled.any { run.last in it }) }
    }

    @Test
    fun `when the ears close every waiting reading is let go of, zeroed`() {
        val q = DecodeQueue()
        val a = job(1, 0, 2_000)
        val b = job(2, 0, 2_000, settled = true)
        q.offer(a)
        q.offer(b)
        q.clear()
        assertEquals(0, q.size)
        assertTrue(a.samples.all { it == 0f } && b.samples.all { it == 0f })
    }
}
