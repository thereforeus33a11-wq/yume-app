package com.opendroid.ai.core.voice

import com.opendroid.ai.core.agent.AgentState

/**
 * What a microphone that opens for his words listens for.
 *
 * While a plan waits for his answer, that answer is what is listened for. A listen for a
 * new request would put Listening in the place of the proposal and lose it, and his
 * "approve" would arrive as a chat message, which withdraws the plan it was meant to
 * run. That holds however the microphone was opened: by the wake phrase, by a tap on
 * the floating button, or by his side button.
 *
 * With the phone locked none of those opens a microphone for a command or a yes ([TalkOnly]):
 * the open microphone never does more for a voice in the room than his lock screen would let it.
 * What such a voice says reaches her as talk only, and a command of hers that repeats it while
 * the phone is still locked waits in the chat for his yes, which he gives once he unlocks (the one
 * decision about how a plan of hers starts, in her rein's own file).
 */
internal sealed interface ListenFor {

    /** A new request. */
    data object Request : ListenFor

    /** His yes or no to the plan [planId]. Anything else he says is a new request. */
    data class Answer(val planId: String) : ListenFor

    /**
     * The phone is locked: his lock screen stands between whoever holds it and his phone, and a
     * side button, a wake phrase or a tap proves nothing of who that is. No microphone of the
     * app's opens for a command or a yes. Her ears, where they are open, hear what is said as
     * talk to her only, as they hear anything while the phone is locked.
     */
    data object TalkOnly : ListenFor

    companion object {
        /** What to listen for while the loop is in [state], with the phone [locked] or not. */
        fun whileIn(state: AgentState, locked: Boolean): ListenFor = when {
            locked -> TalkOnly
            state is AgentState.PlanProposed -> Answer(state.plan.planId)
            else -> Request
        }

        /**
         * What the floating button shows for [state]. The listen for his answer leaves
         * the proposal in place, so by the state alone the button would look the same
         * before and after he taps it, and he could not tell that the phone is listening.
         * While a microphone of the app is open over a waiting plan ([microphoneOpen],
         * see [OpenMicrophones]) the button shows listening.
         */
        fun shownOnButton(state: AgentState, microphoneOpen: Boolean): AgentState =
            if (microphoneOpen && state is AgentState.PlanProposed) AgentState.Listening else state
    }
}
