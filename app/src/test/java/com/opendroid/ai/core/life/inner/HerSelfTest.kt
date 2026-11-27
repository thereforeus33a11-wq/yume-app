package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.life.inner.Bias.Lean
import com.opendroid.ai.core.persona.AffectModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Who she is right now, said once and in her own first person, the same for every route. */
class HerSelfTest {

    @get:Rule val tmp = TemporaryFolder()
    private val hour = 3_600_000L
    private var now = 1_000_000_000_000L

    private fun life() = InnerLife(null) { now }

    @Test
    fun `nothing standing out means no block`() {
        assertEquals("", HerSelf.preamble(HerSelf.Parts()))
        // A fresh day has its small pulls (a little curious, a little bored): what stands out is still one block under one heading.
        val fresh = life().lines(now)
        assertTrue(fresh, fresh.isEmpty() || (fresh.startsWith(HerSelf.HEADING + "\n") && Regex("===").findAll(fresh).count() == 2))
    }

    @Test
    fun `one heading, always the same order, and her own first person`() {
        val text = HerSelf.preamble(
            HerSelf.Parts(
                feelings = "right now i feel a lot of tired.", body = "my body: i am sleepy.", drives = "what pulls at me (urges: mine to act on or not):\ni am bored, some: little has been going on.",
                noticed = "i noticed, just now, in the sound around me: a kettle.", interests = "lately i have been into: ramen.",
                remembered = "i remember: the ramen place was shut", talking = "how i am talking right now: i am keeping it short right now.",
                leans = listOf(Lean.LEAVE_ON_READ, Lean.TRAIL_OFF)
            )
        )
        assertTrue(text.startsWith(HerSelf.HEADING + "\n"))
        assertEquals(1, Regex("===").findAll(text).count() / 2)
        val order = listOf("right now i feel", "my body", "what pulls at me", "i noticed", "lately i have been", "i remember", "how i am talking", "i do not feel like answering him")
        val at = order.map { text.indexOf(it) }
        assertTrue(text, at.all { it >= 0 })
        assertEquals(at.sorted(), at)
    }

    @Test
    fun `every line of it says i and never you`() {
        val l = life()
        l.affect = { AffectModel.read(AffectModel.appraise(AffectModel.State(atMillis = now), AffectModel.Appraisal(1.0, -0.9, 0.2, 0.9), now), now) }
        l.heSpoke("the ramen place near shibuya was shut", now)
        l.outingEnded("find ramen shibuya", won = true, steps = 5, now = now)
        l.outingEnded("find ramen shibuya", won = true, steps = 5, now = now + 1000)
        l.said("so me honestly", now)
        l.sleep(awakeMillis = 20 * hour, sleptMillis = 3 * hour, now = now)
        now += 30 * hour
        val text = l.lines(now, cueWords = setOf("ramen"))
        assertTrue(text, text.startsWith(HerSelf.HEADING))
        val body = text.removePrefix(HerSelf.HEADING)
        assertFalse(body, Regex("""(?i)\byou(r|rs|rself)?\b""").containsMatchIn(body.replace(Regex("\"[^\"]*\""), "")))
        assertTrue(body, body.contains("i am") || body.contains("i feel") || body.contains("my "))
    }

    @Test
    fun `her state leans her answer, and the same state says the same thing`() {
        val l = life()
        // Fed up with him and tired: her prompt says she does not feel like answering.
        l.affect = { AffectModel.read(AffectModel.State(atMillis = now), now) }
        repeat(6) { l.heSpoke("hey am i there", now); now += 60_000 }
        val one = l.biasMind(now)
        assertTrue(one.fedUp > 0.0)
        assertEquals(l.lines(now), l.lines(now))
    }

    @Test
    fun `each lean is a feeling she has, never an order and never a thing she must say`() {
        for (lean in Lean.entries) {
            val said = HerSelf.lean(lean)
            assertTrue(said, said.startsWith("i ") || said.startsWith("what i ") || said.startsWith("he is "))
            assertFalse(said, Regex("""(?i)\b(you|must|should|never|always|do not say|reply|respond|assistant)\b""").containsMatchIn(said))
        }
    }

    @Test
    fun `her temperature comes from her state and stays in her band`() {
        val l = life()
        val t = l.temperature(now)
        assertTrue(t in Bias.TEMP_LOW..Bias.TEMP_HIGH)
        l.affect = { AffectModel.read(AffectModel.appraise(AffectModel.State(atMillis = now), AffectModel.Appraisal(1.0, -1.0, 1.0, 0.9), now), now) }
        assertTrue(l.temperature(now) >= t)
    }

    @Test
    fun `how it feels colours how it lands, and a loss lands harder`() {
        val l = life()
        l.affect = { AffectModel.read(AffectModel.State(moodValence = -0.8, atMillis = now), now) }
        val low = l.shape(AffectModel.Appraisal(0.5, 0.0, 0.1, 0.5))
        l.affect = { AffectModel.read(AffectModel.State(moodValence = 0.8, atMillis = now), now) }
        val warm = l.shape(AffectModel.Appraisal(0.5, 0.0, 0.1, 0.5))
        assertTrue(low.conduciveness < warm.conduciveness)
        l.affect = { null }
        val gain = l.shape(AffectModel.Appraisal(0.5, 0.4, 0.1, 0.5))
        val loss = l.shape(AffectModel.Appraisal(0.5, -0.4, 0.1, 0.5))
        assertTrue(Math.abs(loss.conduciveness) >= Math.abs(gain.conduciveness) * 0.9)
    }

    @Test
    fun `she puts an outing down when it stops holding her, by her state alone`() {
        val l = life()
        // Rested, and getting somewhere, she keeps at it however long it takes.
        assertFalse(l.losesInterest(steps = 30, minutes = 90.0, what = "find ramen", progress = 1.0, now = now))
        // Bored for hours, with nothing to show for it, she gives it up (boredom builds with time and little going on).
        now += 6 * hour
        val d = l.driveLevels(now)
        assertTrue(d.toString(), (d[Drives.Drive.BOREDOM] ?: 0.0) > 0.4)
        assertTrue(l.losesInterest(steps = 8, minutes = 10.0, what = "find ramen", progress = 0.0, now = now))
    }
}
