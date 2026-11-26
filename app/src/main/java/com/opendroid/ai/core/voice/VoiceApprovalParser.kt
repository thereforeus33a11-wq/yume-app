package com.opendroid.ai.core.voice

enum class VoiceApprovalIntent { APPROVE, REJECT, NONE }

/**
 * Fuzzy intent match for the spoken plan-approval prompt ("Say approve to
 * run, or cancel"). Reject wins over approve. Approve only matches when the
 * whole utterance is a bare affirmative, so a negation in any language ("don't
 * approve", "run mat karo") falls through to NONE instead of running the plan.
 * NONE is the safe answer for anything unclear: a misheard approval runs the
 * plan and a misheard rejection clears it, while NONE leaves it waiting in the
 * modal.
 * Deliberately NOT a grant mechanism — nothing spoken may widen the
 * allowlist (upstream issue 18 spec, voice section).
 */
object VoiceApprovalParser {

    private const val AFFIRMATIVE = """approve|yes|haan|sí|si|sim|run|execute|go ahead|do it"""

    private val rejectPattern = Regex(
        """\b(cancel|stop|reject|no)\b|\b(don['’]?t|do not)\s+(run|do|execute)\b""",
        RegexOption.IGNORE_CASE
    )
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val approveUtterance = Regex(
        """(?:(?:okay|ok|please) )*(?:$AFFIRMATIVE)(?: (?:and )?(?:$AFFIRMATIVE))*(?: (?:it|that|this|the plan|please|now))*"""
    )

    // The words of [rejectPattern] as they stand once the utterance is normalised: the
    // apostrophe of "don't" has become a space by then.
    private const val NEGATIVE = """cancel|stop|reject|no|(?:don t|dont|do not) (?:run|do|execute)"""
    private val rejectUtterance = Regex(
        """(?:(?:okay|ok|please|yes|actually) )*(?:$NEGATIVE)(?: (?:and )?(?:$NEGATIVE))*""" +
            """(?: (?:it|that|this|the plan|please|now|thanks|thank you|gracias))*"""
    )

    fun parse(utterance: String): VoiceApprovalIntent = when {
        rejectPattern.containsMatchIn(utterance) -> VoiceApprovalIntent.REJECT
        approveUtterance.matches(normalize(utterance)) -> VoiceApprovalIntent.APPROVE
        else -> VoiceApprovalIntent.NONE
    }

    /**
     * The same question for a microphone he opened himself while a plan waits, by the
     * wake phrase or by a tap on the floating button. He may be answering the plan, or
     * he may be asking for something else, and then a "no", a "stop" or a "cancel"
     * somewhere in what he says is part of the request: "stop the music", "cancel my
     * seven o'clock alarm", "tell her there is no need to come". Taken for a rejection,
     * the plan would be recorded as turned down by him and the request would be lost
     * without a word.
     *
     * So here a no counts only when it is all he said, the way a yes always has to be
     * ([isBareReject]). Everything else is NONE, which that listen hands on as a new
     * request. [parse] stays as it is for the listen that follows the spoken prompt:
     * the phone has just asked "approve or cancel", and what comes back is an answer.
     */
    fun parseAnswerOrRequest(utterance: String): VoiceApprovalIntent = when (val heard = parse(utterance)) {
        VoiceApprovalIntent.REJECT -> if (isBareReject(utterance)) heard else VoiceApprovalIntent.NONE
        else -> heard
    }

    /**
     * True when [utterance] is nothing but a rejection: one of the words that reject, with
     * at most a filler before it and "it", "that", "the plan" or a thanks behind it.
     */
    fun isBareReject(utterance: String): Boolean = rejectUtterance.matches(normalize(utterance))

    private fun normalize(utterance: String): String =
        utterance.lowercase().replace(separators, " ").trim()
}
