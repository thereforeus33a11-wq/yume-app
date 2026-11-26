package com.opendroid.ai.core.service

import com.opendroid.ai.core.voice.VoiceApprovalIntent
import com.opendroid.ai.core.voice.VoiceApprovalParser

/**
 * What the phone's own mechanics do with his settled speech said to her while her mind runs
 * ([com.opendroid.ai.core.life.ears.HerEars.Room.forThePhone]). Her mind has the same speech
 * already, so nothing here is a turn of hers. Pure.
 *
 * Only his enrolled voice with the phone unlocked does anything: the open microphone never does
 * more for a voice in the room than his lock screen would let it. While a plan he was told about
 * waits for his answer, a yes or a no answers it; anything else he said may be a command for the
 * phone, which the loop sorts ([com.opendroid.ai.core.agent.AgentLoop.commandHeard]): talk to her
 * does nothing there.
 */
internal object HeardForThePhone {
    enum class Does { NOTHING, APPROVE, REJECT, MAYBE_COMMAND }

    fun decide(text: String, provenHis: Boolean, locked: Boolean, planWaits: Boolean): Does = when {
        !provenHis || locked -> Does.NOTHING
        !planWaits -> Does.MAYBE_COMMAND
        else -> when (VoiceApprovalParser.parseAnswerOrRequest(text)) {
            VoiceApprovalIntent.APPROVE -> Does.APPROVE
            VoiceApprovalIntent.REJECT -> Does.REJECT
            VoiceApprovalIntent.NONE -> Does.MAYBE_COMMAND
        }
    }
}
