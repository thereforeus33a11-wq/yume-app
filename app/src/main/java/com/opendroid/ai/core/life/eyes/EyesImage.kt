package com.opendroid.ai.core.life.eyes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A picture made ready for the describer, in memory only (I6): decoded upright by its EXIF
 * orientation ([UprightImage]), scaled down to at most [MAX_SIDE] pixels on its long side,
 * and encoded again as JPEG at quality [JPEG_QUALITY], which leaves its metadata (EXIF, a
 * place, a camera) behind. A picture under [MIN_SIDE] on either side, an SVG, and anything
 * that is not a picture are skipped before anything is sent. Nothing here touches a file.
 */
object EyesImage {

    const val MAX_SIDE = 1024
    const val MIN_SIDE = 64
    const val JPEG_QUALITY = 75

    /** More pixels than this are not decoded, scaled down or not: a picture this large is no page picture. */
    const val MAX_PIXELS = 60_000_000L

    /** Why a picture was skipped. */
    enum class Skip {
        /** Under [MIN_SIDE] on a side: an icon or a tracking pixel. */
        TOO_SMALL,

        /** An SVG, text, or something that is no picture at all. */
        NOT_A_PICTURE,

        /** Too many pixels to decode. */
        TOO_LARGE,

        /** It looked like a picture and could not be decoded. */
        UNREADABLE
    }

    sealed class Prepared {
        /** The JPEG to send. Its bytes are the caller's to zero once the call is over. */
        class Jpeg(val bytes: ByteArray, val width: Int, val height: Int) : Prepared()

        data class Skipped(val why: Skip) : Prepared()
    }

    /** What the first bytes of a file say it is. */
    enum class Kind { JPEG, PNG, GIF, WEBP, BMP, HEIF, SVG_OR_TEXT, UNKNOWN }

    /** The kind of [bytes] by their first bytes, never by what a server said it sent. */
    fun kindOf(bytes: ByteArray): Kind {
        fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xff else -1
        fun ascii(from: Int, text: String) = text.indices.all { at(from + it) == text[it].code }
        return when {
            at(0) == 0xff && at(1) == 0xd8 && at(2) == 0xff -> Kind.JPEG
            at(0) == 0x89 && ascii(1, "PNG") -> Kind.PNG
            ascii(0, "GIF8") -> Kind.GIF
            ascii(0, "RIFF") && ascii(8, "WEBP") -> Kind.WEBP
            ascii(0, "BM") -> Kind.BMP
            ascii(4, "ftyp") && (ascii(8, "heic") || ascii(8, "heix") || ascii(8, "mif1") || ascii(8, "avif")) -> Kind.HEIF
            looksLikeText(bytes) -> Kind.SVG_OR_TEXT
            else -> Kind.UNKNOWN
        }
    }

    private fun looksLikeText(bytes: ByteArray): Boolean {
        val start = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1).trimStart('\uFEFF', 'ï', '»', '¿', ' ', '\n', '\r', '\t')
        return start.startsWith("<") || start.startsWith("{") || start.startsWith("[")
    }

    /**
     * The size [width] × [height] is brought down to: at most [maxSide] on the long side,
     * the shape kept; a picture already within it keeps its size. The app's one rule for it:
     * her pictures (PersonaPictureRules) and [UprightImage] use it too.
     */
    fun target(width: Int, height: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> {
        val long = max(width, height)
        if (width <= 0 || height <= 0 || long <= maxSide) return width to height
        val scale = maxSide.toDouble() / long
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    /** Whether a picture of [width] × [height] is too small to be worth a look. */
    fun tooSmall(width: Int, height: Int): Boolean = width < MIN_SIDE || height < MIN_SIDE

    /** The power of two to decode at so the decoded picture is still at least [maxSide] on its long side. */
    fun sampleSize(width: Int, height: Int, maxSide: Int = MAX_SIDE): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    /** [bytes], fetched or taken, made ready for the describer. [bytes] is not changed: it is the caller's to zero. */
    fun prepare(bytes: ByteArray): Prepared {
        when (kindOf(bytes)) {
            Kind.SVG_OR_TEXT, Kind.UNKNOWN -> return Prepared.Skipped(Skip.NOT_A_PICTURE)
            else -> Unit
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (e: Exception) {
            return Prepared.Skipped(Skip.UNREADABLE)
        }
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return Prepared.Skipped(Skip.UNREADABLE)
        if (tooSmall(width, height)) return Prepared.Skipped(Skip.TOO_SMALL)
        if (width.toLong() * height > MAX_PIXELS) return Prepared.Skipped(Skip.TOO_LARGE)
        // Upright: a portrait photo is often stored as landscape pixels with a note to turn it, and
        // the JPEG made here keeps no such note. Scaled and put on white by the same helper as her pictures.
        var bitmap: Bitmap? = null
        return try {
            bitmap = UprightImage.decodeScaled(bytes, MAX_SIDE) ?: return Prepared.Skipped(Skip.UNREADABLE)
            // JPEG has no transparency: a transparent picture is put on white, not on black.
            bitmap = UprightImage.onWhite(bitmap)
            val out = WipedOutput()
            try {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return Prepared.Skipped(Skip.UNREADABLE)
                Prepared.Jpeg(out.toByteArray(), bitmap.width, bitmap.height)
            } finally {
                // The stream's own buffer held the picture too: zeroed, so only the copy handed back is left.
                out.wipe()
            }
        } catch (e: OutOfMemoryError) {
            Prepared.Skipped(Skip.UNREADABLE)
        } catch (e: Exception) {
            Prepared.Skipped(Skip.UNREADABLE)
        } finally {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    /** A stream in memory whose buffer can be zeroed once it has been read. */
    private class WipedOutput : ByteArrayOutputStream() {
        fun wipe() {
            buf.fill(0)
            reset()
        }
    }
}
