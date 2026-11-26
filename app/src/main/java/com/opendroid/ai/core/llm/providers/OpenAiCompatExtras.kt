package com.opendroid.ai.core.llm.providers

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.resolvedCloudTimeoutSeconds
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Small accommodations for hosted OpenAI-compatible endpoints that the stock request
 * shape (model, messages, temperature, max_tokens) does not cover.
 */
internal object OpenAiCompatExtras {

    /**
     * Keys the app owns. No extra body can replace them: the app decides itself whether a
     * reply comes as one JSON document or as a stream it reads as it arrives, and when a
     * plan must come back as JSON.
     */
    private val RESERVED_KEYS = setOf("model", "messages", "stream", "stream_options", "response_format")

    /**
     * The limit on the length of a reply, under the two names hosts know it by. It is one
     * setting: a request that carried both would be turned down by some hosts and would
     * follow the larger one on others.
     */
    private val TOKEN_LIMIT_KEYS = setOf("max_tokens", "max_completion_tokens")

    /**
     * Also kept from a provider's stored options, which ride on every request to that
     * provider: the planner and the classifier depend on their own low temperature and
     * token limits. Options given for one request (the persona's reply) may set them.
     */
    private val PROVIDER_LEVEL_RESERVED_KEYS = setOf("temperature") + TOKEN_LIMIT_KEYS

    private val GSON = Gson()

    private val LEADING_REASONING_BLOCK =
        Regex("""^\s*<(think|thinking|reasoning)>.*?</\1>\s*""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val UNCLOSED_REASONING =
        Regex("""^\s*<(think|thinking|reasoning)>(?:[ \t]*\r?\n|\S).*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val REASONING_TAG = Regex("""<(/?)(think|thinking|reasoning)>""", RegexOption.IGNORE_CASE)

    /** An opening reasoning tag at the very start of a reply, with nothing but space before it. */
    private val REASONING_OPENING = Regex("""^\s*<(think|thinking|reasoning)>""", RegexOption.IGNORE_CASE)

    /** The longest opening tag, for a reader that has to decide on the first few characters of a stream. */
    const val LONGEST_REASONING_OPENING = "<reasoning>".length

    /** True when [head], the start of a reply, opens with a reasoning tag. */
    fun startsWithReasoning(head: String): Boolean = REASONING_OPENING.containsMatchIn(head)

    /**
     * Removes a model's visible reasoning from [content]. Some models put their scratch
     * work inline before the answer; left in, it would be shown in chat, read aloud, sent
     * in auto-replies and can break the plan JSON it precedes.
     *
     * Called in one place, [com.opendroid.ai.core.llm.WrappedLLMProvider], so that it holds
     * for every provider, the local ones included.
     */
    fun stripReasoning(content: String): String {
        val rest = dropOrphanedReasoning(content)
        if (!rest.trimStart().startsWith("<")) return rest
        // Inline reasoning always comes first. Only leading blocks go; a tag further in is
        // part of the answer (plan text, XML, a sentence about the tag) and is left alone.
        var answer = rest
        while (true) {
            val block = LEADING_REASONING_BLOCK.find(answer) ?: break
            answer = answer.substring(block.range.last + 1)
        }
        if (answer.length == rest.length) {
            // An opening tag that never closed, with the reasoning starting right behind it
            // or on the next line: the reply was cut off while still reasoning and holds no
            // answer. ("<think> is the tag for ..." is a sentence, and is kept.)
            return UNCLOSED_REASONING.replace(rest, "")
        }
        return UNCLOSED_REASONING.replace(answer, "").trimStart()
    }

    /**
     * A server whose chat template writes the opening tag itself returns the reasoning, a
     * closing tag with no opening one before it, and then the answer. Everything up to
     * and including that closing tag is reasoning and goes. A closing tag that has its
     * opening tag in front of it is left to [stripReasoning].
     *
     * A template sets that tag hard against the answer, or ends or begins a line with it.
     * A closing tag in the middle of a line that goes on the way a sentence does, with a
     * space or a punctuation mark and more words, is somebody writing about the tag
     * ("thats the </think> thing it leaks"), and what stands in front of it is the reply
     * itself. That is left alone.
     */
    private fun dropOrphanedReasoning(content: String): String {
        val first = REASONING_TAG.find(content) ?: return content
        val isClosing = first.groupValues[1].isNotEmpty()
        if (!isClosing) return content
        val sameLineBefore = content.substring(0, first.range.first).substringAfterLast('\n')
        val sameLineAfter = content.substring(first.range.last + 1).substringBefore('\n')
        val inASentence = sameLineBefore.isNotBlank() && sameLineAfter.isNotBlank() &&
            (sameLineAfter.first().isWhitespace() || sameLineAfter.first() in SENTENCE_MARKS)
        return if (inASentence) content else content.substring(first.range.last + 1).trimStart()
    }

    /** What can follow a word inside a sentence, where an answer never starts. */
    private const val SENTENCE_MARKS = ",.;:!?)'\""

    /** True when [baseUrl] is an address at Venice: the host is venice.ai or ends in .venice.ai. */
    fun isVeniceHost(baseUrl: String?): Boolean {
        val host = baseUrl?.trim()?.toHttpUrlOrNull()?.host ?: return false
        return host == "venice.ai" || host.endsWith(".venice.ai")
    }

    /**
     * What this build puts into every request to [baseUrl] before the owner has typed
     * anything. Venice adds a system prompt of its own in front of the one it is sent
     * unless a request says not to: a second voice telling the model how to behave. The
     * owner can still switch it back on in the provider's options.
     */
    private fun appDefaults(baseUrl: String?): JsonObject? {
        if (!isVeniceHost(baseUrl)) return null
        return JsonObject().apply {
            add("venice_parameters", JsonObject().apply { addProperty("include_venice_system_prompt", false) })
        }
    }

    /**
     * What a call in her own voice puts in at [baseUrl] when the owner typed no options of
     * hers ([com.opendroid.ai.core.llm.LLMRequest.thinkingOff]): Venice is asked to have
     * the model answer without thinking in secret first, and to send back no thinking.
     * A model that thinks before every answer otherwise works through every rule of her
     * card before it writes a word, and what is left is the shortest, flattest line that
     * breaks none of them. Only these two switches: both are plain true or false and say
     * nothing about anyone. Null anywhere but at Venice, where they mean nothing.
     */
    fun thinkingOffDefaults(baseUrl: String?): JsonObject? {
        if (!isVeniceHost(baseUrl)) return null
        return JsonObject().apply {
            add("venice_parameters", JsonObject().apply {
                addProperty("disable_thinking", true)
                addProperty("strip_thinking_response", true)
            })
        }
    }

    /**
     * Adds extra request options to [body], from three places laid over each other:
     * this build's defaults for [baseUrl], then the options stored for the provider
     * ([providerJson]), then the ones given for this request ([requestJson]). A later
     * layer wins key by key, and where both hold a JSON object under the same key (as
     * under `venice_parameters`) the entries add up instead of the object being replaced.
     *
     * Anything that is not a JSON object is ignored, so a typo in one field costs only
     * that field: a per-request line that does not parse leaves the provider's options in
     * force. The same holds one level down: where a layer below holds a JSON object under
     * a key, a later value under that key that is not an object (`null`, a word, a list)
     * is ignored and does not take the object's entries out with it, and neither does a
     * `null` written for one entry inside the object. Otherwise a slip under
     * `venice_parameters` would silently bring back the host's own system prompt, which
     * is switched off by an entry there, in so many words, when that is wanted.
     * The request's own options may set the temperature and the token limit unless
     * [requestKeepsOwnSampling] says the caller chose those on purpose. The token limit
     * counts under either of its names, and whichever name is given last is the one sent.
     *
     * With [thinkingOff] the switches of [thinkingOffDefaults] go in right above this
     * build's defaults: under everything the owner typed, so that what he set for the
     * provider, or for her, wins entry by entry.
     */
    fun mergeExtraBody(
        body: MutableMap<String, Any>,
        providerJson: String?,
        requestJson: String? = null,
        baseUrl: String? = null,
        requestKeepsOwnSampling: Boolean = false,
        thinkingOff: Boolean = false
    ) {
        appDefaults(baseUrl)?.let { layer(body, it, skip = emptySet()) }
        if (thinkingOff) thinkingOffDefaults(baseUrl)?.let { layer(body, it, skip = emptySet()) }
        parseObject(providerJson)?.let { layer(body, it, skip = RESERVED_KEYS + PROVIDER_LEVEL_RESERVED_KEYS) }
        parseObject(requestJson)?.let {
            layer(body, it, skip = if (requestKeepsOwnSampling) RESERVED_KEYS + PROVIDER_LEVEL_RESERVED_KEYS else RESERVED_KEYS)
        }
    }

    private fun layer(body: MutableMap<String, Any>, extra: JsonObject, skip: Set<String>) {
        for ((key, value) in extra.entrySet()) {
            if (key in skip) continue
            // A plain value where an object already stands is a slip, not a setting.
            val existing = body[key]
            if (!value.isJsonObject && (existing is JsonObject || existing is Map<*, *>)) continue
            // One limit under two names: naming it one way takes the other way out.
            if (key in TOKEN_LIMIT_KEYS) body.keys.removeAll(TOKEN_LIMIT_KEYS - key)
            body[key] = mergedOneLevel(existing, value)
        }
    }

    /**
     * [added] over [existing]: two JSON objects are joined entry by entry, anything else
     * is replaced. An entry of [added] that is `null` is left out of the join. A null is
     * never written into the request, so laid over an entry it would only take that
     * entry away: the layer below stands instead.
     */
    internal fun mergedOneLevel(existing: Any?, added: JsonElement): Any {
        if (!added.isJsonObject) return added
        val base = when (existing) {
            is JsonObject -> existing
            is Map<*, *> -> GSON.toJsonTree(existing).takeIf { it.isJsonObject }?.asJsonObject
            else -> null
        } ?: return added
        return base.deepCopy().apply {
            for ((name, entry) in added.asJsonObject.entrySet()) {
                if (!entry.isJsonNull) add(name, entry)
            }
        }
    }

    /** True when [extraJson] is blank or a JSON object, for the Settings field's error state. */
    fun isValidExtraBody(extraJson: String?): Boolean =
        extraJson.isNullOrBlank() || parseObject(extraJson) != null

    internal fun parseObject(json: String?): JsonObject? {
        if (json.isNullOrBlank()) return null
        return try {
            JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
        } catch (e: Exception) {
            null
        }
    }

    /**
     * The shared client's 15-second read limit is short for a hosted model that answers
     * in one piece. Connect keeps the shared limit; read and write follow the setting.
     * newBuilder() shares the connection pool, unless [pool] gives one of its own.
     */
    fun httpClientFor(client: OkHttpClient, config: LLMConfig, pool: ConnectionPool? = null): OkHttpClient {
        val seconds = config.resolvedCloudTimeoutSeconds().toLong()
        return client.newBuilder()
            .readTimeout(seconds, TimeUnit.SECONDS)
            .writeTimeout(seconds, TimeUnit.SECONDS)
            // The read limit starts again with every piece that arrives, so a reply that
            // is streamed in a trickle would never run into it. This bounds the whole call.
            .callTimeout(seconds * WHOLE_CALL_FACTOR, TimeUnit.SECONDS)
            .apply { if (pool != null) connectionPool(pool) }
            .build()
    }

    private const val WHOLE_CALL_FACTOR = 5L

    /**
     * The fields that let a host keep the start of her prompt cached between her calls
     * (CONTINUOUS_PLAN §2.4), as top-level fields of the request: `prompt_cache_key`, her
     * stream id for the day ([com.opendroid.ai.core.llm.HerStreamId]), and, where [extended]
     * ([keepsLonger]: he chose it, his decision 7, and the call is one it covers),
     * `prompt_cache_retention: "extended"`. Otherwise the field is left out and the host
     * keeps its own default (a few minutes at Venice).
     *
     * Only at Venice, which documents both, and only for a request of hers: nothing else
     * shares her prompt. Empty otherwise. The owner's own options are laid over these.
     */
    fun promptCacheFields(baseUrl: String?, persona: Boolean, streamId: String, extended: Boolean): Map<String, Any> {
        if (!persona || !isVeniceHost(baseUrl) || streamId.isBlank()) return emptyMap()
        return buildMap {
            put("prompt_cache_key", streamId)
            if (extended) put("prompt_cache_retention", EXTENDED_RETENTION)
        }
    }

    /**
     * Whether [request] asks the host to keep its prompt cached longer ([extended] of
     * [promptCacheFields]). Only where he chose it ([chosen], his decision 7), and only for
     * what the plan's decision 7 recommends it for: her own time, with no sound and no
     * picture. That is a moment of her own or a step of an outing of hers
     * ([LLMRequest.ownMoment]) whose turns carry text alone. Her replies to him (while they
     * talk), a beat of her stream while she is with him ([LLMRequest.withHim]) and any call
     * with a picture or a sound in it stay on the host's default.
     *
     * The host keeps the whole prompt of such a call: what it holds of him included (what
     * she remembers of him, the recent talk, the phone's record). The switch's hint says so.
     */
    fun keepsLonger(request: LLMRequest, chosen: Boolean): Boolean =
        chosen && request.persona && request.ownMoment && !request.withHim &&
            request.messages.all { it.imageBase64 == null && it.moreImagesBase64.isEmpty() && it.audioBase64 == null && it.audioClips.isEmpty() }

    /** Venice's word for keeping a cached prompt longer than its default (up to about a day). */
    const val EXTENDED_RETENTION = "extended"
}

/** Adds the key to this request. A server on the owner's own machine may want none: then no header is sent. */
internal fun Request.Builder.bearer(apiKey: String): Request.Builder =
    if (apiKey.isBlank()) this else header("Authorization", "Bearer $apiKey")

/**
 * Sends [request] and hands the response to [read], so that cancelling the coroutine ends
 * the call at once.
 *
 * OkHttp's blocking `execute()` knows nothing of coroutines. After Stop, or when the owner
 * sends a new message, it went on waiting for the model for as long as the timeout allows,
 * and the chat stayed locked behind it. Here cancelling cancels the call itself, which
 * also breaks off a body that is still being read (a streamed reply included). [read]
 * runs on OkHttp's own thread and may block; the response is closed when it returns.
 */
internal suspend fun <T> OkHttpClient.cancellable(request: Request, read: (Response) -> T): T {
    val call = newCall(request)
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                // After a cancellation this is the cancelled call reporting in: nobody waits for it.
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use(read)
                } catch (failure: Throwable) {
                    continuation.resumeWithException(failure)
                    return
                }
                continuation.resume(result)
            }
        })
    }
}

/** An answer whose head has arrived, still to be read, and the call it belongs to. */
internal class OpenedCall(val call: Call, val response: Response)

/**
 * Sends [request] and comes back as soon as the head of the answer is in, with its body
 * still to be read: for an answer that streams. Cancelling the coroutine while it waits
 * cancels the call. Whoever gets the [OpenedCall] closes its response, which
 * [OpenedCall.readLines] does.
 */
internal suspend fun OkHttpClient.opened(request: Request): OpenedCall {
    val call = newCall(request)
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                // Nobody waits for an answer that came after Stop: it is closed at once.
                continuation.resume(OpenedCall(call, response)) { _, opened, _ -> opened.response.close() }
            }
        })
    }
}

/**
 * Reads the body a line at a time and hands each line to [take] the moment it has arrived,
 * until the body ends or [take] returns false. The reading itself runs on the IO threads;
 * [take] runs in the caller's coroutine, so it may hand text on from there.
 *
 * Cancelling the coroutine cancels the call, which also breaks off a read that is waiting
 * for the next line: a read on a socket does not stop for a coroutine by itself. The
 * response is closed when this returns or throws; closed before its end, the rest of the
 * answer is not read, and the host is told to stop sending it.
 */
internal suspend fun OpenedCall.readLines(take: suspend (String) -> Boolean) {
    val finished = java.util.concurrent.atomic.AtomicBoolean(false)
    try {
        kotlinx.coroutines.coroutineScope {
            val stopper = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    if (!finished.get()) call.cancel()
                }
            }
            try {
                val source = response.body.source()
                while (true) {
                    val line = try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { source.readUtf8Line() }
                    } catch (e: IOException) {
                        // The call was cancelled because the coroutine was: that is Stop, not a failure.
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        throw e
                    } ?: break
                    if (!take(line)) break
                }
            } finally {
                finished.set(true)
                stopper.cancel()
            }
        }
    } finally {
        response.close()
    }
}
