package com.opendroid.ai.core.life.eyes

import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.data.models.EyesBounds
import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which models may be her eyes: decided where her brain's are ([VenicePrivateTier]: a list
 * fetched now, else the one kept from "Check Venice's list", else this build's copy), and
 * the Anonymized tier never.
 */
class EyesModelsTest {

    private fun listing(vararg models: String) = """{"object":"list","data":[${models.joinToString(",")}]}"""

    private fun model(id: String, vision: Boolean? = true, privacy: String? = "private"): String {
        val capabilities = vision?.let { """"capabilities":{"supportsVision":$it,"supportsFunctionCalling":true}""" }
        val tier = privacy?.let { """"privacy":"$it"""" }
        return """{"id":"$id","type":"text","model_spec":{${listOfNotNull(capabilities, tier).joinToString(",")}}}"""
    }

    private val config = LLMConfig()
    private fun parsed(vararg models: String) = VenicePrivateTier.parse(listing(*models))!!

    @Test
    fun `his three choices are Private-tier vision models in the build's copy of Venice's list, the build's default first`() {
        assertEquals(listOf("google-gemma-4-31b-it", "mistral-small-3-2-24b-instruct", "qwen3-vl-235b-a22b"), EyesModels.CHOICES)
        assertEquals(EyesBounds.DEFAULT_MODEL, EyesModels.DEFAULT)
        assertEquals(EyesModels.DEFAULT, LLMConfig().personaEyesModel)
        for (id in EyesModels.CHOICES) {
            assertTrue(id, VenicePrivateTier.isPrivateTier(id, config) && VenicePrivateTier.sees(id, config))
            assertEquals(id, EyesModels.Verdict.Accepted(listed = false), EyesModels.judge(id, config))
        }
    }

    @Test
    fun `Venice's list decides where it names the model, read as her brain's list is read`() {
        val list = parsed(
            model("qwen3-vl-235b-a22b"),
            model("some-new-vl-model"),
            model("venice-uncensored", vision = false),
            model("mistral-small-3-2-24b-instruct", privacy = "anonymized")
        )
        assertEquals(EyesModels.Verdict.Accepted(listed = true), EyesModels.judge("qwen3-vl-235b-a22b", config, list))
        // A model this build does not know is taken when Venice lists it so.
        assertEquals(EyesModels.Verdict.Accepted(listed = true), EyesModels.judge("some-new-vl-model", config, list))
        assertTrue(EyesModels.judge("venice-uncensored", config, list) is EyesModels.Verdict.Refused)
        assertTrue(EyesModels.judge("mistral-small-3-2-24b-instruct", config, list) is EyesModels.Verdict.Refused)
        // Not listed at all: Venice no longer has it.
        assertTrue(EyesModels.judge("google-gemma-3-27b-it", config, list) is EyesModels.Verdict.Refused)
    }

    @Test
    fun `what "Check Venice's list" kept on the phone decides without a fetch, as it does for her brain`() {
        val kept = VenicePrivateTier.withLive(config, parsed(model("some-new-vl-model"), model("qwen3-vl-235b-a22b", privacy = "anonymized")), 5L)
        assertEquals(EyesModels.Verdict.Accepted(listed = true), EyesModels.judge("some-new-vl-model", kept))
        assertTrue(EyesModels.judge("qwen3-vl-235b-a22b", kept) is EyesModels.Verdict.Refused)
        // Private-tier vision models the build knows that the lists of the eyes did not: one list for both now.
        for (id in listOf("qwen-3-8-27b", "qwen3-6-27b", "gemma-4-uncensored")) {
            assertEquals(id, EyesModels.Verdict.Accepted(listed = false), EyesModels.judge(id, config))
            assertTrue(id, VenicePrivateTier.sees(id, config))
        }
    }

    @Test
    fun `without a list the build's copy decides, and an id it does not hold is refused`() {
        assertEquals(EyesModels.Verdict.Accepted(listed = false), EyesModels.judge("  Google-Gemma-4-31B-it ", config))
        assertTrue(EyesModels.judge("some-new-vl-model", config) is EyesModels.Verdict.Refused)
        // A Private-tier model that does not see is no eyes.
        assertTrue(EyesModels.judge("deepseek-v3.2", config) is EyesModels.Verdict.Refused)
        assertTrue(EyesModels.judge("", config) is EyesModels.Verdict.Refused)
        assertTrue(EyesModels.judge("not a model id!", config) is EyesModels.Verdict.Refused)
        // An encrypted model is never of the Private tier.
        assertTrue(EyesModels.judge("e2ee-qwen3-vl-30b-a3b-p", config) is EyesModels.Verdict.Refused)
    }

    @Test
    fun `the Anonymized tier is always refused, even where a list calls it private and seeing`() {
        val list = parsed(model("claude-sonnet-45"), model("openai-gpt-52"), model("gemini-3-pro"))
        for (id in listOf("claude-sonnet-45", "openai-gpt-52", "gemini-3-pro", "Claude-Opus-45")) {
            assertTrue(EyesModels.anonymized(id))
            assertTrue(id, EyesModels.judge(id, config, list) is EyesModels.Verdict.Refused)
            assertTrue(id, EyesModels.judge(id, config) is EyesModels.Verdict.Refused)
            assertFalse(HerEyes.modelAllowed(id.lowercase()))
        }
        assertFalse(EyesModels.anonymized("google-gemma-4-31b-it"))
    }
}
