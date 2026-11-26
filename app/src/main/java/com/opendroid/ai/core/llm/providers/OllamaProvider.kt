package com.opendroid.ai.core.llm.providers

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.opendroid.ai.core.llm.*
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.ProviderErrorDetail
import com.opendroid.ai.core.llm.error.toSafeProviderException
import com.opendroid.ai.core.util.UrlUtils
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.resolvedOllamaTimeoutSeconds
import com.opendroid.ai.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OllamaProvider @Inject constructor(
    private val client: OkHttpClient,
    private val settingsRepository: SettingsRepository
) : LLMProvider {

    override val name: String = "Ollama"
    override val availableModels: List<String> = listOf("llama3", "mistral", "phi3", "gemma", "codellama")

    private val gson = Gson()
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    // The largest context asked for so far, for each model at each address, while this
    // process lives.
    private val contextInUse = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * The context to ask for when a prompt needs [needed] tokens: the step that holds it,
     * and never less than this model was asked for before.
     *
     * Ollama loads a model again whenever a request names another context size than the
     * one the model is running with, and on a large model that takes many seconds. The
     * planner's prompt is short and her prompt is long, so a size that followed each
     * prompt would have the model loaded again on every turn between the two, and the
     * reply would look like a call that hangs. With a size that only ever grows, the
     * model is loaded again once at most per step.
     */
    internal fun contextFor(baseUrl: String, model: String, needed: Int): Int =
        noteContextInUse(baseUrl, model, contextSize(needed))

    /** Records that [model] is being asked for [size], and returns the largest size it has been asked for. */
    private fun noteContextInUse(baseUrl: String, model: String, size: Int): Int =
        contextInUse.merge("$baseUrl\n$model", size) { before, now -> maxOf(before, now) } ?: size

    // The context each model was built for, as its server says, for each model at each
    // address while this process lives. [CONTEXT_NOT_SAID] where the server did not say.
    private val builtForContext = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * The context [model] was built for, or null when the server does not say.
     *
     * Ollama runs a model with no more context than it was built for, whatever a request
     * asks for, and then cuts a longer prompt without a word. So for a prompt of hers the
     * size that is asked for is not enough to go by: what the model can hold is read from
     * the server (`POST /api/show`, the `<family>.context_length` entry of `model_info`),
     * once for each model at each address. The question carries the model's name and the
     * key and nothing of the prompt, and goes to the server the prompt would go to.
     */
    private suspend fun builtForContext(baseUrl: String, model: String, apiKey: String?): Int? {
        val key = "$baseUrl\n$model"
        builtForContext[key]?.let { known -> return known.takeIf { it != CONTEXT_NOT_SAID } }
        val said = try {
            val builder = Request.Builder()
                .url("$baseUrl/api/show")
                .post(gson.toJson(mapOf("model" to model, "name" to model)).toRequestBody(mediaType))
            if (!apiKey.isNullOrBlank()) builder.header("Authorization", "Bearer $apiKey")
            client.cancellable(builder.build()) { response ->
                // Only an answer about the model is one to remember. An error (a server
                // that is busy or still starting, a model it has not got yet, a relay in
                // between) says nothing about what the model holds, and remembering it
                // would switch this check off for as long as the app runs.
                if (response.isSuccessful) contextLengthIn(response.body.string()) ?: CONTEXT_NOT_SAID else null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A server that cannot be reached is found out by the request itself.
            null
        } ?: return null // Asked again next time.
        builtForContext[key] = said
        return said.takeIf { it != CONTEXT_NOT_SAID }
    }

    override suspend fun complete(request: LLMRequest): LLMResponse {
        val config = settingsRepository.llmConfig.first()
        val selectedModel = request.model?.takeIf { it.isNotBlank() } ?: ProviderCatalog.defaultModel(name)
        val baseUrl = UrlUtils.formatBaseUrl(
            request.providerConfig?.endpoint?.takeIf { it.isNotBlank() } ?: config.ollamaUrl,
            ""
        )
        if (baseUrl.isEmpty()) {
            throw IllegalStateException("Ollama server URL is not configured. Set it in Settings.")
        }
        val endpoint = "$baseUrl/api/chat"

        val startTime = System.currentTimeMillis()

        val messagesList = ollamaMessages(request.messages, request.systemPrompt)

        val options = mutableMapOf<String, Any>(
            "temperature" to request.temperature,
            "num_predict" to request.maxTokens
        )
        val requestBodyMap = mutableMapOf<String, Any>(
            "model" to selectedModel,
            "messages" to messagesList,
            "stream" to false,
            "options" to options
        )
        mergeExtras(
            requestBodyMap, options,
            config.extraBodyParams[name], request.extraBodyOverride, request.keepsOwnSampling
        )
        // Ollama cuts a prompt that is longer than its context, from the front and
        // without a word, and its default context is small. So the context is asked for
        // by the size of this prompt, in a few fixed steps and never smaller than what
        // this model was last asked for ([contextFor]). A size the owner set himself in
        // the options stands.
        val needed = contextNeeded(request)
        val ownerSet = (options["num_ctx"] as? com.google.gson.JsonElement)
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
        // The key the gate allowed for this address, which can be none; see CustomOpenAIProvider.
        val apiKey = (request.providerConfig?.apiKey ?: config.apiKeyFor(name, config.ollamaUrl)).takeIf { it.isNotBlank() }
        // Her card and notes are never cut to fit: a prompt of hers that will not go in
        // whole is not sent, and leaves no mark on what the model is asked for next.
        if (request.persona && needed > (ownerSet ?: MAX_CONTEXT)) {
            throw LLMErrorMapper.promptTooLarge(name, selectedModel)
        }
        // Nor is it sent to a model that was built for less than it needs: the server
        // would run that model with the smaller context and cut the prompt to it.
        if (request.persona) {
            val builtFor = builtForContext(baseUrl, selectedModel, apiKey)
            if (builtFor != null && needed > builtFor) throw LLMErrorMapper.promptTooLarge(name, selectedModel)
        }
        if (ownerSet == null) {
            options["num_ctx"] = contextFor(baseUrl, selectedModel, needed)
        } else {
            // His size is sent as he set it, and is what the model then runs with.
            noteContextInUse(baseUrl, selectedModel, ownerSet)
        }

        val bodyJson = gson.toJson(requestBodyMap)
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(bodyJson.toRequestBody(mediaType))

        // Add optional authorization if a bearer token key is configured
        if (!apiKey.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }

        return withContext(Dispatchers.IO) {
            // Cancelling ends the call: a cold model load can take minutes.
            httpClientFor(config).cancellable(requestBuilder.build()) { response ->
                if (!response.isSuccessful) {
                    throw response.toSafeProviderException(
                        provider = ProviderErrorDetail.Provider.OLLAMA,
                        request = request,
                        knownSecrets = listOfNotNull(apiKey)
                    )
                }
                val responseBody = response.body.string()
                if (responseBody.isBlank()) throw IOException("Empty response body from Ollama")
                val jsonResponse = gson.fromJson(responseBody, JsonObject::class.java)
                val messageObj = jsonResponse.getAsJsonObject("message")
                val content = messageObj.get("content").asString

                val promptEvalCount = jsonResponse.get("prompt_eval_count")?.asInt ?: 0
                val evalCount = jsonResponse.get("eval_count")?.asInt ?: 0

                LLMResponse(
                    content = content,
                    tokensUsed = promptEvalCount + evalCount,
                    model = selectedModel,
                    provider = name,
                    latencyMs = System.currentTimeMillis() - startTime,
                    // Ollama says "stop" or "length" in the same words the OpenAI-style APIs use.
                    finishReason = jsonResponse.get("done_reason")
                        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                )
            }
        }
    }

    /**
     * The shared client's 15-second limits suit cloud APIs, but a local server can spend
     * longer than that loading a model before the first byte. Connect stays at the shared
     * limit; only read/write follow the user's setting. newBuilder() shares the pool.
     */
    internal fun httpClientFor(config: LLMConfig): OkHttpClient {
        val seconds = config.resolvedOllamaTimeoutSeconds().toLong()
        return client.newBuilder()
            .readTimeout(seconds, TimeUnit.SECONDS)
            .writeTimeout(seconds, TimeUnit.SECONDS)
            .build()
    }

    // A failure is thrown, never handed on as text: text in this stream is the reply, and
    // "Error streaming Ollama: ..." would be stored, shown and spoken as what was said.
    override fun streamComplete(request: LLMRequest): Flow<String> = flow {
        val response = complete(request)
        val words = response.content.split(" ")
        for (word in words) {
            emit("$word ")
            kotlinx.coroutines.delay(50)
        }
    }

    override suspend fun isAvailable(): Boolean {
        val config = settingsRepository.llmConfig.first()
        return config.ollamaUrl.trim().isNotEmpty()
    }

    internal companion object {
        /** The least context asked for, and the most: beyond that a PC's memory is the limit, not the request. */
        const val MIN_CONTEXT = 8192
        const val MAX_CONTEXT = 32768

        /** Stored for a model whose server did not say what context it was built for. */
        private const val CONTEXT_NOT_SAID = 0

        /**
         * The context a model was built for, from the answer to `/api/show`: the smallest
         * `<family>.context_length` under `model_info`, or null when there is none.
         */
        internal fun contextLengthIn(showAnswer: String): Int? {
            val info = OpenAiCompatExtras.parseObject(showAnswer)?.get("model_info")
                ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            return info.entrySet()
                .filter { (key, value) ->
                    key.endsWith(".context_length") && value.isJsonPrimitive && value.asJsonPrimitive.isNumber
                }
                .mapNotNull { (_, value) -> runCatching { value.asLong }.getOrNull() }
                .filter { it > 0 }
                .minOrNull()
                ?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
        }

        /** The sizes that are asked for, and no others, so that the size does not move with every prompt. */
        val CONTEXT_STEPS = listOf(MIN_CONTEXT, 16384, MAX_CONTEXT)

        /** Keys the app owns: it reads the reply as one JSON document. */
        private val RESERVED_KEYS = setOf("model", "messages", "stream")

        /**
         * The messages as Ollama's own /api/chat takes them: the text as one plain
         * string, and an image beside it under "images", as base64 with no data prefix.
         * The OpenAI shape (the content as a list of parts) is not read there: a request
         * built that way fails, so a screenshot or a picture never reached the model.
         */
        internal fun ollamaMessages(messages: List<ChatMessage>, systemPrompt: String): List<Map<String, Any>> =
            listOf(mapOf<String, Any>("role" to "system", "content" to systemPrompt)) + messages.map { message ->
                val role = if (message.sender == ChatMessage.Sender.USER) "user" else "assistant"
                val image = message.imageBase64?.takeIf { role == "user" }
                if (image != null) {
                    mapOf("role" to role, "content" to message.text, "images" to listOf(image))
                } else {
                    mapOf("role" to role, "content" to message.text)
                }
            }

        /** The planner and the other stock calls depend on their own temperature and length. */
        private val OWN_SAMPLING = setOf("temperature", "num_predict")

        /**
         * Sampler settings Ollama keeps under `options`. Options written for an
         * OpenAI-style endpoint name them at the top level, and two of them differently.
         */
        private val OPTION_NAMES = setOf(
            "temperature", "top_p", "top_k", "min_p", "seed", "repeat_penalty", "presence_penalty",
            "frequency_penalty", "num_ctx", "num_predict", "stop"
        )
        private val OPTION_ALIASES = mapOf(
            "max_tokens" to "num_predict",
            "max_completion_tokens" to "num_predict",
            "repetition_penalty" to "repeat_penalty"
        )

        /**
         * Tokens the context has to hold for [request]: the whole prompt by
         * [PromptBudget]'s estimate, which is built to run high, and the reply asked for.
         */
        fun contextNeeded(request: LLMRequest): Int {
            val prompt = buildString {
                append(request.systemPrompt)
                request.messages.forEach { append('\n').append(it.text) }
            }
            return PromptBudget.budgetedPromptTokens(prompt) + request.maxTokens
        }

        /** The smallest of [CONTEXT_STEPS] that holds [needed] tokens, or the largest when none does. */
        fun contextSize(needed: Int): Int = CONTEXT_STEPS.firstOrNull { it >= needed } ?: MAX_CONTEXT

        /**
         * Lays extra request options over an Ollama request: the provider's stored ones
         * ([providerJson]), then the ones given for this request ([requestJson]). A sampler
         * setting goes under [options] whether it was written there or at the top level;
         * anything else (keep_alive, think, format) goes into [body]. The stored options
         * cannot change the temperature or the length of a call, and neither can the
         * request's when [requestKeepsOwnSampling] says the caller chose those on purpose.
         */
        fun mergeExtras(
            body: MutableMap<String, Any>,
            options: MutableMap<String, Any>,
            providerJson: String?,
            requestJson: String?,
            requestKeepsOwnSampling: Boolean = false
        ) {
            fun layer(json: String?, keepsOwnSampling: Boolean) {
                val extra = OpenAiCompatExtras.parseObject(json) ?: return
                fun option(name: String, value: com.google.gson.JsonElement) {
                    if (keepsOwnSampling && name in OWN_SAMPLING) return
                    options[name] = value
                }
                for ((key, value) in extra.entrySet()) {
                    val name = OPTION_ALIASES[key] ?: key
                    when {
                        key in RESERVED_KEYS -> Unit
                        key == "options" ->
                            if (value.isJsonObject) value.asJsonObject.entrySet().forEach { (inner, v) -> option(inner, v) }
                        name in OPTION_NAMES -> option(name, value)
                        else -> body[key] = value
                    }
                }
            }
            layer(providerJson, keepsOwnSampling = true)
            layer(requestJson, keepsOwnSampling = requestKeepsOwnSampling)
        }
    }
}
