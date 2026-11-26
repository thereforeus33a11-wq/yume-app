package com.opendroid.ai.core.download

import com.opendroid.ai.core.life.ears.EarsFixtures
import com.opendroid.ai.core.life.ears.EarsModelWorker
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

/**
 * The app's one resumable download, as the on-device models and her ears' models use it:
 * resumed where it stopped, a range that does not fit refused, never longer than the file,
 * nothing about him sent.
 */
class ResumableDownloadTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val body = EarsFixtures.lcg(300_000, 5)
    private val partial: File get() = File(folder.root, "m.part")

    @After
    fun stop() = server.close()

    private fun fetch(
        size: Long = body.size.toLong(),
        keepGoing: () -> Boolean = { true },
        httpsOnly: Boolean = false,
        headers: Map<String, String> = emptyMap(),
        told: MutableList<Long> = mutableListOf()
    ) = runBlocking {
        ResumableDownload(OkHttpClient(), httpsOnly = httpsOnly, userAgent = EarsModelWorker.USER_AGENT)
            .fetch(server.url("/m.onnx").toString(), size, partial, headers, keepGoing) { told += it }
    }

    @Test
    fun `a whole file comes down, with a plain user agent and no cookie or referer`() {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body)).build())
        val told = mutableListOf<Long>()
        assertEquals(ResumableDownload.Outcome.Done, fetch(told = told))
        assertArrayEquals(body, partial.readBytes())
        assertEquals(body.size.toLong(), told.last())
        val request = server.takeRequest()
        assertEquals(EarsModelWorker.USER_AGENT, request.headers["User-Agent"])
        assertNull(request.headers["Cookie"])
        assertNull(request.headers["Referer"])
        assertNull(request.headers["Range"])
    }

    @Test
    fun `a download that stopped goes on from where it was, with the headers its caller gave`() {
        partial.writeBytes(body.copyOf(100_000))
        server.enqueue(
            MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 100000-${body.size - 1}/${body.size}")
                .body(Buffer().write(body.copyOfRange(100_000, body.size))).build()
        )
        assertEquals(ResumableDownload.Outcome.Done, fetch(headers = mapOf("Authorization" to "Bearer hf-token")))
        val request = server.takeRequest()
        assertEquals("bytes=100000-", request.headers["Range"])
        assertEquals("Bearer hf-token", request.headers["Authorization"])
        assertArrayEquals(body, partial.readBytes())
    }

    @Test
    fun `a server that ignores the range starts the file over`() {
        partial.writeBytes(ByteArray(1000) { 9 })
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body)).build())
        assertEquals(ResumableDownload.Outcome.Done, fetch())
        assertArrayEquals(body, partial.readBytes())
    }

    @Test
    fun `a part that does not start where the file stopped is refused, and the file is left for the caller`() {
        partial.writeBytes(body.copyOf(100_000))
        server.enqueue(
            MockResponse.Builder().code(206)
                .addHeader("Content-Range", "bytes 5-${body.size - 1}/${body.size}")
                .body(Buffer().write(body.copyOfRange(5, body.size))).build()
        )
        assertEquals(ResumableDownload.Outcome.Refused(ResumableDownload.BAD_RANGE), fetch())
        assertArrayEquals(body.copyOf(100_000), partial.readBytes())
    }

    @Test
    fun `a body that ends short is kept for the next try`() {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body.copyOf(1000))).build())
        assertEquals(ResumableDownload.Outcome.Interrupted(), fetch())
        assertEquals(1000L, partial.length())
    }

    @Test
    fun `more than the size is cut off and thrown away`() {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body)).build())
        assertEquals(ResumableDownload.Outcome.Refused(ResumableDownload.TOO_LONG), fetch(size = 1000))
        assertFalse(partial.exists())
    }

    @Test
    fun `a refusal is reported with its code, and a stop keeps what came`() {
        server.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(ResumableDownload.Outcome.Refused(404), fetch())
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body)).build())
        var calls = 0
        assertEquals(ResumableDownload.Outcome.Interrupted(), fetch(keepGoing = { ++calls < 2 }))
        assertTrue(partial.length() in 1 until body.size)
    }

    @Test
    fun `plain http is refused when only https is allowed, as on the phone`() {
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(body)).build())
        assertEquals(ResumableDownload.Outcome.Refused(ResumableDownload.NOT_HTTPS), fetch(httpsOnly = true))
    }

    @Test
    fun `both workers fetch through it, and no second downloader is left`() {
        val main = File("src/main/java/com/opendroid/ai")
        assertTrue(File(main, "core/llm/ModelDownloadWorker.kt").readText().contains("ResumableDownload(okHttpClient)"))
        assertTrue(File(main, "core/life/ears/EarsModelStore.kt").readText().contains("ResumableDownload(OkHttpClient(), userAgent = USER_AGENT)"))
        assertFalse(File(main, "core/life/ears/EarsDownload.kt").exists())
        assertFalse(File(main, "core/llm/ModelDownloadWorker.kt").readText().contains("FileOutputStream("))
    }
}
