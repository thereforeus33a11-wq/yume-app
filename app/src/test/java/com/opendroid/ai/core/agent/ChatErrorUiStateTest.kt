package com.opendroid.ai.core.agent

import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.ProviderErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatErrorUiStateTest {

    @Test
    fun `auth failures open settings and never offer blind retry`() {
        val state = ChatErrorUiState.fromException(
            sessionId = "session",
            requestId = "req",
            runId = "run",
            failure = LLMErrorMapper.authMissing("OpenAI", "gpt-4o")
        )
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
        assertEquals(LLMError.AuthMissing, state.category)
    }

    @Test
    fun `retryable network failures offer retry`() {
        val state = ChatErrorUiState.fromException(
            sessionId = "session",
            requestId = "req",
            runId = "run",
            failure = LLMErrorMapper.fromThrowable(
                "OpenAI",
                "gpt-4o",
                java.net.UnknownHostException("offline")
            )
        )
        assertEquals(ChatErrorPrimaryAction.RETRY, state.primaryAction())
        assertEquals(LLMError.Network, state.category)
    }

    @Test
    fun `a mid-plan failure names the plan to resume, any other failure names none`() {
        val failure = LLMErrorMapper.fromThrowable("OpenAI", "gpt-4o", java.net.UnknownHostException("offline"))

        val midPlan = ChatErrorUiState.fromException("session", "plan-1", "run", failure, resumePlanId = "plan-1")
        val request = ChatErrorUiState.fromException("session", "msg-1", "run", failure)

        assertEquals("plan-1", midPlan.resumePlanId)
        assertEquals(null, request.resumePlanId)
    }

    @Test
    fun `error carries the session it was raised in`() {
        val state = ChatErrorUiState.fromException(
            sessionId = "session-a",
            requestId = "req",
            runId = "run",
            failure = LLMErrorMapper.authMissing("OpenAI", "gpt-4o")
        )
        assertEquals("session-a", state.sessionId)
    }

    @Test
    fun `rate limited failure with retry-after enters waiting phase until the window closes`() {
        val now = 1_000_000L
        val state = ChatErrorUiState.fromException(
            sessionId = "session",
            requestId = "req",
            runId = "run",
            failure = LLMErrorMapper.fromHttpFailure(
                provider = ProviderErrorDetail.Provider.OPENAI,
                model = "gpt-4o",
                httpStatus = 429,
                headers = mapOf("Retry-After" to "30"),
                rawBody = """{"error":{"type":"rate_limit_error"}}"""
            ),
            nowMillis = now
        )
        assertEquals(LLMError.RateLimited, state.category)
        assertEquals(ChatErrorPrimaryAction.RETRY, state.primaryAction())
        val phase = state.phase
        assertTrue(phase is ChatErrorUiState.Phase.WaitingUntil)
        assertEquals(now + 30_000L, (phase as ChatErrorUiState.Phase.WaitingUntil).epochMillis)
    }

    @Test
    fun `failure without retry-after stays in final phase`() {
        val state = ChatErrorUiState.fromException(
            sessionId = "session",
            requestId = "req",
            runId = "run",
            failure = LLMErrorMapper.fromThrowable(
                "OpenAI",
                "gpt-4o",
                java.net.UnknownHostException("offline")
            )
        )
        assertEquals(ChatErrorUiState.Phase.Final, state.phase)
    }

    private fun card(failure: com.opendroid.ai.core.llm.error.LLMException) =
        ChatErrorUiState.fromException(sessionId = "session", requestId = "req", runId = "run", failure = failure)

    @Test
    fun `plain http refused on the phone is reported as not sent, with the address as the remedy`() {
        val failure = LLMErrorMapper.plainHttpRefused("Ollama", "llama3")
        val state = card(failure)

        assertEquals(LLMError.PlainHttpRefused, state.category)
        assertEquals("Not sent: the address for Ollama is plain http", state.title())
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
        assertTrue(state.guidance(), state.guidance().contains("Nothing left the phone"))
        assertTrue(state.guidance(), state.guidance().contains("https://"))
        assertTrue(state.guidance(), state.guidance().contains("your own network"))
        assertSaysNothingOfARejection(state)
        assertFalse(failure.retryable)
    }

    @Test
    fun `an e2ee model id on a provider that does not encrypt is reported as not sent, with the provider as the remedy`() {
        val failure = LLMErrorMapper.encryptedModelOnPlainProvider("OpenRouter", "e2ee-gemma-4-26b-a4b-uncensored-p")
        val state = card(failure)

        assertEquals(LLMError.EncryptedModelOnPlainProvider, state.category)
        assertEquals("Not sent: OpenRouter would send it in plain text", state.title())
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
        assertTrue(state.guidance(), state.guidance().contains("Nothing left the phone"))
        assertTrue(state.guidance(), state.guidance().contains("e2ee-"))
        assertTrue(state.guidance(), state.guidance().contains("Custom OpenAI Compatible"))
        assertSaysNothingOfARejection(state)
        assertFalse(failure.retryable)
    }

    @Test
    fun `an e2ee model id at another address is reported as not sent, with the address and the id as the remedy`() {
        val failure = LLMErrorMapper.encryptedModelAtOtherAddress("Custom OpenAI Compatible", "e2ee-gemma-4-26b-a4b-uncensored-p")
        val state = card(failure)

        assertEquals(LLMError.EncryptedModelAtOtherAddress, state.category)
        assertTrue(state.title(), state.title().startsWith("Not sent"))
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
        assertTrue(state.guidance(), state.guidance().startsWith("Nothing left the phone."))
        assertTrue(state.guidance(), state.guidance().contains("https://api.venice.ai/api/v1"))
        assertTrue(state.guidance(), state.guidance().contains("plain model id"))
        // The policy is not what stopped it, so changing the policy is not suggested.
        assertFalse(state.guidance(), state.guidance().contains("Where a model may run"))
        assertSaysNothingOfARejection(state)
        assertFalse(failure.retryable)
    }

    @Test
    fun `a provider without an address is reported as not sent, with the address as the remedy`() {
        val failure = LLMErrorMapper.addressMissing("Ollama", "llama3")
        val state = card(failure)

        assertEquals(LLMError.AddressMissing, state.category)
        assertEquals("Not sent: Ollama has no address yet", state.title())
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
        assertTrue(state.guidance(), state.guidance().startsWith("Nothing left the phone."))
        assertTrue(state.guidance(), state.guidance().contains("enter the address for Ollama"))
        assertSaysNothingOfARejection(state)
        assertFalse(failure.retryable)
    }

    @Test
    fun `an address that led away from his own machine is reported as not sent, and not as a lost connection`() {
        val failure = LLMErrorMapper.fromThrowable("Ollama", "llama3", com.opendroid.ai.core.util.AddressLedElsewhereException())
        val state = card(failure)

        assertEquals(LLMError.AddressLedElsewhere, state.category)
        assertEquals("Not sent: the address for Ollama did not lead to your own machine", state.title())
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
        assertTrue(state.guidance(), state.guidance().contains("your message and the key were not sent to it"))
        assertTrue(state.guidance(), state.guidance().contains("in numbers"))
        // A connection was opened to find this out, so it is not said that nothing left the phone.
        assertFalse(state.guidance(), state.guidance().contains("Nothing left the phone"))
        assertFalse(state.title(), state.title().contains("reach"))
        assertFalse(state.guidance(), state.guidance().contains("Check your connection"))
        assertSaysNothingOfARejection(state)
        assertFalse(failure.retryable)
    }

    @Test
    fun `a key that belongs to another address is reported as not sent, and says which key is asked for`() {
        val failure = LLMErrorMapper.keyForOtherAddress("Custom OpenAI Compatible", "some-model")
        val state = card(failure)

        assertEquals(LLMError.KeyForOtherAddress, state.category)
        assertEquals("Not sent: the key for Custom OpenAI Compatible belongs to another address", state.title())
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
        assertTrue(state.guidance(), state.guidance().startsWith("Nothing left the phone."))
        assertTrue(state.guidance(), state.guidance().contains("enter the key for the address"))
        assertSaysNothingOfARejection(state)
        assertFalse(failure.retryable)
    }

    /** The provider never saw the request, and editing the message would change nothing. */
    private fun assertSaysNothingOfARejection(state: ChatErrorUiState) {
        assertFalse(state.title(), state.title().contains("rejected", ignoreCase = true))
        assertFalse(state.guidance(), state.guidance().contains("Edit the message"))
        assertTrue(state.guidance(), state.guidance().contains("Settings"))
    }

    @Test
    fun `a request the provider did reject still says so and offers to edit the message`() {
        val state = card(LLMErrorMapper.requestInvalid("OpenAI", "gpt-4o"))

        assertEquals("Request rejected by OpenAI", state.title())
        assertEquals(ChatErrorPrimaryAction.EDIT_MESSAGE, state.primaryAction())
    }
    private fun state(failure: com.opendroid.ai.core.llm.error.LLMException) =
        ChatErrorUiState.fromException(sessionId = "session", requestId = "req", runId = "run", failure = failure)

    @Test
    fun `a refusal by the model's host says whose it was and leaves the retry to him`() {
        val state = state(LLMErrorMapper.providerRefused("Custom OpenAI Compatible", "some-model"))
        assertEquals(LLMError.ProviderRefused, state.category)
        assertEquals("The model's host refused this", state.title())
        assertEquals(
            "This came from the model or its host, not from her. Try again, or use another model for her replies.",
            state.guidance()
        )
        assertFalse("never retried by itself", state.retryable)
        assertEquals(ChatErrorPrimaryAction.RETRY, state.primaryAction())
    }

    @Test
    fun `a prompt of hers that does not fit says so and points at the model and the card`() {
        val state = state(LLMErrorMapper.promptTooLarge("On-Device AI", "qwen-small"))
        assertEquals(LLMError.PromptTooLarge, state.category)
        assertEquals(
            "Her card and notes do not fit this model's context. Use a model with a larger context, or a shorter card.",
            state.guidance()
        )
        assertTrue(state.title(), state.title().startsWith("Not sent"))
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
    }

    @Test
    fun `a reply that ran out of length before any answer names the limit and where it is raised`() {
        val state = state(LLMErrorMapper.replyLimitReached("Custom OpenAI Compatible", "some-reasoning-model"))
        assertEquals(LLMError.ReplyLimitReached, state.category)
        assertEquals("The model ran out of reply length before it answered", state.title())
        assertFalse(state.title(), state.title().contains("unreadable"))
        assertTrue(state.guidance(), state.guidance().contains("length limit"))
        assertTrue(state.guidance(), state.guidance().contains("max_tokens"))
        // The field is named as the screen names it.
        assertTrue(state.guidance(), state.guidance().contains("\"Extra request options for her replies\""))
        assertFalse("never retried by itself", state.retryable)
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
    }

    @Test
    fun `a model on the phone that fails is not said to be out of reach`() {
        val failure = LLMErrorMapper.fromThrowable(
            "On-Device AI", "gemma-4-on-device", java.io.IOException("Not enough memory to run the model.")
        )
        val state = state(failure)
        assertEquals(LLMError.OnDeviceModelFailed, state.category)
        assertEquals("The model on this phone could not answer", state.title())
        assertFalse(state.title(), state.title().contains("reach"))
        assertFalse(state.guidance(), state.guidance().contains("Check your connection"))
        assertTrue(state.guidance(), state.guidance().contains("no connection is involved"))
        assertTrue(state.guidance(), state.guidance().contains("nothing was sent anywhere"))
        assertTrue(state.guidance(), state.guidance().contains("Settings"))
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
    }

    @Test
    fun `a failed encryption check is never shown as a lost connection, and says which side failed`() {
        val notSent = state(LLMErrorMapper.encryptionCheckFailed("Custom OpenAI Compatible", "e2ee-test-model"))
        assertEquals(LLMError.EncryptionCheckFailed, notSent.category)
        assertEquals("The encrypted model could not be verified. Nothing was sent.", notSent.title())
        assertFalse(notSent.replyDiscarded)

        val discarded = state(
            LLMErrorMapper.encryptionCheckFailed("Custom OpenAI Compatible", "e2ee-test-model", replyDiscarded = true)
        )
        assertEquals("The reply did not arrive encrypted and was thrown away.", discarded.title())
        assertTrue(discarded.replyDiscarded)

        // The enclave failed the check on a second asking, after a first attempt had gone
        // out to the key proved earlier: "nothing was sent" would not be true.
        val notSentAgain = state(
            LLMErrorMapper.encryptionCheckFailed("Custom OpenAI Compatible", "e2ee-test-model", earlierAttemptSent = true)
        )
        assertEquals("The encrypted model could not be verified again. Nothing more was sent.", notSentAgain.title())
        assertTrue(notSentAgain.earlierAttemptSent)
        assertFalse(notSentAgain.title(), notSentAgain.title().contains("Nothing was sent"))
        assertFalse(notSentAgain.guidance(), notSentAgain.guidance().contains("stayed here"))
        // How often it had gone out is not claimed: an automatic retry may have sent it twice.
        assertTrue(notSentAgain.guidance(), notSentAgain.guidance().contains("had already gone out, encrypted"))
        assertTrue(notSentAgain.guidance(), notSentAgain.guidance().contains("no reply came of it"))
        assertTrue(notSentAgain.guidance(), notSentAgain.guidance().contains("not sent again"))
        assertFalse(notSentAgain.guidance(), notSentAgain.guidance().contains("once"))

        for (failed in listOf(notSent, discarded, notSentAgain)) {
            assertFalse(failed.retryable)
            assertEquals("no blind retry of a failed check", ChatErrorPrimaryAction.NONE, failed.primaryAction())
            assertFalse(failed.title(), failed.title().contains("reach"))
            assertFalse(failed.guidance(), failed.guidance().contains("connection"))
        }
        assertEquals(3, setOf(notSent.guidance(), discarded.guidance(), notSentAgain.guidance()).size)
    }

    @Test
    fun `a reply model typed for another provider says that nothing left the phone and what to change`() {
        val state = state(LLMErrorMapper.replyModelForOtherProvider("Ollama", "venice-uncensored-1-2"))
        assertEquals(LLMError.ReplyModelForOtherProvider, state.category)
        assertTrue(state.title(), state.title().startsWith("Not sent"))
        assertTrue(state.guidance(), state.guidance().startsWith("Nothing left the phone."))
        assertTrue(state.guidance(), state.guidance().contains("Model for her replies"))
        assertEquals(ChatErrorPrimaryAction.OPEN_SETTINGS, state.primaryAction())
    }

    @Test
    fun `every error has a title and guidance of its own`() {
        val all = listOf(
            LLMErrorMapper.authMissing("OpenAI", "m"),
            LLMErrorMapper.requestInvalid("OpenAI", "m"),
            LLMErrorMapper.privateRouteRequired("OpenAI", "m"),
            LLMErrorMapper.plainHttpRefused("OpenAI", "m"),
            LLMErrorMapper.encryptedModelOnPlainProvider("OpenAI", "m"),
            LLMErrorMapper.encryptedModelAtOtherAddress("OpenAI", "m"),
            LLMErrorMapper.addressMissing("OpenAI", "m"),
            LLMErrorMapper.providerRefused("OpenAI", "m"),
            LLMErrorMapper.promptTooLarge("OpenAI", "m"),
            LLMErrorMapper.encryptionCheckFailed("OpenAI", "m"),
            LLMErrorMapper.replyModelForOtherProvider("OpenAI", "m"),
            LLMErrorMapper.replyLimitReached("OpenAI", "m"),
            LLMErrorMapper.keyForOtherAddress("OpenAI", "m"),
            LLMErrorMapper.fromThrowable("OpenAI", "m", com.opendroid.ai.core.util.AddressLedElsewhereException()),
            LLMErrorMapper.fromThrowable("On-Device AI", "m", java.io.IOException("out of memory")),
            LLMErrorMapper.malformed("OpenAI", "m")
        ).map(::state)
        assertEquals(all.size, all.map { it.title() }.toSet().size)
        assertEquals(all.size, all.map { it.guidance() }.toSet().size)
        // What was refused on the phone never reads as the provider having rejected it.
        val refusedOnPhone = setOf(
            LLMError.PlainHttpRefused, LLMError.EncryptedModelOnPlainProvider, LLMError.EncryptedModelAtOtherAddress,
            LLMError.AddressMissing, LLMError.ReplyModelForOtherProvider, LLMError.KeyForOtherAddress
        )
        for (onPhone in all.filter { it.category in refusedOnPhone }) {
            assertTrue(onPhone.title(), onPhone.title().startsWith("Not sent"))
            assertTrue(onPhone.guidance(), onPhone.guidance().startsWith("Nothing left the phone."))
            assertFalse(onPhone.guidance(), onPhone.guidance().contains("Edit the message"))
        }
    }
}
