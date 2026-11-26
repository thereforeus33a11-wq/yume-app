package com.opendroid.ai.core.persona

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.persona.PersonaPicture.Origin
import com.opendroid.ai.core.persona.PersonaPicture.Provenance
import com.opendroid.ai.data.db.MigrationTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Her originals and masters as the store keeps them: the pictures that come with the app put
 * in once and never set back, reference sheets kept as they came and derived until he approves
 * them, and a derived picture that the store will never hand out as a source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PersonaPicturesMastersTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory = File(File(context.filesDir, "persona"), "pictures")

    @After
    fun tearDown() {
        File(context.filesDir, "persona").deleteRecursively()
        File(context.cacheDir, "picked").deleteRecursively()
    }

    private fun png(width: Int, height: Int, color: Int = Color.rgb(214, 214, 214)): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); out.toByteArray() }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A build's assets, as a test hands them over. */
    private class Bundled(var manifest: String?, val files: MutableMap<String, ByteArray> = HashMap()) : PersonaPictures.Bundle {
        var opened = 0
        override fun manifest(): String? = manifest
        override fun open(file: String): ByteArray? {
            opened++
            return files[file]?.copyOf()
        }
    }

    private val front = png(60, 90)
    private val back = png(60, 90, Color.rgb(200, 200, 200))
    private val face = png(70, 90, Color.rgb(190, 190, 190))

    private fun manifest(vararg entries: Triple<String, String, ByteArray>, views: Map<String, String> = emptyMap()) =
        """{"version":1,"files":[""" + entries.joinToString(",") { (file, kind, bytes) ->
            """{"file":"$file","kind":"$kind","view":"${views[file] ?: "full body, front"}","sha256":"${sha(bytes)}","note":"3D model round 7 render; 2026-11-19"}"""
        } + "]}"

    private fun bundle() = Bundled(
        manifest(
            Triple("full_front.png", "ORIGINAL", front),
            Triple("full_back.png", "MASTER", back),
            Triple("face_front.png", "ORIGINAL", face),
            views = mapOf("full_back.png" to "full body, back", "face_front.png" to "face close-up, front")
        ),
        mutableMapOf("full_front.png" to front, "full_back.png" to back, "face_front.png" to face)
    )

    private fun list(store: PersonaPictures) = runBlocking { store.list() }

    @Test
    fun `the pictures that come with the app are put in on the first start, as given, with their provenance, and only once`() {
        val bundle = bundle()
        val first = list(PersonaPictures(context, bundle))

        assertEquals(listOf("reference picture: full body, front", "reference picture: full body, back", "reference picture: face close-up, front"), first.map { it.caption })
        assertEquals(listOf(Provenance.ORIGINAL, Provenance.MASTER, Provenance.ORIGINAL), first.map { it.provenance })
        assertTrue(first.all { it.origin == Origin.BUNDLED && it.asGiven && it.note == "3D model round 7 render; 2026-11-19" })
        assertEquals("full body, back", first[1].view)
        // Byte for byte, as PNGs.
        assertArrayEquals(front, File(directory, first[0].file).readBytes())
        assertArrayEquals(back, File(directory, first[1].file).readBytes())
        assertTrue(first.all { it.file.endsWith(".png") })

        // A later start, or a later build with the same pictures, puts in nothing more.
        val opened = bundle.opened
        val again = list(PersonaPictures(context, bundle))
        assertEquals(first.map { it.id }, again.map { it.id })
        assertEquals(opened, bundle.opened)
        assertEquals(3, directory.listFiles()!!.count { it.name.endsWith(".png") })
    }

    @Test
    fun `one he removed stays removed, and what he changed is never set back by a later start`() {
        val bundle = bundle()
        var store = PersonaPictures(context, bundle)
        val (frontPicture, backPicture) = list(store)
        runBlocking {
            store.remove(frontPicture.id)
            // He takes the bundled master out of the bases.
            assertTrue(store.setProvenance(backPicture.id, Provenance.DERIVED))
        }
        // A later build lists the back as an original now: what he decided stands.
        bundle.manifest = manifest(
            Triple("full_front.png", "ORIGINAL", front),
            Triple("full_back.png", "ORIGINAL", back),
            Triple("face_front.png", "ORIGINAL", face)
        )
        store = PersonaPictures(context, bundle)
        val after = list(store)
        assertFalse(after.any { it.sha256 == sha(front) })
        assertEquals(Provenance.DERIVED, after.single { it.id == backPicture.id }.provenance)
        assertNull(runBlocking { store.source(backPicture.id) })
    }

    @Test
    fun `an empty list, no list, and bytes that do not match the list put nothing in`() {
        assertTrue(list(PersonaPictures(context, Bundled(null))).isEmpty())
        assertTrue(list(PersonaPictures(context, Bundled("""{"version":1,"files":[]}"""))).isEmpty())
        // The list names a hash the bytes do not have: left out, and tried again by a later build.
        val wrong = Bundled(manifest(Triple("full_front.png", "ORIGINAL", front)), mutableMapOf("full_front.png" to back))
        assertTrue(list(PersonaPictures(context, wrong)).isEmpty())
        val fixed = Bundled(manifest(Triple("full_front.png", "ORIGINAL", front)), mutableMapOf("full_front.png" to front))
        assertEquals(1, list(PersonaPictures(context, fixed)).size)
        // The app's own assets carry no list in this build: nothing comes in.
        File(context.filesDir, "persona").deleteRecursively()
        assertTrue(list(PersonaPictures(context)).isEmpty())
    }

    @Test
    fun `a later build with a new set retires the earlier one, so the new set is what she is matched to and sheets are made from`() {
        val setA = bundle()
        val first = list(PersonaPictures(context, setA))
        val frontA = first.first()
        // The next build brings re-rendered pictures, with new hashes, and no longer the earlier ones.
        val frontB = png(60, 90, Color.rgb(215, 215, 215))
        val backB = png(60, 90, Color.rgb(201, 201, 201))
        val faceB = png(70, 90, Color.rgb(191, 191, 191))
        val setB = Bundled(
            manifest(
                Triple("full_front.png", "ORIGINAL", frontB),
                Triple("full_back.png", "ORIGINAL", backB),
                Triple("face_front.png", "ORIGINAL", faceB),
                views = mapOf("full_back.png" to "full body, back", "face_front.png" to "face close-up, front")
            ),
            mutableMapOf("full_front.png" to frontB, "full_back.png" to backB, "face_front.png" to faceB)
        )
        val store = PersonaPictures(context, setB)
        val after = list(store)
        assertEquals(6, after.size)
        val earlier = after.filter { it.sha256 in setOf(sha(front), sha(back), sha(face)) }
        assertTrue(earlier.all { it.provenance == Provenance.DERIVED && PictureSources.line(it) == PictureSources.RETIRED_LINE })
        // Never a source again, though the files stay for him to look at or remove.
        assertNull(runBlocking { store.source(frontA.id) })
        assertTrue(earlier.all { File(directory, it.file).isFile })
        val newer = after.filter { it.sha256 in setOf(sha(frontB), sha(backB), sha(faceB)) }
        assertEquals(listOf(sha(frontB), sha(faceB)), PersonaSelfPictures.references(after).map { it.sha256 })
        val sheets = (ReferenceSheets.plan(after) as ReferenceSheets.Planned.Sheets).sheets
        assertTrue(sheets.all { sheet -> newer.any { it.id == sheet.source.id } })
        // A later start of the same build changes nothing more.
        assertEquals(after, list(PersonaPictures(context, setB)))
    }

    @Test
    fun `what goes to an image model of a photo he added carries none of its metadata, and his file keeps it`() {
        val bitmap = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(160, 90, 60)) }
        val picked = File(context.cacheDir, "picked").apply { mkdirs() }.resolve("his.jpg")
        picked.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out) }
        android.media.ExifInterface(picked.path).apply {
            setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE, "35/1,41/1,22/1")
            setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE, "139/1,41/1,30/1")
            setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
            setAttribute(android.media.ExifInterface.TAG_MODEL, "Phone of his")
            saveAttributes()
        }
        val given = picked.readBytes()
        assertNotNull(android.media.ExifInterface(java.io.ByteArrayInputStream(given)).getAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE))

        val store = PersonaPictures(context, Bundled(null))
        val added = (runBlocking { store.add(Uri.fromFile(picked), PersonaPicture.Kind.SELF) } as PersonaPictures.Added.Stored).picture
        val sent = Base64.decode(runBlocking { store.source(added.id) }!!.base64, Base64.NO_WRAP)
        val exif = android.media.ExifInterface(java.io.ByteArrayInputStream(sent))
        assertNull(exif.getAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE))
        assertNull(exif.getAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE))
        assertNull(exif.getAttribute(android.media.ExifInterface.TAG_MODEL))
        assertFalse(String(sent, Charsets.ISO_8859_1).contains("Exif"))
        // The same picture, not a copy of it: its pixels byte for byte, as given less the metadata.
        assertArrayEquals(PictureMetadata.stripped(given), sent)
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(sent, 0, sent.size, bounds)
        assertEquals(60, bounds.outWidth)
        assertEquals(90, bounds.outHeight)
        // His file is kept exactly as he gave it, metadata and all.
        assertArrayEquals(given, File(directory, added.file).readBytes())
    }

    @Test
    fun `a render's text chunks never go to an image model, and its pixels go as they are`() {
        val plain = png(60, 90)
        // A render carries what made it, and where, in text chunks.
        val text = "Software\u0000Blender 4.2 /home/owner/kyoko/opendroid/her_refs".toByteArray(Charsets.ISO_8859_1)
        val crc = java.util.zip.CRC32().apply { update("tEXt".toByteArray()); update(text) }.value
        val chunk = java.nio.ByteBuffer.allocate(12 + text.size).putInt(text.size).put("tEXt".toByteArray()).put(text).putInt(crc.toInt()).array()
        val render = plain.copyOfRange(0, 33) + chunk + plain.copyOfRange(33, plain.size)
        val bundle = Bundled(manifest(Triple("full_front.png", "ORIGINAL", render)), mutableMapOf("full_front.png" to render))
        val store = PersonaPictures(context, bundle)
        val picture = list(store).single()
        val sent = Base64.decode(runBlocking { store.source(picture.id) }!!.base64, Base64.NO_WRAP)
        assertFalse(String(sent, Charsets.ISO_8859_1).contains("Blender"))
        assertArrayEquals(plain, sent)
        assertArrayEquals(render, File(directory, picture.file).readBytes())
    }

    @Test
    fun `a bundled original is a source as it is, and a picture too large to send goes as a copy, the file untouched`() {
        val bundle = bundle()
        val store = PersonaPictures(context, bundle)
        val picture = list(store).first()
        val source = runBlocking { store.source(picture.id) }!!
        assertArrayEquals(front, Base64.decode(source.base64, Base64.NO_WRAP))
        assertEquals(Provenance.ORIGINAL, source.provenance)

        // He adds a picture taller than an image request takes: it goes as a PNG copy within that, and his file stays.
        val big = png(1200, 2600, Color.rgb(120, 40, 40))
        val picked = File(context.cacheDir, "picked").apply { mkdirs() }.resolve("big.png").apply { writeBytes(big) }
        val added = runBlocking { store.add(Uri.fromFile(picked), PersonaPicture.Kind.SELF) } as PersonaPictures.Added.Stored
        val sent = Base64.decode(runBlocking { store.source(added.picture.id) }!!.base64, Base64.NO_WRAP)
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(sent, 0, sent.size, bounds)
        assertEquals(PersonaPictureRules.MAX_SOURCE_SIDE, bounds.outHeight)
        assertEquals("image/png", bounds.outMimeType)
        assertArrayEquals(big, File(directory, added.picture.file).readBytes())
    }

    @Test
    fun `a reference sheet is kept as it came, derived, never a source until he approves it, and a master after`() {
        val store = PersonaPictures(context, Bundled(null))
        val sheetBytes = png(60, 90, Color.rgb(10, 10, 10))
        val added = runBlocking { store.addSheet(sheetBytes, "reference sheet, her outfit, front view", "full body, front", ReferenceSheets.Look.OUTFIT) }
        val sheet = (added as PersonaPictures.Added.Stored).picture
        assertEquals(Origin.SHEET, sheet.origin)
        assertEquals(Provenance.DERIVED, sheet.provenance)
        assertEquals(ReferenceSheets.Look.OUTFIT.name, sheet.sheetLook)
        assertEquals(PersonaPicture.CaptionBy.APP, sheet.captionBy)
        assertArrayEquals(sheetBytes, File(directory, sheet.file).readBytes())
        assertNull(runBlocking { store.source(sheet.id) })

        assertTrue(runBlocking { store.setProvenance(sheet.id, Provenance.MASTER) })
        val approved = runBlocking { store.source(sheet.id) }
        assertNotNull(approved)
        assertArrayEquals(sheetBytes, Base64.decode(approved!!.base64, Base64.NO_WRAP))
        // Kept so across a restart, and the file is the same bytes: approval writes nothing but the index.
        val again = PersonaPictures(context, Bundled(null))
        assertEquals(Provenance.MASTER, list(again).single().provenance)
        assertArrayEquals(sheetBytes, File(directory, sheet.file).readBytes())
        // Taken back, it is never a source again.
        assertTrue(runBlocking { again.setProvenance(sheet.id, Provenance.DERIVED) })
        assertNull(runBlocking { again.source(sheet.id) })
        // Bytes that are no picture are not kept as one.
        assertEquals(PersonaPictures.Added.Unreadable, runBlocking { again.addSheet(byteArrayOf(1, 2, 3), "x", "", ReferenceSheets.Look.OUTFIT) })
    }

    @Test
    fun `a picture she made, or one he marked as made by a model, is never handed out as a source`() {
        val store = PersonaPictures(context, Bundled(null))
        val hers = (runBlocking { store.addMade(png(40, 60), "rooftop at night") } as PersonaPictures.Added.Stored).picture
        assertEquals(Provenance.DERIVED, list(store).single().provenance)
        assertNull(runBlocking { store.source(hers.id) })
        assertNotNull(runBlocking { store.base64(hers.id) })
        // She made it: it is never approved into a base.
        assertFalse(runBlocking { store.setProvenance(hers.id, Provenance.MASTER) })
        assertNull(runBlocking { store.source(hers.id) })

        val file = File(context.cacheDir, "picked").apply { mkdirs() }.resolve("his.png").apply { writeBytes(png(40, 60, Color.RED)) }
        val his = (runBlocking { store.add(Uri.fromFile(file), PersonaPicture.Kind.SELF) } as PersonaPictures.Added.Stored).picture
        assertNotNull(runBlocking { store.source(his.id) })
        assertTrue(runBlocking { store.setProvenance(his.id, Provenance.DERIVED) })
        assertNull(runBlocking { store.source(his.id) })
        assertTrue(runBlocking { store.setProvenance(his.id, Provenance.ORIGINAL) })
        assertNotNull(runBlocking { store.source(his.id) })
    }

    @Test
    fun `reference pictures have room of their own, and a sheet that does not fit is not kept and pushes nothing out`() {
        val store = PersonaPictures(context, Bundled(null))
        repeat(PersonaPictureRules.MAX_REFERENCES) {
            assertTrue(runBlocking { store.addSheet(png(10, 10), "sheet $it", "", ReferenceSheets.Look.OUTFIT) } is PersonaPictures.Added.Stored)
        }
        assertEquals(0, runBlocking { store.referenceRoom() })
        assertEquals(PersonaPictures.Added.Full, runBlocking { store.addSheet(png(10, 10), "one more", "", ReferenceSheets.Look.OUTFIT) })
        assertEquals(PersonaPictureRules.MAX_REFERENCES, list(store).size)
        // His room is untouched by them.
        val file = File(context.cacheDir, "picked").apply { mkdirs() }.resolve("his.jpg")
        file.outputStream().use { out -> Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, out) }
        assertTrue(runBlocking { store.add(Uri.fromFile(file), PersonaPicture.Kind.SELF) } is PersonaPictures.Added.Stored)
    }
}
