package com.opendroid.ai.core.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The app's one resumable download of a file of known size: the on-device models
 * (ModelDownloadWorker) and her ears' models (EarsModelWorker) both come down through it.
 *
 * One GET of [fetch]'s url into a partial file, picking up where an earlier try stopped (a
 * Range request whose answer is appended only when it is a 206 whose Content-Range starts
 * where the file ends; a 200 starts the file over). No cookie is sent or kept, redirects
 * are followed but never from https down to http, and with [httpsOnly] every hop must be
 * https. A body longer than the size it was given is cut off and thrown away. What arrives
 * is not trusted until the caller has checked its SHA-256.
 */
class ResumableDownload(
    client: OkHttpClient,
    /** Only https, at every hop. Off only in tests against a local server. */
    private val httpsOnly: Boolean = true,
    /** The User-Agent sent, or null for the client's own. */
    private val userAgent: String? = null,
) {

    private val http = client.newBuilder()
        .followRedirects(true)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        // A file of gigabytes takes as long as it takes: only a stalled read ends it.
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    /** How a fetch ended. */
    sealed class Outcome {
        /** The partial file holds the whole file (its size matches; its hash is the caller's to check). */
        data object Done : Outcome()

        /**
         * Stopped by keepGoing, the connection dropped ([cause]), or the body ended short:
         * what came is kept on the disk for the next try.
         */
        data class Interrupted(val cause: IOException? = null) : Outcome()

        /** The server answered with something that is not the file: its HTTP code, or [NOT_HTTPS], [TOO_LONG], [BAD_RANGE]. */
        data class Refused(val code: Int) : Outcome()
    }

    /**
     * Fetches [url], [size] bytes, into [partial], with [headers] besides the Range. [progress]
     * is told the bytes on the disk so far, about every [PROGRESS_STEP] and at the end. Network
     * trouble throws nothing: it is [Outcome.Interrupted].
     */
    suspend fun fetch(
        url: String,
        size: Long,
        partial: File,
        headers: Map<String, String> = emptyMap(),
        keepGoing: () -> Boolean,
        progress: suspend (Long) -> Unit
    ): Outcome = withContext(Dispatchers.IO) {
        if (partial.length() > size) partial.delete()
        if (partial.exists() && partial.length() == size) return@withContext Outcome.Done
        val from = if (partial.exists()) partial.length() else 0L
        val request = Request.Builder()
            .url(url)
            .apply {
                userAgent?.let { header("User-Agent", it) }
                headers.forEach { (name, value) -> header(name, value) }
                if (from > 0) header("Range", "bytes=$from-")
            }
            .build()
        try {
            http.newCall(request).execute().use { response ->
                if (httpsOnly && (!request.url.isHttps || !response.request.url.isHttps)) return@withContext Outcome.Refused(NOT_HTTPS)
                if (!response.isSuccessful) return@withContext Outcome.Refused(response.code)
                val ranged = response.code == 206
                // A part of the file that does not start where ours ends would be written in the wrong place.
                if (ranged && (from == 0L || response.header("Content-Range")?.startsWith("bytes $from-") != true)) {
                    return@withContext Outcome.Refused(BAD_RANGE)
                }
                val append = from > 0 && ranged
                if (!append) partial.delete()
                var have = if (append) from else 0L
                FileOutputStream(partial, append).use { out ->
                    val input = response.body.byteStream()
                    val buffer = ByteArray(1 shl 16)
                    var lastTold = have
                    while (true) {
                        if (!keepGoing()) {
                            out.fd.sync()
                            return@withContext Outcome.Interrupted()
                        }
                        val n = try {
                            input.read(buffer)
                        } catch (e: IOException) {
                            // A drop in the middle keeps every byte already written.
                            out.fd.sync()
                            throw e
                        }
                        if (n < 0) break
                        if (have + n > size) {
                            // More than the file it should be: not it.
                            out.close()
                            partial.delete()
                            return@withContext Outcome.Refused(TOO_LONG)
                        }
                        out.write(buffer, 0, n)
                        have += n
                        if (have - lastTold >= PROGRESS_STEP) {
                            progress(have)
                            lastTold = have
                        }
                    }
                    out.fd.sync()
                }
                progress(have)
                if (have == size) Outcome.Done else Outcome.Interrupted()
            }
        } catch (e: IOException) {
            Outcome.Interrupted(e)
        }
    }

    companion object {
        /** How many bytes come between two calls of the progress. */
        const val PROGRESS_STEP = 1L shl 20

        /** [Outcome.Refused.code] for a hop that was not https. */
        const val NOT_HTTPS = -1

        /** [Outcome.Refused.code] for a body longer than the file. */
        const val TOO_LONG = -2

        /** [Outcome.Refused.code] for a 206 whose Content-Range does not start where the partial file ends. */
        const val BAD_RANGE = -3
    }
}
