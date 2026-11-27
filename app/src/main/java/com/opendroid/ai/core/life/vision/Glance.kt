package com.opendroid.ai.core.life.vision

import kotlin.math.max
import kotlin.math.min

/**
 * One look at his screen as numbers, small enough to keep and compare a few times a second (1.0.20): brightness and
 * colourfulness on a coarse grid. It is what her eyes' periphery works from. The pixels themselves are not in it and
 * nothing of it is written anywhere.
 */
class Glance(
    val atMillis: Long,
    val cols: Int,
    val rows: Int,
    /** Brightness 0..255 of each cell, row by row. */
    val luma: ByteArray,
    /** How colourful each cell is, 0..255 (the spread of its colour channels). */
    val sat: ByteArray,
    /** The size of the window it was taken from, in pixels. */
    val widthPx: Int,
    val heightPx: Int
) {
    init {
        require(cols > 0 && rows > 0 && luma.size == cols * rows && sat.size == cols * rows) { "a glance is cols x rows cells" }
    }

    fun lumaAt(c: Int, r: Int): Int = luma[r * cols + c].toInt() and 0xff
    fun satAt(c: Int, r: Int): Int = sat[r * cols + c].toInt() and 0xff

    /** The column and row of the cell that holds the pixel [x], [y] of the window. */
    fun cellOf(x: Float, y: Float): Pair<Int, Int> =
        (x / widthPx * cols).toInt().coerceIn(0, cols - 1) to (y / heightPx * rows).toInt().coerceIn(0, rows - 1)

    /** Where a cell is in window pixels. */
    fun boxOf(c: Int, r: Int): com.opendroid.ai.core.life.phone.Box = com.opendroid.ai.core.life.phone.Box(
        c * widthPx / cols, r * heightPx / rows, (c + 1) * widthPx / cols, (r + 1) * heightPx / rows
    )

    companion object {
        /** Cells across: about 30 px of a phone screen each; rows follow the window's shape. */
        const val COLS = 36

        /**
         * A glance at a window of [width] by [height] pixels, read through [pixel] (an ARGB int at x, y): each cell is
         * the mean of four samples inside it.
         */
        fun of(atMillis: Long, width: Int, height: Int, pixel: (Int, Int) -> Int, cols: Int = COLS): Glance {
            require(width > 0 && height > 0)
            val rows = max(1, Math.round(cols.toDouble() * height / width).toInt())
            val luma = ByteArray(cols * rows)
            val sat = ByteArray(cols * rows)
            for (r in 0 until rows) for (c in 0 until cols) {
                var l = 0
                var s = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val x = min(width - 1, ((c + (0.25 + 0.5 * dx)) * width / cols).toInt())
                    val y = min(height - 1, ((r + (0.25 + 0.5 * dy)) * height / rows).toInt())
                    val p = pixel(x, y)
                    val red = p shr 16 and 0xff
                    val green = p shr 8 and 0xff
                    val blue = p and 0xff
                    l += (red * 299 + green * 587 + blue * 114) / 1000
                    s += max(red, max(green, blue)) - min(red, min(green, blue))
                }
                luma[r * cols + c] = (l / 4).toByte()
                sat[r * cols + c] = (s / 4).toByte()
            }
            return Glance(atMillis, cols, rows, luma, sat, width, height)
        }
    }
}
