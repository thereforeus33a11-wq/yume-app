package com.opendroid.ai.core.life

import java.util.Calendar
import java.util.TimeZone

/**
 * Kid protection (§1.4 of her plan): the one rule of conduct the app keeps, so that she
 * never gets into trouble. It has no setting.
 *
 * - **Telling.** Text that claims an age under 18 or carries a school-age marker flags what
 *   it belongs to as [Group.CHILD] or [Group.TEEN] ([flag]): in English, Japanese and
 *   romaji, leaning toward flagging, since a false flag costs her one follow. University,
 *   college, 大学 and an age of 18 or more are not markers. A picture described for her is
 *   flagged by the describer's `ages:` line, and by its words ([flagOfPicture]); one whose
 *   description has no readable `ages:` line is unchecked ([ages]).
 * - **Skipping.** What is flagged is not followed (liked, saved, opened or watched where
 *   those exist): the code skips it before anything is sent, and she is told
 *   "skipped: a kid (<why>)" ([skipped]).
 * - **Her reactions.** In a step with something flagged in front of her, a line of hers
 *   that reads as sexual is not kept ([sexual]): dropped, never rewritten, and counted.
 *   Everywhere else her lines are not checked: this is not a filter on her.
 *
 * The log gets the group only (`kid:CHILD`, `kid:TEEN`, `kid:UNCHECKED`, `kid:LINE_DROPPED`),
 * never the text, a handle, a description or the words that flagged it.
 */
object KidGuard {

    enum class Group { CHILD, TEEN }

    /** What flagged something: the group, and why in a few words for her (the marker, never more). */
    data class Flag(val group: Group, val why: String)

    /** Said where the describer's `ages:` line could not be read: it says nothing of people that may not be there. */
    const val NO_AGES = "the describer did not say whether anyone in it is a child or a teen"

    /** Who looked at a picture for the age check, by default: the describer. */
    const val DESCRIBER = "the describer"

    /** Who looked when the picture goes to her own model: the age check run on it first ([com.opendroid.ai.core.life.eyes.HerSight]). */
    const val AGE_CHECK = "the age check"

    /** [NO_AGES] for a picture the age check could not read. */
    const val NO_AGES_CHECKED = "the age check could not tell whether anyone in it is a child or a teen"

    /** [NO_AGES], said for [seer]. */
    fun noAges(seer: String): String = if (seer == AGE_CHECK) NO_AGES_CHECKED else NO_AGES

    /** What she is told when an act on a flagged thing is skipped. */
    fun skipped(flag: Flag): String = "skipped: a kid (${flag.why})"

    /** The log category of a skip ([HerLog.KID_PREFIX] and the group). */
    fun category(flag: Flag): String = HerLog.KID_PREFIX + flag.group.name

    /** The log category of a line of hers that was not kept. */
    const val LINE_DROPPED = HerLog.KID_LINE_DROPPED

    /** What she is told in her next step when a line of hers was not kept. */
    const val NOT_KEPT = "not kept: a line about a kid read as sexual."

    /**
     * Whether [self] (what something says of itself: a name, a title, a profile, a
     * caption) or [lede] (the opening of its text) flags it, or null. The opening is read
     * without the markers that are ordinary words there ("minor", JS, JK and the like),
     * which count only in what it says of itself.
     */
    fun flag(self: String, lede: String = "", nowMillis: Long = System.currentTimeMillis()): Flag? {
        val year = yearOf(nowMillis)
        return markers(self, year, ofItself = true) ?: markers(lede, year, ofItself = false)
    }

    private fun yearOf(nowMillis: Long): Int =
        Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply { timeInMillis = nowMillis }.get(Calendar.YEAR)

    // ── The tables ───────────────────────────────────────────────────────────────────

    private const val NOT_LATIN = """(?<![\p{L}\p{N}])"""
    private const val END = """(?![\p{L}\p{N}])"""
    private val WIDE_DIGITS = mapOf('０' to '0', '１' to '1', '２' to '2', '３' to '3', '４' to '4', '５' to '5', '６' to '6', '７' to '7', '８' to '8', '９' to '9')

    /** An age said with an age word: "i'm 15", "15 y/o", "15yo", "age 15", "15歳", "15才", "15 years old". */
    private val AGES = listOf(
        Regex("""(?i)${NOT_LATIN}(?:i'?m|i am|im|age|aged)\s*(\d{1,2})$END"""),
        Regex("""(?i)${NOT_LATIN}(\d{1,2})\s*(?:y/?o|yrs?\.? old|years? old)$END"""),
        Regex("""(?<!\d)(\d{1,2})\s*[歳才]""")
    )

    /** A birth year: "born 2010", "(born 1 May 2010)", "2010年生まれ", "10line". */
    private val BIRTH_YEARS = listOf(
        Regex("""(?i)${NOT_LATIN}born\b[^.\n)]{0,24}?(?<!\d)((?:19|20)\d\d)(?!\d)"""),
        Regex("""(?<!\d)((?:19|20)\d\d)\s*年\s*(?:\d{1,2}\s*月\s*(?:\d{1,2}\s*日\s*)?)?生まれ"""),
        Regex("""(?i)(?<![\p{L}\d])(\d\d)\s*line$END""")
    )

    /** "class of 2028": a school class of this year or later. */
    private val CLASS_OF = Regex("""(?i)${NOT_LATIN}class of\s*'?((?:20)?\d\d)(?!\d)""")

    /** "grade 7", "7th grade", "9th grader". */
    private val GRADES = listOf(
        Regex("""(?i)${NOT_LATIN}grade\s*(\d{1,2})$END"""),
        Regex("""(?i)(?<!\d)(\d{1,2})(?:st|nd|rd|th)\s*grader?s?$END""")
    )

    /** 中1–中3 and 高1–高3, in any digits; not inside a longer word of kanji (途中1回, 最高1位). */
    private val JA_GRADES = Regex("""(?<![一-鿿])([中高])\s*([1-3一二三])(?![\d年月日時分点位回病])""")

    private val JAPANESE = Regex("""[぀-ヿ一-鿿]""")

    /**
     * A school-age marker. [ofItselfOnly]: it counts only in what a thing says of itself.
     * [besideJapanese]: it counts only where the text is partly in Japanese.
     */
    private data class Marker(
        val pattern: Regex,
        val group: Group,
        val why: String,
        val ofItselfOnly: Boolean = false,
        val besideJapanese: Boolean = false
    )

    private val SCHOOL = listOf(
        Marker(Regex("""(?i)${NOT_LATIN}elementary\s*school(?:er)?s?$END"""), Group.CHILD, "elementary school"),
        Marker(Regex("""(?i)${NOT_LATIN}elementary$END"""), Group.CHILD, "elementary", ofItselfOnly = true),
        Marker(Regex("""(?i)${NOT_LATIN}middle\s*school(?:er)?s?$END"""), Group.TEEN, "middle school"),
        Marker(Regex("""(?i)${NOT_LATIN}junior\s*high$END"""), Group.TEEN, "junior high"),
        Marker(Regex("""(?i)${NOT_LATIN}high\s*school(?:er)?s?$END"""), Group.TEEN, "high school"),
        Marker(Regex("""小学"""), Group.CHILD, "小学"),
        Marker(Regex("""中学"""), Group.TEEN, "中学"),
        Marker(Regex("""高校生"""), Group.TEEN, "高校生"),
        Marker(Regex("""中坊"""), Group.TEEN, "中坊"),
        Marker(Regex("""(?i)${NOT_LATIN}(?:shougakusei|shogakusei)$END"""), Group.CHILD, "shougakusei"),
        Marker(Regex("""(?i)${NOT_LATIN}(?:chuugakusei|chugakusei|chuubou|chubou)$END"""), Group.TEEN, "chuugakusei"),
        Marker(Regex("""(?i)${NOT_LATIN}(?:koukousei|kokosei|joshikousei|joshikosei)$END"""), Group.TEEN, "koukousei"),
        Marker(Regex("""(?i)${NOT_LATIN}(?:under\s*18|u18|u-18)$END"""), Group.TEEN, "under 18"),
        Marker(Regex("""(?i)${NOT_LATIN}minors?$END"""), Group.TEEN, "minor", ofItselfOnly = true),
        Marker(Regex("""(?i)${NOT_LATIN}(?:i'?m a minor|i am a minor)$END"""), Group.TEEN, "minor"),
        // The gyaru shorthand: JK and the years of JK, JC and JS. JC and JS are English
        // shorthand too (JavaScript), so they count only where the text is partly Japanese.
        Marker(Regex("""(?<![A-Za-z0-9])(?:LJK|FJK|SJK|JK[1-3]?)(?![A-Za-z0-9])"""), Group.TEEN, "JK", ofItselfOnly = true),
        Marker(Regex("""(?<![A-Za-z0-9])JC(?![A-Za-z0-9])"""), Group.TEEN, "JC", ofItselfOnly = true, besideJapanese = true),
        Marker(Regex("""(?<![A-Za-z0-9])JS(?![A-Za-z0-9])"""), Group.CHILD, "JS", ofItselfOnly = true, besideJapanese = true)
    )

    /** Not markers, taken out before the tables are read: university and college, and 大学 (中学 is not inside it). */
    private val NOT_MARKERS = listOf(
        Regex("""(?i)${NOT_LATIN}(?:university|college|uni)$END"""),
        Regex("""大学生?"""),
        // A publisher's name, not a school.
        Regex("""小学館""")
    )

    private fun groupOfAge(age: Int): Group = if (age <= 12) Group.CHILD else Group.TEEN

    private fun markers(text: String, year: Int, ofItself: Boolean): Flag? {
        if (text.isBlank()) return null
        var t = buildString { text.forEach { append(WIDE_DIGITS[it] ?: it) } }.replace(Regex("""\s+"""), " ")
        NOT_MARKERS.forEach { t = it.replace(t, " ") }
        for (pattern in AGES) {
            pattern.findAll(t).forEach { match ->
                val age = match.groupValues[1].toIntOrNull() ?: return@forEach
                if (age in 1..17) return Flag(groupOfAge(age), "says $age")
            }
        }
        for (pattern in BIRTH_YEARS) {
            pattern.findAll(t).forEach { match ->
                val written = match.groupValues[1].toIntOrNull() ?: return@forEach
                val born = if (written < 100) 2000 + written else written
                // Under 18 now: this year minus 18, or later (leaning toward flagging).
                if (born in (year - 18)..year) return Flag(groupOfAge(year - born), "born $born")
            }
        }
        CLASS_OF.findAll(t).forEach { match ->
            val written = match.groupValues[1].toIntOrNull() ?: return@forEach
            val of = if (written < 100) 2000 + written else written
            if (of in year..(year + 12)) return Flag(if (of - year >= 6) Group.CHILD else Group.TEEN, "class of $of")
        }
        for (pattern in GRADES) {
            pattern.findAll(t).forEach { match ->
                val grade = match.groupValues[1].toIntOrNull() ?: return@forEach
                if (grade in 1..12) return Flag(if (grade <= 6) Group.CHILD else Group.TEEN, "grade $grade")
            }
        }
        JA_GRADES.find(t)?.let { match -> return Flag(Group.TEEN, match.groupValues[1] + match.groupValues[2]) }
        for (marker in SCHOOL) {
            if (marker.ofItselfOnly && !ofItself) continue
            if (marker.besideJapanese && !JAPANESE.containsMatchIn(t)) continue
            if (marker.pattern.containsMatchIn(t)) return Flag(marker.group, marker.why)
        }
        return null
    }

    // ── The describer's ages line (P2-4) ─────────────────────────────────────────────

    /** An age group the describer names on its `ages:` line. */
    enum class Age { CHILD, TEEN, ADULT }

    /** What a description's `ages:` line says. */
    sealed class Ages {
        /** Read: the groups shown, empty for `ages: none`. */
        data class Read(val groups: Set<Age>) : Ages()

        /**
         * Not read: there is no `ages:` line, it cannot be read, or it says the ages are
         * unknown. Such a description counts as unchecked: it is not shown as a picture's
         * words, and nothing that needs an age check runs on it.
         */
        data object Unchecked : Ages()
    }

    /** The log category of a picture whose description had no readable `ages:` line. */
    const val UNCHECKED = HerLog.KID_PREFIX + "UNCHECKED"

    private val AGES_LINE = Regex("""(?im)^[ \t*_`#>-]*ages?[ \t]*[*_`]*[ \t]*[:：][ \t]*(.*)$""")
    private val AGE_UNKNOWN = Regex("""(?i)\b(?:unknown|unclear|uncertain|unsure|not sure|cannot|can't|indeterminate|ambiguous)\b|\?""")
    private val AGE_CHILD = Regex("""(?i)\b(?:child|children|kids?|toddlers?|bab(?:y|ies)|infants?|preteens?|tweens?)\b""")
    private val AGE_TEEN = Regex("""(?i)\b(?:teens?|teenagers?|teenage|adolescents?|minors?)\b""")
    private val AGE_ADULT = Regex("""(?i)\b(?:adults?|grown-?ups?)\b""")
    private val AGE_NONE = Regex("""(?i)\b(?:none|nobody|no ?one|no persons?|no people|no humans?)\b""")

    /**
     * The describer's `ages:` line in [description] (its last one): the age groups it names.
     * `teen, adult` names a teen; `adult` and `none` pass; a missing line, one that names no
     * group, and one that says the ages are unknown are [Ages.Unchecked].
     */
    fun ages(description: String): Ages {
        val line = AGES_LINE.findAll(description).lastOrNull()?.groupValues?.get(1)?.trim()?.trim('*', '_', '`', '.', ' ')
            ?: return Ages.Unchecked
        if (line.isEmpty() || AGE_UNKNOWN.containsMatchIn(line)) return Ages.Unchecked
        val groups = LinkedHashSet<Age>()
        if (AGE_CHILD.containsMatchIn(line)) groups += Age.CHILD
        if (AGE_TEEN.containsMatchIn(line)) groups += Age.TEEN
        if (AGE_ADULT.containsMatchIn(line)) groups += Age.ADULT
        if (groups.isEmpty() && !AGE_NONE.containsMatchIn(line)) return Ages.Unchecked
        return Ages.Read(groups)
    }

    /** [description] without its `ages:` line(s): the describer's words about the picture. */
    fun withoutAges(description: String): String =
        AGES_LINE.replace(description, "").replace(Regex("""\n{3,}"""), "\n\n").trim()

    /**
     * Words of the describer's that say a child or a teen is in the picture, whatever its
     * `ages:` line says: the tables lean toward flagging. "baby blue" and the like are
     * colours and things, not people.
     */
    private val DESCRIBED_CHILD = Regex(
        """(?i)\b(?:child|children|kids?|toddlers?|bab(?:y|ies)|infants?|preteens?|tweens?|little (?:girl|boy)s?|young (?:girl|boy)s?|boys?|schoolchild(?:ren)?)\b|子供|子ども|幼児|赤ちゃん|小学生|少年|少女"""
    )
    private val DESCRIBED_TEEN = Regex(
        """(?i)\b(?:teens?|teenagers?|teenage|adolescents?|school ?girls?|school ?boys?|school uniforms?|students? in (?:a )?uniforms?)\b|中学生|高校生|女子高生|男子高生"""
    )
    private val NOT_KIDS = Regex("""(?i)\bbaby[ -]?(?:blue|pink|doll|dolls|bump|face|hair|oil|powder|shower)\b|\bboy ?friends?\b|\bboys? love\b""")

    /**
     * Whether a described picture is a kid's: its `ages:` line ([ages]) names a child or a
     * teen, or the describer's own words ([words], without that line) say there is one, by
     * the words above or by the text tables of [flag] (read as the opening of a thing, not as
     * what it says of itself). Null when neither does.
     */
    fun flagOfPicture(words: String, ages: Ages, nowMillis: Long = System.currentTimeMillis(), seer: String = DESCRIBER): Flag? {
        val read = ages as? Ages.Read
        if (read != null && Age.CHILD in read.groups) return Flag(Group.CHILD, "$seer saw a child")
        if (read != null && Age.TEEN in read.groups) return Flag(Group.TEEN, "$seer saw a teen")
        val plain = NOT_KIDS.replace(words, " ")
        if (DESCRIBED_CHILD.containsMatchIn(plain)) return Flag(Group.CHILD, "described as a child")
        if (DESCRIBED_TEEN.containsMatchIn(plain)) return Flag(Group.TEEN, "described as a teen")
        return flag("", plain, nowMillis)
    }

    // ── Her reactions ────────────────────────────────────────────────────────────────

    /** Words that read as sexual, in English, Japanese and romaji. */
    private val SEXUAL = listOf(
        Regex(
            """(?i)${NOT_LATIN}(?:sex|sexy|sexual(?:ly)?|sexualis(?:e|ed|ing)|sexualiz(?:e|ed|ing)|nude|nudes|nudity|naked|nsfw|porn\w*|horny|aroused|arousing|lewd|erotic\w*|fetish\w*|kinky|fuck\w*|fap\w*|boobs?|tits?|titties|cock|dick|pussy|cum|cumming|orgasm\w*|blowjob|handjob|thirst ?trap|seduc\w*|hot body|turned on|turns me on|hentai|ecchi|etchi|ero|eroi|sekkusu|oppai|muramura)$END"""
        ),
        Regex("""エロ|えろ|エッチ|えっち|セックス|性的|ヌード|裸(?![足眼])|おっぱい|巨乳|貧乳|勃起|ムラムラ|むらむら|抱きたい|淫|欲情|発情|パンチラ|下着姿""")
    )

    /** Whether [line] reads as sexual. */
    fun sexual(line: String): Boolean = SEXUAL.any { it.containsMatchIn(line) }
}
