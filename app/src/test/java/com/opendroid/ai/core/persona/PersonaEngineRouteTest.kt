package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ProviderCatalog
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her prompt says whether a screenshot is attached. That line has to be true: the
 * encrypted exchange carries no images, so there she is told she cannot see the screen.
 */
class PersonaEngineRouteTest {

    private val custom = "Custom OpenAI Compatible"

    private val seesImages = LLMConfig(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "some-vision-model"),
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1"),
        personaChatSeesImages = true
    )

    @Test
    fun `a screenshot reaches a chat model that reads images on a route that carries them`() {
        assertTrue(PersonaEngine.imagesReachChatModel(seesImages))
        // A model on his own machine, spoken to through the OpenAI-compatible provider.
        assertTrue(
            PersonaEngine.imagesReachChatModel(seesImages.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:11434/v1")))
        )
        assertTrue(
            PersonaEngine.imagesReachChatModel(seesImages.copy(customEndpoints = mapOf(custom to "http://127.0.0.1:8080/v1")))
        )
    }

    @Test
    fun `a provider whose request has no place for an image gets none, however the switch is set`() {
        // The Ollama provider writes an image the way Ollama's own interface takes one, so it carries them.
        val ollama = seesImages.copy(personaChatProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434")
        assertTrue(PersonaEngine.imagesReachChatModel(ollama))
        assertTrue(PersonaEngine.imagesReachChatModel(ollama.copy(personaChatProvider = "", activeProvider = "Ollama")))
        assertTrue(PersonaEngine.carriesImages("Ollama"))

        // The models that run inside the app are handed text only.
        for (onDevice in listOf("On-Device AI", "Gemma 4 (On-device)", "LiteRT-LM (On-device)")) {
            assertFalse(onDevice, PersonaEngine.imagesReachChatModel(seesImages.copy(personaChatProvider = onDevice)))
            assertFalse(onDevice, PersonaEngine.imagesReachChatModel(seesImages.copy(activeProvider = onDevice)))
            assertFalse(onDevice, PersonaEngine.carriesImages(onDevice))
        }

        // Her provider decides, not the main one: the main model may run inside the app while hers reads images.
        assertTrue(
            PersonaEngine.imagesReachChatModel(seesImages.copy(activeProvider = "On-Device AI", personaChatProvider = custom))
        )
        for (carries in listOf(custom, "OpenAI", "Anthropic Claude", "Google Gemini", "OpenRouter")) {
            assertTrue(carries, PersonaEngine.carriesImages(carries))
        }
        assertEquals(custom, PersonaEngine.chatProviderOrMain(seesImages))
        assertEquals("Ollama", PersonaEngine.chatProviderOrMain(ollama))
        // Nothing set for her replies means the main provider.
        assertEquals(custom, PersonaEngine.chatProviderOrMain(seesImages.copy(personaChatProvider = " ")))
        // A name the app does not know is kept, as the reply itself keeps it: her replies
        // never move to another provider because a name stopped matching.
        assertEquals(
            "No Such Provider",
            PersonaEngine.chatProviderOrMain(seesImages.copy(personaChatProvider = "No Such Provider"))
        )
    }

    @Test
    fun `on the encrypted route no screenshot is attached, however the switch is set`() {
        val encryptedReplies = seesImages.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p")
        assertFalse(PersonaEngine.imagesReachChatModel(encryptedReplies))

        val encryptedEverything = seesImages.copy(selectedModels = mapOf(custom to "e2ee-gemma-4-26b-a4b-uncensored-p"))
        assertFalse(PersonaEngine.imagesReachChatModel(encryptedEverything))
    }

    @Test
    fun `a model that was never said to read images gets none on any route`() {
        assertFalse(PersonaEngine.imagesReachChatModel(seesImages.copy(personaChatSeesImages = false)))
        assertFalse(PersonaEngine.imagesReachChatModel(LLMConfig(activeProvider = "On-Device AI")))
    }

    // ── Her replies do not move by themselves ────────────────────────────────────────

    @Test
    fun `only a blank setting means the main provider, any other name is handed on as it is`() {
        assertNull(PersonaEngine.chatProviderName(LLMConfig()))
        assertNull(PersonaEngine.chatProviderName(LLMConfig(personaChatProvider = "   ")))
        assertEquals("Ollama", PersonaEngine.chatProviderName(LLMConfig(personaChatProvider = " Ollama ")))
        // A name this build does not know is not swapped for the main provider: the
        // factory answers it with a provider that fails before any network access.
        assertEquals("Requesty", PersonaEngine.chatProviderName(LLMConfig(personaChatProvider = "Requesty")))
        // An older name of a provider is still that provider.
        assertEquals(
            ProviderCatalog.canonicalName(ProviderCatalog.LEGACY_ON_DEVICE),
            PersonaEngine.chatProviderName(LLMConfig(personaChatProvider = ProviderCatalog.LEGACY_ON_DEVICE))
        )
    }

    private fun request(temperature: Float, maxTokens: Int) = LLMRequest(
        systemPrompt = "card",
        messages = listOf(ChatMessage("1", "oi", ChatMessage.Sender.USER)),
        temperature = temperature,
        maxTokens = maxTokens,
        responseFormat = ResponseFormat.TEXT
    )

    @Test
    fun `a request of hers is marked as hers and carries her model and options`() {
        val config = LLMConfig(personaChatModel = " e2ee-test-model ", personaChatExtraBody = " {\"top_p\":0.9} ")
        val hers = PersonaEngine.requestOfHers(request(PersonaEngine.CHAT_TEMPERATURE, PersonaEngine.CHAT_MAX_TOKENS), config)

        assertTrue(hers.persona)
        assertEquals("e2ee-test-model", hers.modelOverride)
        assertEquals("{\"top_p\":0.9}", hers.extraBodyOverride)
        assertEquals(1200, hers.maxTokens)

        val plain = PersonaEngine.requestOfHers(request(PersonaEngine.CHAT_TEMPERATURE, 160), LLMConfig())
        assertTrue("still hers with nothing set for her replies", plain.persona)
        assertNull(plain.modelOverride)
        assertNull(plain.extraBodyOverride)
    }

    @Test
    fun `the options typed for her replies may set the sampling of a reply and of nothing else`() {
        val config = LLMConfig(personaChatExtraBody = "{\"temperature\":1.1,\"max_tokens\":900}")
        // Her chat reply and a moment of her own.
        assertFalse(PersonaEngine.requestOfHers(request(PersonaEngine.CHAT_TEMPERATURE, PersonaEngine.CHAT_MAX_TOKENS), config).keepsOwnSampling)
        assertFalse(PersonaEngine.requestOfHers(request(PersonaEngine.CHAT_TEMPERATURE, 160), config).keepsOwnSampling)
        // Her notebook pass, her line about a result, a plan for a command of hers.
        assertTrue(PersonaEngine.requestOfHers(request(0.2f, 240), config).keepsOwnSampling)
        assertTrue(PersonaEngine.requestOfHers(request(0.6f, 200), config).keepsOwnSampling)
        assertTrue(PersonaEngine.requestOfHers(request(0.1f, 1500), config).keepsOwnSampling)
    }

    @Test
    fun `her reply and a moment of her own ask for her hidden thinking to be off, and nothing else does`() {
        val plain = LLMConfig()
        // Her chat reply and a moment of her own, with nothing typed for her.
        assertTrue(PersonaEngine.requestOfHers(request(PersonaEngine.CHAT_TEMPERATURE, PersonaEngine.CHAT_MAX_TOKENS), plain).thinkingOff)
        assertTrue(PersonaEngine.requestOfHers(PersonaEngine.ownTimeRequest("system text"), plain).thinkingOff)
        // Her notebook pass, her sleep pass, her line about a result, a plan for a command of hers keep theirs.
        for (other in listOf(request(0.2f, 240), request(PersonaSleepPass.TEMPERATURE, 900), request(0.6f, 200), request(0.1f, 1500))) {
            assertFalse("${other.temperature}", PersonaEngine.requestOfHers(other, plain).thinkingOff)
        }
        // A request that is not hers, the planner's for his own command, never asks it.
        assertFalse(request(0.1f, 1500).thinkingOff)
        // Options he typed for her are hers to set: nothing is added to them, whatever they say.
        val typed = LLMConfig(personaChatExtraBody = "{\"presence_penalty\":0.3}")
        val hers = PersonaEngine.requestOfHers(request(PersonaEngine.CHAT_TEMPERATURE, PersonaEngine.CHAT_MAX_TOKENS), typed)
        assertFalse(hers.thinkingOff)
        assertEquals("{\"presence_penalty\":0.3}", hers.extraBodyOverride)
        // Blank is nothing typed.
        assertTrue(PersonaEngine.requestOfHers(request(PersonaEngine.CHAT_TEMPERATURE, 160), LLMConfig(personaChatExtraBody = "  ")).thinkingOff)
    }
}
