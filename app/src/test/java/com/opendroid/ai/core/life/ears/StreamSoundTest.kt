package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * In which encoding a clip of his voice goes to her brain in her stream ([StreamSound]): none
 * where her brain takes no sound or his settings keep his voice back; Ogg Opus where the ears
 * probe found her brain hears it and the phone can make it; otherwise the WAV file his spoken
 * message carried before her stream, and that never on mobile data while he has "Slower on
 * mobile data" on (decision 8).
 */
class StreamSoundTest {

    private val hearing: LLMConfig = HerBrain.move(BuildDefaults.fresh().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "k")))
        .copy(personaChatModel = "xiaomi-mimo-v2-5", personaChatHearsAudio = true)

    private val samples = FloatArray(1_600) { 0.25f }
    private val noOpus: (ShortArray) -> ByteArray? = { null }
    private val opus: (ShortArray) -> ByteArray? = { pcm -> ByteArray(4) { 'O'.code.toByte() } + ByteArray(pcm.size / 400) }

    private fun probed(result: EarsProbe.Result, name: String = "ogg", model: String = "xiaomi-mimo-v2-5") =
        EarsProbe.withRecord(hearing, EarsProbe.Record(model, EarsProbe.Format.OGG_OPUS, result, 1L, name, 200, 900, 800L, 300L))

    @Test
    fun `where her brain takes no sound or he keeps his voice back, no clip is made`() {
        assertTrue(HeardClip.reachesHer(hearing))
        assertNull(StreamSound.clip(samples, hearing.copy(personaChatHearsAudio = false), onMobileData = false, opus = opus))
        // The encrypted route carries text only.
        val encrypted = BuildDefaults.fresh().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "k"), personaChatHearsAudio = true)
        assertNull(StreamSound.clip(samples, encrypted, onMobileData = false, opus = opus))
        assertNull(StreamSound.clip(FloatArray(0), hearing, onMobileData = false, opus = opus))
    }

    @Test
    fun `without a finding of the ears probe his voice goes as the WAV file it went as before, and not on mobile data`() {
        val clip = StreamSound.clip(samples, hearing, onMobileData = false, opus = opus)!!
        assertEquals("wav", clip.format)
        // The very bytes the old clip was made of.
        assertTrue(clip.bytes.contentEquals(HeardClip.wavBytes(samples)))
        // His samples stay his ears' to zero.
        assertTrue(samples.all { it == 0.25f })
        // Decision 8: on mobile data a WAV file is too many bytes; with the switch off it is his choice.
        assertNull(StreamSound.clip(samples, hearing, onMobileData = true, opus = opus))
        assertEquals("wav", StreamSound.clip(samples, hearing.copy(mindSlowOnMobileData = false), onMobileData = true, opus = opus)!!.format)
        // A probe that heard nothing in Ogg Opus, or heard it on another brain, changes nothing.
        assertEquals("wav", StreamSound.clip(samples, probed(EarsProbe.Result.MISHEARD), false, opus)!!.format)
        assertEquals("wav", StreamSound.clip(samples, probed(EarsProbe.Result.HEARD, model = "another-brain"), false, opus)!!.format)
        assertNull(StreamSound.oggName(hearing))
    }

    @Test
    fun `where the ears probe found her brain hears Ogg Opus it goes as that, on Wi-Fi and on mobile data, under the name her brain took`() {
        val found = probed(EarsProbe.Result.HEARD)
        assertEquals("ogg", StreamSound.oggName(found))
        val wifi = StreamSound.clip(samples, found, onMobileData = false, opus = opus)!!
        assertEquals("ogg", wifi.format)
        assertEquals('O'.code.toByte(), wifi.bytes[0])
        assertTrue(wifi.bytes.size < HeardClip.wavBytes(samples).size / 4)
        assertEquals("ogg", StreamSound.clip(samples, found, onMobileData = true, opus = opus)!!.format)
        assertEquals("opus", StreamSound.clip(samples, probed(EarsProbe.Result.HEARD, name = "opus"), true, opus)!!.format)
        // A phone with no Opus encoder: the WAV file on Wi-Fi, nothing on mobile data.
        assertEquals("wav", StreamSound.clip(samples, found, onMobileData = false, opus = noOpus)!!.format)
        assertNull(StreamSound.clip(samples, found, onMobileData = true, opus = noOpus))
        // A clip never shows its bytes.
        assertTrue(wifi.toString().startsWith("StreamSound.Clip(ogg, "))
    }
}
