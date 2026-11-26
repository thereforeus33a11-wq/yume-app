package com.opendroid.ai.core.life.ears

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.opendroid.ai.core.voice.VoiceOut
import java.io.File

/**
 * Sound in, words out, through sherpa-onnx on the phone: Silero VAD on every frame, his
 * voiceprint, and the offline recogniser (SenseVoice-small or Moonshine), with how it sounded
 * ([HowItSounded]): the recogniser's tone and sound tags, and the phone's own measures against
 * his usual. Beside the VAD, a [SoundGate] cuts out sounds that are not speech (a laugh, a
 * cough), which the recogniser names ([hearSound]). No Android in here, so the very code the
 * phone runs was run on recorded speech with the real models before it shipped.
 *
 * The VAD says whether there is speech now ([speechNow]) and nothing more: it no longer cuts
 * his speech into messages (CONTINUOUS_PLAN Phase 1). His speech is one stretch ([HisStretch])
 * read in windows ([Redecode]): for her mind as it comes ([hearPiece]), and whole at his pause
 * ([hearStretch]). Its own segments are used only for a take of his enrolment.
 *
 * Three threads use it: [feed], [speechNow] and [overHerVoice] on the capture thread,
 * [judgeWindow] on the print thread, and [hearPiece], [hearStretch], [hearSound] and
 * [enrolTake] on the words thread. Samples are zeroed once they are done with; nothing is
 * written anywhere (I6).
 */
class SherpaPipeline private constructor(
    private val vad: Vad,
    private val recognizer: OfflineRecognizer,
    private val speaker: SpeakerEmbeddingExtractor,
    /** The speaker model's id, which a voiceprint must have been made with. */
    val speakerModelId: String,
) {

    /**
     * A stretch of speech the VAD found, on [HearingRules.now]'s clock. [millis] is how much of
     * it is speech: all of it, or less for pieces of a settled stretch joined into one.
     */
    class Segment(val startedAt: Long, val endedAt: Long, val samples: FloatArray, val millis: Long = endedAt - startedAt)

    /** What came of a segment. */
    sealed class Outcome {
        class Kept(val heard: Heard) : Outcome()

        class Let(val why: Dropped, val millis: Long) : Outcome()
    }

    /** What the recogniser made of some sound: its words, its language, and its tone and sound tags. */
    class Written(val text: String, val language: String?, val tone: Tone?, val sounds: List<SoundEvent>) {
        override fun toString(): String = "Written(${text.length} chars)"
    }

    /** One take of an enrolment: its embedding, what the recogniser wrote, how much speech, and its measures. */
    class EnrolSample(val embedding: FloatArray?, val transcript: String, val speechMillis: Long, val measure: Acoustics.Measure? = null)

    // Samples fed to the VAD since it was last reset, and the clock time of the first.
    private var fed = 0L
    private var anchor = 0L
    // The last of what was heard, for a look at whose voice is talking over her.
    private val recent = FloatArray(RECENT_SAMPLES)
    private var recentAt = 0
    private var recentFilled = 0
    private val speakerLock = Any()
    private val recognizerLock = Any()

    // When the last stretch of speech written down ended (his, or anyone's before his is
    // enrolled), for the pause before the next. The words thread's.
    @Volatile private var lastSpeechEnd: Long? = null

    /**
     * Feeds one frame of 16 kHz mono samples that ended at [endAt]; returns the stretches
     * of speech that ended in it. The frame is not kept beyond the VAD's own buffer and the
     * last [RECENT_SAMPLES].
     */
    fun feed(frame: FloatArray, endAt: Long): List<Segment> {
        vad.acceptWaveform(frame)
        fed += frame.size
        anchor = endAt - fed * 1000 / SAMPLE_RATE
        remember(frame)
        val out = ArrayList<Segment>(1)
        while (!vad.empty()) {
            val s = vad.front()
            vad.pop()
            val startAt = anchor + s.start * 1000 / SAMPLE_RATE
            val seg = Segment(startAt, startAt + s.samples.size * 1000L / SAMPLE_RATE, s.samples)
            out += seg
        }
        return out
    }

    /** Whether the VAD hears speech right now. */
    fun speechNow(): Boolean = vad.isSpeechDetected()

    /** A copy of the last [millis] fed (at most [RECENT_SAMPLES]), for his voiceprint; the caller zeroes it. Capture thread. */
    fun recent(millis: Long): FloatArray = lastHeard((millis * SAMPLE_RATE / 1000).toInt())

    /**
     * Whose voice the speech of the last [speechMillis] is (at most [RECENT_SAMPLES]), for
     * cutting her off: true only when it is his enrolled voice. Without [print] nobody's voice
     * is told apart, her own echo from the speaker included, so nothing cuts her off by
     * talking over her until his voice is enrolled.
     */
    fun overHerVoice(print: VoicePrint?, speechMillis: Long): Boolean {
        if (print == null) return false
        if (print.modelId != speakerModelId) return false
        val last = lastHeard((speechMillis * SAMPLE_RATE / 1000).toInt())
        return try {
            val e = embed(last) ?: return false
            print.judge(e).first == Voice.HIM
        } finally {
            last.fill(0f)
        }
    }

    /**
     * Whose voice [samples] are, for one window of his voiceprint ([PrintWindows]): [Voice.HIM]
     * or [Voice.OTHER] by [print], [Voice.UNSURE] when they are too short for the speaker model.
     * Null when no voiceprint of his can be used. [samples] are not changed.
     */
    fun judgeWindow(samples: FloatArray, print: VoicePrint?): Voice? {
        val usable = print?.takeIf { it.modelId == speakerModelId } ?: return null
        val e = embed(samples) ?: return Voice.UNSURE
        return usable.judge(e).first
    }

    /**
     * A stretch of his speech read whole at his pause, for whoever listens without her mind
     * ([job], settled). What of it was his ([PiecePlan], as [hearPiece] finds it): where her
     * voice was in the room is cut out ([PiecePlan.herVoice], by [mode]); and with his voice
     * enrolled, each second his voiceprint judged another's voice is cut out too and heard
     * apart as another's, never as his ([Voice.OTHER]: its words only when [transcribeOthers],
     * else only the sounds the recogniser names in it). All of his is one part, and each run of
     * another voice's seconds one part of its own ([PiecePlan.parts]). Each part is joined with a
     * little quiet between its pieces and goes on as any stretch of speech does ([heard]), as
     * long as its own spans and not the time between its first and last, in the order they
     * began. The job's samples are zeroed.
     */
    fun hearStretch(
        job: DecodeQueue.Job,
        print: VoicePrint?,
        transcribeOthers: Boolean,
        spells: List<VoiceOut.Spell>,
        mode: HearingMode,
        now: Long,
        overHer: Boolean = false,
        usual: SoundUsual? = null,
        keepClip: Boolean = false,
    ): List<Outcome> {
        val w = job.window
        try {
            val usable = print?.takeIf { it.modelId == speakerModelId }
            val plan = PiecePlan.judged(w.from, w.to, PiecePlan.herVoice(spells, mode, now), job.prints, usable != null) { span ->
                judgeSpan(job, span, usable)
            }
            val parts = PiecePlan.parts(plan)
            if (parts.isEmpty()) return listOf(Outcome.Let(Dropped.HER_VOICE, w.millis))
            val echo = if (mode.checksHerEcho) spells else emptyList()
            return parts.map { part ->
                val joined = join(part.spans.map { slice(job, it) })
                val segment = Segment(part.startedAt, part.endedAt, joined, millis = part.millis)
                try {
                    heard(
                        segment, print, transcribeOthers, echo, overHer = overHer && part.known == null, usual,
                        gate = false, keepClip = keepClip && part.known == null, clean = true, known = part.known,
                    )
                } finally {
                    joined.fill(0f)
                }
            }
        } finally {
            job.samples.fill(0f)
        }
    }

    /**
     * A reading of his speech as it comes, for her mind ([job]: a trailing window read again,
     * or a stretch settled at his pause). What of it was his ([PiecePlan]): her voice in the
     * room cut out by [mode], and with his voice enrolled each second another voice's cut out
     * and told as another voice, never written down. Seconds of it not judged yet are judged
     * here ([judgeWindow]). The spans that are his are joined and written down once. With her
     * voice in the room, where all of her lines are cut out (until each really ended), words
     * that read like a line of hers are her echo still. On earbuds his words may fall over her
     * voice ([HeardPiece.overHerVoice]), and none of them are her echo. With [transcribeOthers]
     * (he lets others talk to her), his voice enrolled and the stretch settled, the other voice's
     * spans are written down too, apart from his ([HeardPiece.othersText]), for her ears to route
     * as another voice's words.
     *
     * A settled stretch is also told how it sounded ([HeardPiece.sound], [settledSound]): the
     * recogniser's tone and sound tags and the phone's measures of what was his, against [usual]
     * with his voice enrolled, which it then teaches. And with [soundFrom] (her brain hears: the
     * engine keeps clips), the seconds of the reading from there on are kept as his voice itself
     * ([HeardPiece.clip]) where all of them were his ([PiecePlan.soundSpan]) and his voiceprint
     * takes the clip whole for his: a second voice under his, or her own echo, leaves the
     * reading as words only. The job's samples are zeroed.
     */
    fun hearPiece(
        job: DecodeQueue.Job,
        print: VoicePrint?,
        spells: List<VoiceOut.Spell>,
        mode: HearingMode,
        now: Long,
        transcribeOthers: Boolean = false,
        usual: SoundUsual? = null,
        soundFrom: Long? = null,
    ): HeardPiece {
        val w = job.window
        try {
            val usable = print?.takeIf { it.modelId == speakerModelId }
            val prints = job.prints
            val plan = PiecePlan.judged(w.from, w.to, PiecePlan.herVoice(spells, mode, now), prints, usable != null) { span ->
                judgeSpan(job, span, usable)
            }
            // Each second of another voice is told once, by whichever reading of it comes first.
            val others = plan.others.filter { (i, _) -> prints?.firstTold(i) != false }.map { it.second }
            val voice = if (usable != null) Voice.HIM else Voice.NOT_ENROLLED
            // Another voice is written down only where he lets others talk to her, only once the stretch has settled, and
            // only with his voice enrolled: before that nobody's voice can be told from his.
            val otherWords = if (transcribeOthers && w.settled && usable != null) writeOthers(job, plan.others.map { it.second }, mode, spells) else null
            if (plan.hisMillis < MIN_PIECE_MILLIS) {
                return HeardPiece(
                    job.stretch, w.from, w.to, w.newFrom, null, null, w.settled, false, voice, others, plan.hisMillis,
                    othersText = otherWords?.text, othersLanguage = otherWords?.language,
                )
            }
            val joined = join(plan.his.map { slice(job, it) })
            try {
                val written = transcribe(joined)
                val overHer = PiecePlan.overHer(plan.his, spells, now)
                val echo = mode.checksHerEcho && written.text.isNotEmpty() && HearingRules.soundsLikeThePhone(written.text, w.from, spells)
                val text = if (echo) null else written.text
                val sound = if (w.settled && text != null) {
                    settledSound(joined, written, usual?.takeIf { usable != null }, plan.his.first().first, plan.his.last().last + 1, spells, overHer)
                } else {
                    null
                }
                // His voice itself, for a brain of hers that hears: never her echo, never before his voice is enrolled.
                val clipSpan = if (text != null && soundFrom != null) PiecePlan.soundSpan(plan, w.from, w.to, soundFrom, usable != null) else null
                val clip = clipSpan?.let { hisClip(job, it, usable) }
                return HeardPiece(
                    job.stretch, w.from, w.to, w.newFrom, text, written.language.takeIf { text != null }, w.settled, overHer && text != null, voice, others, plan.hisMillis,
                    othersText = otherWords?.text, othersLanguage = otherWords?.language,
                    sound = sound, clip = clip, clipFrom = if (clip != null && clipSpan != null) clipSpan.first else w.to,
                )
            } finally {
                joined.fill(0f)
            }
        } finally {
            job.samples.fill(0f)
        }
    }

    /**
     * How a settled stretch of his sounded, as [heard] tells it of a stretch said to her: what
     * the recogniser named in [written] (its tone and sound tags; where it wrote few words and
     * named no sound, it listens once more with a little quiet around [joined]), and the phone's
     * measures of [joined], against [usual], his usual, where there is one. It is the pause
     * before the next stretch of his, and ordinary speech of his teaches [usual], as there.
     * [start] and [end] are where what was his began and ended.
     */
    private fun settledSound(
        joined: FloatArray,
        written: Written,
        usual: SoundUsual?,
        start: Long,
        end: Long,
        spells: List<VoiceOut.Spell>,
        overHer: Boolean,
    ): HowItSounded {
        val words = HearingRules.words(written.text)
        var tone = written.tone
        var sounds = written.sounds
        if (words < HearingRules.MIN_WORDS && sounds.isEmpty()) {
            // The recogniser names a sound more surely with a little quiet around it.
            val again = transcribeWithRoom(joined)
            sounds = again.sounds
            tone = tone ?: again.tone
        }
        // Speech is what has words in it; his voice with fewer is a sound he made, as there.
        val speech = words >= HearingRules.MIN_WORDS
        val measure = Acoustics.measure(joined)
        val how = HowItSounded.judge(
            measure = measure,
            tone = tone,
            sounds = sounds,
            words = if (speech) words else 0,
            language = written.language,
            usual = usual,
            pauseBeforeMillis = if (speech) pauseBefore(start) else null,
            afterHerMillis = if (overHer) null else afterHer(start, spells),
        )
        if (speech) lastSpeechEnd = end
        if (usual != null && measure != null && speech && !overHer) usual.learn(measure, words, written.language, how)
        return how
    }

    /**
     * His voice in [span] of [job]'s sound, for a brain of hers that hears: a copy, kept only
     * when his voiceprint takes it whole for his ([judgeWindow]); otherwise zeroed and null.
     * Whoever gets it zeroes it.
     */
    private fun hisClip(job: DecodeQueue.Job, span: LongRange, print: VoicePrint?): FloatArray? {
        val samples = slice(job, span)
        val his = try {
            judgeWindow(samples, print) == Voice.HIM
        } catch (t: Throwable) {
            samples.fill(0f)
            throw t
        }
        if (!his) {
            samples.fill(0f)
            return null
        }
        return samples
    }

    /**
     * What the recogniser wrote of [spans], another voice's part of a settled stretch ([job]):
     * null when it is too short for words, when no words were made out, and when the words read
     * like a line of hers where her voice is in the room (her echo). The joined copy is zeroed.
     */
    private fun writeOthers(job: DecodeQueue.Job, spans: List<LongRange>, mode: HearingMode, spells: List<VoiceOut.Spell>): Written? {
        if (spans.sumOf { it.last + 1 - it.first } < MIN_PIECE_MILLIS) return null
        val joined = join(spans.map { slice(job, it) })
        return try {
            val written = transcribe(joined)
            val echo = mode.checksHerEcho && HearingRules.soundsLikeThePhone(written.text, job.window.from, spells)
            written.takeIf { it.text.isNotBlank() && !echo }
        } finally {
            joined.fill(0f)
        }
    }

    // Whose voice [span] of [job]'s sound is, by [print] ([judgeWindow]); the copy is zeroed.
    private fun judgeSpan(job: DecodeQueue.Job, span: LongRange, print: VoicePrint?): Voice? {
        val samples = slice(job, span)
        return try {
            judgeWindow(samples, print)
        } finally {
            samples.fill(0f)
        }
    }

    /**
     * What comes of [clip], a sound the [SoundGate] cut out while the VAD heard no speech: let
     * go when it fell while the phone spoke; kept as a [Kind.SOUND] when the recogniser names
     * it (laughing, a cough, crying, applause, music); kept as speech only when it is a
     * whisper with words in it, which the VAD can miss; otherwise let go as [Dropped.NOISE].
     * The clip's samples are zeroed.
     */
    fun hearSound(
        clip: SoundGate.Clip,
        print: VoicePrint?,
        transcribeOthers: Boolean,
        spells: List<VoiceOut.Spell>,
        usual: SoundUsual? = null,
    ): Outcome = try {
        heard(Segment(clip.startedAt, clip.endedAt, clip.samples), print, transcribeOthers, spells, false, usual, gate = true)
    } finally {
        clip.samples.fill(0f)
    }

    /**
     * What comes of [segment]:
     *  1. under [HearingRules.MIN_SEGMENT_MILLIS] it is too short for words and is listened
     *     to only for a sound (a cough), and under [MIN_SOUND_MILLIS] it is let go;
     *  2. what fell while the phone spoke ([spells]) or just after is cut away, and if too
     *     little is left it is the phone's voice;
     *  3. with [print], whose voice it is;
     *  4. another voice than his is not written down unless [transcribeOthers]: the
     *     recogniser still hears it, but only the sounds it names are kept (music, laughing),
     *     never its words or its tone;
     *  5. the recogniser writes it down; under [HearingRules.MIN_WORDS] words it is let go,
     *     unless the recogniser named a sound in it (a laugh), which is kept as a [Kind.SOUND];
     *  6. words that read like a line the phone just said are the phone's;
     *  7. how it sounded, against [usual] for his voice, which it then teaches.
     * [overHer] marks the segment that cut her off. With [clean], her voice was already cut out
     * of [segment] (whose samples may then be shorter than its times, its pieces joined), and it
     * is taken whole, as long as its [Segment.millis] and not its times. With [known], whose
     * voice it is was already found, second by second, by his voiceprint ([PiecePlan]), and it
     * is not judged again whole.
     */
    private fun heard(
        segment: Segment,
        print: VoicePrint?,
        transcribeOthers: Boolean,
        spells: List<VoiceOut.Spell>,
        overHer: Boolean,
        usual: SoundUsual?,
        gate: Boolean,
        keepClip: Boolean = false,
        clean: Boolean = false,
        known: Voice? = null,
    ): Outcome {
        // Too short for words, a stretch may still be a cough or a short laugh: it is only listened to for a sound.
        val short = segment.millis < HearingRules.MIN_SEGMENT_MILLIS
        if (short && (gate || segment.millis < MIN_SOUND_MILLIS)) return Outcome.Let(Dropped.TOO_SHORT, segment.millis)
        val kept = if (clean) segment.startedAt until segment.endedAt else HearingRules.cleanPart(segment.startedAt, segment.endedAt, spells)
            ?: return Outcome.Let(Dropped.HER_VOICE, segment.millis)
        val start = kept.first
        val end = kept.last + 1
        // How much of it is speech: a clean segment's own, as its pieces may lie apart.
        val length = if (clean) segment.millis else end - start
        if (length < (if (short) MIN_SOUND_MILLIS else HearingRules.MIN_SEGMENT_MILLIS)) return Outcome.Let(Dropped.HER_VOICE, segment.millis)
        // A sound is the phone's if any of it fell while the phone spoke: her laughs are sounds too.
        if (gate && (start > segment.startedAt + EDGE_MILLIS || end < segment.endedAt - EDGE_MILLIS)) {
            return Outcome.Let(Dropped.HER_VOICE, segment.millis)
        }
        val samples = if (clean) segment.samples else slice(segment, start, end)
        try {
            val measure = Acoustics.measure(samples)
            val usable = print?.takeIf { it.modelId == speakerModelId }
            var voice = Voice.NOT_ENROLLED
            var similarity: Float? = null
            if (known != null) {
                voice = known
            } else if (usable != null) {
                val forSound = gate || short
                val e = if (forSound && length < MIN_SOUND_VOICE_MILLIS) null else embed(samples)
                if (e != null) {
                    val (v, s) = usable.judge(e)
                    voice = v
                    similarity = s
                } else {
                    voice = if (forSound) Voice.UNSURE else Voice.OTHER
                }
            }
            var written = if (short) transcribeWithRoom(samples) else transcribe(samples)
            val words = HearingRules.words(written.text)
            if (!short && words < HearingRules.MIN_WORDS && written.sounds.isEmpty()) {
                // The recogniser names a sound more surely with a little quiet around it.
                val again = transcribeWithRoom(samples)
                if (again.sounds.isNotEmpty()) written = Written(written.text, written.language ?: again.language, written.tone ?: again.tone, again.sounds)
            }
            val whisper = measure != null && Manner.of(measure, null, null, null).breathyWith(written.sounds) == Manner.WHISPER
            // A whisper the VAD missed is speech only with a few words in it: the gate also lets in noise the recogniser reads as words.
            val asSpeech = when {
                short -> false
                gate -> whisper && words >= HearingRules.MIN_WORDS + 1
                else -> words >= HearingRules.MIN_WORDS
            }
            if (!asSpeech && written.sounds.isEmpty()) {
                val why = when {
                    gate -> Dropped.NOISE
                    short -> Dropped.TOO_SHORT
                    else -> Dropped.FEW_WORDS
                }
                return Outcome.Let(why, length)
            }
            val kind = if (asSpeech) Kind.SPEECH else Kind.SOUND
            val his = voice == Voice.HIM || voice == Voice.NOT_ENROLLED
            if (!his && !transcribeOthers) {
                // Not his voice (or not surely): no words, no language, no tone; only the
                // sounds the recogniser named, and a whisper or a shout.
                return Outcome.Kept(Heard(start, end, voice, similarity, null, null, overHer, HowItSounded.ofAnother(written.sounds, measure), kind, millis = length))
            }
            // Over her, his voice has already been told from hers, by his voiceprint on this very
            // speech; any other voice, or any voice before his is enrolled, is always checked.
            if (kind == Kind.SPEECH && !(overHer && voice == Voice.HIM) && HearingRules.soundsLikeThePhone(written.text, start, spells)) {
                return Outcome.Let(Dropped.HER_VOICE, length)
            }
            val against = usual?.takeIf { voice == Voice.HIM }
            val how = HowItSounded.judge(
                measure = measure,
                tone = written.tone,
                sounds = written.sounds,
                words = if (kind == Kind.SPEECH) words else 0,
                language = written.language,
                usual = against,
                pauseBeforeMillis = if (kind == Kind.SPEECH && his) pauseBefore(start) else null,
                afterHerMillis = if (overHer) null else afterHer(start, spells),
            )
            if (kind == Kind.SPEECH && his) lastSpeechEnd = end
            if (against != null && measure != null && kind == Kind.SPEECH && !overHer) against.learn(measure, words, written.language, how)
            val text = if (kind == Kind.SPEECH) written.text else null
            // His speech itself, for a model of hers that hears: a copy, since these samples are zeroed below.
            // Only his enrolled voice: before enrolment it could be anyone's.
            val clip = if (keepClip && kind == Kind.SPEECH && voice == Voice.HIM && samples.size * 1000L / SAMPLE_RATE <= HeardClip.MAX_MILLIS) samples.copyOf() else null
            return Outcome.Kept(Heard(start, end, voice, similarity, text, written.language, overHer, how, kind, clip, length))
        } finally {
            if (samples !== segment.samples) samples.fill(0f)
        }
    }

    /** The silence since the last stretch of his speech, when it was a pause in his talk. */
    private fun pauseBefore(start: Long): Long? {
        val last = lastSpeechEnd ?: return null
        val gap = start - last
        return gap.takeIf { it in 0..PAUSE_WINDOW_MILLIS }
    }

    /**
     * How long after the phone's last line ended [start] is. Nothing when that line was cut off
     * by him or is still being said, since he was already talking over it.
     */
    private fun afterHer(start: Long, spells: List<VoiceOut.Spell>): Long? {
        val last = spells.filter { it.startedAt <= start }.maxByOrNull { it.startedAt } ?: return null
        if (last.cutByHimAt != null) return null
        val ended = last.endedAt ?: return null
        return (start - ended).takeIf { it in 0..HowItSounded.AFTER_HER_MILLIS }
    }

    /**
     * One take of his enrolment: [speech] (the speech segments of the take, joined) as an
     * embedding and as words. [speech] is zeroed.
     */
    fun enrolTake(speech: FloatArray): EnrolSample = try {
        val millis = speech.size * 1000L / SAMPLE_RATE
        EnrolSample(embed(speech), transcribe(speech).text, millis, Acoustics.measure(speech))
    } finally {
        speech.fill(0f)
    }

    /** The speaker model's embedding of [samples], or null when they are too short for one. */
    fun embed(samples: FloatArray): FloatArray? = synchronized(speakerLock) {
        val stream = speaker.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.inputFinished()
            if (!speaker.isReady(stream)) null else speaker.compute(stream)
        } finally {
            stream.release()
        }
    }

    /**
     * What the recogniser makes of [samples]: the words, and where it says them, the language,
     * the tone and the sound it heard (SenseVoice; Moonshine gives words only).
     */
    fun transcribe(samples: FloatArray): Written = synchronized(recognizerLock) {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            val r = recognizer.getResult(stream)
            val lang = bare(r.lang).ifEmpty { null }
            Written(r.text.trim(), lang, Tone.of(r.emotion), listOfNotNull(SoundEvent.of(r.event)))
        } finally {
            stream.release()
        }
    }

    /**
     * The stretches of speech the VAD finds in [samples] (16 kHz mono, a whole recording in
     * memory), as sample ranges: fed in the microphone's frames, and flushed at the end so
     * that the last stretch closes. For the phone's transcript of his recording in "Measure
     * her brain"; not for a pipeline whose ears are open, since the VAD is reset before and
     * after. [samples] are not changed, and every copy made here is zeroed.
     */
    fun speechIn(samples: FloatArray): List<IntRange> {
        reset()
        val out = ArrayList<IntRange>()
        val frame = FloatArray(WINDOW)
        fun drain() {
            while (!vad.empty()) {
                val s = vad.front()
                vad.pop()
                val from = s.start.coerceIn(0L, samples.size.toLong()).toInt()
                val to = (s.start + s.samples.size).coerceIn(from.toLong(), samples.size.toLong()).toInt()
                s.samples.fill(0f)
                if (to > from) out += from until to
            }
        }
        try {
            var at = 0
            while (at < samples.size) {
                frame.fill(0f)
                val n = minOf(WINDOW, samples.size - at)
                samples.copyInto(frame, 0, at, at + n)
                at += n
                vad.acceptWaveform(frame)
                drain()
            }
            vad.flush()
            drain()
        } finally {
            frame.fill(0f)
            reset()
        }
        return out
    }

    /** Forgets what the VAD holds and the last samples: the ears paused or closed. */
    fun reset() {
        vad.reset()
        fed = 0
        lastSpeechEnd = null
        recent.fill(0f)
        recentAt = 0
        recentFilled = 0
    }

    /** Lets go of the models. The pipeline cannot be used after. */
    fun release() {
        reset()
        vad.release()
        synchronized(recognizerLock) { recognizer.release() }
        synchronized(speakerLock) { speaker.release() }
    }

    private fun remember(frame: FloatArray) {
        for (x in frame) {
            recent[recentAt] = x
            recentAt = (recentAt + 1) % recent.size
        }
        recentFilled = minOf(recent.size, recentFilled + frame.size)
    }

    private fun lastHeard(samples: Int): FloatArray {
        val n = samples.coerceIn(0, recentFilled)
        val out = FloatArray(n)
        val from = (recentAt - n + recent.size) % recent.size
        for (i in 0 until n) out[i] = recent[(from + i) % recent.size]
        return out
    }

    /** What the recogniser makes of [samples] with a little quiet room around them ([padded]). */
    private fun transcribeWithRoom(samples: FloatArray): Written {
        val wider = padded(samples)
        return try {
            transcribe(wider)
        } finally {
            wider.fill(0f)
        }
    }

    /** [samples] with [PAD_MILLIS] of a quiet room on each side; the caller zeroes it. */
    private fun padded(samples: FloatArray): FloatArray {
        val pad = (PAD_MILLIS * SAMPLE_RATE / 1000).toInt()
        val out = FloatArray(samples.size + 2 * pad)
        quietRoom(out)
        samples.copyInto(out, pad)
        return out
    }

    // A fixed, faint hiss (about -66 dB), as a phone's microphone gives in a quiet room.
    private fun quietRoom(out: FloatArray) {
        var seed = 0x2545F491
        for (i in out.indices) {
            seed = seed xor (seed shl 13); seed = seed xor (seed ushr 17); seed = seed xor (seed shl 5)
            out[i] = (seed % 1000) / 1000f * 0.0009f
        }
    }

    /** A copy of [span] of [job]'s sound, which starts at its window's start; the caller zeroes it. */
    private fun slice(job: DecodeQueue.Job, span: LongRange): FloatArray {
        val from = ((span.first - job.window.from) * SAMPLE_RATE / 1000).toInt().coerceIn(0, job.samples.size)
        val to = ((span.last + 1 - job.window.from) * SAMPLE_RATE / 1000).toInt().coerceIn(from, job.samples.size)
        return job.samples.copyOfRange(from, to)
    }

    /**
     * [pieces] (copies handed over) as one, with [JOIN_MILLIS] of a quiet room between them, so
     * the recogniser does not run the last word of one into the first of the next. Each piece is
     * zeroed once joined; a single piece is itself what comes back. The caller zeroes what comes back.
     */
    private fun join(pieces: List<FloatArray>): FloatArray {
        if (pieces.size == 1) return pieces[0]
        val gap = (JOIN_MILLIS * SAMPLE_RATE / 1000).toInt()
        val out = FloatArray(pieces.sumOf { it.size } + gap * (pieces.size - 1))
        quietRoom(out)
        var at = 0
        for (p in pieces) {
            p.copyInto(out, at)
            at += p.size + gap
            p.fill(0f)
        }
        return out
    }

    private fun slice(segment: Segment, start: Long, end: Long): FloatArray {
        if (start <= segment.startedAt && end >= segment.endedAt) return segment.samples
        val from = ((start - segment.startedAt) * SAMPLE_RATE / 1000).toInt().coerceIn(0, segment.samples.size)
        val to = ((end - segment.startedAt) * SAMPLE_RATE / 1000).toInt().coerceIn(from, segment.samples.size)
        return segment.samples.copyOfRange(from, to)
    }

    companion object {
        const val SAMPLE_RATE = 16_000

        /** The VAD's window, and so the frame the microphone is read in. */
        const val WINDOW = 512

        /** How much of the last sound is looked at to tell who talks over her: 1.2 s. */
        const val RECENT_SAMPLES = SAMPLE_RATE * 6 / 5

        /**
         * The VAD says "speech" until this much silence has gone by ([Redecode.VAD_HANG_MILLIS]).
         * It ends the VAD's own segments, which are used only for his enrolment: it no longer
         * cuts his speech into messages ([HisStretch]).
         */
        const val MIN_SILENCE_SECONDS = 0.5f

        /** The VAD's own segments are cut here at the latest (only for his enrolment). */
        const val MAX_SPEECH_SECONDS = 15f

        /** A reading with less of his voice than this in it has no words to write down. */
        const val MIN_PIECE_MILLIS = 300L

        /** The quiet put between the pieces of a reading that were his, where her voice or another's was cut out. */
        const val JOIN_MILLIS = 120L

        /** A gap between two stretches of his speech up to this long is a pause in his talk. */
        const val PAUSE_WINDOW_MILLIS = 20_000L

        /** A stretch of the VAD's this short is listened to only for a sound (a cough), and shorter not at all. */
        const val MIN_SOUND_MILLIS = 250L

        /** A sound shorter than this is not looked at for whose voice it was. */
        const val MIN_SOUND_VOICE_MILLIS = 1_000L

        /** Rounding at a sound's edges that is not taken for the phone's voice. */
        private const val EDGE_MILLIS = 20L

        /** The quiet put around a sound for the recogniser's second look at it. */
        const val PAD_MILLIS = 500L

        /**
         * Loads the models for [recognizer] from [root] (see [EarsModelInstaller]). Throws
         * when one cannot be loaded; what was loaded is let go of first.
         */
        fun load(root: File, recognizer: EarsModels.Recognizer, threads: Int = 2): SherpaPipeline {
            fun path(model: EarsModels.Model, name: String) = EarsModelInstaller.file(root, model, name).path
            val vad = Vad(
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = path(EarsModels.SILERO_VAD, "silero_vad.onnx"),
                        threshold = 0.5f,
                        minSilenceDuration = MIN_SILENCE_SECONDS,
                        minSpeechDuration = 0.25f,
                        windowSize = WINDOW,
                        maxSpeechDuration = MAX_SPEECH_SECONDS,
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                ),
            )
            var asr: OfflineRecognizer? = null
            try {
                val model = recognizer.model
                val modelConfig = when (recognizer) {
                    EarsModels.Recognizer.SENSE_VOICE -> OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(
                            model = path(model, "model.int8.onnx"),
                            // Any of its languages, told apart per segment: he speaks English with Japanese words.
                            language = "",
                            useInverseTextNormalization = true,
                        ),
                        tokens = path(model, "tokens.txt"),
                        numThreads = threads,
                    )
                    EarsModels.Recognizer.MOONSHINE -> OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            encoder = path(model, "encoder_model.ort"),
                            mergedDecoder = path(model, "decoder_model_merged.ort"),
                        ),
                        tokens = path(model, "tokens.txt"),
                        numThreads = threads,
                    )
                }
                asr = OfflineRecognizer(
                    config = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                        modelConfig = modelConfig,
                    ),
                )
                val spk = SpeakerEmbeddingExtractor(
                    config = SpeakerEmbeddingExtractorConfig(
                        model = path(EarsModels.SPEAKER, EarsModels.SPEAKER.files.single().name),
                        numThreads = 1,
                    ),
                )
                return SherpaPipeline(vad, asr, spk, EarsModels.SPEAKER.id)
            } catch (t: Throwable) {
                runCatching { asr?.release() }
                runCatching { vad.release() }
                throw t
            }
        }
    }
}
