package com.opendroid.ai.core.life.ears

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.math.min

/**
 * A clip as a FLAC file, made in memory for the ears probe (Venice's `input_audio` part,
 * format `flac`): 16-bit, mono, blocks of [BLOCK_SIZE] samples. Each block is written the
 * smallest of four ways: one value for the whole block (CONSTANT), the samples as they are
 * (VERBATIM), or one of FLAC's FIXED predictors of order 0 to 4 with its residual Rice-coded
 * in up to 2^[MAX_PARTITION_ORDER] partitions. Lossless: a decoder gives back every sample.
 *
 * The STREAMINFO block holds the real block and frame sizes, the sample count and the MD5 of
 * the samples, so a strict decoder can check it. Every frame carries its CRC-8 and CRC-16.
 * Nothing is written to disk (I6): the bytes are the caller's, to send and zero.
 *
 * Format: https://xiph.org/flac/format.html (RFC 9639).
 */
object FlacClip {

    const val BLOCK_SIZE = 4096
    const val MAX_PARTITION_ORDER = 8
    const val BITS_PER_SAMPLE = 16
    const val MAX_FIXED_ORDER = 4

    /** The 4-byte mark a FLAC stream opens with. */
    val MARK = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())

    /** [pcm] (16-bit, mono) at [sampleRate] as the bytes of a FLAC file. */
    fun encode(pcm: ShortArray, sampleRate: Int): ByteArray {
        require(sampleRate in 1..MAX_STREAMINFO_RATE) { "sample rate out of FLAC's range" }
        val frames = ArrayList<ByteArray>()
        var at = 0
        var number = 0L
        while (at < pcm.size) {
            val n = min(BLOCK_SIZE, pcm.size - at)
            frames += frame(pcm, at, n, number, sampleRate)
            at += n
            number++
        }
        val blockSize = if (pcm.size >= BLOCK_SIZE) BLOCK_SIZE else pcm.size.coerceAtLeast(MIN_BLOCK_SIZE)
        val out = ByteArrayOutputStream(frames.sumOf { it.size } + 42)
        out.write(MARK)
        // The one metadata block: the last (top bit), of type 0 (STREAMINFO), 34 bytes long.
        out.write(byteArrayOf(0x80.toByte(), 0, 0, STREAMINFO_BYTES.toByte()))
        out.write(
            streamInfo(
                blockSize = blockSize,
                minFrame = frames.minOfOrNull { it.size } ?: 0,
                maxFrame = frames.maxOfOrNull { it.size } ?: 0,
                sampleRate = sampleRate,
                samples = pcm.size.toLong(),
                md5 = md5(pcm)
            )
        )
        frames.forEach(out::write)
        return out.toByteArray()
    }

    private fun streamInfo(blockSize: Int, minFrame: Int, maxFrame: Int, sampleRate: Int, samples: Long, md5: ByteArray): ByteArray {
        val w = BitWriter(STREAMINFO_BYTES)
        w.bits(blockSize.toLong(), 16)
        w.bits(blockSize.toLong(), 16)
        w.bits(minFrame.toLong(), 24)
        w.bits(maxFrame.toLong(), 24)
        w.bits(sampleRate.toLong(), 20)
        w.bits(0, 3) // one channel
        w.bits((BITS_PER_SAMPLE - 1).toLong(), 5)
        w.bits(samples ushr 32, 4)
        w.bits(samples and 0xFFFF_FFFFL, 32)
        md5.forEach { w.bits(it.toLong() and 0xFF, 8) }
        return w.toByteArray()
    }

    /** The MD5 FLAC's STREAMINFO carries: of the samples as signed 16-bit little-endian. */
    internal fun md5(pcm: ShortArray): ByteArray {
        val bytes = ByteArray(pcm.size * 2)
        pcm.forEachIndexed { i, s ->
            bytes[2 * i] = (s.toInt() and 0xFF).toByte()
            bytes[2 * i + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        return try {
            MessageDigest.getInstance("MD5").digest(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun frame(pcm: ShortArray, from: Int, n: Int, number: Long, rate: Int): ByteArray {
        val w = BitWriter(n * 2 + 64)
        val sizeCode = blockSizeCode(n)
        val rateCode = sampleRateCode(rate)
        w.bits(SYNC.toLong(), 14)
        w.bits(0, 1) // reserved
        w.bits(0, 1) // fixed block size
        w.bits(sizeCode.toLong(), 4)
        w.bits(rateCode.toLong(), 4)
        w.bits(0, 4) // mono
        w.bits(SAMPLE_SIZE_16.toLong(), 3)
        w.bits(0, 1) // reserved
        w.utf8(number)
        when (sizeCode) {
            BLOCK_8_BIT -> w.bits((n - 1).toLong(), 8)
            BLOCK_16_BIT -> w.bits((n - 1).toLong(), 16)
        }
        when (rateCode) {
            RATE_KHZ -> w.bits((rate / 1000).toLong(), 8)
            RATE_HZ -> w.bits(rate.toLong(), 16)
            RATE_TENS -> w.bits((rate / 10).toLong(), 16)
        }
        w.bits(crc8(w.toByteArray()).toLong(), 8)
        val x = IntArray(n) { pcm[from + it].toInt() }
        subframe(w, x)
        w.align()
        w.bits(crc16(w.toByteArray()).toLong(), 16)
        return w.toByteArray()
    }

    /** One block, the cheapest way of the four. */
    private fun subframe(w: BitWriter, x: IntArray) {
        val n = x.size
        if (x.all { it == x[0] }) {
            w.bits(0, 1)
            w.bits(TYPE_CONSTANT.toLong(), 6)
            w.bits(0, 1)
            w.signed(x[0], BITS_PER_SAMPLE)
            return
        }
        var bestBits = n.toLong() * BITS_PER_SAMPLE
        var bestOrder = -1
        var bestPlan: RicePlan? = null
        var bestResidual: IntArray? = null
        for (order in 0..min(MAX_FIXED_ORDER, n - 1)) {
            val residual = fixedResidual(x, order)
            val plan = ricePlan(residual, n, order)
            val bits = order.toLong() * BITS_PER_SAMPLE + 2 + 4 + plan.bits
            if (bits < bestBits) {
                bestBits = bits
                bestOrder = order
                bestPlan = plan
                bestResidual = residual
            }
        }
        w.bits(0, 1)
        if (bestPlan == null || bestResidual == null) {
            w.bits(TYPE_VERBATIM.toLong(), 6)
            w.bits(0, 1)
            x.forEach { w.signed(it, BITS_PER_SAMPLE) }
            return
        }
        w.bits((TYPE_FIXED or bestOrder).toLong(), 6)
        w.bits(0, 1)
        for (i in 0 until bestOrder) w.signed(x[i], BITS_PER_SAMPLE)
        writeResidual(w, bestResidual, n, bestOrder, bestPlan)
    }

    /** What FLAC's FIXED predictor of [order] leaves of [x], from sample [order] on. */
    internal fun fixedResidual(x: IntArray, order: Int): IntArray = IntArray(x.size - order) { j ->
        val i = j + order
        when (order) {
            0 -> x[i]
            1 -> x[i] - x[i - 1]
            2 -> x[i] - 2 * x[i - 1] + x[i - 2]
            3 -> x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]
            4 -> x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4]
            else -> error("FIXED orders go to 4")
        }
    }

    /** A residual folded to an unsigned number, as Rice coding takes it: 0, -1, 1, -2 ... to 0, 1, 2, 3 ... */
    internal fun fold(r: Int): Int = (r shl 1) xor (r shr 31)

    /** How a residual is Rice-coded: the partition order, each partition's parameter, the method, and the bits it takes. */
    internal class RicePlan(val partitionOrder: Int, val params: IntArray, val wideParams: Boolean, val bits: Long)

    /**
     * The cheapest Rice coding of [residual] (of a block of [n] with [order] warm-up samples):
     * every partition order that divides the block, each partition with its own best parameter.
     * Parameters up to 14 take 4 bits each; a block that needs more takes the 5-bit method.
     * [order] is less than [n], so partition order 0 always fits.
     */
    internal fun ricePlan(residual: IntArray, n: Int, order: Int): RicePlan {
        require(order < n && residual.size == n - order)
        var finest = 0
        while (finest < MAX_PARTITION_ORDER && n % (1 shl (finest + 1)) == 0 && (n shr (finest + 1)) > order) finest++
        val folded = IntArray(residual.size) { fold(residual[it]) }
        val maxValue = folded.maxOrNull() ?: 0
        val maxParam = min(MAX_WIDE_PARAM, 32 - Integer.numberOfLeadingZeros(maxValue))
        val parts = 1 shl finest
        val size = n shr finest
        // sums[k][i]: the quotients of partition i (of the finest order) at parameter k; counts[i]: its length.
        val counts = IntArray(parts)
        val sums = Array(maxParam + 1) { LongArray(parts) }
        for (i in 0 until parts) {
            val start = (i * size - order).coerceAtLeast(0)
            val end = (i + 1) * size - order
            counts[i] = end - start
            for (k in 0..maxParam) {
                var s = 0L
                for (j in start until end) s += (folded[j] ushr k).toLong()
                sums[k][i] = s
            }
        }
        var best: RicePlan? = null
        for (p in 0..finest) {
            val span = 1 shl (finest - p)
            val params = IntArray(1 shl p)
            var bits = 0L
            for (i in params.indices) {
                var bestK = 0
                var bestCost = Long.MAX_VALUE
                var count = 0L
                for (f in i * span until (i + 1) * span) count += counts[f]
                for (k in 0..maxParam) {
                    var q = 0L
                    for (f in i * span until (i + 1) * span) q += sums[k][f]
                    val cost = q + count * (1 + k)
                    if (cost < bestCost) {
                        bestCost = cost
                        bestK = k
                    }
                }
                params[i] = bestK
                bits += bestCost
            }
            val wide = params.any { it > MAX_PARAM }
            bits += params.size.toLong() * (if (wide) 5 else 4)
            if (best == null || bits < best.bits) best = RicePlan(p, params, wide, bits)
        }
        return checkNotNull(best)
    }

    private fun writeResidual(w: BitWriter, residual: IntArray, n: Int, order: Int, plan: RicePlan) {
        w.bits(if (plan.wideParams) 1L else 0L, 2)
        w.bits(plan.partitionOrder.toLong(), 4)
        val size = n shr plan.partitionOrder
        var j = 0
        plan.params.forEachIndexed { i, k ->
            w.bits(k.toLong(), if (plan.wideParams) 5 else 4)
            // The first partition is short by the warm-up samples; the rest are whole.
            val count = if (i == 0) size - order else size
            repeat(count) {
                val u = fold(residual[j++])
                w.zeros(u ushr k)
                w.bits(1, 1)
                if (k > 0) w.bits((u and ((1 shl k) - 1)).toLong(), k)
            }
        }
    }

    internal fun blockSizeCode(n: Int): Int = when (n) {
        192 -> 1
        576 -> 2
        1152 -> 3
        2304 -> 4
        4608 -> 5
        256 -> 8
        512 -> 9
        1024 -> 10
        2048 -> 11
        4096 -> 12
        8192 -> 13
        16384 -> 14
        32768 -> 15
        else -> if (n <= 256) BLOCK_8_BIT else BLOCK_16_BIT
    }

    internal fun sampleRateCode(rate: Int): Int = when (rate) {
        88_200 -> 1
        176_400 -> 2
        192_000 -> 3
        8_000 -> 4
        16_000 -> 5
        22_050 -> 6
        24_000 -> 7
        32_000 -> 8
        44_100 -> 9
        48_000 -> 10
        96_000 -> 11
        else -> when {
            rate % 1000 == 0 && rate / 1000 <= 255 -> RATE_KHZ
            rate <= 0xFFFF -> RATE_HZ
            rate % 10 == 0 && rate / 10 <= 0xFFFF -> RATE_TENS
            else -> 0
        }
    }

    /** FLAC's CRC-8 of a frame header: polynomial x^8 + x^2 + x + 1, starting at 0. */
    internal fun crc8(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var crc = 0
        for (i in from until to) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF }
        }
        return crc
    }

    /** FLAC's CRC-16 of a whole frame: polynomial x^16 + x^15 + x^2 + 1, starting at 0. */
    internal fun crc16(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var crc = 0
        for (i in from until to) {
            crc = crc xor ((bytes[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }

    private const val SYNC = 0x3FFE
    private const val SAMPLE_SIZE_16 = 0b100
    private const val BLOCK_8_BIT = 6
    private const val BLOCK_16_BIT = 7
    private const val RATE_KHZ = 12
    private const val RATE_HZ = 13
    private const val RATE_TENS = 14
    private const val TYPE_CONSTANT = 0
    private const val TYPE_VERBATIM = 1
    private const val TYPE_FIXED = 0b001000
    private const val MAX_PARAM = 14
    private const val MAX_WIDE_PARAM = 30
    private const val MIN_BLOCK_SIZE = 16
    private const val STREAMINFO_BYTES = 34
    private const val MAX_STREAMINFO_RATE = 655_350
}

/** Bits written most significant first, into bytes that grow as needed. */
internal class BitWriter(capacity: Int) {
    private var buffer = ByteArray(capacity.coerceAtLeast(16))
    private var length = 0
    private var pending = 0L
    private var pendingBits = 0

    /** The low [count] bits of [value] (at most 32). */
    fun bits(value: Long, count: Int) {
        if (count == 0) return
        require(count in 1..32)
        pending = (pending shl count) or (value and ((1L shl count) - 1))
        pendingBits += count
        while (pendingBits >= 8) {
            pendingBits -= 8
            put(((pending ushr pendingBits) and 0xFF).toInt())
        }
        pending = pending and ((1L shl pendingBits) - 1)
    }

    /** [value] as a two's-complement number of [count] bits. */
    fun signed(value: Int, count: Int) = bits(value.toLong(), count)

    /** [count] zero bits, as many as that is. */
    fun zeros(count: Int) {
        var left = count
        while (left >= 32) {
            bits(0, 32)
            left -= 32
        }
        if (left > 0) bits(0, left)
    }

    /** Zero bits up to the next whole byte. */
    fun align() {
        if (pendingBits > 0) bits(0, 8 - pendingBits)
    }

    /** A number in FLAC's UTF-8-like coding (up to 36 bits), as a frame's number is written. */
    fun utf8(value: Long) {
        require(value >= 0 && value < (1L shl 36))
        if (value < 0x80) {
            bits(value, 8)
            return
        }
        // Bytes after the first, each carrying 6 bits; the first carries what is left.
        var extra = 1
        while (value >= (1L shl (6 * extra + (6 - extra))) && extra < 6) extra++
        val lead = (0xFF00 shr (extra + 1)) and 0xFF
        bits(lead.toLong() or (value ushr (6 * extra)), 8)
        for (i in extra - 1 downTo 0) bits(0x80L or ((value ushr (6 * i)) and 0x3F), 8)
    }

    /** The whole bytes written so far. */
    fun toByteArray(): ByteArray = buffer.copyOf(length)

    private fun put(byte: Int) {
        if (length == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
        buffer[length++] = byte.toByte()
    }
}
