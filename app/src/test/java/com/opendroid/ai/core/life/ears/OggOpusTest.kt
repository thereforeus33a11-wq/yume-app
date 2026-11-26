package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ears probe's Ogg Opus clip: the phone encoder's packets in pages that any Ogg Opus
 * reader takes (RFC 7845): the two headers on pages of their own, every page's CRC, granule
 * positions that count the samples decoded, the pre-skip among them, and a last page that
 * trims the encoder's padding off the clip's end.
 */
class OggOpusTest {

    private class Page(val flags: Int, val granule: Long, val serial: Int, val sequence: Int, val lacing: IntArray, val body: ByteArray, val crcOk: Boolean)

    private fun pages(file: ByteArray): List<Page> {
        val out = ArrayList<Page>()
        var at = 0
        while (at < file.size) {
            assertEquals("OggS", String(file, at, 4, Charsets.US_ASCII))
            assertEquals("version", 0, file[at + 4].toInt())
            val n = file[at + 26].toInt() and 0xFF
            val lacing = IntArray(n) { file[at + 27 + it].toInt() and 0xFF }
            val size = 27 + n + lacing.sum()
            val page = file.copyOfRange(at, at + size)
            val stored = OggOpus.le32(page, 22)
            for (i in 22..25) page[i] = 0
            out += Page(
                flags = file[at + 5].toInt(),
                granule = OggOpus.le64(file, at + 6),
                serial = OggOpus.le32(file, at + 14),
                sequence = OggOpus.le32(file, at + 18),
                lacing = lacing,
                body = file.copyOfRange(at + 27 + n, at + size),
                crcOk = OggOpus.crc(page) == stored
            )
            at += size
        }
        return out
    }

    /** The packets a page holds, by its lacing values. */
    private fun packets(page: Page): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var at = 0
        var length = 0
        for (v in page.lacing) {
            length += v
            if (v < 255) {
                out += page.body.copyOfRange(at, at + length)
                at += length
                length = 0
            }
        }
        return out
    }

    /** A SILK wide-band 20 ms packet (TOC 0x48) of [size] bytes. */
    private fun packet(size: Int, fill: Int): ByteArray = ByteArray(size) { (fill + it).toByte() }.also { it[0] = 0x48 }

    @Test
    fun `the headers stand alone on the first two pages, then the audio, and the last page closes it`() {
        val input = (0 until 120).map { packet(40 + it % 30, it) }
        val clip = 16_000L * 2 + 500 // 2.03 s at 16 kHz
        val file = OggOpus.file(input, preSkip = 312, inputRate = 16_000, clipSamples = clip, serial = 0x1234)
        val pages = pages(file)
        assertTrue(pages.all { it.crcOk })
        assertTrue(pages.all { it.serial == 0x1234 })
        assertEquals(pages.indices.toList(), pages.map { it.sequence })
        assertEquals("first page opens the stream", 0x02, pages[0].flags)
        assertArrayEquals(OggOpus.head(312, 16_000), pages[0].body)
        assertEquals(0L, pages[0].granule)
        assertArrayEquals(OggOpus.tags(), pages[1].body)
        assertEquals(0, pages[1].flags)
        assertEquals(0L, pages[1].granule)
        val audio = pages.drop(2)
        assertEquals("only the last page closes it", listOf(0x04), audio.map { it.flags }.filter { it != 0 })
        assertEquals(0x04, audio.last().flags)
        // Whole packets, in order, nothing lost.
        val back = audio.flatMap(::packets)
        assertEquals(input.size, back.size)
        input.indices.forEach { assertArrayEquals(input[it], back[it]) }
        // Each page's granule is the samples decoded up to its last packet, the pre-skip among them; at most a second a page.
        var decoded = 0L
        audio.dropLast(1).forEach { page ->
            val samples = packets(page).sumOf { OggOpus.samplesOf(it) }
            assertTrue(samples <= OggOpus.PAGE_SAMPLES)
            decoded += samples
            assertEquals(decoded, page.granule)
        }
        // The last page stops at the clip's end: pre-skip plus 2.03 s at 48 kHz, short of the 2.4 s the packets hold.
        assertEquals(312 + clip * 3, audio.last().granule)
        assertTrue(audio.last().granule < input.size * 960L)
    }

    @Test
    fun `a packet of 255 bytes or more is laced across segments`() {
        val file = OggOpus.file(listOf(packet(600, 1), packet(255, 2), packet(10, 3)), 312, 16_000, 2_000, 7)
        val audio = pages(file).drop(2).single()
        assertArrayEquals(intArrayOf(255, 255, 90, 255, 0, 10), audio.lacing)
        assertEquals(listOf(600, 255, 10), packets(audio).map { it.size })
    }

    @Test
    fun `the identification and comment headers are laid out as RFC 7845 says`() {
        val head = OggOpus.head(312, 16_000)
        assertEquals(19, head.size)
        assertEquals("OpusHead", String(head, 0, 8, Charsets.US_ASCII))
        assertEquals(1, head[8].toInt())
        assertEquals(1, head[9].toInt())
        assertEquals(312, OggOpus.le16(head, 10))
        assertEquals(16_000, OggOpus.le32(head, 12))
        assertEquals(0, OggOpus.le16(head, 16))
        assertEquals(0, head[18].toInt())
        val tags = OggOpus.tags()
        assertEquals("OpusTags", String(tags, 0, 8, Charsets.US_ASCII))
        val vendor = OggOpus.le32(tags, 8)
        assertEquals(OggOpus.VENDOR, String(tags, 12, vendor, Charsets.UTF_8))
        assertEquals("no comments", 0, OggOpus.le32(tags, 12 + vendor))
        assertEquals(tags.size, 16 + vendor)
    }

    @Test
    fun `a packet's length in samples is read off its TOC byte`() {
        assertEquals(960, OggOpus.samplesOf(byteArrayOf(0x48))) // SILK wide-band 20 ms
        assertEquals(480, OggOpus.samplesOf(byteArrayOf(0x40))) // SILK wide-band 10 ms
        assertEquals(2880, OggOpus.samplesOf(byteArrayOf(0x58))) // SILK wide-band 60 ms
        assertEquals(1920, OggOpus.samplesOf(byteArrayOf(0x49))) // two frames of 20 ms
        assertEquals(2880, OggOpus.samplesOf(byteArrayOf(0x4B, 0x03))) // code 3, three frames
        assertEquals(480, OggOpus.samplesOf(byteArrayOf(0x60))) // hybrid 10 ms
        assertEquals(960, OggOpus.samplesOf(byteArrayOf(0x68))) // hybrid 20 ms
        assertEquals(120, OggOpus.samplesOf(byteArrayOf(0x80.toByte()))) // CELT 2.5 ms
        assertEquals(960, OggOpus.samplesOf(byteArrayOf(0xF8.toByte()))) // CELT 20 ms
        assertEquals(0, OggOpus.samplesOf(ByteArray(0)))
        assertEquals(0, OggOpus.samplesOf(byteArrayOf(0x4B)))
    }

    @Test
    fun `the encoder's pre-skip is read from its OpusHead or its delay record`() {
        assertEquals(312, OggOpus.preSkipFrom(OggOpus.head(312, 16_000)))
        val android = "AOPUSHDR".toByteArray() + ByteArray(8).also { it[0] = 19 } + OggOpus.head(156, 16_000)
        assertEquals(156, OggOpus.preSkipFrom(android))
        val delay = "AOPUSDLY".toByteArray() + ByteArray(8).also { it[0] = 8 } + le64(6_500_000)
        assertEquals(312, OggOpus.preSkipFrom(delay))
        assertNull(OggOpus.preSkipFrom("nothing here".toByteArray()))
        assertEquals(312, OpusClip.nanosToSamples(le64(6_500_000)))
        assertNull(OpusClip.nanosToSamples(ByteArray(4)))
    }

    @Test
    fun `the CRC is Ogg's`() {
        assertEquals(0x89A1897F.toInt(), OggOpus.crc("123456789".toByteArray()))
    }

    private fun le64(v: Long) = ByteArray(8) { ((v ushr (8 * it)) and 0xFF).toByte() }
}
