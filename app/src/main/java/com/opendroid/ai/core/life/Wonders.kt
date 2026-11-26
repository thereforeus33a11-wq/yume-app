package com.opendroid.ai.core.life

import android.content.Context
import android.util.Log
import com.opendroid.ai.core.persona.PersonaPrompts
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her curiosity: the questions she wrote down with `wonder:` and has not looked into yet.
 * At most [MAX] are open; past that the oldest moves to her archive of wonders ([archived]),
 * where her recall reaches it: nothing of hers is deleted. She closes one with
 * `wonder: <the same words> | gone`. Her moments show the list with how old each is, so
 * there is always something for her to be curious about without anyone prompting her.
 *
 * They are hers, like her thoughts: one file in the app's own storage, sealed with a key
 * that stays in the phone's Keystore. No log line, screen or notification carries what
 * they say; the status card is told how many there are. A file that cannot be opened now
 * reads as empty and is not written over until it opens again.
 */
@Singleton
class Wonders internal constructor(
    private val directory: () -> File,
    private val cipher: SecretAeadCipher
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        { File(context.filesDir, DIRECTORY) },
        AndroidKeyStoreAeadCipher(KEY_ALIAS)
    )

    /** One question of hers, and when she wrote it. */
    data class Wonder(val text: String, val atMillis: Long)

    /** A `wonder:` line, read: a question to add, or one she lets go. */
    sealed class Line {
        abstract val text: String

        data class Add(override val text: String) : Line()

        data class Gone(override val text: String) : Line()
    }

    private val lock = Mutex()
    private var held: List<Wonder>? = null
    private var heldArchive: List<Wonder>? = null

    private val file: File get() = File(directory(), FILE)
    private val archiveFile: File get() = File(directory(), ARCHIVE_FILE)

    /** Her wonders that moved to her archive past [MAX], oldest first. Empty when the file cannot be opened now. */
    suspend fun archived(): List<Wonder> = work { readArchive().orEmpty() }

    /** Her open wonders, oldest first. Empty when the file cannot be opened now. */
    suspend fun open(): List<Wonder> = work { read().orEmpty() }

    /** How many are open. Nothing of what they say. */
    suspend fun count(): Int = open().size

    /**
     * Applies her `wonder:` lines, in order: an [Line.Add] adds the question (one she
     * has already is not added twice, it keeps its age), a [Line.Gone] closes the open
     * one with the same words. Returns false when the file could not be read or written.
     */
    suspend fun apply(lines: List<Line>, atMillis: Long = System.currentTimeMillis()): Boolean = work {
        val current = read() ?: return@work false
        var all = current
        val moved = ArrayList<Wonder>()
        for (line in lines) {
            all = when (line) {
                is Line.Add -> if (all.any { same(it.text, line.text) }) all else {
                    val more = all + Wonder(line.text, atMillis)
                    // Past the most that are open, the oldest moves to her archive: none is let go of.
                    moved += more.dropLast(MAX)
                    more.takeLast(MAX)
                }
                is Line.Gone -> {
                    val match = closest(all, line.text)
                    if (match == null) all else all - match
                }
            }
        }
        if (all == current) return@work true
        // Into her archive first, and only then off her list: a wonder that could not be put away stays where it was.
        if (moved.isNotEmpty()) {
            val archive = readArchive() ?: return@work false
            val kept = archive + moved
            if (!write(kept, archiveFile, ARCHIVE_AAD)) return@work false
            heldArchive = kept
        }
        if (!write(all)) return@work false
        held = all
        true
    }

    /** Deletes them all, her archive of them too: his own Empty on her card screen. */
    suspend fun wipe() = work {
        held = emptyList()
        heldArchive = emptyList()
        if (file.exists() && !file.delete()) throw IOException("Her wonders could not be removed")
        if (archiveFile.exists() && !archiveFile.delete()) throw IOException("Her archive of wonders could not be removed")
    }

    private suspend fun <T> work(block: () -> T): T = lock.withLock { withContext(Dispatchers.IO) { block() } }

    private fun read(): List<Wonder>? {
        held?.let { return it }
        return readSealed(file, AAD)?.also { held = it }
    }

    private fun readArchive(): List<Wonder>? {
        heldArchive?.let { return it }
        return readSealed(archiveFile, ARCHIVE_AAD)?.also { heldArchive = it }
    }

    private fun readSealed(target: File, aad: ByteArray): List<Wonder>? = try {
        if (!target.isFile) emptyList() else {
            val envelope = SecretEnvelope.decode(target.readText().trim()) ?: throw IOException("Not a sealed file")
            val plain = cipher.decrypt(envelope.iv, envelope.ciphertext, aad)
            JSON.decodeFromString(ListSerializer(Entry.serializer()), String(plain, Charsets.UTF_8)).map { Wonder(it.text, it.at) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Her wonders could not be read this time: ${e.javaClass.simpleName}")
        null
    }

    private fun write(all: List<Wonder>, target: File = file, aad: ByteArray = AAD): Boolean = try {
        val folder = target.parentFile ?: throw IOException("No directory")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
        val plain = JSON.encodeToString(ListSerializer(Entry.serializer()), all.map { Entry(it.atMillis, it.text) })
        val sealed = SecretEnvelope.encode(cipher.encrypt(plain.toByteArray(Charsets.UTF_8), aad))
        val draft = File(folder, "${target.name}.tmp")
        try {
            FileOutputStream(draft).use { out ->
                out.write(sealed.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!draft.renameTo(target)) throw IOException("The file could not be put in place")
        } finally {
            draft.delete()
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Her wonders could not be written: ${e.javaClass.simpleName}")
        false
    }

    @Serializable
    private data class Entry(val at: Long, val text: String)

    companion object {
        private const val TAG = "Wonders"
        private const val DIRECTORY = "persona"
        private const val FILE = "wonders.sealed"
        private const val ARCHIVE_FILE = "wonders_archive.sealed"
        private const val KEY_ALIAS = "opendroid.persona_wonders.aes_gcm.v1"
        private val AAD = "persona-wonders".toByteArray(Charsets.UTF_8)
        private val ARCHIVE_AAD = "persona-wonders-archive".toByteArray(Charsets.UTF_8)
        private val JSON = Json { ignoreUnknownKeys = true }

        /** The mark of the line. */
        const val MARK = "wonder:"

        /** How many wonders are open. Past it the oldest moves to her archive ([archived]). */
        const val MAX = 12

        /** How many `wonder:` lines a moment may write. */
        const val PER_MOMENT = 2

        /** The longest question kept. */
        const val MAX_CHARS = 200

        private const val GONE = "gone"
        private val CONTROL = Regex("""[\u0000-\u001F\u007F]""")

        /**
         * Reads what follows the mark: `<a question>` or `<the same words> | gone`. Null
         * when there is no question in it.
         */
        fun parse(rest: String): Line? {
            val flat = CONTROL.replace(rest, " ").replace(Regex("""\s+"""), " ").trim()
            val bar = flat.lastIndexOf('|')
            if (bar >= 0 && flat.substring(bar + 1).trim().trimEnd('.').equals(GONE, ignoreCase = true)) {
                val words = text(flat.substring(0, bar)) ?: return null
                return Line.Gone(words)
            }
            return text(flat)?.let { Line.Add(it) }
        }

        private fun text(raw: String): String? {
            val words = raw.replace("===", "= = =").trim().trim('"', '“', '”', '「', '」').trim()
            if (words.none { it.isLetterOrDigit() }) return null
            return if (words.length <= MAX_CHARS) words else words.take(MAX_CHARS - 1).trimEnd() + "…"
        }

        private fun normal(text: String): String =
            text.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

        private fun same(a: String, b: String): Boolean = normal(a) == normal(b)

        /**
         * The open wonder she means by [words]: the one with the same words, else the one
         * that shares most of its words with them, at least four in five of the shorter's.
         */
        internal fun closest(open: List<Wonder>, words: String): Wonder? {
            open.firstOrNull { same(it.text, words) }?.let { return it }
            val asked = normal(words).split(' ').filter { it.isNotEmpty() }.toSet()
            if (asked.isEmpty()) return null
            return open.map { wonder ->
                val have = normal(wonder.text).split(' ').filter { it.isNotEmpty() }.toSet()
                val shared = (asked intersect have).size
                wonder to shared * 100 / minOf(asked.size, have.size).coerceAtLeast(1)
            }.filter { it.second >= 80 }.maxByOrNull { it.second }?.first
        }

        /**
         * The line of "about this moment" that lists them, or null when there are none:
         * things you wondered about, still on your list: "…" (yesterday), "…" (5 h ago).
         */
        fun momentLine(open: List<Wonder>, nowMillis: Long): String? {
            if (open.isEmpty()) return null
            return "- things you wondered about, still on your list: " +
                open.joinToString(", ") { "\"${it.text}\" (${PersonaPrompts.age(nowMillis - it.atMillis)})" } + "."
        }
    }
}
