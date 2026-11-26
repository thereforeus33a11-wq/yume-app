package com.opendroid.ai.core.life.ears

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * A clip as Ogg Opus, made in memory with the phone's own Opus encoder (MediaCodec, Android
 * 10 and later) and put in its container by [OggOpus]. Nothing is written to disk (I6): the
 * encoder is fed from memory and its packets are read back into memory.
 */
object OpusClip {

    private const val TAG = "OpusClip"

    /** Enough for speech at 16 kHz to come through clean, so that the probe tests the container and not the codec. */
    const val BIT_RATE = 32_000

    private const val TIMEOUT_US = 10_000L

    /** MediaFormat.MIMETYPE_AUDIO_OPUS, which Android 10 added; spelled out, since this build runs on Android 8 too. */
    private const val OPUS_MIME = "audio/opus"

    /** Waits on the encoder with nothing coming, about two seconds, before it is given up. */
    private const val MAX_IDLE = 200

    /** What the encoder gave: its packets in order, and the pre-skip it asked for. */
    class Encoded(val packets: List<ByteArray>, val preSkip: Int)

    /** [pcm] (16-bit, mono) at [sampleRate] as an Ogg Opus file; null where the phone has no Opus encoder or it failed. */
    fun ogg(pcm: ShortArray, sampleRate: Int, serial: Int): ByteArray? {
        val encoded = packets(pcm, sampleRate) ?: return null
        return OggOpus.file(encoded.packets, encoded.preSkip, sampleRate, pcm.size.toLong(), serial)
    }

    /** [pcm] through the phone's Opus encoder; null where there is none or it failed. */
    fun packets(pcm: ShortArray, sampleRate: Int, bitRate: Int = BIT_RATE): Encoded? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val format = MediaFormat.createAudioFormat(OPUS_MIME, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
        }
        val name = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format) }.getOrNull() ?: return null
        val codec = runCatching { MediaCodec.createByCodecName(name) }.getOrNull() ?: return null
        val packets = ArrayList<ByteArray>()
        var preSkip: Int? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var fed = 0
            var inputDone = false
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index) ?: error("no input buffer")
                        buffer.clear()
                        val n = min(buffer.remaining() / 2, pcm.size - fed)
                        buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, fed, n)
                        val pts = fed * 1_000_000L / sampleRate
                        fed += n
                        inputDone = fed >= pcm.size
                        codec.queueInputBuffer(index, 0, n * 2, pts, if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val out = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    out >= 0 -> {
                        idle = 0
                        val buffer = codec.getOutputBuffer(out)
                        if (buffer != null && info.size > 0) {
                            val bytes = bytesOf(buffer, info.offset, info.size)
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                if (preSkip == null) preSkip = OggOpus.preSkipFrom(bytes)
                            } else {
                                packets += bytes
                            }
                        }
                        codec.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val changed = codec.outputFormat
                        if (preSkip == null) {
                            preSkip = changed.getByteBuffer("csd-0")?.let { OggOpus.preSkipFrom(bytesOf(it, it.position(), it.remaining())) }
                                ?: changed.getByteBuffer("csd-1")?.let { nanosToSamples(bytesOf(it, it.position(), it.remaining())) }
                        }
                    }
                    else -> if (++idle > MAX_IDLE) {
                        Log.w(TAG, "The Opus encoder stopped answering")
                        return null
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "The phone's Opus encoder failed: ${e.javaClass.simpleName}")
            return null
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        if (packets.isEmpty()) return null
        return Encoded(packets, preSkip ?: OggOpus.DEFAULT_PRE_SKIP)
    }

    private fun bytesOf(buffer: ByteBuffer, offset: Int, size: Int): ByteArray {
        val copy = buffer.duplicate()
        copy.position(offset)
        copy.limit(offset + size)
        return ByteArray(size).also { copy.get(it) }
    }

    /** A pre-skip given as eight bytes of nanoseconds (Android's `csd-1` for Opus), in 48 kHz samples. */
    internal fun nanosToSamples(bytes: ByteArray): Int? {
        if (bytes.size < 8) return null
        val nanos = OggOpus.le64(bytes, 0)
        if (nanos !in 0..1_000_000_000L) return null
        return (nanos * OggOpus.GRANULE_RATE / 1_000_000_000L).toInt()
    }
}
