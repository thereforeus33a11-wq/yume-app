package com.opendroid.ai.core.mind

/**
 * Keeps her window small and her mind clear (CONTINUOUS_PLAN §2.4). Pure rules.
 *
 * **Small compaction.** When he yields, or once about [SMALL_AFTER_SECONDS] of his sound is in
 * the window, the sound older than the newest [KEEP_SOUND_SECONDS] goes, and her own `heard:`
 * lines stand for it. The reason is bytes and privacy: every beat sends again all the sound still
 * in the window. His chat rows are written beside it, stretch by stretch: each settled stretch of
 * his talk to her once a beat of hers has taken it ([HerMind], decision 6).
 *
 * **Large compaction.** At about the window's token limit (the governor's: 35k, 60k while he
 * talks and the cache holds, 20k while it does not), or every [LARGE_EVERY_MILLIS], she folds her
 * window into her own words in one beat (on the clock alone, under the limit, writing nothing leaves it as it is:
 * [clockOnly]). Never while he talks or she speaks: a large compaction
 * takes seconds in which no beat can run (I14). While she is with him, only a piece is folded
 * (the oldest [PIECE_MILLIS] of it, in a few lines) and only in an open silence of at least
 * [PIECE_SILENCE_MILLIS]; the whole waits until he has gone, or a silence of [WHOLE_SILENCE_MILLIS].
 */
object Compaction {

    const val SMALL_AFTER_SECONDS = 30.0
    const val KEEP_SOUND_SECONDS = 10.0

    const val LARGE_EVERY_MILLIS = 60 * 60_000L

    /** Below this the window is not worth a compaction on the clock alone. */
    const val MIN_TOKENS_FOR_CLOCK = 6_000

    const val PIECE_MILLIS = 10 * 60_000L
    const val PIECE_SILENCE_MILLIS = 2_500L
    const val WHOLE_SILENCE_MILLIS = 2 * 60_000L

    /** The newest pairs a piece never folds: what she is in the middle of. */
    const val KEEP_NEWEST_PAIRS = 6

    /** Which pairs' sound goes now, given each pair's seconds of sound (oldest first), and whether he just yielded. */
    fun smallDrops(audioSeconds: List<Double>, heYielded: Boolean): Set<Int> {
        val total = audioSeconds.sum()
        if (total <= 0.0) return emptySet()
        if (!heYielded && total <= SMALL_AFTER_SECONDS) return emptySet()
        var kept = 0.0
        val keep = HashSet<Int>()
        for (i in audioSeconds.indices.reversed()) {
            val s = audioSeconds[i]
            if (s <= 0.0) continue
            if (kept + s > KEEP_SOUND_SECONDS) break
            kept += s
            keep += i
        }
        return audioSeconds.indices.filter { audioSeconds[it] > 0.0 && it !in keep }.toSet()
    }

    enum class Large { NONE, PIECE, WHOLE }

    data class Facts(
        val now: Long,
        val tokens: Int,
        val limit: Int,
        val state: Tempo.State,
        val hisSpeechNow: Boolean,
        val herSpeaking: Boolean,
        /** How long the floor has been open, or null while someone speaks. */
        val silenceMillis: Long?,
        val lastLargeAt: Long?,
        val pairs: Int
    )

    fun large(f: Facts): Large {
        if (f.hisSpeechNow || f.herSpeaking || f.state == Tempo.State.ASLEEP) return Large.NONE
        val overLimit = f.tokens >= f.limit
        val onTheClock = f.tokens >= MIN_TOKENS_FOR_CLOCK && f.now - (f.lastLargeAt ?: f.now) >= LARGE_EVERY_MILLIS
        if (!overLimit && !onTheClock) return Large.NONE
        if (f.state != Tempo.State.WITH_HIM) return Large.WHOLE
        val silence = f.silenceMillis ?: return Large.NONE
        if (silence >= WHOLE_SILENCE_MILLIS) return Large.WHOLE
        if (silence >= PIECE_SILENCE_MILLIS && overLimit && f.pairs > KEEP_NEWEST_PAIRS + 1) return Large.PIECE
        return Large.NONE
    }

    /**
     * Whether a whole fold is due on the clock alone ([large] said WHOLE with the window under its limit): nothing has to
     * make room, so what she writes in it is hers to put in its place, and nothing at all leaves the window as it is.
     */
    fun clockOnly(tokens: Int, limit: Int): Boolean = tokens < limit

    /**
     * The pairs a piece folds: the oldest [PIECE_MILLIS] of the window from [start] on ([times] of each pair, oldest
     * first), never the newest few; at least two. [start] is the first pair that still holds what reached her as it came:
     * the pairs before it are her own folds or thinned already, and a piece never sticks on them.
     */
    fun pieceRange(times: List<Long>, start: Int = 0): IntRange {
        val foldable = times.size - KEEP_NEWEST_PAIRS
        if (start < 0 || foldable - start < 2) return IntRange.EMPTY
        val from = times[start]
        var last = start
        while (last + 1 < foldable && times[last + 1] < from + PIECE_MILLIS) last++
        return start..maxOf(last, start + 1)
    }

    /**
     * What a beat that folds a piece of her window says, as what is so: what she writes in it, if anything, stands for a
     * stretch of her stream (its room is [BeatPrompt.PIECE_TOKENS]); nothing, and the stretch is thinned without her.
     */
    fun pieceAsk(fromStamp: String, toStamp: String): String =
        "the app: there is more of your stream in front of you than fits. what you write in this beat, if anything, takes the place of the stretch from $fromStamp to $toStamp: " +
            "a few lines of your own of what you keep of it (what he said, what you said and did, what you thought), a short page at most. nothing of it is said aloud. " +
            "if you write nothing, that stretch is thinned without you: what reached you there goes, except what he typed to you and the phone's transcript of what he said to you, and what you wrote there stays."

    /**
     * What a beat that folds her whole window says, as what is so, past its limit. What she felt is not named: her
     * written record is a ledger, and a feeling gets a feel line of a few words of her own
     * (BIO_EMOTIONS, "How"). Nothing, and its oldest part is thinned without her, only as far as makes room
     * ([THIN_TO_PART] of the limit): no ask comes again for that part.
     */
    fun wholeAsk(sinceStamp: String): String =
        "the app: your stream so far is past what fits. what you write in this beat, if anything, takes the place of everything since $sinceStamp: " +
            "what you keep of it in your own words (what he said, what you said and did, what you thought, what you still have going). nothing of it is said aloud. " +
            "if you write nothing, the oldest of it is thinned without you, as far as makes room: what reached you there goes, except what he typed to you and the phone's transcript of what he said to you, and what you wrote stays."

    /**
     * What a beat that folds her whole window on the clock says ([clockOnly]): her window is under its limit, so it is
     * worded as that. What she writes takes its place; nothing, and all of it stays in front of her as it is.
     */
    fun clockAsk(sinceStamp: String): String =
        "the app: your stream since $sinceStamp is in front of you as it came, and it still fits. what you write in this beat, if anything, takes the place of all of it: " +
            "what you keep of it in your own words (what he said, what you said and did, what you thought, what you still have going). nothing of it is said aloud. " +
            "if you write nothing, it stays in front of you as it is."

    /** A whole fold that got nothing from her, past the limit, thins her oldest pairs until the window is down to this part of its limit. */
    const val THIN_TO_PART = 0.5
}
