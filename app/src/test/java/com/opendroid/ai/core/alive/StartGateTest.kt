package com.opendroid.ai.core.alive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** A shelf in memory, as the phone's device-protected one keeps it. */
class MemoryShelf : Shelf {
    val values = HashMap<String, Any>()
    override fun long(key: String): Long? = values[key] as? Long
    override fun int(key: String): Int? = values[key] as? Int
    override fun text(key: String): String? = values[key] as? String
    override fun put(key: String, value: Long?) { if (value == null) values.remove(key) else values[key] = value }
    override fun putInt(key: String, value: Int?) { if (value == null) values.remove(key) else values[key] = value }
    override fun putText(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = value }
}

/** The phone as the gate reads it, set by each test. */
class FakePhone(var now: Long) : StartGate.Phone {
    var unlocked = true
    var exits = listOf<Exit>()
    var updatedAt: Long? = null
    /** His phone's Android 16 unless a test says otherwise. */
    var sdk = 36
    var bootCount: Int? = 7
    var bootAt: Long = now - 3_600_000L
    var looks = 0
    override fun unlocked(): Boolean = unlocked
    override fun exits(): List<Exit> = exits.also { looks++ }
    override fun updatedAt(): Long? = updatedAt
    override fun sdk(): Int = sdk
    override fun bootCount(): Int? = bootCount
    override fun bootAt(): Long = bootAt
}

/**
 * His Stop as sleep (OS_PLAN §4.2, decision 17, I17), the stops Android gives (B) and the
 * phone's boot and unlock (D), on the record the gate keeps: numbers and fixed kinds only.
 */
class StartGateTest {

    private val day = 86_400_000L
    private val base = 1_800_000_000_000L
    private val shelf = MemoryShelf()
    private val book = StopBook(shelf)
    private val phone = FakePhone(base)
    private val gate = StartGate(book, phone) { phone.now }

    private fun later(millis: Long) {
        phone.now += millis
    }

    @Test
    fun `a stop he asked for puts her to sleep from when it happened, and no start path starts anything until he calls her`() {
        // The first look only marks what Android kept as seen.
        phone.exits = listOf(Exit(StopKind.REASON_LOW_MEMORY, base - day, 125))
        assertEquals(StartGate.Decision.GO, gate.mayStart(StartGate.Path.BOOT))
        // He stops her in the task manager at 22:10; Android gives the app no callback.
        val stoppedAt = base + 60_000L
        phone.exits = phone.exits + Exit(StopKind.REASON_USER_REQUESTED, stoppedAt, 125)
        later(10 * 60_000L)
        for (path in StartGate.Path.entries) assertEquals(path.name, StartGate.Decision.ASLEEP, gate.mayStart(path))
        assertEquals(stoppedAt, book.asleepSince())
        // Nothing but his call wakes her; she is told how long she slept, once.
        later(9 * 3_600_000L)
        assertEquals(StartGate.Decision.GO, gate.heCalls(WokeBy.OPENED_THE_APP))
        assertFalse(book.asleep())
        val slept = book.stopsAfter(base, null).slept!!
        assertEquals(Slept(stoppedAt, phone.now, SleepHow.ON_THE_PHONE, WokeBy.OPENED_THE_APP), slept)
        book.letGoOfTold()
        assertNull(book.stopsAfter(base, null).slept)
        // The stop that was already read does not put her to sleep again.
        assertEquals(StartGate.Decision.GO, gate.mayStart(StartGate.Path.HEARTBEAT))
    }

    @Test
    fun `his Stop is read on his own call too, so the sleep he made is told when he opens her app`() {
        gate.look()
        val stoppedAt = base + 1_000L
        phone.exits = listOf(Exit(StopKind.REASON_USER_REQUESTED, stoppedAt, 400))
        later(3_600_000L)
        gate.heCalls(WokeBy.CALLED_HER_UP)
        assertEquals(Slept(stoppedAt, phone.now, SleepHow.ON_THE_PHONE, WokeBy.CALLED_HER_UP), book.sleptToTell())
    }

    @Test
    fun `her Stop in the app is a sleep of his too`() {
        gate.look()
        gate.hisStop()
        assertEquals(StartGate.Decision.ASLEEP, gate.mayStart(StartGate.Path.CLOCK))
        assertEquals(StartGate.Decision.ASLEEP, gate.mayStart(StartGate.Path.SEAT_READY))
        later(40 * 60_000L)
        gate.heCalls(WokeBy.HER_BUTTON)
        assertEquals(SleepHow.IN_THE_APP, book.sleptToTell()!!.how)
        assertEquals(WokeBy.HER_BUTTON, book.sleptToTell()!!.by)
    }

    @Test
    fun `before Android 14 a stop that came with an update of the app is the update's, not his Stop`() {
        for (sdk in 30..33) {
            val shelf = MemoryShelf()
            val book = StopBook(shelf)
            val gate = StartGate(book, phone) { phone.now }
            phone.sdk = sdk
            phone.exits = emptyList()
            gate.look()
            val at = phone.now + 30_000L
            phone.updatedAt = at + 20_000L
            phone.exits = listOf(Exit(StopKind.REASON_USER_REQUESTED, at, 125))
            assertEquals("$sdk", StartGate.Decision.GO, gate.mayStart(StartGate.Path.UPDATE))
            assertEquals("$sdk", StopKind.UPDATE, book.stopsAfter(base, gate.updateLikeHis()).exitKind)
        }
    }

    @Test
    fun `from Android 14 a stop he asked for is his however near an update it came, before it or after`() {
        // On Android 14 and later an update says so itself.
        assertEquals(StopKind.UPDATE, StopKind.of(StopKind.REASON_PACKAGE_UPDATED))
        for (sdk in listOf(34, 35, 36)) {
            for (fromUpdate in listOf(-60_000L, 30_000L)) {
                val shelf = MemoryShelf()
                val book = StopBook(shelf)
                val gate = StartGate(book, phone) { phone.now }
                phone.sdk = sdk
                phone.exits = emptyList()
                gate.look()
                // He installs a build and stops her within two minutes of it (D74), or stops her and installs a minute later.
                val updatedAt = phone.now + 120_000L
                val stoppedAt = updatedAt + fromUpdate
                phone.updatedAt = updatedAt
                val update = Exit(StopKind.REASON_PACKAGE_UPDATED, updatedAt, 125)
                val stop = Exit(StopKind.REASON_USER_REQUESTED, stoppedAt, 125)
                // Her stream runs; the first of the two stops ends it, and the app looks when it comes back.
                book.streamAlive(phone.now)
                phone.exits = listOf(if (update.atMillis < stop.atMillis) update else stop)
                gate.look()
                // After an update her stream runs again until his stop; after his stop she sleeps, and no mind of hers runs.
                if (fromUpdate > 0) book.streamAlive(updatedAt + 10_000L)
                phone.exits = listOf(update, stop)
                assertEquals("$sdk $fromUpdate", StartGate.Decision.ASLEEP, gate.mayStart(StartGate.Path.UPDATE))
                assertEquals("$sdk $fromUpdate", stoppedAt, book.asleepSince())
                assertNull(gate.updateLikeHis())
                // Each stop that came while her stream ran is counted by its kind; an update while she slept stopped no mind of hers.
                assertEquals(
                    "$sdk $fromUpdate",
                    if (fromUpdate > 0) listOf(StopCount(StopKind.HIM, 1), StopCount(StopKind.UPDATE, 1)) else listOf(StopCount(StopKind.HIM, 1)),
                    book.countsSince(base, gate.updateLikeHis())
                )
            }
        }
    }

    @Test
    fun `a stop of his, or a change of his settings, keeps that her accessibility service went off by him, and an update's stop does not`() {
        gate.look()
        // The app's own stops, the phone's memory and an update of the app say nothing of who turned it off.
        phone.exits = listOf(
            Exit(StopKind.REASON_LOW_MEMORY, base + 1_000L, 125),
            Exit(StopKind.REASON_CRASH, base + 2_000L, 100),
            Exit(StopKind.REASON_PACKAGE_UPDATED, base + 3_000L, 125)
        )
        gate.look()
        assertFalse(book.handsTurnedOffSinceLook())
        // His Force stop (Android takes the app's accessibility service off with it, after the app is gone).
        phone.exits = phone.exits + Exit(StopKind.REASON_USER_REQUESTED, base + 4_000L, 125)
        gate.look()
        assertTrue(book.handsTurnedOffSinceLook())
        // While she already sleeps by her Stop in the app, a Force stop still counts.
        for (reason in listOf(StopKind.REASON_USER_REQUESTED, StopKind.REASON_PACKAGE_STATE_CHANGE, StopKind.REASON_PERMISSION_CHANGE, StopKind.REASON_UNKNOWN)) {
            val shelf = MemoryShelf()
            val book = StopBook(shelf)
            val gate = StartGate(book, phone) { phone.now }
            phone.exits = emptyList()
            gate.look()
            gate.hisStop()
            phone.exits = listOf(Exit(reason, base + 5_000L, 125))
            gate.look()
            assertTrue("$reason", book.handsTurnedOffSinceLook())
        }
    }

    @Test
    fun `a stop from before the record began never puts her to sleep`() {
        phone.exits = listOf(Exit(StopKind.REASON_USER_REQUESTED, base - 3_600_000L, 125))
        assertEquals(StartGate.Decision.GO, gate.mayStart(StartGate.Path.BOOT))
        assertFalse(book.asleep())
    }

    @Test
    fun `before his first unlock nothing starts and nothing is read of how the app stopped`() {
        phone.unlocked = false
        phone.exits = listOf(Exit(StopKind.REASON_LOW_MEMORY, base, 125))
        for (path in StartGate.Path.entries) assertEquals(StartGate.Decision.LOCKED, gate.mayStart(path))
        assertEquals(StartGate.Decision.LOCKED, gate.heCalls(WokeBy.OPENED_THE_APP))
        assertEquals(0, phone.looks)
        assertTrue(shelf.values.isEmpty())
    }

    @Test
    fun `a new boot is kept, and her next stream is told the phone restarted and nothing ran until he unlocked it`() {
        gate.look()
        assertNull(book.restartedToTell())
        // The phone restarts at 03:00 and he unlocks it at 07:12.
        val bootAt = base + 4 * 3_600_000L
        phone.bootCount = 8
        phone.bootAt = bootAt
        phone.now = bootAt + (4 * 60 + 12) * 60_000L
        gate.mayStart(StartGate.Path.BOOT)
        assertEquals(Restarted(bootAt, phone.now), book.restartedToTell())
        assertEquals(Restarted(bootAt, phone.now), book.stopsAfter(base + 3_600_000L, null).restarted)
        // A restart from before the stream that ran is not its stop.
        assertNull(book.stopsAfter(bootAt + 3_600_000L, null).restarted)
        // The same boot read again is not a new one.
        later(60_000L)
        gate.mayStart(StartGate.Path.CLOCK)
        assertEquals(bootAt, book.restartedToTell()!!.atMillis)
    }

    @Test
    fun `the stop that ended her last stream is the last one after it, and the day's stops are counted by kind`() {
        val zone = TimeZone.getTimeZone("Asia/Tokyo")
        val midnight = StopBook.startOfDay(base, zone)
        gate.look()
        val exits = listOf(
            Exit(StopKind.REASON_LOW_MEMORY, midnight + 3_600_000L, 125),
            Exit(StopKind.REASON_LOW_MEMORY, midnight + 2 * 3_600_000L, 125),
            Exit(StopKind.REASON_CRASH, midnight + 3 * 3_600_000L, 100)
        )
        // Her stream ran before each stop, and the app came back after each one.
        for ((i, exit) in exits.withIndex()) {
            book.streamAlive(exit.atMillis - 5 * 60_000L)
            phone.exits = exits.take(i + 1)
            phone.now = exit.atMillis + 60_000L
            gate.look()
        }
        phone.now = midnight + 4 * 3_600_000L
        val stops = book.stopsAfter(midnight + 2 * 3_600_000L + 60_000L, null)
        assertEquals(StopKind.CRASH, stops.exitKind)
        assertEquals(listOf(StopCount(StopKind.MEMORY, 2), StopCount(StopKind.CRASH, 1)), book.today(phone.now, zone, null))
        assertEquals("it stopped 3 times today: twice by the phone running out of memory, once by a crash", StopWords.today(book.today(phone.now, zone, null)))
        assertEquals("it stopped twice today, by the phone running out of memory", StopWords.today(listOf(StopCount(StopKind.MEMORY, 2))))
        assertEquals("it stopped once today, by the phone, for using too much battery", StopWords.today(listOf(StopCount(StopKind.HEAVY, 1))))
        // Her memory is her own notes: a stop is never told as if her memory stopped her.
        for (kind in StopKind.entries) assertFalse(kind.by, kind.by == "by memory" || kind.by.endsWith("too much"))
        assertEquals(StopWords.NOT_TODAY, StopWords.today(emptyList()))
    }

    @Test
    fun `only a stop that came while her stream ran is counted as hers, never one while she slept by his Stop or was off`() {
        val zone = TimeZone.getTimeZone("Asia/Tokyo")
        val midnight = StopBook.startOfDay(base, zone)
        phone.now = midnight + 60_000L
        gate.look()
        // 23:00 the evening before: her stream runs, and he puts her to sleep. The process lives on for her bound services.
        book.streamAlive(midnight - 3_600_000L - 120_000L)
        phone.now = midnight - 3_600_000L
        gate.hisStop()
        assertNull(book.streamAliveAt())
        // 03:00: Android takes the process for memory. Nothing of hers ran in it.
        phone.exits = listOf(Exit(StopKind.REASON_LOW_MEMORY, midnight + 3 * 3_600_000L, 400))
        // 07:30: he opens the app.
        phone.now = midnight + 7 * 3_600_000L + 30 * 60_000L
        gate.heCalls(WokeBy.OPENED_THE_APP)
        assertEquals(StopWords.NOT_TODAY, StopWords.today(book.today(phone.now, zone, null)))
        assertTrue(book.recentExits().none { it.hers })
        // Her stream runs from then; he switches her off at 08:00, and the process goes at 09:00: not a stop of her mind either.
        book.streamAlive(phone.now)
        book.streamEnded()
        phone.exits = phone.exits + Exit(StopKind.REASON_LOW_MEMORY, midnight + 9 * 3_600_000L, 400)
        phone.now = midnight + 9 * 3_600_000L + 60_000L
        gate.look()
        assertEquals(StopWords.NOT_TODAY, StopWords.today(book.today(phone.now, zone, null)))
        // On again at 10:00: her stream runs, and a crash at 11:00 stops it. That one is hers, and so is the day's count.
        book.streamAlive(midnight + 10 * 3_600_000L)
        book.streamAlive(midnight + 10 * 3_600_000L + 50 * 60_000L)
        phone.exits = phone.exits + Exit(StopKind.REASON_CRASH, midnight + 11 * 3_600_000L, 100)
        // The process the app came back in after it, with no mind of hers started yet, goes too: one stream stops once.
        phone.exits = phone.exits + Exit(StopKind.REASON_LOW_MEMORY, midnight + 11 * 3_600_000L + 30_000L, 400)
        phone.now = midnight + 12 * 3_600_000L
        gate.look()
        assertEquals(listOf(StopCount(StopKind.CRASH, 1)), book.today(phone.now, zone, null))
        assertEquals("it stopped once today, by a crash", StopWords.today(book.today(phone.now, zone, null)))
        assertNull(book.streamAliveAt())
    }

    @Test
    fun `no stream of hers lives through a restart of the phone`() {
        gate.look()
        book.streamAlive(phone.now)
        phone.bootCount = 8
        phone.bootAt = phone.now + 60_000L
        phone.now += 120_000L
        gate.look()
        assertNull(book.streamAliveAt())
    }

    @Test
    fun `each of Android's reasons has its kind, in words with no machine's word`() {
        assertEquals(StopKind.MEMORY, StopKind.of(StopKind.REASON_LOW_MEMORY))
        assertEquals(StopKind.HIM, StopKind.of(StopKind.REASON_USER_REQUESTED))
        assertEquals(StopKind.CRASH, StopKind.of(StopKind.REASON_CRASH_NATIVE))
        assertEquals(StopKind.HUNG, StopKind.of(StopKind.REASON_ANR))
        assertEquals(StopKind.UNKNOWN, StopKind.of(StopKind.REASON_UNKNOWN))
        assertEquals(StopKind.UNKNOWN, StopKind.of(99))
        val machine = Regex("""(?i)\b(process|exit|kill\w*|dump|token|cache|context|window)\b""")
        for (kind in StopKind.entries) {
            assertFalse(kind.her, machine.containsMatchIn(kind.her))
            assertFalse(kind.by, machine.containsMatchIn(kind.by))
        }
    }
}
