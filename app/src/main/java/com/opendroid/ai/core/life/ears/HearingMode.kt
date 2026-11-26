package com.opendroid.ai.core.life.ears

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.MediaRecorder

/** Where her voice comes out: into the room, or into his ears. */
enum class EarsOutput {
    /** The phone's own speaker, or anything else that fills the room: her voice reaches the microphone. */
    LOUDSPEAKER,

    /** Earphones or earbuds, wired (USB-C) or Bluetooth: her voice is in his ears, not in the room. */
    EARBUDS,
}

/**
 * The rules her ears go by, chosen by where her voice comes out (CONTINUOUS_PLAN Phase 1,
 * earbuds mode). Pure.
 *
 *  - **Earbuds:** her voice is in his ears, so nothing he says is taken for her echo: no tail
 *    is cut after her line ([tailMillis] 0), no line he says is compared with hers, and there
 *    is no 600 ms rule ([bargeInMillis] null): his voice over hers counts as soon as his
 *    voiceprint accepts it. The microphone is read from the voice-recognition source, or the
 *    unprocessed one where the phone has it ([sources]), with no echo canceller in the way.
 *  - **Loudspeaker:** the old echo rules stay until Phase 2's echo test passes
 *    ([HearingRules.TAIL_MILLIS], [HearingRules.BARGE_IN_MILLIS]); what he says over her voice
 *    is lost to them, and she is told so (her "you, now" block reads [hearsOverHerVoice]).
 *  - **The earbuds' own microphone** ([earbudMic]): only when he chose it and Bluetooth earbuds
 *    are in. It needs the call-style link (SCO, or LE Audio's), which carries her voice at call
 *    quality; the microphone is then read from the voice-communication source, which follows
 *    that link. Otherwise, with Bluetooth earbuds in, the phone's own microphone hears him: her
 *    voice is in his ears, so that works for talking over each other, with the phone near him.
 */
data class HearingMode(val output: EarsOutput, val earbudMic: Boolean = false) {

    /** Her voice reaches the microphone. */
    val herVoiceInTheRoom: Boolean get() = output == EarsOutput.LOUDSPEAKER

    /** How long after her line the ears still take what they hear for her voice. */
    val tailMillis: Long get() = if (herVoiceInTheRoom) HearingRules.TAIL_MILLIS else 0L

    /** How long he must talk over her before it counts (with the echo canceller on); null: at once, by his voiceprint. */
    val bargeInMillis: Long? get() = if (herVoiceInTheRoom) HearingRules.BARGE_IN_MILLIS else null

    /** What he says while she speaks reaches her. */
    val hearsOverHerVoice: Boolean get() = !herVoiceInTheRoom

    /** Whether a transcript is compared with her lines, to tell her echo from his words. */
    val checksHerEcho: Boolean get() = herVoiceInTheRoom

    /**
     * The microphone sources to try, in order. [unprocessed]: the phone says it has the
     * unprocessed source (`AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`).
     */
    fun sources(unprocessed: Boolean): List<Int> = when {
        earbudMic -> listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        !herVoiceInTheRoom -> listOfNotNull(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.UNPROCESSED.takeIf { unprocessed },
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        )
        else -> listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.VOICE_RECOGNITION)
    }

    /** Whether the echo canceller is asked for on [source]: only where her voice is in the room. */
    fun cancelsEcho(source: Int): Boolean = herVoiceInTheRoom && source == MediaRecorder.AudioSource.VOICE_COMMUNICATION

    companion object {
        /**
         * Outputs that put her voice in his ears. A USB device that is not a headset may be a speaker, so it is not one.
         * The types are compile-time numbers matched against what the phone reports: one an older
         * Android does not know (LE Audio, hearing aids) is never reported there, so naming it is
         * safe, which lint's InlinedApi check cannot see.
         */
        @SuppressLint("InlinedApi")
        val EARBUD_TYPES: Set<Int> = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )

        /** Earbuds whose own microphone needs the call-style link. Types an older Android does not know are never reported there ([EARBUD_TYPES]). */
        @SuppressLint("InlinedApi")
        val BLUETOOTH_TYPES: Set<Int> = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
        )

        /** The call-style links that carry the earbuds' microphone. Types an older Android does not know are never reported there ([EARBUD_TYPES]). */
        @SuppressLint("InlinedApi")
        val CALL_LINK_TYPES: Set<Int> = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)

        /**
         * Where her voice comes out, from the types of the devices her voice is routed to
         * ([routed], when the phone can say; Android 13 and up) or else of every output that is
         * connected ([connected]): Android sends sound to earphones once they are in.
         */
        fun outputOf(routed: Collection<Int>?, connected: Collection<Int>): EarsOutput {
            val types = routed?.takeIf { it.isNotEmpty() } ?: connected
            return if (types.any { it in EARBUD_TYPES }) EarsOutput.EARBUDS else EarsOutput.LOUDSPEAKER
        }

        /**
         * The rules for now: [output] as [outputOf] found it, with the earbuds' own microphone
         * when he chose it ([wantEarbudMic]), Bluetooth earbuds are in ([connected]) and the
         * phone offers a call-style link to them ([callLinks]).
         */
        fun of(output: EarsOutput, connected: Collection<Int>, wantEarbudMic: Boolean, callLinks: Collection<Int>): HearingMode {
            val mic = wantEarbudMic && output == EarsOutput.EARBUDS &&
                connected.any { it in BLUETOOTH_TYPES } && callLinks.any { it in CALL_LINK_TYPES }
            return HearingMode(output, earbudMic = mic)
        }

        /** The rules before anything is known of the outputs: the loudspeaker's, the careful ones. */
        val LOUDSPEAKER = HearingMode(EarsOutput.LOUDSPEAKER)
    }
}
