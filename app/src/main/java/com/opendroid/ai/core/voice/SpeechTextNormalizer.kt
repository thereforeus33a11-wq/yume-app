package com.opendroid.ai.core.voice

/**
 * Turns text as it is shown in chat into text a speech engine can read aloud.
 *
 * Only the copy handed to [TextToSpeechEngine] is changed. Chat bubbles, stored
 * messages, step results and anything sent to a model keep the original text.
 *
 * The base pass is safe for any text (it removes markup, emoji and links). The
 * persona pass adds the habits of a character who types lowercase with no
 * apostrophes, laughs with "www" and mixes in romaji Japanese. It is for lines she
 * wrote and for nothing else: the caller says whose line it is, so the app's own
 * text and other people's words (a message read aloud, a step result, the approval
 * prompt) only ever get the base pass.
 */
object SpeechTextNormalizer {

    /** Words the persona types without an apostrophe that a speech engine misreads. */
    private val CONTRACTIONS = mapOf(
        "dont" to "don't", "cant" to "can't", "wont" to "won't", "im" to "I'm", "ive" to "I've",
        "youre" to "you're", "youve" to "you've", "thats" to "that's", "whats" to "what's",
        "isnt" to "isn't", "arent" to "aren't", "wasnt" to "wasn't", "werent" to "weren't",
        "doesnt" to "doesn't", "didnt" to "didn't", "couldnt" to "couldn't",
        "shouldnt" to "shouldn't", "wouldnt" to "wouldn't", "havent" to "haven't",
        "hasnt" to "hasn't", "theyre" to "they're", "theres" to "there's", "heres" to "here's",
        "hes" to "he's", "shes" to "she's", "aint" to "ain't",
        "youll" to "you'll", "theyll" to "they'll", "itll" to "it'll", "thatll" to "that'll",
        "whos" to "who's", "hows" to "how's", "wheres" to "where's",
        "wouldve" to "would've", "couldve" to "could've", "shouldve" to "should've",
        "theyve" to "they've", "weve" to "we've", "hadnt" to "hadn't"
    )

    /**
     * Sounds and romaji that an English voice spells out or reads as an abbreviation.
     * Deliberately short: a respelling that is wrong sounds worse than the raw word.
     */
    val DEFAULT_LEXICON: Map<String, String> = mapOf(
        "tch" to "tsk",
        "pfft" to "pff",
        "ii" to "ee",
        "ne" to "neh",
        "oniisan" to "oh nee san",
        "tl;dr" to "too long"
    )

    private val CODE_FENCE = Regex("```[a-zA-Z0-9]*")
    // "www." opens a link only when a host follows it: "www..." is her laugh trailing off.
    private val URL = Regex("""(?i)\b(?:https?://\S+|www\.[\p{L}\p{N}-]+\.\p{L}{2,}\S*)""")
    // Markers count only at a word edge: "12*5*2", "john_doe@x.com" and "tax_return.pdf" are not markup.
    private val BOLD_OR_ITALIC =
        Regex("""(?<![\p{L}\p{N}*_])(\*\*|__|\*|_)(?=\S)(.+?)(?<=\S)\1(?![\p{L}\p{N}*_])""")
    private val LINE_BULLET = Regex("""(?m)^\s*(?:[•·▪◦]|[-*+](?=\s))\s*""")
    private val LINE_HEADING = Regex("""(?m)^\s*#{1,6}\s+""")
    private val LAUGH = Regex("""(?i)(?<![a-z0-9])w{3,}(?![a-z0-9])""")
    private val HUM = Regex("""(?i)(?<![a-z0-9])fu{2,}n(?![a-z0-9])""")
    // "mm" as a reply is a flat hum, and is said as one: "mhm" would be a yes she did not
    // give. After a number ("5 mm") it is a unit and is left alone. A longer "mmm" is a
    // sound of its own and stays as typed.
    private val MM = Regex("""(?<![A-Za-z0-9])(?<!\d )mm(?![A-Za-z0-9])""")
    private val LONG_RUN = Regex("""([a-z])\1{2,}""")

    /**
     * Consonants English often writes doubled at the end of a word, so a stretched run of
     * one is cut to two: "allll" is "all", not "al". A voice says "hott" as it says
     * "hot", so two is the safe side for these.
     */
    private const val DOUBLED_CONSONANTS = "lsft"

    /** The vowels English writes both single and doubled, with another sound each time. */
    private const val DOUBLED_VOWELS = "oe"

    /**
     * Words that are stretched often and are spelt with the single letter: "nooo" is "no"
     * and "stooop" is "stop", although the rule for doubled letters would keep two.
     * Deliberately short, like the lexicon.
     */
    private val SINGLE_LETTER_WORDS = setOf(
        "no", "so", "go", "oh", "yo", "yes", "stop", "please", "wow", "love", "sorry", "nope",
        "wait", "what", "but", "hey", "me", "he", "she", "we", "be", "lol", "bro", "cute", "done"
    )

    /**
     * The everyday words that are spelt with a doubled o or e. A stretched o or e is cut
     * to two only where that gives one of these, and to one everywhere else: far more
     * words are spelt with the single vowel, and doubling it there says another word
     * ("hooot" would be said "hoot", "leeegs" "leegs").
     */
    private val DOUBLED_VOWEL_WORDS = setOf(
        // oo
        "good", "goodbye", "goodnight", "goodness", "cool", "cooler", "coolest", "too", "soon", "sooner",
        "food", "mood", "moody", "room", "rooms", "bedroom", "bathroom", "boo", "woo", "woohoo", "zoo",
        "look", "looks", "looking", "looked", "book", "books", "took", "cook", "cookie", "cookies", "hook",
        "shook", "foot", "fool", "foolish", "pool", "school", "tool", "poor", "door", "doors", "floor",
        "moon", "noon", "afternoon", "spoon", "zoom", "boom", "doom", "bloom", "choose", "loose", "goose",
        "smooth", "tooth", "boot", "boots", "shoot", "root", "roof", "proof", "goofy", "blood", "bloody",
        "flood", "wood", "woods", "stood", "understood", "hood", "oops", "whoops", "ooh", "oof", "boob",
        "boobs", "booty", "noodle", "noodles", "poop", "loop", "scoop", "cartoon", "balloon", "tattoo",
        "shampoo", "snooze", "booze", "mushroom",
        // ee
        "see", "sees", "seen", "seeing", "been", "feel", "feels", "feeling", "feelings", "need", "needs",
        "needed", "needy", "sweet", "sweetie", "sweetheart", "sweeter", "deep", "deeper", "free", "freedom",
        "sleep", "sleepy", "sleeping", "asleep", "keep", "keeps", "keeping", "week", "weeks", "weekend",
        "meet", "meeting", "green", "queen", "screen", "street", "feet", "teeth", "speed", "weed", "seed",
        "seem", "seems", "seek", "peek", "cheek", "cheeks", "geek", "geez", "jeez", "sheesh", "eek", "tree",
        "trees", "three", "knee", "knees", "bee", "bees", "fee", "wee", "whee", "coffee", "agree", "agreed",
        "degree", "cheese", "cheesy", "cheer", "cheers", "beer", "deer", "queer", "career", "sheep", "creep",
        "creepy", "weep", "steep", "sweep", "beep", "heel", "heels", "wheel", "steel", "peel", "feed",
        "greed", "greedy", "bleed", "indeed", "speech", "beef", "teen", "teens", "between", "keen", "sheet",
        "sheets", "greet", "tweet", "breeze", "freeze", "sneeze", "squeeze", "sleeve"
    )

    // Three dots or more are a pause she typed. Held under a mark while the stops around
    // them are tidied, and put back as three dots.
    private val ELLIPSIS = Regex("""\.{3,}|\u2026""")
    private const val PAUSE = '\uE000'
    private val STOP_AFTER_PAUSE = Regex("$PAUSE\\s*\\.")

    /**
     * A span in single or double asterisks standing at a word edge, the way emphasis and
     * stage directions are typed. An asterisk inside a word or between digits ("f*ck",
     * "2*3*4") is not one.
     */
    val STARRED_SPAN = Regex("""(?<![\p{L}\p{N}*])(\*\*|\*)(?=\S)([^*\n]+?)(?<=\S)\1(?![\p{L}\p{N}*])""")

    /** Verbs that, alone in asterisks, can only be a stage direction. */
    private val GESTURE_ALONE = setOf(
        "smirks", "sighs", "laughs", "shrugs", "grins", "winks", "yawns", "snorts", "scoffs", "giggles",
        "pouts", "blinks", "groans", "chuckles", "snickers", "nods", "pauses", "stares", "glares", "smiles",
        "frowns", "huffs", "gasps", "squints", "purrs", "exhales"
    )

    /** Verbs that open a stage direction of several words ("rolls eyes", "leans back"). */
    private val GESTURE_OPENING = GESTURE_ALONE + setOf(
        "rolls", "flips", "tilts", "crosses", "taps", "clicks", "pops", "twirls", "checks", "looks", "glances",
        "raises", "narrows", "licks", "bites", "sticks", "tosses", "leans", "waves", "hums", "whispers",
        "mutters", "stretches", "flicks", "adjusts", "inspects", "examines", "snaps", "claps", "shakes"
    )

    /**
     * True only for the inside of a starred span that opens with a third-person gesture
     * verb ("rolls eyes", "shrugs"). Anything else in asterisks is taken to be emphasis:
     * its words are something she said.
     */
    fun isGesture(inner: String): Boolean {
        val words = inner.trim().lowercase().split(Regex("""\s+"""))
        val first = words.first().trim { !it.isLetter() }
        return if (words.size == 1) first in GESTURE_ALONE else first in GESTURE_OPENING
    }

    /** Who a third-person verb belongs to when it follows one of these: then it is her sentence's own verb. */
    private val SUBJECTS = setOf(
        "he", "she", "it", "who", "that", "everyone", "everybody", "someone", "somebody", "nobody",
        "anyone", "anybody", "whoever"
    )

    /** Words that stand between a subject and its verb: "he just *laughs*". */
    private val BETWEEN_SUBJECT_AND_VERB = setOf(
        "just", "always", "never", "ever", "only", "still", "really", "even", "then", "also", "kinda", "sorta",
        "literally", "actually", "basically", "simply", "totally", "probably", "almost", "barely", "hardly",
        "sometimes", "usually", "often", "now", "already", "suddenly", "honestly", "seriously", "fucking"
    )

    /**
     * "it" and "that" are as often what the verb before them is done to ("i knew it",
     * "stop that") as they are a subject. They count as the subject of a starred verb
     * only where they can be one: see [followsItsSubject].
     */
    private val SUBJECT_OR_OBJECT = setOf("it", "that")

    /** Words that begin a clause, so that an "it" right behind one is its subject: "and it *purrs*". */
    private val OPENS_A_CLAUSE = setOf(
        "and", "but", "or", "so", "when", "whenever", "while", "if", "because", "cause", "cuz", "though",
        "unless", "once"
    )

    /** Words that bring in the noun a "that" tells more about: "the cat that *purrs*". */
    private val INTRODUCES_A_NOUN = setOf(
        "the", "a", "an", "this", "that", "every", "each", "some", "any", "one", "another", "my", "your",
        "his", "our", "their", "someone", "somebody", "anyone", "anybody", "everyone", "everybody", "nobody",
        "something", "anything", "everything", "nothing"
    )

    // A word, or a mark that ends a clause.
    private val WORD_OR_BREAK = Regex("""[\p{L}']+|[,;:.!?\u2026\u2014\u2013]""")

    /**
     * [text] without the stage directions she typed in asterisks. A gesture verb in
     * asterisks is a stage direction only where it stands apart from her sentence: at the
     * start of a line or of a sentence ("*sighs* fine"), or at the end of a line
     * ("whatever *shrugs*"). With words of hers on both sides it is a word she stressed,
     * and so it is behind its own subject ("he just *laughs*"): those are said. Leaving
     * one of them out would drop a word from her sentence: "he *stares* at me" would be
     * said "he at me".
     *
     * Where a line or a sentence starts and ends is judged by what is said. A tilde, a
     * heart, an emoji, a quote or a bracket is not: "whatever *shrugs*~" ends in the
     * gesture as much as "whatever *shrugs*" does.
     */
    private fun withoutStageDirections(text: String): String {
        val out = StringBuilder(text.length)
        var copiedTo = 0
        for (span in STARRED_SPAN.findAll(text)) {
            if (!isGesture(span.groupValues[2])) continue
            val before = text.substring(0, span.range.first)
            val after = text.substring(span.range.last + 1)
            // "Before" as it is said: a gesture that was just left out does not stand in the way.
            val said = out.toString() + text.substring(copiedTo, span.range.first)
            val opens = opensASentence(said)
            // Nor does a gesture that follows this one: "fine *sighs* *rolls eyes*".
            val restOfLine = STARRED_SPAN.replace(after.substringBefore('\n')) { if (isGesture(it.groupValues[2])) "" else it.value }
            val closes = saysNothing(restOfLine)
            if (opens || (closes && !followsItsSubject(before))) {
                out.append(text, copiedTo, span.range.first)
                copiedTo = span.range.last + 1
            }
        }
        return out.append(text, copiedTo, text.length).toString()
    }

    /** True when nothing in [text] is said aloud: it holds no letter and no digit. */
    private fun saysNothing(text: String): Boolean = text.none { it.isLetterOrDigit() }

    /**
     * True when [said] ends where a line or a sentence of hers begins: nothing has been
     * said on its last line yet, or the last word on it is followed by a full stop, "!"
     * or "?". Three dots are a pause in the middle of a sentence.
     */
    private fun opensASentence(said: String): Boolean {
        val line = said.substringAfterLast('\n')
        val marks = line.takeLastWhile { !it.isLetterOrDigit() }
        if (marks.length == line.length) return true
        return marks.any { it == '!' || it == '?' } ||
            ('.' in marks && ".." !in marks && '\u2026' !in marks)
    }

    /**
     * True when the words right before a starred verb, on its own line, are a subject for
     * it. "it" and "that" are one only where they open their clause ("it *purrs*", "and
     * then it just *purrs*") or, for "that", stand behind the noun they tell more about
     * ("the cat that *purrs*"). After a verb they are what was done ("i knew it *grins*",
     * "stop that *glares*"), and the gesture behind them is a stage direction.
     */
    private fun followsItsSubject(before: String): Boolean {
        val tokens = WORD_OR_BREAK.findAll(before.substringAfterLast('\n').lowercase())
            .map { it.value }
            .filter { it !in BETWEEN_SUBJECT_AND_VERB }
            .toList()
        val at = tokens.indexOfLast(::isWord)
        if (at < 0) return false
        val subject = tokens[at]
        if (subject !in SUBJECTS) return false
        if (subject !in SUBJECT_OR_OBJECT) return true
        val earlier = tokens.subList(0, at)
        val previous = earlier.lastOrNull()
        if (previous == null || !isWord(previous)) return true
        return if (subject == "it") {
            previous in OPENS_A_CLAUSE
        } else {
            earlier.takeLastWhile(::isWord).takeLast(3).any { it in INTRODUCES_A_NOUN }
        }
    }

    private fun isWord(token: String): Boolean = token.any { it.isLetter() }
    private val ALL_LOWERCASE = Regex("""[a-z;']+""")
    private val TILDES = Regex("[~〜～]+")
    // A whole word only: never a piece of an accented word, a code or an address.
    private val WORD = Regex("""(?<![\p{L}\p{N}'@._-])[A-Za-z][A-Za-z;']*(?![\p{L}\p{N}@_-])(?!\.\p{L})""")
    private val SPACES = Regex("""[ \t ]+""")
    private val LINE_BREAKS = Regex("""\s*\n+\s*""")
    private val DOUBLE_STOP = Regex("""([.!?])\s*\.(?!\.)""")
    private val SPACE_BEFORE_PUNCT = Regex("""\s+([.,!?])""")

    fun normalize(
        text: String,
        personaVoice: Boolean = false,
        lexicon: Map<String, String> = DEFAULT_LEXICON
    ): String {
        var out = text
        out = CODE_FENCE.replace(out, " ")
        out = out.replace("`", "")
        out = URL.replace(out, "a link")
        if (personaVoice) {
            // A gesture she typed in asterisks is shown in the chat as she wrote it and is
            // not said aloud: nobody speaks their own stage directions.
            out = withoutStageDirections(out)
        }
        out = BOLD_OR_ITALIC.replace(out) { it.groupValues[2] }
        out = LINE_BULLET.replace(out, "")
        out = LINE_HEADING.replace(out, "")
        out = stripSymbols(out)
        out = ELLIPSIS.replace(out, PAUSE.toString())

        if (personaVoice) {
            out = TILDES.replace(out, "")
            out = LAUGH.replace(out, "haha")
            out = HUM.replace(out, "hmm")
            out = MM.replace(out, "hm")
            // Only all-lowercase words are hers; capitalised text ("I'm", "NE") is left alone.
            out = WORD.replace(out) { match ->
                val word = match.value
                lexicon[word] ?: CONTRACTIONS[word]
                    ?: if (ALL_LOWERCASE.matches(word)) unstretched(word) else word
            }
        }

        out = LINE_BREAKS.replace(out.trim()) { ". " }
        out = SPACES.replace(out, " ")
        out = SPACE_BEFORE_PUNCT.replace(out) { it.groupValues[1] }
        // Joining lines can leave "!." or "..": keep the first mark only.
        repeat(2) { out = DOUBLE_STOP.replace(out) { it.groupValues[1] } }
        // A line that ended in a pause needs no stop behind it.
        out = STOP_AFTER_PAUSE.replace(out, PAUSE.toString())
        out = out.replace(PAUSE.toString(), "...")
        out = out.trim()
        // A reply that is only punctuation ("." is how the persona shrugs) has nothing to say aloud.
        return if (out.any { it.isLetterOrDigit() }) out else ""
    }

    /**
     * A word she stretched ("sooo", "gooood"), cut back to the word. A run of one letter
     * becomes one letter, with two exceptions: a consonant English doubles at the end of
     * a word ([DOUBLED_CONSONANTS]) keeps two, and a stretched o or e keeps two where
     * that spells an everyday word ([DOUBLED_VOWEL_WORDS]): "gooood" is "good" and
     * "hooot" is "hot". The few words in [SINGLE_LETTER_WORDS] are always spelt with
     * one. A word that is nothing but one letter repeated ("mmm", "xxx") is a sound, not
     * a stretched word, and stays as typed.
     */
    private fun unstretched(word: String): String {
        if (word.all { it == word[0] }) return word
        val single = LONG_RUN.replace(word) { it.groupValues[1] }
        if (single in SINGLE_LETTER_WORDS) return single
        fun cut(doubleVowels: Boolean) = LONG_RUN.replace(word) { run ->
            val letter = run.groupValues[1]
            if (letter in DOUBLED_CONSONANTS || (doubleVowels && letter in DOUBLED_VOWELS)) letter + letter else letter
        }
        return cut(doubleVowels = true).takeIf { it in DOUBLED_VOWEL_WORDS } ?: cut(doubleVowels = false)
    }

    /** Drops emoji, pictographs, hearts, arrows and the joiners that glue emoji together. */
    private fun stripSymbols(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            if (!isSymbolToDrop(cp)) sb.appendCodePoint(cp)
            i += len
        }
        return sb.toString()
    }

    private fun isSymbolToDrop(cp: Int): Boolean = when {
        cp == 0x200D || cp == 0xFE0F || cp == 0xFE0E || cp == 0x20E3 -> true
        cp in 0x1F000..0x1FAFF -> true // emoji, pictographs, transport, supplemental symbols
        cp in 0x2600..0x27BF -> true // misc symbols and dingbats, including the hearts
        cp in 0x2190..0x21FF -> true // arrows
        cp in 0x2B00..0x2BFF -> true // stars and more arrows
        cp in 0x1F1E6..0x1F1FF -> true // flags
        cp in 0xE0020..0xE007F -> true // tag characters
        else -> false
    }
}
