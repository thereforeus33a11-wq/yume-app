package com.opendroid.ai.core.llm

import com.opendroid.ai.core.agent.ActionRisk
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderSelectionPolicyTest {
    @Test
    fun `fallback provider cannot answer with high impact actions`() {
        assertFalse(ProviderSelectionPolicy.acceptsOutput(isFallback = true, listOf("WEB_SEARCH", "SEND_SMS")))
        assertFalse(ProviderSelectionPolicy.acceptsOutput(isFallback = true, listOf("DELETE_FILE")))
        assertFalse(ProviderSelectionPolicy.acceptsOutput(isFallback = true, listOf("NOT_A_REAL_ACTION")))
    }

    @Test
    fun `fallback provider may answer with low impact actions or none`() {
        assertTrue(ProviderSelectionPolicy.acceptsOutput(isFallback = true, listOf("WEB_SEARCH")))
        assertTrue(ProviderSelectionPolicy.acceptsOutput(isFallback = true, emptyList()))
    }

    @Test
    fun `active provider output is not limited by fallback risk`() {
        assertTrue(ProviderSelectionPolicy.acceptsOutput(isFallback = false, listOf("SEND_SMS")))
    }

    @Test
    fun `only explicit configured providers are candidates`() {
        assertEquals(
            listOf("OpenAI", "Ollama"),
            ProviderSelectionPolicy.explicitFallbacks(
                activeProvider = "On-Device AI",
                configuredFallbacks = listOf("OpenAI", "OpenAI", "unknown", "Ollama"),
                risk = ActionRisk.READ_ONLY
            )
        )
    }

    @Test
    fun `high impact plans do not cross provider boundaries automatically`() {
        assertEquals(
            emptyList<String>(),
            ProviderSelectionPolicy.explicitFallbacks(
                activeProvider = "On-Device AI",
                configuredFallbacks = listOf("OpenAI"),
                risk = ActionRisk.IRREVERSIBLE
            )
        )
    }

    @Test
    fun `only malformed output can escalate and local exhaustion is explicit`() {
        assertTrue(ProviderSelectionPolicy.shouldEscalateMalformed(LLMError.MalformedResponse, true))
        assertFalse(ProviderSelectionPolicy.shouldEscalateMalformed(LLMError.Network, true))
        // A plan that came back empty at the length limit is no plan either: the next planner is asked.
        assertTrue(ProviderSelectionPolicy.shouldEscalateMalformed(LLMError.ReplyLimitReached, true))
        for (answerless in listOf(LLMError.MalformedResponse, LLMError.ReplyLimitReached)) {
            assertFalse(ProviderSelectionPolicy.shouldEscalateMalformed(answerless, false))
        }
        // A refusal, a failed check and a refused route are reported, never handed to another vendor.
        for (other in listOf(LLMError.ProviderRefused, LLMError.EncryptionCheckFailed, LLMError.PrivateRouteRequired, LLMError.ServerError)) {
            assertFalse(other.toString(), ProviderSelectionPolicy.shouldEscalateMalformed(other, true))
        }
        assertEquals(
            LLMError.SafeFallbackUnavailable,
            ProviderSelectionPolicy.terminalError("On-Device AI", 1)
        )
        assertEquals(
            LLMError.MalformedResponse,
            ProviderSelectionPolicy.terminalError("OpenAI", 1)
        )
    }

    private val custom = "Custom OpenAI Compatible"
    private val fallbacks = listOf("On-Device AI", "Ollama", custom, "OpenAI")

    /** Ollama on his own network, an encrypted model on the compatible provider, OpenAI hosted. */
    private fun routes(active: String, policy: RoutePolicy = RoutePolicy.ANY) = LLMConfig(
        routePolicy = policy,
        activeProvider = active,
        selectedModels = mapOf(custom to "e2ee-gemma-4-26b-a4b-uncensored-p", "OpenAI" to "gpt-4o"),
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1"),
        ollamaUrl = "http://192.168.1.20:11434"
    )

    @Test
    fun `a fallback is kept only if its route is at least as private as the active one`() {
        fun kept(active: String) =
            ProviderSelectionPolicy.keepingRoutePrivate(routes(active), fallbacks.filter { it != active })

        // A plan that started on the phone stays on the phone.
        assertEquals(emptyList<String>(), kept("On-Device AI"))
        assertEquals(listOf("On-Device AI"), kept("Ollama"))
        assertEquals(listOf("On-Device AI", "Ollama"), kept(custom))
        // Only a request that a host could already read may go to another host.
        assertEquals(listOf("On-Device AI", "Ollama", custom), kept("OpenAI"))
        assertEquals(
            listOf("OpenRouter"),
            ProviderSelectionPolicy.keepingRoutePrivate(routes("OpenAI"), listOf("OpenRouter"))
        )
    }

    @Test
    fun `a fallback on a route the policy refuses is dropped whatever the active route is`() {
        assertEquals(
            listOf("On-Device AI", "Ollama", custom),
            ProviderSelectionPolicy.keepingRoutePrivate(
                routes("OpenAI", RoutePolicy.ENCRYPTED), listOf("On-Device AI", "Ollama", custom, "OpenRouter")
            )
        )
        assertEquals(
            listOf("On-Device AI", "Ollama"),
            ProviderSelectionPolicy.keepingRoutePrivate(
                routes("OpenAI", RoutePolicy.OWN_HARDWARE), listOf("On-Device AI", "Ollama", custom, "OpenRouter")
            )
        )
    }

    @Test
    fun `the same provider is judged by where it is set up to run`() {
        // The compatible provider with a plain model is hosted; Ollama at a public address is too.
        val plain = routes(custom).copy(
            selectedModels = mapOf(custom to "some-plain-model"),
            ollamaUrl = "https://ollama.example.com"
        )
        assertEquals(listOf("OpenAI", "Ollama"), ProviderSelectionPolicy.keepingRoutePrivate(plain, listOf("OpenAI", "Ollama")))
        val encrypted = routes(custom).copy(ollamaUrl = "https://ollama.example.com")
        assertEquals(emptyList<String>(), ProviderSelectionPolicy.keepingRoutePrivate(encrypted, listOf("OpenAI", "Ollama")))
    }
}
