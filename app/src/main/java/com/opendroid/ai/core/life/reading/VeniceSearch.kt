package com.opendroid.ai.core.life.reading

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.llm.providers.cancellable
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.PersonaSearch
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Venice web search for her outings (OWN_LIFE_PLAN phase 2), only where he switched it on
 * ([LLMConfig.personaSearch] VENICE): a `search` of hers, and the look-up of a `go: read`,
 * then go to Venice's search as well as to Wikipedia, at $0.01 each.
 *
 * - What goes out is her search words and nothing else ([body]): the words have passed
 *   [com.opendroid.ai.core.life.OutgoingGuard] first, in her reading space. It is not end to
 *   end encrypted: Venice and its search provider see the words.
 * - The request is Venice's documented one (docs.venice.ai, `POST /api/v1/augment/search`,
 *   read 2026-11-18): `query`, `limit` and `search_provider` "brave", Brave with zero data
 *   retention. Venice calls the endpoint experimental, so its answer is read leniently and
 *   anything unexpected comes back as unreadable, never as results.
 * - The key is her eyes' ([HerEyes.keyFor]): her own-time key where he set one, else his
 *   Venice provider's. It goes to api.venice.ai only, with no cache, no cookie jar and no
 *   redirect followed.
 * - Each request that leaves the phone is counted in her ledger as [OwnPurpose.PAID_SEARCH]
 *   at this call site, whatever came of it. One that never reached Venice is not.
 * - A result keeps its title, its https address, a short snippet and its date: other
 *   people's words, shown to her fenced like any list, and opened only by the fetch rules.
 */
@Singleton
class VeniceSearch internal constructor(
    base: OkHttpClient,
    private val settings: suspend () -> LLMConfig,
    private val ledger: OwnLedger,
    private val url: String = URL
) {
    @Inject
    constructor(client: OkHttpClient, settings: SettingsRepository, ledger: OwnLedger) : this(
        base = client,
        settings = { settings.llmConfig.first() },
        ledger = ledger
    )

    /** One result: other people's words, and where it opens. */
    data class Hit(val title: String, val url: String, val snippet: String, val date: String = "") {
        /** The site it is on, for her list and her log. */
        val site: String get() = url.toHttpUrlOrNull()?.host?.removePrefix("www.").orEmpty()
    }

    /** What a search came to. */
    sealed class Result {
        data class Found(val hits: List<Hit>) : Result()
        data object Empty : Result()

        /** Nothing came back that can be shown; [why] in words for her, [sent] when it left the phone. */
        data class Failed(val why: String, val sent: Boolean) : Result()

        /** Not switched on, or not possible as things are set: nothing was sent. */
        data object Off : Result()
    }

    private val client: OkHttpClient = base.newBuilder()
        .cache(null)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** Her search words searched on Venice, where [on] lets it. */
    suspend fun search(words: String): Result {
        val config = settings()
        if (!on(config)) return Result.Off
        val key = HerEyes.keyFor(config) ?: return Result.Off
        val query = words.trim().take(MAX_QUERY_CHARS)
        if (query.isEmpty()) return Result.Empty
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .post(body(query).toRequestBody(JSON_TYPE))
            .build()
        val answer = try {
            withContext(Dispatchers.IO) {
                client.cancellable(request) { response ->
                    (if (response.isSuccessful) response.body.string().take(MAX_ANSWER_CHARS) else null) to response.code
                }
            }
        } catch (e: CancellationException) {
            ledger.count(OwnPurpose.PAID_SEARCH)
            throw e
        } catch (e: UnknownHostException) {
            return Result.Failed("venice could not be reached", sent = false)
        } catch (e: ConnectException) {
            return Result.Failed("venice could not be reached", sent = false)
        } catch (e: javax.net.ssl.SSLHandshakeException) {
            return Result.Failed("venice could not be reached", sent = false)
        } catch (e: IOException) {
            ledger.count(OwnPurpose.PAID_SEARCH)
            return Result.Failed("the search to venice broke off", sent = true)
        }
        ledger.count(OwnPurpose.PAID_SEARCH)
        val (json, code) = answer
        if (json == null) return Result.Failed(statusWords(code), sent = true)
        val hits = parse(json) ?: return Result.Failed("venice's answer could not be read", sent = true)
        return if (hits.isEmpty()) Result.Empty else Result.Found(hits)
    }

    companion object {
        /** Venice's web search, as its API reference gives it. */
        const val URL = "https://api.venice.ai/api/v1/augment/search"

        /** Brave, with zero data retention: Venice's default, named so that it does not change under her. */
        const val PROVIDER = "brave"

        /** The results asked for: a list as long as a Wikipedia search's. */
        const val LIMIT = 8

        /** Venice takes at most 400 characters of query. */
        const val MAX_QUERY_CHARS = 400
        const val MAX_TITLE_CHARS = 200
        const val MAX_SNIPPET_CHARS = 300
        private const val MAX_ANSWER_CHARS = 200_000
        private const val TIMEOUT_SECONDS = 20L
        private val JSON_TYPE = "application/json".toMediaType()

        /** Whether a search may go to Venice as [config] stands: his switch, his privacy setting, and a key. */
        fun on(config: LLMConfig): Boolean =
            config.personaSearch == PersonaSearch.VENICE &&
                config.routePolicy != RoutePolicy.OWN_HARDWARE &&
                HerEyes.keyFor(config) != null

        /** The request: her words, how many results, and the provider. Nothing else. */
        fun body(query: String): String = buildJsonObject {
            put("query", query)
            put("limit", LIMIT)
            put("search_provider", PROVIDER)
        }.toString()

        private fun JsonElement?.obj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.text(key: String): String =
            get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim().orEmpty()

        /** Venice's results, https ones only, cut to size; null when [json] is not such an answer. */
        fun parse(json: String): List<Hit>? {
            val root = try {
                JsonParser.parseString(json).obj()
            } catch (e: Exception) {
                null
            } ?: return null
            val results = root.get("results")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            return results.mapNotNull { element ->
                val result = element.obj() ?: return@mapNotNull null
                val address = result.text("url")
                if (address.toHttpUrlOrNull()?.isHttps != true) return@mapNotNull null
                val title = oneLine(result.text("title")).take(MAX_TITLE_CHARS)
                if (title.isEmpty()) return@mapNotNull null
                Hit(title, address, oneLine(result.text("content")).take(MAX_SNIPPET_CHARS), oneLine(result.text("date")).take(40))
            }.distinctBy { it.url }.take(LIMIT)
        }

        private fun oneLine(text: String): String = text.replace(Regex("""\s+"""), " ").trim()

        private fun statusWords(code: Int): String = when (code) {
            401, 403 -> "venice did not take the key"
            402 -> "the venice balance is too low"
            429 -> "venice was busy"
            else -> "venice answered with an error"
        }
    }
}
