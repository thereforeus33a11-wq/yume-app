package com.opendroid.ai.core.persona

import java.io.ByteArrayOutputStream

/**
 * A picture of her as it goes to an image model, without what a file says about itself.
 *
 * Her originals and masters are kept as they were given ([PersonaPictures]), and a picture
 * file carries more than its pixels: a phone photo carries where and when it was taken and
 * with what (EXIF, with its GPS position), an edited one what edited it (XMP, IPTC), a render
 * or a made picture the program, its settings and paths on the computer it was made on (PNG
 * text chunks). None of that is hers to send. [stripped] takes it out of the bytes that go,
 * and leaves the pixels as they are: the parts of the file that hold the picture are copied
 * byte for byte, nothing is decoded or compressed again. The kept file is never changed.
 *
 * What stays is what the picture is drawn with: for a JPEG its tables, frames and scans, its
 * JFIF header, its colour profile and its Adobe colour note; for a PNG its critical chunks and
 * the ancillary ones that say how its colours and transparency are shown; for a WebP its image
 * data, transparency, colour profile and animation. Everything after the end of the picture
 * (a phone's motion clip or a second picture packed behind it) is left out too.
 *
 * Pure: no Android here, so that it can be tested without a phone.
 */
object PictureMetadata {

    /**
     * [bytes] without their metadata, the pixels unchanged; null when they are not a PNG, JPEG
     * or WebP this can read through to its end. A null means the picture does not go as it is:
     * the caller sends a copy made from its pixels instead, which carries no metadata either.
     */
    fun stripped(bytes: ByteArray): ByteArray? = try {
        when {
            isJpeg(bytes) -> jpeg(bytes)
            isPng(bytes) -> png(bytes)
            isWebp(bytes) -> webp(bytes)
            else -> null
        }
    } catch (e: IndexOutOfBoundsException) {
        null
    }

    // ── JPEG ─────────────────────────────────────────────────────────────────────────

    private fun isJpeg(bytes: ByteArray) = bytes.size >= 4 && u(bytes, 0) == 0xFF && u(bytes, 1) == 0xD8 && u(bytes, 2) == 0xFF

    /** JPEG markers that stand alone, with no length after them: the restart markers and TEM. */
    private fun standalone(marker: Int) = marker in 0xD0..0xD7 || marker == 0x01

    private const val SOS = 0xDA
    private const val EOI = 0xD9

    /**
     * Whether a JPEG segment with [marker] and the data at [from] (of [size] bytes) is kept.
     * Dropped: every application segment but the JFIF header (APP0), the colour profile (an
     * APP2 that is ICC_PROFILE) and Adobe's colour note (APP14), and every comment. EXIF and XMP
     * are APP1; IPTC is APP13; a phone's second picture is announced in an APP2 that is no profile.
     */
    private fun keepJpegSegment(marker: Int, bytes: ByteArray, from: Int, size: Int): Boolean = when (marker) {
        0xE0 -> true
        0xE2 -> startsWith(bytes, from, size, "ICC_PROFILE\u0000")
        0xEE -> startsWith(bytes, from, size, "Adobe")
        in 0xE1..0xEF, 0xFE -> false
        else -> true
    }

    private fun jpeg(bytes: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(bytes.size)
        out.write(0xFF)
        out.write(0xD8)
        var i = 2
        while (i < bytes.size) {
            if (u(bytes, i) != 0xFF) return null
            // Fill bytes before a marker.
            while (i < bytes.size && u(bytes, i) == 0xFF) i++
            if (i >= bytes.size) return null
            val marker = u(bytes, i)
            i++
            if (marker == EOI) {
                out.write(0xFF)
                out.write(EOI)
                return out.toByteArray()
            }
            if (standalone(marker)) {
                out.write(0xFF)
                out.write(marker)
                continue
            }
            if (i + 2 > bytes.size) return null
            val length = (u(bytes, i) shl 8) or u(bytes, i + 1)
            if (length < 2 || i + length > bytes.size) return null
            if (keepJpegSegment(marker, bytes, i + 2, length - 2)) {
                out.write(0xFF)
                out.write(marker)
                out.write(bytes, i, length)
            }
            i += length
            if (marker == SOS) {
                // The scan itself: everything up to the next marker that is no stuffed byte and no restart.
                val start = i
                while (true) {
                    if (i + 1 >= bytes.size) return null
                    if (u(bytes, i) == 0xFF) {
                        val next = u(bytes, i + 1)
                        if (next == 0x00 || next in 0xD0..0xD7) {
                            i += 2
                            continue
                        }
                        if (next != 0xFF) break
                    }
                    i++
                }
                out.write(bytes, start, i - start)
            }
        }
        // No end of picture: not a JPEG read through.
        return null
    }

    // ── PNG ──────────────────────────────────────────────────────────────────────────

    private val PNG_SIGNATURE = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private fun isPng(bytes: ByteArray) = bytes.size >= 8 && PNG_SIGNATURE.indices.all { u(bytes, it) == PNG_SIGNATURE[it] }

    /**
     * The ancillary PNG chunks that are kept: how the picture's colours, transparency and pixel
     * size are shown, and an animated PNG's frames. Every critical chunk is kept as well. Left
     * out: text (tEXt, zTXt, iTXt), EXIF (eXIf), the time it was saved (tIME) and every private chunk.
     */
    private val PNG_KEPT = setOf(
        "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "cICP", "mDCV", "cLLI", "pHYs", "acTL", "fcTL", "fdAT"
    )

    private fun png(bytes: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(bytes.size)
        out.write(bytes, 0, 8)
        var i = 8
        while (i + 12 <= bytes.size) {
            val length = int32(bytes, i)
            if (length < 0 || i.toLong() + 12 + length > bytes.size) return null
            val type = String(bytes, i + 4, 4, Charsets.ISO_8859_1)
            if (!type.all { it in 'A'..'Z' || it in 'a'..'z' }) return null
            val critical = type[0] in 'A'..'Z'
            // Length, type, data and CRC as they are.
            if (critical || type in PNG_KEPT) out.write(bytes, i, 12 + length)
            i += 12 + length
            if (type == "IEND") return out.toByteArray()
        }
        // No end chunk: not a PNG read through.
        return null
    }

    // ── WebP ─────────────────────────────────────────────────────────────────────────

    private fun isWebp(bytes: ByteArray) = bytes.size >= 12 && startsWith(bytes, 0, 4, "RIFF") && startsWith(bytes, 8, 4, "WEBP")

    /** The WebP chunks that are kept: the picture, its transparency, its colour profile and animation. EXIF and XMP are not. */
    private val WEBP_KEPT = setOf("VP8 ", "VP8L", "VP8X", "ALPH", "ICCP", "ANIM", "ANMF")

    /** The bits of an extended WebP's header that say it carries EXIF (0x08) or XMP (0x04). */
    private const val WEBP_METADATA_FLAGS = 0x08 or 0x04

    private fun webp(bytes: ByteArray): ByteArray? {
        val riffEnd = 8L + (int32le(bytes, 4).toLong() and 0xFFFFFFFFL)
        val end = minOf(riffEnd, bytes.size.toLong()).toInt()
        val chunks = ByteArrayOutputStream(bytes.size)
        var i = 12
        var picture = false
        while (i + 8 <= end) {
            val type = String(bytes, i, 4, Charsets.ISO_8859_1)
            val size = int32le(bytes, i + 4).toLong() and 0xFFFFFFFFL
            val padded = size + (size and 1L)
            if (i + 8 + size > end) return null
            if (type in WEBP_KEPT) {
                val chunk = bytes.copyOfRange(i, i + 8 + size.toInt())
                // An extended header that says there is EXIF or XMP: there no longer is.
                if (type == "VP8X" && size >= 1) chunk[8] = (chunk[8].toInt() and WEBP_METADATA_FLAGS.inv()).toByte()
                chunks.write(chunk)
                if (padded != size) chunks.write(0)
                if (type == "VP8 " || type == "VP8L" || type == "ANMF") picture = true
            }
            i += (8 + padded).toInt()
        }
        if (!picture) return null
        val body = chunks.toByteArray()
        val out = ByteArrayOutputStream(12 + body.size)
        out.write(bytes, 0, 4)
        val riffSize = 4 + body.size
        out.write(riffSize and 0xFF)
        out.write((riffSize shr 8) and 0xFF)
        out.write((riffSize shr 16) and 0xFF)
        out.write((riffSize shr 24) and 0xFF)
        out.write(bytes, 8, 4)
        out.write(body)
        return out.toByteArray()
    }

    // ── Bytes ────────────────────────────────────────────────────────────────────────

    private fun u(bytes: ByteArray, i: Int): Int = bytes[i].toInt() and 0xFF

    private fun int32(bytes: ByteArray, i: Int): Int =
        (u(bytes, i) shl 24) or (u(bytes, i + 1) shl 16) or (u(bytes, i + 2) shl 8) or u(bytes, i + 3)

    private fun int32le(bytes: ByteArray, i: Int): Int =
        u(bytes, i) or (u(bytes, i + 1) shl 8) or (u(bytes, i + 2) shl 16) or (u(bytes, i + 3) shl 24)

    private fun startsWith(bytes: ByteArray, from: Int, size: Int, text: String): Boolean =
        size >= text.length && from + text.length <= bytes.size && text.indices.all { u(bytes, from + it) == text[it].code }
}
