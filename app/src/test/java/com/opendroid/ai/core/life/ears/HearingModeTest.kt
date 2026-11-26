package com.opendroid.ai.core.life.ears

import android.media.AudioDeviceInfo
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which rules her ears go by ([HearingMode]), chosen by where her voice comes out: on earbuds
 * no tail cut and no 600 ms rule, the voice-recognition source (or the unprocessed one); on the
 * loudspeaker the old echo rules; the earbuds' own microphone only when he chose it, with
 * Bluetooth earbuds in and a call-style link to them.
 */
class HearingModeTest {

    private val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private val a2dp = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    private val usb = AudioDeviceInfo.TYPE_USB_HEADSET
    private val sco = AudioDeviceInfo.TYPE_BLUETOOTH_SCO

    @Test
    fun `where her voice is routed decides, when the phone can say`() {
        assertEquals(EarsOutput.EARBUDS, HearingMode.outputOf(routed = listOf(a2dp), connected = listOf(speaker, a2dp)))
        // Earbuds connected but her voice switched to the speaker: the speaker's rules.
        assertEquals(EarsOutput.LOUDSPEAKER, HearingMode.outputOf(routed = listOf(speaker), connected = listOf(speaker, a2dp)))
        assertEquals(EarsOutput.EARBUDS, HearingMode.outputOf(routed = listOf(usb), connected = listOf(speaker, usb)))
    }

    @Test
    fun `without the routed device, earphones that are in count`() {
        assertEquals(EarsOutput.EARBUDS, HearingMode.outputOf(routed = null, connected = listOf(speaker, AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        assertEquals(EarsOutput.EARBUDS, HearingMode.outputOf(routed = emptyList(), connected = listOf(speaker, AudioDeviceInfo.TYPE_BLE_HEADSET)))
        assertEquals(EarsOutput.LOUDSPEAKER, HearingMode.outputOf(routed = null, connected = listOf(speaker)))
        // A USB device that is not a headset may be a speaker in the room.
        assertEquals(EarsOutput.LOUDSPEAKER, HearingMode.outputOf(routed = null, connected = listOf(speaker, AudioDeviceInfo.TYPE_USB_DEVICE)))
        assertEquals(EarsOutput.LOUDSPEAKER, HearingMode.outputOf(routed = listOf(AudioDeviceInfo.TYPE_BLE_SPEAKER), connected = emptyList()))
    }

    @Test
    fun `on earbuds there is no tail cut, no 600 ms rule and no echo check`() {
        val m = HearingMode(EarsOutput.EARBUDS)
        assertFalse(m.herVoiceInTheRoom)
        assertEquals(0L, m.tailMillis)
        assertNull(m.bargeInMillis)
        assertFalse(m.checksHerEcho)
        assertTrue(m.hearsOverHerVoice)
        assertEquals(listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.VOICE_COMMUNICATION), m.sources(unprocessed = false))
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_COMMUNICATION),
            m.sources(unprocessed = true),
        )
        assertFalse(m.cancelsEcho(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
    }

    @Test
    fun `on the loudspeaker the old echo rules stay until Phase 2`() {
        val m = HearingMode.LOUDSPEAKER
        assertTrue(m.herVoiceInTheRoom)
        assertEquals(HearingRules.TAIL_MILLIS, m.tailMillis)
        assertEquals(HearingRules.BARGE_IN_MILLIS, m.bargeInMillis)
        assertTrue(m.checksHerEcho)
        assertFalse(m.hearsOverHerVoice)
        assertEquals(listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION), m.sources(unprocessed = true))
        assertTrue(m.cancelsEcho(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
        assertFalse(m.cancelsEcho(MediaRecorder.AudioSource.VOICE_RECOGNITION))
    }

    @Test
    fun `the earbuds' own microphone only when he chose it, on Bluetooth earbuds with a call-style link`() {
        assertTrue(HearingMode.of(EarsOutput.EARBUDS, listOf(speaker, a2dp), wantEarbudMic = true, callLinks = listOf(sco)).earbudMic)
        assertTrue(HearingMode.of(EarsOutput.EARBUDS, listOf(AudioDeviceInfo.TYPE_BLE_HEADSET), wantEarbudMic = true, callLinks = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)).earbudMic)
        // Not chosen (the default).
        assertFalse(HearingMode.of(EarsOutput.EARBUDS, listOf(speaker, a2dp), wantEarbudMic = false, callLinks = listOf(sco)).earbudMic)
        // Wired earphones: their microphone needs no link.
        assertFalse(HearingMode.of(EarsOutput.EARBUDS, listOf(usb), wantEarbudMic = true, callLinks = emptyList()).earbudMic)
        // No call-style link offered.
        assertFalse(HearingMode.of(EarsOutput.EARBUDS, listOf(a2dp), wantEarbudMic = true, callLinks = listOf(speaker)).earbudMic)
        // Her voice on the loudspeaker.
        assertFalse(HearingMode.of(EarsOutput.LOUDSPEAKER, listOf(a2dp), wantEarbudMic = true, callLinks = listOf(sco)).earbudMic)
    }

    @Test
    fun `over the earbuds' own microphone the source follows the call-style link, still with earbud rules`() {
        val m = HearingMode(EarsOutput.EARBUDS, earbudMic = true)
        assertEquals(listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION), m.sources(unprocessed = true))
        assertEquals(0L, m.tailMillis)
        assertNull(m.bargeInMillis)
        assertFalse(m.cancelsEcho(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
    }
}
