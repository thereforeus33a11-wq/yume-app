package com.opendroid.ai.core.llm

import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionTestPlannerTest {

    @Test
    fun `connection test persists the on-screen key and endpoint before probing`() {
        // The provider under test reads the saved config; the key field saves on a 1 s
        // debounce, so the saved config can still hold the previous key.
        val saved = LLMConfig(
            apiKeys = mapOf("Custom OpenAI Compatible" to "old-key", "OpenAI" to "sk-openai"),
            customEndpoints = mapOf("Custom OpenAI Compatible" to "https://old.example/v1")
        )
        val onScreen = saved.copy(
            apiKeys = saved.apiKeys + ("Custom OpenAI Compatible" to "new-key"),
            customEndpoints = mapOf("Custom OpenAI Compatible" to "https://new.example/v1")
        )

        val flushed = ConnectionTestPlanner.withCandidateConnection(
            saved = saved,
            candidate = onScreen,
            providerName = "Custom OpenAI Compatible"
        )

        assertEquals("new-key", flushed.apiKeys["Custom OpenAI Compatible"])
        assertEquals("https://new.example/v1", flushed.customEndpoints["Custom OpenAI Compatible"])
        assertEquals("sk-openai", flushed.apiKeys["OpenAI"])
    }

    @Test
    fun `connection test persists the on-screen Ollama url`() {
        val saved = LLMConfig(ollamaUrl = "http://old:11434")
        val flushed = ConnectionTestPlanner.withCandidateConnection(
            saved = saved,
            candidate = saved.copy(ollamaUrl = "http://new:11434"),
            providerName = "Ollama"
        )
        assertEquals("http://new:11434", flushed.ollamaUrl)
    }

    @Test
    fun `missing api key is AuthMissing without probing`() {
        val gap = ConnectionTestPlanner.configurationGap(
            LLMConfig(activeProvider = "OpenAI", apiKeys = emptyMap()),
            "OpenAI"
        )
        assertEquals(LLMError.AuthMissing, gap?.reason)
        assertEquals("OpenAI", gap?.provider)
    }

    @Test
    fun `configured providers exclude incomplete snapshots`() {
        val config = LLMConfig(
            apiKeys = mapOf("OpenAI" to "sk-test"),
            ollamaUrl = "",
            copilotUrl = ""
        )
        val configured = ConnectionTestPlanner.configuredProviders(config)
        assertTrue(configured.contains("OpenAI"))
        assertTrue(!configured.contains("Ollama"))
        assertTrue(!configured.contains("Copilot API"))
        assertNull(ConnectionTestPlanner.configurationGap(config, "OpenAI"))
    }

    @Test
    fun `custom endpoint missing is RequestInvalid`() {
        val gap = ConnectionTestPlanner.configurationGap(
            LLMConfig(apiKeys = mapOf("Custom OpenAI Compatible" to "sk")),
            "Custom OpenAI Compatible"
        )
        assertEquals(LLMError.RequestInvalid, gap?.reason)
    }

    @Test
    fun `a server on his own machine needs no key, any other address does`() {
        val custom = "Custom OpenAI Compatible"
        for (own in listOf("http://127.0.0.1:8080/v1", "http://192.168.1.20:1234/v1", "http://desktop.local:8080/v1")) {
            val config = LLMConfig(customEndpoints = mapOf(custom to own))
            assertEquals(own, null, ConnectionTestPlanner.configurationGap(config, custom))
        }
        for (hosted in listOf("https://api.venice.ai/api/v1", "https://example.com/v1")) {
            val config = LLMConfig(customEndpoints = mapOf(custom to hosted))
            assertEquals(hosted, LLMError.AuthMissing, ConnectionTestPlanner.configurationGap(config, custom)?.reason)
        }
        // The address this build starts with is a hosted one: a key is still asked for.
        assertEquals(LLMError.AuthMissing, ConnectionTestPlanner.configurationGap(BuildDefaults.fresh(), custom)?.reason)
    }

    @Test
    fun `cloud providers derive from the catalog and exclude on-device entries`() {
        val cloud = ConnectionTestPlanner.cloudProviders()
        val expected = ProviderCatalog.providers
            .filter { spec -> spec.canonicalName != ProviderCatalog.ON_DEVICE }
            .filter { spec -> spec.canonicalName != "LiteRT-LM (On-device)" }
            .map { spec -> spec.displayName }

        assertEquals(expected, cloud)
        assertTrue(cloud.contains("Ollama"))
        assertTrue(!cloud.contains(ProviderCatalog.ON_DEVICE))
        assertTrue(!cloud.contains(ProviderCatalog.LEGACY_ON_DEVICE))
        assertTrue(!cloud.contains("LiteRT-LM (On-device)"))
    }

    @Test
    fun `success never encodes failure as latency`() {
        val connected = ConnectionTestPlanner.success(
            provider = "OpenAI",
            model = "gpt-4o",
            latencyMs = 342L,
            testedAtMillis = 1L
        )
        assertEquals(342L, connected.latencyMs)
        assertEquals("gpt-4o", connected.model)
    }

    @Test
    fun `a key typed for another host does not count as the key for this address, and its host travels with it`() {
        val custom = "Custom OpenAI Compatible"
        val typedAtVenice = LLMConfig(
            activeProvider = custom,
            apiKeys = mapOf(custom to "venice-key"),
            apiKeyHosts = mapOf(custom to "api.venice.ai"),
            customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
        )
        assertEquals(null, ConnectionTestPlanner.configurationGap(typedAtVenice, custom))
        // Another service: its key is still to be entered, and that is what is said, not
        // that no key is there. His own machine needs none.
        val elsewhere = typedAtVenice.copy(customEndpoints = mapOf(custom to "https://openrouter.ai/api/v1"))
        assertEquals(LLMError.KeyForOtherAddress, ConnectionTestPlanner.configurationGap(elsewhere, custom)?.reason)
        val noKey = elsewhere.copy(apiKeys = emptyMap(), apiKeyHosts = emptyMap())
        assertEquals(LLMError.AuthMissing, ConnectionTestPlanner.configurationGap(noKey, custom)?.reason)
        val own = typedAtVenice.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"))
        assertEquals(null, ConnectionTestPlanner.configurationGap(own, custom))

        // The key on screen is written with the host it was typed for, or with none.
        val saved = LLMConfig(apiKeys = mapOf(custom to "old"), apiKeyHosts = mapOf(custom to "old.example.com"))
        val flushed = ConnectionTestPlanner.withCandidateConnection(saved, typedAtVenice, custom)
        assertEquals("venice-key", flushed.apiKeys[custom])
        assertEquals("api.venice.ai", flushed.apiKeyHosts[custom])
        val unrecorded = ConnectionTestPlanner.withCandidateConnection(saved, typedAtVenice.copy(apiKeyHosts = emptyMap()), custom)
        assertEquals(null, unrecorded.apiKeyHosts[custom])
    }
}
