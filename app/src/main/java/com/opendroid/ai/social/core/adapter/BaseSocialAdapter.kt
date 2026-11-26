package com.opendroid.ai.social.core.adapter

import com.opendroid.ai.social.domain.model.ReplyCommentResult
import com.opendroid.ai.social.domain.model.SocialCredentials
import com.opendroid.ai.social.domain.model.SocialInteraction
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException

abstract class BaseSocialAdapter(
    protected val httpClient: OkHttpClient
) {
    protected val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * A sandbox account's token. Its sends only pretend to go out, so it counts as one in debug
     * builds only: in the build he installs such a token is sent to the site like any other and
     * is refused there, so nothing is ever recorded as sent that was not.
     */
    protected fun isSandboxToken(token: String): Boolean =
        com.opendroid.ai.BuildConfig.DEBUG &&
            (token.startsWith("sandbox_") || token.startsWith("mock_") || token == "test_token")

    /** Platforms with no inbox reply call yet. Sandbox accounts (debug builds) still get a simulated success. */
    open suspend fun replyToInteraction(
        credentials: SocialCredentials,
        interaction: SocialInteraction,
        text: String
    ): Result<ReplyCommentResult> {
        if (isSandboxToken(credentials.botToken ?: credentials.accessToken) || isSandboxToken(credentials.webhookUrl.orEmpty())) {
            return Result.success(ReplyCommentResult(success = true, platformReplyId = "inbox_reply_${System.currentTimeMillis()}"))
        }
        return Result.failure(UnsupportedOperationException("Replying to ${interaction.platform.displayName} inbox messages isn't supported yet"))
    }

    protected fun executeRequest(request: Request): Result<String> {
        return try {
            val response: Response = httpClient.newCall(request).execute()
            val body = response.body?.string().orEmpty()
            if (response.isSuccessful) {
                Result.success(body)
            } else {
                val errorMsg = when (response.code) {
                    401 -> "Authentication expired or invalid token (HTTP 401)"
                    403 -> "Insufficient permissions or scope denied (HTTP 403)"
                    429 -> "Rate limit exceeded (HTTP 429). Please retry later."
                    in 500..599 -> "Platform server error (HTTP ${response.code})"
                    else -> "API error HTTP ${response.code}: $body"
                }
                Result.failure(IOException(errorMsg))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    protected fun parseJsonSafe(jsonString: String): JSONObject? {
        return try {
            JSONObject(jsonString)
        } catch (e: Exception) {
            null
        }
    }
}
