package com.opendroid.ai.core.persona

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.opendroid.ai.core.life.eyes.EyesImage
import com.opendroid.ai.core.life.eyes.UprightImage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Her pictures on the phone: up to [PersonaPictureRules.MAX_SELF] pictures of herself
 * from him, the ones she made, her reference pictures (those that came with the app and
 * the reference sheets), and one background picture, each with a caption and, for a
 * picture of her, its provenance ([PersonaPicture.provenance], [PictureSources]).
 *
 * They live in the app's private files directory under `persona/pictures`, with an
 * index file next to them. That directory is not the gallery, no other app can read
 * it, and it is left out of every backup. A picture is copied in when it is added; the
 * picture it was copied from is neither kept nor touched.
 *
 * How it is copied depends on what it is. A picture of her he adds is an original and is
 * kept as he gave it: the same bytes, never decoded and written again, never scaled. So are
 * the pictures that come with the app ([HerRefs], put in on the first start of a build) and
 * the reference sheets ([addSheet]), which may become masters. A picture she made is derived
 * and is kept as a JPEG no larger than [PersonaPictureRules.MAX_SIDE], as is the background
 * picture. What goes out with a request is made from the kept file in memory and never
 * written back: a JPEG of that size for her model to see ([base64]), and for an image model
 * to work from the picture as it is in the file, without the file's metadata, where the request
 * can carry it, else a copy no larger than [MAX_SOURCE_SIDE] ([source]), and only of an
 * original or a master.
 *
 * All file work happens off the main thread, one change at a time. A damaged index or
 * a missing file costs that entry in the list and nothing else: a picture file is only
 * ever deleted because the owner removed or replaced that picture, or says so himself
 * ([removeUnlisted]).
 */
@Singleton
class PersonaPictures internal constructor(
    private val context: Context,
    private val bundle: Bundle
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context, AssetBundle(context))

    /** Where the pictures that come with the app are read from: the app's assets, or a stand-in in a test. */
    interface Bundle {
        /** The text of [HerRefs.MANIFEST], or null when the build carries none. */
        fun manifest(): String?

        /** The bytes of [file] in [HerRefs.DIRECTORY], or null when it is not there. */
        fun open(file: String): ByteArray?
    }

    /** The app's own assets. */
    private class AssetBundle(private val context: Context) : Bundle {
        override fun manifest(): String? = read(HerRefs.MANIFEST)?.toString(Charsets.UTF_8)
        override fun open(file: String): ByteArray? = read(HerRefs.DIRECTORY + "/" + file)

        private fun read(path: String): ByteArray? = try {
            context.assets.open(path).use { it.readBytes() }
        } catch (e: java.io.IOException) {
            null
        }
    }

    /** What came of adding a picture. */
    sealed class Added {
        data class Stored(val picture: PersonaPicture) : Added()

        /** She already has as many pictures of herself as the store holds. */
        data object Full : Added()

        /** The picture could not be opened or is not an image. */
        data object Unreadable : Added()
    }

    @Volatile private var bundleRead = false

    private val directory: File
        get() = File(File(context.filesDir, PERSONA_DIRECTORY), PICTURES_DIRECTORY)

    private val indexFile: File
        get() = File(directory, INDEX_FILE)

    private val lock = Mutex()

    @Volatile private var loaded: PersonaPictureRules.Index? = null

    private val current = MutableStateFlow<List<PersonaPicture>>(emptyList())

    /** The pictures as last read or changed, for a screen to follow. Empty until [list] has run once. */
    val pictures: StateFlow<List<PersonaPicture>> = current.asStateFlow()

    private val unlistedCount = MutableStateFlow(0)

    /**
     * How many picture files lie in the folder that the list does not name: what is left
     * when the index, or an entry of it, could not be read. They are never shown to her
     * and never sent anywhere. Zero until [list] has run once.
     */
    val unlisted: StateFlow<Int> = unlistedCount.asStateFlow()

    /** Every picture whose file is there, in the order they were added. */
    suspend fun list(): List<PersonaPicture> = withContext(Dispatchers.IO) {
        lock.withLock { index().pictures }
    }

    /**
     * Copies the image behind [uri] into the store as a picture of [kind]. A picture of her is
     * an original and is kept as he gave it, byte for byte ([addAsGiven]). A background
     * picture is scaled down and stored as JPEG, and takes the place of the one that was there.
     */
    suspend fun add(uri: Uri, kind: PersonaPicture.Kind): Added = withContext(Dispatchers.IO) {
        lock.withLock {
            if (kind == PersonaPicture.Kind.SELF) return@withLock addAsGiven(uri)
            val id = UUID.randomUUID().toString()
            val picture = PersonaPicture(id = id, file = "$id.jpg", kind = kind, addedAt = System.currentTimeMillis())
            // Asked before the image is opened: a full store does not decode anything.
            val after = PersonaPictureRules.withAdded(index(), picture) ?: return@withLock Added.Full
            val bitmap = decodeScaled(uri) ?: return@withLock Added.Unreadable
            val file = File(directory, picture.file)
            try {
                directory.mkdirs()
                file.outputStream().use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, PersonaPictureRules.JPEG_QUALITY, out)) {
                        throw IllegalStateException("not compressed")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "A picture could not be stored: ${e.javaClass.simpleName}")
                file.delete()
                return@withLock Added.Unreadable
            } finally {
                bitmap.recycle()
            }
            save(after)
            Added.Stored(picture)
        }
    }

    /**
     * A picture of her he adds, kept as he gave it: the bytes behind [uri] written to the
     * store unchanged, with their SHA-256, as an original. Only bytes that are a picture by
     * their first bytes and that the phone can read the size of are kept.
     */
    private fun addAsGiven(uri: Uri): Added {
        val id = UUID.randomUUID().toString()
        // Asked before the image is read: a full store reads nothing.
        if (!PersonaPictureRules.hasRoomFor(index(), PersonaPicture.Kind.SELF)) return Added.Full
        val bytes = try {
            readSource(uri)
        } catch (e: Exception) {
            Log.w(TAG, "A picture could not be read: ${e.javaClass.simpleName}")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "A picture was too large to read")
            null
        } ?: return Added.Unreadable
        val ending = endingOf(bytes) ?: return Added.Unreadable
        val picture = PersonaPicture(
            id = id,
            file = "$id.$ending",
            kind = PersonaPicture.Kind.SELF,
            addedAt = System.currentTimeMillis(),
            origin = PersonaPicture.Origin.ADDED,
            provenance = PersonaPicture.Provenance.ORIGINAL,
            asGiven = true,
            sha256 = sha256(bytes)
        )
        val after = PersonaPictureRules.withAdded(index(), picture) ?: return Added.Full
        if (!writeAsGiven(picture.file, bytes)) return Added.Unreadable
        save(after)
        return Added.Stored(picture)
    }

    /**
     * Stores [bytes], a reference sheet made on his tap ([ReferenceSheets]), as it came: the
     * same bytes, so that once he approves it as a master it is kept whole. It is derived until
     * then. [caption] says which look and side it is, [view] the side, [look] the look. [Added.Full] where no
     * reference picture fits any more: nothing is pushed out for it.
     */
    suspend fun addSheet(bytes: ByteArray, caption: String, view: String, look: ReferenceSheets.Look): Added = withContext(Dispatchers.IO) {
        lock.withLock {
            val ending = endingOf(bytes)?.takeIf { it == "png" || it == "jpg" || it == "webp" } ?: return@withLock Added.Unreadable
            val id = UUID.randomUUID().toString()
            val picture = PersonaPicture(
                id = id,
                file = "$id.$ending",
                kind = PersonaPicture.Kind.SELF,
                caption = PersonaPictureRules.fitCaption(caption),
                captionBy = PersonaPicture.CaptionBy.APP,
                addedAt = System.currentTimeMillis(),
                origin = PersonaPicture.Origin.SHEET,
                provenance = PersonaPicture.Provenance.DERIVED,
                asGiven = true,
                view = view,
                sha256 = sha256(bytes),
                sheetLook = look.name
            )
            val after = PersonaPictureRules.withSheet(index(), picture) ?: return@withLock Added.Full
            if (!writeAsGiven(picture.file, bytes)) return@withLock Added.Unreadable
            save(after)
            Added.Stored(picture)
        }
    }

    /**
     * Sets picture [id] to [to] where he may make that change ([PictureSources.changed]):
     * his approval of a reference sheet as a master, or taking it back; a picture he added
     * marked as made by a model, or as an original again; a bundled one taken out of the bases
     * or approved. The file is not touched. False where the change is not one he can make.
     */
    suspend fun setProvenance(id: String, to: PersonaPicture.Provenance): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val after = PersonaPictureRules.withProvenance(index(), id, to) ?: return@withLock false
            save(after)
            true
        }
    }

    /**
     * Stores [bytes], a picture of herself that she made, with [caption] in her words.
     * When she already has [PersonaPictureRules.MAX_MADE] of her own, her oldest one goes,
     * file and all. None of the pictures he added is touched.
     */
    suspend fun addMade(bytes: ByteArray, caption: String): Added = withContext(Dispatchers.IO) {
        lock.withLock {
            val id = UUID.randomUUID().toString()
            val picture = PersonaPicture(
                id = id,
                file = "$id.jpg",
                kind = PersonaPicture.Kind.SELF,
                caption = PersonaPictureRules.fitCaption(caption),
                captionBy = PersonaPicture.CaptionBy.HER,
                addedAt = System.currentTimeMillis(),
                made = true
            )
            val bitmap = decodeBytes(bytes) ?: return@withLock Added.Unreadable
            val file = File(directory, picture.file)
            try {
                directory.mkdirs()
                file.outputStream().use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, PersonaPictureRules.JPEG_QUALITY, out)) {
                        throw IllegalStateException("not compressed")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "A picture she made could not be stored: ${e.javaClass.simpleName}")
                file.delete()
                return@withLock Added.Unreadable
            } finally {
                bitmap.recycle()
            }
            val (after, out) = PersonaPictureRules.withMade(index(), picture)
            save(after)
            out.forEach { old -> fileOf(old.id)?.delete() }
            Added.Stored(picture)
        }
    }

    /** How many more reference pictures fit ([PersonaPictureRules.referenceRoom]). */
    suspend fun referenceRoom(): Int = withContext(Dispatchers.IO) {
        lock.withLock { PersonaPictureRules.referenceRoom(index()) }
    }

    /** Removes picture [id] and deletes its file. */
    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        lock.withLock { save(PersonaPictureRules.withRemoved(index(), id)) }
    }

    /**
     * Sets the caption of picture [id]. [by] records whether the owner typed it or she
     * said it. A text that is the caption already changes nothing, so saving her words
     * again does not make them his.
     */
    suspend fun setCaption(id: String, text: String, by: PersonaPicture.CaptionBy) = withContext(Dispatchers.IO) {
        lock.withLock {
            val before = index()
            val after = PersonaPictureRules.withCaption(before, id, text, by)
            if (after != before) save(after)
        }
    }

    /**
     * Deletes the picture files the list does not name ([unlisted]). Only the owner asks
     * for this: the store itself never deletes a file it has no entry for.
     */
    suspend fun removeUnlisted() = withContext(Dispatchers.IO) {
        lock.withLock {
            unlistedFiles(index()).forEach { it.delete() }
            unlistedCount.value = unlistedFiles(index()).size
        }
    }

    /**
     * Picture [id] as base64, the form a request carries an image in, for a model to see:
     * the stored JPEG where the store keeps one; for a picture kept as given, a JPEG no larger
     * than [PersonaPictureRules.MAX_SIDE] made from it in memory, upright, the file untouched.
     * Null when it is gone. Never what an image model works from: that is [source].
     */
    suspend fun base64(id: String): String? = withContext(Dispatchers.IO) {
        val (picture, file) = lock.withLock { entryOf(id) } ?: return@withContext null
        try {
            val bytes = file.readBytes()
            val sent = if (picture.asGiven) jpegCopy(bytes, PersonaPictureRules.MAX_SIDE, PersonaPictureRules.JPEG_QUALITY) else bytes
            sent?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        } catch (e: Exception) {
            Log.w(TAG, "A picture could not be read: ${e.javaClass.simpleName}")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "A picture was too large to read")
            null
        }
    }

    /**
     * Picture [id] as an image model is given it to work from ([SourceImage]): only where the
     * picture, as the store holds it now, is an original or a master ([PictureSources.mayBeSource]).
     * Null for a derived picture, whatever asks, and when it is gone.
     *
     * The bytes are the picture as it is in the file, where a request can carry it
     * ([PersonaPictureRules.sendableAsGiven]: a PNG, JPEG or WebP no larger than
     * [MAX_SOURCE_SIDE] and [PersonaPictureRules.MAX_SENT_BYTES], and upright as stored), with
     * everything the file says about itself left out ([PictureMetadata]: where and when a photo
     * was taken, what made or edited it), the pixels byte for byte. Otherwise a copy made in
     * memory from its pixels, upright and no larger than [MAX_SOURCE_SIDE]: a PNG where the file
     * is one, else a JPEG of [SOURCE_JPEG_QUALITY]. Neither carries any of the file's metadata,
     * and the file itself is never changed.
     */
    suspend fun source(id: String): SourceImage? = withContext(Dispatchers.IO) {
        val (picture, file) = lock.withLock { entryOf(id) }?.takeIf { (picture, _) -> PictureSources.mayBeSource(picture) }
            ?: return@withContext null
        try {
            val sent = asSent(file.readBytes()) ?: return@withContext null
            SourceImage.of(picture, Base64.encodeToString(sent, Base64.NO_WRAP))
        } catch (e: Exception) {
            Log.w(TAG, "A picture could not be read: ${e.javaClass.simpleName}")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "A picture was too large to read")
            null
        }
    }

    /**
     * [bytes], a picture of her as the store keeps it, as an image model is given it ([source]):
     * where a request can carry it as it is, its own bytes without their metadata
     * ([PictureMetadata.stripped]), and only where they are still the same size of picture;
     * otherwise, or where its metadata cannot be taken out, a copy made from its pixels.
     */
    private fun asSent(bytes: ByteArray): ByteArray? {
        val kind = EyesImage.kindOf(bytes)
        val size = boundsOf(bytes)
        if (PersonaPictureRules.sendableAsGiven(kind, bytes.size, size, UprightImage.orientationOf(bytes))) {
            PictureMetadata.stripped(bytes)?.takeIf { boundsOf(it) == size }?.let { return it }
        }
        return if (kind == EyesImage.Kind.PNG) pngCopy(bytes, MAX_SOURCE_SIDE) else jpegCopy(bytes, MAX_SOURCE_SIDE, SOURCE_JPEG_QUALITY)
    }

    /** Picture [id] for the screen, decoded no larger than about [maxSide] on its longer side, upright. Null when it is gone. */
    suspend fun bitmap(id: String, maxSide: Int = PersonaPictureRules.MAX_SIDE): Bitmap? = withContext(Dispatchers.IO) {
        val (_, file) = lock.withLock { entryOf(id) } ?: return@withContext null
        // A picture kept as given may still carry a camera's note to turn it, which the decoder follows.
        try {
            UprightImage.decode(file.readBytes(), maxSide)
        } catch (e: Exception) {
            Log.w(TAG, "A picture could not be shown: ${e.javaClass.simpleName}")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "A picture was too large to show")
            null
        }
    }

    /** A small version of picture [id] for a list. */
    suspend fun thumbnail(id: String): Bitmap? = bitmap(id, THUMBNAIL_SIDE)

    /**
     * How many pictures she has been shown in turn so far. Which picture is next is worked
     * out from it. It is kept in the index, so the next picture is another one after a
     * restart too.
     */
    suspend fun turn(): Int = withContext(Dispatchers.IO) {
        lock.withLock { index().turn }
    }

    /** Counts one more picture shown in turn. */
    suspend fun turnTaken() = withContext(Dispatchers.IO) {
        lock.withLock {
            val index = index()
            save(index.copy(turn = if (index.turn == Int.MAX_VALUE) 0 else index.turn + 1))
        }
    }

    private fun fileOf(id: String): File? = entryOf(id)?.second

    /** Picture [id] as the index holds it now, and its file, where both are there. */
    private fun entryOf(id: String): Pair<PersonaPicture, File>? =
        index().pictures.firstOrNull { it.id == id }?.let { picture -> File(directory, picture.file).takeIf { it.isFile }?.let { picture to it } }

    /**
     * The index as it stands. Read from the file once; an entry whose picture file is gone is
     * left out. On the first read the pictures that come with this build are put in, those the
     * phone was never given ([seedBundled]).
     */
    private fun index(): PersonaPictureRules.Index {
        loaded?.let { return it }
        val read = try {
            indexFile.takeIf { it.isFile }?.readText()?.let(PersonaPictureRules::parseIndex)
        } catch (e: Exception) {
            Log.w(TAG, "The picture index could not be read: ${e.javaClass.simpleName}")
            null
        } ?: PersonaPictureRules.Index()
        val present = read.copy(pictures = read.pictures.filter { File(directory, it.file).isFile })
        loaded = present
        current.value = present.pictures
        unlistedCount.value = unlistedFiles(present).size
        if (!bundleRead) {
            bundleRead = true
            return seedBundled(present)
        }
        return present
    }

    /**
     * The pictures of her that come with this build ([HerRefs]) put into [index], those it was
     * never given, each as it is in the app with its SHA-256 checked, and [index] as it is then.
     * Nothing is put in twice, nothing he removed comes back, and nothing he changed is set back.
     * Once this build's set is on the phone, a picture of an earlier set that its list no longer
     * names is retired, derived ([HerRefs.retired]). A build that carries no list puts nothing
     * in and changes nothing.
     */
    private fun seedBundled(index: PersonaPictureRules.Index): PersonaPictureRules.Index {
        val entries = try {
            HerRefs.parse(bundle.manifest())
        } catch (e: Exception) {
            Log.w(TAG, "The list of her bundled pictures could not be read: ${e.javaClass.simpleName}")
            emptyList()
        }
        if (entries.isEmpty()) return index
        val seeding = HerRefs.seeding(index, entries)
        val added = ArrayList<PersonaPicture>()
        val dealt = ArrayList<String>(seeding.known)
        val now = System.currentTimeMillis()
        for ((n, entry) in seeding.add.withIndex()) {
            val bytes = try {
                bundle.open(entry.file)
            } catch (e: Exception) {
                null
            } ?: continue
            // Bytes that are not the ones the list names are not put in; a later build can bring them.
            if (sha256(bytes) != entry.sha256) {
                Log.w(TAG, "A bundled picture does not match its hash and was left out")
                continue
            }
            val ending = endingOf(bytes)?.takeIf { it == "png" || it == "jpg" || it == "webp" } ?: continue
            val id = UUID.randomUUID().toString()
            val file = "$id.$ending"
            if (!writeAsGiven(file, bytes)) continue
            // In the order the list gives them.
            added += HerRefs.picture(entry, id, file, now + n)
            dealt += entry.sha256
        }
        val seeded = if (dealt.isEmpty()) index else PersonaPictureRules.withSeeded(index, added, dealt)
        val after = HerRefs.retired(seeded, entries)
        if (after == index) return index
        save(after)
        return after
    }

    /** Writes [bytes] as they are to [name] in the folder, beside it first and then moved, so that a cut-short write leaves nothing. */
    private fun writeAsGiven(name: String, bytes: ByteArray): Boolean {
        val file = File(directory, name)
        val draft = File(directory, "$name.tmp")
        return try {
            directory.mkdirs()
            draft.writeBytes(bytes)
            if (!draft.renameTo(file)) {
                file.writeBytes(bytes)
                draft.delete()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "A picture could not be stored: ${e.javaClass.simpleName}")
            draft.delete()
            file.delete()
            false
        }
    }

    /** The ending a picture's file gets by what its first bytes say it is; null for bytes that are no picture the phone can read. */
    private fun endingOf(bytes: ByteArray): String? {
        val ending = when (EyesImage.kindOf(bytes)) {
            EyesImage.Kind.PNG -> "png"
            EyesImage.Kind.JPEG -> "jpg"
            EyesImage.Kind.WEBP -> "webp"
            EyesImage.Kind.HEIF -> "heic"
            EyesImage.Kind.GIF -> "gif"
            EyesImage.Kind.BMP -> "bmp"
            else -> null
        } ?: return null
        val (width, height) = boundsOf(bytes)
        return ending.takeIf { width > 0 && height > 0 }
    }

    /** The size of the picture in [bytes] without decoding it (the system's decoder reads HEIF from Android 9), or 0 by 0. */
    private fun boundsOf(bytes: ByteArray): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth to bounds.outHeight else 0 to 0
    }

    /** A JPEG of the picture in [bytes], upright, on white, no larger than [maxSide]: made in memory, for sending. */
    private fun jpegCopy(bytes: ByteArray, maxSide: Int, quality: Int): ByteArray? {
        val bitmap = UprightImage.decodeScaled(bytes, maxSide)?.let(UprightImage::onWhite) ?: return null
        return try {
            ByteArrayOutputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) null else out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** A PNG of the picture in [bytes], upright, no larger than [maxSide]: made in memory, for sending. */
    private fun pngCopy(bytes: ByteArray, maxSide: Int): ByteArray? {
        val bitmap = UprightImage.decodeScaled(bytes, maxSide) ?: return null
        return try {
            ByteArrayOutputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) null else out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * Writes [index] and deletes the picture files it has stopped naming, so that a
     * removed or replaced picture is gone from the phone.
     *
     * Only those files. One that the index as it was read does not name (its entry
     * could not be read, or the whole index could not) is not deleted here: an ordinary
     * change, or a reply of hers that counts a turn, must never cost a picture nobody
     * asked to remove. Such a file stays and is counted in [unlisted].
     */
    private fun save(index: PersonaPictureRules.Index) {
        val named = index.pictures.map { it.file }.toSet()
        val dropped = loaded?.pictures.orEmpty().map { it.file }.filterNot { it in named }
        // What the app works with changes first: a phone that cannot write just now
        // must not cost her a reply, and the next change writes the whole index again.
        loaded = index
        current.value = index.pictures
        val draft = File(directory, "$INDEX_FILE.tmp")
        try {
            directory.mkdirs()
            // Written beside the index and moved over it, so a write that is cut short leaves the old one.
            draft.writeText(PersonaPictureRules.encodeIndex(index))
            if (!draft.renameTo(indexFile)) {
                indexFile.writeText(PersonaPictureRules.encodeIndex(index))
            }
        } catch (e: Exception) {
            Log.w(TAG, "The picture index could not be written: ${e.javaClass.simpleName}")
        }
        try {
            // Whether or not the index could be written: he asked for these to be gone.
            dropped.forEach { File(directory, it).delete() }
            draft.delete()
            unlistedCount.value = unlistedFiles(index).size
        } catch (e: Exception) {
            Log.w(TAG, "A removed picture could not be deleted: ${e.javaClass.simpleName}")
        }
    }

    /** The picture files in the folder that [index] does not name. Nothing but files this store could have written. */
    private fun unlistedFiles(index: PersonaPictureRules.Index): List<File> {
        val named = index.pictures.map { it.file }.toSet()
        return directory.listFiles().orEmpty().filter {
            it.isFile && it.name !in named && PersonaPictureRules.isPictureFileName(it.name)
        }
    }

    /**
     * [bytes] as a picture the way the store keeps one: upright (a background picture is
     * often a photographed page, and a page lying on its side cannot be read into text),
     * no larger than [PersonaPictureRules.MAX_SIDE] on its longer side, and a transparent
     * picture put on white, since JPEG has no transparency and would turn it black. Null
     * when they cannot be read as an image.
     */
    private fun decodeBytes(bytes: ByteArray): Bitmap? = try {
        UprightImage.decodeScaled(bytes, PersonaPictureRules.MAX_SIDE)?.let(UprightImage::onWhite)
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** The image behind [uri] as [decodeBytes] makes it, or null when it cannot be read as an image. */
    private fun decodeScaled(uri: Uri): Bitmap? = try {
        readSource(uri)?.let { UprightImage.decodeScaled(it, PersonaPictureRules.MAX_SIDE) }?.let(UprightImage::onWhite)
    } catch (e: Exception) {
        Log.w(TAG, "A picture could not be decoded: ${e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "A picture was too large to decode")
        null
    }

    /**
     * The file behind [uri], read once while the picker's permission for it holds. Null
     * when it cannot be opened or is larger than any photo is ([MAX_SOURCE_BYTES]).
     */
    private fun readSource(uri: Uri): ByteArray? =
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (bytes.size() + read > MAX_SOURCE_BYTES) return null
                bytes.write(buffer, 0, read)
            }
            bytes.toByteArray()
        }

    private companion object {
        const val TAG = "PersonaPictures"
        const val PERSONA_DIRECTORY = "persona"
        const val PICTURES_DIRECTORY = "pictures"
        const val INDEX_FILE = "index.json"
        const val THUMBNAIL_SIDE = 320

        /** No photo a phone takes is this large; a file that is cannot be a picture to keep. */
        const val MAX_SOURCE_BYTES = 64 * 1024 * 1024

        /**
         * The longer side of a picture an image model is given to work from ([source]): her
         * reference renders are 2048 high, and an image request takes a picture of that size.
         */
        const val MAX_SOURCE_SIDE = PersonaPictureRules.MAX_SOURCE_SIDE

        /** The quality of a JPEG copy made for an image model to work from, where the file itself cannot go. */
        const val SOURCE_JPEG_QUALITY = 95
    }
}
