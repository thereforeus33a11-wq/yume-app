package com.opendroid.ai.core.agent

import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.core.llm.error.RedactedDetail
import com.opendroid.ai.core.llm.providers.OllamaProvider

/**
 * Inline recovery card state. Never a ChatMessage / conversation entity /
 * memory item / TTS or prompt input.
 *
 * [resumePlanId] is set when the model failed partway through a plan. Retry then
 * carries on with that plan's remaining steps: planning the request again would re-run
 * the steps that already happened, such as a sent SMS.
 */
data class ChatErrorUiState(
    val sessionId: String,
    val requestId: String,
    val runId: String,
    val category: LLMError,
    val provider: String,
    val model: String,
    val httpStatus: Int? = null,
    val retryable: Boolean = false,
    val retryAfterMillis: Long? = null,
    val redactedDetail: RedactedDetail? = null,
    val phase: Phase = Phase.Final,
    val partialMessageId: String? = null,
    val resumePlanId: String? = null,
    /** With [LLMError.EncryptionCheckFailed]: the request was sent and the reply was thrown away. */
    val replyDiscarded: Boolean = false,
    /** With [LLMError.EncryptionCheckFailed]: it had gone out before the check failed; see [LLMException.earlierAttemptSent]. */
    val earlierAttemptSent: Boolean = false
) {
    sealed class Phase {
        data object Final : Phase()
        data object Retrying : Phase()
        data class WaitingUntil(val epochMillis: Long) : Phase()
    }

    companion object {
        fun fromException(
            sessionId: String,
            requestId: String,
            runId: String,
            failure: LLMException,
            partialMessageId: String? = null,
            resumePlanId: String? = null,
            nowMillis: Long = System.currentTimeMillis()
        ): ChatErrorUiState {
            val waiting = failure.retryAfterMillis?.takeIf { it > 0 }?.let { nowMillis + it }
            return ChatErrorUiState(
                sessionId = sessionId,
                requestId = requestId,
                runId = runId,
                category = failure.error,
                provider = failure.provider,
                model = failure.model,
                httpStatus = failure.status,
                retryable = failure.retryable,
                retryAfterMillis = failure.retryAfterMillis,
                redactedDetail = failure.detail,
                phase = if (waiting != null) Phase.WaitingUntil(waiting) else Phase.Final,
                partialMessageId = partialMessageId,
                resumePlanId = resumePlanId,
                replyDiscarded = failure.replyDiscarded,
                earlierAttemptSent = failure.earlierAttemptSent
            )
        }
    }
}

enum class ChatErrorPrimaryAction {
    OPEN_SETTINGS,
    CHOOSE_PROVIDER,
    CHOOSE_MODEL,
    EDIT_MESSAGE,
    RETRY,
    NONE
}

fun ChatErrorUiState.primaryAction(): ChatErrorPrimaryAction = when (category) {
    LLMError.AuthMissing, LLMError.AuthInvalid, LLMError.ProviderUnrecognized,
    LLMError.KeyForOtherAddress,
    LLMError.PrivateRouteRequired,
    // Refused on the phone before anything was sent: the remedy is the address or the
    // provider in Settings, not the message.
    LLMError.PlainHttpRefused, LLMError.EncryptedModelOnPlainProvider,
    LLMError.EncryptedModelAtOtherAddress, LLMError.AddressMissing, LLMError.AddressLedElsewhere,
    LLMError.PromptTooLarge, LLMError.ReplyModelForOtherProvider,
    // The model on the phone is looked after in Settings: downloaded, removed, exchanged.
    LLMError.OnDeviceModelFailed,
    // Asking again spends the same limit the same way: the remedy is the limit or the model.
    LLMError.ReplyLimitReached ->
        ChatErrorPrimaryAction.OPEN_SETTINGS
    // Whether to ask the same model again is his call: the same words can be answered the
    // second time. A failed encryption check is not something to try again blindly.
    LLMError.ProviderRefused -> ChatErrorPrimaryAction.RETRY
    LLMError.EncryptionCheckFailed -> ChatErrorPrimaryAction.NONE
    LLMError.QuotaExhausted -> ChatErrorPrimaryAction.CHOOSE_PROVIDER
    LLMError.ModelUnavailable -> ChatErrorPrimaryAction.CHOOSE_MODEL
    LLMError.RequestInvalid -> ChatErrorPrimaryAction.EDIT_MESSAGE
    LLMError.RateLimited,
    LLMError.Network,
    LLMError.ServerError,
    LLMError.MalformedResponse,
    LLMError.SafeFallbackUnavailable,
    LLMError.Unknown ->
        if (retryable) ChatErrorPrimaryAction.RETRY else ChatErrorPrimaryAction.NONE
}

fun ChatErrorUiState.title(): String = when (category) {
    LLMError.AuthMissing -> "Set up $provider to continue"
    LLMError.AuthInvalid -> "$provider rejected the API key"
    LLMError.KeyForOtherAddress -> "Not sent: the key for $provider belongs to another address"
    LLMError.QuotaExhausted -> "$provider has no credits available"
    LLMError.RateLimited -> "$provider rate limited the request"
    LLMError.ModelUnavailable -> "Model unavailable on $provider"
    LLMError.RequestInvalid -> "Request rejected by $provider"
    LLMError.Network -> "Can't reach $provider"
    LLMError.ServerError -> "$provider had a server error"
    LLMError.MalformedResponse -> "$provider returned an unreadable response"
    LLMError.SafeFallbackUnavailable -> "No safe fallback is configured for $provider"
    LLMError.ProviderUnrecognized -> "Your saved AI provider isn't available"
    LLMError.PrivateRouteRequired -> "Not sent: $provider could read it"
    LLMError.PlainHttpRefused -> "Not sent: the address for $provider is plain http"
    LLMError.EncryptedModelOnPlainProvider -> "Not sent: $provider would send it in plain text"
    LLMError.EncryptedModelAtOtherAddress -> "Not sent: an e2ee- model is only spoken to at api.venice.ai"
    LLMError.AddressMissing -> "Not sent: $provider has no address yet"
    LLMError.AddressLedElsewhere -> "Not sent: the address for $provider did not lead to your own machine"
    LLMError.ProviderRefused -> "The model's host refused this"
    LLMError.PromptTooLarge -> "Not sent: her card and notes do not fit this model"
    LLMError.EncryptionCheckFailed -> when {
        replyDiscarded -> "The reply did not arrive encrypted and was thrown away."
        earlierAttemptSent -> "The encrypted model could not be verified again. Nothing more was sent."
        else -> "The encrypted model could not be verified. Nothing was sent."
    }
    LLMError.ReplyModelForOtherProvider -> "Not sent: the model for her replies was set for another provider"
    LLMError.ReplyLimitReached -> "The model ran out of reply length before it answered"
    LLMError.OnDeviceModelFailed -> "The model on this phone could not answer"
    LLMError.Unknown -> "$provider request failed"
}

fun ChatErrorUiState.guidance(): String = when (category) {
    LLMError.AuthMissing -> "Add an API key in Settings."
    LLMError.AuthInvalid -> "Check or replace the key in Settings."
    LLMError.KeyForOtherAddress -> "Nothing left the phone. The key stored for $provider belongs to another host: the one its address pointed at when the key was entered, or the first one that answered a request made with it. A key is only sent to the host it belongs to. In Settings, enter the key for the address $provider has now, or set the address back."
    LLMError.QuotaExhausted -> "Add credits with $provider, or choose another provider."
    LLMError.RateLimited -> "Wait a moment, then retry."
    LLMError.ModelUnavailable -> "Choose an available model, then retry."
    LLMError.RequestInvalid -> "Edit the message and try again."
    LLMError.Network -> "Check your connection and try again."
    LLMError.ServerError -> "Try again in a moment."
    LLMError.MalformedResponse -> "Try again, or check technical details."
    LLMError.SafeFallbackUnavailable -> "Choose and configure an explicit fallback provider, then retry."
    LLMError.ProviderUnrecognized -> "This version of the app doesn't recognize it. Choose a provider in Settings."
    // A model that runs inside the app is named last and with its limit: it is a way out
    // for commands, and a dead end for a reply that carries a long card.
    LLMError.PrivateRouteRequired -> "Your privacy setting does not allow this model's route. To use the model you chose anyway, open Settings and accept the notice that says this model is not on this phone (it tells you who would read what is said, and it is asked once). Or, in Settings, pick a model on your own network, or one whose id starts with e2ee- (end to end encrypted), or a model that runs on this phone (those are small: they can plan commands, but a long character card does not fit them), or change \"Where a model may run\" under Privacy."
    LLMError.PlainHttpRefused -> "Nothing left the phone. Plain http is only for a model on this phone or on your own network; to any other address the message and the key would be readable on the way. In Settings, give $provider an address that starts with https://, or the address of your own machine."
    LLMError.EncryptedModelOnPlainProvider -> "Nothing left the phone. A model id that starts with e2ee- is encrypted only by the \"Custom OpenAI Compatible\" provider; $provider would send the same message readable. In Settings, choose Custom OpenAI Compatible for that model, or another model for $provider."
    LLMError.EncryptedModelAtOtherAddress -> "Nothing left the phone. A model id that starts with e2ee- is sent end to end encrypted, and that is done only at https://api.venice.ai/api/v1 and only for the plain id, with no colon and options after it. This is about the address or the id, not about your privacy setting. In Settings, give $provider that address and the plain model id, or choose a model whose id does not start with e2ee- for the address you have."
    LLMError.AddressMissing -> "Nothing left the phone. $provider is reached at an address you type in yourself, and none is set. In Settings, enter the address for $provider, or choose another provider."
    LLMError.AddressLedElsewhere -> "The address for $provider reads as this phone or your own network, but just now it led to a machine that is on neither, so your message and the key were not sent to it. A name is looked up by whichever network the phone is on, and a proxy set on the phone answers in its place. Connect to your own network or tunnel and try again, or enter the machine's address in numbers in Settings."
    LLMError.ProviderRefused -> "This came from the model or its host, not from her. Try again, or use another model for her replies."
    // On Ollama the limit is the context that is asked for, which is his to set: the
    // model and the card are not what has to change.
    LLMError.PromptTooLarge -> if (provider == "Ollama") {
        "Nothing left the phone. This reply's prompt (her card, her notes, the pages of her files and the chat) needs more context than the model would be given. On Ollama that is the num_ctx in her extra request options if you set one there, else what the app asks for by itself, ${OllamaProvider.MAX_CONTEXT} at most. Raise that num_ctx, lower \"How much of her files goes into a reply\" in Settings, or use a model with a larger context. Her card and notes are never cut to fit."
    } else {
        "Her card and notes do not fit this model's context. Use a model with a larger context, or a shorter card."
    }
    LLMError.EncryptionCheckFailed -> when {
        replyDiscarded ->
            "Your message went out encrypted. What came back was readable on the way or could not be opened, so it is not shown as a reply. If this keeps happening, the service is not doing what it promises for this model."
        earlierAttemptSent ->
            "Your message had already gone out, encrypted to a key this model had proved, and no reply came of it. Asked to prove itself again, the enclave did not pass the checks this phone makes, so the message was not sent again. Try again later. Do not switch to a model without e2ee- to get around this unless you mean to send it readable."
        else ->
            "The enclave that runs this model did not pass the checks this phone makes, so your message stayed here. Try again later. Do not switch to a model without e2ee- to get around this unless you mean to send it readable."
    }
    LLMError.ReplyModelForOtherProvider -> "Nothing left the phone. \"Model for her replies\" was typed while her replies went to another provider, and $provider may not have that model or may answer with a different one. In Settings, type the model again, or clear the field to use the model selected for $provider."
    LLMError.ReplyLimitReached -> "It reached its length limit before it wrote any answer. A model that reasons first spends the limit on its reasoning. In Settings, turn its reasoning down in the provider's extra request options, or for her replies raise max_tokens under \"Extra request options for her replies\". Or use another model."
    LLMError.OnDeviceModelFailed -> "It runs on this phone, so no connection is involved and nothing was sent anywhere. The model may still be downloading, be missing or damaged, not run on this phone, or need more memory than is free; a very long conversation can also be too much for it. Look at the model in Settings, or choose a smaller one."
    LLMError.Unknown -> "Try again, or check technical details."
}
