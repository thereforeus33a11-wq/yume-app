package com.opendroid.ai.core.life.ears

/**
 * The readings of his speech waiting for the recogniser (CONTINUOUS_PLAN Phase 1: "MAX_PENDING
 * no longer drops his speech; chunks queue"). Nothing of his is ever let go of for coming
 * faster than the phone can write it down:
 *  - a settled reading ([Redecode.Window.settled]) always waits its turn;
 *  - a trailing reading that has not begun when a newer one of the same stretch comes is
 *    joined with it into one window that covers both, so no second of either is lost and the
 *    recogniser is not asked twice for the same seconds;
 *  - a trailing reading that a settled reading of its stretch covers is let go of, since the
 *    settled reading holds every word of it (and every second before a settled reading's
 *    start was settled by the one before it, which is never let go of).
 *
 * Each job holds its own copy of the sound ([Job.samples]), zeroed once it is read or joined
 * into another. Thread-safe: the capture thread offers, the words thread takes.
 */
class DecodeQueue(private val sampleRate: Int = SherpaPipeline.SAMPLE_RATE) {

    /** One reading: [window] of stretch [stretch], with its sound from [Redecode.Window.from]. */
    class Job(val stretch: Long, val window: Redecode.Window, samples: FloatArray, val prints: PrintWindows?) {
        var samples: FloatArray = samples
            internal set

        override fun toString(): String = "Job($stretch, ${window.from}..${window.to}, settled=${window.settled})"
    }

    private val lock = Any()
    private val waiting = ArrayDeque<Job>()

    /** Readings waiting, not yet begun. */
    val size: Int get() = synchronized(lock) { waiting.size }

    /** The seconds of his speech waiting to be read, counting each second once per job. */
    val waitingMillis: Long get() = synchronized(lock) { waiting.sumOf { it.window.millis } }

    /** Adds [job]; it is never refused. */
    fun offer(job: Job) = synchronized(lock) {
        if (job.window.settled) {
            // Trailing readings of the stretch that the settled one covers: its words hold theirs.
            val it = waiting.iterator()
            while (it.hasNext()) {
                val w = it.next()
                if (!w.window.settled && w.stretch == job.stretch && w.window.to <= job.window.to) {
                    w.samples.fill(0f)
                    it.remove()
                }
            }
            waiting.addLast(job)
            return@synchronized
        }
        val last = waiting.lastOrNull()
        if (last != null && !last.window.settled && last.stretch == job.stretch && job.window.from <= last.window.to) {
            waiting[waiting.size - 1] = joined(last, job)
        } else {
            waiting.addLast(job)
        }
    }

    /** The oldest reading waiting, now the caller's; null when none waits. */
    fun take(): Job? = synchronized(lock) { waiting.removeFirstOrNull() }

    /** Lets every waiting reading go, its sound zeroed: the ears closed. */
    fun clear() = synchronized(lock) {
        waiting.forEach { it.samples.fill(0f) }
        waiting.clear()
    }

    // [older] and [newer], two trailing readings of one stretch that overlap, as one.
    private fun joined(older: Job, newer: Job): Job {
        val a = older.window
        val b = newer.window
        val window = Redecode.Window(minOf(a.from, b.from), maxOf(a.to, b.to), minOf(a.newFrom, b.newFrom), settled = false)
        if (b.from <= a.from) {
            older.samples.fill(0f)
            return Job(newer.stretch, window, newer.samples, newer.prints ?: older.prints)
        }
        val keep = ((b.from - a.from) * sampleRate / 1000).toInt().coerceIn(0, older.samples.size)
        val out = FloatArray(keep + newer.samples.size)
        older.samples.copyInto(out, 0, 0, keep)
        newer.samples.copyInto(out, keep)
        older.samples.fill(0f)
        newer.samples.fill(0f)
        return Job(newer.stretch, window, out, newer.prints ?: older.prints)
    }
}
