package com.opendroid.ai.core.voice.own

import com.opendroid.ai.core.voice.SystemVoice
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her voice must not go silent again. Only her bundled voice speaks for her (the phone's
 * never does), so a break anywhere on the way to it is a silence: these hold the ways it
 * broke, or could, in place.
 */
class HerVoiceStaysTest {

    private val label = "xx^xx-sil+xx=xx/A:xx+xx+xx/F:xx_xx#xx_xx@xx_xx|xx_xx"
    private val a = "xx^sil-a+sil=xx/A:0+1+1/F:1_1#0_xx@1_1|1_1"

    @Test
    fun `no phone voice speaks for her`() {
        assertFalse(SystemVoice.allowed)
        val source = File("src/main/java/com/opendroid/ai/core/voice/TextToSpeechEngine.kt").readText()
        // The only place a system engine is made is behind the switch that stays off.
        val makers = Regex("""TextToSpeech\(context""").findAll(source).count()
        assertEquals(1, makers)
        assertTrue(source.contains("if (SystemVoice.allowed) TextToSpeech(context, this) else null"))
    }

    @Test
    fun `a sentence her voice cannot read does not silence the rest of the line`() {
        val kana = com.opendroid.ai.core.voice.own.KanaText { null }
        val reader = LineReaders.katakana(kana) { sentence -> if ("ねえ" in sentence) listOf(label, a, label) else emptyList() }
        val read = reader.read("ねえ。привет。ねえ。")
        assertNotNull(read)
        assertEquals(2, read!!.size)
    }

    @Test
    fun `a line with nothing readable in it is still not said`() {
        val kana = com.opendroid.ai.core.voice.own.KanaText { null }
        assertNull(LineReaders.katakana(kana) { emptyList() }.read("привет"))
    }

    @Test
    fun `why she is silent is kept where he can read it, and cleared when she sounds`() {
        VoiceHealth.failed(VoiceHealth.SWITCHED_OFF)
        assertEquals(VoiceHealth.SWITCHED_OFF, VoiceHealth.problem.value)
        VoiceHealth.sounded()
        assertNull(VoiceHealth.problem.value)
    }

    @Test
    fun `the voice that ships in the app is whole, or the build has none`() {
        val dir = File("src/main/assets/own_voice")
        if (!dir.isDirectory) return // a checkout without her private voice files: the build says so (NOT_IN_BUILD)
        for (part in listOf("VERSION", "voice/model.onnx", "voice/tokens.txt", "voice/config.json", "cmudict.dict", "en_ipa_table.json", "open_jtalk_dic_utf_8-1.11/sys.dic")) {
            assertTrue("her voice lacks $part", File(dir, part).isFile && File(dir, part).length() > 0)
        }
    }
}
