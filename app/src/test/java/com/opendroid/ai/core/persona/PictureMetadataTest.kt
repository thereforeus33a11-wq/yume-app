package com.opendroid.ai.core.persona

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import javax.imageio.ImageIO

/**
 * What goes to an image model of a picture kept as given: its own pixels, byte for byte,
 * without what the file says about itself (where a photo was taken, what made a render).
 */
class PictureMetadataTest {

    private fun image(width: Int = 24, height: Int = 36): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until width) for (y in 0 until height) image.setRGB(x, y, (x * 9 shl 16) or (y * 7 shl 8) or 0x40)
        return image
    }

    private fun encoded(format: String): ByteArray = ByteArrayOutputStream().use { out ->
        assertTrue(ImageIO.write(image(), format, out))
        out.toByteArray()
    }

    private fun pixels(bytes: ByteArray): IntArray {
        val image = ImageIO.read(ByteArrayInputStream(bytes))!!
        return image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
    }

    private fun contains(bytes: ByteArray, text: String): Boolean = String(bytes, Charsets.ISO_8859_1).contains(text)

    /** A JPEG segment: its marker, its length, [payload]. */
    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    private val secret = "GPS 35.6895N 139.6917E Pixel 9 Pro /home/owner/photos"

    @Test
    fun `a JPEG goes without its EXIF, XMP, IPTC, comments and what is packed behind it, its pixels the same`() {
        val plain = encoded("jpg")
        val exif = segment(0xE1, "Exif\u0000\u0000MM\u0000*$secret".toByteArray(Charsets.ISO_8859_1))
        val xmp = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta>$secret</x:xmpmeta>".toByteArray(Charsets.ISO_8859_1))
        val iptc = segment(0xED, "Photoshop 3.0\u0000$secret".toByteArray(Charsets.ISO_8859_1))
        val mpf = segment(0xE2, "MPF\u0000$secret".toByteArray(Charsets.ISO_8859_1))
        val comment = segment(0xFE, secret.toByteArray(Charsets.ISO_8859_1))
        val profile = segment(0xE2, "ICC_PROFILE\u0000\u0001\u0001colour".toByteArray(Charsets.ISO_8859_1))
        // A phone packs a motion clip or a second picture behind the end of the first.
        val behind = "ftypmp42$secret".toByteArray(Charsets.ISO_8859_1)
        val photo = plain.copyOfRange(0, 2) + exif + xmp + iptc + mpf + profile + comment + plain.copyOfRange(2, plain.size) + behind
        assertTrue(contains(photo, secret))

        val sent = PictureMetadata.stripped(photo)!!
        assertFalse(contains(sent, secret))
        assertFalse(contains(sent, "Exif"))
        assertFalse(contains(sent, "Photoshop"))
        // The colour profile stays: it is how the picture's colours are shown.
        assertTrue(contains(sent, "ICC_PROFILE"))
        // The picture itself, as it was: byte for byte once the profile is taken out again, so the same pixels.
        val picture = sent.copyOfRange(0, 2) + sent.copyOfRange(2 + profile.size, sent.size)
        assertArrayEquals(plain, picture)
        assertArrayEquals(pixels(plain), pixels(picture))
        // Already without any: the same bytes.
        assertArrayEquals(plain, PictureMetadata.stripped(plain))
    }

    @Test
    fun `a JPEG that cannot be read through to its end is not sent as it is`() {
        val plain = encoded("jpg")
        assertNull(PictureMetadata.stripped(plain.copyOfRange(0, plain.size - 2)))
        assertNull(PictureMetadata.stripped(plain.copyOfRange(0, 40)))
        // A segment that says it is longer than the file.
        assertNull(PictureMetadata.stripped(plain.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0x7F, 0x7F, 1, 2, 3)))
        assertNull(PictureMetadata.stripped(byteArrayOf(1, 2, 3)))
        assertNull(PictureMetadata.stripped(ByteArray(0)))
    }

    /** A PNG chunk of [type] holding [data], with its CRC. */
    private fun chunk(type: String, data: ByteArray): ByteArray {
        val crc = CRC32().apply { update(type.toByteArray(Charsets.ISO_8859_1)); update(data) }.value
        val length = data.size
        return byteArrayOf((length shr 24).toByte(), (length shr 16).toByte(), (length shr 8).toByte(), length.toByte()) +
            type.toByteArray(Charsets.ISO_8859_1) + data +
            byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
    }

    /** The chunk types of a PNG, in order. */
    private fun chunks(png: ByteArray): List<String> {
        val types = ArrayList<String>()
        var i = 8
        while (i + 8 <= png.size) {
            val length = ((png[i].toInt() and 0xFF) shl 24) or ((png[i + 1].toInt() and 0xFF) shl 16) or ((png[i + 2].toInt() and 0xFF) shl 8) or (png[i + 3].toInt() and 0xFF)
            types += String(png, i + 4, 4, Charsets.ISO_8859_1)
            i += 12 + length
        }
        return types
    }

    @Test
    fun `a PNG goes without its text, EXIF, time and private chunks, its pixels and colour chunks the same`() {
        val plain = encoded("png")
        val ihdrEnd = 8 + 25
        val render = plain.copyOfRange(0, ihdrEnd) +
            chunk("sRGB", byteArrayOf(0)) +
            chunk("tEXt", "Software\u0000Blender $secret".toByteArray(Charsets.ISO_8859_1)) +
            chunk("iTXt", "prompt\u0000\u0000\u0000\u0000$secret".toByteArray(Charsets.ISO_8859_1)) +
            chunk("zTXt", "workflow\u0000\u0000xx".toByteArray(Charsets.ISO_8859_1)) +
            chunk("eXIf", "MM\u0000*$secret".toByteArray(Charsets.ISO_8859_1)) +
            chunk("tIME", byteArrayOf(7, 0xEA.toByte(), 11, 19, 6, 36, 0)) +
            chunk("prVt", secret.toByteArray(Charsets.ISO_8859_1)) +
            plain.copyOfRange(ihdrEnd, plain.size) +
            "behind the end $secret".toByteArray(Charsets.ISO_8859_1)
        assertTrue(contains(render, secret))

        val sent = PictureMetadata.stripped(render)!!
        assertFalse(contains(sent, secret))
        assertEquals(listOf("IHDR", "sRGB") + chunks(plain).drop(1), chunks(sent))
        assertArrayEquals(pixels(plain), pixels(sent))
        // Already without any: the same bytes.
        assertArrayEquals(plain, PictureMetadata.stripped(plain))
        // Cut short, or a chunk longer than the file: not sent as it is.
        assertNull(PictureMetadata.stripped(plain.copyOfRange(0, plain.size - 12)))
        assertNull(PictureMetadata.stripped(plain.copyOfRange(0, 8) + byteArrayOf(0x7F, 0, 0, 0) + "IHDR".toByteArray()))
    }

    /** A WebP chunk of [type] holding [data], padded to an even length. */
    private fun riffChunk(type: String, data: ByteArray): ByteArray {
        val size = data.size
        val padded = if (size % 2 == 1) data + byteArrayOf(0) else data
        return type.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte()) + padded
    }

    private fun riff(vararg chunks: ByteArray): ByteArray {
        val body = "WEBP".toByteArray(Charsets.ISO_8859_1) + chunks.fold(ByteArray(0)) { all, c -> all + c }
        val size = body.size
        return "RIFF".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte()) + body
    }

    @Test
    fun `a WebP goes without its EXIF and XMP, and its header no longer says it has them`() {
        // Extended header: colour profile (0x20), EXIF (0x08) and XMP (0x04); a 24 by 36 canvas.
        val header = byteArrayOf(0x2C, 0, 0, 0, 23, 0, 0, 35, 0, 0)
        val picture = byteArrayOf(0x2F, 1, 2, 3, 4, 5, 6)
        val photo = riff(
            riffChunk("VP8X", header),
            riffChunk("ICCP", "colour".toByteArray()),
            riffChunk("VP8L", picture),
            riffChunk("EXIF", "MM\u0000*$secret".toByteArray(Charsets.ISO_8859_1)),
            riffChunk("XMP ", "<x:xmpmeta>$secret</x:xmpmeta>".toByteArray(Charsets.ISO_8859_1))
        )
        val sent = PictureMetadata.stripped(photo)!!
        assertFalse(contains(sent, secret))
        val expected = riff(riffChunk("VP8X", byteArrayOf(0x20, 0, 0, 0, 23, 0, 0, 35, 0, 0)), riffChunk("ICCP", "colour".toByteArray()), riffChunk("VP8L", picture))
        assertArrayEquals(expected, sent)
        // A simple WebP without any is sent as it is; one with no picture in it is not.
        val simple = riff(riffChunk("VP8 ", byteArrayOf(1, 2, 3, 4)))
        assertArrayEquals(simple, PictureMetadata.stripped(simple))
        assertNull(PictureMetadata.stripped(riff(riffChunk("EXIF", byteArrayOf(1, 2)))))
        assertNotNull(PictureMetadata.stripped(riff(riffChunk("VP8L", picture), riffChunk("EXIF", byteArrayOf(1)))))
    }
}
