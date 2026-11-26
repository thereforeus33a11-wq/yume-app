package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.life.ears.HeardClip
import com.opendroid.ai.core.llm.PromptBudget
import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras
import com.opendroid.ai.core.llm.toOpenAIMessages
import com.opendroid.ai.data.models.ChatMessage
import java.util.Locale

/**
 * The listening-beat round of the bake-off (ALIVE 1.8, D49), behind "Measure her brain": a
 * recording of his ([com.opendroid.ai.core.life.ears.TestTalk], his own, with his consent; never
 * her ears) is played to a brain, in real time, as it would reach her live. Every
 * [ListeningBeats.CHUNK_SECONDS] a stretch of it ends; a beat starts once the last one is done
 * (one in flight, I14) and carries all of the talk that ended since, with her real prompt in
 * front and the beat grammar of §2.5 after it: as sound to a brain that hears ([Ears.Sound]),
 * and as the phone's rolling transcript to one that cannot ([Ears.Transcript], [TalkWords]).
 * When the talk is over, one more beat comes after a short silence.
 *
 * Her beats are kept in the window, in memory, so that each beat carries on from her last
 * (append-only, §2.4), and audio older than the newest [ListeningBeats.KEEP_AUDIO_SECONDS] goes
 * from the window once [ListeningBeats.COMPACT_AFTER_SECONDS] of it is in there, her own `heard:`
 * lines standing for it. Out of each beat comes only its numbers and the kinds of its lines
 * ([BeatLines]); when the round ends the window is let go. Nothing she wrote is shown, logged
 * or kept (I8), and the sound is never written anywhere (I6).
 */
class ListeningRound(
    private val wire: MeasureWire,
    private val pause: suspend (Long) -> Unit
) {

    /** How the brain gets his talk. */
    sealed class Ears {
        /** As sound: each stretch a WAV clip. */
        object Sound : Ears()

        /** As the phone's rolling transcript of it, for a brain that cannot hear. */
        class Transcript(val words: TalkWords) : Ears()
    }

    /** Her side of every beat: her prompt as her reply to his talk is built, then her talk rows; her sampling and her options on this model. */
    class Her(
        val messages: List<Map<String, Any>>,
        val temperature: Float,
        val options: String?,
        val providerOptions: String?
    )

    /** One beat, by its numbers. Times of the talk in milliseconds from its start; [startedAtMillis] since the round began. */
    class Beat(
        val index: Int,
        val talkFromMillis: Long,
        val talkToMillis: Long,
        val startedAtMillis: Long,
        /** How long after the newest stretch it carried had ended the beat set off. */
        val lagMillis: Long,
        val call: MeasureMaths.Call,
        /** The kinds of its lines; null where no answer came. */
        val lines: BeatLines.Read?,
        /** The beat after the talk, on the open floor. */
        val closing: Boolean
    )

    class Outcome(val model: String, val beats: List<Beat>, val compactions: Int, val stoppedBecause: String?, val byTranscript: Boolean = false)

    /** Plays [talk] (16 kHz mono) to [model] as [her] would hear it, through [ears]; [onBeat] is told of each beat as it ends. */
    suspend fun run(model: String, runId: String, talk: FloatArray, her: Her, ears: Ears = Ears.Sound, onBeat: suspend (Beat) -> Unit): Outcome {
        val rate = HeardClip.SAMPLE_RATE
        val chunks = ListeningBeats.chunks(talk.size, rate)
        val ends = chunks.map { it.last + 1L }.map { it * 1000 / rate }
        val window = ArrayList<WindowBeat>()
        val beats = ArrayList<Beat>()
        var compactions = 0
        var previous: BeatLines.Read? = null
        var failuresInARow = 0
        var stopped: String? = null
        val start = wire.nanos()
        fun elapsed() = (wire.nanos() - start) / 1_000_000
        var taken = 0
        try {
            while (taken <= chunks.size && stopped == null) {
                val closing = taken == chunks.size
                val due: Int
                val text: String
                var audio: String? = null
                var seconds = 0.0
                val fromMillis: Long
                val toMillis: Long
                if (closing) {
                    val wait = (ends.lastOrNull() ?: 0L) + ListeningBeats.CLOSING_SILENCE_MILLIS - elapsed()
                    if (wait > 0) pause(wait)
                    due = taken
                    fromMillis = ends.lastOrNull() ?: 0L
                    toMillis = fromMillis + ListeningBeats.CLOSING_SILENCE_MILLIS
                    text = (ListeningBeats.toldLines(previous, talkGoesOn = false) + ListeningBeats.silenceLine(fromMillis)).joinToString("\n")
                } else {
                    val now = elapsed()
                    val ready = ListeningBeats.due(ends, now)
                    if (ready <= taken) {
                        pause((ends[taken] - now).coerceAtLeast(1))
                        continue
                    }
                    due = ready
                    val from = chunks[taken].first
                    val to = chunks[due - 1].last + 1
                    fromMillis = from * 1000L / rate
                    toMillis = to * 1000L / rate
                    val world = when (ears) {
                        is Ears.Sound -> {
                            seconds = (to - from) / rate.toDouble()
                            val stretch = talk.copyOfRange(from, to)
                            audio = try {
                                HeardClip.wav(stretch)
                            } finally {
                                stretch.fill(0f)
                            }
                            listOf(ListeningBeats.worldLine(fromMillis, seconds))
                        }
                        is Ears.Transcript -> ears.words.lines(from, to)
                    }
                    text = (ListeningBeats.toldLines(previous, talkGoesOn = true) + world).joinToString("\n")
                }
                val newest = if (audio != null) MeasureCalls.withAudio(text, audio, "wav") else MeasureCalls.message("user", text)
                val messages = her.messages + window.flatMap { it.messages() } + newest
                val startedAt = elapsed()
                val sent = MeasureCalls.send(
                    wire,
                    MeasureCalls.body(
                        model = model,
                        messages = messages,
                        maxTokens = ListeningBeats.MAX_TOKENS,
                        temperature = her.temperature,
                        options = her.options,
                        providerOptions = her.providerOptions,
                        cacheKey = "listen-$runId-$model"
                    )
                )
                // Thinking a model wrote inline comes off first, as it does from her replies.
                val hers = sent.record?.takeIf { sent.call.ok }?.content?.let(OpenAiCompatExtras::stripReasoning)
                val lines = hers?.let(BeatLines::read)
                val beat = Beat(
                    index = beats.size,
                    talkFromMillis = fromMillis,
                    talkToMillis = toMillis,
                    startedAtMillis = startedAt,
                    lagMillis = (startedAt - toMillis).coerceAtLeast(0),
                    call = sent.call,
                    lines = lines,
                    closing = closing
                )
                beats += beat
                onBeat(beat)
                // Her beat stays in the window, as hers; a beat with no answer leaves a mark that it was cut off.
                window += WindowBeat(text, audio, seconds, hers ?: ListeningBeats.NO_ANSWER)
                previous = lines
                if (sent.call.ok) {
                    failuresInARow = 0
                } else {
                    failuresInARow++
                    if (MeasureCalls.stopsTheRun(sent.streamed.code) || failuresInARow >= MAX_FAILURES_IN_A_ROW) {
                        stopped = "stopped at beat ${beats.size}: " + MeasureCalls.failureWords(sent)
                    }
                }
                val drop = ListeningBeats.compaction(window.map { if (it.audio != null) it.seconds else 0.0 })
                if (drop.isNotEmpty()) {
                    drop.forEach { window[it].audio = null }
                    compactions++
                }
                if (closing) break
                taken = due
            }
        } finally {
            window.clear()
        }
        return Outcome(model, beats, compactions, stopped, byTranscript = ears is Ears.Transcript)
    }

    /** One beat in her window: what she was told, its sound while it is still there (and how many seconds it was; 0 for none), and what she wrote. */
    private class WindowBeat(val text: String, var audio: String?, val seconds: Double, val hers: String) {
        fun messages(): List<Map<String, Any>> = listOf(
            audio?.let { MeasureCalls.withAudio(text, it, "wav") } ?: MeasureCalls.message("user", if (seconds > 0) text + "\n" + ListeningBeats.SOUND_GONE else text),
            MeasureCalls.message("assistant", hers)
        )
    }

    private companion object {
        const val MAX_FAILURES_IN_A_ROW = 3
    }
}

/** The pure rules of the listening round: chunks, timing, the lines she is told, compaction and the beat grammar. */
object ListeningBeats {

    /** A stretch of his talk ends about every 2 s (§2.4). */
    const val CHUNK_SECONDS = 2.0

    /** A last stretch shorter than this goes with the one before it. */
    const val MIN_TAIL_SECONDS = 0.5

    /** A listening beat's room (§2.4). */
    const val MAX_TOKENS = 60

    /** The silence after his talk before the beat on the open floor (§2.4's cue beat). */
    const val CLOSING_SILENCE_MILLIS = 1_200L

    /** Sound newer than this stays in the window at a compaction. */
    const val KEEP_AUDIO_SECONDS = 10.0

    /** A compaction comes once this much sound is in the window. */
    const val COMPACT_AFTER_SECONDS = 30.0

    /** What stands in her window for a beat that did not go through. */
    const val NO_ANSWER = "(this beat was cut off: no answer came)"

    /** What a stretch says once its sound has left the window. */
    const val SOUND_GONE = com.opendroid.ai.core.mind.BeatPrompt.SOUND_GONE

    /** The stretches of [samples] at [rate], as sample ranges: [CHUNK_SECONDS] each, a short last one joined to the one before. */
    fun chunks(samples: Int, rate: Int): List<IntRange> {
        val size = (CHUNK_SECONDS * rate).toInt()
        val tail = (MIN_TAIL_SECONDS * rate).toInt()
        val out = ArrayList<IntRange>()
        var at = 0
        while (at < samples) {
            var end = minOf(samples, at + size)
            if (samples - end in 1 until tail) end = samples
            out += at until end
            at = end
        }
        return out
    }

    /** How many stretches, ending at [endsMillis], have ended [elapsedMillis] into the talk. */
    fun due(endsMillis: List<Long>, elapsedMillis: Long): Int = endsMillis.count { it <= elapsedMillis }

    /** A time of the talk as her window stamps it: [mm:ss.s]. */
    fun stamp(millis: Long): String {
        val tenths = millis / 100
        return String.format(Locale.US, "[%02d:%02d.%d]", tenths / 600, (tenths / 10) % 60, tenths % 10)
    }

    /** The line for a stretch of his voice, as §2.4 writes the world. */
    fun worldLine(fromMillis: Long, seconds: Double): String =
        "${stamp(fromMillis)} he, aloud, ${String.format(Locale.US, "%.1f", seconds)} s ${com.opendroid.ai.core.mind.LiveTimeline.HIS_VOICE}"

    /** The line for the silence after his talk. */
    fun silenceLine(fromMillis: Long): String =
        "${stamp(fromMillis)} silence, ${String.format(Locale.US, "%.1f", CLOSING_SILENCE_MILLIS / 1000.0)} s: he has stopped talking. The floor is open."

    /**
     * What she is told of her last beat (I13): a ready line or a cut-in she wrote was not said.
     * Nothing is spoken in this test, and a recording cannot be talked over, so both are told.
     */
    fun toldLines(previous: BeatLines.Read?, talkGoesOn: Boolean): List<String> = buildList {
        if (previous == null) return@buildList
        if (previous.count(BeatLines.Act.READY) > 0) {
            add(if (talkGoesOn) "your ready line was not said: he kept talking" else "your ready line was not said: nothing is spoken in this test")
        }
        if (previous.count(BeatLines.Act.SAY) > 0) add("your line was not said: nothing is spoken in this test")
        if (previous.acts.any { it == BeatLines.Act.CUT_NOW || it == BeatLines.Act.CUT_AT_BREATH || it == BeatLines.Act.CUT_UNTIMED }) {
            add("your cut-in was not said: a recording plays on and cannot be talked over")
        }
    }

    /**
     * Which beats' sound goes at a compaction, given the seconds of sound each beat of the
     * window still holds (oldest first, 0 for none): none until more than [COMPACT_AFTER_SECONDS]
     * is there, then every one but the newest that together stay within [KEEP_AUDIO_SECONDS].
     */
    fun compaction(audioSeconds: List<Double>): Set<Int> {
        if (audioSeconds.sum() <= COMPACT_AFTER_SECONDS) return emptySet()
        var kept = 0.0
        val keep = HashSet<Int>()
        for (i in audioSeconds.indices.reversed()) {
            val s = audioSeconds[i]
            if (s <= 0.0) continue
            if (kept + s > KEEP_AUDIO_SECONDS) break
            kept += s
            keep += i
        }
        return audioSeconds.indices.filter { audioSeconds[it] > 0.0 && it !in keep }.toSet()
    }

    /** Where the stretches of a talk of [samples] at [rate] end, as samples. */
    fun ends(samples: Int, rate: Int): List<Int> = chunks(samples, rate).map { it.last + 1 }

    /** How many beats a talk of [samples] at [rate] makes at most: one per stretch, and the one on the open floor. */
    fun beatsAtMost(samples: Int, rate: Int): Int = chunks(samples, rate).size + 1

    /**
     * About what a round costs if nothing is read from the cache: [beats] beats, each of
     * [promptTokens] in (her prompt) plus a window that grows by one beat's tokens each time
     * ([TOKENS_PER_BEAT] for sound, [TRANSCRIPT_TOKENS_PER_BEAT] for a transcript), and a
     * full beat out. About, not at most: how Venice bills sound is not published (D39), and
     * her prompt is weighed by the phone's own estimate.
     */
    fun aboutUsd(beats: Int, promptTokens: Int, prices: MeasureMaths.Prices, byTranscript: Boolean = false): Double {
        val perBeat = if (byTranscript) TRANSCRIPT_TOKENS_PER_BEAT else TOKENS_PER_BEAT
        return (0 until beats).sumOf { MeasureMaths.usd(promptTokens + it * perBeat, 0, MAX_TOKENS, prices) }
    }

    /** What one beat adds to the window: about 2 s of sound at about 6.25 positions a second, her beat, and the lines around them. */
    const val TOKENS_PER_BEAT = 100

    /** What one beat adds as a transcript: the newest few seconds of his words read again, a stretch that ended, her beat, and the lines around them. */
    const val TRANSCRIPT_TOKENS_PER_BEAT = 120

    /**
     * About how many tokens her side of a beat is ([herMessages]): [systemPrompt] with the
     * rules after it, and her talk [rows], by the phone's estimate ([PromptBudget.estimateTokens],
     * which errs high), with a few tokens for each message's frame.
     */
    fun promptTokens(systemPrompt: String, rows: List<ChatMessage>): Int =
        PromptBudget.estimateTokens(systemPrompt.trimEnd() + "\n\n" + RULES) + MESSAGE_FRAME_TOKENS +
            rows.sumOf { PromptBudget.estimateTokens(it.text) + MESSAGE_FRAME_TOKENS }

    private const val MESSAGE_FRAME_TOKENS = 4

    /** The beat grammar of §2.5 for listening, told after her own prompt, with what this test is: for a brain that hears. */
    val RULES: String by lazy { rules(byTranscript = false) }

    /** The same for a brain that cannot hear, which gets his words as a transcript, and is told so. */
    val TRANSCRIPT_RULES: String by lazy { rules(byTranscript = true) }

    private fun rules(byTranscript: Boolean): String {
        val how = if (byTranscript) {
            "It plays to you now the way he would reach you live while your brain cannot hear sound: about every 2 seconds you get the newest of his words as the phone wrote them down, and your next beat goes as soon as your last has ended, while he goes on; a beat with nothing in it is hush too. It is a transcript, not his voice, and it can be wrong: while he is still talking you get his newest few seconds read again, and once he pauses the whole stretch written down."
        } else {
            "It plays to you now the way he would reach you live: about every 2 seconds you get the newest stretch of his voice as sound, and your next beat goes as soon as your last has ended, while he goes on; a beat with nothing in it is hush too."
        }
        val heard = if (byTranscript) "the newest of his words, as you took them" else "the newest stretch, as you heard it"
        return RULES_TEMPLATE.replace("{how}", how).replace("{heard}", heard)
            .replace("{sounds}", com.opendroid.ai.core.mind.BeatParse.Sound.OFFERED)
            .replace("{room}", com.opendroid.ai.core.mind.BeatPrompt.roomWords(MAX_TOKENS).toString())
    }

    private val RULES_TEMPLATE = """
        === LISTENING: A TEST HE SET UP ("Measure her brain") ===
        He recorded himself talking and chose the recording for this test, so that he can see how you listen while someone talks. {how} Nothing you write in this test is said aloud, and none of it is kept: the phone counts only which kinds of line you wrote.

        Each beat, write only these lines, each on its own line:
        1. One act line first:
           hush (you stay quiet and keep listening; writing nothing is the same)
           say: <words> (what you would say the moment you write it, over him if he is talking)
           stance: <how you listen> | mm: {sounds} (the one small noise you would make now, or none)
           ready: <words> (what you would say the moment he stops; ready: none if you would stay quiet)
           cut: now | <words>, or cut: at his breath | <words> (you would cut in)
        2. Then heard: <{heard}>. It is never said.
        3. Then, if you like, << a thought of your own.
        A beat has room for a line or two, about {room} words, so keep it short.
        When a line says he has stopped talking, the recording is over.
    """.trimIndent()

    /** Her side of a beat: [systemPrompt] (hers, as her reply to his talk is built) with [RULES] after it ([TRANSCRIPT_RULES] [byTranscript]), then her talk [rows]. */
    fun herMessages(systemPrompt: String, rows: List<ChatMessage>, byTranscript: Boolean = false): List<Map<String, Any>> =
        rows.toOpenAIMessages(systemPrompt.trimEnd() + "\n\n" + if (byTranscript) TRANSCRIPT_RULES else RULES)
}
