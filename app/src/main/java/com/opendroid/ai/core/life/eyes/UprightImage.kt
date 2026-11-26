package com.opendroid.ai.core.life.eyes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import androidx.core.graphics.decodeBitmap
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer

/**
 * The one way the app turns the bytes of a picture into a bitmap to send or to show,
 * used by her eyes ([EyesImage]) and by her pictures (PersonaPictures).
 *
 * Upright: a phone's camera often stores a portrait photo as landscape pixels with a
 * note (its EXIF orientation) that says how to turn it, and a picture that reaches her
 * lying on its side is described, judged and shown on its side. From Android 9 the
 * system's decoder follows that note; on Android 8 the note is read here and the
 * picture turned by it.
 *
 * Decoded no larger than it needs to be (a power of two, never under the side asked
 * for), in ordinary memory, never on the graphics chip, since what is decoded here is
 * scaled and compressed again. In memory only: nothing here touches a file.
 *
 * Every function that makes a new bitmap gives back the memory of the one it was given;
 * the bitmap it returns is the caller's to recycle.
 */
internal object UprightImage {

    /** [bytes] decoded upright and at least [maxSide] on the longer side where the picture is that large; null when they cannot be read. */
    fun decode(bytes: ByteArray, maxSide: Int): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decodeWithSystem(bytes, maxSide) else decodeByExif(bytes, maxSide)

    /** [decode], then brought down to at most [maxSide] on the longer side, the shape kept. */
    fun decodeScaled(bytes: ByteArray, maxSide: Int): Bitmap? = decode(bytes, maxSide)?.let { scaledDown(it, maxSide) }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithSystem(bytes: ByteArray, maxSide: Int): Bitmap =
        ImageDecoder.createSource(ByteBuffer.wrap(bytes)).decodeBitmap { info, _ ->
            allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            setTargetSampleSize(EyesImage.sampleSize(info.size.width, info.size.height, maxSide))
        }

    /**
     * The decoder of Android 8, which takes a picture as it is stored: decoded, then
     * turned by its EXIF orientation. Callable on any version, so that it can be tested.
     */
    fun decodeByExif(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = EyesImage.sampleSize(bounds.outWidth, bounds.outHeight, maxSide)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return null
        val turn = turning(orientationOf(bytes)) ?: return decoded
        return replacing(decoded) { Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, turn, true) }
    }

    /** The EXIF orientation in [bytes]: how the picture is to be turned to be upright, or normal where it says nothing. */
    fun orientationOf(bytes: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    /** The turn (and mirror) an EXIF [orientation] asks for, or null when the picture is upright as stored. */
    fun turning(orientation: Int): Matrix? {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.apply { setRotate(180f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> matrix.apply { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> matrix.apply { setRotate(-90f); postScale(-1f, 1f) }
            else -> return null
        }
        return matrix
    }

    /** [bitmap] brought down to at most [maxSide] on its longer side, its shape kept; as it is when it is already within it. */
    fun scaledDown(bitmap: Bitmap, maxSide: Int): Bitmap {
        val (width, height) = EyesImage.target(bitmap.width, bitmap.height, maxSide)
        if (width == bitmap.width && height == bitmap.height) return bitmap
        return replacing(bitmap) { bitmap.scale(width, height) }
    }

    /** [bitmap] on white where it has transparency, which a JPEG cannot keep and would turn black; as it is otherwise. */
    fun onWhite(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        return replacing(bitmap) {
            createBitmap(bitmap.width, bitmap.height).also { flat ->
                Canvas(flat).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(bitmap, 0f, 0f, null)
                }
            }
        }
    }

    /** What [make] makes from [previous], whose memory is given back, also when the making fails. */
    private inline fun replacing(previous: Bitmap, make: () -> Bitmap): Bitmap {
        val next = try {
            make()
        } catch (e: Throwable) {
            previous.recycle()
            throw e
        }
        if (next !== previous) previous.recycle()
        return next
    }
}
