package com.opendroid.ai.core.mind

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * What moves in the start of her stream between the times it is built, told to her as change
 * lines in the world of her next beat, the way "you, now" is (CONTINUOUS_PLAN §2.4, part 3). The
 * start stays the same text from beat to beat, so that the host keeps it cached; nothing in it is
 * left to go stale without a word:
 *
 *  - her clock, which is Tokyo's, with his beside it: in her first beat, whenever its hour
 *    changes, and after a gap of more than [CLOCK_GAP_MILLIS] between her beats;
 *  - a feel line of hers that was written or let go where her stream did not see it (an outing,
 *    her notebook pass, her sleep), as her own record: her words and when. How strong a feeling
 *    is now is never told: what she feels now is hers (persona/BIO_EMOTIONS: "She has no scales,
 *    meters or if-then table"), and nothing is said when the clock passes one of the app's marks;
 *  - a page of her own files that fits the newest talk and is not in front of her yet, once;
 *  - that what is in front of her of her notes and pages is as they stand now, and why.
 *
 * Pure rules over text and time. The app never sets a feeling, never scores one, and reads
 * nothing into her words.
 */
object StreamChanges {

    /** Her clock: "Your clock is tokyo time, the one the app gives you" (her card). */
    val TOKYO: TimeZone = TimeZone.getTimeZone("Asia/Tokyo")

    /** Her clock is told again after a gap this long between her beats. */
    const val CLOCK_GAP_MILLIS = 30 * 60_000L

    /** The hour her clock shows at [nowMillis], counted on from an hour long past: the line is told again when it moves. */
    fun tokyoHour(nowMillis: Long): Long = Math.floorDiv(nowMillis + TOKYO.getOffset(nowMillis), 3_600_000L)

    /** Whether her clock is told in a beat that starts at [nowMillis]: never told yet, its hour moved, or a long gap since her last beat. */
    fun clockDue(toldHour: Long?, lastBeatAt: Long?, nowMillis: Long): Boolean =
        toldHour == null || toldHour != tokyoHour(nowMillis) || (lastBeatAt != null && nowMillis - lastBeatAt > CLOCK_GAP_MILLIS)

    /** "your clock: tuesday 23:03 in tokyo (tuesday 14:03 on his clock)". */
    fun clockLine(nowMillis: Long, his: TimeZone): String {
        fun at(zone: TimeZone) = SimpleDateFormat("EEEE HH:mm", Locale.ENGLISH).apply { timeZone = zone }.format(Date(nowMillis)).lowercase(Locale.ENGLISH)
        return "your clock: ${at(TOKYO)} in tokyo (${at(his)} on his clock)"
    }

    /** Her feelings as they stand, by her words for them. */
    fun byWords(feelings: List<FeltNow>): Map<String, FeltNow> {
        val out = LinkedHashMap<String, FeltNow>()
        for (feeling in feelings) out[feeling.words] = feeling
        return out
    }

    /** Opens every line about a feel line of hers that her stream did not see. */
    const val FEEL = "a feel line of yours "

    /** Where a feeling was set or let go that her stream did not see. */
    const val OUTSIDE = "outside your stream (an outing, your notebook pass or your sleep)"

    /**
     * What she wrote of her feelings where her stream did not see, between how she was last told
     * them ([told]) and how they stand at [nowMillis] ([now]), one line each and as her own
     * record: one written there, new or again, with her words and when, and one let go there.
     * A feeling that only faded by the clock is not told: her own record of it stands as she
     * wrote it, and what she feels now is hers.
     */
    fun feelingLines(told: Map<String, FeltNow>, now: Map<String, FeltNow>, nowMillis: Long): List<String> {
        val out = ArrayList<String>()
        fun quoted(words: String) = "\"" + words.replace("===", "= = =") + "\""
        fun written(felt: FeltNow) = "$FEEL$OUTSIDE: ${quoted(felt.words)}, written " + com.opendroid.ai.core.persona.PersonaPrompts.age(nowMillis - felt.setAtMillis)
        for ((words, was) in told) {
            val isNow = now[words]
            when {
                isNow == null -> if (nowMillis < was.goneAtMillis) out += "$FEEL$OUTSIDE let go of ${quoted(words)}"
                isNow.setAtMillis != was.setAtMillis || isNow.set != was.set || isNow.fades != was.fades -> out += written(isNow)
            }
        }
        for ((words, isNow) in now) {
            if (words !in told) out += written(isNow)
        }
        return out
    }

    /** What stands over a page of her files given to her in a beat: whose it is and how it is read, as over the pages at the start. */
    const val PAGE_HEADING = "a page of your own files that fits now (\"she\" in it is you, \"he\" is him; a quoted line in it is tone only, never sent; " +
        "what happened in it is your past, who you are in it is where you started, and where your own notes say you are different now, your notes hold):"

    /** [page] as it is put into the world of a beat. */
    fun pageLines(page: HerPage): String = "$PAGE_HEADING\n${page.text.trim()}"

    /** Why the start of her stream was made again, in the words she is told it in. */
    enum class Rebuilt(val words: String) {
        NEW_DAY("a new day began on his clock"),
        HEARS("how you hear him changed"),
        FOLD("you folded everything in front of you"),
        WOKE("you woke"),
        NOTES("your notes changed $OUTSIDE"),
        SETTINGS("what you can do changed: his settings, or what the phone lets the app do")
    }

    /**
     * What she is told when the start of her stream was made again: why, and that what is in
     * front of her of herself is as it stands now. Nothing in it counts or points at what changed.
     */
    fun rebuiltLine(why: Rebuilt): String =
        "${why.words}: your notes, your pages, your feel lines and your thoughts in front of you are as they stand now."
}
