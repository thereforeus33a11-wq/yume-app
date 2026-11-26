package com.opendroid.ai.core.download

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The app's one SHA-256 of a downloaded file, read in pieces so a model of gigabytes is never
 * held in memory: the check of the on-device models (StreamingSha256FileHashVerifier) and of
 * her ears' models (EarsModelInstaller).
 */
object Sha256 {

    /** The SHA-256 of [file], in lowercase hex. [keepGoing] false stops it with an IOException. */
    fun of(file: File, keepGoing: () -> Boolean = { true }): String = file.inputStream().use { of(it, keepGoing) }

    /** The SHA-256 of what [input] holds, in lowercase hex; the caller closes it. */
    fun of(input: InputStream, keepGoing: () -> Boolean = { true }): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 16)
        while (true) {
            if (!keepGoing()) throw IOException("stopped")
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return hex(digest.digest())
    }

    /** [bytes] in lowercase hex. */
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
