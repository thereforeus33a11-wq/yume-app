package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.llm.toOpenAIMessages
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Hearing him directly: a short clip of his speech, as a WAV file in memory, goes to a model
 * of hers that hears, beside the words; only his voice, only where her model takes sound and
 * its route carries more than text; the samples zeroed once the file is made; and no clip in
 * a row, a log line or a serialized message (I6).
 */
class HeardClipTest {

    @Test
    fun `a clip is a plain 16 kHz mono 16-bit WAV file`() {
        val samples = floatArrayOf(0f, 0.5f, -0.5f, 1f, -1f, 2f)
        val bytes = HeardClip.wavBytes(samples)
        assertEquals(44 + samples.size * 2, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, header.getShort(20).toInt())
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16_000, header.getInt(24))
        assertEquals(16, header.getShort(34).toInt())
        assertEquals(samples.size * 2, header.getInt(40))
        val pcm = (0 until samples.size).map { header.getShort(44 + it * 2).toInt() }
        assertEquals(listOf(0, 16383, -16383, 32767, -32767, 32767), pcm)
        assertTrue(Base64.getDecoder().decode(HeardClip.wav(samples)).contentEquals(bytes))
    }

    private fun toHer(fromHim: Boolean, clip: FloatArray?) = EarsRouting.Route.ToHer(
        text = "hey, look at this",
        fromHim = fromHim,
        enrolled = true,
        why = EarsRouting.Why.NAME,
        heard = Heard(0L, 1_000L, if (fromHim) Voice.HIM else Voice.OTHER, 0.8f, "hey, look at this", "en", false, clip = clip)
    )

    @Test
    fun `his clip goes with what is said to her and is zeroed, another voice's never does`() {
        val his = FloatArray(1600) { 0.25f }
        val aloud = HeardAloud.of(toHer(true, his))
        assertTrue(aloud.clipWav != null)
        assertTrue(his.all { it == 0f })
        assertFalse(aloud.toString().contains(aloud.clipWav!!))

        val other = FloatArray(1600) { 0.25f }
        val theirs = HeardAloud.of(toHer(false, other))
        assertNull(theirs.clipWav)
        assertTrue(other.all { it == 0f })
        // Before his voice is enrolled the voice could be anyone's: no clip goes as his.
        val unsure = FloatArray(1600) { 0.25f }
        val before = HeardAloud.of(
            EarsRouting.Route.ToHer(
                text = "hey", fromHim = true, enrolled = false, why = EarsRouting.Why.AFTER_HER,
                heard = Heard(0L, 1_000L, Voice.NOT_ENROLLED, null, "hey", "en", false, clip = unsure)
            )
        )
        assertNull(before.clipWav)
        assertTrue(unsure.all { it == 0f })
        // A heard stretch never shows its clip, nor its words.
        assertFalse(Heard(0L, 1L, Voice.HIM, null, "SENTINEL_WORDS", null, false, clip = FloatArray(3)).toString().contains("SENTINEL"))
    }

    @Test
    fun `she is told she hears it herself only where it goes to her`() {
        val aloud = HeardAloud(true, true, listOf("laughing"), EarsRouting.Why.NAME, clipWav = "UklGRg==")
        assertTrue(EarsPrompt.aloudLine(aloud, hearsIt = true).contains(EarsPrompt.HEARD_YOURSELF))
        assertFalse(EarsPrompt.aloudLine(aloud).contains(EarsPrompt.HEARD_YOURSELF))
        assertTrue(EarsPrompt.HEARD_YOURSELF.contains("nothing of it is kept"))
    }

    @Test
    fun `a clip reaches her only where her model takes sound and its route carries more than text`() {
        val start = BuildDefaults.fresh().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "k"), personaChatHearsAudio = true)
        // Encrypted: text only.
        assertFalse(HeardClip.reachesHer(start))
        val moved = HerBrain.move(start)
        // The seeing brain takes no sound, as Venice lists it.
        assertFalse(HeardClip.reachesHer(moved.copy(personaChatHearsAudio = true)))
        val hearing = moved.copy(personaChatModel = "xiaomi-mimo-v2-5", personaChatHearsAudio = true)
        assertTrue(HeardClip.reachesHer(hearing))
        assertFalse(HeardClip.reachesHer(hearing.copy(personaChatHearsAudio = false)))
    }

    @Test
    fun `a clip and more pictures ride on the request only - Venice's input_audio part - and never into a stored message`() {
        val message = ChatMessage(
            // A fixed time: a default time made in the same millisecond as the encoding is left out of it, and read back as another.
            id = "1", text = "hi", sender = ChatMessage.Sender.USER, timestamp = 1_800_000_000_000L,
            imageBase64 = "PIC1", moreImagesBase64 = listOf("PIC2"), audioBase64 = "UklGRg=="
        )
        @Suppress("UNCHECKED_CAST")
        val parts = message.let { listOf(it).toOpenAIMessages("system")[1]["content"] as List<Map<String, Any>> }
        assertEquals(listOf("text", "image_url", "image_url", "input_audio"), parts.map { it["type"] })
        assertEquals(mapOf("data" to "UklGRg==", "format" to "wav"), parts[3]["input_audio"])
        assertEquals(mapOf("url" to "data:image/jpeg;base64,PIC2"), parts[2]["image_url"])
        // Her own reply, or his message without a picture or sound, is plain text as before.
        assertEquals("hi", listOf(message.copy(imageBase64 = null, moreImagesBase64 = emptyList(), audioBase64 = null)).toOpenAIMessages("s")[1]["content"])
        // Never serialized, never in a log line.
        val stored = Json.encodeToString(message)
        assertFalse(stored, stored.contains("UklGRg==") || stored.contains("PIC2"))
        assertFalse(message.toString().contains("PIC1") || message.toString().contains("UklGRg==") || message.toString().contains("hi\""))
        assertEquals(message.copy(moreImagesBase64 = emptyList(), audioBase64 = null), Json.decodeFromString<ChatMessage>(stored))
    }
}
