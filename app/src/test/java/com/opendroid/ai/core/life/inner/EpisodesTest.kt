package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.life.inner.Episodes.Detail
import com.opendroid.ai.core.life.inner.Episodes.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodesTest {

    private val h = 3_600_000L
    private fun ep(id: String, at: Long, arousal: Double = 0.2, valence: Double = 0.3, kind: String = "outing", app: String = "tiktok", tags: Set<String> = setOf("tiktok", "scroll")) =
        Episode(id, at, kind, "she scrolled $app", listOf(Detail("app", app), Detail("video", "cat video $id", 0.3)), tags, valence, arousal)

    @Test
    fun `activation falls with time as a power law and verbatim goes before gist before feeling`() {
        val e = ep("a", 0)
        assertTrue(Episodes.verbatimKept(e, 2 * h))
        assertFalse(Episodes.verbatimKept(e, 48 * h))
        assertTrue(Episodes.gistKept(e, 48 * h))
        assertFalse(Episodes.gistKept(e, 180 * 24 * h))
        assertTrue(Episodes.feelKept(e, 180 * 24 * h))
        assertTrue(Episodes.activation(e, 1 * h, 0.5) > Episodes.activation(e, 10 * h, 0.5))
        // Fast at first, slow later: the first ten hours cost more than the next ten.
        val d1 = Episodes.activation(e, 1 * h, 0.5) - Episodes.activation(e, 11 * h, 0.5)
        val d2 = Episodes.activation(e, 11 * h, 0.5) - Episodes.activation(e, 21 * h, 0.5)
        assertTrue(d1 > d2)
    }

    @Test
    fun `an emotional episode lasts longer than a flat one`() {
        val flat = ep("f", 0, arousal = 0.0)
        val moved = ep("m", 0, arousal = 1.0)
        assertTrue(Episodes.activation(moved, 30 * h, Episodes.D_VERBATIM) > Episodes.activation(flat, 30 * h, Episodes.D_VERBATIM))
    }

    @Test
    fun `retrieving it strengthens it`() {
        val e = ep("a", 0)
        val later = 40 * h
        val before = Episodes.activation(e, later, Episodes.D_VERBATIM)
        val after = Episodes.rehearse(listOf(e), setOf("a"), later - h, 0.0).single()
        assertTrue(Episodes.activation(after, later, Episodes.D_VERBATIM) > before)
    }

    @Test
    fun `the feeling outlasts the details`() {
        val e = ep("a", 0, arousal = 0.8, valence = 0.6)
        val now = 20 * 24 * h
        assertFalse(Episodes.verbatimKept(e, now))
        assertTrue(Episodes.feeling(e, now) > 0.2)
        val recalled = Episodes.recall(listOf(e), emptySet(), now + 1, 0.0).single()
        assertTrue(recalled.level != Episodes.Level.VERBATIM)
    }

    @Test
    fun `recall by cue comes as details when they hold and as a gist when they do not`() {
        val e = ep("a", 0)
        val soon = Episodes.recall(listOf(e), setOf("tiktok"), 1 * h, 0.0).single()
        assertEquals(Episodes.Level.VERBATIM, soon.level)
        assertTrue(soon.text.contains("cat video a"))
        val late = Episodes.recall(listOf(e), setOf("tiktok"), 60 * h, 0.0).single()
        assertEquals(Episodes.Level.GIST, late.level)
        assertFalse(late.text.contains("cat video a"))
    }

    @Test
    fun `consolidation reconstructs a lost detail from the schema, toward what is usual`() {
        // Four episodes in the same app, one on a different app long ago that has lost its details.
        val usual = (1..4).map { ep("u$it", 100 * h + it * 30 * h, app = "tiktok", tags = setOf("scroll$it")) }
        val odd = ep("odd", 0, app = "youtube", tags = setOf("scroll0"))
        val now = 400 * h
        assertFalse(Episodes.verbatimKept(odd, now))
        val after = Episodes.consolidate(usual + odd, now)
        val oddAfter = after.single { it.id == "odd" }
        val app = oddAfter.details.single { it.slot == "app" }
        assertEquals("tiktok", app.value)
        assertTrue(app.reconstructed)
        assertTrue(oddAfter.consolidated)
    }

    @Test
    fun `recent episodes are not consolidated and repeats merge into a pattern`() {
        val a = ep("a", 0, tags = setOf("scroll"))
        val b = ep("b", 2 * h, tags = setOf("scroll"))
        val c = ep("c", 30 * h, tags = setOf("scroll"))
        val now = 31 * h
        val out = Episodes.consolidate(listOf(a, b, c), now)
        assertEquals(2, out.size)
        val merged = out.first()
        assertEquals(2, merged.count)
        assertTrue(merged.gist.contains("2 times"))
        assertFalse(out.last().consolidated)
    }

    @Test
    fun `reconsolidation pulls the feeling toward the present mood and it is deterministic`() {
        val e = ep("a", 0, valence = 0.8)
        val a = Episodes.rehearse(listOf(e), setOf("a"), 5 * h, -0.5).single()
        val b = Episodes.rehearse(listOf(e), setOf("a"), 5 * h, -0.5).single()
        assertEquals(a, b)
        assertTrue(a.valence < e.valence && a.valence > -0.5)
    }

    @Test
    fun `episodes are kept and read back, including awkward text`() {
        val e = ep("a|b", 5, kind = "tal k").copy(gist = "she said: a|b, c:d\nnew line", retrievals = listOf(9L, 10L))
        val back = Episodes.decode(Episodes.encode(listOf(e)))
        assertEquals(listOf(e), back)
        assertEquals(emptyList<Episode>(), Episodes.decode("garbage"))
    }

    @Test
    fun `the store is capped by letting the weakest go`() {
        val many = (0 until 450).map { ep("e$it", it * h, arousal = if (it == 3) 1.0 else 0.0, tags = setOf("t$it")) }
        val out = Episodes.consolidate(many, 450 * h + 30 * 24 * h)
        assertEquals(Episodes.MAX_EPISODES, out.size)
    }
}
