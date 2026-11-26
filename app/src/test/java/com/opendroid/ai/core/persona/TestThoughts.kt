package com.opendroid.ai.core.persona

import com.opendroid.ai.core.security.EncryptedSecret
import com.opendroid.ai.core.security.SecretAeadCipher
import com.opendroid.ai.core.security.SecretKeyUnavailableException
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Stands in for the phone's Keystore in tests: real AES-GCM under a key held in memory,
 * so a file written with it is unreadable text and a changed file fails to open. With
 * [lost] set the key is gone, as it is after the Keystore entry was removed. With
 * [failingReads] above zero the Keystore does not answer that many times when it is
 * asked to open something, and works again afterwards; with [noReads] it opens nothing
 * while it still seals.
 */
internal class TestThoughtsCipher(keyByte: Int = 7) : SecretAeadCipher {
    private val key = SecretKeySpec(ByteArray(32) { (it + keyByte).toByte() }, "AES")
    private val random = SecureRandom()
    var lost = false
    var failingReads = 0
    var noReads = false

    override fun encrypt(plaintext: ByteArray, aad: ByteArray): EncryptedSecret {
        if (lost) throw SecretKeyUnavailableException()
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return EncryptedSecret(iv, cipher.doFinal(plaintext))
    }

    override fun decrypt(iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        if (lost || noReads) throw SecretKeyUnavailableException()
        if (failingReads > 0) {
            failingReads--
            throw SecretKeyUnavailableException()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    override fun resetForReentry() = Unit
}

/** Her thoughts kept under [directory], sealed with a key that lives in the test and not in a Keystore. */
internal fun testThoughts(directory: File, cipher: SecretAeadCipher = TestThoughtsCipher()): PersonaThoughts =
    PersonaThoughts({ directory }, cipher)
