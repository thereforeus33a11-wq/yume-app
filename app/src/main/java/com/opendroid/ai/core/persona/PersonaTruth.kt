package com.opendroid.ai.core.persona

/**
 * Keeps what the phone did true when she is the one who says it.
 *
 * After a plan has run, the app's exact result is the record and stays in the chat. She
 * may say it in her own words, but only a line that still carries every fact of that
 * record is used; any other line is thrown away and the exact text is spoken instead.
 *
 * The check is blunt on purpose. It knows nothing about meaning. It only sees that the
 * numbers, the names and the quoted words of the result are all still there, that no
 * number was added, that an on was not turned into an off, and that a failure is not
 * told as a success or the other way round. When in doubt it says no, which costs
 * nothing but her wording of that one line.
 *
 * It cannot tell a step that failed from one that was handed to the owner to finish
 * (a payment app open and waiting for his PIN, a draft waiting for his tap). Those
 * results are not put to her at all: the loop that runs the plan speaks them exactly.
 */
object PersonaTruth {

    /** The longest result she is asked to put in her own words, and the longest line taken back. */
    const val MAX_CHARS = 240

    /**
     * Her answer made fit to show: chat-model habits removed and any `>>` line dropped,
     * so a result line can never carry a command.
     */
    fun tidy(raw: String): String {
        val cleaned = PersonaPrompts.cleanReply(PersonaActions.split(raw).text)
        // Cleaning can uncover a marker that stood behind a name label.
        return PersonaActions.split(cleaned).text
    }

    /** True when [line], tidied, says what [exact] says. See [checkedLine]. */
    fun keepsFacts(exact: String, line: String, success: Boolean): Boolean =
        checkedLine(exact, line, success) != null

    /**
     * [raw] tidied, when it keeps every fact of [exact]; otherwise null.
     *
     *  - Every number of the result (a time, a count, a percentage, an amount) is in her
     *    line with the same digits in the same order: "7:30", "7 30" and "730" all count,
     *    "8:30" does not. A decimal point stays where it is and none is put in, so "3.5"
     *    is not "35" and "15" is not "1.5".
     *  - Her line has no number the result does not have.
     *  - Every quoted string of the result is in her line, and so is every name in it,
     *    whatever the case she types in. A name is a capitalised word, except a common
     *    word that only opens a sentence, and whatever the result says is open or is not
     *    installed, however that is written.
     *  - Where the result says one of a pair such as on and off, her line does not say
     *    the other.
     *  - When it failed her line says so; when it worked her line makes no plain claim
     *    that it failed.
     *  - The line is not empty and not longer than [MAX_CHARS].
     */
    fun checkedLine(exact: String, raw: String, success: Boolean): String? {
        val line = tidy(raw)
        if (line.length > MAX_CHARS || line.none(Char::isLetterOrDigit)) return null
        if (line.lineSequence().any { it.trim().startsWith(PersonaActions.MARKER) }) return null

        if (!keepsNumbers(exact, line)) return null

        val lineWords = words(line).map(::plain).toSet()
        if (namesIn(exact).any { name -> name !in lineWords && "${name}s" !in lineWords }) return null

        val plainLine = plain(line)
        if (quotedIn(exact).any { it !in plainLine }) return null

        if (contradictsState(words(exact).map(::plain).toSet(), lineWords)) return null

        val saysFailed = lineWords.any { it in SAYS_FAILED }
        if (!success && !saysFailed) return null
        if (success && (lineWords.any { it in PLAIN_FAILURE } || PLAIN_FAILURE_PHRASES.any { it in plainLine })) return null
        return line
    }

    // ── Numbers ──────────────────────────────────────────────────────────────────────

    // Every pattern in this object is built on first use. Should the phone's regex engine
    // ever refuse one, the check fails as an ordinary error and the exact result is spoken.

    /** A number as the result writes it: digits, with ":", "." or "," between its parts. */
    private val NUMBER by lazy { Regex("""\d+(?:[.,:]\d+)*""") }
    private val DIGITS by lazy { Regex("""\d+""") }

    /** The one character that may stand between two parts of one number in her line: "7:30", "7 30", "7.30", "7h30". */
    private val NUMBER_JOINS = setOf(':', '.', ',', 'h', ' ')
    private const val THOUSANDS_GROUP = 3

    /** What stands at a place where a number of the result is written in two parts. */
    private enum class Break {
        /** "7:30". She may write "7:30", "7 30", "7.30", "7h30" or "730". */
        TIME,

        /** "3.5". The point stays, as "." or ",": "35" is another number. */
        DECIMAL,

        /** "1,250". She may leave the comma out, or write "." or a blank. */
        THOUSANDS
    }

    /** One number of the result: its digits, and what stands at each place where it is broken. */
    private class Fact(val digits: String, val breaks: Map<Int, Break>)

    private fun facts(exact: String): List<Fact> = NUMBER.findAll(exact).map { match ->
        val parts = DIGITS.findAll(match.value).toList()
        val breaks = mutableMapOf<Int, Break>()
        var length = 0
        for ((index, part) in parts.withIndex()) {
            if (index > 0) {
                val separator = match.value[part.range.first - 1]
                breaks[length] = when {
                    separator == ':' -> Break.TIME
                    // "1,250" may be written "1250". "3.5" may not be written "35".
                    part.value.length == THOUSANDS_GROUP -> Break.THOUSANDS
                    else -> Break.DECIMAL
                }
            }
            length += part.value.length
        }
        Fact(parts.joinToString("") { it.value }, breaks)
    }.toList()

    /**
     * Whether digits she wrote in parts are the number [fact]. [joins] holds, for each
     * place where two of her parts meet, the character that stood between them.
     */
    private fun writtenAs(fact: Fact, joins: Map<Int, Char>): Boolean {
        // A break she puts where the result has none makes another number: "1.5" is not "15".
        if (!fact.breaks.keys.containsAll(joins.keys)) return false
        return fact.breaks.all { (place, kind) ->
            val written = joins[place]
            when (kind) {
                Break.TIME -> true
                Break.DECIMAL -> written == '.' || written == ','
                Break.THOUSANDS -> written == null || written == ',' || written == '.' || written == ' '
            }
        }
    }

    private fun keepsNumbers(exact: String, line: String): Boolean {
        val runs = DIGITS.findAll(line).toList()
        val used = BooleanArray(runs.size)
        for (fact in facts(exact)) {
            var found = false
            for (start in runs.indices) {
                val joined = StringBuilder()
                val joins = mutableMapOf<Int, Char>()
                for (end in start until runs.size) {
                    if (end > start) {
                        val gap = line.substring(runs[end - 1].range.last + 1, runs[end].range.first)
                        // One character can hold two runs together as one number. Anything more
                        // ("7. 30", "7 for 30") is two numbers.
                        if (gap.length != 1 || gap[0] !in NUMBER_JOINS) break
                        joins[joined.length] = gap[0]
                    }
                    joined.append(runs[end].value)
                    if (joined.length > fact.digits.length) break
                    if (joined.toString() == fact.digits && writtenAs(fact, joins)) {
                        found = true
                        for (index in start..end) used[index] = true
                        break
                    }
                }
            }
            if (!found) return false
        }
        // Nothing added: every number she says is one the result has.
        return used.all { it }
    }

    // ── Names and quoted words ───────────────────────────────────────────────────────

    private val WORD by lazy { Regex("""\p{L}+(?:['\u2019]\p{L}+)*""") }
    private val SENTENCE_END = setOf('.', '!', '?', '\u2026', '\n')
    private val QUOTES_AND_APOSTROPHES by lazy { Regex("""['"\u2018\u2019\u201C\u201D\u300C\u300D]""") }
    private val WHITESPACE by lazy { Regex("""\s+""") }

    /** A stretch in quotation marks. An apostrophe inside a word ("Mom's") is not a quotation mark. */
    private val QUOTED by lazy {
        listOf(
            Regex("""(?<![\p{L}\p{N}])'((?:[^'\n]|(?<=\p{L})'(?=\p{L}))+?)'(?![\p{L}\p{N}])"""),
            Regex(""""([^"\n]+)""""),
            Regex("""\u201C([^\u201D\n]+)\u201D"""),
            Regex("""\u2018([^\u2019\n]+)\u2019"""),
            Regex("""\u300C([^\u300D\n]+)\u300D""")
        )
    }

    private val POSSESSIVE by lazy { Regex("""['\u2019]s$""") }

    /** Blanks, an opening bracket or a quotation mark between a sentence end and the word after it. */
    private val SKIPPED_BEFORE_A_WORD = setOf(' ', '\t', '(', '\'', '"', '\u2018', '\u201C', '\u300C')

    /** "I" is capitalised everywhere and is no name. */
    private val FIRST_PERSON = setOf("i", "im", "ive", "ill", "id")

    /**
     * The common words the action handlers open a sentence with: small words, verbs, and
     * the everyday things on a phone. At the start of a sentence these have their capital
     * from grammar. Any other word that opens a sentence is taken for a name (Spotify,
     * Bluetooth, Uber). A word missing from this list costs nothing but her wording of
     * one line: it is then asked for like a name, and without it the exact text is spoken.
     */
    private val COMMON_OPENERS = setOf(
        // Small words.
        "a", "an", "the", "this", "that", "these", "those", "it", "you", "your", "youre", "we", "they", "there",
        "here", "what", "which", "who", "when", "where", "how", "why", "whether", "if", "in", "on", "at", "to",
        "for", "from", "of", "with", "by", "as", "all", "any", "some", "no", "not", "none", "nothing", "something",
        "everything", "and", "but", "or", "so", "then", "now", "also", "still", "just", "only", "already",
        "always", "never", "maybe", "please", "sorry", "ok", "okay", "sure", "alright", "hmm", "yes", "too",
        "one", "both", "each", "every", "other", "another", "more", "most", "new", "next", "last", "first",
        "today", "tomorrow", "tonight",
        // Verbs, in the forms a result uses.
        "is", "are", "was", "were", "be", "been", "has", "have", "had", "do", "does", "did", "done", "will",
        "would", "can", "cant", "cannot", "could", "couldnt", "should", "may", "might", "must", "dont", "doesnt",
        "didnt", "wont", "isnt", "wasnt", "arent", "got", "get", "gets", "getting", "let", "try", "trying",
        "check", "checking", "tap", "tapped", "review", "confirm", "use", "using", "want", "wait", "waited",
        "waiting", "add", "added", "edit", "choose", "pick", "connect", "connected", "set", "sets", "setting",
        "open", "opens", "opened", "opening", "close", "closed", "closing", "send", "sends", "sent", "sending",
        "save", "saves", "saved", "saving", "skip", "skipped", "skipping", "play", "plays", "played", "playing",
        "calling", "called", "start", "started", "starting", "stop", "stopped", "stopping", "pause", "paused",
        "resume", "resumed", "turn", "turned", "turning", "lock", "locked", "locking", "look", "looks", "looking",
        "searching", "searched", "tracking", "go", "going", "went", "converting", "converted", "create",
        "created", "creating", "copy", "copied", "dismissed", "drafted", "launched", "launching", "typed",
        "scrolled", "read", "reading", "changing", "changed", "run", "running", "ran", "take", "taking", "took",
        "taken", "fail", "failed", "unable", "make", "made", "making", "find", "found", "finding", "show",
        "showing", "shown", "enable", "enabled", "disable", "disabled", "complete", "completed", "finished",
        "cancel", "cancelled", "canceled", "delete", "deleted", "remove", "removed", "clear", "cleared", "update",
        "updated", "schedule", "scheduled", "recorded", "recording", "installed", "need", "needs", "mind",
        "provide", "ask", "tell", "say", "see", "keep", "put", "give", "move", "moved", "write", "wrote",
        "written", "noted", "booked", "ordered", "paid", "translated", "muted", "unmuted", "granted", "denied",
        "successfully", "securely",
        // Everyday things on a phone.
        "message", "messages", "messaging", "text", "email", "mail", "call", "video", "photo", "picture",
        "music", "song", "track", "alarm", "timer", "reminder", "note", "notes", "volume", "media", "ringtone",
        "brightness", "flashlight", "light", "torch", "screen", "screenshot", "camera", "browser", "clipboard",
        "phone", "device", "ringer", "app", "apps", "macro", "permission", "payment", "contact", "contacts",
        "calendar", "event", "task", "file", "files", "folder", "location", "network", "internet", "battery",
        "storage", "post", "inbox", "notification", "notifications", "system", "hardware", "wallpaper", "action",
        "step", "plan", "routine", "preference", "total", "time", "date", "part", "user", "warning", "error",
        "result", "number", "name", "title", "topic", "list", "group", "order", "cart", "weather", "news",
        "traffic", "flight", "stock", "directions", "translation", "definition", "currency", "conversion",
        "balance", "bill", "ride", "door", "thermostat", "temperature", "room", "home", "settings", "mode",
        "power", "accessibility", "reply", "search"
    )

    private fun words(text: String): List<String> = WORD.findAll(text).map { it.value }.toList()

    /** Lowercase, no apostrophes or quotation marks, single spaces: the way she types. */
    private fun plain(text: String): String =
        WHITESPACE.replace(QUOTES_AND_APOSTROPHES.replace(text.lowercase(), ""), " ").trim()

    /**
     * The words of [exact] that must be names. A capitalised word is one, wherever it
     * stands, unless it opens a sentence and is one of the common words results open
     * with ([COMMON_OPENERS]): "Music paused!" asks for nothing, "Spotify paused!" asks
     * for "spotify". A word with a capital inside or all in capitals (WhatsApp, SMS) is
     * a name even then. A possessive is taken as the name itself, so "Mom's" asks for
     * "mom". Whatever the result says is open or is not installed is a name too,
     * whatever its case ([statedSubjects]).
     */
    private fun namesIn(exact: String): Set<String> {
        val names = mutableSetOf<String>()
        WORD.findAll(exact).forEach { match ->
            val word = POSSESSIVE.replace(match.value, "")
            if (!word.first().isUpperCase()) return@forEach
            val name = plain(word)
            if (name in FIRST_PERSON) return@forEach
            val capitalInside = word.drop(1).any(Char::isUpperCase)
            val capitalFromGrammar = opensSentence(exact, match.range.first) && !capitalInside && name in COMMON_OPENERS
            if (!capitalFromGrammar) names += name
        }
        names += statedSubjects(exact)
        return names
    }

    /** "<what> is open", "<what> isn't installed": the sentence is about <what>, and it is all the fact there is. */
    private val STATED_SUBJECT by lazy {
        Regex(
            """(?:^|[.!?\u2026\n]\s*)([^.!?\u2026\n]{1,60}?)\s+is(?: open|(?: not|n['\u2019]?t) installed)\b""",
            RegexOption.IGNORE_CASE
        )
    }

    /** Words in front of such a subject that are not part of what it is called. */
    private val SUBJECT_FILLERS = setOf("the", "your", "a", "an", "my", "app")

    /**
     * The words a result says are open or are not installed. The app's name stands there
     * the way the command gave it, which can be all lowercase ("spotify is open!"), so
     * no capital marks it as a name.
     */
    private fun statedSubjects(exact: String): Set<String> =
        STATED_SUBJECT.findAll(exact).flatMap { match ->
            WORD.findAll(match.groupValues[1]).map { plain(POSSESSIVE.replace(it.value, "")) }
        }.filter { it.isNotEmpty() && it !in SUBJECT_FILLERS }.toSet()

    private fun opensSentence(text: String, index: Int): Boolean {
        var before = index - 1
        while (before >= 0 && text[before] in SKIPPED_BEFORE_A_WORD) before--
        return before < 0 || text[before] in SENTENCE_END
    }

    private fun quotedIn(exact: String): List<String> =
        QUOTED.flatMap { pattern -> pattern.findAll(exact).map { plain(it.groupValues[1]) } }.filter { it.isNotEmpty() }

    // ── What happened ────────────────────────────────────────────────────────────────

    /** Words of which a result says one, and of which her line must then not say the other. */
    private val OPPOSITES = listOf(
        "on" to "off", "enabled" to "disabled", "locked" to "unlocked", "muted" to "unmuted",
        "connected" to "disconnected", "paused" to "resumed", "started" to "stopped",
        "next" to "previous", "granted" to "denied"
    )

    private fun contradictsState(exactWords: Set<String>, lineWords: Set<String>): Boolean =
        OPPOSITES.any { (one, other) ->
            (one in exactWords && other !in exactWords && other in lineWords) ||
                (other in exactWords && one !in exactWords && one in lineWords)
        }

    /** A line about something that failed has to hold one of these. */
    private val SAYS_FAILED = setOf(
        "failed", "fail", "fails", "failing", "failure", "didnt", "not", "cant", "cannot", "couldnt",
        "wont", "wouldnt", "isnt", "wasnt", "doesnt", "hasnt", "havent", "broke", "broken", "error",
        "nope", "muri", "dame", "unable", "nothing", "never"
    )

    /** A line about something that worked must hold none of these. */
    private val PLAIN_FAILURE = setOf("failed", "fail", "fails", "failing", "failure", "error", "errors", "broke", "broken")
    private val PLAIN_FAILURE_PHRASES = listOf(
        "didnt work", "did not work", "doesnt work", "does not work", "not working",
        "didnt go through", "did not go through", "nothing happened"
    )
}
