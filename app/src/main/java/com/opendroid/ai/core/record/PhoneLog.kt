package com.opendroid.ai.core.record

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The record of what the phone did: one sealed file, [FILE] in [dir] (the app's
 * `files/record`), with the entries as JSON inside.
 *
 * Every change goes through one lock and is written whole: to a file beside it first,
 * which then takes the record's place, so a write that is cut short leaves the last good
 * record. It keeps at most [MAX_ENTRIES] entries and none older than [MAX_AGE_MILLIS]: the
 * rest are dropped on every write and left out of every read ([retained]).
 *
 * A record that is damaged (it does not open under the key: the key is gone, the file was
 * changed, cut short or is not one, or what it holds is not a record) is moved aside under a
 * name of its own (`phone_log.sealed.bad.<millis>`, the last [MAX_SET_ASIDE] kept), and the
 * record starts empty. A record that only could not be opened this time (the Keystore did
 * not answer, the file could not be read) is not: it reads as empty for that call, nothing
 * is written over it, an entry put meanwhile waits in memory, and the next call tries again.
 * Only if it still cannot be opened after [STUCK_AFTER] tries in a row, with entries
 * waiting, is it moved aside the same way, once the new record is sealed and on the disk.
 * Each time the record is opened, the files set aside are tried again, and what opens is
 * brought back into the record. Nothing here throws to the caller, and an entry that cannot
 * be written is dropped with a line in the log that names no content.
 *
 * [history] is the one-time import of what the app already knew before the record came:
 * asked once, the first time the record is opened in this process, and told it is done
 * only after its entries are written. A run the import brings in that the record also
 * holds under its own id (a plan that ran after the update, before the record was first
 * opened) is kept once, as the record's own entry: the import's copy of it is dropped.
 */
class PhoneLog(
    private val dir: File,
    private val seal: RecordSeal,
    private val clock: () -> Long = System::currentTimeMillis,
    private val history: OneTimeImport = OneTimeImport.NONE
) {
    private val lock = Mutex()

    // What the file holds, once it has been read in this process. Null until then, and
    // while the file is there and could not be opened.
    private var held: List<PhoneLogEntry>? = null

    // Entries put while the file could not be opened, not on the disk yet, oldest first.
    private var waiting: List<PhoneLogEntry> = emptyList()

    // How many tries in a row the file could not be opened, though it was not damaged.
    private var notOpened = 0

    /**
     * Adds [entry], or puts it in the place of the entry with the same id, and of the
     * import's copy of the same run.
     */
    suspend fun put(entry: PhoneLogEntry) = work {
        val now = clock()
        val copy = history.copyOf(entry.id)
        val known = loaded(now)
        if (known == null) {
            // Nothing is written over a record that could not be opened this time: the entry waits.
            waiting = retained(waiting.filterNot { it.id == entry.id || it.id == copy } + entry.bounded(), now)
            if (notOpened >= STUCK_AFTER && store(waiting, overUnread = true)) {
                Log.w(TAG, "The record still could not be opened, so it is set aside and a new one started")
                waiting = emptyList()
                notOpened = 0
            }
            return@work
        }
        val all = known.filterNot { it.id == entry.id || it.id == copy } + entry.bounded()
        store(retained(all, now))
    }

    /** Every entry the record keeps now, oldest first. */
    suspend fun entries(): List<PhoneLogEntry> = work {
        val now = clock()
        val all = loaded(now) ?: return@work retained(waiting, now)
        val kept = retained(all, now)
        // What has aged out is dropped from the file too, not only from what is read.
        if (kept.size != all.size) store(kept) else held = kept
        kept
    }

    private suspend fun <T> work(block: suspend () -> T): T = lock.withLock { withContext(Dispatchers.IO) { block() } }

    /**
     * What the file holds, with the one-time import brought in on the first open, the
     * entries that waited brought in, and the files set aside that open again brought
     * back. Null while the file is there and could not be opened this time.
     */
    private suspend fun loaded(now: Long): List<PhoneLogEntry>? {
        held?.let { return it }
        val opened = read() ?: return null
        notOpened = 0
        val read = withEarlier(opened, now)
        held = read
        val imported = try {
            history.pending(now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The record's import did not run: ${e.javaClass.simpleName}")
            null
        } ?: return read
        // Nothing twice: not an entry already brought in, nor a copy of a run the record holds itself.
        val known = read.map { it.id }.toSet()
        val shadowed = known + known.mapNotNull(history::copyOf)
        val merged = read + imported.filterNot { it.id in shadowed }.map { it.bounded() }
        if (store(retained(merged, now))) history.done()
        return held ?: read
    }

    /**
     * What the file holds: nothing when it is not there, and null when it is there and
     * could not be opened this time. A damaged file ([damaged]) is set aside and read as
     * nothing: it is not guessed at, and not written over.
     */
    private fun read(): List<PhoneLogEntry>? {
        val file = File(dir, FILE)
        return when (val opened = open(file)) {
            is Opened.Entries -> opened.entries
            Opened.Damaged -> {
                Log.w(TAG, "The record could not be opened and is set aside")
                setAside(file)
                emptyList()
            }
            Opened.NotNow -> {
                notOpened++
                null
            }
        }
    }

    private sealed interface Opened {
        class Entries(val entries: List<PhoneLogEntry>) : Opened
        data object Damaged : Opened
        data object NotNow : Opened
    }

    private fun open(file: File): Opened = try {
        if (!file.exists()) {
            Opened.Entries(emptyList())
        } else {
            val plain = seal.open(file.readBytes())
            Opened.Entries(json.decodeFromString(Stored.serializer(), String(plain, Charsets.UTF_8)).entries)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Only what kind of failure it was: never anything of the file.
        if (damaged(e)) {
            Opened.Damaged
        } else {
            Log.w(TAG, "The record could not be opened this time: ${e.javaClass.simpleName}")
            Opened.NotNow
        }
    }

    /**
     * [read] with what waited in memory and what the files set aside hold, where they open
     * now, brought in: kept once each, the newer copy of an entry winning. Written when
     * anything was brought in; a file set aside is taken away once its entries are on the disk.
     */
    private fun withEarlier(read: List<PhoneLogEntry>, now: Long): List<PhoneLogEntry> {
        val back = setAsideFiles().mapNotNull { aside -> (open(aside) as? Opened.Entries)?.let { aside to it.entries } }
        if (back.isEmpty() && waiting.isEmpty()) return read
        val newer = (read + waiting).associateBy { it.id }
        val earlier = back.flatMap { it.second }.filterNot { it.id in newer }.distinctBy { it.id }
        val merged = retained(earlier + newer.values, now)
        if (!store(merged)) return read + waiting
        waiting = emptyList()
        back.forEach { (aside, _) -> if (!aside.delete()) Log.w(TAG, "A record set aside could not be taken away") }
        return merged
    }

    /** The files set aside, oldest first: under a name of their own, and the one name earlier builds used. */
    private fun setAsideFiles(): List<File> =
        dir.listFiles { candidate -> candidate.isFile && candidate.name.startsWith(FILE + BAD_SUFFIX) }
            ?.sortedBy { it.lastModified() }
            .orEmpty()

    /**
     * Moves [file] aside under a name of its own, so that no file set aside before is
     * written over. Past [MAX_SET_ASIDE] the oldest, which has not opened in all the
     * tries since, is let go. False when it could not be moved.
     */
    private fun setAside(file: File): Boolean {
        setAsideFiles().dropLast(MAX_SET_ASIDE - 1).forEach { it.delete() }
        val free = generateSequence(clock()) { it + 1 }.map { File(dir, "$FILE$BAD_SUFFIX.$it") }.first { !it.exists() }
        return try {
            Files.move(file.toPath(), free.toPath())
            true
        } catch (e: Exception) {
            Log.w(TAG, "The unreadable record could not be moved: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * Writes [entries] whole and keeps them as what the file holds. False when nothing could
     * be written. With [overUnread] the file there could not be opened: it is set aside first,
     * and only once the new record is sealed and on the disk, so a Keystore that does not
     * answer leaves everything as it is.
     */
    private fun store(entries: List<PhoneLogEntry>, overUnread: Boolean = false): Boolean {
        val tmp = File(dir, FILE + TMP_SUFFIX)
        return try {
            if (!dir.exists() && !dir.mkdirs()) throw IOException("No record directory")
            val sealed = seal.seal(json.encodeToString(Stored.serializer(), Stored(VERSION, entries)).toByteArray(Charsets.UTF_8))
            tmp.outputStream().use { out ->
                out.write(sealed)
                out.fd.sync()
            }
            val target = File(dir, FILE)
            if (overUnread && target.exists() && !setAside(target)) throw IOException("The unread record could not be set aside")
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            held = entries
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The record was not written: ${e.javaClass.simpleName}")
            tmp.delete()
            false
        }
    }

    @Serializable
    private data class Stored(val v: Int, val entries: List<PhoneLogEntry>)

    /**
     * What the app knew of what the phone did before the record came, put into it once.
     * [pending] gives the entries to bring in, or null once that is done; [done] is called
     * when they are written. [copyOf] is the id the import gives its own copy of the run
     * the record holds as [id] (null when it makes none), so the two are never both kept.
     */
    interface OneTimeImport {
        suspend fun pending(nowMillis: Long): List<PhoneLogEntry>?
        fun done()
        fun copyOf(id: String): String? = null

        companion object {
            val NONE: OneTimeImport = object : OneTimeImport {
                override suspend fun pending(nowMillis: Long): List<PhoneLogEntry>? = null
                override fun done() = Unit
            }
        }
    }

    companion object {
        const val DIR = "record"
        const val FILE = "phone_log.sealed"
        const val BAD_SUFFIX = ".bad"
        private const val TMP_SUFFIX = ".tmp"

        /** How many files set aside are kept, for a later try. */
        const val MAX_SET_ASIDE = 3

        /** How many tries in a row a record that is not damaged may fail to open before it is set aside. */
        const val STUCK_AFTER = 3
        private const val VERSION = 1
        private const val TAG = "PhoneLog"

        const val MAX_ENTRIES = 600
        const val MAX_AGE_MILLIS = 30L * 24 * 60 * 60 * 1000

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        /**
         * The entries the record keeps of [entries] at [nowMillis]: none that ended more
         * than [MAX_AGE_MILLIS] ago, and of the rest the newest [MAX_ENTRIES], oldest first.
         */
        /**
         * Whether [e], thrown opening the record, says the file is damaged for good: it fails
         * the seal's check (a changed or cut-short file, or one sealed under a key that is
         * gone, which the Keystore answers as a bad tag) or what it holds is not a record. A
         * Keystore that did not answer, or a file that could not be read, is not damage.
         */
        internal fun damaged(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(MAX_CAUSES).any {
            it is javax.crypto.AEADBadTagException || it is IllegalArgumentException
        }

        private const val MAX_CAUSES = 8

        fun retained(entries: List<PhoneLogEntry>, nowMillis: Long): List<PhoneLogEntry> =
            entries.filter { it.lastAt >= nowMillis - MAX_AGE_MILLIS }
                .sortedBy { it.lastAt }
                .takeLast(MAX_ENTRIES)
    }
}
