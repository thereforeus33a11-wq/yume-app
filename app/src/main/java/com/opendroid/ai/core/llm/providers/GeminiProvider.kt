package com.opendroid.ai.core.llm.providers

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.opendroid.ai.core.llm.*
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.ProviderErrorDetail
import com.opendroid.ai.core.llm.error.toSafeProviderException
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
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GeminiProvider @Inject constructor(
    private val client: OkHttpClient,
    private val settingsRepository: SettingsRepository
) : LLMProvider {

    override val name: String = "Google Gemini"
    override val availableModels: List<String> = listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-pro")

    private val gson = Gson()
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun complete(request: LLMRequest): LLMResponse {
        val config = settingsRepository.llmConfig.first()
        val selectedModel = request.model?.takeIf { it.isNotBlank() } ?: ProviderCatalog.defaultModel(name)

        // Stock answered this id with a fixed sentence and a fixed plan, made up on the
        // spot, as a stand-in for a model on the phone that this provider does not run.
        // Nothing may be shown, spoken or carried out that no model wrote: the id is one
        // this provider does not have, and that is said before anything is built or sent.
        if (selectedModel.trim() == NANO_MODEL) throw LLMErrorMapper.modelUnavailable(name, selectedModel)

        val apiKey = request.providerConfig?.apiKey?.takeIf { it.isNotBlank() }
            ?: config.apiKeys[name]
            ?: throw IllegalStateException("API Key for $name is not set.")
        val startTime = System.currentTimeMillis()

        // Map roles to user and model
        val contentsList = mutableListOf<Map<String, Any>>()
        request.messages.forEach { msg ->
            val role = if (msg.sender == com.opendroid.ai.data.models.ChatMessage.Sender.USER) "user" else "model"
            val partsList = mutableListOf<Map<String, Any>>()
            partsList.add(mapOf("text" to msg.text))
            if (msg.imageBase64 != null && role == "user") {
                partsList.add(
                    mapOf(
                        "inlineData" to mapOf(
                            "mimeType" to "image/jpeg",
                            "data" to msg.imageBase64
                        )
                    )
                )
            }
            contentsList.add(
                mapOf(
                    "role" to role,
                    "parts" to partsList
                )
            )
        }

        val requestBodyMap = mutableMapOf<String, Any>(
            "contents" to contentsList,
            "systemInstruction" to mapOf(
                "parts" to listOf(mapOf("text" to request.systemPrompt))
            )
        )

        val generationConfig = mutableMapOf<String, Any>(
            "temperature" to request.temperature,
            "maxOutputTokens" to request.maxTokens
        )
        if (request.responseFormat == ResponseFormat.JSON) {
            generationConfig["responseMimeType"] = "application/json"
        }
        requestBodyMap["generationConfig"] = generationConfig
        // The persona's own requests ask Google to leave its adjustable filters off: what
        // she says is hers to decide, and a filtered reply would not be hers. This is the
        // API's own switch and nothing more: what Google blocks regardless still comes
        // back as a block, and is reported as one below.
        if (request.persona) {
            requestBodyMap["safetySettings"] = HARM_CATEGORIES.map { category ->
                mapOf("category" to category, "threshold" to "BLOCK_NONE")
            }
        }

        val bodyJson = gson.toJson(requestBodyMap)
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$selectedModel:generateContent"
        val httpRequest = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(bodyJson.toRequestBody(mediaType))
            .build()

        return withContext(Dispatchers.IO) {
        client.newCall(httpRequest).execute().use { response ->
            if (!response.isSuccessful) {
                throw response.toSafeProviderException(
                    provider = ProviderErrorDetail.Provider.GEMINI,
                    request = request,
                    knownSecrets = listOf(apiKey)
                )
            }
            val responseBody = response.body.string()
            if (responseBody.isBlank()) {
                throw IOException("Empty response body from Gemini")
            }
            val reply = parseReply(responseBody)
            // A block by Google's filter has no text to read. It is said to be what it
            // is, not left to fall over as a reply that could not be parsed.
            if (reply.blocked) {
                throw if (request.persona) {
                    LLMErrorMapper.providerRefused(name, selectedModel)
                } else {
                    LLMErrorMapper.malformed(name, selectedModel)
                }
            }
            val reachedLimit = reply.finishReason == "MAX_TOKENS"
            // A model that thinks before it answers can spend the whole limit thinking:
            // the answer then has no text part. That is not an answer nobody can read. It
            // is handed on empty with its reason, and reported as the limit having been
            // reached by the one place that reports it for every provider.
            val text = reply.text ?: if (reachedLimit) "" else throw LLMErrorMapper.malformed(name, selectedModel)

            LLMResponse(
                content = text,
                tokensUsed = reply.totalTokens,
                model = selectedModel,
                provider = name,
                latencyMs = System.currentTimeMillis() - startTime,
                finishReason = if (reachedLimit) FinishReason.LENGTH else null
            )
        }
        } // withContext
    }

    internal class ParsedReply(val text: String?, val finishReason: String?, val blocked: Boolean, val totalTokens: Int)

    /**
     * Reads a `generateContent` answer without trusting its shape. [ParsedReply.blocked]
     * is true when the prompt was blocked (`promptFeedback.blockReason`) or the answer was
     * stopped by a filter (`finishReason` one of [BLOCKED_FINISH_REASONS]); such an answer
     * has no candidates, or a candidate without text.
     */
    internal fun parseReply(body: String): ParsedReply {
        val root = try {
            gson.fromJson(body, JsonObject::class.java)
        } catch (e: Exception) {
            null
        } ?: throw LLMErrorMapper.malformed(name, "")
        fun JsonObject.string(key: String): String? =
            get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
        fun JsonObject.array(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray

        val promptBlocked = root.obj("promptFeedback")?.string("blockReason")?.isNotBlank() == true
        val candidate = root.array("candidates")?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
        val finishReason = candidate?.string("finishReason")
        val text = candidate?.obj("content")?.array("parts")
            ?.mapNotNull { part -> part.takeIf { it.isJsonObject }?.asJsonObject?.string("text") }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("")
        val totalTokens = root.obj("usageMetadata")?.get("totalTokenCount")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0
        return ParsedReply(
            text = text,
            finishReason = finishReason,
            blocked = promptBlocked || finishReason in BLOCKED_FINISH_REASONS,
            totalTokens = totalTokens
        )
    }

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
        return !config.apiKeys[name].isNullOrBlank()
    }

    internal companion object {
        /** The id stock kept for a model on the phone. This provider only talks to Google's API. */
        const val NANO_MODEL = "gemini-nano"

        /** Every category the API lets a caller set a threshold for. */
        val HARM_CATEGORIES = listOf(
            "HARM_CATEGORY_HARASSMENT",
            "HARM_CATEGORY_HATE_SPEECH",
            "HARM_CATEGORY_SEXUALLY_EXPLICIT",
            "HARM_CATEGORY_DANGEROUS_CONTENT",
            "HARM_CATEGORY_CIVIC_INTEGRITY"
        )

        /** The reasons a candidate ends with when a filter stopped it, not the model. */
        val BLOCKED_FINISH_REASONS = setOf("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY")
    }
}
