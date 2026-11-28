package com.opendroid.ai.core.life.inner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** My own lines come back by how i feel, as i said them (1.0.24); the hook for my body says so in my own words. */
class OwnLinesTest {

    private fun kept(vararg lines: Triple<String, Double, Double>): List<OwnLines.Line> {
        var out = emptyList<OwnLines.Line>()
        lines.forEachIndexed { i, (t, a, v) -> out = OwnLines.kept(out, t, a, v, 1000L + i) }
        return out
    }

    @Test
    fun `only what i said to him is kept, as i said it`() {
        val lines = kept(
            Triple("ugh. not now.", 0.2, -0.5), Triple(">> flashlight on", 0.5, 0.0), Triple("go: scroll tiktok", 0.5, 0.0),
            Triple("ok", 0.5, 0.0), Triple("www that was dumb", 0.8, 0.6)
        )
        assertEquals(listOf("ugh. not now.", "www that was dumb"), lines.map { it.text })
    }

    @Test
    fun `the lines nearest to how i feel come back, never the one i just said, never two that open alike`() {
        val lines = kept(
            Triple("nah dont care", 0.2, -0.6), Triple("nah whatever", 0.25, -0.5), Triple("omg www i love it", 0.9, 0.8),
            Triple("tired. go away", 0.1, -0.4), Triple("hah no way", 0.8, 0.7), Triple("just said this", 0.5, 0.0)
        )
        val low = OwnLines.nearest(lines, 0.2, -0.5, 3)
        assertEquals(3, low.size)
        assertFalse(low.contains("just said this"))
        assertEquals(low.map { it.substringBefore(' ') }.toSet().size, low.size)
        assertTrue(low.first().startsWith("nah") || low.first().startsWith("tired"))
        val high = OwnLines.nearest(lines, 0.9, 0.8, 2)
        assertEquals("omg www i love it", high.first())
        assertEquals(emptyList<String>(), OwnLines.nearest(kept(Triple("one line", 0.5, 0.0)), 0.5, 0.0))
    }

    @Test
    fun `they survive being stored, and only the newest sixty are kept`() {
        var lines = emptyList<OwnLines.Line>()
        for (i in 0 until 70) lines = OwnLines.kept(lines, "line number $i here", 0.5, 0.0, i.toLong())
        assertEquals(OwnLines.KEEP, lines.size)
        assertEquals(lines, OwnLines.decode(OwnLines.encode(lines)))
    }

    @Test
    fun `her state block carries her real lines and her body, which is her 3d model`() {
        val block = HerSelf.preamble(HerSelf.Parts(sounded = listOf("nah whatever", "hah no way"), model = HerBody.line("a tan gyaru, left arm and head done\n")))
        assertTrue(block, block.contains("what i said when i felt like this: \"nah whatever\" / \"hah no way\""))
        assertTrue(block, block.contains("my body is my 3d model: it looks exactly like my 2d image"))
        assertTrue(block, block.contains("what is here of it: a tan gyaru, left arm and head done"))
        assertEquals(HerBody.BASE + ".", HerBody.line(null))
        assertEquals(HerBody.BASE + ".", HerBody.line("  \n "))
        assertEquals("", HerSelf.preamble(HerSelf.Parts()))
    }
}
