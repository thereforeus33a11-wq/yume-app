package com.opendroid.ai.core.life.ears

import java.util.concurrent.ConcurrentHashMap

/**
 * Whose voice each second of a stretch of speech was: his voiceprint judged on windows of
 * [windowMillis] (1 s), counted from the stretch's start (CONTINUOUS_PLAN §2.3: windows of
 * 0.5-1 s). Each window is judged once, by whichever thread gets to it first (the print
 * thread as the window ends, or the words thread when it reads the window), and kept with
 * the stretch in memory only. Thread-safe.
 */
class PrintWindows(val startedAt: Long, val windowMillis: Long = WINDOW_MILLIS) {
    private val verdicts = ConcurrentHashMap<Int, Voice>()
    private val told = ConcurrentHashMap.newKeySet<Int>()
    private val speech = ConcurrentHashMap<Int, Long>()

    /** The window [index]'s times. */
    fun span(index: Int): LongRange {
        val from = startedAt + index * windowMillis
        return from until from + windowMillis
    }

    /** The windows that overlap [from] until [to]. */
    fun indicesIn(from: Long, to: Long): IntRange {
        if (to <= from) return IntRange.EMPTY
        val first = ((maxOf(from, startedAt) - startedAt) / windowMillis).toInt()
        val last = ((to - 1 - startedAt) / windowMillis).toInt()
        return first..last
    }

    /** What window [index] was judged, null when not yet. */
    operator fun get(index: Int): Voice? = verdicts[index]

    /** Window [index] was judged [voice]; a window already judged keeps its first verdict. */
    fun judged(index: Int, voice: Voice): Voice = verdicts.putIfAbsent(index, voice) ?: voice

    /** True the first time it is asked for [index]: another voice in it is told once, not each time it is read. */
    fun firstTold(index: Int): Boolean = told.add(index)

    /** The VAD heard [millis] more of speech in window [index]. */
    fun addSpeech(index: Int, millis: Long) {
        speech.merge(index, millis, Long::plus)
    }

    /** How much of the VAD's speech window [index] holds so far. */
    fun speechMillis(index: Int): Long = speech[index] ?: 0L

    /** Whether window [index] holds enough speech to be judged ([MIN_SPEECH_MILLIS]): less is his pause, and stays his. */
    fun judgeable(index: Int): Boolean = speechMillis(index) >= MIN_SPEECH_MILLIS

    companion object {
        /** One window of his voiceprint. TitaNet told his voice from others in pieces of 0.8 s and up ([VoicePrint.DEFAULT_THRESHOLD]). */
        const val WINDOW_MILLIS = 1_000L

        /** A window with less of the VAD's speech than this in it is not judged: it is his pause. */
        const val MIN_SPEECH_MILLIS = 400L

        /** A window a reading cuts short is judged when it reads it only on this much of the sound or more. */
        const val MIN_JUDGE_MILLIS = 800L
    }
}

/**
 * What of a window of his speech goes to the recogniser as his (CONTINUOUS_PLAN §2.3, §2.11).
 * Pure: the window, where her voice was in the room, and whose voice each second was give
 * the spans that are his and the spans of another voice.
 *
 *  - Where her voice was in the room (the loudspeaker, with the old echo rules until Phase 2)
 *    is cut out: it is hers, not his ([herVoice]).
 *  - With his voice enrolled, a second judged another's voice is cut out and told as another
 *    voice: its words are never written down as his, and never kept (a guest, the TV, a child).
 *    A second not judged, or too quiet to judge, stays with his.
 *  - Before his voice is enrolled nobody's voice can be told apart: all of it is his, as the
 *    push-to-talk button takes it.
 */
object PiecePlan {

    /** A span shorter than this is left out: a sliver between two cuts. */
    const val MIN_SPAN_MILLIS = 60L

    /**
     * [his]: the spans read as his; [others]: window index and span of another voice in it;
     * [unsure]: the seconds among [his] that his voiceprint looked at and could not tell whose
     * they were. Those stay his for the words; they never go as sound ([soundSpan]).
     */
    data class Plan(val his: List<LongRange>, val others: List<Pair<Int, LongRange>>, val unsure: List<LongRange> = emptyList()) {
        val hisMillis: Long get() = his.sumOf { it.last + 1 - it.first }
    }

    /**
     * The plan for [from] until [to], with her voice in the room during [herVoice] and his
     * voiceprint's windows [prints] ([enrolled]: his voice can be told from another's), each
     * judged as [verdict] says (what [prints] holds, unless the reader judged more).
     */
    fun of(
        from: Long,
        to: Long,
        herVoice: List<LongRange>,
        prints: PrintWindows?,
        enrolled: Boolean,
        verdict: (Int) -> Voice? = { prints?.get(it) },
    ): Plan {
        var his = cut(listOf(from until to), herVoice)
        val others = ArrayList<Pair<Int, LongRange>>()
        val unsure = ArrayList<LongRange>()
        if (enrolled && prints != null) {
            val theirs = ArrayList<LongRange>()
            for (i in prints.indicesIn(from, to)) {
                val whose = verdict(i)
                if (whose != Voice.OTHER && whose != Voice.UNSURE) continue
                val span = prints.span(i)
                val inWindow = maxOf(span.first, from) until minOf(span.last + 1, to)
                if (whose == Voice.UNSURE) {
                    unsure += inWindow
                    continue
                }
                theirs += inWindow
                cut(listOf(inWindow), herVoice).forEach { others += i to it }
            }
            his = cut(his, theirs)
        }
        return Plan(his.filter { it.last + 1 - it.first >= MIN_SPAN_MILLIS }, others.filter { it.second.last + 1 - it.second.first >= MIN_SPAN_MILLIS }, unsure)
    }

    /**
     * Where her voice is in the room, by what the phone said ([spells]) as of [now]: each line
     * from its start until it ended (or [now], while it plays), plus the tail
     * ([HearingMode.tailMillis]). A line his voice came in over is hers until it really ended,
     * with no tail: her voice does not stop where he came in (it trails off at a word, or plays
     * on when she holds the floor), so what he says over it on the loudspeaker is lost to the
     * old echo rules until Phase 2, as she is told. Nothing on earbuds, where her voice is in
     * his ears and not in the room ([HearingMode.herVoiceInTheRoom]).
     */
    fun herVoice(spells: List<com.opendroid.ai.core.voice.VoiceOut.Spell>, mode: HearingMode, now: Long): List<LongRange> {
        if (!mode.herVoiceInTheRoom) return emptyList()
        return spells.map { s ->
            val tail = if (s.cutByHimAt != null) 0L else mode.tailMillis
            s.startedAt until (s.endedAt ?: now) + tail
        }.filter { !it.isEmpty() }
    }

    /** Whether any of [spans] fell while her voice was playing (from [spells], as of [now]): his words over hers. */
    fun overHer(spans: List<LongRange>, spells: List<com.opendroid.ai.core.voice.VoiceOut.Spell>, now: Long): Boolean =
        spans.any { span -> spells.any { s -> s.startedAt <= span.last && (s.endedAt ?: now) > span.first } }

    /**
     * The plan for a reading of [from] until [to], as [of], with each second of his voiceprint
     * that holds speech and is not judged yet judged now ([judgeNow], on the span of sound it is
     * given): the window itself, or for one the reading cuts short, the last
     * [PrintWindows.WINDOW_MILLIS] of the reading before its end, when that is at least
     * [PrintWindows.MIN_JUDGE_MILLIS]. A window heard whole keeps its verdict in [prints]; one cut
     * short may hold more of him later, so its verdict is for this reading only.
     */
    fun judged(
        from: Long,
        to: Long,
        herVoice: List<LongRange>,
        prints: PrintWindows?,
        enrolled: Boolean,
        judgeNow: (LongRange) -> Voice?,
    ): Plan {
        val fresh = HashMap<Int, Voice>()
        if (enrolled && prints != null) {
            for (i in prints.indicesIn(from, to)) {
                if (prints[i] != null || !prints.judgeable(i)) continue
                val span = prints.span(i)
                val end = minOf(span.last + 1, to)
                val start = maxOf(from, end - prints.windowMillis)
                if (end - start < PrintWindows.MIN_JUDGE_MILLIS) continue
                val v = judgeNow(start until end) ?: continue
                fresh[i] = if (end == span.last + 1) prints.judged(i, v) else v
            }
        }
        return of(from, to, herVoice, prints, enrolled) { i -> prints?.get(i) ?: fresh[i] }
    }

    /** A clip of his voice shorter than this is not sound for her brain: his voiceprint cannot take so little surely for his. */
    const val MIN_SOUND_MILLIS = PrintWindows.MIN_JUDGE_MILLIS

    /**
     * The seconds of a reading that may go to her brain as his voice itself (CONTINUOUS_PLAN
     * §2.3, §2.11): from [soundFrom] (where the clip before it in this stretch ended) or the
     * reading's start [from], whichever is later, until its end [to], and only when
     *  - his voice is enrolled ([enrolled]): before that the voice could be anyone's;
     *  - every second of it is his by [plan]: where her voice in the room or another voice (a
     *    guest, the TV, a child under his voice) was cut out of it, or his voiceprint could not
     *    tell whose a second of it was, all of it goes as the phone's transcript and none of it
     *    as sound;
     *  - it is [MIN_SOUND_MILLIS] to [HeardClip.MAX_MILLIS] long.
     * Null otherwise. His voiceprint must still take the clip whole for his
     * ([SherpaPipeline.hearPiece]). Pure.
     */
    fun soundSpan(plan: Plan, from: Long, to: Long, soundFrom: Long, enrolled: Boolean): LongRange? {
        if (!enrolled) return null
        val start = maxOf(from, soundFrom)
        if (to - start < MIN_SOUND_MILLIS || to - start > HeardClip.MAX_MILLIS) return null
        if (plan.his.none { it.first <= start && it.last + 1 >= to }) return null
        if (plan.unsure.any { it.first < to && it.last >= start }) return null
        return start until to
    }

    /** [spans] with every one of [away] taken out of them. */
    fun cut(spans: List<LongRange>, away: List<LongRange>): List<LongRange> {
        var pieces = spans.filter { !it.isEmpty() }
        for (w in away.filter { !it.isEmpty() }.sortedBy { it.first }) {
            pieces = pieces.flatMap { p ->
                if (w.last < p.first || w.first > p.last) listOf(p)
                else listOf(p.first until w.first, (w.last + 1) until (p.last + 1)).filter { !it.isEmpty() }
            }
        }
        return pieces
    }

    /**
     * A part of a settled stretch to write down on its own: its [spans] (joined, when more than
     * one), the voice it is already known to be ([known]; null: his, as his voiceprint finds it
     * on the part whole), and [millis], how much of the stretch was its, which is less than its
     * first start to its last end when other sound lay between its spans.
     */
    data class Part(val spans: List<LongRange>, val known: Voice?) {
        val millis: Long get() = spans.sumOf { it.last + 1 - it.first }
        val startedAt: Long get() = spans.first().first
        val endedAt: Long get() = spans.last().last + 1
    }

    /**
     * The parts of a settled stretch without her mind, in the order they began: all of his
     * spans as one part, so his words are one line; and each run of another voice's seconds
     * that touch as a part of its own, since his speech between two runs was not theirs (a
     * child's word, his answer, the child again: two parts of the child's, each as long as it
     * talked).
     */
    fun parts(plan: Plan): List<Part> {
        val out = ArrayList<Part>()
        if (plan.his.isNotEmpty()) out += Part(plan.his.sortedBy { it.first }, null)
        runs(plan.others.map { it.second }).forEach { out += Part(listOf(it), Voice.OTHER) }
        return out.sortedBy { it.startedAt }
    }

    /** [spans] with those that touch or overlap merged into one, in order. */
    fun runs(spans: List<LongRange>): List<LongRange> {
        val out = ArrayList<LongRange>()
        for (s in spans.filter { !it.isEmpty() }.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && s.first <= last.last + 1) out[out.size - 1] = last.first..maxOf(last.last, s.last)
            else out += s
        }
        return out
    }
}

/**
 * Up to where his voice has been read for sound in the stretch being read (CONTINUOUS_PLAN §2.3:
 * each chunk goes once, as its own clip, and is never made again). Each reading of a stretch
 * gives the seconds after the reading before it, whatever windows the readings were (a trailing
 * window reaches back over what was read; two that waited are joined; one a settled reading
 * covers is let go). Seconds that could not go as sound are not tried again: they went as the
 * phone's transcript. Single-threaded (the words thread). Pure.
 */
class SoundCursor {
    private var stretch = 0L
    private var until = Long.MIN_VALUE

    /** From where the reading [window] of stretch [stretchId] has not been read for sound yet. */
    fun from(stretchId: Long, window: Redecode.Window): Long {
        if (stretchId != stretch) {
            stretch = stretchId
            until = Long.MIN_VALUE
        }
        return maxOf(until, window.from)
    }

    /** The reading [window] of stretch [stretchId] was read. */
    fun read(stretchId: Long, window: Redecode.Window) {
        until = maxOf(from(stretchId, window), window.to)
    }
}

/**
 * Whether his voice is coming in now: "his speech now", for her mind's tempo and its one
 * reflex (CONTINUOUS_PLAN §2.4, §2.6). Pure, asked on every frame.
 *
 *  - No speech, no.
 *  - While her voice plays, only once his voice has been found over hers ([overHerFound]): on
 *    the loudspeaker by the old rule ([HearingRules.BargeIn]: the echo canceller on, 600 ms of
 *    speech, his voiceprint), on earbuds as soon as his voiceprint's first look accepts the
 *    speech ([earlyMillis]); and after that only while his voiceprint's newest verdict on it is
 *    his ([verdict]), so her own echo going on in the VAD's speech is not him. Without his
 *    voice enrolled nobody's voice is told apart, so nothing counts as his over hers.
 *  - Otherwise, with his voice enrolled, while his voiceprint accepted the newest of it
 *    ([verdict]); before enrolment, any speech, except her own voice's echo on the loudspeaker
 *    ([herVoiceInRoomNow]).
 */
object HisVoiceNow {
    fun of(
        speech: Boolean,
        herPlaying: Boolean,
        herVoiceInRoomNow: Boolean,
        enrolled: Boolean,
        verdict: Voice?,
        overHerFound: Boolean,
    ): Boolean = when {
        !speech -> false
        herPlaying -> overHerFound && verdict == Voice.HIM
        enrolled -> verdict == Voice.HIM
        else -> !herVoiceInRoomNow
    }

    /**
     * How much of a new run of speech his voiceprint first judges, for "his speech now", by
     * where her voice comes out ([mode]):
     *  - on earbuds [EARBUDS_EARLY_MILLIS], the short end of the plan's 0.5-1 s windows (§2.3),
     *    so that his voice over hers counts sooner than the loudspeaker's 600 ms rule; the
     *    first whole second of it then confirms or withdraws that look;
     *  - on the loudspeaker [EARLY_MILLIS], as TitaNet tells voices apart surely; over her voice
     *    there the old rule decides ([HearingRules.BargeIn]).
     */
    fun earlyMillis(mode: HearingMode): Long = if (mode.herVoiceInTheRoom) EARLY_MILLIS else EARBUDS_EARLY_MILLIS

    /** His voiceprint's first look at a run of speech on the loudspeaker: 0.8 s, as TitaNet tells voices apart surely. */
    const val EARLY_MILLIS = 800L

    /** His voiceprint's first look at a run of speech on earbuds: 0.5 s. */
    const val EARBUDS_EARLY_MILLIS = 500L
}

/**
 * A run of the VAD's speech, frame by frame, for his voiceprint's first look at it ([HisVoiceNow]).
 * Pure: fed each frame's time and whether the VAD hears speech; says when the look is due.
 * The run is taken to have begun [Redecode.ONSET_LAG_MILLIS] before the VAD heard it.
 */
class SpeechRun {
    /** Which run it is (numbered from 1); a verdict is of the run it was asked for. */
    var id = 0L
        private set

    /** When the run began; null while the VAD hears no speech. */
    var from: Long? = null
        private set

    private var asked = false

    /** Feeds one frame at [now]: true on the frame where the first look, at [earlyMillis] of the run, is due. */
    fun step(now: Long, speech: Boolean, earlyMillis: Long): Boolean {
        if (!speech) {
            from = null
            return false
        }
        val f = from ?: (now - Redecode.ONSET_LAG_MILLIS).also {
            id++
            from = it
            asked = false
        }
        if (asked || now - f < earlyMillis) return false
        asked = true
        return true
    }

    /** Forgets the run: the ears paused or the microphone changed. */
    fun reset() {
        from = null
        asked = false
    }
}
