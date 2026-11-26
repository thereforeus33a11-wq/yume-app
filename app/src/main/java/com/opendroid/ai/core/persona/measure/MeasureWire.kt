package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.llm.providers.cancellable
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream

/**
 * How "Measure her brain" talks to Venice: a GET of one of its lists, and a streamed chat
 * completion whose lines are handed over the moment each arrives, with the time it came.
 * Nothing here logs or keeps what is sent or what comes back (I8).
 */
interface MeasureWire {

    /** GET [path] under Venice's API: the status (0 when nothing came back) and the start of the body. */
    suspend fun get(path: String): Answer

    /**
     * POSTs [body] to chat completions, gzip-compressed with `Content-Encoding: gzip` when
     * [gzip], and hands each line of the answer to [line] with the time it came (on the
     * clock of [nanos]). An answer that is not a success is not read as a stream: its start is
     * kept in [Streamed.errorBody] for the measure to judge, and is never shown or logged.
     */
    suspend fun stream(body: ByteArray, gzip: Boolean, line: (String, Long) -> Unit): Streamed

    /** The clock the times are on. */
    fun nanos(): Long

    class Answer(val code: Int, val body: String)

    /** How one streamed call went: its status, the times it was sent, answered and done, what was sent, and the limits Venice reported. */
    class Streamed(
        /** The HTTP status; 0 when no answer came. */
        val code: Int,
        val startNanos: Long,
        /** When the last byte of the request was sent; null where that was not seen. */
        val bodySentNanos: Long?,
        /** When the answer's headers began to come; null where none came. */
        val headersNanos: Long?,
        val endNanos: Long,
        /** The bytes of the request body as sent (compressed, where it was). */
        val bytesSent: Int,
        val limits: RateLimits.Headers?,
        /** The start of an answer that was not a success, for judging it; empty otherwise. */
        val errorBody: String,
        /** The kind of failure where no answer came (an exception's class name); null otherwise. */
        val failure: String?
    ) {
        val ok: Boolean get() = code in 200..299
    }

    companion object {
        /** Venice's API, the one place a measure goes. */
        const val BASE = "https://${VenicePrivateTier.HOST}/api/v1"

        /** Its list of text models. */
        const val MODELS_PATH = "models?type=text"

        /** The limits on his key. */
        const val LIMITS_PATH = "api_keys/rate_limits"

        /** How much of a list or an error answer is read. */
        const val MAX_BODY = 4_000_000

        /** [bytes] gzip-compressed. */
        fun gzip(bytes: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(bytes.size / 3 + 64)
            GZIPOutputStream(out).use { it.write(bytes) }
            return out.toByteArray()
        }
    }
}

/**
 * [MeasureWire] on OkHttp, with his Venice [key], at [base] (Venice's API; a test server in
 * the tests). It shares the app's connection pool, so the connection to Venice stays warm
 * from one call to the next, as her beats will have it; no cache, no cookies and no
 * redirects. The times come from OkHttp's own events on the call.
 */
class OkHttpMeasureWire(
    client: OkHttpClient,
    private val key: String,
    private val base: String = MeasureWire.BASE,
    private val clock: () -> Long = System::nanoTime
) : MeasureWire {

    private val http = client.newBuilder()
        .cache(null)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .readTimeout(READ_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(READ_SECONDS, TimeUnit.SECONDS)
        .callTimeout(CALL_SECONDS, TimeUnit.SECONDS)
        .build()

    override fun nanos(): Long = clock()

    override suspend fun get(path: String): MeasureWire.Answer = try {
        val request = Request.Builder().url("${base.trimEnd('/')}/$path")
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .get()
            .build()
        http.cancellable(request) { response -> MeasureWire.Answer(response.code, response.body.string().take(MeasureWire.MAX_BODY)) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        MeasureWire.Answer(0, "")
    }

    override suspend fun stream(body: ByteArray, gzip: Boolean, line: (String, Long) -> Unit): MeasureWire.Streamed {
        val sent = if (gzip) MeasureWire.gzip(body) else body
        val bodySent = AtomicLong(UNSEEN)
        val headers = AtomicLong(UNSEEN)
        val listener = object : EventListener() {
            override fun requestBodyEnd(call: Call, byteCount: Long) = bodySent.set(clock())
            override fun responseHeadersStart(call: Call) = headers.set(clock())
        }
        val request = Request.Builder().url("${base.trimEnd('/')}/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Accept", "text/event-stream")
            // An answer compressed on the way would come in bursts and blur the first token's time.
            .header("Accept-Encoding", "identity")
            .apply { if (gzip) header("Content-Encoding", "gzip") }
            .post(sent.toRequestBody(JSON))
            .build()
        val start = clock()
        fun seen(value: AtomicLong) = value.get().takeIf { it != UNSEEN }
        return try {
            http.newBuilder().eventListener(listener).build().cancellable(request) { response ->
                val limits = RateLimits.fromHeaders { response.header(it) }
                if (!response.isSuccessful) {
                    MeasureWire.Streamed(response.code, start, seen(bodySent), seen(headers), clock(), sent.size, limits, response.body.string().take(ERROR_BODY), null)
                } else {
                    val source = response.body.source()
                    while (true) {
                        val next = source.readUtf8Line() ?: break
                        line(next, clock())
                    }
                    MeasureWire.Streamed(response.code, start, seen(bodySent), seen(headers), clock(), sent.size, limits, "", null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            MeasureWire.Streamed(0, start, seen(bodySent), seen(headers), clock(), sent.size, null, "", e.javaClass.simpleName)
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val UNSEEN = Long.MIN_VALUE
        const val READ_SECONDS = 60L
        const val CALL_SECONDS = 180L
        const val ERROR_BODY = 4_000
    }
}
