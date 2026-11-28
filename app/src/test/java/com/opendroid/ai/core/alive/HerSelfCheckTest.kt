package com.opendroid.ai.core.alive

import com.opendroid.ai.core.life.HerDrafts
import com.opendroid.ai.core.life.inner.Drives
import com.opendroid.ai.core.life.inner.OwnWriting
import com.opendroid.ai.core.life.inner.PhoneCuriosity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.28: no failure of hers is silent; the self-check says each in her first person, with the tap that fixes it. */
class HerSelfCheckTest {

    private fun facts(
        routeRefused: Boolean = false,
        keyMissing: Boolean = false,
        battery: Boolean? = true,
        asleep: Boolean = false,
        service: Boolean = true,
        mind: Boolean = true,
        bucket: Int? = 10,
        entries: Map<HerHealth.Part, HerHealth.Entry> = emptyMap()
    ) = HerSelfCheck.Facts(
        now = 10_000_000L, personaOn = true, serviceRunning = service, mindRunning = mind, asleepByStop = asleep,
        batteryExempt = battery, runsInBackground = true, exactAlarms = true, standbyBucket = bucket,
        routeRefused = routeRefused, routeWhere = "api.venice.ai", keyMissing = keyMissing, handsOn = true, ownTimeOn = true,
        entries = entries
    )

    @Test
    fun `a refused route, a missing key, battery limits and a sleep by a stop are each a problem with its fix`() {
        val lines = HerSelfCheck.lines(facts(routeRefused = true, keyMissing = true, battery = false, asleep = true, bucket = 40))
        assertTrue(lines.any { it.problem && it.fix == HerSelfCheck.Fix.HOSTED_NOTICE && it.text.contains("api.venice.ai") && it.text.startsWith("I cannot think") })
        assertTrue(lines.any { it.problem && it.fix == HerSelfCheck.Fix.BRAIN_SETTINGS })
        assertTrue(lines.any { it.problem && it.fix == HerSelfCheck.Fix.BATTERY && it.text.contains("optimising my battery") })
        assertTrue(lines.any { it.problem && it.text.contains("asleep because the phone recorded a stop") })
        assertTrue(lines.any { it.problem && it.text.contains("Never sleeping apps") })
        // Problems come first.
        assertTrue(lines.takeWhile { it.problem }.size == lines.count { it.problem })
    }

    @Test
    fun `a failure kept by a part is shown with when it last went right, and writers that never wrote say why`() {
        HerHealth.clear()
        HerHealth.clock = { 1_000L }
        HerHealth.ok(HerHealth.Part.BRAIN, "my last beat came back")
        HerHealth.clock = { 4_000_000L }
        HerHealth.fail(HerHealth.Part.BRAIN, "my last beat did not go through: the service declined it")
        val entry = HerHealth.get(HerHealth.Part.BRAIN)!!
        assertFalse(entry.ok)
        assertEquals(1_000L, entry.lastOkAt)
        val lines = HerSelfCheck.lines(facts(entries = HerHealth.entries.value))
        assertTrue(lines.any { it.problem && it.text.startsWith("My brain") && it.text.contains("did not go through") && it.text.contains("last went right") })
        assertTrue(lines.any { !it.problem && it.text.startsWith("My notebook: nothing yet. Everything I write comes from my beats") })
        HerHealth.clear()
        HerHealth.clock = System::currentTimeMillis
    }

    @Test
    fun `nothing in the way says so`() {
        val lines = HerSelfCheck.lines(facts())
        assertEquals("Nothing is stopping me that I can see.", lines.first().text)
        assertTrue(lines.none { it.problem })
    }

    @Test
    fun `a draft is held once, approved or thrown away, and never more than that`() {
        HerDrafts.clear()
        val d = HerDrafts.hold("TikTok", "writing a comment", "a cat video", "so cute")
        HerDrafts.hold("TikTok", "writing a comment", "a cat video", "so cute")
        assertEquals(1, HerDrafts.waiting().size)
        HerDrafts.approve(d.id)
        assertEquals(0, HerDrafts.waiting().size)
        assertEquals(HerDrafts.Status.APPROVED, HerDrafts.drafts.value.single().status)
        assertTrue(HerDrafts.told("a like or a dislike").contains("nothing of it is done in the app"))
        HerDrafts.clear()
    }

    @Test
    fun `an idea for her hands comes from her drives at a person's pace, and not while tired or without hands`() {
        val bored = mapOf(Drives.Drive.BOREDOM to 0.8)
        assertTrue(PhoneCuriosity.idea(bored, 0.0, emptyList(), true).contains("go: scroll"))
        val curious = mapOf(Drives.Drive.CURIOSITY to 0.9)
        assertTrue(PhoneCuriosity.idea(curious, 0.0, listOf("gyaru"), true).contains("go: watch YouTube gyaru"))
        assertTrue(PhoneCuriosity.idea(mapOf(Drives.Drive.BOREDOM to 0.5), -0.6, emptyList(), true).contains("listen"))
        assertEquals("", PhoneCuriosity.idea(mapOf(Drives.Drive.BOREDOM to 0.2), 0.0, emptyList(), true))
        assertEquals("", PhoneCuriosity.idea(bored, 0.0, emptyList(), false))
        assertEquals("", PhoneCuriosity.idea(bored + (Drives.Drive.REST to 0.9), 0.0, emptyList(), true))
        assertTrue(PhoneCuriosity.idea(bored, 0.0, emptyList(), null).contains("only be a draft for him"))
        assertTrue(PhoneCuriosity.due(0L, 0L))
        assertFalse(PhoneCuriosity.due(10 * 60_000L, 1L))
        assertTrue(PhoneCuriosity.due(PhoneCuriosity.EVERY_MILLIS + 2L, 1L))
    }

    @Test
    fun `her own writing is japanese first, english for him or by her choice`() {
        assertTrue(OwnWriting.STREAM_LINE.contains("japanese first"))
        assertTrue(OwnWriting.STREAM_LINE.contains("english goes in what i say or write to him"))
        assertTrue(OwnWriting.SLEEP_LINE.contains("Japanese first"))
    }
}
