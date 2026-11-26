package com.opendroid.ai.core.llm

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her stream id for the day: what her calls to her brain carry as `prompt_cache_key`
 * (CONTINUOUS_PLAN §2.4). A host that caches prompts sends calls with the same key to the
 * same cache, so the long start of her prompt that every call of hers shares (her card,
 * the app's rules, her notebook) is read from the cache and not paid for again.
 *
 * One id a day, from her local date: a day of hers is one stream. The id is a hash of the
 * date and a random seed made once on this phone, so it says nothing about him, her or the
 * phone, and nobody can work it out from the date alone. The seed is 16 random bytes kept
 * in her own folder of the app's storage; it is not a secret and holds nothing of anyone's.
 * When it cannot be read or written, a seed made for this run is used: her calls still
 * share a key until the app starts again.
 */
@Singleton
class HerStreamId internal constructor(
    private val seedFile: () -> File?,
    private val zone: () -> ZoneId,
    private val random: SecureRandom = SecureRandom()
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        { File(File(context.filesDir, DIRECTORY), FILE) },
        ZoneId::systemDefault
    )

    private val lock = Any()
    private var seed: String? = null

    /** Her stream id for the day [nowMillis] falls on, where she is. */
    fun at(nowMillis: Long): String = forDay(seed(), Instant.ofEpochMilli(nowMillis).atZone(zone()).toLocalDate())

    private fun seed(): String = synchronized(lock) {
        seed ?: (read() ?: made()).also { seed = it }
    }

    private fun read(): String? = try {
        seedFile()?.takeIf { it.isFile }?.readText()?.trim()?.takeIf { SEED.matches(it) }
    } catch (e: IOException) {
        Log.w(TAG, "Her stream seed could not be read: ${e.javaClass.simpleName}")
        null
    }

    private fun made(): String {
        val fresh = ByteArray(SEED_BYTES).also(random::nextBytes).toHex()
        val target = seedFile() ?: return fresh
        try {
            val folder = target.parentFile ?: throw IOException("No directory")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
            val draft = File(folder, target.name + ".tmp")
            try {
                FileOutputStream(draft).use { out ->
                    out.write(fresh.toByteArray(Charsets.US_ASCII))
                    out.fd.sync()
                }
                if (!draft.renameTo(target)) throw IOException("The seed could not be put in place")
            } finally {
                draft.delete()
            }
        } catch (e: IOException) {
            // Her calls still share a key for the rest of this run.
            Log.w(TAG, "Her stream seed could not be kept: ${e.javaClass.simpleName}")
        }
        return fresh
    }

    companion object {
        private const val TAG = "HerStreamId"
        private const val DIRECTORY = "persona"
        private const val FILE = "stream_seed"
        private const val SEED_BYTES = 16
        private val SEED = Regex("[0-9a-f]{32}")

        /** How many hex digits of the hash the id keeps: 96 bits, more than enough to never meet another. */
        private const val ID_HEX_CHARS = 24

        /** A stream id that lives only as long as this run: for a provider made without the app around it. */
        fun forThisRun(zone: () -> ZoneId = ZoneId::systemDefault): HerStreamId = HerStreamId({ null }, zone)

        /** The id of [day] under [seed]: "her-" and 24 hex digits. */
        internal fun forDay(seed: String, day: LocalDate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest("$seed|$day".toByteArray(Charsets.UTF_8))
            return "her-" + digest.toHex().take(ID_HEX_CHARS)
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
