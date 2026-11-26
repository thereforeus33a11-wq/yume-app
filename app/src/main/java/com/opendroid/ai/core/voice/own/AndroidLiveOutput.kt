package com.opendroid.ai.core.voice.own

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.util.Log

/**
 * The phone's output for her live voice: one [AudioTrack] at the output's own rate (usually
 * 48 kHz), on the platform's low-latency path, with a buffer of about 60 ms
 * ([TrackSizing]). The log holds numbers only (I8).
 */
class AndroidLiveOutput(private val context: Context) : LiveOutput {

    override val sizes: TrackSizing.Sizes by lazy { deviceSizes() }

    override fun open(): LiveTrack {
        val s = sizes
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(s.rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .build())
            .setBufferSizeInBytes(s.capacityFrames * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        runCatching { t.setBufferSizeInFrames(s.bufferFrames) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { t.setStartThresholdInFrames(2 * s.blockFrames) }
        // D42: numbers only (I8).
        val fast = t.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
        Log.i(TAG, "Her voice track: ${s.rate} Hz, buffer ${t.bufferSizeInFrames} of ${s.capacityFrames} frames, block ${s.blockFrames}, low latency ${if (fast) "granted" else "not granted"}")
        return Track(t)
    }

    private fun deviceSizes(): TrackSizing.Sizes {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val rate = am?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        val burst = am?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()
        val r = rate?.takeIf { it > 0 } ?: TrackSizing.DEFAULT_RATE
        val min = runCatching { AudioTrack.getMinBufferSize(r, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) }.getOrDefault(0)
        return TrackSizing.of(rate, burst, if (min > 0) min / 4 else 0)
    }

    private class Track(private val t: AudioTrack) : LiveTrack {
        // Read only under her voice's lock, so one is enough.
        private val ts = AudioTimestamp()

        override fun play() = t.play()
        override fun write(frames: FloatArray, offset: Int, count: Int): Int = t.write(frames, offset, count, AudioTrack.WRITE_BLOCKING)
        override fun pause() = t.pause()
        override fun flush() = t.flush()
        override fun release() = t.release()
        override fun timestamp(): PlaybackTruth.Stamp? = if (t.getTimestamp(ts)) PlaybackTruth.Stamp(ts.framePosition, ts.nanoTime) else null
        override fun head(): Long = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
    }

    private companion object {
        const val TAG = "HerVoiceOut"
    }
}
