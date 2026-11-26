package com.opendroid.ai.core.llm

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Her stream id: one a day, the same all day and after a restart, and saying nothing about anyone. */
class HerStreamIdTest {

    private val folder: File = Files.createTempDirectory("her-stream-id").toFile()
    private val seedFile = File(File(folder, "persona"), "stream_seed")
    private val tokyo = ZoneId.of("Asia/Tokyo")

    private fun ids(zone: ZoneId = tokyo, file: File? = seedFile) = HerStreamId({ file }, { zone })

    /** Epoch millis of [hour]:[minute] on [day] where [zone] is. */
    private fun at(day: String, hour: Int, minute: Int = 0, zone: ZoneId = tokyo): Long =
        LocalDate.parse(day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `one id all day, a new one the next day where she is`() {
        val ids = ids()
        val morning = ids.at(at("2026-11-21", 0, 1))
        assertEquals(morning, ids.at(at("2026-11-21", 23, 59)))
        assertNotEquals(morning, ids.at(at("2026-11-22", 0, 0)))
        // The day is hers, by her clock: 23:30 in Tokyo is the next day there already.
        assertEquals(ids.at(at("2026-11-22", 9)), ids.at(at("2026-11-21", 23, 30, ZoneOffset.UTC)))
        assertTrue(morning.matches(Regex("her-[0-9a-f]{24}")))
    }

    @Test
    fun `the seed is made once and kept, so the id holds after the app starts again`() {
        val first = ids().at(at("2026-11-21", 12))
        assertTrue(seedFile.isFile)
        val seed = seedFile.readText()
        assertTrue(seed.matches(Regex("[0-9a-f]{32}")))

        assertEquals(first, ids().at(at("2026-11-21", 18)))
        assertEquals(seed, seedFile.readText())
        // The id does not carry the seed or the date.
        assertFalse(first.contains(seed.take(8)))
        assertFalse(first.contains("2026"))
    }

    @Test
    fun `another phone's seed gives another id on the same day`() {
        val elsewhere = File(Files.createTempDirectory("her-stream-other").toFile(), "stream_seed")
        val noon = at("2026-11-21", 12)
        assertNotEquals(ids().at(noon), ids(file = elsewhere).at(noon))
        // From a known seed the id is fixed.
        assertEquals(
            HerStreamId.forDay("0123456789abcdef0123456789abcdef", LocalDate.parse("2026-11-21")),
            HerStreamId.forDay("0123456789abcdef0123456789abcdef", LocalDate.parse("2026-11-21"))
        )
    }

    @Test
    fun `a seed that cannot be read is made again, and one that cannot be kept still holds for the run`() {
        seedFile.parentFile!!.mkdirs()
        seedFile.writeText("not a seed")
        val noon = at("2026-11-21", 12)
        val id = ids().at(noon)
        assertTrue(seedFile.readText().matches(Regex("[0-9a-f]{32}")))
        assertEquals(id, ids().at(noon))

        // Where nothing can be written, the id is stable for as long as this run lasts.
        val blocked = File(folder, "a-file").also { it.writeText("x") }
        val unkept = ids(file = File(blocked, "stream_seed"))
        assertEquals(unkept.at(noon), unkept.at(noon + 3_600_000))
        val forThisRun = HerStreamId.forThisRun { tokyo }
        assertEquals(forThisRun.at(noon), forThisRun.at(noon + 60_000))
    }
}
