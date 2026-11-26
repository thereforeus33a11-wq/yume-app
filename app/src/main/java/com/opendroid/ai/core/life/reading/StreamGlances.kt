package com.opendroid.ai.core.life.reading

import android.util.Log
import kotlinx.coroutines.CancellationException

/**
 * The glances at her feeds that her stream is shown (CONTINUOUS_PLAN Phase 1: her blank page
 * became the beats of her own time, and the headlines on her feeds came with the page): one fetch
 * an hour at most ([everyMillis]), the same headlines in between, so that the tail of her own
 * time tells them to her once; and what she was shown, kept for [OUTSIDE_MILLIS] as other
 * people's words that a command of hers is held against (I3). Memory only, titles only, and
 * nothing of them is logged (I8).
 */
class StreamGlances(private val everyMillis: Long = EVERY_MILLIS) {

    private val lock = Any()
    private var fetchedAt: Long? = null
    private var last: List<Glance.Headline> = emptyList()
    private val shown = ArrayDeque<Pair<Long, List<Glance.Headline>>>()

    /** The glance for a beat at [nowMillis]: [fetch] once the last fetch is [everyMillis] old (or none was made), else the last one. */
    suspend fun glance(nowMillis: Long, fetch: suspend () -> List<Glance.Headline>): List<Glance.Headline> {
        synchronized(lock) {
            val at = fetchedAt
            if (at != null && nowMillis >= at && nowMillis - at < everyMillis) return last
            fetchedAt = nowMillis
        }
        val headlines = try {
            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The glance for her stream failed: ${e.javaClass.simpleName}")
            emptyList()
        }
        synchronized(lock) {
            last = headlines
            if (headlines.isNotEmpty()) {
                shown.addLast(nowMillis to headlines)
                while (shown.size > MAX_KEPT) shown.removeFirst()
            }
        }
        return headlines
    }

    /** The headlines her stream was shown in the [OUTSIDE_MILLIS] before [nowMillis], oldest first. */
    fun shown(nowMillis: Long): List<Glance.Headline> = synchronized(lock) {
        shown.filter { (at, _) -> nowMillis - at < OUTSIDE_MILLIS }.flatMap { it.second }
    }

    companion object {
        private const val TAG = "StreamGlances"

        /** At most one glance at her feeds an hour for her stream, as a moment of hers came about hourly. */
        const val EVERY_MILLIS = 60 * 60_000L

        /** As long as the titles of her outings count as outside text ([com.opendroid.ai.core.life.OwnLife.OUTSIDE_LOOKS_BACK_MILLIS]). */
        const val OUTSIDE_MILLIS = com.opendroid.ai.core.life.OwnLife.OUTSIDE_LOOKS_BACK_MILLIS

        /** The most glances kept for that: two days of hourly ones. */
        const val MAX_KEPT = 48
    }
}
