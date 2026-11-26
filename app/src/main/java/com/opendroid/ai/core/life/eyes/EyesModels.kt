package com.opendroid.ai.core.life.eyes

import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.data.models.LLMConfig

/**
 * Which Venice models her eyes may use: vision models of Venice's Private tier only, where
 * Venice keeps no prompt and no image. Not end to end encrypted: a picture sent to one can
 * be read by the host while it is described.
 *
 * Which models are of that tier and see is decided where her brain's is
 * ([VenicePrivateTier]: this build's copy of Venice's catalog, and the live list where one
 * names the model): a list fetched when he saves the model ([judge]'s listing, read by
 * [VenicePrivateTier.parse]), else the one "Check Venice's list" kept on the phone, else the
 * build's copy. What is added here is only the rule of her eyes' own: ids of the Anonymized
 * tier (`claude-`, `openai-`, `gemini-`: other companies' models reached through Venice,
 * which keep what they are sent by their own rules) are always refused.
 */
object EyesModels {

    /** The model this build starts on. */
    const val DEFAULT = com.opendroid.ai.data.models.EyesBounds.DEFAULT_MODEL

    /** The models his settings offer, his choice of the Private-tier vision models. */
    val CHOICES: List<String> = listOf(DEFAULT, "mistral-small-3-2-24b-instruct", "qwen3-vl-235b-a22b")

    /** The beginnings of the ids of Venice's Anonymized tier: never her eyes. */
    val ANONYMIZED_PREFIXES: List<String> = listOf("claude-", "openai-", "gemini-")

    private val MODEL_ID = Regex("""^[a-z0-9][a-z0-9._:-]{1,79}$""")

    /** What the check made of a model. */
    sealed class Verdict {
        /** Taken: a list of Venice's ([listed]: fetched now, or kept from "Check Venice's list") shows vision and the Private tier, or the build's copy of it does. */
        data class Accepted(val listed: Boolean) : Verdict()

        /** Refused, and why, in words for him. */
        data class Refused(val why: String) : Verdict()
    }

    /** Whether [id] is of the Anonymized tier. */
    fun anonymized(id: String): Boolean = ANONYMIZED_PREFIXES.any { id.trim().lowercase().startsWith(it) }

    /**
     * Whether [id] may be her eyes as [config] stands: by Venice's list as fetched just now
     * ([listing], null when it could not be had), else as [VenicePrivateTier] has it.
     */
    fun judge(id: String, config: LLMConfig, listing: Map<String, VenicePrivateTier.Listed>? = null): Verdict {
        val model = id.trim().lowercase()
        if (model.isEmpty() || !MODEL_ID.matches(model)) return Verdict.Refused("That is not a model id.")
        if (anonymized(model)) {
            return Verdict.Refused("Models whose ids start with claude-, openai- or gemini- are of Venice's Anonymized tier, never her eyes.")
        }
        if (listing != null && model !in listing) return Verdict.Refused("Venice does not list that model now.")
        // The list fetched now is the freshest word, and is read as the kept one is.
        val seen = listing?.let { VenicePrivateTier.withLive(config, it, config.veniceTiersAt) } ?: config
        val listed = VenicePrivateTier.live(seen, model)
        if (listed?.private == false) return Verdict.Refused("Venice lists that model outside its Private tier.")
        if (listed != null && !listed.caps.vision && VenicePrivateTier.isPrivateTier(model, seen)) {
            return Verdict.Refused("Venice lists that model without vision: it cannot look at pictures.")
        }
        if (!VenicePrivateTier.isPrivateTier(model, seen) || !VenicePrivateTier.sees(model, seen)) {
            return Verdict.Refused("That model is not one this build knows as a Private-tier vision model, and Venice's list could not confirm it.")
        }
        return Verdict.Accepted(listed = listed != null)
    }
}
