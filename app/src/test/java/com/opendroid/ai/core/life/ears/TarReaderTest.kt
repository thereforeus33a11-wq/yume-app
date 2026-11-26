package com.opendroid.ai.core.life.ears

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** The tar reader: entries by name and size, long names, pax paths, checksums. */
class TarReaderTest {

    private fun header(name: String, size: Int, type: Char = '0', ustarPrefix: String = ""): ByteArray {
        val h = ByteArray(512)
        fun put(off: Int, s: String) = s.toByteArray(Charsets.UTF_8).copyInto(h, off)
        put(0, name)
        put(100, "0000644\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(size))
        put(136, "00000000000\u0000")
        h[156] = type.code.toByte()
        put(257, "ustar\u0000")
        put(263, "00")
        if (ustarPrefix.isNotEmpty()) put(345, ustarPrefix)
        for (i in 148 until 156) h[i] = ' '.code.toByte()
        val sum = h.sumOf { it.toInt() and 0xff }
        put(148, "%06o\u0000 ".format(sum))
        return h
    }

    private fun entry(out: ByteArrayOutputStream, name: String, content: ByteArray, type: Char = '0', prefix: String = "") {
        out.write(header(name, content.size, type, prefix))
        out.write(content)
        out.write(ByteArray((512 - content.size % 512) % 512))
    }

    private fun read(t: TarReader): ByteArray {
        val out = ByteArrayOutputStream()
        val b = ByteArray(7)
        while (true) {
            val n = t.read(b, 0, b.size)
            if (n < 0) break
            out.write(b, 0, n)
        }
        return out.toByteArray()
    }

    @Test
    fun `entries come with their names, sizes and contents, read or skipped`() {
        val out = ByteArrayOutputStream()
        entry(out, "dir/", ByteArray(0), type = '5')
        entry(out, "dir/a.bin", ByteArray(1000) { it.toByte() })
        entry(out, "dir/b.txt", "hello".toByteArray())
        out.write(ByteArray(1024))
        val t = TarReader(ByteArrayInputStream(out.toByteArray()))
        val d = t.next()!!
        assertEquals("dir/", d.name)
        assertFalse(d.isFile)
        val a = t.next()!!
        assertEquals("dir/a.bin" to 1000L, a.name to a.size)
        assertTrue(a.isFile)
        // a.bin is not read: it is skipped.
        val b = t.next()!!
        assertEquals("dir/b.txt", b.name)
        assertEquals("hello", String(read(t)))
        assertNull(t.next())
    }

    @Test
    fun `a GNU long name and a pax path name the entry after them`() {
        val out = ByteArrayOutputStream()
        val long = "x".repeat(150) + "/model.onnx"
        entry(out, "././@LongLink", (long + "\u0000").toByteArray(), type = 'L')
        entry(out, "short", "1".toByteArray())
        val record = "path=pax/name.txt\n"
        val length = record.length + 3
        entry(out, "PaxHeader", "$length $record".toByteArray(), type = 'x')
        entry(out, "truncated", "2".toByteArray())
        entry(out, "name.txt", "3".toByteArray(), prefix = "with/prefix")
        out.write(ByteArray(1024))
        val t = TarReader(ByteArrayInputStream(out.toByteArray()))
        assertEquals(long, t.next()!!.name)
        assertEquals("pax/name.txt", t.next()!!.name)
        assertEquals("with/prefix/name.txt", t.next()!!.name)
        assertNull(t.next())
    }

    @Test
    fun `a damaged header is refused`() {
        val out = ByteArrayOutputStream()
        entry(out, "a", "1".toByteArray())
        val bytes = out.toByteArray()
        bytes[3] = 'z'.code.toByte()
        assertThrows(IOException::class.java) { TarReader(ByteArrayInputStream(bytes)).next() }
    }

    @Test
    fun `an archive that ends inside an entry fails`() {
        val out = ByteArrayOutputStream()
        out.write(header("a", 5000))
        out.write(ByteArray(100))
        val t = TarReader(ByteArrayInputStream(out.toByteArray()))
        t.next()
        assertThrows(IOException::class.java) { read(t) }
    }
}
