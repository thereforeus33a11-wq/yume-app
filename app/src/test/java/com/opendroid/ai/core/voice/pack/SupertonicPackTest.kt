package com.opendroid.ai.core.voice.pack

import com.opendroid.ai.core.voice.own.Nonverbal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SupertonicPackTest {

    @Test fun everyPartIsPinnedToOneRevisionWithAHash() {
        assertTrue(SupertonicPack.BASE.contains("/resolve/cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4"))
        for (p in SupertonicPack.PARTS) {
            assertTrue(p.url.startsWith("https://huggingface.co/"))
            assertEquals(64, p.sha256.length)
            assertTrue(p.size > 0)
        }
        // The model's own presets are not fetched: her style comes in the APK.
        assertFalse(SupertonicPack.PARTS.any { it.name == "voice.bin" })
        assertTrue(SupertonicPack.TOTAL_BYTES in 140_000_000L..150_000_000L)
    }

    @Test fun languageFollowsTheScript() {
        assertEquals("ja", SupertonicPack.languageOf("ねえ、マジで？"))
        assertEquals("ja", SupertonicPack.languageOf("渋谷 ok"))
        assertEquals("en", SupertonicPack.languageOf("you are late, desho"))
    }

    @Test fun aTypedLaughAtTheEndBecomesItsTag() {
        assertEquals("you are so slow <laugh> <laugh> <laugh>", SupertonicPack.tagged("you are so slow haha"))
        assertEquals("seriously <laugh> <laugh> <laugh>", SupertonicPack.tagged("seriously hahaha!"))
        assertEquals("ha, no", SupertonicPack.tagged("ha, no"))
    }

    @Test fun aTypedSighAtTheStartBecomesItsTag() {
        assertEquals("<sigh> <sigh> fine, whatever.", SupertonicPack.tagged("haa... fine, whatever."))
        assertEquals("hat on.", SupertonicPack.tagged("hat on."))
    }

    @Test fun sentencesKeepTheirMarksAndDropEmptyOnes() {
        val s = SupertonicPack.sentences("ok. マジ？ ... go").map { SupertonicPack.text(it) }
        assertEquals(listOf("ok.", "マジ？", "go"), s)
    }

    @Test fun readyOnlyWhenEveryFileIsThereAtItsSize() {
        val dir = Files.createTempDirectory("st").toFile()
        assertFalse(SupertonicPack.ready(dir))
        SupertonicPack.PARTS.forEach { p -> File(dir, p.name).outputStream().use { it.channel.position(p.size - 1); it.write(0) } }
        assertTrue(SupertonicPack.ready(dir))
        File(dir, "tts.json").writeText("{}")
        assertFalse(SupertonicPack.ready(dir))
        dir.deleteRecursively()
    }

    @Test fun herStyleSettingsStayInBounds() {
        val p = HerSupertonicStyle.parse("""{"pitch_semitones": 9, "speed": 3, "gain": 0.1, "steps": 40}""", File("x"))
        assertEquals(3.0, p.pitchSemitones, 0.0)
        assertEquals(1.4f, p.speed)
        assertEquals(0.5f, p.gain)
        assertEquals(16, p.steps)
    }

    private fun source(name: String?) = object : com.opendroid.ai.core.voice.own.VoiceSource {
        override fun <T> withParts(block: (com.opendroid.ai.core.voice.own.VoiceParts) -> T): T? =
            name?.let { block(FakeParts(it)) }
    }

    private class FakeParts(val name: String) : com.opendroid.ai.core.voice.own.VoiceParts {
        override val sampleRate = 1
        override val speakers = 1
        override val breathing: com.opendroid.ai.core.voice.own.Breathing? = null
        override fun read(normalized: String): List<IntArray>? = null
        override fun make(codepoints: IntArray, speed: Float, sid: Int) = FloatArray(0)
        override fun makeEach(pieces: List<IntArray>, speed: Float, sid: Int, each: (Int, FloatArray) -> Boolean) {}
    }

    @Test fun packOrOwnFallsBackToHerOwnVoice() {
        val take = { v: com.opendroid.ai.core.voice.own.VoiceSource -> v.withParts { (it as FakeParts).name } }
        assertEquals("pack", take(PackOrOwn(source("pack"), source("own")) { true }))
        assertEquals("own", take(PackOrOwn(source("pack"), source("own")) { false }))
        assertEquals("own", take(PackOrOwn(source(null), source("own")) { true }))
        assertEquals(null, take(PackOrOwn(source(null), source(null)) { true }))
    }

    @Test fun aSighNeedsToStandAlone() {
        assertEquals("Haaappy now.", SupertonicPack.tagged("Haaappy now."))
    }

    @Test fun herAccentLeavesTheTagsAlone() {
        val conv = { t: String -> t.uppercase() }
        assertEquals("<sigh> <sigh> FINE. <laugh> <laugh> <laugh>", SupertonicPack.accented("<sigh> <sigh> fine. <laugh> <laugh> <laugh>", conv))
        assertEquals("OK", SupertonicPack.accented("ok", conv))
        assertEquals("ユーペイ。", SupertonicPack.accented("you pay.") { "ユー ペイ。" })
    }
}

class NonverbalTest {
    @Test fun tagsComeOffTheWords() {
        assertEquals("so slow", Nonverbal.strip("so slow <laugh> <laugh> <laugh>"))
        assertTrue(Nonverbal.has("<sigh> <sigh> fine"))
        assertFalse(Nonverbal.has("fine"))
    }

    @Test fun typedLaughsAndSighsAreFoundAndTakenOff() {
        assertTrue(Nonverbal.typedLaugh("you are so slow hahaha"))
        assertFalse(Nonverbal.typedLaugh("a hat"))
        assertTrue(Nonverbal.typedSigh("haa... fine."))
        assertFalse(Nonverbal.typedSigh("happy now"))
        assertEquals("you are so slow", Nonverbal.without("you are so slow hahaha", sigh = false, laugh = true))
        assertEquals("fine.", Nonverbal.without("haa... fine.", sigh = true, laugh = false))
        assertEquals("haa... fine.", Nonverbal.without("haa... fine.", sigh = false, laugh = false))
    }

    @Test fun theSighGoesBeforeAndTheLaughAfter() {
        val body = FloatArray(20) { 0.2f }
        val out = Nonverbal.splice(body, FloatArray(6) { -0.5f }, FloatArray(10) { 0.5f }, rate = 100, fallbackRms = 0.1f)
        assertEquals(6 + 8 + 20 + 8 + 10, out.size)
        assertTrue(out[0] < 0f)
        assertTrue(out.last() > 0f)
        // Each sound sits under the level of her words: 0.6 and 0.8 of 0.2.
        assertEquals(0.12f, Nonverbal.rms(out.copyOfRange(0, 6)), 1e-3f)
        assertEquals(0.16f, Nonverbal.rms(out.copyOfRange(out.size - 10, out.size)), 1e-3f)
    }

    @Test fun aLaughAloneIsJustTheLaugh() {
        assertEquals(10, Nonverbal.splice(FloatArray(0), null, FloatArray(10) { 0.5f }, rate = 100, fallbackRms = 0.1f).size)
    }

    @Test fun theGateLetsSomeThroughAndNeverTwoInAWhile() {
        var now = 0L
        val always = Nonverbal.Gate(chance = 1f, clock = { now }, coolMillis = 1000)
        assertTrue(always.laugh())
        assertFalse("too soon", always.laugh())
        assertTrue("a sigh has its own cool-down", always.sigh())
        now = 1500
        assertTrue(always.laugh())
        val never = Nonverbal.Gate(chance = 0f, clock = { now })
        assertFalse(never.laugh())
        assertFalse(never.sigh())
    }

    @Test fun overManyLinesItIsNotEveryLine() {
        var now = 0L
        val gate = Nonverbal.Gate(random = kotlin.random.Random(5), clock = { now })
        var played = 0
        repeat(100) { now += 10_000; if (gate.laugh()) played++ }
        assertTrue("played $played of 100", played in 5..50)
    }
}
