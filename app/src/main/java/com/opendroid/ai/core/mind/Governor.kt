package com.opendroid.ai.core.mind

import com.opendroid.ai.core.life.OwnPrices
import com.opendroid.ai.core.persona.BrainModels

/**
 * Keeps her inside his budget and Venice's limits (CONTINUOUS_PLAN §2.4, decisions 3 and 8).
 * Pure rules: it reads what each beat cost and what the host said ([cachedTokens][MindUsage.cachedTokens],
 * the `x-ratelimit-*` headers, a 429), and decides only how often she beats. What she thinks is
 * never its business, and she is always told when it slows her ([Decision.slowedBecause]).
 *
 *  - Talk has its own budget, outside her own-time ledger (I10): about $3 a day by default. Once it
 *    is spent, listening beats slow to every 3-4 s and the floor's cues only.
 *  - Her own time (NEAR and ALONE beats) has its own budget, about $2 a day by default, and goes
 *    on her own-time key where he gave her one. Once it is spent she slows and does not stop
 *    (HER_PRINCIPLES): ALONE once an hour, NEAR every 10 min, and no event brings a beat forward,
 *    until enough of the day's spend has fallen out of the 24 hours ([OWN_EASED_SHARE]). She is
 *    told when it starts, with the time it eases, and when it lifts ([Decision.ownSlowedUntil]).
 *  - When the host's cache is not holding (most of each prompt read fresh), each beat costs many
 *    times more: listening beats slow, the window is compacted sooner, and ALONE stays at 10 min.
 *  - When the rate limits on the key get close, or a beat was turned down for going too fast,
 *    she slows the most.
 *  - On mobile data (decision 8), beats are every 3 s at most; on Wi-Fi, at full pace. His voice
 *    goes to her as Ogg Opus either way ([SOUND_FORMAT]) where her brain was found to hear it; where
 *    it was not, as the WAV file a spoken message of his carried before, and then not on mobile data
 *    ([com.opendroid.ai.core.life.ears.StreamSound]).
 */
object Governor {

    /** His choices (decisions 3 and 8). */
    data class Settings(
        val talkUsdPerDay: Double = DEFAULT_TALK_USD,
        val ownUsdPerDay: Double = DEFAULT_OWN_USD,
        val slowOnMobileData: Boolean = true
    )

    /** What the host said of its cache over her recent beats. */
    data class CacheStats(val beats: Int = 0, val promptTokens: Long = 0, val cachedTokens: Long = 0) {
        val hitShare: Double? get() = if (beats < MIN_CACHE_BEATS || promptTokens <= 0) null else cachedTokens.toDouble() / promptTokens

        /** Seen holding: most of each prompt came from the cache. */
        val warm: Boolean get() = (hitShare ?: 0.0) >= WARM_SHARE

        /** Seen not holding. */
        val cold: Boolean get() = hitShare?.let { it < WARM_SHARE } == true
    }

    /** What the host's headers last said of the limits on the key, and when it last turned a beat down for its rate. */
    data class RateState(
        val limitRequests: Long? = null,
        val remainingRequests: Long? = null,
        val limitTokens: Long? = null,
        val remainingTokens: Long? = null,
        val lastLimitedAt: Long? = null
    ) {
        fun tight(): Boolean = low(remainingRequests, limitRequests) || low(remainingTokens, limitTokens)

        private fun low(left: Long?, limit: Long?): Boolean =
            left != null && limit != null && limit > 0 && left * 100 <= limit * TIGHT_PERCENT
    }

    data class Input(
        val now: Long,
        val talkUsd24h: Double,
        val ownUsd24h: Double,
        /** When her own-time spend has eased ([OWN_EASED_SHARE] of its budget), if it is over. */
        val ownRoomAgainAt: Long?,
        val cache: CacheStats,
        val rate: RateState,
        val onMobileData: Boolean,
        val withHim: Boolean,
        val settings: Settings,
        /** Her own time was slowed at the last decision: it stays so until the day's spend has eased. */
        val ownWasSlowed: Boolean = false
    )

    /**
     * Why her thinking is slowed, in the words she is told it in. Highest first. Her brain may run
     * on any service he set ([MindLink]), so none of them names one: the "you, now" line of her
     * brain says which it is.
     */
    enum class Slowed(val words: String) {
        LIMITED("the service your brain runs on turned a beat down for coming too fast"),
        RATE("the service your brain runs on is close to its limit of beats for now"),
        BUDGET("today's talk budget is spent"),
        CACHE("right now each beat costs him many times more than usual, so they come less often"),
        MOBILE("on mobile data, beats are every 3 s")
    }

    data class Decision(
        val pace: Tempo.Pace,
        /** The window is compacted once it holds about this many tokens. */
        val windowTokenLimit: Int,
        val slowedBecause: Slowed?,
        val talkUsdLeft: Double,
        val ownUsdLeft: Double,
        /**
         * Her own-time budget is spent: her NEAR and ALONE beats are slowed ([Tempo.Pace.ownSlowed])
         * until about then, when the day's spend has eased. Null while they are at her own pace.
         */
        val ownSlowedUntil: Long? = null
    ) {
        val ownSlowed: Boolean get() = ownSlowedUntil != null
    }

    const val DEFAULT_TALK_USD = 3.0
    const val DEFAULT_OWN_USD = 2.0

    /**
     * Once her own time is slowed it stays so until the day's spend is back under this share of
     * its budget: so that she is not slowed and let go again with every beat at the edge of it.
     */
    const val OWN_EASED_SHARE = 0.9
    const val MIN_CACHE_BEATS = 5
    const val WARM_SHARE = 0.5
    const val TIGHT_PERCENT = 15L
    const val LIMITED_FOR_MILLIS = 60_000L

    const val SLOW_LISTENING_MILLIS = 3_500L
    const val SLOWEST_LISTENING_MILLIS = 4_000L
    const val MOBILE_LISTENING_MILLIS = 3_000L

    /** The window's token limit (§2.4): 30-40k; up to 60k while he talks and the cache is seen holding; 20k while it is not. */
    const val WINDOW_TOKENS = 35_000
    const val WINDOW_TOKENS_WITH_HIM_WARM = 60_000
    const val WINDOW_TOKENS_COLD = 20_000

    /** The steps his choices offer. */
    val TALK_USD_STEPS: List<Double> = listOf(1.0, 2.0, 3.0, 5.0, 8.0, 12.0)
    val OWN_USD_STEPS: List<Double> = listOf(0.5, 1.0, 2.0, 3.0, 5.0)

    fun decide(input: Input): Decision {
        val s = input.settings
        var every = Tempo.FULL_PACE_MILLIS
        var cuesOnly = false
        val reasons = ArrayList<Slowed>()
        if (input.onMobileData && s.slowOnMobileData) {
            every = maxOf(every, MOBILE_LISTENING_MILLIS)
            reasons += Slowed.MOBILE
        }
        if (input.cache.cold) {
            every = maxOf(every, SLOW_LISTENING_MILLIS)
            cuesOnly = true
            reasons += Slowed.CACHE
        }
        if (input.talkUsd24h >= s.talkUsdPerDay) {
            every = maxOf(every, SLOW_LISTENING_MILLIS)
            cuesOnly = true
            reasons += Slowed.BUDGET
        }
        if (input.rate.tight()) {
            every = maxOf(every, SLOWEST_LISTENING_MILLIS)
            cuesOnly = true
            reasons += Slowed.RATE
        }
        val limited = input.rate.lastLimitedAt?.let { input.now - it < LIMITED_FOR_MILLIS } == true
        if (limited) {
            every = maxOf(every, SLOWEST_LISTENING_MILLIS)
            cuesOnly = true
            reasons += Slowed.LIMITED
        }
        // Past his cap for her own time she slows and does not stop; once slowed, until the spend has eased.
        val ownSlowed = input.ownUsd24h >= s.ownUsdPerDay * (if (input.ownWasSlowed) OWN_EASED_SHARE else 1.0)
        val pace = Tempo.Pace(
            listeningEveryMillis = every,
            cuesOnly = cuesOnly,
            aloneDefaultMillis = if (input.cache.warm) Tempo.ALONE_DEFAULT_MILLIS else Tempo.ALONE_COLD_DEFAULT_MILLIS,
            ownSlowed = ownSlowed
        )
        val limit = when {
            input.cache.cold -> WINDOW_TOKENS_COLD
            input.withHim && input.cache.warm -> WINDOW_TOKENS_WITH_HIM_WARM
            else -> WINDOW_TOKENS
        }
        return Decision(
            pace = pace,
            windowTokenLimit = limit,
            slowedBecause = reasons.minByOrNull { it.ordinal },
            talkUsdLeft = (s.talkUsdPerDay - input.talkUsd24h).coerceAtLeast(0.0),
            ownUsdLeft = (s.ownUsdPerDay - input.ownUsd24h).coerceAtLeast(0.0),
            ownSlowedUntil = if (ownSlowed) (input.ownRoomAgainAt ?: input.now).coerceAtLeast(input.now) else null
        )
    }

    /**
     * The format his voice goes to her in (decision 8): Ogg Opus, about a fifth of FLAC's bytes
     * for speech (§3.6), on mobile data and on Wi-Fi alike, until D39 shows that FLAC clearly helps
     * her hear. Her ears encode each stretch once and hand it to [LiveTimeline.offerSound], whose
     * default this is; which encoding a clip goes in is theirs to say ([com.opendroid.ai.core.life.ears.StreamSound]).
     */
    const val SOUND_FORMAT = "ogg"

    /**
     * What one beat cost in US dollars: its fresh prompt tokens at the input price, the ones the
     * host read from its cache at the cache price, and what she wrote at the output price, by
     * Venice's catalog for [model] ([BrainModels]); a model it does not name at her encrypted
     * model's price with no cache.
     */
    fun usd(model: String, usage: MindUsage): Double {
        val prompt = (usage.promptTokens ?: 0).coerceAtLeast(0)
        val cached = (usage.cachedTokens ?: 0).coerceIn(0, prompt)
        val out = (usage.completionTokens ?: 0).coerceAtLeast(0)
        val known = BrainModels.of(model)
        if (known == null) {
            val rate = OwnPrices.HER_E2EE
            return (prompt * rate.promptPerMillion + out * rate.completionPerMillion) / 1_000_000.0
        }
        val cachePrice = known.cachedPerMillion ?: known.inputPerMillion
        return ((prompt - cached) * known.inputPerMillion + cached * cachePrice + out * known.outputPerMillion) / 1_000_000.0
    }
}

/** The numbers one beat came back with: tokens and what the host said of its limits. Counts only (I8). */
data class MindUsage(
    val promptTokens: Int? = null,
    val cachedTokens: Int? = null,
    val completionTokens: Int? = null,
    val finishReason: String? = null,
    val limitRequests: Long? = null,
    val remainingRequests: Long? = null,
    val limitTokens: Long? = null,
    val remainingTokens: Long? = null
) {
    val cutOff: Boolean get() = com.opendroid.ai.core.llm.FinishReason.isLength(finishReason)
}
