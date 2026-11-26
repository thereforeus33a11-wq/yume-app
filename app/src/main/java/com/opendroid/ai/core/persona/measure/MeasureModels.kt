package com.opendroid.ai.core.persona.measure

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.llm.providers.VeniceE2ee
import com.opendroid.ai.core.persona.BrainModels

/**
 * Which brains "Measure her brain" can measure, read at run time from Venice's own list
 * (`GET /models?type=text`) and never from a list in this build: Venice adds and retires models
 * often. A model can be measured when Venice lists it in its Private tier, not offline and not
 * end to end encrypted (that route is not streamed yet). The three the plan names are ticked
 * to start with where Venice lists them ([DEFAULTS]); every other one can be ticked. The ears
 * probe goes to every ticked one and to every one that Venice's list or this build's copy of
 * its catalog names as taking sound ([earsProbeTargets]): the list can leave sound out of a
 * model that hears (D39).
 *
 * Field names are those of Venice's reference for `GET /models`: `data[].id`, `type`,
 * `model_spec.privacy`, `model_spec.offline`, `model_spec.availableContextTokens`,
 * `model_spec.capabilities.supportsAudioInput` / `supportsVision`, and
 * `model_spec.pricing.{input,output}.usd`. Read leniently.
 */
object MeasureModels {

    /** Ticked to start with, where Venice lists them (CONTINUOUS_PLAN Phase 0, D37). */
    val DEFAULTS = listOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored", "deepseek-v4-1-flash-1017-uncensored")

    private val MODEL_ID = Regex("""^[a-z0-9][a-z0-9._:-]{1,79}$""")

    /** One model as Venice's list names it. */
    data class Listed(
        val id: String,
        /** In Venice's Private tier; null where the list does not say. */
        val private: Boolean?,
        val hears: Boolean,
        val sees: Boolean,
        val offline: Boolean,
        val contextTokens: Int?,
        /** Its prices as the list gives them; null where it gives none. */
        val prices: MeasureMaths.Prices?
    ) {
        val encrypted: Boolean get() = VeniceE2ee.isE2eeModel(id)
    }

    /** Venice's list of text models, in its order; null when [json] is no such list. */
    fun parse(json: String): List<Listed>? {
        val root = try {
            JsonParser.parseString(json).obj()
        } catch (e: Exception) {
            null
        } ?: return null
        val data = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val out = ArrayList<Listed>()
        val seen = HashSet<String>()
        for (element in data) {
            val model = element.obj() ?: continue
            val id = model.text("id")?.trim()?.lowercase()?.takeIf { MODEL_ID.matches(it) } ?: continue
            // A list asked for text models may still name another kind: only text models are measured.
            val type = model.text("type")?.trim()?.lowercase()
            if (type != null && type != "text") continue
            if (!seen.add(id)) continue
            val spec = model.get("model_spec").obj()
            val caps = spec?.get("capabilities").obj() ?: model.get("capabilities").obj()
            val privacy = (spec?.text("privacy") ?: model.text("privacy"))?.trim()?.lowercase()
            out += Listed(
                id = id,
                private = privacy?.startsWith("private"),
                hears = caps?.flag("supportsAudioInput") == true,
                sees = caps?.flag("supportsVision") == true,
                offline = spec?.flag("offline") == true,
                contextTokens = spec?.int("availableContextTokens"),
                prices = spec?.get("pricing").obj()?.let(::prices)
            )
        }
        return out
    }

    private fun prices(pricing: JsonObject): MeasureMaths.Prices? {
        fun usd(vararg keys: String): Double? = keys.firstNotNullOfOrNull { key ->
            val entry = pricing.get(key) ?: return@firstNotNullOfOrNull null
            when {
                entry.isJsonObject -> entry.asJsonObject.get("usd")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
                entry.isJsonPrimitive && entry.asJsonPrimitive.isNumber -> entry.asDouble
                else -> null
            }
        }
        val input = usd("input") ?: return null
        val output = usd("output") ?: return null
        return MeasureMaths.Prices(input, output, usd("cache_input", "cached_input", "cache_read", "input_cache_read"))
    }

    /** The models that can be measured: Venice's Private tier, online, not encrypted; the three of [DEFAULTS] first, then by name. */
    fun measurable(listed: List<Listed>): List<Listed> {
        val usable = listed.filter { it.private == true && !it.offline && !it.encrypted }
        val first = DEFAULTS.mapNotNull { id -> usable.firstOrNull { it.id == id } }
        return first + usable.filter { it.id !in DEFAULTS }.sortedBy { it.id }
    }

    /** Ticked to start with: those of [DEFAULTS] that can be measured. */
    fun ticked(measurable: List<Listed>): Set<String> = DEFAULTS.filter { id -> measurable.any { it.id == id } }.toSet()

    /** The measurable models Venice's list names as taking sound. */
    fun hearing(measurable: List<Listed>): List<Listed> = measurable.filter { it.hears }

    /**
     * The models the ears probe goes to, in the list's order: every [ticked] one, and every
     * other one that Venice's list or this build's copy of its catalog names as taking sound,
     * whether or not the other says so.
     */
    fun earsProbeTargets(measurable: List<Listed>, ticked: Set<String>): List<String> =
        measurable.filter { it.id in ticked || it.hears || BrainModels.of(it.id)?.hears == true || VenicePrivateTier.BUILT_IN[it.id]?.audio == true }
            .map { it.id }

    /** The prices of [id]: Venice's list where it gives them, else this build's copy of its catalog; null where neither knows. */
    fun prices(id: String, listed: Listed?): MeasureMaths.Prices? = listed?.prices
        ?: BrainModels.of(id)?.let { MeasureMaths.Prices(it.inputPerMillion, it.outputPerMillion, it.cachedPerMillion) }

    private fun JsonElement?.obj(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.text(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.flag(key: String): Boolean? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun JsonObject.int(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
}
