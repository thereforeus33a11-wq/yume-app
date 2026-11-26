package com.opendroid.ai.core.mind

import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What one beat of hers asks of her brain on Venice: her request, marked as hers, and how long its prompt may stay cached. */
class MindLinkTest {

    private val world = listOf(ChatMessage("beat-0-world", "[14:03:05.0] he typed: \"hi\"", ChatMessage.Sender.USER))

    @Test
    fun `a beat while she is with him is never kept cached longer, a beat of her own time may be`() {
        // He switched on the longer cache for her own time (decision 7).
        val config = LLMConfig(personaPromptCacheExtended = true)
        val talk = VeniceMindLink.requestFor(BeatPrompt.Request("prefix", world, BeatPrompt.LISTENING_TOKENS, own = false), config)
        // Read as a moment of hers (an empty beat is hers), but his live talk is in it: the host's default.
        assertTrue(talk.ownMoment)
        assertTrue(talk.withHim)
        assertFalse(OpenAiCompatExtras.keepsLonger(talk, chosen = true))
        // A beat of her own time with text alone asks, where he chose it; not otherwise.
        val own = VeniceMindLink.requestFor(BeatPrompt.Request("prefix", world, BeatPrompt.SPEAKING_TOKENS, own = true), config)
        assertFalse(own.withHim)
        assertTrue(OpenAiCompatExtras.keepsLonger(own, chosen = true))
        assertFalse(OpenAiCompatExtras.keepsLonger(own, chosen = false))
    }

    @Test
    fun `a beat runs with her hidden thinking off, its own room, and nothing to retry`() {
        val asked = VeniceMindLink.requestFor(BeatPrompt.Request("prefix", world, BeatPrompt.LISTENING_TOKENS, own = false), LLMConfig())
        assertTrue(asked.persona)
        assertTrue(asked.thinkingOff)
        assertTrue(asked.keepsOwnSampling)
        assertEquals(BeatPrompt.LISTENING_TOKENS, asked.maxTokens)
        assertEquals(com.opendroid.ai.core.llm.RetryPolicy.NONE, asked.retryPolicy)
    }
}
