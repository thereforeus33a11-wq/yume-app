package com.opendroid.ai.core.llm

import com.opendroid.ai.core.agent.ActionRisk
import com.opendroid.ai.core.agent.ActionRiskPolicy
import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.data.models.LLMConfig

/** Pure policy for provider fallback ordering and trust-boundary checks. */
object ProviderSelectionPolicy {
    fun explicitFallbacks(
        activeProvider: String,
        configuredFallbacks: Iterable<String>,
        risk: ActionRisk
    ): List<String> {
        if (!ActionRiskPolicy.allowsAutomaticFallback(risk)) return emptyList()

        val active = ProviderCatalog.canonicalName(activeProvider)
        return configuredFallbacks
            .map(ProviderCatalog::canonicalName)
            .filter { ProviderCatalog.isKnown(it) }
            .filter { it != active }
            .distinct()
    }

    /**
     * The [fallbacks] a request on the active provider's route may be handed to. A
     * fallback is sent the same request, step results and all, so it is kept only if the
     * route policy allows its route and that route is at least as private as the one the
     * request was already on: a retry never widens who can read it.
     */
    fun keepingRoutePrivate(config: LLMConfig, fallbacks: List<String>): List<String> {
        val activeRoute = RouteClassifier.mainRoute(config)
        return fallbacks.filter { name ->
            val route = RouteClassifier.classify(config, name)
            config.routePolicy.allows(route) && route.isAtLeastAsPrivateAs(activeRoute)
        }
    }

    /**
     * [explicitFallbacks] only sees the plan going in. A fallback's answer can add
     * steps, so it must stay within the same risk limit or be discarded.
     */
    fun acceptsOutput(isFallback: Boolean, outputActions: Collection<String>): Boolean =
        !isFallback || ActionRiskPolicy.allowsAutomaticFallback(ActionSchema.highestRisk(outputActions))

    /**
     * Whether a planner's failure may be answered by asking the next configured planner.
     * Only an answer with no plan in it counts: one that cannot be read, and one that
     * came back empty because the model spent its length limit before it wrote anything
     * (a model that reasons first). Both are the same thing to the plan: nothing to act
     * on, from a provider that did answer. Any other failure is reported as it is.
     */
    fun shouldEscalateMalformed(error: LLMError, hasNextProvider: Boolean): Boolean =
        (error == LLMError.MalformedResponse || error == LLMError.ReplyLimitReached) && hasNextProvider

    fun terminalError(activeProvider: String, providerCount: Int): LLMError =
        if (providerCount == 1 && ProviderCatalog.isOnDevice(activeProvider)) {
            LLMError.SafeFallbackUnavailable
        } else {
            LLMError.MalformedResponse
        }
}
