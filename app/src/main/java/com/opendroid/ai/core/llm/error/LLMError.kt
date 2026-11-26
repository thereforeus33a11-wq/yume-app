package com.opendroid.ai.core.llm.error

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.ProviderCatalog
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

sealed class LLMError(val code: String) {
    data object AuthMissing : LLMError("AUTH_MISSING")
    data object AuthInvalid : LLMError("AUTH_INVALID")
    data object QuotaExhausted : LLMError("QUOTA_EXHAUSTED")
    data object RateLimited : LLMError("RATE_LIMITED")
    data object ModelUnavailable : LLMError("MODEL_UNAVAILABLE")
    data object RequestInvalid : LLMError("REQUEST_INVALID")
    data object Network : LLMError("NETWORK")
    data object ServerError : LLMError("SERVER_ERROR")
    data object MalformedResponse : LLMError("MALFORMED_RESPONSE")
    data object SafeFallbackUnavailable : LLMError("SAFE_FALLBACK_UNAVAILABLE")
    data object ProviderUnrecognized : LLMError("PROVIDER_UNRECOGNIZED")
    /** Refused on the phone, before any network access: the route is readable by the provider. */
    data object PrivateRouteRequired : LLMError("PRIVATE_ROUTE_REQUIRED")
    /** Refused on the phone, before any network access: plain http to a host that is not the owner's own. */
    data object PlainHttpRefused : LLMError("PLAIN_HTTP_REFUSED")
    /** Refused on the phone, before any network access: an e2ee- model id on a provider that does not encrypt. */
    data object EncryptedModelOnPlainProvider : LLMError("E2EE_MODEL_ON_PLAIN_PROVIDER")
    /**
     * Refused on the phone, before any network access: an e2ee- model id on the provider
     * that does encrypt, but at an address other than the one that speaks the protocol, or
     * with options written after the id.
     */
    data object EncryptedModelAtOtherAddress : LLMError("E2EE_MODEL_AT_OTHER_ADDRESS")
    /** Refused on the phone, before any network access: the provider is reached at an address the owner types, and none is set. */
    data object AddressMissing : LLMError("ADDRESS_MISSING")
    /**
     * Refused on the phone, once the connection was open and before the request was
     * written: the address reads as the owner's own machine, and what answered is not on
     * this phone or at a private address.
     */
    data object AddressLedElsewhere : LLMError("ADDRESS_LED_ELSEWHERE")
    /**
     * The model or its host declined to answer: a refusal field, a content filter, or a
     * stock refusal sentence where a line of the persona's was asked for. Never her reply.
     */
    data object ProviderRefused : LLMError("PROVIDER_REFUSED")
    /** Refused on the phone: her card and notes do not fit the model's context, and they are never cut to fit. */
    data object PromptTooLarge : LLMError("PROMPT_TOO_LARGE")
    /**
     * The encrypted exchange could not be trusted. Either the enclave did not check out and
     * nothing was sent, or the reply was not private and was thrown away
     * ([LLMException.replyDiscarded]), or the enclave did not check out when it was asked
     * again after a first attempt had gone out ([LLMException.earlierAttemptSent]).
     */
    data object EncryptionCheckFailed : LLMError("ENCRYPTION_CHECK_FAILED")
    /** Refused on the phone: the model named for her replies was typed for another provider than the one now in use. */
    data object ReplyModelForOtherProvider : LLMError("REPLY_MODEL_FOR_OTHER_PROVIDER")
    /**
     * Refused on the phone, before any network access: a key is stored for the provider,
     * but it was typed while the provider pointed at another host, and this address
     * needs one. The stored key is not sent to a machine it was not typed for.
     */
    data object KeyForOtherAddress : LLMError("KEY_FOR_OTHER_ADDRESS")
    /**
     * A model that runs on this phone failed: it is missing or still downloading, the
     * phone is short of memory for it, the engine would not start. No connection is
     * involved, so it is never told as one that was lost.
     */
    data object OnDeviceModelFailed : LLMError("ON_DEVICE_MODEL_FAILED")
    /**
     * The model stopped at its length limit before it had written any answer: what it
     * wrote up to there was reasoning, or nothing. Not an unreadable reply, and asking
     * again with the same limit ends the same way.
     */
    data object ReplyLimitReached : LLMError("REPLY_LIMIT_REACHED")
    data object Unknown : LLMError("UNKNOWN")
}

/**
 * Allowlisted diagnostic detail. No raw body, endpoint, prompt, key, or cause is
 * representable by this type.
 */
class RedactedDetail private constructor(
    val vendorType: String?,
    val vendorCode: String?
) {
    override fun toString(): String = buildList {
        vendorType?.let { add("type=$it") }
        vendorCode?.let { add("code=$it") }
    }.joinToString()

    companion object {
        internal fun fromProviderDetail(detail: ProviderErrorDetail): RedactedDetail =
            RedactedDetail(
                vendorType = detail.vendorType,
                vendorCode = detail.vendorCode
            )
    }
}

class LLMException internal constructor(
    val error: LLMError,
    provider: String,
    model: String,
    val status: Int? = null,
    val retryable: Boolean = false,
    val retryAfterMillis: Long? = null,
    val detail: RedactedDetail? = null,
    internal val transientMalformedResponse: Boolean = false,
    /** With [LLMError.EncryptionCheckFailed]: the request went out and it was the reply that failed the check. */
    val replyDiscarded: Boolean = false,
    /**
     * With [LLMError.EncryptionCheckFailed]: the request had already gone out, encrypted to
     * a key that was proved earlier, and no reply came of it; the enclave then failed the
     * check when it was asked to prove itself again, so the request was not sent again.
     */
    val earlierAttemptSent: Boolean = false,
    /**
     * True when the request had left the phone before this failure: the server answered it
     * with an error. Set where a later attempt has to know it, so that a failure of that
     * attempt before anything is sent does not read as "nothing was sent" (see
     * [LLMErrorMapper.afterEarlierAttempt]).
     */
    val requestSent: Boolean = false
) : IOException(safeMessage(error, provider, status)) {
    val provider: String = provider
        .takeIf(ProviderCatalog::isKnown)
        ?.let(ProviderCatalog::canonicalName)
        ?: "Unknown provider"
    val model: String = model
        .trim()
        .filter { character -> character.code in 0x20..0x7e }
        .take(128)

    companion object {
        private fun safeMessage(error: LLMError, provider: String, status: Int?): String =
            buildString {
                append(error.code)
                append(" from ")
                append(
                    provider
                        .takeIf(ProviderCatalog::isKnown)
                        ?.let(ProviderCatalog::canonicalName)
                        ?: "Unknown provider"
                )
                status?.let {
                    append(" (HTTP ")
                    append(it)
                    append(')')
                }
            }
    }
}

/**
 * Process-local scrub scope for credentials that are not yet persisted, such
 * as a candidate key being tested from Settings.
 */
object SecretRegistry {
    private val registrations = mutableMapOf<String, Int>()

    fun register(secret: String): AutoCloseable {
        val normalized = secret.trim()
        if (normalized.length < 4) return AutoCloseable {}
        synchronized(registrations) {
            registrations[normalized] = (registrations[normalized] ?: 0) + 1
        }
        return AutoCloseable {
            synchronized(registrations) {
                val remaining = (registrations[normalized] ?: 1) - 1
                if (remaining <= 0) registrations.remove(normalized)
                else registrations[normalized] = remaining
            }
        }
    }

    fun snapshot(): Set<String> = synchronized(registrations) { registrations.keys.toSet() }
}

object LLMErrorMapper {
    private const val MAX_ERROR_BODY_CHARS = 32_768
    private val GO_DURATION_PART = Regex("""(\d+(?:\.\d+)?)(ms|h|m|s)""")

    fun fromHttpFailure(
        provider: ProviderErrorDetail.Provider,
        model: String,
        httpStatus: Int,
        headers: Map<String, String> = emptyMap(),
        rawBody: String?,
        knownSecrets: Iterable<String> = emptyList(),
        forbiddenText: Iterable<String> = emptyList()
    ): LLMException {
        val registeredSecrets = SecretRegistry.snapshot()
        val allSecrets = knownSecrets + registeredSecrets
        val boundedBody = rawBody?.takeIf { it.length <= MAX_ERROR_BODY_CHARS }
        val root = parseObject(boundedBody)
        val errorElement = root?.get("error")
        val errorObject = errorElement?.takeIf(JsonElement::isJsonObject)?.asJsonObject
        val evidence = buildList {
            addJsonEvidence(errorElement)
            addJsonEvidence(errorObject?.get("type"))
            addJsonEvidence(errorObject?.get("code"))
            addJsonEvidence(errorObject?.get("status"))
            addJsonEvidence(errorObject?.get("message"))
            addJsonEvidence(root?.get("type"))
            addJsonEvidence(root?.get("code"))
            addJsonEvidence(root?.get("status"))
            addJsonEvidence(root?.get("message"))
        }.joinToString(" ").lowercase(Locale.ROOT)

        val category = classify(provider, httpStatus, evidence)
        val providerDetail = ProviderErrorDetail.fromHttpFailure(
            provider = provider,
            httpStatus = httpStatus,
            rawBody = boundedBody,
            knownSecrets = allSecrets,
            forbiddenText = forbiddenText
        )
        return LLMException(
            error = category,
            provider = provider.displayName,
            model = model,
            status = httpStatus,
            retryable = category == LLMError.RateLimited ||
                category == LLMError.ServerError ||
                httpStatus == 408,
            retryAfterMillis = parseRetryAfter(
                headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value
            ),
            detail = RedactedDetail.fromProviderDetail(providerDetail)
        )
    }

    fun fromThrowable(provider: String, model: String, throwable: Throwable): LLMException {
        if (throwable is CancellationException) throw throwable
        if (throwable is LLMException) return throwable

        val safeMessage = throwable.message.orEmpty()
        val isMalformed = safeMessage.startsWith("Empty response body") ||
            throwable is com.google.gson.JsonParseException ||
            throwable is IndexOutOfBoundsException ||
            throwable is NoSuchElementException
        val isAuthMissing = throwable is IllegalStateException &&
            safeMessage.contains("API Key", ignoreCase = true) &&
            (safeMessage.contains("not set", ignoreCase = true) ||
                safeMessage.contains("not configured", ignoreCase = true))
        // Refused by the app's own guard on the connection: not a fault of the network.
        val ledElsewhere = throwable is com.opendroid.ai.core.util.AddressLedElsewhereException
        val isNetwork = throwable is SocketTimeoutException ||
            throwable is ConnectException ||
            throwable is UnknownHostException ||
            throwable is IOException
        // Only connect-phase failures are safe to retry: once the request may
        // have reached the server, re-POSTing risks duplicate processing.
        val isConnectFailure = throwable is ConnectException ||
            throwable is UnknownHostException

        val error = when {
            ledElsewhere -> LLMError.AddressLedElsewhere
            isMalformed -> LLMError.MalformedResponse
            isAuthMissing -> LLMError.AuthMissing
            // A model on this phone uses no connection, whatever kind of exception its
            // engine raises: "can't reach it, check your connection" would be untrue.
            ProviderCatalog.isOnDevice(provider) -> LLMError.OnDeviceModelFailed
            isNetwork -> LLMError.Network
            else -> LLMError.Unknown
        }
        return LLMException(
            error = error,
            provider = provider,
            model = model,
            retryable = (error == LLMError.Network || error == LLMError.OnDeviceModelFailed) && isConnectFailure
        )
    }

    fun malformed(
        provider: String,
        model: String,
        transient: Boolean = false
    ): LLMException = LLMException(
        error = LLMError.MalformedResponse,
        provider = provider,
        model = model,
        retryable = transient,
        transientMalformedResponse = transient
    )

    fun authMissing(provider: String, model: String): LLMException = LLMException(
        error = LLMError.AuthMissing,
        provider = provider,
        model = model
    )

    /** The provider has no such model. Raised on the phone where that is known without asking. */
    fun modelUnavailable(provider: String, model: String): LLMException = LLMException(
        error = LLMError.ModelUnavailable,
        provider = provider,
        model = model
    )

    fun keyForOtherAddress(provider: String, model: String): LLMException = LLMException(
        error = LLMError.KeyForOtherAddress,
        provider = provider,
        model = model
    )

    fun requestInvalid(provider: String, model: String): LLMException = LLMException(
        error = LLMError.RequestInvalid,
        provider = provider,
        model = model
    )

    fun safeFallbackUnavailable(provider: String, model: String): LLMException = LLMException(
        error = LLMError.SafeFallbackUnavailable,
        provider = provider,
        model = model
    )

    fun providerUnrecognized(provider: String, model: String): LLMException = LLMException(
        error = LLMError.ProviderUnrecognized,
        provider = provider,
        model = model
    )

    fun privateRouteRequired(provider: String, model: String): LLMException = LLMException(
        error = LLMError.PrivateRouteRequired,
        provider = provider,
        model = model
    )

    fun plainHttpRefused(provider: String, model: String): LLMException = LLMException(
        error = LLMError.PlainHttpRefused,
        provider = provider,
        model = model
    )

    fun encryptedModelOnPlainProvider(provider: String, model: String): LLMException = LLMException(
        error = LLMError.EncryptedModelOnPlainProvider,
        provider = provider,
        model = model
    )

    fun encryptedModelAtOtherAddress(provider: String, model: String): LLMException = LLMException(
        error = LLMError.EncryptedModelAtOtherAddress,
        provider = provider,
        model = model
    )

    fun addressMissing(provider: String, model: String): LLMException = LLMException(
        error = LLMError.AddressMissing,
        provider = provider,
        model = model
    )

    /** The model or its host declined; see [LLMError.ProviderRefused]. Asking again may well succeed, but that is the owner's call. */
    fun providerRefused(provider: String, model: String): LLMException = LLMException(
        error = LLMError.ProviderRefused,
        provider = provider,
        model = model
    )

    fun promptTooLarge(provider: String, model: String): LLMException = LLMException(
        error = LLMError.PromptTooLarge,
        provider = provider,
        model = model
    )

    /**
     * The request went out and the reply broke off on the way: the server ended it with an
     * error, or the stream stopped before the reply was finished. Told as the server's
     * failure it is, and tried again like one. What had arrived is not kept.
     */
    fun replyBrokeOff(provider: String, model: String): LLMException = LLMException(
        error = LLMError.ServerError,
        provider = provider,
        model = model,
        retryable = true,
        requestSent = true
    )

    /** See [LLMError.ReplyLimitReached]. Not retried by itself: the same limit would be spent the same way. */
    fun replyLimitReached(provider: String, model: String): LLMException = LLMException(
        error = LLMError.ReplyLimitReached,
        provider = provider,
        model = model
    )

    /**
     * The encrypted exchange failed one of its checks. [replyDiscarded] is false when the
     * enclave could not be verified, so nothing was sent, and true when the request went
     * out and the reply came back readable or would not open. [earlierAttemptSent] is for
     * the enclave failing the check on a later asking, after the request had gone out to
     * a key proved earlier (inside one call, or in an attempt before an automatic retry):
     * then "nothing was sent" would not be true. Never
     * retried by itself: a check that failed once is a reason to look, not to try again.
     */
    fun encryptionCheckFailed(
        provider: String,
        model: String,
        replyDiscarded: Boolean = false,
        earlierAttemptSent: Boolean = false
    ): LLMException =
        LLMException(
            error = LLMError.EncryptionCheckFailed,
            provider = provider,
            model = model,
            replyDiscarded = replyDiscarded,
            earlierAttemptSent = earlierAttemptSent
        )

    /** [failure] as it is, marked as having happened after the request left the phone ([LLMException.requestSent]). */
    fun afterSending(failure: LLMException): LLMException =
        if (failure.requestSent) failure else failure.copy(requestSent = true)

    /**
     * [failure] as it has to be told when an earlier attempt at the same request had
     * already gone out. Only one failure changes: an enclave that does not pass the check
     * is reported without the flag as "nothing was sent", which is true of that attempt
     * and not of the request.
     */
    fun afterEarlierAttempt(failure: LLMException): LLMException =
        if (failure.error == LLMError.EncryptionCheckFailed && !failure.replyDiscarded && !failure.earlierAttemptSent) {
            failure.copy(earlierAttemptSent = true)
        } else {
            failure
        }

    private fun LLMException.copy(
        earlierAttemptSent: Boolean = this.earlierAttemptSent,
        requestSent: Boolean = this.requestSent
    ): LLMException = LLMException(
        error = error,
        provider = provider,
        model = model,
        status = status,
        retryable = retryable,
        retryAfterMillis = retryAfterMillis,
        detail = detail,
        transientMalformedResponse = transientMalformedResponse,
        replyDiscarded = replyDiscarded,
        earlierAttemptSent = earlierAttemptSent,
        requestSent = requestSent
    )

    fun replyModelForOtherProvider(provider: String, model: String): LLMException = LLMException(
        error = LLMError.ReplyModelForOtherProvider,
        provider = provider,
        model = model
    )

    private fun classify(
        provider: ProviderErrorDetail.Provider,
        status: Int,
        evidence: String
    ): LLMError {
        val quota = evidence.containsAny("quota", "billing", "credit", "insufficient_quota")
        val invalidKey = evidence.containsAny(
            "invalid_api_key",
            "api_key_invalid",
            "api key not valid",
            "authentication_error",
            "invalid x-api-key"
        )
        val contextTooLong = evidence.containsAny(
            "context length",
            "context_length",
            "too many tokens",
            "token limit",
            "input too long"
        )
        val modelUnavailable = evidence.containsAny(
            "model_not_found",
            "unknown_model",
            "model unavailable",
            "model_deprecated",
            "not_found_error"
        )

        return when {
            invalidKey && (status == 400 || status == 401 || status == 403) -> LLMError.AuthInvalid
            status == 401 || status == 403 -> LLMError.AuthInvalid
            // A 429 is retryable rate limiting unless the body specifically
            // reports exhausted credit; generic "quota" wording stays retryable.
            status == 429 ->
                if (evidence.containsAny("insufficient_quota", "billing")) LLMError.QuotaExhausted
                else LLMError.RateLimited
            status == 402 || quota -> LLMError.QuotaExhausted
            modelUnavailable || status == 404 -> LLMError.ModelUnavailable
            provider == ProviderErrorDetail.Provider.GEMINI &&
                status in setOf(500, 504) && contextTooLong -> LLMError.RequestInvalid
            status in setOf(400, 413, 422) -> LLMError.RequestInvalid
            status == 408 -> LLMError.Network
            status >= 500 -> LLMError.ServerError
            else -> LLMError.Unknown
        }
    }

    private fun parseObject(body: String?): JsonObject? {
        if (body.isNullOrBlank()) return null
        return try {
            JsonParser.parseString(body).takeIf(JsonElement::isJsonObject)?.asJsonObject
        } catch (_: Exception) {
            null
        }
    }

    private fun MutableList<String>.addJsonEvidence(element: JsonElement?) {
        if (element == null || !element.isJsonPrimitive) return
        runCatching { element.asString.take(512) }.getOrNull()?.let(::add)
    }

    private fun String.containsAny(vararg needles: String): Boolean =
        needles.any { contains(it) }

    private fun parseRetryAfter(value: String?): Long? {
        val text = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        text.toDoubleOrNull()?.let { return (it * 1_000.0).toRetryAfterMillisOrNull() }

        val parts = GO_DURATION_PART.findAll(text).toList()
        if (parts.isNotEmpty() && parts.joinToString("") { it.value } == text) {
            val millis = parts.sumOf { match ->
                val amount = match.groupValues[1].toDouble()
                val multiplier = when (match.groupValues[2]) {
                    "h" -> 3_600_000.0
                    "m" -> 60_000.0
                    "s" -> 1_000.0
                    else -> 1.0
                }
                amount * multiplier
            }
            return millis.toRetryAfterMillisOrNull()
        }

        return runCatching {
            val retryAt = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            (retryAt.toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0L)
        }.getOrNull()
    }

    // roundToLong saturates, so a value that does not fit a Long must be rejected up front.
    private fun Double.toRetryAfterMillisOrNull(): Long? =
        takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE.toDouble() }?.roundToLong()
}
