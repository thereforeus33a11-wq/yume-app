package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.persona.measure.BeatLines.Act

/**
 * What a listening round came to (D49), in numbers only: whether his talk went as sound or as
 * the phone's transcript, how often she answered `hush`, how
 * many `ready:` and `cut:` lines she wrote and where in the talk (seconds, and which line of
 * its beat), how her beats kept to the grammar, and how her cadence held up: the round trip,
 * the gap from one beat's start to the next, and how late a beat set off after the stretch it
 * carried. Pure.
 */
data class ListeningSummary(
    val beats: Int,
    val answered: Int,
    /** Beats that let the talk pass: their act line was `hush`, or they held nothing, or only thoughts. */
    val hush: Int,
    val hushShare: Double?,
    val readyLines: Int,
    val readyNone: Int,
    /** The seconds of the talk heard when each `ready:` line was written. */
    val readyAtSeconds: List<Double>,
    /** Which line of its beat each `ready:` line was (1 the first). */
    val readyPlaces: List<Int>,
    val cutNow: Int,
    val cutAtBreath: Int,
    val cutUntimed: Int,
    val cutAtSeconds: List<Double>,
    val cutPlaces: List<Int>,
    val stances: Int,
    val soundsArmed: Int,
    val heardLines: Int,
    /** Beats whose `heard:` came right after the act line, as the grammar puts it. */
    val heardInPlace: Int,
    val thoughts: Int,
    /** `say:` while he talked: the open floor's line, out of place in a listening beat. */
    val saysWhileListening: Int,
    val otherLines: Int,
    /** Beats whose first line was a line outside the grammar; a beat of nothing, or of thoughts only, is hush, never this. */
    val beatsOutOfGrammar: Int,
    val cutOffBeats: Int,
    val roundTripMedian: Double?,
    val roundTripMax: Double?,
    val firstTokenMedian: Double?,
    val gapMedian: Double?,
    val gapMax: Double?,
    val lagMedian: Double?,
    val lagMax: Double?,
    val cacheShare: Double?,
    val usd: Double?,
    /** The act line of the beat on the open floor; null where it gave none. */
    val closingAct: Act?,
    val compactions: Int,
    /** His talk went as the phone's transcript, not as sound. */
    val byTranscript: Boolean = false
) {
    val cuts: Int get() = cutNow + cutAtBreath + cutUntimed

    companion object {
        /**
         * A beat that lets the talk pass: `hush`, or nothing at all, or only thoughts. Her rules say
         * writing nothing is the same as hush, so an empty beat is hush and never out of grammar.
         */
        fun letsItPass(lines: BeatLines.Read): Boolean =
            lines.first == Act.HUSH || lines.acts.all { it == Act.THOUGHT }

        fun of(outcome: ListeningRound.Outcome, prices: MeasureMaths.Prices?): ListeningSummary {
            val listening = outcome.beats.filter { !it.closing }
            // Each answered beat with the kinds of its lines.
            val answered = listening.mapNotNull { beat -> beat.lines?.let { beat to it } }
            fun at(act: Act) = answered.flatMap { (beat, lines) -> List(lines.count(act)) { beat.talkToMillis / 1000.0 } }
            fun places(vararg acts: Act) = answered.flatMap { (_, lines) -> acts.flatMap { lines.places(it) }.sorted().map { it + 1 } }
            fun count(act: Act) = answered.sumOf { (_, lines) -> lines.count(act) }
            val ok = listening.filter { it.call.ok }
            val warm = ok.drop(1).mapNotNull { b -> b.call.promptTokens?.let { p -> (b.call.cachedTokens ?: 0).coerceAtMost(p) to p } }
            val starts = listening.map { it.startedAtMillis.toDouble() }
            val gaps = starts.zipWithNext { a, b -> b - a }
            val hush = answered.count { (_, lines) -> letsItPass(lines) }
            val all = outcome.beats.filter { it.call.ok }
            return ListeningSummary(
                beats = listening.size,
                answered = answered.size,
                hush = hush,
                hushShare = if (answered.isEmpty()) null else hush.toDouble() / answered.size,
                readyLines = count(Act.READY),
                readyNone = count(Act.READY_NONE),
                readyAtSeconds = at(Act.READY),
                readyPlaces = places(Act.READY),
                cutNow = count(Act.CUT_NOW),
                cutAtBreath = count(Act.CUT_AT_BREATH),
                cutUntimed = count(Act.CUT_UNTIMED),
                cutAtSeconds = (at(Act.CUT_NOW) + at(Act.CUT_AT_BREATH) + at(Act.CUT_UNTIMED)).sorted(),
                cutPlaces = places(Act.CUT_NOW, Act.CUT_AT_BREATH, Act.CUT_UNTIMED),
                stances = count(Act.STANCE),
                soundsArmed = answered.count { (_, lines) -> lines.soundArmed },
                heardLines = count(Act.HEARD),
                heardInPlace = answered.count { (_, lines) -> lines.heardInPlace },
                thoughts = count(Act.THOUGHT),
                saysWhileListening = count(Act.SAY),
                otherLines = count(Act.OTHER),
                beatsOutOfGrammar = answered.count { (_, lines) -> !lines.opensWithAct && !letsItPass(lines) },
                cutOffBeats = ok.count { it.call.finishReason == "length" },
                roundTripMedian = MeasureMaths.median(ok.map { it.call.roundTripMillis.toDouble() }),
                roundTripMax = ok.maxOfOrNull { it.call.roundTripMillis.toDouble() },
                firstTokenMedian = MeasureMaths.median(ok.mapNotNull { it.call.firstTokenMillis?.toDouble() }),
                gapMedian = MeasureMaths.median(gaps),
                gapMax = gaps.maxOrNull(),
                lagMedian = MeasureMaths.median(listening.map { it.lagMillis.toDouble() }),
                lagMax = listening.maxOfOrNull { it.lagMillis.toDouble() },
                cacheShare = if (warm.isEmpty()) null else warm.sumOf { it.first.toLong() }.toDouble() / warm.sumOf { it.second.toLong() }.coerceAtLeast(1),
                usd = prices?.let { price ->
                    all.mapNotNull { b ->
                        val p = b.call.promptTokens
                        val o = b.call.completionTokens
                        if (p != null && o != null) MeasureMaths.usd(p, b.call.cachedTokens ?: 0, o, price) else null
                    }.takeIf { it.isNotEmpty() }?.sum()
                },
                closingAct = outcome.beats.lastOrNull { it.closing }?.lines?.first,
                compactions = outcome.compactions,
                byTranscript = outcome.byTranscript
            )
        }
    }
}
