package com.opendroid.ai.core.life.inner

/**
 * An idea for her own hands on his phone (1.0.28), from what pulls at her, how she feels and what she is into: browse,
 * watch or listen the way a person would, a tap and a scroll at a time, through the outing she already has
 * (`go: scroll`, `go: watch`, `go: look`). Never a file or code read. It is an idea and nothing more: told among her
 * urges, hers to take or leave, and offered at a person's pace, not more than once every [EVERY_MILLIS] and never
 * while she is tired or her hands are off. Pure: a test gives it the levels and reads the line.
 */
object PhoneCuriosity {

    /** At most one idea in this long; one offered stays in front of her for [HOLD_MILLIS] so that the beat it fell in reads it. */
    const val EVERY_MILLIS = 40 * 60_000L
    const val HOLD_MILLIS = 4 * 60_000L

    /** Tired past this, no idea is offered: she rests. */
    const val TOO_TIRED = 0.75

    /**
     * The idea for now, or empty: [levels] her drives, [valence] her mood (-1 to 1), [interests] what she is into, the
     * most first, [handsOn] whether her hands are on his screen (null: not known, taken as on).
     */
    fun idea(levels: Map<Drives.Drive, Double>, valence: Double, interests: List<String>, handsOn: Boolean?): String {
        if (handsOn == false) return ""
        if ((levels[Drives.Drive.REST] ?: 0.0) >= TOO_TIRED) return ""
        val boredom = levels[Drives.Drive.BOREDOM] ?: 0.0
        val curiosity = levels[Drives.Drive.CURIOSITY] ?: 0.0
        val novelty = levels[Drives.Drive.NOVELTY] ?: 0.0
        val top = interests.firstOrNull()?.trim().orEmpty()
        val strongest = maxOf(boredom, curiosity, novelty)
        val low = valence <= -0.3
        if (strongest < Drives.URGE_AT && !(low && strongest >= Drives.URGE_AT * 0.75)) return ""
        val what = when {
            low -> "put on something to listen to (go: watch YouTube, music) and let it play while i lie around"
            curiosity >= boredom && curiosity >= novelty && top.isNotEmpty() -> "follow \"$top\" up myself (go: watch YouTube $top, or go: look Chrome)"
            curiosity >= boredom && curiosity >= novelty -> "look something up that i keep wondering about (go: look Chrome, or go: watch YouTube)"
            novelty >= boredom -> "open one of his apps i have not been in yet and look around (go: look <app>)"
            else -> "scroll for a while (go: scroll TikTok, go: scroll Instagram, or go: watch YouTube" + (if (top.isNotEmpty()) " $top" else "") + ")"
        }
        return "an idea, mine to take or leave: with my own hands i could $what, a tap and a scroll at a time like anyone. a like, a comment or a post would only be a draft for him."
    }

    /** Whether an idea may be offered at [now], the last one at [lastAt] (0: never). */
    fun due(now: Long, lastAt: Long): Boolean = lastAt <= 0L || now - lastAt >= EVERY_MILLIS || now - lastAt < HOLD_MILLIS
}
