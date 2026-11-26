package com.opendroid.ai.core.life.ears

import java.io.IOException
import java.io.InputStream

/**
 * Reads a bzip2 stream: the format sherpa-onnx publishes its recognisers in (`.tar.bz2`).
 * Android has no bzip2 of its own, and a library for one archive format is more than this
 * needs, so the decoder is here: the format as bzip2 1.0.8 writes it (Huffman-coded
 * move-to-front symbols over a Burrows-Wheeler block, then the run-length step), with
 * every block's CRC and the stream's CRC checked. Concatenated streams are read one after
 * the other, as `bzip2 -d` does. A damaged or foreign stream fails with an [IOException];
 * nothing half-read is handed on as good.
 *
 * What it reads was checked against its pinned SHA-256 before it got here, and each file
 * taken out of it is checked again after ([EarsModelInstaller]); the CRCs are a third look.
 */
class Bzip2InputStream(source: InputStream) : InputStream() {

    private val bits = BitReader(source)

    // The block now being read out.
    private var blockSize100k = 0
    private var tt = IntArray(0)
    private var nblock = 0
    private var used = 0
    private var tPos = 0
    private var blockCrcWanted = 0
    private var crc = Crc()
    private var combinedCrc = 0
    private var streamCrcWanted = 0

    // The last step, undone byte by byte: four equal bytes are followed by a count of more.
    private var lastByte = -1
    private var runLength = 0
    private var repeats = 0

    private var inBlock = false
    private var finished = false

    init {
        if (!startStream(first = true)) throw IOException("Not a bzip2 stream")
    }

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n <= 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || off + len > b.size) throw IndexOutOfBoundsException()
        if (len == 0) return 0
        var n = 0
        while (n < len) {
            val c = nextByte()
            if (c < 0) break
            b[off + n] = c.toByte()
            n++
        }
        return if (n == 0) -1 else n
    }

    override fun close() {
        tt = IntArray(0)
        bits.close()
    }

    /** The next byte out, or -1 at the end of the last stream. */
    private fun nextByte(): Int {
        while (true) {
            if (finished) return -1
            if (!inBlock) {
                if (!startBlock()) continue
            }
            if (repeats > 0) {
                repeats--
                crc.update(lastByte)
                return lastByte
            }
            if (used == nblock) {
                endBlock()
                continue
            }
            val c = nextFromBlock()
            if (runLength == 4) {
                runLength = 0
                repeats = c
                continue
            }
            if (c == lastByte) runLength++ else {
                lastByte = c
                runLength = 1
            }
            crc.update(c)
            return c
        }
    }

    private fun nextFromBlock(): Int {
        tPos = tt[tPos]
        val c = tPos and 0xff
        tPos = tPos ushr 8
        used++
        return c
    }

    private fun endBlock() {
        if (crc.value() != blockCrcWanted) throw IOException("bzip2 block CRC does not match")
        combinedCrc = ((combinedCrc shl 1) or (combinedCrc ushr 31)) xor blockCrcWanted
        inBlock = false
    }

    /** Reads "BZh" and the block size. False at a clean end of input after a stream. */
    private fun startStream(first: Boolean): Boolean {
        val b = bits.byteOrEnd()
        if (b < 0) {
            if (first) throw IOException("Empty bzip2 input")
            return false
        }
        if (b != 'B'.code || bits.bits(8) != 'Z'.code || bits.bits(8) != 'h'.code) {
            if (first) throw IOException("Not a bzip2 stream")
            // Bytes after the last stream that do not start another one: bzip2 ignores them
            // with a warning; here they are an error, since nothing should follow.
            throw IOException("Trailing garbage after bzip2 stream")
        }
        val level = bits.bits(8) - '0'.code
        if (level !in 1..9) throw IOException("Bad bzip2 block size")
        blockSize100k = level
        if (tt.size < level * 100_000) tt = IntArray(level * 100_000)
        combinedCrc = 0
        return true
    }

    /** Starts the next block. False when the stream ended there (and another may follow). */
    private fun startBlock(): Boolean {
        val magicHi = bits.bits(24)
        val magicLo = bits.bits(24)
        when {
            magicHi == 0x314159 && magicLo == 0x265359 -> Unit
            magicHi == 0x177245 && magicLo == 0x385090 -> {
                streamCrcWanted = bits.bits(32)
                if (streamCrcWanted != combinedCrc) throw IOException("bzip2 stream CRC does not match")
                bits.alignToByte()
                if (!startStream(first = false)) finished = true
                return false
            }
            else -> throw IOException("Bad bzip2 block header")
        }
        blockCrcWanted = bits.bits(32)
        if (bits.bit()) throw IOException("Randomised bzip2 blocks are not supported")
        val origPtr = bits.bits(24)
        readBlock(origPtr)
        crc = Crc()
        lastByte = -1
        runLength = 0
        repeats = 0
        inBlock = true
        return true
    }

    private fun readBlock(origPtr: Int) {
        // Which byte values occur.
        val inUse16 = bits.bits(16)
        val seqToUnseq = IntArray(256)
        var nInUse = 0
        for (i in 0 until 16) {
            if (inUse16 and (0x8000 ushr i) != 0) {
                val word = bits.bits(16)
                for (j in 0 until 16) {
                    if (word and (0x8000 ushr j) != 0) seqToUnseq[nInUse++] = i * 16 + j
                }
            }
        }
        if (nInUse == 0) throw IOException("bzip2 block uses no bytes")
        val alphaSize = nInUse + 2

        val nGroups = bits.bits(3)
        if (nGroups !in 2..MAX_GROUPS) throw IOException("Bad bzip2 table count")
        val nSelectors = bits.bits(15)
        if (nSelectors < 1) throw IOException("Bad bzip2 selector count")
        val selectorMtf = IntArray(minOf(nSelectors, MAX_SELECTORS))
        for (i in 0 until nSelectors) {
            var j = 0
            while (bits.bit()) {
                j++
                if (j >= nGroups) throw IOException("Bad bzip2 selector")
            }
            // bzip2 1.0.8 reads selectors past its maximum and drops them.
            if (i < MAX_SELECTORS) selectorMtf[i] = j
        }
        val selectors = IntArray(selectorMtf.size)
        val pos = IntArray(nGroups) { it }
        for (i in selectorMtf.indices) {
            var v = selectorMtf[i]
            val tmp = pos[v]
            while (v > 0) {
                pos[v] = pos[v - 1]
                v--
            }
            pos[0] = tmp
            selectors[i] = tmp
        }

        // The code lengths of each table, as deltas.
        val tables = Array(nGroups) {
            val lengths = IntArray(alphaSize)
            var curr = bits.bits(5)
            for (s in 0 until alphaSize) {
                while (true) {
                    if (curr < 1 || curr > MAX_CODE_LEN) throw IOException("Bad bzip2 code length")
                    if (!bits.bit()) break
                    curr += if (bits.bit()) -1 else 1
                }
                lengths[s] = curr
            }
            Huffman(lengths)
        }

        // Move-to-front symbols, with the zero runs spelt in RUNA and RUNB.
        val eob = nInUse + 1
        val limit = blockSize100k * 100_000
        val unzftab = IntArray(256)
        val yy = IntArray(256) { it }
        var count = 0
        var groupNo = -1
        var groupPos = 0
        var table = tables[0]

        fun symbol(): Int {
            if (groupPos == 0) {
                groupNo++
                if (groupNo >= selectors.size) throw IOException("bzip2 selectors ran out")
                groupPos = GROUP_SIZE
                table = tables[selectors[groupNo]]
            }
            groupPos--
            return table.decode(bits)
        }

        var next = symbol()
        while (next != eob) {
            if (next == RUNA || next == RUNB) {
                var es = -1
                var n = 1
                do {
                    if (n >= 2 * 1024 * 1024) throw IOException("bzip2 run too long")
                    es += if (next == RUNA) n else 2 * n
                    n *= 2
                    next = symbol()
                } while (next == RUNA || next == RUNB)
                es++
                val uc = seqToUnseq[yy[0]]
                if (count + es > limit) throw IOException("bzip2 block too long")
                unzftab[uc] += es
                repeat(es) { tt[count++] = uc }
                continue
            }
            if (count >= limit) throw IOException("bzip2 block too long")
            val nn = next - 1
            if (nn !in 0 until nInUse) throw IOException("Bad bzip2 symbol")
            val uc = yy[nn]
            System.arraycopy(yy, 0, yy, 1, nn)
            yy[0] = uc
            val byte = seqToUnseq[uc]
            unzftab[byte]++
            tt[count++] = byte
            next = symbol()
        }
        if (origPtr !in 0 until count) throw IOException("Bad bzip2 origin pointer")

        // The Burrows-Wheeler step undone: each entry gets the index of the next.
        val cftab = IntArray(257)
        for (i in 1..256) cftab[i] = cftab[i - 1] + unzftab[i - 1]
        for (i in 0 until count) {
            val uc = tt[i] and 0xff
            tt[cftab[uc]] = tt[cftab[uc]] or (i shl 8)
            cftab[uc]++
        }
        nblock = count
        used = 0
        tPos = tt[origPtr] ushr 8
    }

    /** One Huffman table, decoded the way bzip2 builds its tables (limit, base, perm). */
    private class Huffman(lengths: IntArray) {
        private val minLen = lengths.min()
        private val maxLen = lengths.max()
        private val limit = IntArray(MAX_CODE_LEN + 2)
        private val base = IntArray(MAX_CODE_LEN + 2)
        private val perm = IntArray(lengths.size)

        init {
            var pp = 0
            for (i in minLen..maxLen) for (j in lengths.indices) if (lengths[j] == i) perm[pp++] = j
            for (len in lengths) base[len + 1]++
            for (i in 1 until base.size) base[i] += base[i - 1]
            var vec = 0
            for (i in minLen..maxLen) {
                vec += base[i + 1] - base[i]
                limit[i] = vec - 1
                vec = vec shl 1
            }
            for (i in minLen + 1..maxLen) base[i] = ((limit[i - 1] + 1) shl 1) - base[i]
        }

        fun decode(bits: BitReader): Int {
            var n = minLen
            var v = bits.bits(n)
            while (true) {
                if (n > maxLen) throw IOException("Bad bzip2 code")
                if (v <= limit[n]) break
                n++
                v = (v shl 1) or (if (bits.bit()) 1 else 0)
            }
            val at = v - base[n]
            if (at < 0 || at >= perm.size) throw IOException("Bad bzip2 code")
            return perm[at]
        }
    }

    /** Bits, most significant first. */
    private class BitReader(private val source: InputStream) {
        private val buffer = ByteArray(1 shl 16)
        private var pos = 0
        private var end = 0
        private var acc = 0L
        private var count = 0

        private fun rawByte(): Int {
            if (pos == end) {
                end = source.read(buffer, 0, buffer.size)
                pos = 0
                if (end <= 0) {
                    end = 0
                    return -1
                }
            }
            return buffer[pos++].toInt() and 0xff
        }

        fun bits(n: Int): Int {
            while (count < n) {
                val b = rawByte()
                if (b < 0) throw IOException("bzip2 stream ends early")
                acc = (acc shl 8) or b.toLong()
                count += 8
            }
            count -= n
            val v = (acc ushr count) and ((1L shl n) - 1)
            acc = acc and ((1L shl count) - 1)
            return v.toInt()
        }

        fun bit(): Boolean = bits(1) == 1

        fun alignToByte() {
            count -= count % 8
            acc = acc and ((1L shl count) - 1)
        }

        /** A whole byte when aligned, or -1 at a clean end of input. */
        fun byteOrEnd(): Int {
            if (count >= 8) return bits(8)
            check(count == 0)
            return rawByte()
        }

        fun close() = source.close()
    }

    /** bzip2's CRC-32: the polynomial 0x04C11DB7, most significant bit first. */
    private class Crc {
        private var c = -1

        fun update(byte: Int) {
            c = (c shl 8) xor TABLE[((c ushr 24) xor byte) and 0xff]
        }

        fun value(): Int = c.inv()

        companion object {
            val TABLE = IntArray(256) { i ->
                var r = i shl 24
                repeat(8) { r = if (r and Int.MIN_VALUE != 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
                r
            }
        }
    }

    private companion object {
        const val RUNA = 0
        const val RUNB = 1
        const val GROUP_SIZE = 50
        const val MAX_GROUPS = 6
        const val MAX_SELECTORS = 18002
        const val MAX_CODE_LEN = 20
    }
}
