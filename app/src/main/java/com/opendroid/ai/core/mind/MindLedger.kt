package com.opendroid.ai.core.mind

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
 * What her beats cost, so that the governor can hold her to his two budgets across restarts:
 * talk (WITH HIM beats, his key, never in her own-time ledger: I10) and her own time (NEAR and
 * ALONE beats). One small JSON file in the app's storage, with times, kinds, token counts and
 * dollars only: never a word of anyone's (I8). Beats older than two days are pruned.
 *
 * What is in memory is the ledger: a beat is counted the moment it is recorded, on the caller's
 * thread, with no file in the way. The file is written off that thread, in [writes], a while
 * after the beats that changed it ([WRITE_AFTER_MILLIS], one write for all of them) and when her
 * mind stops ([flushSoon]); it is read once, off her mind's loop ([open]). A file that cannot be
 * read counts as no spend for the time being and is not written over; the beats of this run are
 * still counted in memory.
 */
@Singleton
class MindLedger internal constructor(
    private val file: () -> File?,
    private val clock: () -> Long,
    /** Where the file is written, never on the thread that records a beat; null keeps the ledger in memory only. */
    private val writes: CoroutineScope?,
    private val writeAfterMillis: Long = WRITE_AFTER_MILLIS
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        { File(File(context.filesDir, DIRECTORY), FILE) },
        System::currentTimeMillis,
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    /** A ledger in memory only, for a mind made without the app around it. */
    constructor(clock: () -> Long) : this({ null }, clock, null)

    @Serializable
    data class Beat(
        val at: Long,
        /** A beat of her own time (NEAR or ALONE), not of talk. */
        val own: Boolean,
        val usd: Double,
        val promptTokens: Int? = null,
        val cachedTokens: Int? = null,
        val completionTokens: Int? = null
    )

    private val lock = Any()
    private val writeLock = Any()
    private var held: MutableList<Beat>? = null
    private var unreadable = false

    /** Beats recorded since the file was last written. */
    private var dirty = false

    /** A write is already on its way. */
    private var writeDue = false

    /** Counts [beat] now; the file follows a while later, off this thread. */
    fun record(beat: Beat) {
        val schedule = synchronized(lock) {
            val all = read()
            all += beat
            val pruned = all.filter { it.at > beat.at - KEEP_MILLIS }.sortedBy { it.at }
            all.clear()
            all += pruned
            dirty = true
            val due = writes != null && !unreadable && !writeDue
            if (due) writeDue = true
            due
        }
        if (schedule) {
            writes?.launch {
                delay(writeAfterMillis)
                writeNow()
            }
        }
    }

    /** Reads the file once, on the IO threads, so that her mind's first sums do not wait on it. */
    suspend fun open() {
        if (file() == null) return
        withContext(Dispatchers.IO) { synchronized(lock) { read() } }
    }

    /** Writes what the file does not hold yet, now, off the caller's thread: her mind is stopping. */
    fun flushSoon() {
        writes?.launch { writeNow() }
    }

    private fun writeNow() {
        // One write at a time, each of the newest beats: an older picture never lands after a newer one.
        synchronized(writeLock) {
            val snapshot = synchronized(lock) {
                writeDue = false
                if (!dirty || unreadable) return
                dirty = false
                read().toList()
            }
            write(snapshot)
        }
    }

    /** Dollars spent on [own] beats (or talk) in the 24 hours before [now]. */
    fun spentUsd(own: Boolean, now: Long = clock()): Double = synchronized(lock) {
        read().filter { it.own == own && inDay(it, now) }.sumOf { it.usd }
    }

    /** How many [own] beats are in the last 24 hours: the beats whose dollars [spentUsd] sums. */
    fun beats(own: Boolean, now: Long = clock()): Int = synchronized(lock) {
        read().count { it.own == own && inDay(it, now) }
    }

    /** When the spend on [own] beats falls back under [cap], or [now] when it is under. */
    fun roomAgainAt(own: Boolean, cap: Double, now: Long = clock()): Long = synchronized(lock) {
        val day = read().filter { it.own == own && inDay(it, now) }.sortedBy { it.at }
        var spent = day.sumOf { it.usd }
        if (spent < cap) return now
        for (beat in day) {
            spent -= beat.usd
            if (spent < cap) return beat.at + DAY_MILLIS
        }
        now + DAY_MILLIS
    }

    /** What the host said of its cache over the last [beats] beats that said. */
    fun cacheStats(beats: Int = CACHE_WINDOW): Governor.CacheStats = synchronized(lock) {
        val said = read().filter { it.cachedTokens != null && it.promptTokens != null }.takeLast(beats)
        Governor.CacheStats(said.size, said.sumOf { it.promptTokens!!.toLong() }, said.sumOf { it.cachedTokens!!.toLong() })
    }

    private fun inDay(beat: Beat, now: Long) = beat.at > now - DAY_MILLIS && beat.at <= now

    private fun read(): MutableList<Beat> {
        held?.let { return it }
        val target = file()
        val read = try {
            if (target == null || !target.isFile) mutableListOf() else JSON.decodeFromString(ListSerializer(Beat.serializer()), target.readText()).toMutableList()
        } catch (e: Exception) {
            Log.w(TAG, "The ledger of her beats could not be read: ${e.javaClass.simpleName}")
            unreadable = true
            mutableListOf()
        }
        held = read
        return read
    }

    private fun write(all: List<Beat>) {
        val target = file() ?: return
        try {
            val folder = target.parentFile ?: throw IOException("No directory")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
            val draft = File(folder, target.name + ".tmp")
            try {
                FileOutputStream(draft).use { out ->
                    out.write(JSON.encodeToString(ListSerializer(Beat.serializer()), all).toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                if (!draft.renameTo(target)) throw IOException("The ledger could not be put in place")
            } finally {
                draft.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "The ledger of her beats could not be written: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "MindLedger"
        private const val DIRECTORY = "persona"
        private const val FILE = "mind_ledger.json"
        private val JSON = Json { ignoreUnknownKeys = true }
        const val DAY_MILLIS = 24 * 60 * 60_000L
        const val KEEP_MILLIS = 2 * DAY_MILLIS
        const val CACHE_WINDOW = 20

        /** The file is written this long after the first beat it does not hold yet. */
        const val WRITE_AFTER_MILLIS = 30_000L

        /**
         * The status card's line of what talk with her cost in the last 24 hours ([spentUsd] of
         * talk, the sum her governor holds against his cap [capUsd]): "Talk with her in 24 h:
         * about $0.84 of your $3.00 a day." Once it is spent, by the governor's own rule, what
         * that does to her is said too. Dollars only.
         */
        /**
         * The status card's line of her own time in the last 24 hours, off this ledger: her [beats]
         * of her own time and their dollars ([spentUsd], the sum her governor holds against his
         * own-time cap [capUsd]): "Beats of her own time in 24 h: 96, about $0.41 of her $2.00 a
         * day." [slowed] is whether her governor slows her for it now (her running mind's own
         * decision, which eases only under nine tenths of the cap; without a running mind, the
         * spend at or past the cap). Null while there were none. Counts and dollars only.
         */
        fun ownLine(beats: Int, spentUsd: Double, capUsd: Double, slowed: Boolean): String? {
            if (beats <= 0 && spentUsd <= 0.0) return null
            val spent = String.format(java.util.Locale.US, "%.2f", spentUsd)
            val cap = String.format(java.util.Locale.US, "%.2f", capUsd)
            val over = if (slowed) " Spent: she thinks about once an hour until the day's spend eases." else ""
            return "Beats of her own time in 24 h: $beats, about $$spent of her $$cap a day.$over"
        }

        fun talkLine(spentUsd: Double, capUsd: Double): String {
            val spent = String.format(java.util.Locale.US, "%.2f", spentUsd)
            val cap = String.format(java.util.Locale.US, "%.2f", capUsd)
            val over = if (spentUsd >= capUsd) " Spent: she still hears every word, but thinks every 3-4 seconds until the day's spend falls back under it." else ""
            return "Talk with her in 24 h: about $$spent of your $$cap a day.$over"
        }
    }
}
