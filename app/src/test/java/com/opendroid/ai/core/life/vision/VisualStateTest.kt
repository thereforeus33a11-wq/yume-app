package com.opendroid.ai.core.life.vision

import com.opendroid.ai.core.life.phone.Box
import com.opendroid.ai.core.life.phone.Screen
import com.opendroid.ai.core.life.phone.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her visual state (1.0.20): change and motion found against the look before, a scroll told from a video from a cut,
 * a gaze that goes where it is drawn, stays, moves on and does not go straight back, a memory of what was just there,
 * and the same looks always giving the same percepts.
 */
class VisualStateTest {

    private val w = 1080
    private val h = 2160

    /** A glance made from a function of the cell: (column, row) to (luma, saturation). */
    private fun glance(at: Long = 0L, f: (Int, Int) -> Pair<Int, Int>): Glance {
        val cols = Glance.COLS
        val rows = Math.round(cols.toDouble() * h / w).toInt()
        val luma = ByteArray(cols * rows)
        val sat = ByteArray(cols * rows)
        for (r in 0 until rows) for (c in 0 until cols) {
            val (l, s) = f(c, r)
            luma[r * cols + c] = l.toByte()
            sat[r * cols + c] = s.toByte()
        }
        return Glance(at, cols, rows, luma, sat, w, h)
    }

    /** Stripes of content: each row of the page has its own brightness, as text lines and pictures have. */
    private fun page(offset: Int, at: Long = 0L) = glance(at) { c, r ->
        val row = r + offset
        (30 + ((row * 37) % 17) * 11 + (c % 3)) to 10
    }

    private fun label(text: String, box: Box) = ScreenNode(text = text, bounds = box)
    private fun screen(vararg nodes: ScreenNode) = Screen("com.example", w, h, nodes.toList())

    private val chatty = (0 until 14).map { label("item $it", Box(40, 100 + it * 120, 700, 180 + it * 120)) }.toTypedArray()

    @Test
    fun `the first look is a first look and the same look again is still`() {
        val v = VisualState()
        assertEquals(Change.Kind.FIRST, v.take(page(0, 0), screen(*chatty)).change.kind)
        val again = v.take(page(0, 1000), screen(*chatty))
        assertEquals(Change.Kind.STILL, again.change.kind)
    }

    @Test
    fun `a page that shifts as a whole is a scroll, by how far and which way`() {
        val v = VisualState()
        v.take(page(0), screen(*chatty))
        val up = v.take(page(6), screen(*chatty))
        assertEquals(Change.Kind.SCROLLED, up.change.kind)
        assertEquals(6, up.change.dyRows)
        assertTrue(up.change.dyShare > 0.05)
        val down = v.take(page(2), screen(*chatty))
        assertEquals(Change.Kind.SCROLLED, down.change.kind)
        assertEquals(-4, down.change.dyRows)
    }

    @Test
    fun `a place that keeps changing without shifting is a video, after the third look`() {
        val v = VisualState()
        fun frame(n: Int) = glance { c, r -> if (c in 10..25 && r in 20..45) ((n * 53 + c * 7 + r * 3) % 200 + 20) to (n % 3 * 60) else 90 to 5 }
        v.take(frame(0), screen(*chatty))
        val kinds = (1..5).map { v.take(frame(it), screen(*chatty)).change }
        assertEquals(Change.Kind.CHANGED, kinds[0].kind)
        assertEquals(Change.Kind.ANIMATING, kinds[3].kind)
        val where = kinds[3].where!!
        assertTrue(where.left >= 8 * w / 36 && where.right <= 27 * w / 36)
    }

    @Test
    fun `everything changing at once is a cut`() {
        val v = VisualState()
        v.take(glance { _, _ -> 40 to 10 }, screen(*chatty))
        val cut = v.take(glance { c, r -> (200 + (c * r) % 50) to 120 }, screen(*chatty))
        assertEquals(Change.Kind.CUT, cut.change.kind)
    }

    @Test
    fun `her gaze goes to what strikes her, stays while it holds her, and goes elsewhere after`() {
        val v = VisualState()
        val two = glance { c, r -> if (c in 4..9 && r in 10..16 || c in 26..31 && r in 50..56) 240 to 200 else 60 to 0 }
        val gazes = (0 until 6).map { v.take(two, screen(*chatty)).gaze }
        val inA = { g: Gaze -> g.x < w / 2 && g.y < h / 2 }
        val inB = { g: Gaze -> g.x > w / 2 && g.y > h / 2 }
        assertTrue("first on a blob: ${gazes[0]}", inA(gazes[0]) || inB(gazes[0]))
        // inhibition of return: both are visited within a few looks
        assertTrue(gazes.any(inA) && gazes.any(inB))
    }

    @Test
    fun `a word of what she is after draws her gaze`() {
        val v = VisualState(setOf("ramen"))
        val flat = glance { _, _ -> 100 to 10 }
        val p = v.take(flat, screen(label("ramen near me", Box(600, 1500, 1000, 1580)), label("weather", Box(40, 200, 400, 280))))
        assertTrue("${p.gaze}", p.gaze.y in 1400f..1700f && p.gaze.x in 550f..1050f)
        assertTrue(p.fovea.first().text.contains("ramen"))
    }

    @Test
    fun `where she acts her eyes go`() {
        val v = VisualState()
        v.take(page(0), screen(*chatty))
        v.attend(900f, 1800f, "where you tapped")
        val p = v.take(page(0), screen(*chatty))
        assertEquals(900f, p.gaze.x, 40f)
        assertEquals(1800f, p.gaze.y, 40f)
        assertEquals("where you tapped", p.gaze.why)
    }

    @Test
    fun `too few labels, or a large place with no words, sends her to the picture, with the region to look at`() {
        val v = VisualState()
        val sparse = v.take(page(0), screen(label("only", Box(0, 0, 100, 50))))
        assertTrue(sparse.needsPixels)
        assertNotNull(sparse.region)
        val rich = VisualState().take(page(0), screen(*chatty))
        assertFalse(rich.needsPixels)
        val canvas = glance { c, r -> if (c in 2..35 && r in 30..70) (if ((c + r) % 2 == 0) 20 else 230) to 200 else 80 to 0 }
        val p = VisualState().take(canvas, screen(*chatty))
        assertTrue(p.needsPixels)
        val region = p.region!!
        assertTrue(region.right > region.left && region.bottom > region.top)
        assertTrue(region.right <= w && region.bottom <= h)
        assertTrue(p.periphery.any { it.contains("no words") })
    }

    @Test
    fun `what was just there is remembered, a few moments, oldest first`() {
        val v = VisualState()
        v.take(page(0, 0), screen(*chatty))
        v.take(page(5, 1_000), screen(*chatty))
        v.take(page(5, 2_000), screen(*chatty))
        v.take(page(9, 3_000), screen(*chatty))
        val said = v.moments.map { it.said }
        assertTrue(said.first().startsWith("you looked at the screen"))
        assertTrue(said.any { it.startsWith("the screen scrolled up about") })
        assertEquals(v.moments.sortedBy { it.atMillis }, v.moments)
        repeat(20) { i -> v.take(page(10 + i * 3, 4_000L + i), screen(*chatty)) }
        assertTrue(v.moments.size <= VisualState.MEMORY)
    }

    @Test
    fun `the same looks in the same order always give the same percepts`() {
        fun run(): List<Percept> {
            val v = VisualState(setOf("item"))
            return (0 until 12).map { v.take(page(it * 3, it * 1_000L), screen(*chatty)) }
        }
        assertEquals(run(), run())
    }

    @Test
    fun `her sight in words has what is sharp, the edge, what changed since her step, and what was just there`() {
        val v = VisualState()
        v.take(page(0, 0), screen(*chatty))
        v.take(page(6, 5_000), screen(*chatty))
        val p = v.take(page(6, 6_000), screen(*chatty))
        val text = SightText.lines(p, v.moments, 2_000L, 6_500L)
        assertTrue(text, text.startsWith(SightText.HEADING))
        assertTrue(text, text.contains("your eyes rest"))
        assertTrue(text, text.contains("since your last step"))
        assertTrue(text, text.contains("scrolled up"))
        assertEquals("a; b (x2); a", SightText.compact(listOf("a", "b", "b", "a")))
        // other people's words are fenced like everywhere else on her screen
        assertTrue(text, text.contains("item"))
    }

    @Test
    fun `a leaky integrate climbs when fed, leaks when not, and rests after it fires`() {
        var m = 0.0
        repeat(3) { m = Leak.step(m, 1.0, 2.0) }
        assertEquals(0.875, m, 1e-9)
        val fed = m
        repeat(2) { m = Leak.step(m, 0.0, 2.0) }
        assertTrue(m < fed / 3)
        assertEquals(0.0, Leak.after(0.9, 0.5), 0.0)
        assertEquals(0.3, Leak.after(0.3, 0.5), 0.0)
    }
}
