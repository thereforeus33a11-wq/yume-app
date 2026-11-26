package com.opendroid.ai.core.persona.measure

import java.util.Locale

/**
 * The rolling transcript of his recording, for a brain of the listening round that cannot
 * hear (CONTINUOUS_PLAN §1.1, §2.3): what she gets instead of his sound, told that it is a
 * transcript. The phone's own recogniser writes the recording down in memory before the round
 * plays it, the way her ears would while he talked: each stretch of speech whole once he
 * pauses, and, while he is still in one, its newest [RE_READ_SECONDS] read again up to each
 * beat, not in scraps.
 *
 * Places in the talk are samples at [rate] from its start, as the round cuts it. The words stay
 * in memory for the one round and are let go with it; nothing of them is shown, logged or
 * written anywhere (I6, I8). [toString] gives counts only.
 */
class TalkWords private constructor(
    private val rate: Int,
    private val stretches: List<Stretch>,
    /** By the end of a stretch of the round (a sample), the newest of the speech still going on then. */
    private val soFar: Map<Int, ReRead>
) {

    /** One stretch of his speech, as sample places, and the words the recogniser wrote of it. */
    private class Stretch(val from: Int, val to: Int, val words: String)

    /** The newest of a stretch still going on, from [from], read again. */
    private class ReRead(val from: Int, val words: String)

    /** How many stretches of speech were found. */
    val stretchCount: Int get() = stretches.size

    /**
     * The lines of the world for a beat that carries his talk from sample [from] to sample
     * [to]: every stretch of speech that ended in it, whole, then the newest of the one he is
     * still in; where he said nothing, that he was quiet.
     */
    fun lines(from: Int, to: Int): List<String> {
        val out = ArrayList<String>()
        for (s in stretches) {
            if (s.to in (from + 1)..to) {
                out += "${stamp(s.from)} he, aloud, ${seconds(s.to - s.from)} s, transcript: ${s.words.ifBlank { NO_WORDS }}"
            }
        }
        if (stretches.any { it.from < to && it.to > to }) {
            val newest = soFar[to]
            val start = newest?.from ?: to
            out += "${stamp(start)} he, aloud, still talking, transcript of the newest ${seconds(to - start)} s: " +
                newest?.words.orEmpty().ifBlank { NO_WORDS }
        }
        if (out.isEmpty()) out += "${stamp(from)} he is quiet, ${seconds(to - from)} s"
        return out
    }

    private fun stamp(sample: Int): String = ListeningBeats.stamp(sample * 1000L / rate)

    private fun seconds(samples: Int): String = String.format(Locale.US, "%.1f", samples / rate.toDouble())

    // His words must never end up in a log by way of toString.
    override fun toString(): String = "TalkWords(${stretches.size} stretches, ${soFar.size} re-reads)"

    companion object {
        /** While he is still talking, how much of the newest speech is read again each beat. */
        const val RE_READ_SECONDS = 6.0

        /** What stands for speech the recogniser made no words of. */
        const val NO_WORDS = "(no words made out)"

        /**
         * Writes [samples] (at [rate]) down: [find] gives the stretches of speech in them as
         * sample ranges, [write] the words of some samples; [ends] are the samples at which the
         * round's stretches end, at each of which the speech still going on is read again.
         * [progress] is told how many of the recogniser's reads are done, of how many. Every
         * copy of the samples made here is zeroed once written down.
         */
        suspend fun write(
            samples: FloatArray,
            rate: Int,
            ends: List<Int>,
            find: (FloatArray) -> List<IntRange>,
            write: (FloatArray) -> String,
            progress: suspend (Int, Int) -> Unit = { _, _ -> }
        ): TalkWords {
            val found = find(samples)
                .map { it.first.coerceIn(0, samples.size) until (it.last + 1).coerceIn(0, samples.size) }
                .filter { !it.isEmpty() }
                .sortedBy { it.first }
            val reReads = ends.mapNotNull { end ->
                found.firstOrNull { it.first < end && it.last + 1 > end }?.let { stretch ->
                    end to (maxOf(stretch.first, end - (RE_READ_SECONDS * rate).toInt()) until end)
                }
            }
            val total = found.size + reReads.size
            var done = 0
            fun read(range: IntRange): String {
                val part = samples.copyOfRange(range.first, range.last + 1)
                return try {
                    write(part).trim()
                } finally {
                    part.fill(0f)
                }
            }
            val stretches = ArrayList<Stretch>(found.size)
            for (range in found) {
                stretches += Stretch(range.first, range.last + 1, read(range))
                progress(++done, total)
            }
            val soFar = HashMap<Int, ReRead>()
            for ((end, range) in reReads) {
                soFar[end] = ReRead(range.first, read(range))
                progress(++done, total)
            }
            return TalkWords(rate, stretches, soFar)
        }
    }
}
