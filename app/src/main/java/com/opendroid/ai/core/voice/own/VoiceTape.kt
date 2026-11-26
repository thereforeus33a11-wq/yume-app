package com.opendroid.ai.core.voice.own

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/**
 * Her voice on its way to the speaker, in the frames of her one track (CONTINUOUS_PLAN
 * Phase 1, "her voice"): the pieces of her lines still to be played (clauses, breaths,
 * pauses), what has been handed to the track, and where each of her words ends in it.
 *
 * Three things are decided here, and only here:
 *  - what goes to the track next, in blocks ([next]);
 *  - where a line that trails off goes quiet ([trailOff]): at the end of a word, after a
 *    fade of [Fades.MIN_MILLIS]-[Fades.MAX_MILLIS] that starts and ends with no step, so
 *    there is no click;
 *  - which word of hers a frame he heard belongs to ([heardAt]).
 *
 * The frames already in the track's buffer are out of reach; a fade is laid over frames
 * not yet handed out. Pure: no clock and no device. Not thread-safe: its owner holds one
 * lock around every call.
 */
class VoiceTape(val rate: Int) {

    enum class Kind { VOICE, BREATH, SILENCE }

    /**
     * One piece of line [lineId]: [samples] at [rate], what it is, where its words end
     * ([marks], frames into the piece), and whether it is the line's last.
     */
    class Piece(val lineId: Long, val samples: FloatArray, val kind: Kind, val marks: List<Mark> = emptyList(), endsLine: Boolean = false) {
        internal var length = samples.size
        internal var endsLine = endsLine
    }

    /** A word of the line ends at [frame] of its piece, at [charEnd] in the line's text. */
    data class Mark(val frame: Int, val charEnd: Int)

    /** The word he heard last: of line [lineId], ending at [charEnd] (0 before the first word ends). */
    data class Heard(val lineId: Long, val charEnd: Int)

    /** A trail-off: line [lineId] fades from track frame [from] and is silent from [until], after the word ending at [charEnd]. */
    data class Fade(val lineId: Long, val from: Long, val until: Long, val charEnd: Int)

    /** A word of the line handed to the track: it ends at track frame [frame]. */
    data class Placed(val lineId: Long, val frame: Long, val charEnd: Int)

    private val queue = ArrayDeque<Piece>()
    private var current: Piece? = null
    private var currentStart = 0L
    private var pos = 0

    /** Frames handed to the track since it was last emptied: her pieces and the silence between them. */
    var written = 0L
        private set

    private val ledger = ArrayList<Placed>()
    private val lineStarts = LinkedHashMap<Long, Long>()
    private val ends = LinkedHashMap<Long, Long>()
    // The lines closed lately, oldest first: only the last [CLOSED_KEPT] are kept.
    private val closed = LinkedHashSet<Long>()
    private val startedNow = ArrayList<Long>()
    private val placedNow = ArrayList<Placed>()
    private var fade: Fade? = null

    /** Adds a piece behind the others. False, and nothing added, for a line that was closed (trailed off or stopped). */
    fun add(piece: Piece): Boolean {
        if (piece.lineId in closed) return false
        queue.addLast(piece)
        return true
    }

    /** Whether line [lineId] was closed: nothing more of it is taken. */
    fun isClosed(lineId: Long): Boolean = lineId in closed

    /**
     * Line [lineId] is closed: nothing more of it is taken ([add]), whether or not any of it
     * is here yet. What of it is waiting stays; [stop], [trailOff] and [endNow] say what goes.
     */
    fun close(lineId: Long) {
        closed.remove(lineId)
        closed += lineId
        if (closed.size > CLOSED_KEPT) closed.remove(closed.first())
    }

    /** Frames of her pieces not yet handed to the track. */
    fun pendingFrames(): Long {
        var n = current?.let { (it.length - pos).toLong() } ?: 0L
        for (p in queue) n += p.length
        return n
    }

    /** Whether any piece is still to be handed out. */
    fun hasPending(): Boolean = pendingFrames() > 0

    /** The line now going to the track, or the next one to: null when none. */
    fun lineNow(): Long? = current?.lineId ?: queue.firstOrNull()?.lineId

    /**
     * Fills [out] with up to [max] frames of what comes next, the fade laid over them.
     * Returns how many: 0 when nothing is waiting (the writer then gives silence of its own,
     * [filler]).
     */
    fun next(out: FloatArray, max: Int = out.size): Int {
        var n = 0
        while (n < max) {
            var p = current
            if (p == null || pos >= p.length) {
                p = queue.removeFirstOrNull() ?: break
                begin(p)
                if (p.length == 0) { finish(p); continue }
            }
            val take = min(max - n, p.length - pos)
            val f = fade
            if (f != null && f.lineId == p.lineId) {
                for (i in 0 until take) out[n + i] = p.samples[pos + i] * Fades.gain(written + i, f.from, f.until)
            } else {
                System.arraycopy(p.samples, pos, out, n, take)
            }
            pos += take
            n += take
            written += take
            if (pos >= p.length) finish(p)
        }
        return n
    }

    private fun begin(p: Piece) {
        current = p
        pos = 0
        currentStart = written
        if (p.lineId !in lineStarts) {
            lineStarts[p.lineId] = written
            startedNow += p.lineId
        }
        for (m in p.marks) {
            if (m.frame > p.length) continue
            val placed = Placed(p.lineId, currentStart + m.frame, m.charEnd)
            ledger += placed
            placedNow += placed
        }
    }

    private fun finish(p: Piece) {
        if (p.endsLine) ends[p.lineId] = written
        current = null
        pos = 0
    }

    /** Silence the writer gave the track itself, with nothing of hers waiting. */
    fun filler(frames: Int) {
        written += frames
    }

    /** The lines whose first frame went to the track since this was last asked. */
    fun takeStarted(): List<Long> = ArrayList(startedNow).also { startedNow.clear() }

    /** The words handed to the track since this was last asked, with the frame each ends at. */
    fun takePlaced(): List<Placed> = ArrayList(placedNow).also { placedNow.clear() }

    /** The track frame line [lineId] started at, or null before it has. */
    fun startOf(lineId: Long): Long? = lineStarts[lineId]

    /**
     * The word heard last when the track has played [frame] frames: the last word end at or
     * before it, of whichever line; a line that has begun but has no word ended yet is 0.
     * Null when no line of hers has begun.
     */
    fun heardAt(frame: Long): Heard? {
        for (i in ledger.indices.reversed()) {
            val m = ledger[i]
            if (m.frame <= frame) {
                // A later line already begun at this frame, with no word of it ended yet.
                val later = lineStarts.entries.lastOrNull { it.value <= frame }
                return if (later != null && later.key != m.lineId && later.value > m.frame) Heard(later.key, 0) else Heard(m.lineId, m.charEnd)
            }
        }
        val begun = lineStarts.entries.lastOrNull { it.value <= frame } ?: return null
        return Heard(begun.key, 0)
    }

    /** The lines played to their end (or to where they went quiet) by [frame]: each once. */
    fun endedBy(frame: Long): List<Long> {
        val done = ends.filterValues { it <= frame }.keys.toList()
        for (id in done) {
            ends.remove(id)
            lineStarts.remove(id)
            ledger.removeAll { it.lineId == id }
        }
        return done
    }

    /**
     * Her voice trails off: the line now playing fades out at the end of the next word that
     * comes at least [minFrames] after what is handed out now, and at most [reachFrames]
     * after it, over [minFrames]-[maxFrames]; with no word end within reach it fades from
     * here over [maxFrames]. In a pause or a breath it is quiet at once (a breath fading
     * over what is left of [minFrames]). Every later line still waiting is dropped and
     * closed. Null when nothing of hers is waiting to be handed out.
     */
    fun trailOff(minFrames: Int, maxFrames: Int, reachFrames: Int): Fade? {
        val line = lineNow() ?: return null
        fade?.let { if (it.lineId == line) return it }
        val w = written
        val first = current?.takeIf { pos < it.length } ?: queue.firstOrNull { it.length > 0 } ?: return null
        val until: Long
        val from: Long
        if (first.kind != Kind.VOICE) {
            // A pause or a breath: quiet at once, a breath fading over what is left of the shortest fade.
            val left = if (first === current) first.length - pos else first.length
            until = w + min(left, minFrames)
            from = w
        } else {
            // Word ends to come, in order: the marks of this line's voiced pieces, and each
            // voiced piece's own end, where her clause ends in its pause.
            var start = if (first === current) currentStart else w
            val pieces = buildList {
                if (first === current) add(first)
                for (p in queue) if (p.lineId == line) add(p) else break
            }
            var edge = -1L
            var natural = false
            loop@ for (p in pieces) {
                if (p.kind == Kind.VOICE) {
                    val end = start + p.length
                    val marks = p.marks.map { start + it.frame }.filter { it < end }
                    for (e in marks) {
                        val ahead = e - w
                        if (ahead >= minFrames) {
                            if (ahead <= reachFrames) edge = e
                            break@loop
                        }
                    }
                    val ahead = end - w
                    if (ahead >= 0 && ahead < minFrames) {
                        // Her clause ends by itself before a fade could: it ends there, in its own pause.
                        edge = end; natural = true
                        break@loop
                    }
                    if (ahead >= minFrames) {
                        if (ahead <= reachFrames) edge = end
                        break@loop
                    }
                }
                start += p.length
            }
            until = if (edge >= 0) edge else w + maxFrames
            from = if (natural) until else maxOf(w, until - maxFrames)
        }
        cut(line, until)
        // Words that end after the voice is quiet are never heard.
        ledger.removeAll { it.lineId == line && it.frame > until }
        // A word in a piece still to come ends later than any already handed out.
        val charEnd = pendingMarkBefore(line, until)
            ?: ledger.lastOrNull { it.lineId == line && it.frame <= until }?.charEnd ?: 0
        val f = Fade(line, from, until, charEnd)
        fade = f
        close(line)
        // Whatever she was to say after this line is not said now.
        val later = queue.filter { it.lineId != line }
        later.forEach { close(it.lineId) }
        queue.removeAll { it.lineId != line }
        return f
    }

    // The char of the last word of [line] ending by [until] among pieces not yet begun.
    private fun pendingMarkBefore(line: Long, until: Long): Int? {
        var start = if (current != null) currentStart + (current?.length ?: 0) else written
        var found: Int? = null
        for (p in queue) {
            if (p.lineId != line) break
            for (m in p.marks) if (start + m.frame <= until) found = m.charEnd
            start += p.length
        }
        return found
    }

    // Line [line] ends at track frame [until]: the piece holding it is cut there, and the rest of the line dropped.
    private fun cut(line: Long, until: Long) {
        var start: Long
        val c = current
        if (c != null && c.lineId == line && pos < c.length) {
            start = currentStart
            if (start + c.length >= until) {
                c.length = (until - start).toInt().coerceAtLeast(pos)
                c.endsLine = true
                queue.removeAll { it.lineId == line }
                if (pos >= c.length) finish(c)
                return
            }
            start += c.length
        } else {
            start = written
        }
        val kept = ArrayList<Piece>()
        var done = false
        for (p in queue) {
            if (p.lineId != line) { kept += p; continue }
            if (done) continue
            if (start + p.length >= until) {
                p.length = (until - start).toInt().coerceAtLeast(0)
                p.endsLine = true
                kept += p
                done = true
            } else {
                kept += p
            }
            start += p.length
        }
        queue.clear()
        queue.addAll(kept)
        if (!done) {
            // The line ended before the fade would have: it ends where it ends.
            val last = queue.lastOrNull { it.lineId == line } ?: c?.takeIf { it.lineId == line }
            if (last != null) last.endsLine = true else ends[line] = written
        }
    }

    /**
     * Her voice stops now (the track is flushed): everything waiting is dropped and every
     * line still open is closed. Returns, for each line that had begun or was waiting, the
     * word he heard last by [heardFrame]: in the order they came. The tape starts again
     * from frame 0.
     */
    fun stop(heardFrame: Long): List<Heard> {
        val open = LinkedHashSet<Long>()
        lineStarts.keys.forEach { open += it }
        current?.let { open += it.lineId }
        queue.forEach { open += it.lineId }
        val out = open.map { id ->
            val start = lineStarts[id]
            val heard = if (start == null || start > heardFrame) 0
            else ledger.lastOrNull { it.lineId == id && it.frame <= heardFrame }?.charEnd ?: 0
            Heard(id, heard)
        }
        open.forEach(::close)
        clear()
        return out
    }

    /** Back to frame 0, with nothing waiting or open: the track was emptied while idle. */
    fun reset() {
        clear()
    }

    private fun clear() {
        queue.clear()
        current = null
        pos = 0
        currentStart = 0
        written = 0
        ledger.clear()
        lineStarts.clear()
        ends.clear()
        startedNow.clear()
        placedNow.clear()
        fade = null
    }

    /**
     * Line [lineId] ends where it stands, for a line with nothing of it waiting (its next
     * clause not made yet, so her voice is in a pause): nothing more of it is taken. One
     * that has begun ends at what was handed out of it; true then. One that has not begun
     * never does.
     */
    fun endNow(lineId: Long): Boolean {
        close(lineId)
        queue.removeAll { it.lineId == lineId }
        val c = current
        if (c != null && c.lineId == lineId) {
            // Only reached with nothing of it waiting: the piece is at its end.
            c.length = pos
            c.endsLine = true
            finish(c)
            return true
        }
        val begun = lineId in lineStarts
        if (begun && lineId !in ends) ends[lineId] = written
        return begun
    }

    /**
     * Nothing more of line [lineId] is coming (it was made to its end, or making it failed
     * on the way): it ends with its last piece still waiting, or, with none waiting, at what
     * was handed out of it. False when nothing of it was ever added.
     */
    fun noMore(lineId: Long): Boolean {
        val last = queue.lastOrNull { it.lineId == lineId }
        if (last != null) {
            last.endsLine = true
            return true
        }
        val c = current
        if (c != null && c.lineId == lineId) {
            c.endsLine = true
            return true
        }
        if (lineId in lineStarts) {
            if (lineId !in ends) ends[lineId] = written
            return true
        }
        return lineId in ends
    }

    private companion object {
        /** Closed lines remembered. Being closed matters only while a line's last clauses may still come, a few lines at most. */
        const val CLOSED_KEPT = 256
    }
}

/** How her voice fades when it trails off. */
object Fades {
    /** The shortest fade. */
    const val MIN_MILLIS = 100

    /** The longest fade. */
    const val MAX_MILLIS = 150

    /** How far ahead a word's end may be for the fade to wait for it. */
    const val REACH_MILLIS = 300

    /**
     * The gain at track frame [frame] of a fade from [from] (full) to [until] (silent): a
     * raised cosine, whose slope is zero at both ends, so it neither starts nor ends with a
     * step.
     */
    fun gain(frame: Long, from: Long, until: Long): Float = when {
        frame < from -> 1f
        frame >= until -> 0f
        else -> {
            val c = cos(PI / 2 * (frame - from) / (until - from)).toFloat()
            c * c
        }
    }
}
