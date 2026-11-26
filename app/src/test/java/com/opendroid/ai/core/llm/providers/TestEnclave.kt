package com.opendroid.ai.core.llm.providers

import java.util.Base64

/**
 * Builds what an enclave would serve, for tests: an Intel TDX quote laid out byte for
 * byte as the specification describes it, and the attestation answer that carries it.
 * The quote is not signed, which is all the app's checks ask of it (see
 * [VeniceE2ee.modelKeyFromAttestation]).
 */
internal object TestEnclave {

    private const val TDX = 0x81
    const val SGX = 0x00

    /** A quote whose report data binds [keyHex] and [nonceHex] the way the live service does. */
    fun quote(
        keyHex: String,
        nonceHex: String,
        version: Int = 4,
        debug: Boolean = false,
        teeType: Int = TDX,
        bodyType: Int = 2
    ): ByteArray {
        val key = VeniceE2ee.unhex(if (keyHex.length == 128) "04$keyHex" else keyHex)
        return quoteWithReportData(
            VeniceE2ee.ethereumAddress(key) + ByteArray(12) + VeniceE2ee.unhex(nonceHex),
            version, debug, teeType, bodyType
        )
    }

    fun quoteWithReportData(
        reportData: ByteArray,
        version: Int = 4,
        debug: Boolean = false,
        teeType: Int = TDX,
        bodyType: Int = 2
    ): ByteArray {
        require(reportData.size == 64)
        val header = ByteArray(48)
        header[0] = version.toByte()          // version, little-endian
        header[2] = 2                         // attestation key type: ECDSA P-256
        header[4] = teeType.toByte()          // TEE type, little-endian
        for (i in 12 until 28) header[i] = 0x51 // QE vendor id, any value

        // TD report 1.0 is 584 bytes; 1.5 appends 64 more.
        val body = ByteArray(if (bodyType == 3) 648 else 584) { (it % 251).toByte() }
        for (i in 120 until 128) body[i] = 0  // TD attributes
        if (debug) body[120] = 0x01
        body[123] = 0x10                      // SEPT_VE_DISABLE, set on real guests; not a debug bit
        System.arraycopy(reportData, 0, body, 520, 64)

        val signature = ByteArray(4 + 64) { 0x33 }.also { it[0] = 64; it[1] = 0; it[2] = 0; it[3] = 0 }
        return when (version) {
            5 -> header + byteArrayOf(bodyType.toByte(), 0) + littleEndian32(body.size) + body + signature
            else -> header + body + signature
        }
    }

    fun hex(quote: ByteArray): String = VeniceE2ee.hex(quote)

    fun base64(quote: ByteArray): String = Base64.getEncoder().encodeToString(quote)

    /** The attestation answer for [model] and [nonce]; pass null to leave a field out. */
    fun attestation(
        model: String?,
        nonce: String?,
        keyHex: String?,
        quote: String?,
        verified: String = "true",
        keyField: String = "signing_key"
    ): String = buildList {
        add("\"verified\":$verified")
        nonce?.let { add("\"nonce\":\"$it\"") }
        model?.let { add("\"model\":\"$it\"") }
        keyHex?.let { add("\"$keyField\":\"$it\"") }
        quote?.let { add("\"intel_quote\":\"$it\"") }
        add("\"tee_provider\":\"test\"")
    }.joinToString(",", "{", "}")

    private fun littleEndian32(value: Int): ByteArray =
        byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())
}
