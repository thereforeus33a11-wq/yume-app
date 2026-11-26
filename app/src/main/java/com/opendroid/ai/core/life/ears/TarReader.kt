package com.opendroid.ai.core.life.ears

import java.io.IOException
import java.io.InputStream

/**
 * Reads the entries of a tar archive one after the other (ustar, with GNU long names and
 * pax path records), for the model archives only. Nothing here writes a file: the caller
 * takes the entries it wants by their exact names and stores them under names of its own,
 * so a name in an archive can never reach a path outside the models' folder.
 */
class TarReader(private val input: InputStream) {

    /** One entry: its name in the archive, its size, and whether it is a plain file. */
    class Entry(val name: String, val size: Long, val isFile: Boolean)

    private var left = 0L
    private var padding = 0L
    private val header = ByteArray(BLOCK)

    /**
     * The next entry, or null at the end of the archive. What was not read of the entry
     * before is skipped.
     */
    fun next(): Entry? {
        skip(left + padding)
        left = 0
        padding = 0
        var longName: String? = null
        while (true) {
            if (!readBlock(header)) return null
            if (header.all { it.toInt() == 0 }) return null
            checkSum(header)
            val type = header[156].toInt().toChar()
            val size = number(header, 124, 12)
            if (size < 0) throw IOException("Bad tar entry size")
            val pad = (BLOCK - size % BLOCK) % BLOCK
            when (type) {
                'L', 'x' -> {
                    // A long name (GNU) or a pax record for the next entry.
                    if (size > MAX_META) throw IOException("Tar name record too long")
                    val meta = ByteArray(size.toInt())
                    readFully(meta)
                    skip(pad)
                    longName = if (type == 'L') {
                        String(meta, Charsets.UTF_8).trimEnd('\u0000')
                    } else {
                        paxPath(meta) ?: longName
                    }
                    continue
                }
                'g' -> {
                    skip(size + pad)
                    continue
                }
            }
            val name = longName ?: ustarName(header)
            left = size
            padding = pad
            return Entry(name, size, type == '0' || type == '\u0000' || type == '7')
        }
    }

    /** Reads from the current entry. -1 at its end. */
    fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        val n = input.read(b, off, minOf(len.toLong(), left).toInt())
        if (n < 0) throw IOException("Tar archive ends inside an entry")
        left -= n
        return n
    }

    private fun ustarName(h: ByteArray): String {
        val name = text(h, 0, 100)
        val magic = text(h, 257, 6)
        val prefix = if (magic.startsWith("ustar")) text(h, 345, 155) else ""
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    private fun paxPath(meta: ByteArray): String? {
        // Records are "<length> <key>=<value>\n".
        var at = 0
        var path: String? = null
        while (at < meta.size) {
            var space = at
            while (space < meta.size && meta[space] != ' '.code.toByte()) space++
            val length = String(meta, at, space - at, Charsets.US_ASCII).toIntOrNull() ?: break
            if (length <= 0 || at + length > meta.size) break
            val record = String(meta, space + 1, at + length - space - 2, Charsets.UTF_8)
            if (record.startsWith("path=")) path = record.removePrefix("path=")
            at += length
        }
        return path
    }

    private fun text(h: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && h[end].toInt() != 0) end++
        return String(h, off, end - off, Charsets.UTF_8)
    }

    private fun number(h: ByteArray, off: Int, len: Int): Long {
        if (h[off].toInt() and 0x80 != 0) {
            // Base-256, for sizes past what octal holds.
            var v = (h[off].toLong() and 0x7f)
            for (i in off + 1 until off + len) v = (v shl 8) or (h[i].toLong() and 0xff)
            return v
        }
        val s = text(h, off, len).trim()
        if (s.isEmpty()) return 0
        return s.toLongOrNull(8) ?: throw IOException("Bad tar number")
    }

    private fun checkSum(h: ByteArray) {
        val stored = number(h, 148, 8)
        var sum = 0L
        for (i in h.indices) sum += if (i in 148 until 156) ' '.code else h[i].toInt() and 0xff
        if (sum != stored) throw IOException("Tar header checksum does not match")
    }

    private fun readBlock(b: ByteArray): Boolean {
        var n = 0
        while (n < b.size) {
            val r = input.read(b, n, b.size - n)
            if (r < 0) {
                if (n == 0) return false
                throw IOException("Tar archive ends inside a header")
            }
            n += r
        }
        return true
    }

    private fun readFully(b: ByteArray) {
        var n = 0
        while (n < b.size) {
            val r = input.read(b, n, b.size - n)
            if (r < 0) throw IOException("Tar archive ends early")
            n += r
        }
    }

    private fun skip(count: Long) {
        var rest = count
        val sink = ByteArray(8192)
        while (rest > 0) {
            val r = input.read(sink, 0, minOf(rest, sink.size.toLong()).toInt())
            if (r < 0) throw IOException("Tar archive ends early")
            rest -= r
        }
    }

    private companion object {
        const val BLOCK = 512
        const val MAX_META = 64 * 1024L
    }
}
