package com.opendroid.ai.core.llm

import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy

/**
 * The one-time disclosure that stands between the route gate ([RoutePolicy]) and a model
 * the owner picks at a company (Venice, or any OpenAI-compatible address he types).
 *
 * The default policy refuses every hosted model, which left a model he had chosen
 * unreachable with only "your privacy setting" to say why. Now the refusal is a question
 * asked once, in plain words: what is said to her goes to that provider, it is his choice,
 * and when he accepts the gate lets his model through. The policy stays his to change back.
 */
object HostedDisclosure {

    /** True when the model he selected, for the phone or for her, is refused only by the route policy. */
    fun needed(config: LLMConfig): Boolean {
        if (config.routePolicy == RoutePolicy.ANY) return false
        return !config.routePolicy.allows(RouteClassifier.mainRoute(config)) ||
            !config.routePolicy.allows(RouteClassifier.personaRoute(config))
    }

    /** Where the chat would go: the host of the typed address, else the provider's name. */
    fun destination(config: LLMConfig): String {
        val provider = ProviderCatalog.canonicalName(config.activeProvider)
        val host = RouteClassifier.hostOf(RouteClassifier.endpointOf(config, provider))
        return host ?: provider
    }

    fun title(destination: String): String = "Send what we say to $destination?"

    fun text(destination: String): String =
        "This model runs at $destination, not on this phone. If you use it, everything said to her and by her goes " +
            "to $destination to be answered, and $destination can read it: your messages, and what her prompt holds " +
            "of her card and notes. It is your choice and you can switch back at any time under Privacy, " +
            "\"Where a model may run\". Your key stays in this phone's encrypted store, and is sent only to the " +
            "address you entered. This is asked once."

    /** [config] after he accepted at [now]: hosted models of his choice are no longer refused. */
    fun accept(config: LLMConfig, now: Long): LLMConfig =
        config.copy(routePolicy = RoutePolicy.ANY, hostedDisclosureAt = now)

    /** The base URL Venice's OpenAI-compatible API is reached at. */
    const val VENICE_BASE_URL = "https://api.venice.ai/api/v1"
    /** The suggested hosted pick ([com.opendroid.ai.core.persona.BrainModels.SUGGESTED_HOSTED]). */
    const val VENICE_UNCENSORED = "venice-uncensored-1-2"
    const val SUGGESTED = VENICE_UNCENSORED
    const val VENICE_ROLEPLAY = "venice-uncensored-role-play"
}
