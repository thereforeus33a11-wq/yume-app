package com.opendroid.ai.core.llm.providers

import java.io.IOException
import java.util.Base64

/**
 * The two fields of an Intel TDX quote this app reads, cut out of the quote by position.
 *
 * A quote is the statement a hardware enclave makes about itself. Its layout is fixed by
 * Intel's "TDX DCAP Quoting Library API" document: a 48-byte header, then the report
 * body. Version 4 puts the body right after the header; version 5 puts a 6-byte
 * type-and-size prefix in front of it. In both, the body starts with the same 584 bytes:
 *
 *     offset 120, 8 bytes   TD attributes; the low byte is the "under debug" group
 *     offset 520, 64 bytes  report data, chosen by the software inside the enclave
 *
 * Nothing here verifies the quote's signature: this only reads what the quote says.
 */
internal class TdxQuote private constructor(
    val version: Int,
    private val tdAttributes: ByteArray,
    val reportData: ByteArray
) {
    /**
     * True when any "TD under debug" bit is set. Such an enclave can be looked into by
     * the machine that hosts it, so nothing may be encrypted to a key from one. Intel
     * reserves the whole low byte for this group and says any bit set means untrusted.
     */
    val isDebug: Boolean get() = tdAttributes[0].toInt() != 0

    companion object {
        private const val HEADER_BYTES = 48
        private const val V5_BODY_PREFIX_BYTES = 6
        private const val TD_REPORT_BYTES = 584
        private const val TD_ATTRIBUTES_OFFSET = 120
        private const val TD_ATTRIBUTES_BYTES = 8
        private const val REPORT_DATA_OFFSET = 520
        const val REPORT_DATA_BYTES = 64

        private const val TEE_TYPE_TDX = 0x81L
        private const val V5_BODY_TDX_1_0 = 2
        private const val V5_BODY_TDX_1_5 = 3

        /** Reads a quote given as hex or as base64, the two forms it is served in. */
        fun parse(encoded: String): TdxQuote {
            val text = encoded.filterNot(Char::isWhitespace).removePrefix("0x")
            if (text.isEmpty()) throw IOException("Hardware quote is empty")
            val isHex = text.length % 2 == 0 && text.all { Character.digit(it, 16) >= 0 }
            val bytes = if (isHex) {
                VeniceE2ee.unhex(text)
            } else {
                try {
                    Base64.getDecoder().decode(text.replace('-', '+').replace('_', '/'))
                } catch (e: IllegalArgumentException) {
                    throw IOException("Hardware quote is neither hex nor base64")
                }
            }
            return parse(bytes)
        }

        fun parse(quote: ByteArray): TdxQuote {
            if (quote.size < HEADER_BYTES) throw IOException("Hardware quote is too short")
            val version = uint16(quote, 0)
            val teeType = uint32(quote, 4)
            if (teeType != TEE_TYPE_TDX) throw IOException("Hardware quote is not a TDX quote")
            val bodyStart = when (version) {
                4 -> HEADER_BYTES
                5 -> {
                    if (quote.size < HEADER_BYTES + V5_BODY_PREFIX_BYTES) throw IOException("Hardware quote is too short")
                    val bodyType = uint16(quote, HEADER_BYTES)
                    val bodySize = uint32(quote, HEADER_BYTES + 2)
                    if (bodyType != V5_BODY_TDX_1_0 && bodyType != V5_BODY_TDX_1_5) {
                        throw IOException("Hardware quote is not a TDX quote")
                    }
                    if (bodySize < TD_REPORT_BYTES) throw IOException("Hardware quote body is too short")
                    HEADER_BYTES + V5_BODY_PREFIX_BYTES
                }
                else -> throw IOException("Hardware quote version is not supported")
            }
            if (quote.size < bodyStart + TD_REPORT_BYTES) throw IOException("Hardware quote is too short")
            return TdxQuote(
                version = version,
                tdAttributes = quote.copyOfRange(
                    bodyStart + TD_ATTRIBUTES_OFFSET,
                    bodyStart + TD_ATTRIBUTES_OFFSET + TD_ATTRIBUTES_BYTES
                ),
                reportData = quote.copyOfRange(
                    bodyStart + REPORT_DATA_OFFSET,
                    bodyStart + REPORT_DATA_OFFSET + REPORT_DATA_BYTES
                )
            )
        }

        // Quote fields are little-endian.
        private fun uint16(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

        private fun uint32(bytes: ByteArray, offset: Int): Long =
            uint16(bytes, offset).toLong() or (uint16(bytes, offset + 2).toLong() shl 16)
    }
}

/**
 * Keccak-256, the hash Ethereum addresses are made with. It is not SHA3-256: the two
 * differ in one padding byte, and Android offers neither under this name.
 */
internal object Keccak256 {
    private const val RATE_BYTES = 136
    private const val KECCAK_PADDING: Byte = 0x01

    private val ROUND_CONSTANTS = longArrayOf(
        0x0000000000000001L, 0x0000000000008082L, 0x800000000000808aUL.toLong(), 0x8000000080008000UL.toLong(),
        0x000000000000808bL, 0x0000000080000001L, 0x8000000080008081UL.toLong(), 0x8000000000008009UL.toLong(),
        0x000000000000008aL, 0x0000000000000088L, 0x0000000080008009L, 0x000000008000000aL,
        0x000000008000808bL, 0x800000000000008bUL.toLong(), 0x8000000000008089UL.toLong(), 0x8000000000008003UL.toLong(),
        0x8000000000008002UL.toLong(), 0x8000000000000080UL.toLong(), 0x000000000000800aL, 0x800000008000000aUL.toLong(),
        0x8000000080008081UL.toLong(), 0x8000000000008080UL.toLong(), 0x0000000080000001L, 0x8000000080008008UL.toLong()
    )
    private val ROTATIONS = intArrayOf(1, 3, 6, 10, 15, 21, 28, 36, 45, 55, 2, 14, 27, 41, 56, 8, 25, 43, 62, 18, 39, 61, 20, 44)
    private val LANE_ORDER = intArrayOf(10, 7, 11, 17, 18, 3, 5, 16, 8, 21, 24, 4, 15, 23, 19, 13, 12, 2, 20, 14, 22, 9, 6, 1)

    fun digest(input: ByteArray): ByteArray = sponge(input, KECCAK_PADDING)

    /**
     * The hash with [paddingStart] as the first padding byte. Keccak uses 0x01 and SHA-3
     * uses 0x06; everything else is shared, which lets a test check this code against
     * the platform's own SHA3-256.
     */
    internal fun sponge(input: ByteArray, paddingStart: Byte): ByteArray {
        val state = LongArray(25)
        var offset = 0
        while (input.size - offset >= RATE_BYTES) {
            for (i in 0 until RATE_BYTES) xorByte(state, i, input[offset + i])
            permute(state)
            offset += RATE_BYTES
        }
        val rest = input.size - offset
        for (i in 0 until rest) xorByte(state, i, input[offset + i])
        xorByte(state, rest, paddingStart)
        xorByte(state, RATE_BYTES - 1, 0x80.toByte())
        permute(state)
        return ByteArray(32) { i -> (state[i / 8] ushr (8 * (i % 8))).toByte() }
    }

    private fun xorByte(state: LongArray, position: Int, value: Byte) {
        state[position / 8] = state[position / 8] xor ((value.toLong() and 0xff) shl (8 * (position % 8)))
    }

    private fun permute(state: LongArray) {
        val column = LongArray(5)
        for (round in 0 until 24) {
            for (x in 0 until 5) {
                column[x] = state[x] xor state[x + 5] xor state[x + 10] xor state[x + 15] xor state[x + 20]
            }
            for (x in 0 until 5) {
                val mix = column[(x + 4) % 5] xor java.lang.Long.rotateLeft(column[(x + 1) % 5], 1)
                for (y in 0 until 25 step 5) state[y + x] = state[y + x] xor mix
            }
            var carried = state[1]
            for (i in 0 until 24) {
                val lane = LANE_ORDER[i]
                val next = state[lane]
                state[lane] = java.lang.Long.rotateLeft(carried, ROTATIONS[i])
                carried = next
            }
            for (y in 0 until 25 step 5) {
                for (x in 0 until 5) column[x] = state[y + x]
                for (x in 0 until 5) {
                    state[y + x] = column[x] xor (column[(x + 1) % 5].inv() and column[(x + 2) % 5])
                }
            }
            state[0] = state[0] xor ROUND_CONSTANTS[round]
        }
    }
}
