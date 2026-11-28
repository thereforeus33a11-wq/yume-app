package com.opendroid.ai.core.voice.own

import android.content.Context
import android.os.Process
import android.util.Log
import com.opendroid.ai.core.mind.PerceptSink
import com.opendroid.ai.core.mind.SpokeAloud
import com.opendroid.ai.core.voice.SpeechTextNormalizer
import com.opendroid.ai.core.voice.VoiceOut
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.concurrent.thread

/**
 * Her voice, live: what her mind says goes out through this, a line at a time, and it can
 * trail off at a word and say where.
 *
 * [speak] says [text] in her own voice and returns once it has been heard to its end, has
 * trailed off ([trailOff]) or was stopped ([stopNow]), with how far he heard it
 * ([SpokenResult.heardUntilChar], a place in [text]). [style] is her voice's speaker: 0 is
 * her one voice today; a voice of hers with more styles carries them as further speakers.
 * [speaking] is whether her voice is sounding a line of hers now. [heardUntil] is the line
 * he heard last and how far: what his ears last heard of her.
 */
interface HerVoice {
    suspend fun speak(lineId: Long, text: String, style: Int = 0): SpokenResult
    fun trailOff()
    fun stopNow()
    val speaking: StateFlow<Boolean>
    fun heardUntil(): Pair<Long, Int>?
}

/** How a line of hers went: heard up to [heardUntilChar] of its text, to its end or not, and whether it trailed off. */
data class SpokenResult(val lineId: Long, val heardUntilChar: Int, val finished: Boolean, val trailedOff: Boolean)

/**
 * Her voice's parts as her live track uses them ([VoiceSource.withParts]): how it reads a line
 * into the phoneme codepoints of each sentence (null where it cannot say it), how it makes
 * one stretch of phonemes at a speed as one of its [speakers], and her breathing (null where
 * the build carries no breaths of hers).
 */
interface VoiceParts {
    /** The rate her voice is made at. */
    val sampleRate: Int

    /** How many speakers (styles) the voice holds: 1 for every voice of hers so far. */
    val speakers: Int

    val breathing: Breathing?

    /** Her laugh and sigh as sounds, at [sampleRate], when this voice has them to play itself (null: the typed ones are said). */
    val sounds: Nonverbal.Sounds? get() = null

    fun read(normalized: String): List<IntArray>?

    fun make(codepoints: IntArray, speed: Float, sid: Int): FloatArray

    /** [pieces] one after the other, each handed to [each] as soon as it is made; [each] returns false to make no more. */
    fun makeEach(pieces: List<IntArray>, speed: Float, sid: Int, each: (Int, FloatArray) -> Boolean)
}

/** Her voice as loaded ([OwnVoice]): [withParts] runs a block with its parts, or is null where her voice cannot be used. */
interface VoiceSource {
    fun <T> withParts(block: (VoiceParts) -> T): T?
}

/**
 * A voice that can make the first clause of a line before it is said: her `ready:` line, said the
 * moment he stops. A later [HerVoice.speak] with the same [lineId], [text] and [style], at the same
 * [speed], is said from the clause made ahead. [speed] null: the speed of her last line.
 */
interface HerVoiceAhead {
    fun prepare(lineId: Long, text: String, style: Int = 0, speed: Float? = null)
}

/** A line handed to her voice: [accepted] once her voice has read it (false: it cannot say it), [result] once it is over. */
class QueuedLine(val accepted: Deferred<Boolean>, val result: Deferred<SpokenResult?>)

/** Her live voice as the phone's speech uses it ([com.opendroid.ai.core.voice.TextToSpeechEngine]). */
interface HerVoiceLane : HerVoice {
    /** Where she is told how each line went ([SpokeAloud]): her mind. */
    var sink: PerceptSink

    /** [speak], or null where her own voice cannot say [text] (switched off, not in this build, another script). */
    suspend fun say(lineId: Long, text: String, style: Int = 0): SpokenResult?

    /** Hands a line to her voice at [speed] behind the ones before it, without waiting for it. */
    fun enqueue(lineId: Long, text: String, style: Int = 0, speed: Float = 1f): QueuedLine

    fun release()
}

/**
 * Her voice on one track for the whole of a live session (CONTINUOUS_PLAN Phase 1):
 *
 *  - **One track,** at the phone's own output rate (usually 48 kHz) with the platform's
 *    low-latency path asked for, a buffer of about 60 ms written in 10-20 ms blocks
 *    ([TrackSizing], [BlockWriter]). Her voice is made at its own rate and drawn to the
 *    track's on the phone ([Resampler]). Between lines that follow one another the track
 *    keeps running; after a while with nothing to say it pauses, and after a long while it
 *    is let go of. The app's fixed lines in her voice keep [OwnVoice.say] and their track
 *    of their own.
 *  - **Clause by clause:** each sentence is read whole, as before, and made a clause at a
 *    time ([PiperClauses]), no further ahead than [AHEAD_SECONDS] of what is heard; a line
 *    that trailed off makes nothing more. [prepare] makes the first clause of a line ahead.
 *  - **Her breathing as it is:** her breaths and pauses ([Breathing]) come where they
 *    always have, sentence by sentence; a line that follows her last at once gets the
 *    pause two sentences of one breath get.
 *  - **Trailing off** at a word's end with a fade of 100-150 ms and no click ([VoiceTape]).
 *  - **What he heard,** from the track's own timestamp ([PlaybackTruth]) against where each
 *    word ends ([WordMarks]): [heardUntil], [VoiceOut]'s word marks and heard-until (on its
 *    monotonic clock), and a [SpokeAloud] to [sink] when each line is over (on the wall
 *    clock her mind and her ears stamp percepts with).
 *
 * In memory only: nothing of her lines or of the sound is written anywhere (I6), and the
 * log holds numbers only (I8).
 */
class HerVoiceOut(
    /** The phone's output, where her one track is made ([AndroidLiveOutput]). */
    private val output: LiveOutput,
    private val voice: VoiceSource,
    /** Her voice's speed as he set it, or null while her own voice is switched off. */
    private val tuning: suspend () -> Float?,
    /** The monotonic clock in nanoseconds, the one the track's timestamps are on. */
    private val nanos: () -> Long = System::nanoTime,
    /**
     * The wall clock her mind keeps (milliseconds since 1970), as her ears' percepts are:
     * each [SpokeAloud] is stamped on it, so her lines and his words sort together.
     */
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** Which typed laughs and sighs are played as her own sound (some of the time, not on every line). */
    private val nonverbalGate: Nonverbal.Gate = Nonverbal.Gate(),
) : HerVoiceLane, HerVoiceAhead {

    constructor(context: Context, voice: VoiceSource, tuning: suspend () -> Float?) : this(AndroidLiveOutput(context), voice, tuning)

    /** Where she is told how each line of hers went: her mind. Each [SpokeAloud] is stamped on [wallClock] when the line is over. */
    @Volatile override var sink: PerceptSink = PerceptSink { }

    /**
     * A line on her voice. [key] is its own, never given to another line: the tape, the
     * open lines and [VoiceOut] know it by that. [lineId] is the caller's, given back in
     * its [SpokenResult] and its [SpokeAloud]; two callers may use the same one.
     */
    private class Line(val key: Long, val lineId: Long, val text: String, val style: Int, val speed: Float) {
        val accepted = CompletableDeferred<Boolean>()
        val done = CompletableDeferred<SpokenResult?>()
        val over = AtomicBoolean(false)
        @Volatile var closed = false
        @Volatile var trailed = false
        @Volatile var failed = false
        @Volatile var started = false
        @Volatile var heard = 0
        @Volatile var breath: Breathing.Line? = null
        val spell = "her:$key"
        val lastWordEnd: Int by lazy { WordMarks.words(text).lastOrNull()?.end ?: 0 }
    }

    private class Ready(
        val lineId: Long, val text: String, val style: Int, val speed: Float,
        val sentences: List<IntArray>, val clauses: List<PiperClause>, val first: FloatArray,
    )

    private class Ask(val lineId: Long, val text: String, val style: Int, val speed: Float?)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val jobs = ArrayDeque<Line>()
    // The lines being made or heard, by key.
    private val open = LinkedHashMap<Long, Line>()
    private var keys = 0L
    private var asked: Ask? = null
    private var ready: Ready? = null
    @Volatile private var lastSpeed = 1f

    private val sizes: TrackSizing.Sizes by lazy { output.sizes }
    // The tape knows each line by its key (Line.key), not the caller's id.
    private val tape: VoiceTape by lazy { VoiceTape(sizes.rate) }
    private val truth: PlaybackTruth by lazy { PlaybackTruth(sizes.rate) }

    private var track: LiveTrack? = null
    private var playing = false
    private var epoch = 0
    private var lastSoundNanos = 0L
    private var coldSinceNanos = 0L
    private var lastProgressNanos = 0L
    private var lastHeardFrame = -1L
    private var trailAskedNanos = 0L
    private var trailFade: VoiceTape.Fade? = null
    private var threads: Pair<Thread, Thread>? = null
    @Volatile private var released = false
    @Volatile private var lastHeard: Pair<Long, Int>? = null
    // When her last line was heard to its end (on [nanos]), for the pause before the next.
    @Volatile private var lastLineEndNanos = Long.MIN_VALUE / 2

    private val speakingNow = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = speakingNow.asStateFlow()

    override fun heardUntil(): Pair<Long, Int>? = lastHeard

    override suspend fun speak(lineId: Long, text: String, style: Int): SpokenResult =
        say(lineId, text, style) ?: SpokenResult(lineId, 0, finished = false, trailedOff = false)

    override suspend fun say(lineId: Long, text: String, style: Int): SpokenResult? {
        val speed = tuning() ?: return null
        val line = queue(lineId, text, style, speed)
        try {
            if (!line.accepted.await()) return null
            return line.done.await()
        } catch (e: CancellationException) {
            // Nobody waits for this line any more: it is not said on.
            stopLine(line)
            throw e
        }
    }

    override fun enqueue(lineId: Long, text: String, style: Int, speed: Float): QueuedLine =
        queue(lineId, text, style, speed).let { QueuedLine(it.accepted, it.done) }

    private fun queue(lineId: Long, text: String, style: Int, speed: Float): Line {
        lastSpeed = speed
        val line = lock.withLock {
            val l = Line(++keys, lineId, text, style, speed)
            if (released) {
                l.accepted.complete(false)
                l.done.complete(null)
            } else {
                jobs.addLast(l)
                changed.signalAll()
            }
            l
        }
        if (!released) ensureThreads()
        return line
    }

    override fun prepare(lineId: Long, text: String, style: Int, speed: Float?) {
        if (released) return
        lock.withLock {
            asked = Ask(lineId, text, style, speed)
            changed.signalAll()
        }
        ensureThreads()
    }

    /**
     * Her voice trails off: the line she is saying fades out at the end of its next word
     * ([VoiceTape.trailOff]); what she was to say after it is not said. She is told
     * ([SpokenResult.trailedOff], [SpokeAloud]).
     */
    override fun trailOff() {
        val unsaid = ArrayList<Line>()
        lock.withLock {
            val f = tape.trailOff(frames(Fades.MIN_MILLIS), frames(Fades.MAX_MILLIS), frames(Fades.REACH_MILLIS))
            val fading = f?.lineId?.let { open[it] }
            if (fading != null) {
                fading.closed = true
                fading.trailed = true
                trailAskedNanos = nanos()
                trailFade = f
            } else {
                // Nothing of hers waiting for the track: the line being said is between two
                // clauses, so it ends here, quiet already.
                open.values.firstOrNull { it.started && !it.closed }?.let { l ->
                    l.closed = true
                    l.trailed = true
                    tape.endNow(l.key)
                }
            }
            for (l in open.values) if (l !== fading && !l.started) { l.closed = true; unsaid += l }
            for (l in jobs) { l.closed = true; unsaid += l }
            jobs.clear()
            unsaid.forEach { open.remove(it.key); tape.close(it.key) }
            changed.signalAll()
        }
        unsaid.forEach { finish(it, heard = 0) }
    }

    /** Her voice stops now, mid-word if need be: Stop, a new message, the wake phrase. */
    override fun stopNow() {
        val stopped = ArrayList<Pair<Line, Int>>()
        lock.withLock {
            val heard = if (threads != null) heardNow(nanos()) else 0L
            val heardOf = tape.stop(heard).associate { it.lineId to it.charEnd }
            for (l in open.values) { l.closed = true; tape.close(l.key); stopped += l to (heardOf[l.key] ?: l.heard) }
            for (l in jobs) { l.closed = true; tape.close(l.key); stopped += l to 0 }
            open.clear()
            jobs.clear()
            epoch++
            track?.let { runCatching { it.pause(); it.flush() } }
            playing = false
            coldSinceNanos = nanos()
            truth.reset()
            trailFade = null
            changed.signalAll()
        }
        stopped.forEach { (l, heard) -> finish(l, heard) }
    }

    override fun release() {
        released = true
        stopNow()
        lock.withLock { changed.signalAll() }
    }

    // A line nobody waits for: stopped if it is being said, dropped if it is waiting.
    private fun stopLine(line: Line) {
        val saying = lock.withLock {
            if (jobs.remove(line)) {
                line.closed = true
                null to line
            } else {
                open[line.key]?.takeIf { it === line } to null
            }
        }
        saying.second?.let { finish(it, 0) }
        if (saying.first != null) stopNow()
    }

    private fun frames(millis: Int): Int = sizes.rate * millis / 1000

    /** Whether her voice's two threads (the maker and the track's writer) still run: until [release]. */
    internal fun threadsAlive(): Boolean = lock.withLock { threads }?.let { it.first.isAlive || it.second.isAlive } ?: false

    // -- the line, made ---------------------------------------------------------------------

    private fun ensureThreads() {
        lock.withLock {
            if (threads != null || released) return
            val maker = thread(name = "HerVoiceMaker", isDaemon = true) { makerLoop() }
            val writer = thread(name = "HerVoiceTrack", isDaemon = true) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                writerLoop()
            }
            threads = maker to writer
        }
    }

    private fun makerLoop() {
        while (true) {
            val (line, ask) = lock.withLock {
                while (!released && jobs.isEmpty() && asked == null) changed.await()
                if (released) return
                val next = jobs.removeFirstOrNull()
                if (next != null) open[next.key] = next
                val ahead = if (next == null) asked.also { asked = null } else null
                next to ahead
            }
            line?.let { make(it) }
            ask?.let { makeReady(it) }
        }
    }

    private fun make(line: Line) {
        if (line.closed) {
            line.accepted.complete(true)
            lock.withLock { open.remove(line.key) }
            finish(line, 0)
            return
        }
        val outcome = try {
            voice.withParts { parts -> makeWith(parts, line) }
        } catch (t: Throwable) {
            Log.e(TAG, "Her live voice failed on a line", t)
            line.failed = true
            true
        }
        if (outcome != true) {
            // Her voice cannot say it at all (not loaded, another script): another voice may.
            // A line of hers that ended while this one was being read left her voice marked as
            // speaking for this one: with nothing else of hers on the way, she is quiet.
            lock.withLock {
                open.remove(line.key)
                if (open.isEmpty() && jobs.isEmpty()) speakingNow.value = false
            }
            line.accepted.complete(false)
            if (line.over.compareAndSet(false, true)) line.done.complete(null)
            return
        }
        line.accepted.complete(true)
        // Made to its end, or stopped on the way: it ends with what of it is on the tape,
        // and is over once that is heard (the writer). A line with nothing on the tape is
        // over now.
        val onTape = lock.withLock { (line.key in open) && tape.noMore(line.key).also { changed.signalAll() } }
        if (!onTape) {
            lock.withLock { open.remove(line.key) }
            finish(line, 0, saidAll = !line.failed && !line.closed)
        }
        // The next line may go on the breath this one leaves.
        line.breath?.ended()
    }

    // True when the line was made (or had nothing to say), false when her voice cannot read it.
    private fun makeWith(parts: VoiceParts, line: Line): Boolean {
        val begun = nanos()
        val typed = SpeechTextNormalizer.normalize(line.text, personaVoice = true, lexicon = emptyMap())
        if (typed.isEmpty()) return true
        val held = takeReady(line)
        // A laugh typed at the end, or a sigh at the start, played as her own sound now and then (not on every line):
        // it is left out of what is read, and put on the tape beside the words, at the level of her words.
        val sounds = parts.sounds.takeIf { held == null }
        val sigh = sounds != null && Nonverbal.typedSigh(typed) && nonverbalGate.sigh()
        val laugh = sounds != null && Nonverbal.typedLaugh(typed) && nonverbalGate.laugh()
        val normalized = if (sigh || laugh) Nonverbal.without(typed, sigh, laugh) else typed
        val sentences = held?.sentences ?: (if (normalized.any(Char::isLetterOrDigit)) parts.read(normalized) ?: return false else emptyList())
        if (sentences.isEmpty()) {
            if (sounds == null || !(sigh || laugh)) return true
            // Nothing but the sound: a laugh or a sigh on its own.
            line.accepted.complete(true)
            val sound = Nonverbal.splice(FloatArray(0), sounds.sigh().takeIf { sigh }, sounds.laugh().takeIf { laugh }, parts.sampleRate, lastSpeechRms)
            lock.withLock {
                if (line.closed || released) return true
                if (tape.add(VoiceTape.Piece(line.key, drawFrom(parts.sampleRate).resample(sound), VoiceTape.Kind.BREATH, endsLine = true))) changed.signalAll()
            }
            return true
        }
        line.accepted.complete(true)
        val clauses = held?.clauses ?: PiperClauses.split(sentences)
        if (clauses.isEmpty()) return true
        val plan = WordMarks.plan(line.text, clauses, sentences)
        val voiceRate = parts.sampleRate
        val draw = drawFrom(voiceRate)
        val sid = if (line.style in 0 until parts.speakers.coerceAtLeast(1)) line.style else 0
        val pace = line.speed.coerceIn(0.5f, 2.0f)
        val breathing = parts.breathing
        val breath = breathing?.line(IntArray(sentences.size) { sentences[it].size })
        line.breath = breath
        // A line that follows her last at once, on the breath she still has, gets the pause two
        // sentences of one breath get; any of it the gap since her last line already gave is not given again.
        val gapSeconds = lock.withLock {
            // Another line of hers still being heard: no gap at all.
            if (open.size > 1) 0f else ((nanos() - lastLineEndNanos) / 1e9).toFloat()
        }
        val follows = if (breath != null) breath.continuing else gapSeconds * 1000 < Breathing.CARRY_MILLIS
        val leadPause = if (follows) {
            val pause = breathing?.sentencePause(pace) ?: (OwnVoice.SENTENCE_PAUSE_SECONDS / pace)
            (pause - gapSeconds).coerceAtLeast(0f)
        } else 0f

        fun take(i: Int, raw: FloatArray): Boolean {
            // Not worth making on: the look that counts is the one under the lock below.
            if (line.closed || released) return false
            if (i == 0) {
                // D52: how long her first clause took to be ready, numbers only (I8).
                val made = (nanos() - begun) / 1_000_000
                Log.i(TAG, "Her first clause ready in $made ms for ${raw.size * 1000L / voiceRate} ms of her voice${if (held != null) " (made ahead)" else ""}")
            }
            val pieces = ArrayList<VoiceTape.Piece>(4)
            fun silence(seconds: Float) {
                val n = (seconds * sizes.rate).toInt()
                if (n > 0) pieces += VoiceTape.Piece(line.key, FloatArray(n), VoiceTape.Kind.SILENCE)
            }
            val c = clauses[i]
            val (before, shaped) = breath?.clause(raw, c.codepoints.size, c.opensSentence, pace)
                ?: ((if (c.opensSentence && i > 0) Breathing.Before.Pause(OwnVoice.SENTENCE_PAUSE_SECONDS / pace) else Breathing.Before.Air) to raw)
            if (i == 0 && leadPause > 0f && before !is Breathing.Before.Breath) silence(leadPause)
            when (before) {
                Breathing.Before.Air -> Unit
                is Breathing.Before.Pause -> silence(before.seconds)
                is Breathing.Before.Breath -> {
                    pieces += VoiceTape.Piece(line.key, draw.resample(before.samples), VoiceTape.Kind.BREATH)
                    silence(before.holdSeconds)
                }
            }
            val placed = WordMarks.place(plan[i], shaped, voiceRate)
            val said = Nonverbal.rms(shaped).takeIf { it > 1e-4f }
            if (said != null) lastSpeechRms = said
            if (i == 0 && sigh && sounds != null) {
                val s = Nonverbal.level(sounds.sigh(), (said ?: lastSpeechRms) * Nonverbal.SIGH_LEVEL)
                pieces += VoiceTape.Piece(line.key, draw.resample(s), VoiceTape.Kind.BREATH)
                silence(0.08f)
            }
            val out = draw.resample(shaped)
            val marks = placed.map { VoiceTape.Mark(draw.frameOf(it.sample).coerceIn(0, out.size), it.charEnd) }
            val last = i == clauses.size - 1
            pieces += VoiceTape.Piece(line.key, out, VoiceTape.Kind.VOICE, marks, endsLine = last && !laugh)
            if (last && laugh && sounds != null) {
                silence(0.08f)
                val l = Nonverbal.level(sounds.laugh(), (said ?: lastSpeechRms) * Nonverbal.LAUGH_LEVEL)
                pieces += VoiceTape.Piece(line.key, draw.resample(l), VoiceTape.Kind.BREATH, endsLine = true)
            }
            lock.withLock {
                // On the tape as one, under the lock a stop and a trail-off close the line under:
                // a line closed while this clause was being made takes none of it.
                if (line.closed || released) return false
                var added = false
                for (p in pieces) if (tape.add(p)) added = true
                if (added) changed.signalAll()
                // Made no further ahead than this of what he hears.
                val ahead = (AHEAD_SECONDS * sizes.rate).toLong()
                while (!line.closed && !released && tape.pendingFrames() > ahead) changed.await(WAIT_MILLIS, TimeUnit.MILLISECONDS)
                return !line.closed && !released
            }
        }

        var from = 0
        if (held != null) {
            if (!take(0, held.first)) return true
            from = 1
        }
        if (from < clauses.size) {
            val rest = clauses.subList(from, clauses.size).map { it.codepoints }
            parts.makeEach(rest, pace, sid) { k, samples -> take(from + k, samples) }
        }
        return true
    }

    // The level of her last words (for a sound on its own).
    @Volatile private var lastSpeechRms = 0.08f

    // Her voice's rate to the track's: the kernel is tabled once.
    @Volatile private var draw: Resampler? = null

    private fun drawFrom(voiceRate: Int): Resampler =
        draw?.takeIf { it.fromRate == voiceRate } ?: Resampler(voiceRate, sizes.rate).also { draw = it }

    private fun takeReady(line: Line): Ready? = lock.withLock {
        val r = ready ?: return@withLock null
        if (r.lineId != line.lineId) return@withLock null
        ready = null
        r.takeIf { it.text == line.text && it.style == line.style && it.speed == line.speed }
    }

    private fun makeReady(ask: Ask) {
        val speed = ask.speed ?: lastSpeed
        try {
            voice.withParts { parts ->
                val normalized = SpeechTextNormalizer.normalize(ask.text, personaVoice = true, lexicon = emptyMap())
                if (normalized.isEmpty()) return@withParts
                val sentences = parts.read(normalized) ?: return@withParts
                val clauses = PiperClauses.split(sentences)
                val first = clauses.firstOrNull() ?: return@withParts
                val sid = if (ask.style in 0 until parts.speakers.coerceAtLeast(1)) ask.style else 0
                val samples = parts.make(first.codepoints, speed.coerceIn(0.5f, 2f), sid)
                lock.withLock {
                    // A newer ready line asked for meanwhile replaces this one.
                    if (asked == null) ready = Ready(ask.lineId, ask.text, ask.style, speed, sentences, clauses, samples)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Her ready line could not be made ahead: ${t.javaClass.simpleName}")
        }
    }

    // -- the track --------------------------------------------------------------------------

    // One turn of the writer: what to write, or nothing (it waited), and lines to tell of.
    private class Step(val track: LiveTrack?, val lead: Int, val block: FloatArray?, val count: Int, val tell: List<Pair<Line, Int>>)

    private fun writerLoop() {
        val block = FloatArray(sizes.blockFrames)
        val silence = FloatArray(sizes.blockFrames)
        var mine = lock.withLock { epoch }
        val writer = BlockWriter(sizes.blockFrames) { b, off, len ->
            val t = lock.withLock { track } ?: return@BlockWriter -1
            t.write(b, off, len)
        }
        try {
            while (!released) {
                val step = lock.withLock {
                    if (epoch != mine) {
                        // Stopped: what was written after the stop's own flush goes too.
                        track?.let { runCatching { it.pause(); it.flush() } }
                        mine = epoch
                    }
                    turn(block, silence)
                }
                step.tell.forEach { (l, h) -> finish(l, h) }
                if (step.track == null || step.block == null) continue
                val myEpoch = mine
                val stop = { released || lock.withLock { epoch != myEpoch } }
                var ok = true
                if (step.lead > 0) ok = writer.write(FloatArray(step.lead), 0, step.lead, stop) == step.lead || stop()
                if (ok) ok = writer.write(step.block, 0, step.count, stop) == step.count || stop()
                if (!ok) {
                    Log.w(TAG, "Her voice track would not take her voice; it is made again for her next line")
                    lock.withLock { failLines() }.forEach { (l, h) -> finish(l, h) }
                    continue
                }
                progress()
            }
        } finally {
            lock.withLock {
                track?.let { runCatching { it.pause(); it.flush() }; it.release() }
                track = null
                playing = false
            }
        }
    }

    // Under the lock: the writer's next step.
    private fun turn(block: FloatArray, silence: FloatArray): Step {
        var lead = 0
        if (!playing) {
            if (!tape.hasPending()) {
                idle()
                return Step(null, 0, null, 0, emptyList())
            }
            val t = track ?: runCatching { output.open() }.getOrElse { e ->
                Log.e(TAG, "Her voice track could not be made", e)
                null
            }
            if (t == null || runCatching { t.play() }.isFailure) {
                track = t
                return Step(null, 0, null, 0, failLines())
            }
            track = t
            playing = true
            lastProgressNanos = nanos()
            lastHeardFrame = -1
            // A moment of silence first, so a waking speaker does not swallow her first sound.
            lead = (OwnVoice.LEAD_IN_SECONDS * sizes.rate).toInt()
            tape.filler(lead)
        }
        val n = tape.next(block, block.size)
        if (n > 0) {
            lastSoundNanos = nanos()
            return Step(track, lead, block, n, emptyList())
        }
        if (open.isEmpty() && nanos() - lastSoundNanos > LINGER_NANOS) {
            // Nothing more to say for a while: the track pauses, emptied.
            track?.let { runCatching { it.pause(); it.flush() } }
            playing = false
            coldSinceNanos = nanos()
            tape.reset()
            truth.reset()
            trailFade = null
            return Step(null, 0, null, 0, emptyList())
        }
        // A line on its way, or one just ended: the track is kept fed with silence.
        tape.filler(silence.size)
        return Step(track, lead, silence, silence.size, emptyList())
    }

    // Under the lock, with nothing to play: waits for her next line; lets the track go after a long while.
    private fun idle() {
        val t = track
        if (t != null && nanos() - coldSinceNanos > RELEASE_AFTER_NANOS) {
            runCatching { t.release() }
            track = null
            Log.i(TAG, "Her voice track let go after a while with nothing to say")
        }
        if (track != null) changed.await(WAIT_COLD_MILLIS, TimeUnit.MILLISECONDS) else changed.await()
    }

    // What was heard, what began, which words went out, which lines are over: told on.
    // Told under the lock that [finish] tells a line's end under, so a line that a stop has
    // just ended is never started, marked or heard after it (VoiceOut, [speaking]).
    private fun progress() {
        val now = nanos()
        val over = ArrayList<Pair<Line, Int>>()
        var trailMillis = -1L
        lock.withLock {
            val heard = heardNow(now)
            for (id in tape.takeStarted()) {
                val l = open[id]?.takeIf { !it.over.get() } ?: continue
                l.started = true
                VoiceOut.started(l.spell, l.text, heardUntil = 0)
                speakingNow.value = true
            }
            val words = LinkedHashMap<Line, MutableList<VoiceOut.WordMark>>()
            for (p in tape.takePlaced()) {
                val l = open[p.lineId]?.takeIf { it.started && !it.over.get() } ?: continue
                words.getOrPut(l) { ArrayList() } += VoiceOut.WordMark(p.charEnd, truth.nanosOf(p.frame, heard, now) / 1_000_000)
            }
            words.forEach { (l, marks) -> VoiceOut.marked(l.spell, marks) }
            tape.heardAt(heard)?.let { h ->
                open[h.lineId]?.let { l ->
                    if (h.charEnd > l.heard) {
                        l.heard = h.charEnd
                        if (l.started && !l.over.get()) VoiceOut.heard(l.spell, h.charEnd)
                    }
                    lastHeard = l.lineId to l.heard
                }
            }
            trailFade?.let { f ->
                if (heard >= f.until) {
                    trailMillis = (now - trailAskedNanos) / 1_000_000
                    trailFade = null
                }
            }
            for (id in tape.endedBy(heard)) {
                val l = open.remove(id) ?: continue
                over += l to l.heard
                lastLineEndNanos = now
            }
            // A track that stops moving does not hold her lines for ever.
            if (heard != lastHeardFrame) {
                lastHeardFrame = heard
                lastProgressNanos = now
            } else if (open.values.any { it.started } && now - lastProgressNanos > STALL_NANOS) {
                Log.w(TAG, "Her voice track stopped moving; her line is let go")
                over += failLines()
            }
            changed.signalAll()
        }
        if (trailMillis >= 0) Log.i(TAG, "Her voice trailed off: quiet $trailMillis ms after it was asked")
        for ((l, c) in over) finish(l, c)
    }

    // Under the lock: how far the track has been heard now.
    private fun heardNow(now: Long): Long {
        val t = track ?: return truth.last()
        val stamp = runCatching { t.timestamp() }.getOrNull()
        val head = runCatching { t.head() }.getOrDefault(0L)
        return truth.heard(stamp, head, playing, tape.written, now)
    }

    // Under the lock: the track broke (the audio server restarted, the route changed under
    // it) or would not start. Her open lines are over where he heard them; the track is
    // made afresh for her next line.
    private fun failLines(): List<Pair<Line, Int>> {
        val heardOf = tape.stop(truth.last()).associate { it.lineId to it.charEnd }
        val out = open.values.map { l -> l.closed = true; l.failed = true; tape.close(l.key); l to (heardOf[l.key] ?: l.heard) }
        open.clear()
        epoch++
        track?.let { runCatching { it.pause(); it.flush() }; runCatching { it.release() } }
        track = null
        playing = false
        coldSinceNanos = nanos()
        truth.reset()
        trailFade = null
        changed.signalAll()
        return out
    }

    // -- telling ----------------------------------------------------------------------------

    // A line is over: told once, its end under the lock [progress] tells its start under.
    private fun finish(line: Line, heard: Int, saidAll: Boolean = false) {
        val result = lock.withLock {
            if (!line.over.compareAndSet(false, true)) return
            val all = saidAll || (line.started && !line.failed && (!line.closed || (line.lastWordEnd > 0 && heard >= line.lastWordEnd)))
            val until = if (all) line.text.length else heard.coerceIn(0, line.text.length)
            if (line.started) {
                VoiceOut.heard(line.spell, until)
                VoiceOut.ended(line.spell)
                lastHeard = line.lineId to until
            }
            if (open.isEmpty() && jobs.isEmpty()) speakingNow.value = false
            SpokenResult(line.lineId, until, finished = all, trailedOff = line.trailed && !all)
        }
        line.accepted.complete(true)
        line.done.complete(result)
        line.breath?.ended()
        runCatching { sink.offer(SpokeAloud(wallClock(), line.lineId, result.heardUntilChar, result.finished, result.trailedOff)) }
            .onFailure { Log.w(TAG, "Her mind was not told how her line went: ${it.javaClass.simpleName}") }
    }

    companion object {
        private const val TAG = "HerVoiceOut"

        /** How far ahead of what is heard her voice is made. */
        const val AHEAD_SECONDS = 1.2f

        /** How long the track keeps running on silence after her last line, for the next. */
        private const val LINGER_NANOS = 2_000_000_000L

        /** How long a paused track is kept with nothing to say, before it is let go. */
        private const val RELEASE_AFTER_NANOS = 180_000_000_000L

        /** A track that has heard nothing new for this long while a line plays is taken to have stopped. */
        private const val STALL_NANOS = 2_000_000_000L

        private const val WAIT_MILLIS = 20L
        private const val WAIT_COLD_MILLIS = 30_000L
    }
}
