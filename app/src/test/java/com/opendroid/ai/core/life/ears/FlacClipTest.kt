package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.sin

/**
 * The ears probe's FLAC clip: a file any FLAC decoder reads, sample for sample. A small
 * decoder of the parts this encoder writes (CONSTANT, VERBATIM, FIXED with Rice partitions)
 * stands in for one here, and checks every header's CRC-8 and every frame's CRC-16 on the way.
 */
class FlacClipTest {

    /** What the test decoder read. */
    private class Decoded(
        val minBlock: Int, val maxBlock: Int, val minFrame: Int, val maxFrame: Int,
        val rate: Int, val channels: Int, val bits: Int, val total: Long, val md5: ByteArray,
        val samples: ShortArray, val frameSizes: List<Int>, val subframeTypes: List<Int>, val frameNumbers: List<Long>
    )

    private class Bits(val b: ByteArray, var pos: Long = 0) {
        fun bits(n: Int): Long {
            var v = 0L
            repeat(n) { v = (v shl 1) or ((b[(pos / 8).toInt()].toInt() ushr (7 - (pos % 8).toInt())) and 1).toLong(); pos++ }
            return v
        }
        fun signed(n: Int): Int = bits(n).toInt().let { v -> if (n < 32 && v and (1 shl (n - 1)) != 0) v - (1 shl n) else v }
        fun unary(): Int {
            var q = 0
            while (bits(1) == 0L) q++
            return q
        }
        fun align() {
            if (pos % 8 != 0L) pos += 8 - pos % 8
        }
        val byte: Int get() = (pos / 8).toInt()
    }

    private fun decode(file: ByteArray): Decoded {
        assertArrayEquals(FlacClip.MARK, file.copyOfRange(0, 4))
        val r = Bits(file, 32)
        assertEquals("the one metadata block is the last", 1L, r.bits(1))
        assertEquals("STREAMINFO", 0L, r.bits(7))
        assertEquals(34L, r.bits(24))
        val minBlock = r.bits(16).toInt()
        val maxBlock = r.bits(16).toInt()
        val minFrame = r.bits(24).toInt()
        val maxFrame = r.bits(24).toInt()
        val rate = r.bits(20).toInt()
        val channels = r.bits(3).toInt() + 1
        val bits = r.bits(5).toInt() + 1
        val total = r.bits(36)
        val md5 = ByteArray(16) { r.bits(8).toByte() }
        val out = ArrayList<Short>()
        val sizes = ArrayList<Int>()
        val types = ArrayList<Int>()
        val numbers = ArrayList<Long>()
        while (r.byte < file.size) {
            val start = r.byte
            assertEquals("frame sync", 0x3FFEL, r.bits(14))
            assertEquals(0L, r.bits(1))
            assertEquals("fixed block size", 0L, r.bits(1))
            val sizeCode = r.bits(4).toInt()
            val rateCode = r.bits(4).toInt()
            assertEquals("mono", 0L, r.bits(4))
            assertEquals("16 bits", 0b100L, r.bits(3))
            assertEquals(0L, r.bits(1))
            numbers += utf8(r)
            val n = when (sizeCode) {
                6 -> r.bits(8).toInt() + 1
                7 -> r.bits(16).toInt() + 1
                in 8..15 -> 256 shl (sizeCode - 8)
                1 -> 192
                in 2..5 -> 576 shl (sizeCode - 2)
                else -> error("block size code $sizeCode")
            }
            when (rateCode) {
                12 -> r.bits(8)
                13, 14 -> r.bits(16)
            }
            val crc8 = r.bits(8).toInt()
            assertEquals("header CRC-8", FlacClip.crc8(file, start, r.byte - 1), crc8)
            assertEquals(0L, r.bits(1))
            val type = r.bits(6).toInt()
            types += type
            assertEquals("no wasted bits", 0L, r.bits(1))
            val x = IntArray(n)
            when {
                type == 0 -> x.fill(r.signed(16))
                type == 1 -> for (i in 0 until n) x[i] = r.signed(16)
                type in 8..12 -> {
                    val order = type - 8
                    for (i in 0 until order) x[i] = r.signed(16)
                    val method = r.bits(2).toInt()
                    val paramBits = if (method == 0) 4 else 5
                    val partitionOrder = r.bits(4).toInt()
                    val parts = 1 shl partitionOrder
                    var at = order
                    for (p in 0 until parts) {
                        val k = r.bits(paramBits).toInt()
                        assertTrue("no escaped partitions", k != (1 shl paramBits) - 1)
                        val count = (n shr partitionOrder) - if (p == 0) order else 0
                        repeat(count) {
                            val u = (r.unary().toLong() shl k) or r.bits(k)
                            val res = ((u ushr 1) xor -(u and 1)).toInt()
                            x[at] = res + when (order) {
                                0 -> 0
                                1 -> x[at - 1]
                                2 -> 2 * x[at - 1] - x[at - 2]
                                3 -> 3 * x[at - 1] - 3 * x[at - 2] + x[at - 3]
                                else -> 4 * x[at - 1] - 6 * x[at - 2] + 4 * x[at - 3] - x[at - 4]
                            }
                            at++
                        }
                    }
                }
                else -> error("subframe type $type")
            }
            r.align()
            val crc16 = r.bits(16).toInt()
            assertEquals("frame CRC-16", FlacClip.crc16(file, start, r.byte - 2), crc16)
            sizes += r.byte - start
            x.forEach { out += it.toShort() }
        }
        return Decoded(minBlock, maxBlock, minFrame, maxFrame, rate, channels, bits, total, md5, out.toShortArray(), sizes, types, numbers)
    }

    private fun utf8(r: Bits): Long {
        val first = r.bits(8).toInt()
        if (first and 0x80 == 0) return first.toLong()
        var ones = 0
        while (first and (0x80 ushr ones) != 0) ones++
        var v = (first and (0xFF ushr (ones + 1))).toLong()
        repeat(ones - 1) {
            val next = r.bits(8).toInt()
            assertEquals("a continuation byte", 0x80, next and 0xC0)
            v = (v shl 6) or (next and 0x3F).toLong()
        }
        return v
    }

    private fun md5(pcm: ShortArray): ByteArray {
        val bytes = ByteArray(pcm.size * 2)
        pcm.forEachIndexed { i, s ->
            bytes[2 * i] = s.toByte()
            bytes[2 * i + 1] = (s.toInt() shr 8).toByte()
        }
        return MessageDigest.getInstance("MD5").digest(bytes)
    }

    private fun speechLike(n: Int, seed: Long = 7): ShortArray {
        val random = java.util.Random(seed)
        return ShortArray(n) { i ->
            val t = i / 16_000.0
            val v = 0.4 * sin(2 * PI * 220 * t) + 0.2 * sin(2 * PI * 1250 * t) + 0.005 * random.nextGaussian()
            (v * 32767).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    @Test
    fun `a clip comes back sample for sample, with a STREAMINFO that tells the truth`() {
        val pcm = speechLike(16_000 * 3 + 1234)
        // A stretch of silence across a block, as between her words.
        for (i in 8192 until 12288) pcm[i] = 0
        val file = FlacClip.encode(pcm, 16_000)
        val read = decode(file)
        assertArrayEquals(pcm, read.samples)
        assertEquals(16_000, read.rate)
        assertEquals(1, read.channels)
        assertEquals(16, read.bits)
        assertEquals(pcm.size.toLong(), read.total)
        assertArrayEquals(md5(pcm), read.md5)
        assertEquals(FlacClip.BLOCK_SIZE, read.minBlock)
        assertEquals(FlacClip.BLOCK_SIZE, read.maxBlock)
        assertEquals(read.frameSizes.minOrNull(), read.minFrame)
        assertEquals(read.frameSizes.maxOrNull(), read.maxFrame)
        assertEquals((pcm.size + FlacClip.BLOCK_SIZE - 1) / FlacClip.BLOCK_SIZE, read.frameSizes.size)
        assertEquals(read.frameSizes.indices.map { it.toLong() }, read.frameNumbers)
        assertEquals("the silent block is one value", 0, read.subframeTypes[2])
        assertTrue("speech is predicted", read.subframeTypes.count { it in 8..12 } >= 10)
        assertTrue("and smaller than WAV: ${file.size}", file.size < pcm.size * 2 * 0.8)
    }

    @Test
    fun `noise too wild to predict goes verbatim and still comes back`() {
        val random = java.util.Random(3)
        val pcm = ShortArray(5000) { (random.nextInt(65536) - 32768).toShort() }
        val read = decode(FlacClip.encode(pcm, 16_000))
        assertArrayEquals(pcm, read.samples)
        assertEquals(1, read.subframeTypes.first())
    }

    @Test
    fun `a short clip and a block that is not a power of two are written with their own size`() {
        for (n in listOf(17, 300, 4095, 4097)) {
            val pcm = speechLike(n, seed = n.toLong())
            val read = decode(FlacClip.encode(pcm, 16_000))
            assertArrayEquals("n=$n", pcm, read.samples)
        }
    }

    @Test
    fun `loud speech that needs wide Rice parameters comes back`() {
        val pcm = ShortArray(8192) { i -> if (i % 2 == 0) 32767 else -32768 }
        assertArrayEquals(pcm, decode(FlacClip.encode(pcm, 16_000)).samples)
        val random = java.util.Random(11)
        val steps = ShortArray(8192) { (random.nextGaussian() * 20000).toInt().coerceIn(-32768, 32767).toShort() }
        assertArrayEquals(steps, decode(FlacClip.encode(steps, 16_000)).samples)
    }

    @Test
    fun `the CRCs are FLAC's`() {
        val check = "123456789".toByteArray()
        assertEquals(0xF4, FlacClip.crc8(check))
        assertEquals(0xFEE8, FlacClip.crc16(check))
    }

    @Test
    fun `frame numbers are coded the way FLAC codes them`() {
        for (v in listOf(0L, 0x7FL, 0x80L, 0x7FFL, 0x800L, 0xFFFFL, 0x10000L, 0x1FFFFFL, 0x200000L, 0x3FFFFFFL, 0x4000000L, 0x7FFFFFFFL, 0x80000000L, (1L shl 36) - 1)) {
            val w = BitWriter(16)
            w.utf8(v)
            assertEquals("v=$v", v, utf8(Bits(w.toByteArray())))
        }
    }

    @Test
    fun `the fixed predictors and the fold are FLAC's`() {
        val x = intArrayOf(1, 4, 9, 16, 25, 36)
        assertArrayEquals(intArrayOf(1, 4, 9, 16, 25, 36), FlacClip.fixedResidual(x, 0))
        assertArrayEquals(intArrayOf(3, 5, 7, 9, 11), FlacClip.fixedResidual(x, 1))
        assertArrayEquals(intArrayOf(2, 2, 2, 2), FlacClip.fixedResidual(x, 2))
        assertArrayEquals(intArrayOf(0, 0, 0), FlacClip.fixedResidual(x, 3))
        assertEquals(listOf(0, 1, 2, 3, 4), listOf(0, -1, 1, -2, 2).map(FlacClip::fold))
        assertEquals(12, FlacClip.blockSizeCode(4096))
        assertEquals(7, FlacClip.blockSizeCode(1234))
        assertEquals(6, FlacClip.blockSizeCode(100))
        assertEquals(5, FlacClip.sampleRateCode(16_000))
        assertEquals(6, FlacClip.sampleRateCode(22_050))
        assertEquals(13, FlacClip.sampleRateCode(11_025))
    }
}
