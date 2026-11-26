package com.opendroid.ai.core.persona.measure

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The arithmetic of "Measure her brain": medians and percentiles, tokens a second, the share
 * of the prompt read from Venice's cache, what the calls cost, and what a listening beat's
 * round trip means for her cadence (§2.4: one beat in flight, so she beats at most every
 * 2 s and no faster than one round trip). Pure, and numbers only.
 */
object MeasureMaths {

    /** How often a new piece of his voice reaches her while he talks: her ears hand it on every 2 s, and she beats on each (§2.4). */
    const val BEAT_MILLIS = com.opendroid.ai.core.life.ears.Redecode.CHUNK_MILLIS

    /** A US-dollar price per million tokens in, out, and in from Venice's cache (null: no cache price known). */
    data class Prices(val inputPerMillion: Double, val outputPerMillion: Double, val cachedPerMillion: Double?)

    /** The [p]th percentile (0-100) of [values], read between the two nearest ranks; null for none. */
    fun percentile(values: List<Double>, p: Double): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val rank = p.coerceIn(0.0, 100.0) / 100.0 * (sorted.size - 1)
        val lo = floor(rank).toInt()
        val hi = ceil(rank).toInt()
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (rank - lo)
    }

    fun median(values: List<Double>): Double? = percentile(values, 50.0)

    /**
     * Tokens a second while she writes: the tokens after the first over the time from the first
     * to the last; null where fewer than two tokens came or no time passed between them.
     */
    fun tokensPerSecond(completionTokens: Int?, firstTokenMillis: Long?, lastTokenMillis: Long?): Double? {
        if (completionTokens == null || completionTokens < 2 || firstTokenMillis == null || lastTokenMillis == null) return null
        if (lastTokenMillis <= firstTokenMillis) return null
        return (completionTokens - 1) * 1000.0 / (lastTokenMillis - firstTokenMillis)
    }

    /** What a call cost: the prompt's uncached tokens at the input price, its cached tokens at the cache price, and the answer. */
    fun usd(promptTokens: Int, cachedTokens: Int, completionTokens: Int, prices: Prices): Double {
        val cached = cachedTokens.coerceIn(0, promptTokens)
        val cachePrice = prices.cachedPerMillion ?: prices.inputPerMillion
        return ((promptTokens - cached) * prices.inputPerMillion + cached * cachePrice + completionTokens * prices.outputPerMillion) / 1_000_000.0
    }

    /** The most [calls] calls of [promptTokens] in and [completionTokens] out can cost: none of it from the cache. */
    fun worstUsd(calls: Int, promptTokens: Int, completionTokens: Int, prices: Prices): Double =
        calls * usd(promptTokens, 0, completionTokens, prices)

    /** The gap between her listening beats that a beat's [roundTripMillis] allows: one beat for each new piece of his voice, no faster than one round trip. */
    fun beatMillis(roundTripMillis: Double): Double = maxOf(BEAT_MILLIS.toDouble(), roundTripMillis)

    /** One call as it was measured. Times are milliseconds from the moment it was sent. */
    data class Call(
        val code: Int,
        /** It answered and the stream came to an end with an answer. */
        val ok: Boolean,
        val firstTokenMillis: Long?,
        val lastTokenMillis: Long?,
        /** The whole round trip: from sending to the end of the stream. */
        val roundTripMillis: Long,
        /** When the request had gone up. */
        val uploadMillis: Long?,
        val bytesSent: Int,
        val promptTokens: Int?,
        val cachedTokens: Int?,
        val completionTokens: Int?,
        val finishReason: String?
    ) {
        val tokensPerSecond: Double? get() = tokensPerSecond(completionTokens, firstTokenMillis, lastTokenMillis)
    }

    /** What a model's calls came to. "Warm" calls are every answered call after the first answered one, whose prefix could be in the cache. */
    data class Summary(
        val calls: Int,
        val answered: Int,
        val firstTokenMedian: Double?,
        val firstTokenP90: Double?,
        val tokensPerSecondMedian: Double?,
        val roundTripMedian: Double?,
        val roundTripP90: Double?,
        val roundTripMax: Double?,
        val uploadMedian: Double?,
        val bytesSentMedian: Double?,
        val promptTokensMedian: Double?,
        val completionTokensMedian: Double?,
        /** cached_tokens on each call, in order; null where the answer did not say. */
        val cachedPerCall: List<Int?>,
        /** The first answered call's cached tokens: 0 when the prefix was new to Venice. */
        val cachedFirst: Int?,
        /** Of the warm calls' prompt tokens, the share Venice read from its cache; null where none said. */
        val warmCacheShare: Double?,
        val warmCalls: Int,
        val warmCallsWithHit: Int,
        /** Calls cut off at the token limit. */
        val lengthStops: Int,
        /** What the calls cost, from Venice's own counts; null without prices or counts. */
        val usd: Double?,
        /** How often she could beat on this brain: [beatMillis] of the median round trip. */
        val beatMillis: Double?
    )

    fun summarize(calls: List<Call>, prices: Prices?): Summary {
        val answered = calls.filter { it.ok }
        val warm = answered.drop(1)
        // Times are read on the warm calls, as her beats will be; with only one call, on that one.
        val timed = warm.ifEmpty { answered }
        val firstTokens = timed.mapNotNull { it.firstTokenMillis?.toDouble() }
        val roundTrips = timed.map { it.roundTripMillis.toDouble() }
        // Each warm call that said both counts: its cached tokens (never more than its prompt) and its prompt.
        val warmCounted = warm.mapNotNull { c ->
            val prompt = c.promptTokens
            val cached = c.cachedTokens
            if (prompt != null && cached != null && prompt > 0) cached.coerceAtMost(prompt) to prompt else null
        }
        val share = if (warmCounted.isEmpty()) null else warmCounted.sumOf { it.first.toLong() }.toDouble() / warmCounted.sumOf { it.second.toLong() }
        val usd = prices?.let { price ->
            answered.mapNotNull { c ->
                val prompt = c.promptTokens
                val out = c.completionTokens
                if (prompt != null && out != null) usd(prompt, c.cachedTokens ?: 0, out, price) else null
            }.takeIf { it.isNotEmpty() }?.sum()
        }
        val roundTripMedian = median(roundTrips)
        return Summary(
            calls = calls.size,
            answered = answered.size,
            firstTokenMedian = median(firstTokens),
            firstTokenP90 = percentile(firstTokens, 90.0),
            tokensPerSecondMedian = median(timed.mapNotNull { it.tokensPerSecond }),
            roundTripMedian = roundTripMedian,
            roundTripP90 = percentile(roundTrips, 90.0),
            roundTripMax = roundTrips.maxOrNull(),
            uploadMedian = median(timed.mapNotNull { it.uploadMillis?.toDouble() }),
            bytesSentMedian = median(timed.map { it.bytesSent.toDouble() }),
            promptTokensMedian = median(timed.mapNotNull { it.promptTokens?.toDouble() }),
            completionTokensMedian = median(timed.mapNotNull { it.completionTokens?.toDouble() }),
            cachedPerCall = calls.map { it.cachedTokens },
            cachedFirst = answered.firstOrNull()?.cachedTokens,
            warmCacheShare = share,
            warmCalls = warm.size,
            warmCallsWithHit = warm.count { (it.cachedTokens ?: 0) > 0 },
            lengthStops = answered.count { it.finishReason == "length" },
            usd = usd,
            beatMillis = roundTripMedian?.let(::beatMillis)
        )
    }

    /** Milliseconds as seconds with one decimal, for his screen; a dash for none. */
    fun seconds(millis: Double?): String = millis?.let { String.format(Locale.US, "%.1f s", it / 1000.0) } ?: "–"

    /** A share as a whole percentage; a dash for none. */
    fun percent(share: Double?): String = share?.let { String.format(Locale.US, "%.0f %%", it * 100) } ?: "–"

    /** A number with one decimal; a dash for none. */
    fun oneDecimal(value: Double?): String = value?.let { String.format(Locale.US, "%.1f", it) } ?: "–"

    /** Dollars as cents with two decimals. */
    fun cents(usd: Double?): String = usd?.let { String.format(Locale.US, "%.2f¢", it * 100) } ?: "–"
}
