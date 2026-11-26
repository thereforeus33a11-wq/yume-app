package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.eyes.EyesImage
import com.opendroid.ai.core.llm.providers.cancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Venice's three image endpoints as her pictures use them, by Venice's API reference
 * (docs.venice.ai, swagger 20261118): what each request holds, and what is read of each answer.
 *
 * - `POST /image/generate` ([generate]): model, prompt, negative prompt, size, steps and
 *   guidance where the model is sized in pixels, a seed chosen on the phone, unblurred
 *   (`safe_mode` false), without Venice's watermark (`hide_watermark` true), without the prompt
 *   written into the file (`embed_exif_metadata` false), as PNG, one picture, answered as JSON
 *   with the picture in base64. Never `enhance_prompt` (Venice would rewrite the prompt, and
 *   could drop the adult guard), never a style preset or a LoRA strength.
 * - `POST /image/edit` ([edit]): model, the one picture, prompt, unblurred, PNG, and an aspect
 *   ratio where one is wanted. It takes no negative prompt, seed, steps, guidance, watermark or
 *   strength: a request with any of those is turned down, so none is sent.
 * - `POST /image/multi-edit` ([multiEdit]): the same, with `modelId` (not `model`) and the
 *   pictures in order: the one to change first, then the ones it is matched to.
 *
 * Every answer is read for `x-venice-is-content-violation` (a picture Venice flags is never
 * kept: it can be blacked out) and `x-venice-is-blurred`. Bytes that are not a PNG, JPEG or
 * WebP by their first bytes are no picture.
 */
object VeniceImages {

    const val GENERATE_URL = "https://${PersonaSelfPictures.HOST}/api/v1/image/generate"
    const val EDIT_URL = "https://${PersonaSelfPictures.HOST}/api/v1/image/edit"
    const val MULTI_EDIT_URL = "https://${PersonaSelfPictures.HOST}/api/v1/image/multi-edit"

    /** The resolution tier asked of a model that has tiers: 1K, the price the settings show. */
    const val RESOLUTION = "1K"

    /** The largest seed Venice takes. */
    const val MAX_SEED = 999_999_999

    enum class Endpoint { GENERATE, EDIT, MULTI_EDIT }

    /** One request for a picture, as it is sent. Its body holds pictures, so it is never written out whole. */
    class Call(val endpoint: Endpoint, val url: String, val model: String, val body: String) {
        fun at(url: String): Call = Call(endpoint, url, model, body)
        override fun toString(): String = "Call($endpoint, $model, ${body.length} chars)"
    }

    /** A new picture of her drawn from words on [model]. */
    fun generate(model: PictureModels.Model, prompt: String, negative: String, shape: PicturePrompts.Shape, seed: Int): Call {
        require(model.kind == PictureModels.Kind.GENERATE) { "not a generate model" }
        val body = buildJsonObject {
            put("model", model.id)
            put("prompt", prompt.take(model.promptLimit))
            put("negative_prompt", negative.take(model.promptLimit))
            when (model.sizing) {
                PictureModels.Sizing.PIXELS -> {
                    put("width", shape.width)
                    put("height", shape.height)
                    model.steps?.let { put("steps", it) }
                    model.cfg?.let { put("cfg_scale", it) }
                }
                PictureModels.Sizing.RATIO -> {
                    put("aspect_ratio", shape.ratio)
                    if (model.resolutions) put("resolution", RESOLUTION)
                }
            }
            put("seed", seed.coerceIn(0, MAX_SEED))
            // Unblurred: pictures of her can be explicit (kisaragi-pics), and the phone is his.
            put("safe_mode", false)
            put("hide_watermark", true)
            put("embed_exif_metadata", false)
            put("format", "png")
            put("return_binary", false)
            put("variants", 1)
        }.toString()
        return Call(Endpoint.GENERATE, GENERATE_URL, model.id, body)
    }

    /** A small change to one picture of her ([imageBase64]) on the edit [model]. */
    fun edit(model: PictureModels.Model, imageBase64: String, prompt: String, aspectRatio: String? = null): Call {
        require(model.kind == PictureModels.Kind.EDIT) { "not an edit model" }
        val body = buildJsonObject {
            put("model", model.id)
            put("image", imageBase64)
            put("prompt", prompt.take(model.promptLimit))
            aspectRatio?.let { put("aspect_ratio", it) }
            put("safe_mode", false)
            put("output_format", "png")
        }.toString()
        return Call(Endpoint.EDIT, EDIT_URL, model.id, body)
    }

    /** [images] on the edit [model] at once: the first is changed, the rest are what it is matched to. */
    fun multiEdit(model: PictureModels.Model, images: List<String>, prompt: String, aspectRatio: String? = null): Call {
        require(model.kind == PictureModels.Kind.EDIT) { "not an edit model" }
        require(images.isNotEmpty()) { "no picture" }
        val body = buildJsonObject {
            put("modelId", model.id)
            putJsonArray("images") { images.forEach { add(JsonPrimitive(it)) } }
            put("prompt", prompt.take(model.promptLimit))
            aspectRatio?.let { put("aspect_ratio", it) }
            put("safe_mode", false)
            put("output_format", "png")
        }.toString()
        return Call(Endpoint.MULTI_EDIT, MULTI_EDIT_URL, model.id, body)
    }

    /** What came of a request for a picture. */
    sealed class Made {
        /** The picture, as Venice sent it. The caller zeroes it once it is kept or thrown away. */
        class Picture(val bytes: ByteArray) : Made() {
            override fun toString(): String = "Picture(${bytes.size} bytes)"
        }

        /** No picture. [sent]: the request left the phone (it may have been charged); false where Venice was never reached. */
        class Failed(val why: String, val sent: Boolean = true) : Made()

        /** Venice flagged the picture as against its terms (it can come back blacked out): never shown, never kept. */
        data object Blocked : Made()
    }

    private val JSON_TYPE = "application/json".toMediaType()
    private val JSON = Json { ignoreUnknownKeys = true }

    /**
     * Sends [call] and waits for the picture. A cancel (he pressed Stop, or wrote something
     * new) cancels the request itself. Never throws for a failed request.
     */
    suspend fun send(client: OkHttpClient, key: String, call: Call): Made = withContext(Dispatchers.IO) {
        val slow = client.newBuilder()
            .readTimeout(150, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            // The picture goes to one address and nowhere else.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val request = Request.Builder()
            .url(call.url)
            .header("Authorization", "Bearer $key")
            .post(call.body.toRequestBody(JSON_TYPE))
            .build()
        try {
            slow.cancellable(request) { response ->
                val type = response.header("Content-Type").orEmpty().lowercase()
                when {
                    response.header("x-venice-is-content-violation").equals("true", ignoreCase = true) -> Made.Blocked
                    response.header("x-venice-is-blurred").equals("true", ignoreCase = true) ->
                        Made.Failed("The picture came back blurred, so it is not kept.")
                    response.isSuccessful && call.endpoint == Endpoint.GENERATE && type.startsWith("application/json") ->
                        readGenerate(response.body.string())
                    response.isSuccessful && type.startsWith("image/") ->
                        picture(response.body.bytes())
                    response.isSuccessful -> Made.Failed("The image service did not send back a picture.")
                    response.code == 401 || response.code == 403 -> Made.Failed("The image service did not take the Venice key.")
                    response.code == 402 -> Made.Failed("The Venice balance is too low to make a picture.")
                    response.code == 422 -> Made.Failed("Venice's content rules turned this picture down.")
                    response.code == 429 -> Made.Failed("The image service is busy. Try again in a minute.")
                    response.code == 400 || response.code == 415 -> Made.Failed("The image service could not take this request (${response.code}).")
                    response.code >= 500 -> Made.Failed("The image service is down or overloaded (${response.code}). Try again later.")
                    else -> Made.Failed("The image service said no (${response.code}).")
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: java.net.SocketTimeoutException) {
            Made.Failed("The image service took too long to answer. The picture may have been made and charged, but none came back.")
        } catch (e: java.io.InterruptedIOException) {
            Made.Failed("The image service took too long to answer. The picture may have been made and charged, but none came back.")
        } catch (e: java.net.UnknownHostException) {
            Made.Failed("The image service could not be reached.", sent = false)
        } catch (e: java.net.ConnectException) {
            Made.Failed("The image service could not be reached.", sent = false)
        } catch (e: Exception) {
            Made.Failed("The connection to the image service broke off. No picture came back.")
        }
    }

    /** [bytes] as a picture, when they are one by their first bytes. */
    internal fun picture(bytes: ByteArray?): Made {
        if (bytes == null || bytes.isEmpty()) return Made.Failed("The image service sent back no picture.")
        return when (EyesImage.kindOf(bytes)) {
            EyesImage.Kind.PNG, EyesImage.Kind.JPEG, EyesImage.Kind.WEBP -> Made.Picture(bytes)
            else -> {
                bytes.fill(0)
                Made.Failed("What came back is not a picture.")
            }
        }
    }

    /** The first picture of a generate answer ([json]: `{id, images: [base64], timing}`). */
    internal fun readGenerate(json: String): Made {
        val root = try {
            JSON.parseToJsonElement(json) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return Made.Failed("The image service sent back an answer that could not be read.")
        val images = (root["images"] as? JsonArray).orEmpty()
        val first = (images.firstOrNull() as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (first.isNullOrEmpty()) {
            val refused = (root["content_policy_violation_count"] as? JsonPrimitive)?.intOrNull ?: 0
            return if (refused > 0) Made.Blocked else Made.Failed("The image service sent back no picture.")
        }
        val bytes = try {
            Base64.getDecoder().decode(first.substringAfter("base64,"))
        } catch (e: IllegalArgumentException) {
            return Made.Failed("The image service sent back a picture that could not be read.")
        }
        return picture(bytes)
    }
}
