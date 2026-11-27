package com.opendroid.ai.data.models

import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.allows
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What this build is set to before the owner has changed anything. Stock starts on a
 * hosted Google model; here the first provider is the one that can speak to a model end
 * to end encrypted or on the owner's own machine, with its address filled in.
 *
 * That start is a setting of its own ([BuildDefaults.fresh]) and not the default of the
 * fields: a setting is saved without the fields that equal their defaults, so a changed
 * default would change what an older saved setting means.
 */
class BuildDefaultsTest {

    private val custom = "Custom OpenAI Compatible"

    // The way SettingsRepository reads and writes a setting.
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `a fresh install starts on the compatible provider with Venice's address filled in`() {
        val fresh = BuildDefaults.fresh()

        assertEquals(custom, fresh.activeProvider)
        assertTrue(ProviderCatalog.isKnown(fresh.activeProvider))
        assertEquals("https://api.venice.ai/api/v1", fresh.customEndpoints[custom])
        // It starts on the model that is spoken to end to end encrypted, with time for it to think.
        assertEquals(BuildDefaults.MODEL, fresh.activeModel)
        assertEquals(BuildDefaults.MODEL, fresh.selectedModelFor(custom))
        assertTrue(com.opendroid.ai.core.llm.providers.VeniceE2ee.isE2eeModel(BuildDefaults.MODEL))
        assertEquals(120, fresh.resolvedCloudTimeoutSeconds())
        // Her own time is on from the start in this build, and (1.0.19) it is also the default a
        // saved setting falls back to: a setting that never wrote the old default reads as on.
        assertTrue(fresh.personaCheckInsEnabled)
        assertTrue(LLMConfig().personaCheckInsEnabled)
        // No key is assumed, and no model of its own for her replies.
        assertTrue(fresh.apiKeys.isEmpty())
        assertEquals("", fresh.personaChatModel)
        assertEquals("", fresh.personaChatModelProvider)
    }

    @Test
    fun `with that start nothing goes out readable until he chooses a private model or says otherwise`() {
        val fresh = BuildDefaults.fresh()
        // As it starts, both his commands and her replies go out end to end encrypted.
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.mainRoute(fresh))
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.personaRoute(fresh))
        assertTrue(fresh.routePolicy.allows(RouteClassifier.mainRoute(fresh)))
        // A plain hosted id typed in its place is refused until he allows such models himself.
        val plain = fresh.withSelectedModel(custom, "venice-uncensored-1-2")
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.mainRoute(plain))
        assertFalse(plain.routePolicy.allows(RouteClassifier.mainRoute(plain)))

        val encrypted = fresh.withSelectedModel(custom, "e2ee-gemma-4-26b-a4b-uncensored-p")
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.mainRoute(encrypted))
        assertTrue(encrypted.routePolicy.allows(RouteClassifier.mainRoute(encrypted)))

        val ownMachine = fresh.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"))
        assertEquals(RoutePrivacy.OWN_NETWORK, RouteClassifier.mainRoute(ownMachine))
    }

    @Test
    fun `a setting saved by an earlier build keeps its provider, also where that was never written down`() {
        // Gemini was the default when this was saved, so the provider is not in the text.
        for (saved in listOf("{}", """{"routePolicy":"ANY","isDarkMode":false}""")) {
            val earlier = json.decodeFromString<LLMConfig>(saved)
            assertEquals(saved, "Google Gemini", earlier.activeProvider)
            assertEquals(saved, ProviderCatalog.defaultModel("Google Gemini"), earlier.selectedModelFor("Google Gemini"))
            assertTrue(saved, earlier.customEndpoints.isEmpty())
        }
    }

    @Test
    fun `this build's start survives being saved and read again`() {
        val saved = json.encodeToString(BuildDefaults.fresh())
        assertTrue("the provider has to be written down, or it would read back as stock", saved.contains(custom))

        val readBack = json.decodeFromString<LLMConfig>(saved)
        assertEquals(BuildDefaults.fresh(), readBack)
    }

    @Test
    fun `a saved setting keeps what it says`() {
        val his = json.decodeFromString<LLMConfig>(
            """{"activeProvider":"Ollama","activeModel":"gemma3:4b","customEndpoints":{"Custom OpenAI Compatible":"http://127.0.0.1:8080/v1"}}"""
        )
        assertEquals("Ollama", his.activeProvider)
        assertEquals("gemma3:4b", his.selectedModelFor("Ollama"))
        assertEquals("http://127.0.0.1:8080/v1", his.customEndpoints[custom])

        // A provider picked explicitly is switched to like any other, Gemini included.
        val gemini = BuildDefaults.fresh().withActiveProvider("Google Gemini")
        assertEquals("Google Gemini", gemini.activeProvider)
        assertEquals(ProviderCatalog.defaultModel("Google Gemini"), gemini.selectedModelFor("Google Gemini"))
        assertEquals("Google Gemini", json.decodeFromString<LLMConfig>(json.encodeToString(gemini)).activeProvider)
    }

    // ── The provider a model for her replies was typed for ───────────────────────────

    @Test
    fun `a reply model saved without its provider is tied to the provider her replies go to`() {
        val onMain = LLMConfig(activeProvider = "OpenRouter", personaChatModel = "some/model")
        assertEquals("OpenRouter", onMain.withReplyModelProviderRecorded().personaChatModelProvider)

        val onHerOwn = onMain.copy(personaChatProvider = custom)
        assertEquals(custom, onHerOwn.withReplyModelProviderRecorded().personaChatModelProvider)
    }

    @Test
    fun `a provider already recorded is kept, and without a model nothing is recorded`() {
        val recorded = LLMConfig(
            activeProvider = "Ollama",
            personaChatModel = "some/model",
            personaChatModelProvider = "OpenRouter"
        )
        assertEquals(recorded, recorded.withReplyModelProviderRecorded())

        val noModel = LLMConfig(activeProvider = "Ollama")
        assertEquals("", noModel.withReplyModelProviderRecorded().personaChatModelProvider)
    }
}
