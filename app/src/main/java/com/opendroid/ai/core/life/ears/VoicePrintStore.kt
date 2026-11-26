package com.opendroid.ai.core.life.ears

import android.content.Context
import android.util.Log
import com.opendroid.ai.core.security.AndroidKeyStoreAeadCipher
import com.opendroid.ai.core.security.SecretAeadCipher
import com.opendroid.ai.core.security.SecretEnvelope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * His voiceprint ([VoicePrint]), sealed with a key that stays in the phone's Keystore, in
 * the app's no-backup storage: one file, and nothing else of his enrolment (no take, no
 * sound, no transcript). A file that cannot be opened reads as no print, and he enrols
 * again.
 */
@Singleton
class VoicePrintStore internal constructor(
    private val directory: () -> File,
    private val cipher: SecretAeadCipher,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        { File(context.noBackupFilesDir, DIRECTORY) },
        AndroidKeyStoreAeadCipher(KEY_ALIAS),
    )

    private val lock = Mutex()
    @Volatile private var held: VoicePrint? = null
    @Volatile private var read = false

    private val file: File get() = File(directory(), FILE)

    /** His print, or null when none is enrolled (or it cannot be opened now). */
    suspend fun get(): VoicePrint? = work { readLocked() }

    /** The print as last read or saved, without touching the disk; null before the first read. */
    fun cached(): VoicePrint? = held

    /** Keeps [print] as his, in place of any before. */
    suspend fun save(print: VoicePrint): Boolean = work { saveLocked(print) }

    // Called under the lock.
    private fun saveLocked(print: VoicePrint): Boolean =
        try {
            val folder = directory()
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
            val plain = JSON.encodeToString(Sealed.serializer(), Sealed(print.modelId, print.takes, print.threshold, encode(print.vector), print.usual?.let { sealUsual(it) }))
            val sealed = SecretEnvelope.encode(cipher.encrypt(plain.toByteArray(Charsets.UTF_8), AAD))
            val draft = File(folder, "$FILE.tmp")
            try {
                FileOutputStream(draft).use { out ->
                    out.write(sealed.toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                if (!draft.renameTo(file)) throw IOException("The file could not be put in place")
            } finally {
                draft.delete()
            }
            held = print
            read = true
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "His voiceprint could not be kept: ${e.javaClass.simpleName}")
            false
        }

    /** Forgets his voice. */
    suspend fun forget() = work {
        held = null
        read = true
        if (file.exists() && !file.delete()) throw IOException("His voiceprint could not be removed")
    }

    private suspend fun <T> work(block: () -> T): T = lock.withLock { withContext(Dispatchers.IO) { block() } }

    private fun readLocked(): VoicePrint? {
        if (read) return held
        val target = file
        val print = try {
            if (!target.isFile) null else {
                val envelope = SecretEnvelope.decode(target.readText().trim()) ?: throw IOException("Not a sealed file")
                val plain = cipher.decrypt(envelope.iv, envelope.ciphertext, AAD)
                val s = JSON.decodeFromString(Sealed.serializer(), String(plain, Charsets.UTF_8))
                VoicePrint(s.model, decode(s.vector), s.takes, s.threshold, s.usual?.let { openUsual(it) })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "His voiceprint could not be read: ${e.javaClass.simpleName}")
            return null
        }
        held = print
        read = true
        return print
    }

    /**
     * Keeps how he usually sounds with his print, as the ears learned it. Nothing is kept
     * when no print is (or a print of another model is): the usual belongs to the print. With
     * [of], the print the ears learned it with, nothing is kept either when the print kept now
     * is another (he enrolled again). The read and the save are one step under the lock, so
     * that "Forget my voice" or a new enrolment that comes in between is never undone.
     */
    suspend fun keepUsual(modelId: String, usual: SoundUsual, of: VoicePrint? = null): Boolean = work {
        val print = readLocked() ?: return@work false
        if (print.modelId != modelId) return@work false
        if (of != null && (of.modelId != print.modelId || !of.vector.contentEquals(print.vector))) return@work false
        saveLocked(print.withUsual(usual.copy()))
    }

    @Serializable
    private data class Sealed(
        val model: String,
        val takes: Int,
        val threshold: Float,
        val vector: String,
        val usual: Usual? = null,
    )

    @Serializable
    private data class Usual(
        val level: Float,
        val pitch: Float? = null,
        val spread: Float? = null,
        val bright: Float? = null,
        val rates: Map<String, Float> = emptyMap(),
        val learned: Int,
    )

    private fun sealUsual(u: SoundUsual): Usual? =
        if (u.learned == 0) null else Usual(u.levelDb, u.pitchSemitones, u.pitchSpread, u.brightnessDb, u.rates(), u.learned)

    private fun openUsual(u: Usual): SoundUsual = SoundUsual(u.level, u.pitch, u.spread, u.bright, u.rates, u.learned)

    companion object {
        private const val TAG = "VoicePrintStore"
        private const val DIRECTORY = "ears"
        private const val FILE = "voiceprint.sealed"
        private const val KEY_ALIAS = "opendroid.persona_voiceprint.aes_gcm.v1"
        private val AAD = "persona-voiceprint".toByteArray(Charsets.UTF_8)
        private val JSON = Json { ignoreUnknownKeys = true }

        internal fun encode(v: FloatArray): String {
            val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (x in v) b.putFloat(x)
            return Base64.getEncoder().encodeToString(b.array())
        }

        internal fun decode(s: String): FloatArray {
            val b = ByteBuffer.wrap(Base64.getDecoder().decode(s)).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(b.remaining() / 4) { b.getFloat() }
        }
    }
}
