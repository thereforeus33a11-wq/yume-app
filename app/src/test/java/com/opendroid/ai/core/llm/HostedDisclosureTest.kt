package com.opendroid.ai.core.llm

import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A model he picks at Venice, or at any address he types, is asked about once and then not blocked. */
class HostedDisclosureTest {

    private fun veniceChoice(model: String) = LLMConfig(
        activeProvider = "Custom OpenAI Compatible",
        activeModel = model,
        selectedModels = mapOf("Custom OpenAI Compatible" to model),
        customEndpoints = mapOf("Custom OpenAI Compatible" to HostedDisclosure.VENICE_BASE_URL),
    )

    @Test
    fun `the default policy refuses a plain Venice model, and the disclosure is what is asked`() {
        for (id in listOf(HostedDisclosure.VENICE_UNCENSORED, HostedDisclosure.VENICE_ROLEPLAY)) {
            val config = veniceChoice(id)
            assertEquals(RoutePolicy.ENCRYPTED, config.routePolicy)
            assertTrue(id, HostedDisclosure.needed(config))
            assertEquals("api.venice.ai", HostedDisclosure.destination(config))
        }
    }

    @Test
    fun `after he accepts, the gate lets the model through and the disclosure is not asked again`() {
        val config = HostedDisclosure.accept(veniceChoice(HostedDisclosure.VENICE_UNCENSORED), now = 1234L)
        assertEquals(RoutePolicy.ANY, config.routePolicy)
        assertEquals(1234L, config.hostedDisclosureAt)
        assertFalse(HostedDisclosure.needed(config))
        assertTrue(config.routePolicy.allows(RouteClassifier.mainRoute(config)))
        assertTrue(config.routePolicy.allows(RouteClassifier.personaRoute(config)))
    }

    @Test
    fun `any OpenAI-compatible address he types is the same, and says where it goes`() {
        val config = LLMConfig(
            activeProvider = "Custom OpenAI Compatible",
            selectedModels = mapOf("Custom OpenAI Compatible" to "some-model"),
            customEndpoints = mapOf("Custom OpenAI Compatible" to "https://example.org/v1"),
        )
        assertTrue(HostedDisclosure.needed(config))
        assertEquals("example.org", HostedDisclosure.destination(config))
        assertTrue(HostedDisclosure.text("example.org").contains("example.org can read it"))
    }

    @Test
    fun `a model on his own network or this phone is not asked about`() {
        val own = LLMConfig(
            activeProvider = "Custom OpenAI Compatible",
            selectedModels = mapOf("Custom OpenAI Compatible" to "m"),
            customEndpoints = mapOf("Custom OpenAI Compatible" to "http://192.168.1.20:8080/v1"),
        )
        assertFalse(HostedDisclosure.needed(own))
    }

    @Test
    fun `the Venice address and model ids are the ones the API uses`() {
        assertEquals("https://api.venice.ai/api/v1", HostedDisclosure.VENICE_BASE_URL)
        assertEquals("venice-uncensored-1-2", HostedDisclosure.VENICE_UNCENSORED)
        assertEquals("venice-uncensored-role-play", HostedDisclosure.VENICE_ROLEPLAY)
    }

    @Test
    fun `Venice Uncensored 1_2 is the suggested hosted pick and leads the shortlist`() {
        assertEquals(HostedDisclosure.VENICE_UNCENSORED, HostedDisclosure.SUGGESTED)
        assertEquals(HostedDisclosure.SUGGESTED, com.opendroid.ai.core.persona.BrainModels.SUGGESTED_HOSTED)
        assertEquals(HostedDisclosure.SUGGESTED, com.opendroid.ai.core.persona.BrainModels.SHORTLIST.first().id)
    }
}
