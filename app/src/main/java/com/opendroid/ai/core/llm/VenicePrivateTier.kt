package com.opendroid.ai.core.llm

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.providers.VeniceE2ee
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.LLMConfig

/**
 * Venice's Private tier: the text models Venice runs itself and keeps nothing of (zero data
 * retention). A prompt to one reaches Venice readable, is answered and forgotten; it is not
 * end to end encrypted. The owner may trust this tier for her ([LLMConfig.trustVenicePrivate]):
 * then a call to such a model counts as a private route ([RoutePrivacy.PRIVATE_TIER]),
 * nothing about him is held back from it, and his ENCRYPTED setting lets her replies and her
 * moments run on it. That is what lets her see and hear with her own model: Venice's
 * encrypted exchange carries text only ("TEE and E2EE are currently available on text models
 * only", docs.venice.ai/guides/features/tee-e2ee-models, read 2026-11-19).
 *
 * Which models are of the tier is decided by two lists:
 *  - [BUILT_IN], this build's copy of Venice's catalog (`privacy: private`, fetched
 *    2026-11-19), with what each model takes besides text;
 *  - the live check made on the phone ([parse] of `GET /api/v1/models?type=text`, kept in
 *    [LLMConfig.veniceTiers]), which wins where it names a model: a model Venice lists outside
 *    the Private tier now is not taken, whatever the build's copy says, and a new model Venice
 *    lists as private is.
 *
 * An `e2ee-` model is never of this tier: it is spoken to encrypted ([RoutePrivacy.ENCRYPTED]).
 * The field names are those of Venice's API reference for `GET /models` (read 2026-11-19):
 * `data[].id`, `model_spec.privacy` (`private` or `anonymized`), and under
 * `model_spec.capabilities` `supportsVision`, `maxImages`, `supportsAudioInput`,
 * `supportsVideoInput`, `supportsE2EE` and `supportsTeeAttestation`. The list is read leniently.
 */
object VenicePrivateTier {

    /** The one host this tier is at. */
    const val HOST = "api.venice.ai"

    /** Where the live check asks for the list. */
    const val LIST_URL = "https://$HOST/api/v1/models?type=text"

    /**
     * His Venice key, for a request the app makes to Venice by hand (the live check, the
     * TEE-only probe): the key of [BuildDefaults.PROVIDER], and only while that provider points
     * at Venice over https and the key belongs to Venice ([apiKeyFor]: a key typed for another
     * host is never sent here). Null otherwise.
     */
    fun keyOf(config: LLMConfig): String? {
        val endpoint = RouteClassifier.endpointOf(config, BuildDefaults.PROVIDER)
        if (RouteClassifier.hostOf(endpoint) != HOST || !endpoint.trim().startsWith("https://", ignoreCase = true)) return null
        return config.apiKeyFor(BuildDefaults.PROVIDER, endpoint).trim().takeIf { it.isNotEmpty() }
    }

    /** The model the one tap moves her brain to: the same family as her encrypted brain, and it sees. */
    const val SEEING_BRAIN = "deepseek-v4-1-flash-1017-uncensored"

    /** What a model takes besides text, and whether it is uncensored, as Venice lists it. */
    data class Caps(
        val vision: Boolean = false,
        val maxImages: Int = 0,
        val audio: Boolean = false,
        val video: Boolean = false,
        val uncensored: Boolean = false
    )

    /** One model as the live list names it: whether it is of the Private tier, and what it takes. */
    data class Listed(
        val private: Boolean?,
        val caps: Caps,
        val e2ee: Boolean = false,
        val tee: Boolean = false
    )

    /**
     * Venice's Private-tier text models, from its catalog of 2026-11-19, with what each one
     * takes besides text. Ids starting `openai-` here are open-weight models Venice runs
     * itself (gpt-oss), not OpenAI's hosted ones.
     */
    val BUILT_IN: Map<String, Caps> = mapOf(
        "deepseek-v3.2" to Caps(),
        "deepseek-v4-1-flash" to Caps(vision = true, maxImages = 10),
        "deepseek-v4-1-flash-1017" to Caps(vision = true, maxImages = 10),
        "deepseek-v4-1-flash-1017-ultrafast" to Caps(vision = true, maxImages = 10),
        "deepseek-v4-1-flash-1017-uncensored" to Caps(vision = true, maxImages = 10, uncensored = true),
        "deepseek-v4-1-flash-uncensored" to Caps(vision = true, maxImages = 10, uncensored = true),
        "deepseek-v4-flash" to Caps(),
        "deepseek-v4-flash-0731" to Caps(),
        "deepseek-v4-flash-0731-fast" to Caps(),
        "deepseek-v4-pro" to Caps(),
        "deepseek-v4-pro-0813" to Caps(),
        "gemma-4-uncensored" to Caps(vision = true, maxImages = 1, uncensored = true),
        "glm-5-3-flash-uncensored" to Caps(vision = true, maxImages = 10, uncensored = true),
        "google-gemma-3-27b-it" to Caps(vision = true, maxImages = 10),
        "google-gemma-4-26b-a4b-it" to Caps(vision = true, maxImages = 10, video = true),
        "google-gemma-4-31b-it" to Caps(vision = true, maxImages = 10, video = true),
        "grok-4-20" to Caps(vision = true, maxImages = 10),
        "grok-4-20-multi-agent" to Caps(vision = true, maxImages = 10),
        "grok-4-3" to Caps(vision = true, maxImages = 10),
        "grok-4-5" to Caps(vision = true, maxImages = 10),
        "grok-4-6" to Caps(vision = true, maxImages = 10),
        "grok-4-7" to Caps(vision = true, maxImages = 10),
        "grok-build-0-1" to Caps(vision = true, maxImages = 10),
        "hy4-preview" to Caps(),
        "kimi-k2-6" to Caps(vision = true, maxImages = 10),
        "kimi-k2-7-code" to Caps(vision = true, maxImages = 10),
        "kimi-k3" to Caps(vision = true, maxImages = 10),
        "kimi-k3-1-pro" to Caps(vision = true, maxImages = 10),
        "kimi-k3-fast-api" to Caps(vision = true, maxImages = 10),
        "llama-3.2-3b" to Caps(),
        "llama-3.3-70b" to Caps(),
        "minimax-m25" to Caps(),
        "minimax-m27" to Caps(),
        "minimax-m3-1-flash" to Caps(vision = true, maxImages = 10, video = true),
        "minimax-m3-preview" to Caps(vision = true, maxImages = 10, video = true),
        "mistral-small-3-2-24b-instruct" to Caps(vision = true, maxImages = 10),
        "muse-spark-open" to Caps(vision = true, maxImages = 10),
        "nvidia-nemotron-3-5-super-vl-120b-a12b" to Caps(vision = true, maxImages = 10, video = true),
        "nvidia-nemotron-3-nano-30b-a3b" to Caps(),
        "nvidia-nemotron-3-ultra-550b-a55b" to Caps(),
        "olafangensan-glm-4.7-flash-heretic" to Caps(uncensored = true),
        "openai-gpt-oss-120b" to Caps(),
        "qwen-3-8-2-4t-a95b" to Caps(),
        "qwen-3-8-27b" to Caps(vision = true, maxImages = 10, video = true, uncensored = true),
        "qwen3-235b-a22b-instruct-2507" to Caps(),
        "qwen3-235b-a22b-thinking-2507" to Caps(),
        "qwen3-5-35b-a3b" to Caps(vision = true, maxImages = 10, video = true),
        "qwen3-6-27b" to Caps(vision = true, maxImages = 10, video = true),
        "qwen3-6-35b-a3b" to Caps(vision = true, maxImages = 3),
        "qwen3-coder-480b-a35b-instruct-turbo" to Caps(),
        "qwen3-next-80b" to Caps(),
        "qwen3-vl-235b-a22b" to Caps(vision = true, maxImages = 10),
        "venice-uncensored-1-2" to Caps(vision = true, maxImages = 10, uncensored = true),
        "venice-uncensored-role-play" to Caps(vision = true, maxImages = 10, uncensored = true),
        "xiaomi-mimo-v2-5" to Caps(vision = true, maxImages = 10, audio = true, video = true),
        "xiaomi-mimo-v2-6-flash" to Caps(vision = true, maxImages = 10, audio = true, video = true),
        "z-ai-glm-5-3" to Caps(),
        "z-ai-glm-5-3-flash" to Caps(vision = true, maxImages = 10, video = true),
        "zai-org-glm-4.6" to Caps(),
        "zai-org-glm-4.7" to Caps(),
        "zai-org-glm-5" to Caps(),
        "zai-org-glm-5-1" to Caps(),
        "zai-org-glm-5-2" to Caps(),    )

    /**
     * Venice's end-to-end encrypted models that its catalog marks as seeing, for the probe of
     * whether a picture can go encrypted at all ([com.opendroid.ai.core.life.eyes.SightProbe]).
     */
    val E2EE_SEEING: List<String> = listOf(
        "e2ee-qwen3-8-27b",
        "e2ee-qwen3-vl-30b-a3b-p",
        "e2ee-glm-5-3-flash",
        "e2ee-kimi-k2-6",
        "e2ee-kimi-k3-p",
        "e2ee-kimi-k3-1-pro-p"
    )

    private val MODEL_ID = Regex("""^[a-z0-9][a-z0-9._:-]{1,79}$""")

    /** What the live check says of [model], or null when it was not made or does not name it. */
    fun live(config: LLMConfig, model: String): Listed? =
        config.veniceTiers[model.trim().lowercase()]?.let(::decode)

    /**
     * Whether [model] is of Venice's Private tier: never an `e2ee-` one, the live check where it
     * names the model, else this build's list.
     */
    fun isPrivateTier(model: String, config: LLMConfig): Boolean {
        val id = model.trim().lowercase()
        if (id.isEmpty() || !MODEL_ID.matches(id) || VeniceE2ee.isE2eeModel(id)) return false
        live(config, id)?.let { listed -> listed.private?.let { return it } }
        return id in BUILT_IN
    }

    /** What [model] takes besides text: the live check where it names the model, else this build's list; null when neither knows it. */
    fun caps(model: String, config: LLMConfig): Caps? {
        val id = model.trim().lowercase()
        return live(config, id)?.caps ?: BUILT_IN[id]
    }

    /** Whether [model] is listed as taking pictures. */
    fun sees(model: String, config: LLMConfig): Boolean = caps(model, config)?.vision == true

    /** Whether [model] is listed as taking sound (`input_audio`). */
    fun hears(model: String, config: LLMConfig): Boolean = caps(model, config)?.audio == true

    // ── The live check ───────────────────────────────────────────────────────────────

    private fun JsonElement?.obj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.flag(vararg keys: String): Boolean? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
    }

    private fun JsonObject.number(vararg keys: String): Int? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
    }

    private fun JsonObject.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    }

    /** Venice's list of text models by id, as the live check reads it; null when [json] is no such list. */
    fun parse(json: String): Map<String, Listed>? {
        val root = try {
            JsonParser.parseString(json).obj()
        } catch (e: Exception) {
            null
        } ?: return null
        val data = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val out = LinkedHashMap<String, Listed>()
        for (element in data) {
            val model = element.obj() ?: continue
            val id = model.text("id")?.trim()?.lowercase()?.takeIf { MODEL_ID.matches(it) } ?: continue
            val spec = model.get("model_spec").obj()
            val capabilities = spec?.get("capabilities").obj() ?: model.get("capabilities").obj()
            val privacy = (spec?.text("privacy") ?: model.text("privacy"))?.trim()?.lowercase()
            val traits = (spec?.get("traits") ?: model.get("traits"))?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString?.lowercase() }.orEmpty()
            val caps = Caps(
                vision = capabilities?.flag("supportsVision") == true,
                maxImages = capabilities?.number("maxImages") ?: if (capabilities?.flag("supportsVision") == true) 1 else 0,
                audio = capabilities?.flag("supportsAudioInput") == true,
                video = capabilities?.flag("supportsVideoInput") == true,
                uncensored = traits.any { "uncensored" in it } || id.contains("uncensored")
            )
            out[id] = Listed(
                private = when {
                    privacy == null -> null
                    privacy.startsWith("private") -> true
                    else -> false
                },
                caps = caps,
                e2ee = capabilities?.flag("supportsE2EE") == true,
                tee = capabilities?.flag("supportsTeeAttestation") == true
            )
        }
        return out
    }

    /** How one listed model is kept in the settings: a few words, nothing of anyone. */
    fun encode(listed: Listed): String = buildList {
        add(
            when (listed.private) {
                true -> "private"
                false -> "anonymized"
                null -> "unknown"
            }
        )
        if (listed.caps.vision) add("vision")
        if (listed.caps.maxImages > 0) add("img=${listed.caps.maxImages}")
        if (listed.caps.audio) add("audio")
        if (listed.caps.video) add("video")
        if (listed.caps.uncensored) add("uncensored")
        if (listed.e2ee) add("e2ee")
        if (listed.tee) add("tee")
    }.joinToString(";")

    /** [encode] read back; null for what is not such a text. */
    fun decode(text: String): Listed? {
        val parts = text.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        val first = parts.firstOrNull() ?: return null
        val private = when (first) {
            "private" -> true
            "anonymized" -> false
            "unknown" -> null
            else -> return null
        }
        val images = parts.firstOrNull { it.startsWith("img=") }?.removePrefix("img=")?.toIntOrNull() ?: 0
        return Listed(
            private = private,
            caps = Caps(
                vision = "vision" in parts,
                maxImages = images,
                audio = "audio" in parts,
                video = "video" in parts,
                uncensored = "uncensored" in parts
            ),
            e2ee = "e2ee" in parts,
            tee = "tee" in parts
        )
    }

    /** The settings with the live check's answer kept: every listed model by id, and when it was asked. */
    fun withLive(config: LLMConfig, listing: Map<String, Listed>, atMillis: Long): LLMConfig =
        config.copy(veniceTiers = listing.mapValues { encode(it.value) }, veniceTiersAt = atMillis)

    /** What the live check found, in a line for his card. */
    fun liveLine(config: LLMConfig, model: String): String {
        val id = model.trim().lowercase()
        if (config.veniceTiersAt <= 0L) return "Venice's list has not been checked on this phone yet; this build's copy of it decides."
        val listed = live(config, id) ?: return "Venice's list, checked on this phone, does not name $id now."
        val tier = when (listed.private) {
            true -> "in its Private tier"
            false -> "outside its Private tier"
            null -> "without saying its tier"
        }
        val takes = buildList {
            if (listed.caps.vision) add("pictures")
            if (listed.caps.audio) add("sound")
            if (listed.caps.video) add("video")
        }
        return "Venice's list, checked on this phone, has $id $tier" +
            (if (takes.isEmpty()) ", text only." else ", taking " + takes.joinToString(" and ") + ".")
    }
}
