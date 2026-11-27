package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.life.inner.Episodes.Detail
import com.opendroid.ai.core.life.inner.Episodes.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayDreamTest {

    private val hour = 3_600_000L
    private val now = 1_000 * hour

    private fun ep(id: String, ago: Long, kind: String, gist: String, tags: Set<String>, v: Double, a: Double, d: List<Detail> = emptyList()) =
        Episode(id, now - ago * hour, kind, gist, d, tags, v, a)

    private val calm = ep("calm", 20, "outing", "wandered a shop", setOf("shop", "wander"), 0.1, 0.1)
    private val sharp = ep("sharp", 30, "talk", "a row about the rent", setOf("rent", "row"), -0.8, 0.9, listOf(Detail("who", "him")))
    private val warm = ep("warm", 25, "outing", "found the little cafe", setOf("cafe", "shop"), 0.8, 0.8, listOf(Detail("place", "the cafe")))

    @Test
    fun `what stirred her most is what sleep replays, and replay keeps it and softens a bad feeling`() {
        val (next, replayed) = Episodes.replay(listOf(calm, sharp, warm), now, k = 2)
        assertEquals(setOf("sharp", "warm"), replayed.map { it.id }.toSet())
        val s = next.first { it.id == "sharp" }
        assertEquals(1, s.retrievals.size)
        assertTrue(s.valence > sharp.valence && s.valence < 0)
        // A good feeling is not changed by being replayed; one that was not replayed is untouched.
        assertEquals(warm.valence, next.first { it.id == "warm" }.valence, 0.0)
        assertEquals(calm, next.first { it.id == "calm" })
        // Replayed, it holds longer.
        assertTrue(Episodes.strength(s, now + 100 * hour) > Episodes.strength(sharp, now + 100 * hour))
    }

    @Test
    fun `a dream is made of her own memories, joins the ones that share cues, and is weak and of its own kind`() {
        val (_, replayed) = Episodes.replay(listOf(calm, sharp, warm), now, k = 3)
        val dream = Episodes.dream(listOf(calm, sharp, warm), replayed, now)!!
        assertEquals("dream", dream.kind)
        assertTrue(dream.gist.startsWith("a dream: "))
        // Every word of it is a gist of hers: no wording of its own beyond the joining.
        val parts = listOf(sharp, warm, calm).map { it.gist }
        assertTrue(parts.count { dream.gist.contains(it) } == 2)
        assertTrue(dream.details.all { it.reconstructed })
        assertTrue(dream.arousal < 0.9)
        assertTrue(dream.tags.containsAll(setOf("shop")) || dream.tags.isNotEmpty())
        // The cafe and the shop share a cue, so they run together if they are the two most salient.
        val two = Episodes.dream(listOf(warm, calm), listOf(warm, calm), now)!!
        assertTrue(two.gist.contains(warm.gist) && two.gist.contains(calm.gist))
    }

    @Test
    fun `no dream from one memory, and not two in one night`() {
        assertNull(Episodes.dream(listOf(warm), listOf(warm), now))
        val first = Episodes.dream(listOf(warm, sharp), listOf(warm, sharp), now)!!
        assertNull(Episodes.dream(listOf(warm, sharp, first), listOf(warm, sharp), now + hour))
        assertNotNull(Episodes.dream(listOf(warm, sharp, first), listOf(warm, sharp), now + 13 * hour))
        // A dream is never replayed into another.
        val (_, replayed) = Episodes.replay(listOf(first, calm), now)
        assertFalse(replayed.any { it.kind == "dream" })
    }

    @Test
    fun `her sleep replays and dreams in her inner life, and the dream can be recalled by a cue`() {
        var t = now
        val l = InnerLife(null) { t }
        l.outingEnded("find the little cafe by the station", won = true, steps = 6, now = t)
        t += hour
        l.heSpoke("a row about the cafe bill, loud and cross!", t)
        t += 8 * hour
        l.consolidate(t)
        val recalled = l.lines(t, cueWords = setOf("cafe"))
        assertTrue(recalled, recalled.contains("a dream: "))
    }

    @Test
    fun `a place she has not been to in a long while is forgotten, one she keeps going to is kept`() {
        val day = 86_400_000L
        val a = Experience.tapped(Experience.App(), "search", 0.9, 0.1, true, 0L)
        assertNotNull(Experience.whereWas(a, "search", 2 * day))
        // One tap, a month ago: below what is kept. The same place after several taps is kept.
        assertNull(Experience.whereWas(a, "search", 40 * day))
        var b = a
        repeat(5) { b = Experience.tapped(b, "search", 0.9, 0.1, true, 0L) }
        assertNotNull(Experience.whereWas(b, "search", 40 * day))
        // Without a clock nothing fades, as before.
        assertNotNull(Experience.whereWas(a, "search"))
        val slept = Experience.consolidate(mapOf("pkg" to a, "other" to b), 40 * day)
        assertTrue(slept.getValue("pkg").spots.isEmpty())
        assertEquals(1, slept.getValue("other").spots.size)
    }
}
