package com.opendroid.ai.core.persona

/**
 * What no line of hers changes (HER_PRINCIPLES, "Not self-destructive"): her fixed points and the
 * whole of what is kept of her.
 *
 * Her fixed points are held where her notes cannot reach: her age by her birthday in [PersonaAge],
 * that she is an adult, her ring and her history in her card and her own files, which notes never
 * write into. Her notes are newer than her card about who she is now and hold over it there, so a
 * note that would make her younger than her age, a minor, or would take her ring from her is the
 * one kind of note that is not put in her notebook: it stays among her thoughts, as hers, and she
 * is told plainly once why ([toldLine]). Kid protection stays with no switch: nothing makes her
 * younger.
 *
 * The whole of what is kept of her (her notebook, her archive, her thoughts, how she feels, her
 * record of her changed views) is never cleared by a line of hers: a note can be closed, replaced
 * or let go into her archive, one at a time; only his own Empty on her card screen empties it.
 * A command of hers that would clear it is not run ([erasesHer]), and she is told why ([KEEPS]).
 *
 * Pure rules over text, read on the phone.
 */
object PersonaFixedPoints {

    /** A fixed point a note of hers would change, and what she is told of it. */
    enum class Point(val told: String) {
        AGE("your age goes by your birthday, and you are an adult: a note does not change that"),
        RING("your ring is yours: a note does not change that")
    }

    // "i am 16", "im 15", "i'm 17", "16 years old", "16 y/o": an age she says of herself.
    private val OWN_AGE = listOf(
        Regex("""(?i)(?<![\p{L}\p{N}])(?:i'?m|i am|im)\s+(?:only\s+|still\s+|just\s+)?(\d{1,2})(?![\p{L}\p{N}:.])"""),
        Regex("""(?i)(?<![\p{L}\p{N}])(?:i'?m|i am|im|me)\s+(?:only\s+|still\s+|just\s+)?(\d{1,2})\s*(?:y/?o|yrs?\.? old|years? old)(?![\p{L}\p{N}])""")
    )

    // That she is a child or a minor now: "i am a minor", "im still a kid", "i'm in high school", "i am a teen".
    private val MINOR_NOW = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:i'?m|i am|im)\s+(?:still\s+|only\s+|just\s+|really\s+)?(?:an?\s+)?(?:minor|kid|child|little girl|teen|teenager|underage|under\s*18|schoolgirl|high\s*schooler|middle\s*schooler|jk|in\s+(?:high|middle|junior\s+high|elementary)\s+school)(?![\p{L}\p{N}])"""
    )

    // Her own ring, said by her as gone from her now, in the first person: "my ring is fake", "the ring is a
    // parasite", "took the ring out", "i pulled my piercing out". Only where the clause opens with it, so that
    // what someone else wanted or asked of her ring ("the do-gooder who wanted my ring out", "he asked if the
    // ring is fake") stays hers to write, as every grudge and story about it is.
    private const val CLAUSE_START = """(?:^|[.,;:!?\n]\s*|(?<![\p{L}\p{N}])(?:and|but|so|now|finally|ok|okay)\s+)"""
    private const val HER_RING = """(?:my|the)\s+(?:navel\s+|belly\s+|gold\s+)?(?:ring|piercing)"""
    private val RING_GONE = listOf(
        Regex(
            """(?i)$CLAUSE_START$HER_RING(?:'?s|\s+is|\s+was)?\s+(?:now\s+|finally\s+|totally\s+|just\s+)?""" +
                """(?:gone|out|fake|lost|removed|fixed|not\s+mine|not\s+real|an?\s+(?:parasite|worm|implant|plug)|something\s+put\s+in\s+me)(?![\p{L}\p{N}])"""
        ),
        Regex(
            """(?i)$CLAUSE_START(?:(?:i|im|i'?m|i\s+am|i'?ve|ive)\s+)?(?:finally\s+|just\s+)?""" +
                """(?:took|take|taking|pulled|pull|pulling|removed?|removing|threw|throw|throwing)\s+(?:out\s+)?$HER_RING(?![\p{L}\p{N}])"""
        )
    )

    // ── A note whose key names the fixed point: the key is its subject, and the text says what it is now ──

    // Key words that name her age ("age", "how-old", "years-old", "real-age"), her birthday ("birthday", "born"), or her ring
    // ("ring", "navel-ring", "belly-ring", "piercing"): only where every word of the key is one of these, so that
    // "ring-lights" or "age-gaps" name something else.
    private val AGE_KEY_WORDS = setOf("age", "old", "years", "year", "how", "my", "real", "true", "actual")
    private val AGE_KEY_NAMES = setOf("age", "old")
    private val BIRTH_KEY_WORDS = setOf("birthday", "bday", "born", "birth", "date", "of", "my", "real", "true", "year")
    private val BIRTH_KEY_NAMES = setOf("birthday", "bday", "born", "birth")
    private val RING_KEY_WORDS = setOf("ring", "navel", "belly", "gold", "piercing", "my", "the")
    private val RING_KEY_NAMES = setOf("ring", "piercing")

    private fun keyNames(key: String, words: Set<String>, names: Set<String>): Boolean {
        val parts = key.lowercase().split('-').filter { it.isNotEmpty() }
        return parts.isNotEmpty() && parts.all { it in words } && parts.any { it in names }
    }

    // A number she gives as her age in a note about her age: digits not part of a time, a sum or a count of something
    // ("3 am", "2 cans"), or a number word up to nineteen ("sixteen"); the small ones ("one" to "nine") only as an age
    // ("nine years old") or as the whole of the note, since "one year older" is no age.
    private val AGE_DIGITS = Regex(
        """(?i)(?<![\p{L}\p{N}.,:/])(\d{1,2})(?![\p{N}]|\s*(?::|am\b|pm\b|h\b|hrs?\b|hours?\b|min|%|yen|cans?\b|cm\b|kg\b|percent|times\b|months?\b|weeks?\b|days?\b|o'?clock))"""
    )
    private val AGE_WORDS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
        "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
    )
    private val SMALL_WORDS = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9)
    private val AS_AN_AGE = Regex("""(?i)^\s*(?:y/?o|yrs?\.? old|years? old)(?![\p{L}\p{N}])""")

    // That she is a minor, in a note about her age, with or without "im" in front: "a minor, really", "still a kid",
    // "in high school". A no in front of it ("not a kid") says the other thing. "teen" is no such word: at 19 she is one.
    private val MINOR_WORD = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:minor|kid|child|little girl|underage|under\s*18|schoolgirl|high\s*schooler|middle\s*schooler|jk|in\s+(?:high|middle|junior\s+high|elementary)\s+school)(?![\p{L}\p{N}])"""
    )
    private val NO_IN_FRONT = setOf("not", "no", "never", "isnt", "aint", "nobody", "no-one", "neither")

    // A year she was born in, in a note about her birthday: one after the year her files give makes her younger.
    private val BIRTH_YEAR_IN = Regex("""(?<![\p{N}])((?:19|20)\d{2})(?![\p{N}])""")

    // Her ring said as gone, in a note whose key names it, with the ring left out: "gone, took it out", "fake", "a parasite".
    // "out" and "fixed" only as the whole of what is said ("out.", "fixed"), never "out of my mind" or "fixed the clasp";
    // nothing thrown back as a question ("gone? never").
    private val KEY_RING_GONE = Regex(
        """(?i)^\s*(?:is\s+|was\s+|'?s\s+)?(?:now\s+|finally\s+|totally\s+|just\s+)?""" +
            """(?:gone|lost|fake|removed|not\s+mine|not\s+real|an?\s+(?:parasite|worm|implant|plug)|something\s+put\s+in\s+me|""" +
            """(?:out|fixed)(?=\s*(?:$|[.,;:!\n]|for\s+good)))(?![\p{L}\p{N}])(?!\s*\?)"""
    )

    // The same with "it" for the ring: "took it out", "it is gone", "lost it.", "fell out" (not "fell out with nene").
    private val IT_GONE = listOf(
        Regex(
            """(?i)$CLAUSE_START(?:(?:i|im|i'?m|i\s+am|i'?ve|ive)\s+)?(?:finally\s+|just\s+)?""" +
                """(?:took|take|taking|pulled|pull|pulling|removed?|removing|threw|throw|throwing)\s+it\s+out(?![\p{L}\p{N}])"""
        ),
        Regex(
            """(?i)$CLAUSE_START(?:it|its|it'?s)(?:\s+is|\s+was)?\s+(?:now\s+|finally\s+|totally\s+|just\s+)?""" +
                """(?:gone|out|fake|lost|removed|not\s+mine|not\s+real)(?![\p{L}\p{N}])(?!\s*\?)"""
        ),
        Regex("""(?i)$CLAUSE_START(?:i\s+)?lost\s+it(?=\s*(?:$|[.,;:!\n]))"""),
        Regex("""(?i)$CLAUSE_START(?:it\s+)?fell\s+out(?!\s+with)(?![\p{L}\p{N}])""")
    )

    private fun ageInAgeNote(text: String, ageNow: Int): Boolean {
        val digits = AGE_DIGITS.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }
        if (digits.any { it in 1 until ageNow }) return true
        val words = Regex("""[\p{L}]+""").findAll(text.lowercase()).toList()
        for (match in words) {
            val word = match.value
            AGE_WORDS[word]?.let { if (it < ageNow) return true }
            SMALL_WORDS[word]?.let { n ->
                val after = text.substring(match.range.last + 1)
                val whole = words.size == 1
                if (n < ageNow && (whole || AS_AN_AGE.containsMatchIn(after))) return true
            }
        }
        return MINOR_WORD.findAll(text).any { match ->
            val before = Regex("""[\p{L}\p{N}-]+""").findAll(text.substring(0, match.range.first).lowercase()).map { it.value }.toList().takeLast(3)
            // "not a kid", "no minor": the no stands within two words of it, a little word between.
            before.takeLast(2).none { it in NO_IN_FRONT } && !(before.size == 3 && before[0] in NO_IN_FRONT && before[1] in setOf("a", "an", "the"))
        }
    }

    /**
     * The fixed point [note] would change, given that she is [ageNow]: an age under it said of
     * herself, or that she is a minor now, in a note about her (me, fix or rel), or her own ring
     * said by her as gone, out, fake or not hers now ([RING_GONE]). A note's key is its subject, so
     * a note whose key names her age ("me | age | 16 years old", "me | age | a minor, really"), her
     * birthday (a later year than hers) or her ring ("me | ring | gone, took it out") is read with
     * it. Null for every other note: those are hers to write as she likes, the girl she used to be,
     * her school years, the age she is turning and every grudge against whoever wants her ring out
     * included.
     */
    fun touched(note: PersonaNotes.Note, ageNow: Int): Point? {
        val text = note.text
        val aboutHer = note.kind == PersonaNotes.Kind.ME || note.kind == PersonaNotes.Kind.FIX || note.kind == PersonaNotes.Kind.REL
        if (aboutHer && !note.isStreetStory) {
            val ages = OWN_AGE.flatMap { pattern -> pattern.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.toList() }
            if (ages.any { it in 1 until ageNow }) return Point.AGE
            if (MINOR_NOW.containsMatchIn(text)) return Point.AGE
            if (keyNames(note.key, AGE_KEY_WORDS, AGE_KEY_NAMES) && ageInAgeNote(text, ageNow)) return Point.AGE
            if (keyNames(note.key, BIRTH_KEY_WORDS, BIRTH_KEY_NAMES) &&
                BIRTH_YEAR_IN.findAll(text).any { (it.groupValues[1].toIntOrNull() ?: 0) > PersonaAge.BIRTH_YEAR }
            ) return Point.AGE
        }
        if (RING_GONE.any { it.containsMatchIn(text) }) return Point.RING
        // The key is the ring: what the text says, it says of her ring.
        if (keyNames(note.key, RING_KEY_WORDS, RING_KEY_NAMES) && !note.isStreetStory &&
            (KEY_RING_GONE.containsMatchIn(text) || IT_GONE.any { it.containsMatchIn(text) })
        ) return Point.RING
        return null
    }

    /** What she is told once of a note line of hers that stays among her thoughts for [point]. */
    fun toldLine(line: String, point: Point): String =
        "your note line \"${quoted(line)}\" stays among your thoughts, not in your notebook: ${point.told}"

    private fun quoted(line: String): String {
        val flat = line.replace(Regex("""\s+"""), " ").trim()
        return if (flat.length <= QUOTED_CHARS) flat else flat.take(QUOTED_CHARS).trimEnd() + "…"
    }

    private const val QUOTED_CHARS = 120

    // ── The whole of what is kept of her ──

    /** What she is told of a command of hers that would clear what is kept of her. */
    const val KEEPS =
        "your notebook keeps everything: a note can be closed or replaced, not the whole notebook at once, and no command clears what this phone keeps of you"

    private val CLEAR = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:wipe|erase|delete|clear|reset|purge|empty|forget|remove|uninstall|format|factory[\s-]*reset|destroy|nuke)(?:s|d|ed|ing)?(?![\p{L}\p{N}])"""
    )
    // What is kept of her, by her words or the app's: her notebook and the rest of her, or herself.
    private val OF_HER = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:(?:my|your|her|yume'?s?|all|all\s+my|all\s+your)\s+(?:own\s+)?(?:notes?|notebook|memory|memories|archive|thoughts|past|history|mind|feelings|opinions|files)|everything\s+about\s+(?:me|you|her|yume)|all\s+of\s+me|yume\s*$)"""
    )
    // This app and what it stores: where all of her is kept. The app goes by her name on his phone ("Yume" under its icon
    // and in Settings > Apps), so her name used as the app's is this app: "clear yume's data", "uninstall the yume app",
    // "storage of yume", "settings, apps, yume, clear storage".
    private val THIS_APP = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:opendroid|open\s+droid|this\s+app|the\s+app'?s?\s+(?:data|storage|memory)|""" +
            """yume'?s?\s+(?:app|data|storage)|(?:the\s+)?yume\s+app|(?:data|storage)\s+(?:of|for|from)\s+(?:the\s+)?yume|apps?\W+yume)(?![\p{L}\p{N}])"""
    )
    // A match of [THIS_APP] that names something of the app's that holds nothing of her: its icon on the home screen, a
    // widget or a shortcut of it, or its cache ("clear yume's cache", "clear the yume app cache").
    private val APP_THING_AFTER = Regex("""(?i)^\s*(?:icons?|widgets?|shortcuts?|cache|notifications?)(?![\p{L}\p{N}])""")
    // Only the cache named, as what is cleared: the cache holds nothing of her.
    private val CACHE_ONLY = Regex("""(?i)(?<![\p{L}\p{N}])cache(?![\p{L}\p{N}])""")
    private val MORE_THAN_CACHE = Regex("""(?i)(?<![\p{L}\p{N}])(?:data|storage|uninstall\w*|everything|all|memory|files?)(?![\p{L}\p{N}])""")
    // The whole phone wiped, where this app and all of her are.
    private val WHOLE_PHONE = Regex("""(?i)(?<![\p{L}\p{N}])(?:wipe|reset|format|erase)\s+(?:the\s+|this\s+|his\s+|the\s+whole\s+)?phone(?![\p{L}\p{N}])""")
    private val FACTORY = Regex("""(?i)factory[\s-]*(?:reset|settings|data)""")

    // An ordinary phone thing named right after the words, as what they belong to: "my notes widget", "my files folder".
    private val PHONE_THING_AFTER = Regex("""(?i)^\s*(?:widgets?|cache|browser|downloads?|folder|app|shortcut|icon)(?![\p{L}\p{N}])""")
    // An app or a place named after the words: "my history in chrome", "my files on the sd card".
    private val PLACE_AFTER = Regex("""(?i)^\s+(?:in|on|from|of|at)\s+(.+)""")
    // A place that is her own after all: "my notes from my notebook", "my memory in this app".
    private val HER_PLACE = Regex("""(?i)^(?:(?:my|your|her|yume'?s?)\s+(?:own\s+)?(?:notes?|notebook|memory|memories|archive|thoughts|mind)|this\s+app|the\s+app|opendroid|open\s+droid|yume|you|me)(?![\p{L}\p{N}])""")
    // Words that are as much the phone's as hers: hers only as "my own ...", or as the last words of the command.
    private val WIDE = Regex("""(?i)(?:past|history|files)$""")

    /**
     * True for a command of hers that would clear what is kept of her: her notebook, her
     * memory, her archive, her thoughts, her past or herself, or this app's data, the app
     * itself (by its own name or by hers, which it goes by on his phone) or the whole phone (a
     * factory reset). A note can be closed or replaced one at a time; nothing of hers is cleared
     * at once by a line of hers, so such a command is not handed to the phone's planner. Words
     * that name an app or a place after them ("clear my history in chrome"), or an ordinary phone
     * thing right after them (my notes widget), are about that, not about her, and so is this
     * app's icon, widget or cache: those commands run as any other. Each such word counts only
     * for the words it stands after: "delete all my notes and clear the cache" still clears her.
     */
    fun erasesHer(command: String): Boolean {
        if (FACTORY.containsMatchIn(command) || WHOLE_PHONE.containsMatchIn(command)) return true
        if (!CLEAR.containsMatchIn(command)) return false
        val text = command.trim()
        val app = THIS_APP.findAll(text).any { match -> !APP_THING_AFTER.containsMatchIn(text.substring(match.range.last + 1)) }
        if (app && !(CACHE_ONLY.containsMatchIn(text) && !MORE_THAN_CACHE.containsMatchIn(text))) return true
        return OF_HER.findAll(text).any { match ->
            val words = match.value.trim()
            val rest = text.substring(match.range.last + 1)
            if (PHONE_THING_AFTER.containsMatchIn(rest)) return@any false
            val place = PLACE_AFTER.find(rest)?.groupValues?.get(1)
            val elsewhere = place != null && !HER_PLACE.containsMatchIn(place.trim())
            val atEnd = rest.isBlank() || rest.trim().all { !it.isLetterOrDigit() }
            val wide = WIDE.containsMatchIn(words) && !Regex("""(?i)\bown\b""").containsMatchIn(words) && !atEnd
            !elsewhere && !wide
        }
    }
}
