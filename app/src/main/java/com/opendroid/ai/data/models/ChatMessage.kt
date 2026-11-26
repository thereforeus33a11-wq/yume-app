package com.opendroid.ai.data.models

import kotlinx.serialization.Serializable

@Serializable
data class ChatMessage(
    val id: String,
    val text: String,
    val sender: Sender,
    val timestamp: Long = System.currentTimeMillis(),
    val modelBadge: String? = null,
    val imageBase64: String? = null,
    val contactPickerData: String? = null,
    /**
     * More pictures that ride on this turn after [imageBase64], for a model that takes several
     * (two frames of a look around, the pictures in front of her on an outing). Request only:
     * never serialized, never stored (I6).
     */
    @kotlinx.serialization.Transient
    val moreImagesBase64: List<String> = emptyList(),
    /**
     * A short clip of his voice as a WAV file, base64, for a model that hears
     * ([com.opendroid.ai.core.life.ears.HeardClip]). Request only: never serialized, never stored (I6).
     */
    @kotlinx.serialization.Transient
    val audioBase64: String? = null,
    /**
     * Stretches of his voice as sound, each encoded once as its own format, for her stream
     * (CONTINUOUS_PLAN §2.3: one `input_audio` part each, never re-encoded, so that the host's
     * byte-exact cache holds). Request only: never serialized, never stored (I6).
     */
    @kotlinx.serialization.Transient
    val audioClips: List<AudioClip> = emptyList()
) {
    // Pictures and sound never reach a log by way of toString: only that they are there.
    override fun toString(): String =
        "ChatMessage(id=$id, sender=$sender, chars=${text.length}, badge=$modelBadge, image=${imageBase64 != null}, " +
            "more=${moreImagesBase64.size}, audio=${audioBase64 != null}, clips=${audioClips.size})"

    enum class Sender {
        USER, AGENT
    }
}

/**
 * One clip of his voice on a message of her stream: base64 of the encoded bytes, and Venice's
 * `input_audio` format word for them (`flac`, `ogg`, `wav`). Its sound never reaches a log by
 * way of toString.
 */
class AudioClip(val base64: String, val format: String) {
    override fun toString(): String = "AudioClip(format=$format, chars=${base64.length})"
}
