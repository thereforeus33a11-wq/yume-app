package com.opendroid.ai.core.life.reading

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The feeds she follows herself (`do: follow` on a page with a feed of its own), at most
 * [Feeds.MAX_FOLLOWED]. Her other feeds are the build's defaults, less those he took
 * away. One small JSON file in the app's own storage: addresses and names of sites, no
 * text of hers.
 */
@Singleton
class HerFeeds internal constructor(private val file: () -> File) {

    @Inject
    constructor(@ApplicationContext context: Context) : this({ File(File(context.filesDir, DIRECTORY), FILE) })

    /** What became of a follow. */
    enum class Followed { ADDED, ALREADY, FULL, FAILED }

    @Serializable
    private data class Entry(val name: String, val url: String)

    private val lock = Any()

    /** The feeds she follows, oldest first. Empty when there are none or the file cannot be read. */
    fun followed(): List<Feeds.Feed> = synchronized(lock) { read().orEmpty().map(::feedOf) }

    /** Follows the feed at [url], named [name] (the site's title). */
    fun follow(url: String, name: String): Followed = synchronized(lock) {
        val current = read() ?: return Followed.FAILED
        if (current.any { it.url == url }) return Followed.ALREADY
        if (current.size >= Feeds.MAX_FOLLOWED) return Followed.FULL
        val added = current + Entry(name.replace(Regex("""\s+"""), " ").trim().take(MAX_NAME_CHARS).ifEmpty { "a site" }, url)
        if (write(added)) Followed.ADDED else Followed.FAILED
    }

    /**
     * Takes the feed at [url] off the ones she follows: his choice in Settings. True when
     * it is gone (or was never there), false when the file could not be read or written.
     */
    fun unfollow(url: String): Boolean = synchronized(lock) {
        val current = read() ?: return false
        if (current.none { it.url == url }) return true
        write(current.filterNot { it.url == url })
    }

    /**
     * Her feeds now: the defaults he did not take away ([removed], by id), the YouTube
     * channels he added ([youtube], channel id to name), then the ones she follows.
     */
    fun all(removed: Collection<String>, youtube: Map<String, String> = emptyMap()): List<Feeds.Feed> =
        Feeds.DEFAULTS.filterNot { it.id in removed } +
            youtube.mapNotNull { (id, name) -> Feeds.youtube(id, name) } +
            followed()

    /** Her feeds under [config]: what [all] gives for his removals and his YouTube channels. */
    fun all(config: com.opendroid.ai.data.models.LLMConfig): List<Feeds.Feed> =
        all(config.personaReadFeedsRemoved, config.personaReadYouTube)

    private fun feedOf(entry: Entry) = Feeds.Feed("her-" + Integer.toHexString(entry.url.hashCode()), entry.name, entry.url)

    private fun read(): List<Entry>? {
        val target = file()
        return try {
            if (!target.isFile) emptyList() else JSON.decodeFromString(ListSerializer(Entry.serializer()), target.readText())
        } catch (e: Exception) {
            Log.w(TAG, "Her feeds could not be read: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun write(all: List<Entry>): Boolean = try {
        val target = file()
        val folder = target.parentFile ?: throw IOException("No directory")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The directory could not be made")
        val draft = File(folder, target.name + ".tmp")
        try {
            FileOutputStream(draft).use { out ->
                out.write(JSON.encodeToString(ListSerializer(Entry.serializer()), all).toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!draft.renameTo(target)) throw IOException("The file could not be put in place")
        } finally {
            draft.delete()
        }
        true
    } catch (e: Exception) {
        Log.w(TAG, "Her feeds could not be written: ${e.javaClass.simpleName}")
        false
    }

    private companion object {
        const val TAG = "HerFeeds"
        const val DIRECTORY = "persona"
        const val FILE = "her_feeds.json"
        const val MAX_NAME_CHARS = 60
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
