package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.persona.AffectModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InnerLifeTest {

    @get:Rule val tmp = TemporaryFolder()
    private val hour = 3_600_000L
    private var now = 1_000_000_000_000L

    private fun life(dir: java.io.File? = tmp.root) = InnerLife(dir) { now }

    @Test
    fun `what she lived is kept on the phone and found again after a restart`() {
        val a = life()
        a.heSpoke("the ramen place near shibuya was shut", now)
        a.outingEnded("find ramen shibuya", won = true, steps = 5, now = now)
        a.learn("ramen", "Tonkotsu is a pork bone broth from Fukuoka", now)
        a.said("so me honestly", now)
        a.flush()
        val b = life()
        now += hour
        val text = b.lines(now, cueWords = setOf("ramen", "shibuya"))
        assertTrue(text, text.contains("you remember") || text.contains("you know"))
        assertEquals(1, b.view(now).knows)
        assertTrue(b.view(now).memories.isNotEmpty())
    }

    @Test
    fun `most of what the eyes find is not put in front of her and she misses more when taken up`() {
        val l = life(null)
        val p = Attention.Percept(Attention.Sense.SIGHT, "sight:changed", 0.5, words = "weather news widget")
        var attended = 0
        repeat(10) { now += 20_000; if (l.gateSight(p, "find ramen", load = 0.9, now = now).fate == Attention.Fate.ATTENDED) attended++ }
        assertEquals(0, attended)
        val onTask = Attention.Percept(Attention.Sense.SIGHT, "sight:changed2", 0.5, words = "ramen shops open")
        assertEquals(Attention.Fate.ATTENDED, l.gateSight(onTask, "find ramen", load = 0.9, now = now + 1000).fate)
    }

    @Test
    fun `a long silence builds her wish for him and his message eases it`() {
        val l = life(null)
        l.heSpoke("hey", now)
        now += 20 * hour
        val before = l.driveLevels(now)[Drives.Drive.SOCIAL]!!
        assertTrue(before > 0.5)
        l.heSpoke("im back", now)
        assertTrue(l.driveLevels(now)[Drives.Drive.SOCIAL]!! < before)
    }

    @Test
    fun `her sense of sound does nothing without his agreement and her drives urge only past their line`() {
        val l = life(null)
        val loud = FloatArray(1600) { (Math.sin(it * 0.3) * 0.3).toFloat() }
        repeat(30) { now += 100; l.hear(loud, loud.size, true, false, now) }
        assertTrue(l.hearing.recent().isEmpty())
        l.sceneConsent = true
        repeat(60) { now += 100; l.hear(loud, loud.size, true, false, now) }
        assertTrue(l.view(now).sceneOn)
        var urged = false
        l.onUrge = { urged = true }
        now += 30 * hour
        l.gateSight(Attention.Percept(Attention.Sense.SIGHT, "sight:x", 0.1), "", 0.0, now)
        Thread.sleep(100)
        assertTrue(urged)
    }

    @Test
    fun `a draft that reads like a document is reread and consolidation compresses old days`() {
        val l = life(null)
        val doc = "Steps:\n1. one\n2. two\n3. three\n- a\n- b\n**bold**\n" + "x".repeat(500)
        val v = l.deliberate(doc, answering = true, recentSent = emptyList(), minutesSinceSpoke = 5.0, now = now)
        assertTrue(v.act != InnerSpeech.Act.SEND)
        l.heSpoke("long talk about the festival last night", now)
        now += 40L * 24 * hour
        l.consolidate(now)
        assertTrue(l.view(now).memories.all { it.length <= 120 })
    }

    @Test
    fun `telemetry is off by default and writes numbers only once he turns it on`() {
        val l = life()
        l.deliberate("hi", true, emptyList(), 5.0, now)
        assertFalse(l.telemetry.exportFile() != null)
        l.telemetryOn = true
        l.deliberate("hi again", true, emptyList(), 5.0, now)
        val f = l.telemetry.exportFile()!!
        assertTrue(f.readText().contains("inner_speech"))
        assertFalse(f.readText().contains("hi again"))
    }

    @Test
    fun `her feelings from the phone come at most every ten minutes`() {
        val l = life(null)
        l.phone(batteryPercent = 8, charging = false, temperatureC = 44.0, fold = Interoception.Fold.UNKNOWN)
        assertTrue(l.bodyFeelings(now).isNotEmpty())
        assertTrue(l.bodyFeelings(now + 1000).isEmpty())
        assertTrue(l.bodyFeelings(now + 11 * 60_000).isNotEmpty())
        val reading = AffectModel.read(AffectModel.State(), now)
        l.affect = { reading }
        assertTrue(l.lines(now).contains("battery") || l.lines(now).isNotBlank())
    }
}
