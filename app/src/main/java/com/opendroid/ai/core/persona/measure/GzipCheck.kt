package com.opendroid.ai.core.persona.measure

/**
 * Whether Venice takes gzip-compressed request bodies (D48): one tiny streamed call sent
 * plain, then the same call compressed with `Content-Encoding: gzip`. Only an answer to the
 * compressed one that streams like the plain one's says Venice read it: a server that ignored
 * the header would try to read the compressed bytes as JSON and turn the call down. With the
 * plain call failing too the check says nothing. Also how much a listening beat's body
 * shrinks compressed, worked out on the phone. Nothing of anyone is in either call.
 */
object GzipCheck {

    enum class Verdict(val words: String) {
        ACCEPTED("Venice took the compressed body and answered it"),
        REFUSED("Venice turned the compressed body down"),
        UNKNOWN("the check says nothing: the plain call did not get through either, or the compressed one failed on the way")
    }

    class Outcome(
        val verdict: Verdict,
        val plainCode: Int,
        val gzipCode: Int,
        /** A listening beat's body (the speed measure's first call), plain and compressed, in bytes. */
        val beatBytes: Int,
        val beatGzipBytes: Int
    ) {
        val ratio: Double get() = if (beatBytes == 0) 1.0 else beatGzipBytes.toDouble() / beatBytes
    }

    /** What the two answers say. */
    fun judge(plainOk: Boolean, gzipOk: Boolean, gzipCode: Int): Verdict = when {
        !plainOk -> Verdict.UNKNOWN
        gzipOk -> Verdict.ACCEPTED
        gzipCode in setOf(400, 406, 411, 413, 415, 422) -> Verdict.REFUSED
        else -> Verdict.UNKNOWN
    }

    /** The tiny call both ways: a fixed question, a one-word answer. */
    fun tinyBody(model: String, options: String?, providerOptions: String?, thinkingSwitches: Boolean = true): ByteArray = MeasureCalls.body(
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
        thinkingSwitches = thinkingSwitches
    )

    suspend fun check(wire: MeasureWire, model: String, runId: String, options: String?, providerOptions: String?): Outcome {
        var body = tinyBody(model, options, providerOptions)
        var plain = MeasureCalls.send(wire, body)
        if (!plain.call.ok && MeasureCalls.turnsDownAnOption(plain.streamed.code)) {
            body = tinyBody(model, options, providerOptions, thinkingSwitches = false)
            plain = MeasureCalls.send(wire, body)
        }
        val packed = MeasureCalls.send(wire, body, gzip = true)
        val beat = MeasureCalls.body(
            model = model,
            messages = SpeedRun.messages(SpeedRun.prefix(runId, SpeedRun.PREFIX_TOKENS), 0),
            maxTokens = SpeedRun.MAX_TOKENS,
            temperature = SpeedRun.TEMPERATURE,
            options = options,
            providerOptions = providerOptions,
            cacheKey = SpeedRun.cacheKey(runId, model)
        )
        return Outcome(
            verdict = judge(plain.call.ok, packed.call.ok, packed.streamed.code),
            plainCode = plain.streamed.code,
            gzipCode = packed.streamed.code,
            beatBytes = beat.size,
            beatGzipBytes = MeasureWire.gzip(beat).size
        )
    }
}
