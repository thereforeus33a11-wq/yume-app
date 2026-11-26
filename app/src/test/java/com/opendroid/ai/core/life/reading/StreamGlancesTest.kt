package com.opendroid.ai.core.life.reading

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The glances at her feeds her stream is shown: at most one fetch an hour, and what she was shown kept as other people's words. */
class StreamGlancesTest {

    private val hour = 60 * 60_000L
    private fun headline(title: String) = Glance.Headline("nhk", title, null)

    @Test
    fun `her feeds are looked at once an hour at most, the same headlines in between`() = runTest {
        val glances = StreamGlances()
        var fetched = 0
        val first = glances.glance(0L) { fetched++; listOf(headline("one")) }
        assertEquals(listOf(headline("one")), first)
        // Her beats in the hour after see the same glance, and nothing is fetched for them.
        assertEquals(first, glances.glance(10 * 60_000L) { fetched++; listOf(headline("two")) })
        assertEquals(first, glances.glance(hour - 1) { fetched++; listOf(headline("two")) })
        assertEquals(1, fetched)
        // An hour on, a new look.
        assertEquals(listOf(headline("two")), glances.glance(hour) { fetched++; listOf(headline("two")) })
        assertEquals(2, fetched)
        // A glance that fails shows nothing, and is not tried again within the hour.
        assertEquals(emptyList<Glance.Headline>(), glances.glance(2 * hour) { fetched++; error("offline") })
        assertEquals(emptyList<Glance.Headline>(), glances.glance(2 * hour + 1) { fetched++; listOf(headline("three")) })
        assertEquals(3, fetched)
    }

    @Test
    fun `what she was shown is held against a command of hers for two days, and then let go`() = runTest {
        val glances = StreamGlances()
        glances.glance(0L) { listOf(headline("one")) }
        glances.glance(hour) { listOf(headline("two")) }
        assertEquals(listOf("one", "two"), glances.shown(hour).map { it.title })
        assertEquals("one\ntwo", Glance.outsideText(glances.shown(hour)))
        assertEquals(listOf("two"), glances.shown(StreamGlances.OUTSIDE_MILLIS + 1).map { it.title })
        assertTrue(glances.shown(StreamGlances.OUTSIDE_MILLIS + hour).isEmpty())
        assertEquals(48 * hour, StreamGlances.OUTSIDE_MILLIS)
    }
}
