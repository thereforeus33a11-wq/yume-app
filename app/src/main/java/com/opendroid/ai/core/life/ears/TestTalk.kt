package com.opendroid.ai.core.life.ears

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.nio.ByteOrder

/**
 * The recorded test talk he picks for the listening round of "Measure her brain" (ALIVE 1.8):
 * his own recording, made with his consent and chosen by him in the system's file picker. It
 * is read from where it is and decoded in memory to 16 kHz mono. It is never her ears: no
 * microphone is opened for it. Nothing of it is written anywhere (I6): the file is only read,
 * the permission to read it is not kept, and the samples live in memory for the one run.
 */
object TestTalk {

    private const val TAG = "TestTalk"

    /** The longest stretch of a recording that is read: three minutes, so a round stays a few cents. */
    const val MAX_SECONDS = 180

    /** The shortest recording a round is worth: two beats. */
    const val MIN_SECONDS = 4

    private const val TIMEOUT_US = 10_000L
    private const val MAX_IDLE = 500

    /** What came of reading his recording. */
    sealed class Read {
        /** Its sound, 16 kHz mono, and whether it was longer than [MAX_SECONDS] and cut there. */
        class Ready(val samples: FloatArray, val cut: Boolean) : Read() {
            val seconds: Double get() = samples.size / HeardClip.SAMPLE_RATE.toDouble()
        }

        class Failed(val why: String) : Read()
    }

    /** His recording at [uri], decoded in memory. */
    fun read(context: Context, uri: Uri): Read {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return Read.Failed("There is no sound in that file.")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return Read.Failed("The phone cannot tell what kind of sound that is.")
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floats = false
            val decoder = MediaCodec.createDecoderByType(mime).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            val pieces = ArrayList<FloatArray>()
            var frames = 0L
            var cut = false
            var inputDone = false
            var idle = 0
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index) ?: error("no input buffer")
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0), 0)
                            extractor.advance()
                        }
                    }
                }
                val out = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    out >= 0 -> {
                        idle = 0
                        val buffer = decoder.getOutputBuffer(out)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val ordered = buffer.slice().order(ByteOrder.nativeOrder())
                            val interleaved = if (floats) {
                                FloatArray(info.size / 4).also { ordered.asFloatBuffer().get(it) }
                            } else {
                                val shorts = ShortArray(info.size / 2).also { ordered.asShortBuffer().get(it) }
                                floatsOf(shorts).also { shorts.fill(0) }
                            }
                            val mono = downmix(interleaved, channels)
                            interleaved.fill(0f)
                            pieces += mono
                            frames += mono.size
                        }
                        decoder.releaseOutputBuffer(out, false)
                        if (frames >= MAX_SECONDS.toLong() * rate) {
                            cut = true
                            break
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val changed = decoder.outputFormat
                        rate = changed.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = changed.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floats = changed.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            changed.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    else -> if (++idle > MAX_IDLE) return Read.Failed("The phone's decoder stopped answering on that file.")
                }
            }
            val joined = join(pieces, (MAX_SECONDS.toLong() * rate).coerceAtMost(frames).toInt())
            pieces.forEach { it.fill(0f) }
            val samples = try {
                Resample.to(joined, rate, HeardClip.SAMPLE_RATE)
            } finally {
                joined.fill(0f)
            }
            if (samples.size < MIN_SECONDS * HeardClip.SAMPLE_RATE) {
                samples.fill(0f)
                return Read.Failed("That recording is shorter than $MIN_SECONDS seconds.")
            }
            return Read.Ready(samples, cut)
        } catch (e: Exception) {
            Log.w(TAG, "His recording could not be read: ${e.javaClass.simpleName}")
            return Read.Failed("The phone could not read that file as sound.")
        } finally {
            codec?.let { runCatching { it.stop() }; it.release() }
            extractor.release()
        }
    }

    /** 16-bit samples as -1..1. */
    fun floatsOf(shorts: ShortArray): FloatArray = FloatArray(shorts.size) { shorts[it] / 32768f }

    /** Interleaved samples of [channels] as one channel: their mean. */
    fun downmix(interleaved: FloatArray, channels: Int): FloatArray {
        if (channels <= 1) return interleaved.copyOf()
        val frames = interleaved.size / channels
        return FloatArray(frames) { f ->
            var sum = 0f
            for (c in 0 until channels) sum += interleaved[f * channels + c]
            sum / channels
        }
    }

    /** [pieces] one after the other, at most [limit] samples. */
    fun join(pieces: List<FloatArray>, limit: Int): FloatArray {
        val out = FloatArray(minOf(limit, pieces.sumOf { it.size }))
        var at = 0
        for (piece in pieces) {
            val n = minOf(piece.size, out.size - at)
            if (n <= 0) break
            piece.copyInto(out, at, 0, n)
            at += n
        }
        return out
    }
}
