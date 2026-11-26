package com.opendroid.ai.core.record

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The sealed file the record lives in: what it keeps, for how long, and what it does with a file it cannot open. */
class PhoneLogTest {

    private val dir: File = Files.createTempDirectory("phone-record").toFile()
    private var now = 1_800_000_000_000L
    private val seal = FakeSeal()

    private fun log(seal: RecordSeal = this.seal, history: PhoneLog.OneTimeImport = PhoneLog.OneTimeImport.NONE) =
        PhoneLog(dir, seal, { now }, history)

    private val file get() = File(dir, PhoneLog.FILE)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `an entry is kept sealed in one file and read back whole`() = runBlocking {
        log().put(textEntry("p1", now - HOUR))
        assertTrue(file.exists())
        // Sealed on the disk: neither who it went to nor what it said is in the clear.
        val onDisk = String(file.readBytes())
        assertFalse(onDisk.contains("Nene"))
        assertFalse(onDisk.contains("running late"))
        // A new process reads it back.
        assertEquals(listOf(textEntry("p1", now - HOUR)), log().entries())
        // No file is left beside it.
        assertEquals(listOf(PhoneLog.FILE), dir.list()!!.toList())
    }

    @Test
    fun `an entry with the id of one already kept takes its place`() = runBlocking {
        val record = log()
        record.put(textEntry("p1", now - HOUR, end = StepEnd.INTERRUPTED))
        record.put(textEntry("p2", now - HOUR + 1))
        record.put(textEntry("p1", now - HOUR, end = StepEnd.DONE))
        val kept = log().entries()
        assertEquals(listOf("p1", "p2"), kept.map { it.id })
        assertEquals(StepEnd.DONE, kept.first().steps.single().end)
    }

    @Test
    fun `it keeps 600 entries at most, and the oldest goes first`() = runBlocking {
        val record = log()
        repeat(PhoneLog.MAX_ENTRIES + 1) { i -> record.put(textEntry("p$i", now - DAY + i * 1000L)) }
        val kept = log().entries()
        assertEquals(600, kept.size)
        assertEquals("p1", kept.first().id)
        assertEquals("p600", kept.last().id)
    }

    @Test
    fun `nothing older than 30 days is kept, on a write or on a read`() = runBlocking {
        val record = log()
        record.put(textEntry("old", now - 31 * DAY))
        record.put(textEntry("new", now - HOUR))
        assertEquals(listOf("new"), log().entries().map { it.id })

        // An entry that ages out while the record stands is dropped when it is next read.
        record.put(textEntry("aging", now - 29 * DAY))
        assertEquals(listOf("aging", "new"), log().entries().map { it.id })
        now += 2 * DAY
        val later = log()
        assertEquals(listOf("new"), later.entries().map { it.id })
        // And the file no longer holds it either.
        assertEquals(listOf("new"), PhoneLog(dir, seal, { now - 2 * DAY }).entries().map { it.id })
    }

    /** The files set aside, under a name of their own each. */
    private fun setAside(): List<File> =
        dir.listFiles { f: File -> f.name.startsWith(PhoneLog.FILE + PhoneLog.BAD_SUFFIX) }.orEmpty().toList()

    @Test
    fun `a file that cannot be opened is set aside and the record starts again`() = runBlocking {
        log().put(textEntry("p1", now - HOUR))
        // After a reinstall the key is gone: the record cannot be opened.
        val gone = PhoneLog(dir, KeyGoneSeal(), { now })
        assertEquals(emptyList<PhoneLogEntry>(), gone.entries())
        assertEquals(1, setAside().size)
        assertFalse(file.exists())
        gone.put(textEntry("p2", now))
        assertTrue(file.exists())

        // A file that is not a record at all goes the same way, and nothing throws. It does
        // not take the place of the one set aside before: that one opens again under this
        // seal's key, and what it held comes back.
        file.writeBytes("not a record".toByteArray())
        val fresh = log()
        assertEquals(listOf("p1"), fresh.entries().map { it.id })
        assertEquals(1, setAside().size)
        fresh.put(textEntry("p3", now))
        assertEquals(listOf("p1", "p3"), log().entries().map { it.id })
    }

    @Test
    fun `a sealed file whose contents are not a record is set aside too`() = runBlocking {
        dir.mkdirs()
        file.writeBytes(seal.seal("{ not json".toByteArray()))
        assertEquals(emptyList<PhoneLogEntry>(), log().entries())
        assertEquals(1, setAside().size)
    }

    @Test
    fun `a keystore that does not answer once sets nothing aside and loses nothing`() = runBlocking {
        log().put(textEntry("p1", now - HOUR))
        val hiccup = HiccupSeal(failures = 1)
        val record = PhoneLog(dir, hiccup, { now })

        // The first open fails: it reads as empty this time, and the file is left as it is.
        assertEquals(emptyList<PhoneLogEntry>(), record.entries())
        assertTrue(file.exists())
        assertTrue(setAside().isEmpty())
        // The next call opens it, with the month it holds.
        record.put(textEntry("p2", now))
        assertEquals(listOf("p1", "p2"), record.entries().map { it.id })
        assertEquals(listOf("p1", "p2"), log().entries().map { it.id })
    }

    @Test
    fun `an entry put while the record cannot be opened waits, and is written once it can be`() = runBlocking {
        log().put(textEntry("p1", now - HOUR))
        val hiccup = HiccupSeal(failures = 1)
        val record = PhoneLog(dir, hiccup, { now })

        record.put(textEntry("p2", now))
        // Nothing was written over the record that could not be opened.
        assertEquals(listOf("p1"), log().entries().map { it.id })
        assertEquals(listOf("p1", "p2"), record.entries().map { it.id })
        assertEquals(listOf("p1", "p2"), log().entries().map { it.id })
    }

    @Test
    fun `a record that keeps failing to open is set aside, and comes back once it opens`() = runBlocking {
        log().put(textEntry("p1", now - HOUR))
        val stuck = HiccupSeal(failures = PhoneLog.STUCK_AFTER)
        val record = PhoneLog(dir, stuck, { now })
        repeat(PhoneLog.STUCK_AFTER - 1) { record.entries() }
        // The Keystore answers again for sealing, not yet for this file: the new entry is not lost.
        stuck.failures = 1
        record.put(textEntry("p2", now))
        assertEquals(1, setAside().size)
        assertEquals(listOf("p2"), record.entries().map { it.id })

        // A later open brings what was set aside back, and takes the file away.
        assertEquals(listOf("p1", "p2"), log().entries().map { it.id })
        assertTrue(setAside().isEmpty())
    }

    @Test
    fun `only real damage counts as damage`() {
        assertTrue(PhoneLog.damaged(javax.crypto.AEADBadTagException()))
        assertTrue(PhoneLog.damaged(java.security.GeneralSecurityException(javax.crypto.AEADBadTagException())))
        assertTrue(PhoneLog.damaged(kotlinx.serialization.SerializationException("not a record")))
        assertFalse(PhoneLog.damaged(java.security.GeneralSecurityException(java.security.ProviderException("busy"))))
        assertFalse(PhoneLog.damaged(java.security.KeyStoreException("busy")))
        assertFalse(PhoneLog.damaged(java.io.IOException("read failed")))
    }

    @Test
    fun `no more than a few files are kept set aside`() = runBlocking {
        repeat(PhoneLog.MAX_SET_ASIDE + 2) { i ->
            dir.mkdirs()
            file.writeBytes("not a record $i".toByteArray())
            now += 1_000
            log().entries()
        }
        assertEquals(PhoneLog.MAX_SET_ASIDE, setAside().size)
    }

    @Test
    fun `a seal that fails to write loses the entry and throws nothing`() = runBlocking {
        val broken = object : RecordSeal {
            override fun seal(plain: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
            override fun open(sealed: ByteArray): ByteArray = sealed
        }
        PhoneLog(dir, broken, { now }).put(textEntry("p1", now))
        assertFalse(file.exists())
    }

    @Test
    fun `every text is cut to what the record keeps`() = runBlocking {
        val long = "x".repeat(5000)
        log().put(textEntry("p1", now, words = long, why = long))
        val kept = log().entries().single()
        assertEquals(PhoneLogEntry.MAX_WHY_CHARS, kept.why!!.length)
        assertTrue(kept.why!!.endsWith(PhoneLogEntry.CUT_MARK))
        assertEquals(PhoneLogEntry.MAX_WORDS_CHARS, kept.steps.single().words.single().text.length)
    }

    /** An import that answers until it is told it is done, as the app's does with its flag. */
    private class CountingImport(private val entries: List<PhoneLogEntry>) : PhoneLog.OneTimeImport {
        var asked = 0
        var doneCalls = 0
        override suspend fun pending(nowMillis: Long): List<PhoneLogEntry>? {
            asked++
            return if (doneCalls > 0) null else entries
        }
        override fun done() {
            doneCalls++
        }
    }

    @Test
    fun `the older history is brought in once, the first time the record is opened`() = runBlocking {
        val history = CountingImport(listOf(textEntry("imported-plan-a", now - 3 * DAY, who = Starter.IMPORTED, why = null, how = null)))
        val record = log(history = history)
        record.put(textEntry("p1", now))
        assertEquals(listOf("imported-plan-a", "p1"), record.entries().map { it.id })
        assertEquals(1, history.asked)
        assertEquals(1, history.doneCalls)

        // The next process asks again, and is told it is done: nothing is brought in twice.
        val next = log(history = history)
        assertEquals(listOf("imported-plan-a", "p1"), next.entries().map { it.id })
        assertEquals(2, history.asked)
        assertEquals(1, history.doneCalls)
    }

    @Test
    fun `an import whose entries could not be written is not marked done`() = runBlocking {
        val history = CountingImport(listOf(textEntry("imported-plan-a", now - DAY, who = Starter.IMPORTED)))
        val broken = object : RecordSeal {
            override fun seal(plain: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
            override fun open(sealed: ByteArray): ByteArray = sealed
        }
        PhoneLog(dir, broken, { now }, history).entries()
        assertEquals(0, history.doneCalls)
    }
}
