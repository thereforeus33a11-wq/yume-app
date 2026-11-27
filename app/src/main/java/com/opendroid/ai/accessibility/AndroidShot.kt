package com.opendroid.ai.accessibility

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.core.graphics.get
import androidx.core.graphics.scale
import com.opendroid.ai.core.life.phone.Box
import com.opendroid.ai.core.life.vision.Glance
import com.opendroid.ai.core.life.vision.Shot
import java.io.ByteArrayOutputStream

/**
 * One capture of an app's window as the phone gives it (1.0.20): the bitmap, held in memory only until the next look
 * replaces it, and the [Glance] made from it at once. A detail of it, or all of it, is a JPEG on demand. Nothing is written
 * to disk; [close] recycles the bitmap.
 */
internal class AndroidShot(val bitmap: Bitmap, atMillis: Long) : Shot {

    override val glance: Glance = Glance.of(atMillis, bitmap.width, bitmap.height, { x, y -> bitmap[x, y] })

    @Volatile private var closed = false

    override fun jpeg(region: Box?, maxLongSide: Int, quality: Int): ByteArray? {
        if (closed || bitmap.isRecycled) return null
        return try {
            val r = region?.let { Rect(it.left.coerceIn(0, bitmap.width - 1), it.top.coerceIn(0, bitmap.height - 1), it.right.coerceIn(1, bitmap.width), it.bottom.coerceIn(1, bitmap.height)) }
                ?.takeIf { it.width() >= MIN_SIDE && it.height() >= MIN_SIDE }
            val part = if (r != null) Bitmap.createBitmap(bitmap, r.left, r.top, r.width(), r.height()) else bitmap
            val long = maxOf(part.width, part.height)
            val scaled = if (long > maxLongSide) {
                val k = maxLongSide.toFloat() / long
                part.scale((part.width * k).toInt().coerceAtLeast(1), (part.height * k).toInt().coerceAtLeast(1), true)
            } else {
                part
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (scaled !== part) scaled.recycle()
            if (part !== bitmap) part.recycle()
            out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    override fun close() {
        closed = true
        if (!bitmap.isRecycled) bitmap.recycle()
    }

    private companion object {
        const val MIN_SIDE = 64
    }
}
