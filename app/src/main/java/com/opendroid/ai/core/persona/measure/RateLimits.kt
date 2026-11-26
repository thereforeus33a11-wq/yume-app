package com.opendroid.ai.core.persona.measure

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * The limits on his Venice key (D43): what `GET /api_keys/rate_limits` says per model
 * (requests a minute, tokens a minute, requests a day), and what each answer's
 * `x-ratelimit-*` headers say is left. Numbers only. Read leniently: the reference names
 * `data.rateLimits[].apiModelId` and `rateLimits[].{amount, type}` with types RPM, TPM and RPD,
 * and a list that comes back in another shape is read as far as it can be.
 */
object RateLimits {

    data class Limits(val requestsPerMinute: Long?, val tokensPerMinute: Long?, val requestsPerDay: Long?) {
        val empty: Boolean get() = requestsPerMinute == null && tokensPerMinute == null && requestsPerDay == null
    }

    /** What an answer's headers said: the limits and what is left of them. */
    data class Headers(
        val limitRequests: Long?,
        val remainingRequests: Long?,
        val limitTokens: Long?,
        val remainingTokens: Long?
    )

    /** The limits by model id, as Venice's answer lists them; null when [json] is no such answer. */
    fun parse(json: String): Map<String, Limits>? {
        val root = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            return null
        }.obj() ?: return null
        val holder = root.get("data").obj() ?: root
        val list = holder.array("rateLimits", "rate_limits", "limits") ?: return null
        val out = LinkedHashMap<String, Limits>()
        for (element in list) {
            val entry = element.obj() ?: continue
            val id = entry.text("apiModelId", "modelId", "model", "id")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: continue
            val inner = entry.array("rateLimits", "rate_limits", "limits") ?: continue
            var rpm: Long? = null
            var tpm: Long? = null
            var rpd: Long? = null
            for (limit in inner) {
                val item = limit.obj() ?: continue
                val amount = item.number("amount", "value", "limit") ?: continue
                when (item.text("type", "name")?.trim()?.uppercase()) {
                    "RPM", "REQUESTS_PER_MINUTE" -> rpm = amount
                    "TPM", "TOKENS_PER_MINUTE" -> tpm = amount
                    "RPD", "REQUESTS_PER_DAY" -> rpd = amount
                }
            }
            out[id] = Limits(rpm, tpm, rpd)
        }
        return out
    }

    /** What the `x-ratelimit-*` headers of an answer say, read through [header]; null where it sent none. */
    fun fromHeaders(header: (String) -> String?): Headers? {
        fun number(name: String): Long? = header(name)?.trim()?.takeWhile { it.isDigit() }?.takeIf { it.isNotEmpty() }?.toLongOrNull()
        val read = Headers(
            limitRequests = number("x-ratelimit-limit-requests"),
            remainingRequests = number("x-ratelimit-remaining-requests"),
            limitTokens = number("x-ratelimit-limit-tokens"),
            remainingTokens = number("x-ratelimit-remaining-tokens")
        )
        return read.takeUnless { it.limitRequests == null && it.remainingRequests == null && it.limitTokens == null && it.remainingTokens == null }
    }

    private fun JsonElement?.obj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.array(vararg keys: String): JsonArray? =
        keys.firstNotNullOfOrNull { key -> get(key)?.takeIf { it.isJsonArray }?.asJsonArray }

    private fun JsonObject.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    }

    private fun JsonObject.number(vararg keys: String): Long? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.let { p ->
            when {
                p.isNumber -> p.asDouble.toLong()
                p.isString -> p.asString.trim().toLongOrNull()
                else -> null
            }
        }
    }
}
