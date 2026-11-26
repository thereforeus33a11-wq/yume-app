package com.opendroid.ai.core.persona.measure

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.zip.GZIPInputStream

/** The measure's line to Venice on OkHttp: each line of a stream handed over as it comes, gzip bodies as sent, and failures as statuses. */
class MeasureWireTest {

    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val wire = OkHttpMeasureWire(OkHttpClient(), key = "test-key", base = server.url("/api/v1").toString())

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `a stream's lines come one by one, timed, with the limits Venice reported`() = runBlocking {
        val sse = listOf(
            """data: {"choices":[{"delta":{"content":"hu"}}]}""",
            "",
            """data: {"choices":[{"delta":{"content":"sh"}}]}""",
            "",
            """data: {"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":2,"prompt_tokens_details":{"cached_tokens":8}}}""",
            "",
            "data: [DONE]",
            ""
        ).joinToString("\n")
        server.enqueue(
            MockResponse.Builder().code(200).body(sse)
                .addHeader("Content-Type", "text/event-stream")
                .addHeader("x-ratelimit-remaining-requests", "499")
                .addHeader("x-ratelimit-limit-requests", "500")
                .build()
        )
        val lines = ArrayList<Pair<String, Long>>()
        val reader = StreamReader()
        val streamed = wire.stream("""{"model":"m"}""".toByteArray(), gzip = false) { line, at ->
            lines += line to at
            reader.line(line, at)
        }
        assertEquals(200, streamed.code)
        assertTrue(streamed.ok)
        assertEquals(7, lines.size)
        assertTrue(lines.zipWithNext().all { (a, b) -> b.second >= a.second })
        assertTrue(lines.first().second >= streamed.startNanos && lines.last().second <= streamed.endNanos)
        assertTrue(streamed.bodySentNanos != null && streamed.headersNanos != null)
        assertEquals(RateLimits.Headers(500, 499, null, null), streamed.limits)
        val record = reader.record(streamed.startNanos, streamed.endNanos)
        assertEquals("hush", record.content)
        assertEquals(8, record.cachedTokens)
        val sent = server.takeRequest()
        assertEquals("/api/v1/chat/completions", sent.url.encodedPath)
        assertEquals("Bearer test-key", sent.headers["Authorization"])
        assertEquals("text/event-stream", sent.headers["Accept"])
        assertEquals("identity", sent.headers["Accept-Encoding"])
        assertEquals(null, sent.headers["Content-Encoding"])
        assertEquals("""{"model":"m"}""", sent.body?.utf8())
    }

    @Test
    fun `a gzip body goes compressed, marked so, and holds the same request`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(415).body("""{"error":"unsupported content encoding"}""").build())
        val body = ("""{"model":"m","messages":[""" + List(200) { """{"role":"user","content":"line $it"}""" }.joinToString(",") + "]}").toByteArray()
        val streamed = wire.stream(body, gzip = true) { _, _ -> error("a failure is not read as a stream") }
        assertEquals(415, streamed.code)
        assertTrue(streamed.errorBody.contains("unsupported content encoding"))
        assertTrue(streamed.bytesSent < body.size)
        val sent = server.takeRequest()
        assertEquals("gzip", sent.headers["Content-Encoding"])
        val unpacked = GZIPInputStream(sent.body!!.toByteArray().inputStream()).readBytes()
        assertEquals(body.decodeToString(), unpacked.decodeToString())
        assertEquals(streamed.bytesSent, sent.body!!.size)
    }

    @Test
    fun `a list is read with the key, and no answer at all is status 0`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).body("""{"data":[]}""").build())
        val answer = wire.get(MeasureWire.MODELS_PATH)
        assertEquals(200, answer.code)
        assertEquals("""{"data":[]}""", answer.body)
        val sent = server.takeRequest()
        assertEquals("/api/v1/models", sent.url.encodedPath)
        assertEquals("text", sent.url.queryParameter("type"))
        assertEquals("Bearer test-key", sent.headers["Authorization"])
        server.close()
        val gone = OkHttpMeasureWire(OkHttpClient(), "k", base = "http://127.0.0.1:1/api/v1")
        assertEquals(0, gone.get(MeasureWire.LIMITS_PATH).code)
        val failed = gone.stream("{}".toByteArray(), gzip = false) { _, _ -> }
        assertEquals(0, failed.code)
        assertTrue(failed.failure != null)
        assertEquals("https://api.venice.ai/api/v1", MeasureWire.BASE)
    }
}
