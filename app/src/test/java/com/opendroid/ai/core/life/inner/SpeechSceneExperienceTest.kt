package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.life.inner.InnerSpeech.Act
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class SpeechSceneExperienceTest {

    // ── Inner speech ────────────────────────────────────────────────────────────────

    private val calm = InnerSpeech.State(arousal = 0.3, fatigue = 0.1)

    @Test
    fun `a fitting draft is sent`() {
        val v = InnerSpeech.decide(InnerSpeech.Draft("ok, i'll look at it later today", answering = true), calm)
        assertEquals(Act.SEND, v.act)
    }

    @Test
    fun `saying nearly what she just said is held back`() {
        val d = InnerSpeech.Draft("i really liked that little ramen place today", answering = false, recentSent = listOf("i really liked that little ramen place today!"), minutesSinceSpoke = 3.0)
        assertEquals(Act.WITHHOLD, InnerSpeech.decide(d, calm).act)
    }

    @Test
    fun `starting something while absorbed and fed up with him is held, answering him is not`() {
        val s = InnerSpeech.State(arousal = 0.3, load = 0.9, fedUp = 0.8)
        val unprompted = InnerSpeech.decide(InnerSpeech.Draft("hey, so about earlier", answering = false, minutesSinceSpoke = 2.0), s)
        assertEquals(Act.WITHHOLD, unprompted.act)
        val answer = InnerSpeech.decide(InnerSpeech.Draft("hey, so about earlier", answering = true, minutesSinceSpoke = 2.0), s)
        assertTrue(answer.act != Act.WITHHOLD)
    }

    @Test
    fun `a line far stronger than she is gets reread and said again`() {
        val s = InnerSpeech.State(arousal = 0.1, valence = -0.4)
        val v = InnerSpeech.decide(InnerSpeech.Draft("WHAT?! NO WAY!!! TELL ME EVERYTHING NOW!!!", answering = true), s)
        assertEquals(v.toString(), Act.REVISE, v.act)
    }

    @Test
    fun `tired and wound up she blurts what she would have held`() {
        val d = InnerSpeech.Draft("hey, so about earlier", answering = false, minutesSinceSpoke = 2.0)
        val rested = InnerSpeech.decide(d, InnerSpeech.State(arousal = 0.3, fatigue = 0.1, load = 0.5, fedUp = 0.8))
        val wound = InnerSpeech.decide(d, InnerSpeech.State(arousal = 0.95, fatigue = 0.95, load = 0.5, fedUp = 0.8))
        assertEquals(Act.WITHHOLD, rested.act)
        assertEquals(Act.BLURT, wound.act)
        assertTrue(wound.impulsivity > rested.impulsivity)
    }

    @Test
    fun `impulsivity rises with arousal and fatigue and the decision is deterministic`() {
        assertTrue(InnerSpeech.impulsivity(InnerSpeech.State(arousal = 0.9, fatigue = 0.9)) > InnerSpeech.impulsivity(InnerSpeech.State(arousal = 0.1, fatigue = 0.1)))
        val d = InnerSpeech.Draft("hmm", answering = false)
        assertEquals(InnerSpeech.decide(d, calm), InnerSpeech.decide(d, calm))
    }

    // ── Hearing ─────────────────────────────────────────────────────────────────────

    private fun tone(freq: Double, amp: Double, n: Int, from: Int = 0) = FloatArray(n) { (amp * sin(2 * PI * freq * (from + it) / 16_000.0)).toFloat() }

    private var at = 0L

    private fun run(scene: AudioScene, secs: Int, make: (Int) -> FloatArray, vad: Boolean, his: Boolean = false): List<AudioScene.Scene> {
        val out = ArrayList<AudioScene.Scene>()
        var k = 0
        repeat(secs * 31 + 1) {
            val c = make(k)
            k += c.size
            scene.feed(c, c.size, at, vad, his)?.let { out += it }
            at += 33
        }
        return out
    }

    @Test
    fun `silence, a voice and music are told apart, and a voice sets a pitch`() {
        val silence = run(AudioScene(), 3, { FloatArray(512) }, vad = false)
        assertTrue(silence.all { it.kind == AudioScene.Kind.SILENCE })
        val voice = run(AudioScene(), 3, { tone(180.0, 0.2, 512, it) }, vad = true)
        assertTrue(voice.toString(), voice.all { it.kind == AudioScene.Kind.VOICE })
        assertEquals(180.0, voice.last().pitchHz, 25.0)
        val music = run(AudioScene(), 3, { tone(440.0, 0.2, 512, it) }, vad = false)
        assertTrue(music.toString(), music.last().kind == AudioScene.Kind.MUSIC || music.last().kind == AudioScene.Kind.NOISE)
        val noiseKinds = run(AudioScene(), 2, { FloatArray(512) { 0.00002f } }, vad = false)
        assertTrue(noiseKinds.all { it.kind == AudioScene.Kind.SILENCE || it.kind == AudioScene.Kind.QUIET })
    }

    @Test
    fun `his tension is his voice against how he usually sounds`() {
        val ears = AudioScene()
        // He is learned from his own voice at about 150 Hz and a moderate level.
        run(ears, 15, { tone(150.0, 0.1, 512, it) }, vad = true, his = true)
        val usual = run(ears, 2, { tone(150.0, 0.1, 512, it) }, vad = true, his = true).last()
        val wound = run(ears, 2, { tone(215.0, 0.4, 512, it) }, vad = true, his = true).last()
        assertTrue(usual.hisVoice && wound.hisVoice)
        assertTrue("$usual $wound", wound.tension > usual.tension + 0.3)
        // Not his voice: no tension is read.
        val other = run(AudioScene(), 2, { tone(215.0, 0.4, 512, it) }, vad = true, his = false).last()
        assertEquals(0.0, other.tension, 0.0)
    }

    @Test
    fun `a sudden loud sound is an onset and a steady one is not`() {
        val ears = AudioScene()
        run(ears, 5, { FloatArray(512) { 0.0004f } }, vad = false)
        val bang = run(ears, 1, { tone(300.0, 0.5, 512, it) }, vad = false).last()
        assertTrue(bang.onsetDb > 20)
        val p = ears.percept(bang)
        assertTrue(p.salience > 0.5)
    }

    @Test
    fun `his voice becomes a percept the gate lets through where a plain voice is filtered`() {
        val ears = AudioScene()
        val his = ears.percept(AudioScene.Scene(0, AudioScene.Kind.VOICE, -25.0, 0.0, 150.0, true, 0.0))
        val other = ears.percept(AudioScene.Scene(0, AudioScene.Kind.VOICE, -25.0, 0.0, 150.0, false, 0.0))
        val busy = Attention.Mind(load = 0.95)
        assertEquals(Attention.Fate.ATTENDED, Attention().judge(his, busy, 0).fate)
        assertTrue(Attention().judge(other, busy, 0).fate != Attention.Fate.ATTENDED)
    }

    @Test
    fun `the auditory memory is short and a steady sound is one moment`() {
        val m = AuditoryMemory(3)
        m.note(1, "quiet"); m.note(2, "quiet"); m.note(3, "a voice"); m.note(4, "music"); m.note(5, "silence")
        assertEquals(listOf("a voice", "music", "silence"), m.recent().map { it.text })
    }

    // ── Experience ──────────────────────────────────────────────────────────────────

    @Test
    fun `where a tap worked is where she looks next time, and a place that misses is not trusted`() {
        var a = Experience.App()
        a = Experience.tapped(a, "Search", 0.9, 0.06, true, 1)
        a = Experience.tapped(a, "Search", 0.88, 0.07, true, 2)
        val at = Experience.whereWas(a, "search")
        assertNotNull(at)
        assertEquals(0.89, at!!.first, 0.02)
        a = Experience.tapped(a, "Search", 0.0, 0.0, false, 3)
        a = Experience.tapped(a, "Search", 0.0, 0.0, false, 4)
        a = Experience.tapped(a, "Search", 0.0, 0.0, false, 5)
        assertNull(Experience.whereWas(a, "search"))
        assertTrue(Experience.lines("TikTok", a, "x").contains("has missed 3 times"))
    }

    @Test
    fun `the way that won is told and the way that never did is told too`() {
        var a = Experience.App()
        repeat(3) { a = Experience.walked(a, "find a good ramen place", "search > open > scroll", true, it.toLong()) }
        repeat(2) { a = Experience.walked(a, "find a good ramen place", "scroll > scroll", false, 10L + it) }
        val said = Experience.lines("TikTok", a, "a good ramen place to find")
        assertTrue(said, said.contains("search > open > scroll"))
        assertTrue(said, said.contains("did not get you there"))
        assertEquals("", Experience.lines("TikTok", Experience.App(), "anything"))
    }

    @Test
    fun `the real keys are given up on only after they keep failing`() {
        var a = Experience.App()
        assertTrue(Experience.tryRealKeys(a))
        repeat(2) { a = Experience.typedOnKeys(a, false) }
        assertTrue(Experience.tryRealKeys(a))
        repeat(2) { a = Experience.typedOnKeys(a, false) }
        assertTrue(!Experience.tryRealKeys(a))
        repeat(10) { a = Experience.typedOnKeys(a, true) }
        assertTrue(Experience.tryRealKeys(a))
    }

    @Test
    fun `experience is kept and read back`() {
        var a = Experience.App()
        a = Experience.tapped(a, "For You", 0.5, 0.95, true, 7)
        a = Experience.walked(a, "ramen place", "search > open", true, 8)
        a = Experience.failed(a, "tap:gone")
        a = Experience.typedOnKeys(a, true)
        val all = mapOf("com.tiktok" to a)
        assertEquals(all, Experience.decode(Experience.encode(all)))
    }

    // ── Telemetry ───────────────────────────────────────────────────────────────────

    @Test
    fun `telemetry writes nothing while off, numbers only while on, and exports the file`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "yume-tel-${System.nanoTime()}")
        val file = File(dir, "t.jsonl")
        var on = false
        val t = Telemetry(file, { on }, { 42L })
        t.log("motor", mapOf("fitts_ms" to 312))
        assertNull(t.exportFile())
        on = true
        t.log("gate", mapOf("score" to 0.5, "n" to 3))
        val text = file.readText()
        assertTrue(text, text.contains("\"k\":\"gate\"") && text.contains("\"score\":0.5000") && text.contains("\"n\":3"))
        assertNotNull(t.exportFile())
        t.clear()
        assertNull(t.exportFile())
        dir.deleteRecursively()
    }
}
