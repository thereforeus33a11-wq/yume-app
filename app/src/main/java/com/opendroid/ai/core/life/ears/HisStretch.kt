package com.opendroid.ai.core.life.ears

/**
 * His speech as it comes: one stretch, held in memory, from the moment the VAD hears him until
 * his next pause of [Redecode.SETTLE_PAUSE_MILLIS] or more (CONTINUOUS_PLAN Phase 1). Nothing
 * here cuts his speech into messages. The VAD only says whether there is speech in each frame;
 * the stretch takes every frame while it is open, his short pauses with it, and says when to
 * read what ([Event]):
 *  - every [Redecode.CHUNK_MILLIS] of the stretch in which the VAD heard speech, a [Event.Chunk]:
 *    its trailing window is read again ([Redecode.trailing]);
 *  - at his pause, a [Event.Settle] that closes the stretch: the stretch read whole, once;
 *  - past [Redecode.MAX_SETTLE_MILLIS] with no such pause, a [Event.Settle] of its first part,
 *    cut at a pause of his ([Redecode.cutAt]), and the stretch goes on.
 *
 * It also says which of his voiceprint's windows ([PrintWindows]) have just been heard whole,
 * for the phone to judge whose voice each was ([printsDue]).
 *
 * Times are on the clock the frames are fed on ([HearingRules.now]): a stretch's start is taken
 * from the frame that opened it, and the rest from the count of samples since, so a late read
 * of the microphone does not move his words. Pure and single-threaded (the capture thread).
 * The samples are copies, kept no longer than a window can need, and zeroed when let go (I6).
 */
class HisStretch(
    private val sampleRate: Int = SherpaPipeline.SAMPLE_RATE,
    private val printWindowMillis: Long = PrintWindows.WINDOW_MILLIS,
) {
    /** What to read of his speech now. */
    sealed class Event {
        /** Which stretch it is of (they are numbered from 1). */
        abstract val stretch: Long

        abstract val window: Redecode.Window

        /** Whose voice each second of the stretch was, as far as it has been judged. */
        abstract val prints: PrintWindows

        /** A chunk ended: the trailing window is read again. */
        class Chunk(override val stretch: Long, override val window: Redecode.Window, override val prints: PrintWindows) : Event() {
            override fun toString(): String = "Chunk($stretch, ${window.from}..${window.to})"
        }

        /** A part of the stretch is read whole, once, and settled; [closed] when his pause ended the stretch with it. */
        class Settle(override val stretch: Long, override val window: Redecode.Window, override val prints: PrintWindows, val closed: Boolean) : Event() {
            override fun toString(): String = "Settle($stretch, ${window.from}..${window.to}, closed=$closed)"
        }
    }

    /** A window of his voiceprint heard whole: [index] in [prints], [range] its times, with [speechMillis] of the VAD's speech in it. */
    class PrintDue(val prints: PrintWindows, val index: Int, val range: LongRange, val speechMillis: Long)

    // The frames of the open stretch, each a copy; [firstSample] is where the first one starts.
    private val frames = ArrayDeque<FloatArray>()
    private var firstSample = 0L
    // Before a stretch opens: the last [Redecode.PREROLL_MILLIS] of sound.
    private val preroll = ArrayDeque<FloatArray>()
    private var prerollSamples = 0

    private var count = 0L
    private var started: Long? = null
    // Samples fed since the stretch opened.
    private var samples = 0L
    private var settleFrom = 0L
    private var chunkFrom = 0L
    private var spokeInChunk = false
    private var speaking = false
    private var lastFlagAt = 0L
    private val gaps = ArrayList<LongRange>()
    private var windows: PrintWindows? = null
    private var nextPrint = 0

    /** Whether a stretch of his speech is open (not yet settled at his pause). */
    val isOpen: Boolean get() = started != null && !closeNext

    /** The open stretch's number, 0 when none is open. */
    val id: Long get() = if (started != null) count else 0L

    /** When the open stretch began, null when none is. */
    val startedAt: Long? get() = started

    /** Whose voice each second of the open stretch was, null when none is open. */
    val prints: PrintWindows? get() = windows

    /** His pauses in the open stretch so far that are kept (only those a window may still need). */
    val pauses: List<LongRange> get() = gaps.toList()

    /** The time the last frame fed ended, on the stretch's own count of samples. */
    fun now(): Long = (started ?: 0L) + samples * 1000L / sampleRate

    /**
     * Feeds one frame that ended at [endAt], and whether the VAD says there is speech now
     * ([speech]). The frame is copied; the caller keeps its own. The sound of every window
     * the events say to read is held until the next frame is fed, so the caller can [copy]
     * each one first.
     */
    fun feed(frame: FloatArray, endAt: Long, speech: Boolean): List<Event> {
        if (closeNext) close()
        if (started == null) {
            if (!speech) {
                keepPreroll(frame)
                return emptyList()
            }
            open(endAt - (prerollSamples + frame.size) * 1000L / sampleRate)
        }
        append(frame)
        val t = now()
        val frameMillis = frame.size * 1000L / sampleRate
        val events = ArrayList<Event>(1)
        if (speech) {
            if (!speaking && samples > frame.size + prerollAtOpen) {
                // He spoke again after a pause: the pause runs from his last word to a little
                // before the VAD heard him again.
                val from = lastWordEnd()
                val to = t - frameMillis - Redecode.ONSET_LAG_MILLIS
                if (to - from >= Redecode.GAP_MIN_MILLIS) gaps += from..to
            }
            speaking = true
            lastFlagAt = t
            spokeInChunk = true
            windows!!.addSpeech(((t - frameMillis / 2 - started!!) / printWindowMillis).toInt(), frameMillis)
        } else {
            speaking = false
        }

        if (!speaking && t - lastWordEnd() >= Redecode.SETTLE_PAUSE_MILLIS) {
            val end = lastWordEnd()
            if (end > settleFrom) events += Event.Settle(count, Redecode.settled(settleFrom, end, chunkFrom), windows!!, closed = true)
            // Closed on the next frame, so that the caller can still [copy] what it settles; the
            // last of the quiet after his words is kept as the next stretch's preroll, since he
            // may already be saying his next word.
            closeNext = true
            carryPreroll = true
            return events
        }
        if (t - chunkFrom >= Redecode.CHUNK_MILLIS) {
            if (spokeInChunk) events += Event.Chunk(count, Redecode.trailing(started!!, chunkFrom, t, gaps), windows!!)
            chunkFrom = t
            spokeInChunk = speaking
        }
        if (t - settleFrom >= Redecode.MAX_SETTLE_MILLIS) {
            val cut = Redecode.cutAt(settleFrom, t, gaps)
            events += Event.Settle(count, Redecode.Window(settleFrom, cut, chunkFrom.coerceIn(settleFrom, cut), settled = true), windows!!, closed = false)
            settleFrom = cut
        }
        // Not before the sound this call's events need: a settled part reaches back to where
        // the last one ended, further than the trailing window.
        trim(t, events.minOfOrNull { it.window.from })
        return events
    }

    /** The windows of his voiceprint heard whole since this was last asked, oldest first. */
    fun printsDue(): List<PrintDue> {
        val p = windows ?: return emptyList()
        val t = now()
        val out = ArrayList<PrintDue>(1)
        while (p.span(nextPrint).last + 1 <= t) {
            out += PrintDue(p, nextPrint, p.span(nextPrint), p.speechMillis(nextPrint))
            nextPrint++
        }
        return out
    }

    /**
     * A copy of the open stretch's sound from [from] until [to]: silence where nothing is held
     * (before the stretch, or let go of already). The caller zeroes it when done.
     */
    fun copy(from: Long, to: Long): FloatArray {
        val s = started ?: return FloatArray(0)
        val fromSample = (from - s) * sampleRate / 1000
        val toSample = (to - s) * sampleRate / 1000
        val out = FloatArray((toSample - fromSample).coerceAtLeast(0).toInt())
        var at = firstSample
        for (f in frames) {
            val start = maxOf(at, fromSample)
            val end = minOf(at + f.size, toSample)
            if (end > start) f.copyInto(out, (start - fromSample).toInt(), (start - at).toInt(), (end - at).toInt())
            at += f.size
            if (at >= toSample) break
        }
        return out
    }

    /** How much sound is held now, in samples: at most what a window can still need. */
    val heldSamples: Long get() = frames.sumOf { it.size.toLong() }

    /**
     * Ends the open stretch where it is (the microphone is opened anew for another output):
     * what of it is not settled yet is settled now, and the stretch closes on the next frame,
     * so the caller can still [copy] it. Nothing when no stretch is open.
     */
    fun end(): List<Event> {
        val s = started ?: return emptyList()
        if (closeNext) return emptyList()
        closeNext = true
        val last = if (speaking) now() else lastWordEnd()
        if (last <= settleFrom || last <= s) return emptyList()
        return listOf(Event.Settle(count, Redecode.settled(settleFrom, last, chunkFrom), windows!!, closed = true))
    }

    /** Lets go of the stretch and the sound before it, zeroed: the ears paused, closed or changed. */
    fun release() {
        close()
        preroll.forEach { it.fill(0f) }
        preroll.clear()
        prerollSamples = 0
    }

    // The samples the stretch opened with (the preroll and the first frame), so that the first
    // run of speech is not taken for a pause after one.
    private var prerollAtOpen = 0L

    // His pause settled the stretch: it closes on the next frame.
    private var closeNext = false

    // The stretch closes at his pause: its last [Redecode.PREROLL_MILLIS] become the preroll.
    private var carryPreroll = false

    private fun open(at: Long) {
        count++
        started = at
        samples = 0
        firstSample = 0
        settleFrom = at
        chunkFrom = at
        spokeInChunk = false
        speaking = false
        gaps.clear()
        windows = PrintWindows(at, printWindowMillis)
        nextPrint = 0
        prerollAtOpen = prerollSamples.toLong()
        for (f in preroll) {
            frames.addLast(f)
            samples += f.size
        }
        preroll.clear()
        prerollSamples = 0
    }

    private fun append(frame: FloatArray) {
        frames.addLast(frame.copyOf())
        samples += frame.size
    }

    // When his last word ended: now while the VAD hears speech; else as long before the VAD
    // let go of "speech" as it waits for silence.
    private fun lastWordEnd(): Long {
        val s = started ?: return 0L
        if (speaking) return now()
        return maxOf(s, lastFlagAt - Redecode.VAD_HANG_MILLIS)
    }

    // Lets go of sound no window can need any more: before the part still to be settled,
    // before the longest trailing window, and before [needFrom] (a window just asked for).
    private fun trim(t: Long, needFrom: Long?) {
        val s = started ?: return
        val keepFrom = maxOf(s, minOf(settleFrom, t - Redecode.TRAIL_MAX_MILLIS, needFrom ?: Long.MAX_VALUE))
        val keepSample = (keepFrom - s) * sampleRate / 1000
        while (frames.isNotEmpty() && firstSample + frames.first().size <= keepSample) {
            val f = frames.removeFirst()
            firstSample += f.size
            f.fill(0f)
        }
        gaps.removeAll { it.last < keepFrom }
    }

    private fun keepPreroll(frame: FloatArray) {
        preroll.addLast(frame.copyOf())
        prerollSamples += frame.size
        trimPreroll()
    }

    // The preroll keeps [Redecode.PREROLL_MILLIS] of sound and no more; what it lets go of is zeroed.
    private fun trimPreroll() {
        val keep = (Redecode.PREROLL_MILLIS * sampleRate / 1000).toInt()
        while (preroll.size > 1 && prerollSamples - preroll.first().size >= keep) {
            val f = preroll.removeFirst()
            prerollSamples -= f.size
            f.fill(0f)
        }
    }

    private fun close() {
        closeNext = false
        if (carryPreroll) {
            // Closed at his pause: the quiet after his last word is not in its settled reading,
            // and the start of his next word may be in it (the VAD hears speech only 250 ms in).
            carryPreroll = false
            preroll.forEach { it.fill(0f) }
            preroll.clear()
            prerollSamples = 0
            for (f in frames) {
                preroll.addLast(f)
                prerollSamples += f.size
            }
            frames.clear()
            trimPreroll()
        }
        frames.forEach { it.fill(0f) }
        frames.clear()
        firstSample = 0
        started = null
        samples = 0
        speaking = false
        spokeInChunk = false
        gaps.clear()
        windows = null
        nextPrint = 0
        prerollAtOpen = 0
    }
}
