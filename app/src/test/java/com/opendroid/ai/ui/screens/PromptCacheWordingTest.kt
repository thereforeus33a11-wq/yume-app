package com.opendroid.ai.ui.screens

import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.llm.providers.VeniceE2ee
import com.opendroid.ai.core.llm.providers.VeniceE2eeMessages
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the switch for her prompt cache (his decision 7) says, held against what the code does. */
class PromptCacheWordingTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `it is off until he switches it on, and the card offers it`() {
        assertTrue(PROMPT_CACHE_HINT.startsWith("Off unless you switch it on."))
        assertFalse(LLMConfig().personaPromptCacheExtended)
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertTrue(card.contains("checked = config.personaPromptCacheExtended,"))
        assertTrue(card.contains("onCheckedChange = viewModel::updatePersonaPromptCacheExtended"))
        assertTrue(source("ui/viewmodel/SettingsViewModel.kt").contains("current.copy(personaPromptCacheExtended = enabled)"))
    }

    @Test
    fun `what it says about the key and the longer cache is what is sent`() {
        val venice = "https://api.venice.ai/api/v1"
        assertTrue(PROMPT_CACHE_HINT.contains("is sent with a cache key that changes every day and says nothing about you"))
        assertTrue(OpenAiCompatExtras.promptCacheFields(venice, persona = true, streamId = "her-0", extended = false).keys == setOf("prompt_cache_key"))
        assertTrue(PROMPT_CACHE_HINT.contains("ask Venice to keep it longer, up to about a day"))
        assertTrue(OpenAiCompatExtras.promptCacheFields(venice, persona = true, streamId = "her-0", extended = true)["prompt_cache_retention"] == "extended")
        assertTrue(source("core/llm/providers/CustomOpenAIProvider.kt").contains("extended = OpenAiCompatExtras.keepsLonger(request, chosen = route.config.personaPromptCacheExtended)"))
    }

    @Test
    fun `the calls it names are the calls that ask, and the ones it rules out do not`() {
        assertTrue(PROMPT_CACHE_HINT.contains("On, her moments of her own and the steps of her outings, when they carry no picture and no sound, ask Venice to keep it longer"))
        assertTrue(PROMPT_CACHE_HINT.contains("Her replies to you, any call with a picture or a sound in it, and her end to end encrypted model are never asked."))
        val config = LLMConfig(personaPromptCacheExtended = true)
        val moment = PersonaEngine.requestOfHers(PersonaEngine.ownTimeRequest("her prompt"), config)
        val step = PersonaEngine.requestOfHers(PersonaEngine.outingRequest("her prompt"), config)
        assertTrue(OpenAiCompatExtras.keepsLonger(moment, chosen = true))
        assertTrue(OpenAiCompatExtras.keepsLonger(step, chosen = true))
        // A look of her own that carries what she sees, and a sound of him: the default.
        val look = PersonaEngine.requestOfHers(PersonaEngine.withPictures(PersonaEngine.outingRequest("her prompt", look = true), listOf("aGk=")), config)
        assertFalse(OpenAiCompatExtras.keepsLonger(look, chosen = true))
        val heard = moment.copy(messages = moment.messages.map { it.copy(audioBase64 = "aGk=") })
        assertFalse(OpenAiCompatExtras.keepsLonger(heard, chosen = true))
        // Her reply to him, with or without his screen: the default.
        val his = listOf(ChatMessage("1", "hey", ChatMessage.Sender.USER))
        val reply = PersonaEngine.requestOfHers(PersonaEngine.replyRequest("her prompt", his), config)
        assertFalse(OpenAiCompatExtras.keepsLonger(reply, chosen = true))
        assertFalse(OpenAiCompatExtras.keepsLonger(PersonaEngine.withPictures(reply, listOf("aGk=")), chosen = true))
        // Not chosen: nothing asks.
        assertFalse(OpenAiCompatExtras.keepsLonger(moment, chosen = false))
    }

    @Test
    fun `what it says Venice then holds is what a moment of hers is sent`() {
        assertTrue(PROMPT_CACHE_HINT.contains("Venice then holds the whole prompt of each of those calls for that long"))
        assertTrue(PROMPT_CACHE_HINT.contains("your recent talk with her"))
        // Her moment's prompt carries the talk with him, his lines as his.
        assertTrue(PersonaOwnTime.talkBlock(listOf(ChatMessage("1", "the bus was late", ChatMessage.Sender.USER))).contains("he: the bus was late"))
        val engine = source("core/persona/PersonaEngine.kt")
        val moment = engine.substringAfter("val systemPrompt = chatSystemPrompt(\n                    config, relevantContext(),").substringBefore("answeredWhole(")
        assertTrue(moment.contains("PersonaOwnTime.talkBlock(dialogue)"))
        assertTrue(moment.contains("phoneRecord = phoneDid,"))
        assertTrue(moment.contains("EarsPrompt.overheardLines"))
        assertTrue(PROMPT_CACHE_HINT.contains("what your phone did in the last day, what her ears overheard"))
    }

    @Test
    fun `her end to end encrypted model is never asked`() {
        assertTrue(PROMPT_CACHE_HINT.contains("and her end to end encrypted model are never asked."))
        // Whatever the request would carry, the encrypted body takes only its short list of options.
        val enclave = VeniceE2ee.generateKeyPair()
        val body = VeniceE2eeMessages.requestBody(
            "e2ee-her-model",
            mapOf("prompt_cache_key" to "her-0", "prompt_cache_retention" to "extended", "temperature" to 0.8),
            listOf(mapOf("role" to "user", "content" to VeniceE2ee.encrypt("hi", enclave.publicKeyHex)))
        )
        assertFalse(body.containsKey("prompt_cache_key"))
        assertFalse(body.containsKey("prompt_cache_retention"))
        assertTrue(body.containsKey("temperature"))
    }
}
