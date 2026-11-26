package com.opendroid.ai.core.llm

import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.data.models.LLMConfig

/**
 * Typed connection-test outcomes shared by Settings and Benchmark.
 * Latency is recorded only for successful responses — never as a failure sentinel.
 */
sealed class ConnectionTestState {
    data object Idle : ConnectionTestState()
    data class Testing(val provider: String, val index: Int = 1, val total: Int = 1) : ConnectionTestState()
    data class Connected(
        val provider: String,
        val model: String,
        val latencyMs: Long,
        val testedAtMillis: Long
    ) : ConnectionTestState()
    data class Failed(
        val provider: String,
        val model: String,
        val error: LLMError,
        val status: Int? = null,
        val retryAfterMillis: Long? = null,
        val testedAtMillis: Long
    ) : ConnectionTestState()
    data class ConfigMissing(
        val provider: String,
        val reason: LLMError,
        val testedAtMillis: Long
    ) : ConnectionTestState()
}

object ConnectionTestPlanner {
    private val onDeviceCanonicalNames = setOf(
        ProviderCatalog.ON_DEVICE,
        "LiteRT-LM (On-device)"
    )

    fun cloudProviders(): List<String> = ProviderCatalog.providers
        .filter { spec -> spec.canonicalName !in onDeviceCanonicalNames }
        .map { spec -> spec.displayName }

    fun configuredProviders(config: LLMConfig): List<String> =
        cloudProviders().filter { provider -> configurationGap(config, provider) == null }

    /**
     * Returns a local configuration failure without contacting the network, or
     * null when the provider snapshot is complete enough to probe.
     */
    fun configurationGap(config: LLMConfig, providerName: String): ConnectionTestState.ConfigMissing? {
        val provider = ProviderCatalog.canonicalName(providerName)
        when (provider) {
            "Ollama" -> if (config.ollamaUrl.isBlank()) {
                return ConnectionTestState.ConfigMissing(provider, LLMError.RequestInvalid, 0L)
            }
            "Copilot API" -> if (config.copilotUrl.isBlank()) {
                return ConnectionTestState.ConfigMissing(provider, LLMError.RequestInvalid, 0L)
            }
            "Custom OpenAI Compatible" -> {
                if (config.customEndpoints[provider].isNullOrBlank()) {
                    return ConnectionTestState.ConfigMissing(provider, LLMError.RequestInvalid, 0L)
                }
                // A server on his own machine asks for no key. A key that belongs to
                // another host is not one for this address, and is said to be that: "key
                // required" would send him looking for a key he has already entered.
                val endpoint = config.customEndpoints[provider].orEmpty()
                if (config.apiKeyFor(provider, endpoint).isBlank() && !apiKeyIsOptional(provider, endpoint)) {
                    val reason = if (config.apiKeys[provider].isNullOrBlank()) LLMError.AuthMissing else LLMError.KeyForOtherAddress
                    return ConnectionTestState.ConfigMissing(provider, reason, 0L)
                }
            }
            else -> if (ProviderCatalog.requiresApiKey(provider) &&
                config.apiKeys[provider].isNullOrBlank()
            ) {
                return ConnectionTestState.ConfigMissing(provider, LLMError.AuthMissing, 0L)
            }
        }
        return null
    }

    /**
     * [saved] with [providerName]'s key and endpoint taken from the on-screen [candidate].
     * The provider under test reads the saved config, and those fields save on a debounce,
     * so this is written before probing; otherwise a test started right after typing a
     * key would run against the previous one.
     */
    fun withCandidateConnection(saved: LLMConfig, candidate: LLMConfig, providerName: String): LLMConfig {
        val provider = ProviderCatalog.canonicalName(providerName)
        val withKey = candidate.apiKeys[provider]
            ?.let { key ->
                // The host the key on screen was typed for travels with it.
                val hosts = candidate.apiKeyHosts[provider]
                    ?.let { host -> saved.apiKeyHosts + (provider to host) }
                    ?: (saved.apiKeyHosts - provider)
                saved.copy(apiKeys = saved.apiKeys + (provider to key), apiKeyHosts = hosts)
            }
            ?: saved
        return when (provider) {
            "Ollama" -> withKey.copy(ollamaUrl = candidate.ollamaUrl)
            "Copilot API" -> withKey.copy(copilotUrl = candidate.copilotUrl)
            else -> candidate.customEndpoints[provider]
                ?.let { url -> withKey.copy(customEndpoints = withKey.customEndpoints + (provider to url)) }
                ?: withKey
        }
    }

    fun fromException(
        provider: String,
        model: String,
        throwable: Throwable,
        testedAtMillis: Long
    ): ConnectionTestState {
        val failure = throwable as? LLMException
            ?: LLMErrorMapper.fromThrowable(provider, model, throwable)
        return ConnectionTestState.Failed(
            provider = failure.provider,
            model = failure.model,
            error = failure.error,
            status = failure.status,
            retryAfterMillis = failure.retryAfterMillis,
            testedAtMillis = testedAtMillis
        )
    }

    fun success(
        provider: String,
        model: String,
        latencyMs: Long,
        testedAtMillis: Long
    ): ConnectionTestState.Connected = ConnectionTestState.Connected(
        provider = ProviderCatalog.canonicalName(provider),
        model = model,
        latencyMs = latencyMs,
        testedAtMillis = testedAtMillis
    )

    fun stamp(
        state: ConnectionTestState.ConfigMissing,
        testedAtMillis: Long
    ): ConnectionTestState.ConfigMissing = state.copy(testedAtMillis = testedAtMillis)
}
