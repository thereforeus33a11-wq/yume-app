package com.opendroid.ai.core.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Her log: entries with times, where, titles and counts, bounded, a leftover RUNNING entry
 * closed on the next start, and the I8 rule that her thoughts, notes, feel lines and page
 * text never get into it or into the status lines.
 */
class HerLogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val minute = 60_000L
    private val day = 24 * 60 * minute
    private var now = 1_800_000_000_000L

    private fun log(file: File = File(folder.root, "persona/her_log.json")) = HerLog({ file }, { now })

    @Test
    fun `an outing is RUNNING until it ends, and keeps titles, searches and counts`() {
        val log = log()
        val id = log.start(HerLog.Kind.READ, "ja.wikipedia.org")
        assertEquals(HerLog.EndedBy.RUNNING, log.entries().single().endedBy)
        val tally = HerLog.Tally()
        tally.searched("egg magazine")
        tally.opened("egg (雑誌)", "ja.wikipedia.org")
        tally.called()
        tally.called()
        now += 7 * minute
        log.end(id, HerLog.EndedBy.DONE, tally)

        val entry = log.entries().single()
        assertEquals(HerLog.EndedBy.DONE, entry.endedBy)
        assertEquals(now, entry.endedAt)
        assertEquals(listOf("search: egg magazine", "egg (雑誌)"), entry.what)
        assertEquals(1, entry.counts[HerLog.Tally.OPENED])
        assertEquals(1, entry.counts[HerLog.Tally.SEARCHES])
        assertEquals(2, entry.calls)
    }

    @Test
    fun `a leftover RUNNING entry is closed as broken off when the service starts again`() {
        val file = File(folder.root, "persona/her_log.json")
        log(file).start(HerLog.Kind.NEWS, "news.yahoo.co.jp")
        val again = log(file)
        assertEquals(1, again.closeLeftovers())
        assertEquals(HerLog.EndedBy.BROKE_OFF, again.entries().single().endedBy)
        assertEquals(0, again.closeLeftovers())
    }

    @Test
    fun `an ordinary start reads the log and writes nothing, and a log that cannot be read is never written over`() {
        val file = File(folder.root, "persona/her_log.json")
        log(file).notStarted(HerLog.NotStarted.BUSY)
        file.setLastModified(1_000L)
        // No entry left RUNNING: the start leaves the file as it is.
        assertEquals(0, log(file).closeLeftovers())
        assertEquals(1_000L, file.lastModified())

        // A log this version cannot read (damaged, or written by a later one) is not emptied by the start.
        file.writeText("{ not a log")
        val damaged = log(file)
        assertEquals(0, damaged.closeLeftovers())
        assertEquals("{ not a log", file.readText())
        // The next entry is written in a log of its own, and the unread one is set aside, not lost.
        damaged.notStarted(HerLog.NotStarted.BUSY)
        assertEquals(listOf(HerLog.NotStarted.BUSY), log(file).entries().map { it.notStarted })
        val aside = file.parentFile!!.listFiles()!!.filter { it.name.startsWith("her_log.json.unread-") }
        assertEquals(listOf("{ not a log"), aside.map { it.readText() })
        // Clear takes the set-aside log too.
        damaged.clear()
        assertTrue(file.parentFile!!.listFiles()!!.none { it.name.startsWith("her_log.json.unread-") })
        assertTrue(log(file).entries().isEmpty())
    }

    @Test
    fun `entries are kept 90 days and 2000 at most`() {
        val log = log()
        log.notStarted(HerLog.NotStarted.NOT_READ)
        now += 91 * day
        log.notStarted(HerLog.NotStarted.BUSY)
        assertEquals(listOf(HerLog.NotStarted.BUSY), log.entries().map { it.notStarted })

        val many = (1..2_100).map { HerLog.Entry(id = "$it", startedAt = now, endedAt = now, kind = HerLog.Kind.READ, endedBy = HerLog.EndedBy.DONE) }
        val bounded = HerLog.bounded(many, now)
        assertEquals(HerLog.MAX_ENTRIES, bounded.size)
        assertEquals("2100", bounded.last().id)
    }

    @Test
    fun `at most ten titles are kept, each cut short`() {
        val tally = HerLog.Tally()
        repeat(14) { tally.opened("title $it " + "x".repeat(300), "site") }
        val entry = tally.into(HerLog.Entry(id = "1", startedAt = now, kind = HerLog.Kind.READ))
        assertEquals(HerLog.MAX_WHAT, entry.what.size)
        assertTrue(entry.what.all { it.length <= 120 })
        assertEquals(14, entry.counts[HerLog.Tally.OPENED])
    }

    @Test
    fun `the status lines count outings and kid skips, and say what she is doing now`() {
        val log = log()
        repeat(3) { log.end(log.start(HerLog.Kind.READ, "en.wikipedia.org"), HerLog.EndedBy.DONE) }
        val news = log.start(HerLog.Kind.NEWS, "news.yahoo.co.jp")
        val tally = HerLog.Tally().apply {
            refused(HerLog.KID_PREFIX + "TEEN")
            refused(HerLog.KID_PREFIX + "CHILD")
            refused(HerLog.KID_PREFIX + "UNCHECKED")
            refused("robots")
        }
        log.end(news, HerLog.EndedBy.DONE, tally)
        assertEquals("Outings in 24 h: 4 (reading 3, news 1).", HerLog.outingsLine(log.entries(), now))
        assertEquals("Kids skipped in 24 h: 3.", HerLog.kidsLine(log.entries(), now))
        assertNull(HerLog.outingsLine(emptyList(), now))
        assertNull(HerLog.kidsLine(emptyList(), now))

        val doing = HerNow.Now.Doing(HerLog.Kind.READ, "ja.wikipedia.org", now - 3 * minute)
        assertEquals("Yume · reading · ja.wikipedia.org · 3 min", HerNow.notificationText(doing, now))
        assertEquals("Now: reading (3 min).", HerNow.statusLine(doing, now))
        assertEquals("Now: no outing.", HerNow.statusLine(HerNow.Now.Nothing, now))
        assertNull(HerNow.notificationText(HerNow.Now.Nothing, now))
    }

    @Test
    fun `HerNow follows what she does`() {
        val herNow = HerNow()
        herNow.doing(HerLog.Kind.NEWS, "news.google.com", now)
        val doing = herNow.now.value as HerNow.Now.Doing
        // Nothing on the shade says she waits on him: his talk never pauses her outing.
        assertFalse(HerNow.notificationText(doing, now)!!.contains("waiting"))
        herNow.nothing()
        assertEquals(HerNow.Now.Nothing, herNow.now.value)
    }

    // ── I8 ───────────────────────────────────────────────────────────────────────────

    @Test
    fun `I8 - her thoughts, notes, feel and wonder lines and page text never reach the log or the status lines`() {
        val file = File(folder.root, "persona/her_log.json")
        val log = log(file)
        val pageText = "SENTINEL_PAGE the page said this"
        val reply = """
            SENTINEL_THOUGHT this one is so dumb www
            << SENTINEL_KEPT and another thought
            note: opinion | egg-mag | SENTINEL_NOTE egg was the bible
            feel: SENTINEL_FEEL smug | some
            wonder: SENTINEL_WONDER who started ganguro
            say: SENTINEL_SAID oi, egg had a reboot
            >> SENTINEL_COMMAND open settings
            do: open 2
        """.trimIndent()
        val step = OutingStep.parse(reply)
        assertTrue(step.thought.contains("SENTINEL_THOUGHT"))
        assertEquals(1, step.notes.size)

        val id = log.start(HerLog.Kind.READ, "ja.wikipedia.org")
        val tally = HerLog.Tally()
        tally.step(step)
        tally.opened("egg (雑誌)", "ja.wikipedia.org")
        log.update(id, tally)
        log.end(id, HerLog.EndedBy.DONE, tally)

        val written = file.readText()
        val lines = listOfNotNull(
            HerLog.outingsLine(log.entries(), now),
            HerLog.kidsLine(log.entries(), now),
            HerNow.statusLine(HerNow.Now.Doing(HerLog.Kind.READ, "ja.wikipedia.org", now), now)
        ).joinToString("\n")
        for (sentinel in listOf("SENTINEL_PAGE", "SENTINEL_THOUGHT", "SENTINEL_KEPT", "SENTINEL_NOTE", "SENTINEL_FEEL", "SENTINEL_WONDER", "SENTINEL_SAID", "SENTINEL_COMMAND")) {
            assertFalse("$sentinel in the log file", written.contains(sentinel))
            assertFalse("$sentinel in the status lines", lines.contains(sentinel))
        }
        assertFalse(written.contains(pageText))
        val entry = log.entries().single()
        assertEquals(1, entry.counts[HerLog.Tally.NOTES])
        assertEquals(1, entry.counts[HerLog.Tally.SAID])
        assertEquals(1, entry.refusals[HerLog.Tally.COMMAND_NOT_RUN])
    }
}
