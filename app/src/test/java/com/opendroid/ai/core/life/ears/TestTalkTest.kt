package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** His recording for the listening round, decoded in memory: the pure parts, and that nothing of it is written. */
class TestTalkTest {

    @Test
    fun `channels are averaged into one, and 16-bit samples read as -1 to 1`() {
        assertArrayEquals(floatArrayOf(0.5f, -0.25f), TestTalk.downmix(floatArrayOf(1f, 0f, -0.5f, 0f), 2), 0f)
        assertArrayEquals(floatArrayOf(0.2f, 0.3f), TestTalk.downmix(floatArrayOf(0.2f, 0.3f), 1), 0f)
        assertArrayEquals(floatArrayOf(1f / 3), TestTalk.downmix(floatArrayOf(1f, 0f, 0f), 3), 1e-6f)
        assertArrayEquals(floatArrayOf(-1f, 0f, 0.5f), TestTalk.floatsOf(shortArrayOf(-32768, 0, 16384)), 0f)
    }

    @Test
    fun `the pieces are joined in order, no longer than the limit`() {
        val joined = TestTalk.join(listOf(floatArrayOf(1f, 2f), floatArrayOf(3f, 4f, 5f)), 4)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f), joined, 0f)
        assertEquals(5, TestTalk.join(listOf(floatArrayOf(1f, 2f), floatArrayOf(3f, 4f, 5f)), 99).size)
        assertTrue(TestTalk.MAX_SECONDS >= 60 && TestTalk.MIN_SECONDS >= 2)
    }

    @Test
    fun `his recording is only read, and nothing of it is written anywhere`() {
        val source = File("src/main/java/com/opendroid/ai/core/life/ears/TestTalk.kt").readText()
        for (writer in listOf("FileOutputStream", "openOutputStream", "writeBytes", "takePersistableUriPermission", "AudioRecord")) {
            assertTrue(writer, !source.contains(writer))
        }
        assertTrue(source.contains("extractor.setDataSource(context, uri, null)"))
    }
}
