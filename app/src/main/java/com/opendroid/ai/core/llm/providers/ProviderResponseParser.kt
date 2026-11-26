package com.opendroid.ai.core.llm.providers

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.FinishReason
import com.opendroid.ai.core.llm.error.LLMErrorMapper

internal data class ParsedCompletion(
    val content: String,
    val tokensUsed: Int,
    /** Why the reply stopped, in the OpenAI-style words of [com.opendroid.ai.core.llm.FinishReason]; null when not said. */
    val finishReason: String? = null,
    /** True when [content] is the provider's `refusal` text and not an answer. */
    val refused: Boolean = false,
    /** `usage.prompt_tokens` and `usage.completion_tokens`, null where the reply does not give them. */
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    /** `usage.prompt_tokens_details.cached_tokens`: how many prompt tokens came from the host's cache; null where not given. */
    val cachedPromptTokens: Int? = null
)

/**
 * Reads successful (2xx) provider responses without trusting their shape.
 *
 * A response with no usable text is a typed malformed failure. A missing or
 * unusable token count is only 0: it must not cost the caller a good reply.
 */
internal object ProviderResponseParser {

    /**
     * A `refusal` arrives with null content, so it is the text the stock assistant shows.
     * It is marked as one ([ParsedCompletion.refused]) and the reason the reply stopped is
     * carried along, so that the one place that knows whose reply this is can decide what
     * a refusal, a filter stop or a cut-off means for it.
     *
     * A host whose filter stopped the reply before anything was written sends that reason
     * and no content at all. That is the host declining, not an answer nobody can read:
     * it is handed on as an empty completion with its reason, and is not malformed. The
     * same holds for a model that reached its length limit while it was still reasoning.
     */
    fun openAiChatCompletion(body: String, provider: String, model: String): ParsedCompletion {
        val root = rootObject(body, provider, model)
        val choice = root.arrayOrNull("choices")
            ?.firstOrNull()
            ?.asObjectOrNull()
        val message = choice?.objectOrNull("message")
        val answer = message?.stringOrNull("content")
        val refusal = message?.stringOrNull("refusal")?.takeIf { it.isNotBlank() }
        val finishReason = choice?.stringOrNull("finish_reason")
        val content = answer ?: refusal
            ?: if (FinishReason.isFilter(finishReason) || FinishReason.isLength(finishReason)) {
                ""
            } else {
                throw LLMErrorMapper.malformed(provider, model)
            }
        val usage = root.objectOrNull("usage")
        return ParsedCompletion(
            content = content,
            tokensUsed = usage.intOrZero("total_tokens"),
            finishReason = finishReason,
            // A refusal beside an answer that is empty is the same thing in another shape.
            refused = refusal != null && answer.isNullOrBlank(),
            promptTokens = usage.intOrNull("prompt_tokens"),
            completionTokens = usage.intOrNull("completion_tokens"),
            cachedPromptTokens = usage?.objectOrNull("prompt_tokens_details").intOrNull("cached_tokens")
        )
    }

    /** `choices[0].finish_reason` of an OpenAI-style reply that a provider reads by hand; null when not there. */
    fun openAiFinishReason(root: JsonObject?): String? =
        root?.arrayOrNull("choices")?.firstOrNull()?.asObjectOrNull()?.stringOrNull("finish_reason")

    /**
     * A message that stopped at its length limit while the model was still thinking has
     * no text block, and neither has one the model declined before it wrote anything. As
     * in [openAiChatCompletion], that is handed on empty with its reason and is not
     * malformed: what it means is decided where it is known whose reply this is.
     */
    fun claudeMessage(body: String, provider: String, model: String): ParsedCompletion {
        val root = rootObject(body, provider, model)
        val finishReason = when (root.stringOrNull("stop_reason")) {
            "max_tokens" -> FinishReason.LENGTH
            "refusal" -> FinishReason.CONTENT_FILTER
            null -> null
            else -> FinishReason.STOP
        }
        val content = root.joinedTextBlocks()
            ?: if (FinishReason.isLength(finishReason) || FinishReason.isFilter(finishReason)) {
                ""
            } else {
                throw LLMErrorMapper.malformed(provider, model)
            }
        val usage = root.objectOrNull("usage")
        return ParsedCompletion(
            content = content,
            tokensUsed = usage.intOrZero("input_tokens") + usage.intOrZero("output_tokens"),
            finishReason = finishReason
        )
    }

    /** Cohere v2 reports input and output counts under `usage.tokens`, with no total. */
    fun cohereMessage(body: String, provider: String, model: String): ParsedCompletion {
        val root = rootObject(body, provider, model)
        val content = root.objectOrNull("message")?.joinedTextBlocks()
            ?: throw LLMErrorMapper.malformed(provider, model)
        val tokens = root.objectOrNull("usage")?.objectOrNull("tokens")
        return ParsedCompletion(content, tokens.intOrZero("input_tokens") + tokens.intOrZero("output_tokens"))
    }

    private fun rootObject(body: String, provider: String, model: String): JsonObject {
        val root = try {
            JsonParser.parseString(body)
        } catch (_: JsonParseException) {
            throw LLMErrorMapper.malformed(provider, model)
        }
        return root.asObjectOrNull() ?: throw LLMErrorMapper.malformed(provider, model)
    }

    /** Other block types (`thinking`, `tool_use`) can come before or between the text blocks. */
    private fun JsonObject.joinedTextBlocks(): String? {
        val texts = arrayOrNull("content")
            ?.mapNotNull { block ->
                block.asObjectOrNull()
                    ?.takeIf { it.stringOrNull("type") == "text" }
                    ?.stringOrNull("text")
            }
            .orEmpty()
        return texts.takeIf { it.isNotEmpty() }?.joinToString("")
    }

    private fun JsonElement.asObjectOrNull(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.objectOrNull(key: String): JsonObject? = get(key)?.asObjectOrNull()

    private fun JsonObject.arrayOrNull(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    /** A count the usage block gives, or null when it gives none that can be read. */
    private fun JsonObject?.intOrNull(key: String): Int? {
        val value = this?.get(key)
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?: return null
        return try {
            value.asInt.takeIf { it >= 0 }
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun JsonObject?.intOrZero(key: String): Int {
        val value = this?.get(key)
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?: return 0
        return try {
            value.asInt
        } catch (_: NumberFormatException) {
            0
        }
    }
}
