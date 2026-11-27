package com.opendroid.ai.core.life.vision

import com.opendroid.ai.core.life.phone.Box
import com.opendroid.ai.core.life.phone.PhoneTime
import com.opendroid.ai.core.life.phone.Screen
import com.opendroid.ai.core.life.phone.ScreenNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Her continuous sight (1.0.20): it looks on its own, keeps the latest look, hides what an app hides, and lets go of every picture. */
class PerceiverTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val now = AtomicLong(1_000L)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private class FakeShot(override val glance: Glance) : Shot {
        var closed = false
        override fun jpeg(region: Box?, maxLongSide: Int, quality: Int): ByteArray? = if (closed) null else byteArrayOf(1, 2, 3, (region?.left ?: 0).toByte())
        override fun close() {
            closed = true
        }
    }

    private fun glance(offset: Int, at: Long): Glance {
        val cols = Glance.COLS
        val rows = 72
        val luma = ByteArray(cols * rows) { i -> (30 + (((i / cols) + offset) * 37 % 17) * 11).toByte() }
        return Glance(at, cols, rows, luma, ByteArray(cols * rows) { 10 }, 1080, 2160)
    }

    private val nodes = (0 until 14).map { ScreenNode(text = "row $it", bounds = Box(40, 100 + it * 120, 700, 180 + it * 120)) }
    private val screen = Screen("com.example", 1080, 2160, nodes)

    private fun perceiver(shoot: suspend () -> Capture, pixels: PixelReader? = null, pause: suspend (Long) -> Unit = { delay(5) }) =
        Perceiver(shoot, { screen }, scope, { now.get() }, setOf("row"), pixels, pause)

    @Test
    fun `a look makes a percept and keeps the picture, the next look lets the old one go`() = runBlocking {
        val shots = ArrayList<FakeShot>()
        val p = perceiver({ Capture.Got(FakeShot(glance(shots.size, now.get())).also { shots += it }) })
        assertNull(p.latest())
        p.tick()
        assertNotNull(p.latest())
        assertEquals(Change.Kind.FIRST, p.latest()!!.change.kind)
        now.addAndGet(1_000)
        p.tick()
        assertTrue(shots[0].closed)
        assertFalse(shots[1].closed)
        assertEquals(2, p.looks)
        val frame = p.frame(Box(10, 0, 20, 20))
        assertTrue(frame is PhoneTime.Frame.Taken)
        assertEquals(10, (frame as PhoneTime.Frame.Taken).bytes.last().toInt())
        p.close()
        assertTrue(shots[1].closed)
        assertNull(p.latest())
    }

    @Test
    fun `now takes a fresh look only when the last is old`() = runBlocking {
        val count = AtomicInteger()
        val p = perceiver({ Capture.Got(FakeShot(glance(0, now.get()))).also { count.incrementAndGet() } })
        p.now()
        p.now()
        assertEquals(1, count.get())
        now.addAndGet(Perceiver.FRESH + 1)
        p.now()
        assertEquals(2, count.get())
        p.close()
    }

    @Test
    fun `a protected window is seen as nothing and says so, and a refused capture is no fault where it only asks her to wait`() = runBlocking {
        var next: Capture = Capture.Hidden
        val p = perceiver({ next })
        p.tick()
        assertTrue(p.hidden())
        assertNull(p.latest())
        assertTrue(p.frame() is PhoneTime.Frame.Hidden)
        next = Capture.None("too soon", soon = true)
        p.tick()
        assertEquals(Perceiver.BASE_GAP, p.gap())
        next = Capture.None("no window")
        p.tick()
        p.tick()
        assertTrue(p.gap() > Perceiver.BASE_GAP)
        assertTrue(p.frame().let { it is PhoneTime.Frame.None && it.why == "no window" } || p.frame() is PhoneTime.Frame.Hidden)
        p.close()
    }

    @Test
    fun `it looks again by itself until it is closed, quicker while things move and slower while they are still`() = runBlocking {
        val n = AtomicInteger()
        val p = perceiver({ Capture.Got(FakeShot(glance(n.getAndIncrement() * 5, now.addAndGet(700)))) })
        p.start()
        withTimeoutOrNull2(3_000) { p.looks >= 4 }
        assertTrue("looks ${p.looks}", p.looks >= 4)
        assertEquals(Change.Kind.SCROLLED, p.latest()!!.change.kind)
        assertEquals(Perceiver.BUSY_GAP, p.gap())
        p.close()
        val after = p.looks
        delay(100)
        assertEquals(after, p.looks)
        val still = perceiver({ Capture.Got(FakeShot(glance(0, now.addAndGet(100)))) })
        repeat(7) { still.tick() }
        assertEquals(Perceiver.STILL_GAP, still.gap())
        still.close()
    }

    @Test
    fun `where the node tree says too little the picture is read once per look`() = runBlocking {
        val reads = AtomicInteger()
        val reader = object : PixelReader {
            override suspend fun read(shot: Shot): List<ScreenNode> {
                reads.incrementAndGet()
                return listOf(ScreenNode(text = "TikTok", bounds = Box(100, 200, 300, 260), clickable = true))
            }
        }
        val p = perceiver({ Capture.Got(FakeShot(glance(0, now.get()))) }, pixels = reader)
        assertTrue(p.pixelNodes().isEmpty())
        p.tick()
        assertEquals("TikTok", p.pixelNodes().single().text)
        p.pixelNodes()
        assertEquals(1, reads.get())
        now.addAndGet(1_000)
        p.tick()
        p.pixelNodes()
        assertEquals(2, reads.get())
        p.close()
    }

    private suspend fun withTimeoutOrNull2(millis: Long, until: () -> Boolean) {
        val end = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < end && !until()) delay(10)
    }
}
