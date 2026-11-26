package com.opendroid.ai.core.persona.measure

/**
 * Whether her brain's service returns token probabilities (D66, OS0): one tiny streamed call
 * asking for `logprobs`, with a fixed question and a one-word answer. A yes or a no, and nothing
 * kept: the probabilities themselves are not read, shown or stored, and nothing of anyone is in
 * the call.
 */
object LogprobsCheck {

    enum class Verdict(val words: String) {
        YES("it returned token probabilities"),
        NO("it answered without token probabilities"),
        REFUSED("it turned the request for token probabilities down"),
        UNKNOWN("the check says nothing: the call did not get through")
    }

    class Outcome(val model: String, val verdict: Verdict, val code: Int)

    /** What the answer says. */
    fun judge(answered: Boolean, pieces: Int, code: Int): Verdict = when {
        answered && pieces > 0 -> Verdict.YES
        answered -> Verdict.NO
        MeasureCalls.turnsDownAnOption(code) -> Verdict.REFUSED
        else -> Verdict.UNKNOWN
    }

    fun body(model: String, options: String?, providerOptions: String?): ByteArray = MeasureCalls.body(
        model = model,
        messages = listOf(
            MeasureCalls.message("system", "You answer with one word."),
            MeasureCalls.message("user", "A test of the connection. Answer with the word ok.")
        ),
        maxTokens = 5,
        temperature = 0f,
        options = options,
        providerOptions = providerOptions,
        cacheKey = null,
        extra = mapOf("logprobs" to true, "top_logprobs" to 1)
    )

    suspend fun check(wire: MeasureWire, model: String, options: String?, providerOptions: String?): Outcome {
        val sent = MeasureCalls.send(wire, body(model, options, providerOptions))
        return Outcome(model, judge(sent.call.ok, sent.record?.logprobPieces ?: 0, sent.streamed.code), sent.streamed.code)
    }
}
