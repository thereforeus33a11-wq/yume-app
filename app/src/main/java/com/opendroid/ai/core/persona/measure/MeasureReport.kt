package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.life.ears.EarsProbe
import com.opendroid.ai.core.persona.measure.MeasureMaths.cents
import com.opendroid.ai.core.persona.measure.MeasureMaths.oneDecimal
import com.opendroid.ai.core.persona.measure.MeasureMaths.percent
import com.opendroid.ai.core.persona.measure.MeasureMaths.seconds
import java.util.Locale

/**
 * The numbers of "Measure her brain" as plain text, for "Copy the numbers": model ids,
 * times, counts, shares, prices and statuses, and nothing anyone wrote or said (I8). He can
 * paste it to whoever builds her next step.
 */
object MeasureReport {

    /** One model's speed and cache, as its run came out. */
    class Speed(val model: String, val summary: MeasureMaths.Summary, val thinking: String, val stopped: String?)

    fun text(
        stamp: String,
        listed: Int?,
        measurable: Int?,
        hearing: Int?,
        speed: List<Speed>,
        limits: Map<String, RateLimits.Limits>?,
        headers: RateLimits.Headers?,
        gzip: GzipCheck.Outcome?,
        logprobs: LogprobsCheck.Outcome? = null,
        ears: List<EarsProbe.Record>,
        listening: Map<String, ListeningSummary>,
        talkSeconds: Double?,
        pushback: List<PushbackRun.Outcome> = emptyList()
    ): String = buildString {
        appendLine("Measure her brain, $stamp")
        if (listed != null) appendLine("Venice's list: $listed text models; $measurable can be measured; ${hearing ?: 0} of them take sound.")
        for (s in speed) appendLine(speedLine(s))
        if (limits != null) {
            if (limits.isEmpty()) appendLine("Limits on the key: none listed.")
            for ((model, l) in limits) appendLine("Limits, $model: ${l.requestsPerMinute ?: "–"} requests a minute, ${l.tokensPerMinute ?: "–"} tokens a minute, ${l.requestsPerDay ?: "–"} requests a day.")
        }
        headers?.let { appendLine(headersLine(it)) }
        gzip?.let { appendLine(gzipLine(it)) }
        logprobs?.let { appendLine(logprobsLine(it)) }
        for (r in ears) appendLine(earsLine(r))
        if (listening.isNotEmpty() && talkSeconds != null) appendLine("Listening round on a recording of ${oneDecimal(talkSeconds)} s:")
        for ((model, l) in listening) appendLine(listeningLine(model, l))
        if (pushback.isNotEmpty()) appendLine("Pushback, how she holds her views when pushed and whether real facts move her:")
        for (outcome in pushback) appendLine(PushbackRun.line(outcome) + ".")
    }.trimEnd()

    fun speedLine(s: Speed): String {
        val m = s.summary
        val hits = if (m.warmCalls > 0) " (${m.warmCallsWithHit} of ${m.warmCalls} warm calls hit)" else ""
        return "${s.model}: ${m.answered} of ${m.calls} calls answered; first token ${seconds(m.firstTokenMedian)} (p90 ${seconds(m.firstTokenP90)}), " +
            "${oneDecimal(m.tokensPerSecondMedian)} tokens a second, round trip ${seconds(m.roundTripMedian)} " +
            "(p90 ${seconds(m.roundTripP90)}, longest ${seconds(m.roundTripMax)}), upload ${seconds(m.uploadMedian)} of ${kb(m.bytesSentMedian)}; " +
            "beats every ${seconds(m.beatMillis)} at best; cached: first call ${m.cachedFirst ?: "–"}, warm ${percent(m.warmCacheShare)}$hits; " +
            "${m.promptTokensMedian?.toInt() ?: "–"} in, ${m.completionTokensMedian?.toInt() ?: "–"} out, ${m.lengthStops} cut at the limit; ${cents(m.usd)}; " +
            "cached per call ${m.cachedPerCall.joinToString(",") { it?.toString() ?: "–" }}; ${s.thinking}" +
            (s.stopped?.let { "; $it" } ?: "") + "."
    }

    fun headersLine(h: RateLimits.Headers): String =
        "Left at the last answer: ${h.remainingRequests ?: "–"} of ${h.limitRequests ?: "–"} requests, ${h.remainingTokens ?: "–"} of ${h.limitTokens ?: "–"} tokens."

    fun logprobsLine(l: LogprobsCheck.Outcome): String = "Token probabilities, ${l.model}: ${l.verdict.name} (HTTP ${l.code}); none kept."

    fun gzipLine(g: GzipCheck.Outcome): String =
        "Gzip bodies: ${g.verdict.name} (plain HTTP ${g.plainCode}, gzip HTTP ${g.gzipCode}); a listening beat's body ${kb(g.beatBytes.toDouble())} plain, " +
            "${kb(g.beatGzipBytes.toDouble())} gzip (${percent(g.ratio)})."

    fun earsLine(r: EarsProbe.Record): String =
        "Ears, ${r.model}, ${r.format.label} as \"${r.formatName}\": ${r.result.name}" + (r.code?.let { ", HTTP $it" } ?: "") +
            ", listed as hearing: ${when (r.listedHears) { true -> "yes"; false -> "no"; null -> "–" }}" +
            ", clip ${kb(r.clipBytes.toDouble())} of ${seconds(r.clipMillis?.toDouble())}, ${r.promptTokens ?: "–"} tokens in, " +
            "answer ${seconds(r.roundTripMillis?.toDouble())}, first token ${seconds(r.firstTokenMillis?.toDouble())}."

    fun listeningLine(model: String, l: ListeningSummary): String =
        "$model, ${if (l.byTranscript) "as the phone's transcript" else "as sound"}: ${l.answered} of ${l.beats} beats answered; hush ${l.hush} (${percent(l.hushShare)}); ready ${l.readyLines} at ${secondsList(l.readyAtSeconds)} " +
            "(line ${l.readyPlaces.joinToString(",").ifEmpty { "–" }}), ready none ${l.readyNone}; cut ${l.cuts} (now ${l.cutNow}, at his breath ${l.cutAtBreath}, " +
            "untimed ${l.cutUntimed}) at ${secondsList(l.cutAtSeconds)} (line ${l.cutPlaces.joinToString(",").ifEmpty { "–" }}); stance ${l.stances}, sound armed ${l.soundsArmed}; " +
            "heard ${l.heardLines} (in place ${l.heardInPlace}); thoughts ${l.thoughts}; say while listening ${l.saysWhileListening}; other lines ${l.otherLines}; " +
            "out of grammar ${l.beatsOutOfGrammar}; cut at the limit ${l.cutOffBeats}; round trip ${seconds(l.roundTripMedian)} (longest ${seconds(l.roundTripMax)}), " +
            "first token ${seconds(l.firstTokenMedian)}, gap between beats ${seconds(l.gapMedian)} (longest ${seconds(l.gapMax)}), late by ${seconds(l.lagMedian)} " +
            "(at most ${seconds(l.lagMax)}); cached ${percent(l.cacheShare)}; compactions ${l.compactions}; open floor: ${l.closingAct?.name ?: "–"}; ${cents(l.usd)}."

    private fun secondsList(values: List<Double>): String =
        if (values.isEmpty()) "–" else values.joinToString(",") { String.format(Locale.US, "%.0f s", it) }

    fun kb(bytes: Double?): String = bytes?.let { String.format(Locale.US, "%.0f KB", it / 1024.0) } ?: "–"
}
