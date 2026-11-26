package com.opendroid.ai.core.life.ears

import java.io.ByteArrayOutputStream

/**
 * Opus packets in an Ogg file, made in memory for the ears probe (Venice's `input_audio`
 * part, Ogg Opus): the packets come from the phone's own Opus encoder ([OpusClip]), and this
 * puts them in the container of RFC 7845. Page 0 holds the identification header (OpusHead)
 * alone and opens the stream, page 1 the comment header (OpusTags), and the audio follows in
 * pages of up to a second each, whole packets only. Every page carries its Ogg CRC and the
 * granule position of the last packet it ends: the 48 kHz samples decoded up to there, the
 * pre-skip among them. The last page closes the stream and its granule position trims the encoder's
 * padding off the end, so a decoder gives back exactly the clip's length. Nothing is written
 * to disk (I6).
 *
 * Formats: https://www.rfc-editor.org/rfc/rfc7845 (Ogg Opus), https://www.rfc-editor.org/rfc/rfc3533
 * (Ogg), https://www.rfc-editor.org/rfc/rfc6716 section 3.1 (the TOC byte).
 */
object OggOpus {

    /** Opus counts its granule positions at 48 kHz, whatever rate the sound came in at. */
    const val GRANULE_RATE = 48_000

    /** The pre-skip libopus asks for at its usual settings (6.5 ms), where the encoder does not say. */
    const val DEFAULT_PRE_SKIP = 312

    /** The vendor string of the comment header. */
    const val VENDOR = "OpenDroid ears probe"

    /** At most this much sound on one audio page. */
    const val PAGE_SAMPLES = GRANULE_RATE

    private const val MAX_SEGMENTS = 255

    private const val FLAG_CONTINUED = 0x01
    private const val FLAG_FIRST = 0x02
    private const val FLAG_LAST = 0x04

    /** How many 48 kHz samples [packet] holds, read off its TOC byte; 0 for an empty or broken packet. */
    fun samplesOf(packet: ByteArray): Int {
        if (packet.isEmpty()) return 0
        val toc = packet[0].toInt() and 0xFF
        val config = toc ushr 3
        val frame = when {
            config < 12 -> intArrayOf(480, 960, 1920, 2880)[config % 4] // SILK: 10, 20, 40, 60 ms
            config < 16 -> intArrayOf(480, 960)[config % 2] // hybrid: 10, 20 ms
            else -> intArrayOf(120, 240, 480, 960)[config % 4] // CELT: 2.5, 5, 10, 20 ms
        }
        val frames = when (toc and 0x03) {
            0 -> 1
            1, 2 -> 2
            else -> if (packet.size < 2) return 0 else packet[1].toInt() and 0x3F
        }
        return frame * frames
    }

    /**
     * The pre-skip the phone's encoder asks for, from what it handed out before its first
     * packet: an OpusHead in it (its bytes 10-11), else Android's delay record (`AOPUSDLY`,
     * the delay in nanoseconds), else null.
     */
    fun preSkipFrom(codecConfig: ByteArray): Int? {
        indexOf(codecConfig, "OpusHead".toByteArray(Charsets.US_ASCII))?.let { at ->
            if (codecConfig.size >= at + 12) return le16(codecConfig, at + 10)
        }
        indexOf(codecConfig, "AOPUSDLY".toByteArray(Charsets.US_ASCII))?.let { at ->
            // The mark, eight bytes of length, then the delay as eight bytes.
            if (codecConfig.size >= at + 24) {
                val nanos = le64(codecConfig, at + 16)
                if (nanos in 0..1_000_000_000L) return (nanos * GRANULE_RATE / 1_000_000_000L).toInt()
            }
        }
        return null
    }

    /** The identification header: mono, [preSkip], the rate the sound came in at, no gain, mapping family 0. */
    fun head(preSkip: Int, inputRate: Int, channels: Int = 1): ByteArray {
        val out = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[8] = 1
        out[9] = channels.toByte()
        putLe16(out, 10, preSkip)
        putLe32(out, 12, inputRate)
        putLe16(out, 16, 0)
        out[18] = 0
        return out
    }

    /** The comment header: [VENDOR], and no comments. */
    fun tags(): ByteArray {
        val vendor = VENDOR.toByteArray(Charsets.UTF_8)
        val out = ByteArray(8 + 4 + vendor.size + 4)
        "OpusTags".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        putLe32(out, 8, vendor.size)
        vendor.copyInto(out, 12)
        putLe32(out, 12 + vendor.size, 0)
        return out
    }

    /**
     * [packets] as an Ogg Opus file. [clipSamples] is the length of the sound at [inputRate]
     * before it was encoded: the last page's granule position stops there.
     */
    fun file(packets: List<ByteArray>, preSkip: Int, inputRate: Int, clipSamples: Long, serial: Int): ByteArray {
        val out = ByteArrayOutputStream(packets.sumOf { it.size + 2 } + 512)
        var sequence = 0
        out.write(page(listOf(head(preSkip, inputRate)), FLAG_FIRST, 0L, serial, sequence++))
        out.write(page(listOf(tags()), 0, 0L, serial, sequence++))
        // A page's granule position counts every 48 kHz sample its packets decode to, the
        // pre-skip among them; the sound starts after the pre-skip and stops at [end].
        val end = preSkip + clipSamples * GRANULE_RATE / inputRate
        var granule = 0L
        var at = 0
        if (packets.isEmpty()) {
            out.write(page(emptyList(), FLAG_LAST, granule, serial, sequence))
            return out.toByteArray()
        }
        while (at < packets.size) {
            val onPage = ArrayList<ByteArray>()
            var segments = 0
            var samples = 0
            while (at < packets.size) {
                val packet = packets[at]
                val needs = packet.size / 255 + 1
                if (onPage.isNotEmpty() && (segments + needs > MAX_SEGMENTS || samples + samplesOf(packet) > PAGE_SAMPLES)) break
                require(needs <= MAX_SEGMENTS) { "an Opus packet is never this long" }
                onPage += packet
                segments += needs
                samples += samplesOf(packet)
                at++
            }
            granule += samples
            val last = at == packets.size
            out.write(page(onPage, if (last) FLAG_LAST else 0, if (last) minOf(granule, end) else granule, serial, sequence++))
        }
        return out.toByteArray()
    }

    /** One Ogg page holding [packets] whole, with its header and CRC. */
    internal fun page(packets: List<ByteArray>, flags: Int, granule: Long, serial: Int, sequence: Int): ByteArray {
        val lacing = ArrayList<Int>()
        for (packet in packets) {
            repeat(packet.size / 255) { lacing += 255 }
            lacing += packet.size % 255
        }
        val bodySize = packets.sumOf { it.size }
        val out = ByteArray(27 + lacing.size + bodySize)
        "OggS".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[4] = 0 // version
        out[5] = (flags and (FLAG_CONTINUED or FLAG_FIRST or FLAG_LAST)).toByte()
        putLe64(out, 6, granule)
        putLe32(out, 14, serial)
        putLe32(out, 18, sequence)
        // Bytes 22-25 hold the CRC, zero while it is worked out.
        out[26] = lacing.size.toByte()
        lacing.forEachIndexed { i, v -> out[27 + i] = v.toByte() }
        var at = 27 + lacing.size
        for (packet in packets) {
            packet.copyInto(out, at)
            at += packet.size
        }
        putLe32(out, 22, crc(out))
        return out
    }

    /** Ogg's CRC-32: polynomial 0x04C11DB7, most significant bit first, starting at 0, nothing added at the end. */
    internal fun crc(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) {
            crc = crc xor ((b.toInt() and 0xFF) shl 24)
            repeat(8) { crc = if (crc and 0x8000_0000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        }
        return crc
    }

    private fun indexOf(bytes: ByteArray, mark: ByteArray): Int? {
        outer@ for (i in 0..bytes.size - mark.size) {
            for (j in mark.indices) if (bytes[i + j] != mark[j]) continue@outer
            return i
        }
        return null
    }

    internal fun le16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    internal fun le32(b: ByteArray, at: Int): Int = le16(b, at) or (le16(b, at + 2) shl 16)

    internal fun le64(b: ByteArray, at: Int): Long = (le32(b, at).toLong() and 0xFFFF_FFFFL) or (le32(b, at + 4).toLong() shl 32)

    private fun putLe16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun putLe32(b: ByteArray, at: Int, v: Int) {
        putLe16(b, at, v and 0xFFFF)
        putLe16(b, at + 2, (v ushr 16) and 0xFFFF)
    }

    private fun putLe64(b: ByteArray, at: Int, v: Long) {
        putLe32(b, at, (v and 0xFFFF_FFFFL).toInt())
        putLe32(b, at + 4, (v ushr 32).toInt())
    }
}
