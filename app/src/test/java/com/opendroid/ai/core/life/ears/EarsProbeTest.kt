package com.opendroid.ai.core.life.ears

import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The ears probe's own rules: the number her voice says, how an answer is read for it, what
 * an error says, the clip in each format, and what is kept: numbers and names only.
 */
class EarsProbeTest {

    @Test
    fun `her voice reads the number in kana, and every number of the probe reads back`() {
        assertEquals("にじゅういち", EarsProbe.kana(21))
        assertEquals("よんじゅうなな", EarsProbe.kana(47))
        assertEquals("きゅうじゅうきゅう", EarsProbe.kana(99))
        assertEquals("じゅう", EarsProbe.kana(10))
        assertEquals("なな", EarsProbe.kana(7))
        assertTrue(EarsProbe.line(47).contains("よんじゅうなな"))
        for (n in EarsProbe.NUMBERS) assertEquals(n, EarsProbe.heardNumber(EarsProbe.kana(n)))
        val random = Random(1)
        repeat(200) { assertTrue(EarsProbe.pick(random) in EarsProbe.NUMBERS) }
    }

    @Test
    fun `an answer is read for the number it names, however it writes it`() {
        assertEquals(47, EarsProbe.heardNumber("47"))
        assertEquals(47, EarsProbe.heardNumber("４７"))
        assertEquals(47, EarsProbe.heardNumber("The number is 47."))
        assertEquals(47, EarsProbe.heardNumber("四十七"))
        assertEquals(20, EarsProbe.heardNumber("二十です"))
        assertEquals(15, EarsProbe.heardNumber("十五"))
        assertEquals(47, EarsProbe.heardNumber("よんじゅうななです"))
        assertEquals(47, EarsProbe.heardNumber("ヨンジュウナナ"))
        assertEquals(47, EarsProbe.heardNumber("よんじゅうしち"))
        assertEquals(79, EarsProbe.heardNumber("ななじゅうきゅう"))
        assertEquals(47, EarsProbe.heardNumber("forty-seven"))
        assertEquals(47, EarsProbe.heardNumber("Forty seven."))
        assertEquals(30, EarsProbe.heardNumber("thirty"))
        assertEquals(12, EarsProbe.heardNumber("twelve"))
        assertEquals("thinking written inline comes off first", 47, EarsProbe.heardNumber("<think>maybe 12</think>47"))
        assertNull(EarsProbe.heardNumber("I could not make it out."))
        assertNull(EarsProbe.kanjiValue("四七"))
        assertEquals(EarsProbe.Result.HEARD, EarsProbe.judge("It is 47.", 47))
        assertEquals(EarsProbe.Result.MISHEARD, EarsProbe.judge("It is 46.", 47))
        assertEquals(EarsProbe.Result.MISHEARD, EarsProbe.judge("No idea.", 47))
    }

    @Test
    fun `an error says the clip was turned down only when it is about the sound`() {
        assertEquals(EarsProbe.Result.REFUSED, EarsProbe.judgeFailure(400, """{"error":"input_audio is not supported for this model"}"""))
        assertEquals(EarsProbe.Result.REFUSED, EarsProbe.judgeFailure(422, "Unsupported format: opus"))
        assertEquals(EarsProbe.Result.REFUSED, EarsProbe.judgeFailure(400, "Invalid enum value. Expected 'wav' | 'flac', received 'ogg'"))
        assertEquals(EarsProbe.Result.REFUSED, EarsProbe.judgeFailure(415, "This model does not accept that modality"))
        assertEquals(EarsProbe.Result.FAILED, EarsProbe.judgeFailure(400, "temperature out of range"))
        // An option of the request turned down is not the sound turned down.
        assertEquals(EarsProbe.Result.FAILED, EarsProbe.judgeFailure(400, "Unsupported value: 'reasoning_effort' does not support 'none' with this model"))
        assertEquals(EarsProbe.Result.FAILED, EarsProbe.judgeFailure(422, "Invalid response format"))
        assertEquals(EarsProbe.Result.FAILED, EarsProbe.judgeFailure(500, "audio service down"))
        assertEquals(EarsProbe.Result.FAILED, EarsProbe.judgeFailure(null, ""))
    }

    @Test
    fun `the clip is a WAV, a FLAC or an Ogg Opus file of 16 kHz mono`() {
        val samples = FloatArray(16_000) { kotlin.math.sin(it / 10.0).toFloat() * 0.5f }
        val wav = EarsProbe.clip(samples, EarsProbe.Format.WAV) { error("no Opus for a WAV") }!!
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(wav.size - 8, OggOpus.le32(wav, 4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals(16, OggOpus.le32(wav, 16))
        assertEquals("PCM", 1, OggOpus.le16(wav, 20))
        assertEquals("mono", 1, OggOpus.le16(wav, 22))
        assertEquals(16_000, OggOpus.le32(wav, 24))
        assertEquals(32_000, OggOpus.le32(wav, 28))
        assertEquals(2, OggOpus.le16(wav, 32))
        assertEquals(16, OggOpus.le16(wav, 34))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(samples.size * 2, OggOpus.le32(wav, 40))

        val flac = EarsProbe.clip(samples, EarsProbe.Format.FLAC) { error("no Opus for a FLAC") }!!
        assertArrayEquals(FlacClip.MARK, flac.copyOfRange(0, 4))
        // STREAMINFO's sample rate: 20 bits from byte 18 on.
        val rate = ((flac[18].toInt() and 0xFF) shl 12) or ((flac[19].toInt() and 0xFF) shl 4) or ((flac[20].toInt() and 0xFF) ushr 4)
        assertEquals(16_000, rate)
        assertTrue("FLAC is smaller than WAV", flac.size < wav.size)

        var handed: ShortArray? = null
        val ogg = EarsProbe.clip(samples, EarsProbe.Format.OGG_OPUS) { pcm ->
            handed = pcm
            assertEquals(EarsProbe.pcm16(samples).toList(), pcm.toList())
            byteArrayOf(1, 2, 3)
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), ogg)
        assertTrue("the 16-bit copy handed to the encoder is zeroed after", handed!!.all { it.toInt() == 0 })
        assertNull("no encoder, no clip", EarsProbe.clip(samples, EarsProbe.Format.OGG_OPUS) { null })
        assertEquals(listOf<Short>(32767, -32767, 0), EarsProbe.pcm16(floatArrayOf(2f, -2f, 0f)).toList())
    }

    @Test
    fun `what is kept is the finding, by model and format, and nothing else`() {
        val record = EarsProbe.Record(
            model = "xiaomi-mimo-v2-6-flash", format = EarsProbe.Format.OGG_OPUS, result = EarsProbe.Result.HEARD,
            atMillis = 42L, formatName = "opus", code = 200, clipBytes = 12_345, roundTripMillis = 1_800, firstTokenMillis = 900,
            clipMillis = 2_400, promptTokens = 61, listedHears = false
        )
        val text = EarsProbe.encode(record)
        assertEquals("HEARD;42;opus;200;12345;1800;900;2400;61;0", text)
        assertEquals(record, EarsProbe.decode(record.model, record.format, text))
        assertEquals("listed as hearing", true, EarsProbe.decode(record.model, record.format, EarsProbe.encode(record.copy(listedHears = true)))!!.listedHears)
        assertEquals("not known", null, EarsProbe.decode(record.model, record.format, EarsProbe.encode(record.copy(listedHears = null)))!!.listedHears)
        assertEquals("a finding kept before the length and tokens were", record.copy(clipMillis = null, promptTokens = null, listedHears = null),
            EarsProbe.decode(record.model, record.format, "HEARD;42;opus;200;12345;1800;900"))
        assertNull("a format name the format does not have is not read", EarsProbe.decode(record.model, EarsProbe.Format.WAV, text))
        assertNull(EarsProbe.decode(record.model, record.format, "nonsense"))

        val none = LLMConfig()
        assertNull(EarsProbe.hears(none, record.model))
        val kept = EarsProbe.withRecord(none, record)
        assertEquals(mapOf("xiaomi-mimo-v2-6-flash|OGG_OPUS" to text), kept.earsProbes)
        assertEquals(listOf(record), EarsProbe.recorded(kept))
        assertEquals(true, EarsProbe.hears(kept, "Xiaomi-MiMo-V2-6-Flash"))
        val wavMissed = record.copy(format = EarsProbe.Format.WAV, result = EarsProbe.Result.MISHEARD, formatName = "wav", atMillis = 50)
        val both = EarsProbe.withRecord(kept, wavMissed)
        assertEquals(listOf(wavMissed, record), EarsProbe.recorded(both))
        assertEquals("heard in one format is hearing", true, EarsProbe.hears(both, record.model))
        val deaf = EarsProbe.withRecord(none, wavMissed)
        assertEquals(false, EarsProbe.hears(deaf, record.model))
        assertTrue("heard in Ogg Opus", EarsProbe.heardIn(both, record.model, EarsProbe.Format.OGG_OPUS))
        assertFalse("not in WAV", EarsProbe.heardIn(both, record.model, EarsProbe.Format.WAV))
        assertTrue(EarsProbe.heardIn(EarsProbe.withRecord(none, wavMissed.copy(result = EarsProbe.Result.HEARD)), record.model, EarsProbe.Format.WAV))
        val failed = EarsProbe.withRecord(none, wavMissed.copy(result = EarsProbe.Result.FAILED))
        assertNull("a probe that could not ask says nothing", EarsProbe.hears(failed, record.model))
        assertFalse(text.contains("47"))
    }
}
