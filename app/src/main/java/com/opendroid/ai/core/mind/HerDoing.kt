package com.opendroid.ai.core.mind

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest

/**
 * Her latest `doing:` line (OS2, ALIVE 4.2), in her own words and nothing else, for the line his
 * lock screen shows of her (a Live Update, where One UI shows one). Memory only: it goes with the
 * app, and it is shown only while it is fresh ([FRESH_MILLIS]), so a line she wrote hours ago is
 * not shown as what she is doing now. Nothing here writes for her.
 */
object HerDoing {

    /** One `doing:` line of hers, as she wrote it, and when. */
    data class Line(val text: String, val atMillis: Long)

    private val latest = MutableStateFlow<Line?>(null)
    val now: StateFlow<Line?> = latest.asStateFlow()

    /** How long a `doing:` line of hers stands as what she is doing. */
    const val FRESH_MILLIS = 2 * 3_600_000L

    /** She wrote `doing:` lines in a beat at [atMillis]: the last of them stands ([drives] her drives of that beat). */
    fun wrote(drives: List<BeatParse.Act.Drive>, atMillis: Long) {
        val doing = drives.lastOrNull { it.mark == "doing" }?.text?.trim()?.takeIf { it.isNotEmpty() } ?: return
        latest.value = Line(doing, atMillis)
    }

    /** Her line to show at [nowMillis]: the latest, while fresh; null when none is. */
    fun shown(line: Line?, nowMillis: Long): String? = line?.takeIf { nowMillis - it.atMillis in 0..FRESH_MILLIS }?.text

    /**
     * Her line for the app's notification at [nowMillis]: only where his settings show her words in
     * notifications ([wordsShown], the same switch as her lines from her own time). Off, her words
     * are kept out of it altogether: a notification can be read on his lock screen whatever its
     * marking, and is handed to every app that reads notifications.
     */
    fun inNotification(line: Line?, nowMillis: Long, wordsShown: Boolean): String? = if (wordsShown) shown(line, nowMillis) else null

    /**
     * Keeps what shows of her in step with [lines] (her latest line, [now] in the service): [refresh] at once for each new
     * line, and again the moment it stops being fresh, so that a line and anything shown with it (the notification's line
     * of her, its Live Update) go when the line is [FRESH_MILLIS] old, whether or not anything else changes. A newer line
     * starts the count again. [clock] is the wall clock. Runs until it is cancelled.
     */
    suspend fun keepFresh(lines: Flow<Line?> = now, clock: () -> Long = System::currentTimeMillis, refresh: () -> Unit) {
        lines.collectLatest { line ->
            refresh()
            if (line == null) return@collectLatest
            val left = line.atMillis + FRESH_MILLIS - clock()
            if (left < 0) return@collectLatest
            delay(left + 1)
            refresh()
        }
    }

    /** Let go when her mind stops. */
    fun forget() {
        latest.value = null
    }
}
