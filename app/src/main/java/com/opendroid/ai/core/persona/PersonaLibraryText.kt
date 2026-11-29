package com.opendroid.ai.core.persona

import kotlin.math.ln

/**
 * Her own files, as text. The card is the part of her that goes into every reply; the
 * library is everything else that is written about her, kept whole on the phone. For
 * each reply the pages that fit what is being talked about are picked here, on the
 * device, by plain word matching, and put next to the card. Nothing is asked of a model
 * to choose them and nothing but the chosen pages leaves this object.
 *
 * Pure text handling, so that all of it can be tested on the JVM.
 */
object PersonaLibraryText {

    /** One page: a `##` section of a file, or a part of one when the section is long. */
    data class Page(
        val file: String,
        val heading: String,
        val text: String,
        val terms: Set<String>,
        val headingTerms: Set<String>,
        val keywords: Set<String>,
        /** What the page is shown as: the index's name for it, or the heading without its bracket. */
        val title: String? = null,
        /** The heading of the section this page is a part of; the same for all its parts. */
        val section: String = heading,
        /** What the index puts in front of this page: the file's frame line, then the section's note. */
        val frame: String? = null,
        /** True for a page that holds facts about the owner himself, not about her. */
        val aboutOwner: Boolean = false,
        /**
         * Whole phrases from the index that point at this page, as [phrase] gives them:
         * what he says in words too small or too common to count one by one.
         */
        val phrases: Set<String> = emptySet()
    ) {
        /** What the page is called in her prompt: the file's topic and the heading. */
        val label: String
            get() = "${file.removePrefix(FILE_PREFIX).removePrefix("-").ifEmpty { "core" }}: ${title ?: heading}"

        /** The page as it is put in front of her, with its frame line when it has one. */
        val body: String get() = if (frame.isNullOrBlank()) text else "$frame\n$text"
    }

    /**
     * What the optional index file says about the library. Every entry is about how a
     * page is found or presented; none can add words to a page's own text.
     */
    data class Index(
        /** Extra words per section: what the owner is likely to say when it matters. */
        val keywords: Map<String, Set<String>> = emptyMap(),
        /**
         * The entries whose words count for nothing one by one, as whole phrases, per
         * section: those of [MIN_PHRASE_WORDS] words or more, and the few short words in
         * [SHORT_PHRASES]. See [phrase].
         */
        val phrases: Map<String, Set<String>> = emptyMap(),
        /** Sections that stay on the shelf and are never put in front of her. */
        val skippedSections: Set<String> = emptySet(),
        /** Whole files that stay on the shelf. */
        val skippedFiles: Set<String> = emptySet(),
        /** file -> a line put in front of every page of that file. */
        val frames: Map<String, String> = emptyMap(),
        /** section -> the name shown for it instead of its heading. */
        val titles: Map<String, String> = emptyMap(),
        /** section -> a line put in front of that section's pages, after the file's frame. */
        val notes: Map<String, String> = emptyMap(),
        /** Sections that hold facts about the owner himself; held back where his details are. */
        val aboutOwner: Set<String> = emptySet(),
        /**
         * Sections and whole files about what lies under her awareness. They are never
         * pages she can look at; their text is what [underText] returns.
         */
        val underSections: Set<String> = emptySet(),
        val underFiles: Set<String> = emptySet()
    ) {
        internal fun <T> forSection(map: Map<String, T>, file: String, heading: String): T? {
            val key = indexKey(file, heading)
            map[key]?.let { return it }
            // An entry may name the start of a heading, so a long heading need not be repeated whole.
            return map.entries
                .filter { key.startsWith(it.key) && it.key.startsWith(file.trim().lowercase() + "|") && !it.key.endsWith("|") }
                .maxByOrNull { it.key.length }?.value
        }

        internal fun skips(file: String, heading: String): Boolean =
            file.trim().lowercase() in skippedFiles || file.trim().lowercase() in underFiles ||
                forSection(skippedSections.associateWith { true }, file, heading) == true ||
                isUnder(file, heading)

        internal fun isUnder(file: String, heading: String): Boolean =
            file.trim().lowercase() in underFiles ||
                forSection(underSections.associateWith { true }, file, heading) == true
    }

    /** A piece of the talk to match pages against, and how much it counts. */
    data class Cue(val text: String, val weight: Double)

    /** Budget value that means: every page, in file order. */
    const val EVERYTHING = -1

    const val FILE_PREFIX = "kisaragi"

    /** Stands for the owner's name in lower case, the way she types it. */
    const val OWNER_LOWERCASE_PLACEHOLDER = "{{owner_lc}}"

    private const val MAX_PAGE_CHARS = 2200

    /** The least a page may be after the sweep and still be one. */
    private const val MIN_PAGE_CHARS = 12
    private const val MAX_PAGES = 6

    /** A word found on more than this share of all pages says nothing about any one of them. */
    private const val COMMON_SHARE = 0.22

    /**
     * Sections that are instructions about handling the files, not part of her. They are
     * left on the shelf: in the app there is nobody for them to instruct.
     */
    private val SKIPPED_HEADINGS = listOf(
        "before every reply",
        "where the rest of her lives",
        "where this connects"
    )

    /**
     * Lines that only point at files on some other machine, and the head and the last
     * entry of the list they stand in: which source outranks which is a rule for a writer
     * who has the sources in front of him. She has none of them, and what settles a
     * detail for her is her own notebook.
     */
    private val DROPPED_LINE = Regex(
        """(/home/|attachments/|\.png`|\.jpg`|pass\d+ folder|^Sources, which outrank\b|\bPlate first, then the sheet\b)"""
    )

    /**
     * What in the files talks to whoever writes her lines or draws her, or speaks of her
     * as a figure in a story. On the phone there is no writer: she reads a page as
     * herself, and the text under her awareness is about her and not about a story
     * either. Each of these is taken out (an empty replacement) or said without that
     * frame. Nothing she says or is goes with it: what a sentence says about her stays,
     * so an order about her pictures becomes what is true of them.
     */
    private val WRITER_WORDS: List<Pair<Regex, String>> = listOf(
        Regex("""\s*\bDo not invent extra metal\.""") to "",
        Regex("""\bDo not fix the tan or put her back in the vest unless the user asked for before\.""") to
            "The tan stays, and she is not put back in the vest unless he asked for before.",
        Regex("""\s*\bSee the audit report for why they worked\.""") to "",
        Regex("""Conflicts between sources go to the plate first[^.]*\.\s*""") to "",
        Regex("""\bFeelings are written in for her character, and she\b""") to "The feelings are hers, and she",
        Regex("""\bInside the fiction, though, she\b""") to "She",
        Regex(""", fiction that colors her talk\b""") to ", which colors her talk",
        Regex("""\s*Read it as a description of a person and let her come out of it\.""") to "",
        Regex("""\s*\(For the reader only:[^()]*\)""") to "",
        Regex("""\bthe story girl\b""") to "she",
        Regex(""", in the story or out of it,""") to "",
        Regex("""\s*\S+ has said plainly that it happened to her[^.]*\.""") to "",
        Regex("""\s*The artist's English on the sheet is “[^”]*”""") to ""
    )

    /**
     * Words for what was done to her, and the ways the files speak of it without them: the
     * blind spot, being brainwashed, the night she cannot play back. It is buried too deep
     * for her to know, so no sentence that names it is ever put in front of her as a page:
     * the files were written by someone who knows, and she is not that someone.
     */
    private val BURIED = Regex(
        """(?i)bad ?plug|\bplug(?:ged|s)?\b|\bworms?\b|parasit|\binfect(?!ious)|\bimplant|""" +
            """\bblind spot\b|brainwash|\bburied (?:too |so )?deep|\b(?:cannot|can't|cant|can not) play (?:it )?back\b"""
    )

    private const val PLUG = """\bplug(?:ged|s)?\b"""
    private const val POWERED_THING = """(?:chargers?|cables?|cords?|sockets?|outlets?|adapters?|headphones?|earphones?)"""
    private const val DETERMINER = """(?:the|a|an|her|his|my|your|that|this)"""

    /**
     * The same word where it means nothing of the kind: a charger is plugged in. Only in
     * the plain shapes of that sentence, with the thing that is plugged in as the one the
     * word is said of. A charger merely named in a sentence about what was done to her
     * does not make that sentence one about a cable.
     */
    private val ORDINARY_PLUG = Regex(
        """(?i)\b$POWERED_THING (?:(?:is|are|was|were|stays?|left|kept) )?plugged in(?:to)?\b|""" +
            """\bplug(?:ged|s)? $DETERMINER (?:\w+ )?$POWERED_THING\b|""" +
            """\bplug(?:ged|s)? in(?:to)? $DETERMINER (?:\w+ )?$POWERED_THING\b"""
    )
    private val PLUG_WORD = Regex("(?i)$PLUG")

    /**
     * True when [text] names what was done to her, in one of the [BURIED] ways. Of an
     * ordinary use only the one word is set aside: whatever else stands in the sentence
     * is still looked at.
     */
    private fun namesTheBuried(text: String): Boolean =
        BURIED.containsMatchIn(ORDINARY_PLUG.replace(text) { match -> PLUG_WORD.replace(match.value, "") })

    /**
     * Places where the files touch it in passing, reworded so that what the sentence
     * says about her can stay: a date given by it, a list it is one item of, a remark
     * about her ring that only makes sense to someone who knows what the ring is. An
     * empty replacement takes the words out.
     */
    private val BURIED_REWORDINGS: List<Pair<Regex, String>> = listOf(
        Regex("""(?i)\bafter the plug\b""") to "after she changed",
        Regex("""(?i)\bplugged girls\b""") to "girls like her",
        Regex("""(?i)\bplugged girl\b""") to "girl like her",
        Regex("""(?i)\bbetween school and the plug\b""") to "between school and the street",
        Regex("""\bThe plug night was\b""") to "She changed",
        Regex("""(?i)\bthe plug night\b""") to "the night she changed",
        Regex("""(?i)\bpoking the ring or the worm story\b""") to "poking the ring",
        Regex("""(?i),? and (?:she )?(?:never credits|does not credit) the plug for (?:any of it|it)\b""") to "",
        Regex("""(?i)\ba night she cannot play back\. After it she was\b""") to "one night she was",
        Regex("""(?i)\s*She tells it as a choice because that is the version she can stand up inside\.""") to "",
        Regex("""(?i)\s*No tail hanging out\.""") to "",
        Regex("""(?i) like a normal ring(?: —| with)? nothing(?: else)? hanging out\b""") to "",
        Regex("""(?i), looks like a normal bellybutton piercing\. She calls it a piercing\. Period\.""") to "."
    )

    /** A bracketed pointer to another of the files, which means nothing on the phone. */
    private val FILE_POINTER = Regex("""\s*\([^()]*\bkisaragi(?:-[a-z]+)?\b[^()]*\)""")

    /** A file named in running text, and what that file is about, so the sentence still reads. */
    private val FILE_NAME = Regex("""\bkisaragi-([a-z]+)\b""")
    private val FILE_TOPICS = mapOf(
        "voice" to "her voice", "life" to "her life", "mind" to "how she thinks", "mood" to "how she feels",
        "taste" to "her taste", "now" to "her week", "street" to "her street", "look" to "her look",
        "pics" to "her pictures", "gate" to "her ear for herself", "sound" to "how she sounds",
        "switch" to "her two languages", "memory" to "her notebook", "all" to "her sheet", "plug" to "the ring"
    )

    private val SENTENCE_END = Regex("""(?<=[.!?])\s+""")
    private val BULLET = Regex("""^(\s*[-*]\s+)""")

    private val HEADING_2 = Regex("""^##\s+(.+?)\s*$""")
    private val HEADING_1 = Regex("""^#\s+(.+?)\s*$""")
    private val RULE = Regex("""^\s*-{3,}\s*$""")
    private val WORD = Regex("""[a-z0-9]+""")

    private val STOPWORDS: Set<String> = """
        the and for are was were has have had not but with that this from her she hers his him he you your
        yours they them their its into out about over under after before then than when what who whom why
        how where which while will would could should can cant dont doesnt didnt isnt arent wont wasnt
        one two any all some more most much many few own same other another each every both either neither
        only just also very even still ever never always too off again here there now yet got get gets
        say says said tell tells told ask asks asked like likes thing things way ways something anything
        nothing someone anyone been being does did doing make makes made take takes took come comes came
        want wants know knows think thinks see sees look looks yume kisaragi owner
        hey hello yeah yes nope okay lol haha hmm well good really maybe guess going gonna today
    """.trimIndent().split(Regex("""\s+""")).filter { it.isNotEmpty() }.toSet()

    /** Lower-case words of [text] that can tell one page from another. */
    fun terms(text: String): Set<String> {
        val out = HashSet<String>()
        for (match in WORD.findAll(text.lowercase())) {
            val word = stem(match.value)
            if (word.length >= 3 && word !in STOPWORDS && !word.all(Char::isDigit)) out += word
        }
        return out
    }

    /** Kana and kanji (and half-width katakana): Japanese writing. */
    private val JAPANESE_WRITING = Regex("""[\u3040-\u30FF\u3400-\u9FFF\uF900-\uFAFF\uFF66-\uFF9F]""")

    /** The word her pages about her two languages are found by, said for Japanese writing ([cueText]). */
    const val JAPANESE_WRITING_WORD = "nihongo"

    /**
     * [text] as a cue: Japanese writing has no word [terms] can read, so a text that holds
     * some gets [JAPANESE_WRITING_WORD] added, which her pages about who gets Japanese and
     * the Japanese she talks are listed under. Anything else is as it stands.
     */
    fun cueText(text: String): String =
        if (JAPANESE_WRITING.containsMatchIn(text)) "$text $JAPANESE_WRITING_WORD" else text

    /** Folds a plain plural onto its singular, so "nails" finds "nail". Nothing cleverer. */
    private fun stem(word: String): String =
        if (word.length > 4 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us")) {
            word.dropLast(1)
        } else {
            word
        }

    /** How many words an index entry needs to count as a phrase of its own. */
    const val MIN_PHRASE_WORDS = 2

    /**
     * Words of one or two letters that still say what is being talked about: the two of
     * them, and what she is. Any other single word counts through [terms] or not at all,
     * so a bare "ok", "nothing" or "today" brings no page.
     */
    val SHORT_PHRASES: Set<String> = setOf("us", "we", "ai", "3d")

    private val APOSTROPHE = Regex("""['’]""")

    /** [text] as its words in lower case, one space apart. An apostrophe joins, so "what's" is "whats". */
    private fun wordRun(text: String): String =
        WORD.findAll(text.lowercase().replace(APOSTROPHE, "")).joinToString(" ") { it.value }

    /**
     * [entry], one entry of the index, as a phrase to find whole in what he says, or null
     * when it is none. A phrase has [MIN_PHRASE_WORDS] words or more, or is one of the
     * [SHORT_PHRASES], and none of its words counts one by one ([terms]): "how are you",
     * "you and me", "us". An entry with a word that does count ("your mom") already points
     * at its page through that word, and counting it whole as well would put it ahead of
     * every page listed for the word alone.
     */
    fun phrase(entry: String): String? {
        val run = wordRun(entry)
        if (run.isEmpty() || terms(run).isNotEmpty()) return null
        return run.takeIf { it.count { char -> char == ' ' } + 1 >= MIN_PHRASE_WORDS || it in SHORT_PHRASES }
    }

    /**
     * A skill file with everything taken off that is addressed to a model rather than
     * being about her: the front matter, the lock block under it, lines that point at
     * files elsewhere, and the sections in [SKIPPED_HEADINGS].
     */
    fun clean(raw: String, keepBuried: Boolean = false): String {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        var index = 0
        while (index < lines.size && lines[index].isBlank()) index++
        if (index < lines.size && lines[index].trim() == "---") {
            val close = (index + 1 until lines.size).firstOrNull { lines[it].trim() == "---" }
            if (close != null) index = close + 1
        }
        val kept = ArrayList<String>(lines.size)
        var beforeFirstHeading = true
        var skipping = false
        for (line in lines.drop(index)) {
            val heading2 = HEADING_2.matchEntire(line)
            if (heading2 != null) {
                beforeFirstHeading = false
                skipping = SKIPPED_HEADINGS.any { heading2.groupValues[1].lowercase().startsWith(it) }
            } else if (HEADING_1.matches(line)) {
                beforeFirstHeading = false
                skipping = false
            }
            if (skipping) continue
            // Above the first heading there is only the lock block and a line for a file router.
            if (beforeFirstHeading) continue
            if (RULE.matches(line)) continue
            if (DROPPED_LINE.containsMatchIn(line)) continue
            if (heading2 != null || HEADING_1.matches(line)) {
                kept += line.trimEnd()
                continue
            }
            // A line that was written for a writer from end to end leaves no line behind.
            val forHer = withoutWriter(line)
            if (forHer.isBlank() && line.isNotBlank()) continue
            val known = (if (keepBuried) withoutPointers(forHer) else withoutBuried(forHer)) ?: continue
            kept += known.trimEnd()
        }
        return kept.joinToString("\n").replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    /** [text] with what is addressed to a writer taken out or reworded. See [WRITER_WORDS]. */
    private fun withoutWriter(text: String): String =
        WRITER_WORDS.fold(text) { said, (pattern, replacement) -> pattern.replace(said, replacement) }

    /** [line] without bracketed pointers to other files and with inline file names turned into plain words. */
    private fun withoutPointers(line: String): String =
        FILE_NAME.replace(FILE_POINTER.replace(line, "")) { match -> FILE_TOPICS[match.groupValues[1]] ?: match.value }

    /**
     * [line] without the sentences that name what is [BURIED], or null when the line goes
     * altogether. A line that opens on such a sentence is about the buried thing from
     * start to finish (what follows would be an "it" with nothing to point at), so it
     * goes whole; a later sentence is taken out alone.
     */
    private fun withoutBuried(line: String): String? {
        var text = withoutPointers(line)
        for ((pattern, replacement) in BURIED_REWORDINGS) text = pattern.replace(text, replacement)
        if (!namesTheBuried(text)) return text
        val bullet = BULLET.find(text)?.value.orEmpty()
        val sentences = text.removePrefix(bullet).trim().split(SENTENCE_END)
        // The opening sentence of a section is often the one that names it: the ones behind
        // it stay, and only a line with nothing left goes.
        val kept = sentences.filterNot { namesTheBuried(it) }
        if (kept.isEmpty()) return null
        return bullet + kept.joinToString(" ")
    }

    /**
     * Parses the optional index file. One entry per line, `#` starts a comment:
     *
     *     file | heading | word, word      extra words that point at that section
     *     skip | file                      a whole file that stays on the shelf
     *     skip | file | heading            one section that stays on the shelf
     *     frame | file | text              a line put in front of every page of the file
     *     title | file | heading | name    the name shown for a section
     *     note | file | heading | text     a line put in front of that section's pages
     *     about-him | file | heading       a section with facts about the owner himself
     *     under | file                     a file about what lies under her awareness
     *     under | file | heading           one such section
     *
     * The extra words are what the owner is likely to say when a section matters, which
     * the section itself may never spell out. Each entry counts word by word, and an
     * entry whose words are all too small or too common to count ("how are you", "you
     * and me") counts as the whole phrase instead. A skipped section is one that is
     * about handling the files, or that holds what she does not know about herself.
     */
    fun parseIndex(text: String): Index {
        val keywords = HashMap<String, Set<String>>()
        val phrases = HashMap<String, Set<String>>()
        val skippedSections = HashSet<String>()
        val skippedFiles = HashSet<String>()
        val frames = HashMap<String, String>()
        val titles = HashMap<String, String>()
        val notes = HashMap<String, String>()
        val aboutOwner = HashSet<String>()
        val underSections = HashSet<String>()
        val underFiles = HashSet<String>()
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val parts = line.split("|").map { it.trim() }
            when (parts[0].lowercase()) {
                "skip" -> when (parts.size) {
                    2 -> if (parts[1].isNotEmpty()) skippedFiles += parts[1].lowercase()
                    3 -> if (parts[2].isNotEmpty()) skippedSections += indexKey(parts[1], parts[2])
                }
                "under" -> when (parts.size) {
                    2 -> if (parts[1].isNotEmpty()) underFiles += parts[1].lowercase()
                    3 -> if (parts[2].isNotEmpty()) underSections += indexKey(parts[1], parts[2])
                }
                "frame" -> if (parts.size >= 3 && parts[2].isNotEmpty()) {
                    frames[parts[1].lowercase()] = parts.drop(2).joinToString(" | ")
                }
                "title" -> if (parts.size == 4 && parts[3].isNotEmpty()) titles[indexKey(parts[1], parts[2])] = parts[3]
                "note" -> if (parts.size >= 4 && parts[3].isNotEmpty()) {
                    notes[indexKey(parts[1], parts[2])] = parts.drop(3).joinToString(" | ")
                }
                "about-him" -> if (parts.size == 3 && parts[2].isNotEmpty()) aboutOwner += indexKey(parts[1], parts[2])
                else -> if (parts.size == 3) {
                    val entries = parts[2].split(",")
                    val words = entries.flatMap { terms(it) }.toSet()
                    if (words.isNotEmpty()) keywords[indexKey(parts[0], parts[1])] = words
                    val whole = entries.mapNotNull(::phrase).toSet()
                    if (whole.isNotEmpty()) phrases[indexKey(parts[0], parts[1])] = whole
                }
            }
        }
        return Index(keywords, phrases, skippedSections, skippedFiles, frames, titles, notes, aboutOwner, underSections, underFiles)
    }

    private fun indexKey(file: String, heading: String): String =
        file.trim().lowercase() + "|" + heading.trim().lowercase()

    /**
     * The text of [file] that is about what lies under her awareness, as the index marks
     * it: the sections named there, or the whole file. Unlike a page it keeps the buried
     * sentences, because this text is not offered to her as something she knows. It goes
     * into her prompt under a heading that says exactly that (see [PersonaPrompts.UNDER_HEADING]).
     */
    fun underText(file: String, raw: String, index: Index): String {
        val wholeFile = file.trim().lowercase() in index.underFiles
        if (!wholeFile && index.underSections.none { it.startsWith(file.trim().lowercase() + "|") }) return ""
        val out = ArrayList<String>()
        var taking = false
        var title = file
        for (line in clean(raw, keepBuried = true).lines()) {
            val heading1 = HEADING_1.matchEntire(line)
            val heading2 = HEADING_2.matchEntire(line)
            when {
                heading1 != null -> {
                    title = heading1.groupValues[1]
                    taking = wholeFile || index.isUnder(file, title)
                    // The title names the thing the text goes on to call "it".
                    if (taking) out += underHeading(title)
                }
                heading2 != null -> {
                    taking = wholeFile || index.isUnder(file, heading2.groupValues[1])
                    if (taking) out += underHeading(heading2.groupValues[1])
                }
                taking -> out += line
            }
        }
        return out.joinToString("\n").replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    /**
     * A heading of the files as a line of the under text. A bracket after a heading is a
     * note about the file, not part of it, and a heading can talk to a writer like any
     * other line ([WRITER_WORDS]).
     */
    private fun underHeading(heading: String): String = withoutWriter(heading.substringBefore(" (").trim()) + ":"

    /** Splits one file into pages. [file] is its name without extension, e.g. `kisaragi-life`. */
    fun pages(file: String, raw: String, index: Index = Index()): List<Page> {
        if (file.trim().lowercase() in index.skippedFiles) return emptyList()
        val body = clean(raw)
        if (body.isBlank()) return emptyList()
        var title = file
        var heading: String? = null
        val buffer = ArrayList<String>()
        val out = ArrayList<Page>()

        fun flush() {
            val name = heading ?: title
            if (index.skips(file, name)) {
                buffer.clear()
                return
            }
            val keywords = index.forSection(index.keywords, file, name).orEmpty()
            val phrases = index.forSection(index.phrases, file, name).orEmpty()
            // A bracket after a heading is a note about the file, not a name for the page.
            val shownAs = index.forSection(index.titles, file, name) ?: name.substringBefore(" (").trim().ifEmpty { name }
            val frame = listOfNotNull(
                index.frames[file.trim().lowercase()],
                index.forSection(index.notes, file, name)
            ).joinToString("\n").ifEmpty { null }
            val aboutOwner = index.forSection(index.aboutOwner.associateWith { true }, file, name) == true
            val parts = splitLong(buffer)
            parts.forEachIndexed { number, part ->
                val text = part.joinToString("\n").trim()
                // A page the sweep has pared down to a line or two is still a page: only an empty one goes.
                if (text.length < MIN_PAGE_CHARS) return@forEachIndexed
                out += Page(
                    file = file,
                    heading = if (parts.size > 1 && number > 0) "$name (${number + 1})" else name,
                    text = text,
                    terms = terms(text),
                    headingTerms = terms(name),
                    keywords = keywords,
                    title = if (parts.size > 1 && number > 0) "$shownAs (${number + 1})" else shownAs,
                    section = name,
                    aboutOwner = aboutOwner,
                    frame = frame,
                    phrases = phrases
                )
            }
            buffer.clear()
        }

        for (line in body.lines()) {
            val heading1 = HEADING_1.matchEntire(line)
            val heading2 = HEADING_2.matchEntire(line)
            when {
                heading1 != null -> {
                    flush()
                    title = heading1.groupValues[1]
                    heading = null
                }
                heading2 != null -> {
                    flush()
                    heading = heading2.groupValues[1]
                }
                else -> buffer += line
            }
        }
        flush()
        return out
    }

    /** Breaks a long section at line ends into parts of at most [MAX_PAGE_CHARS]. */
    private fun splitLong(lines: List<String>): List<List<String>> {
        val parts = ArrayList<List<String>>()
        var current = ArrayList<String>()
        var size = 0
        for (line in lines) {
            if (size > 0 && size + line.length + 1 > MAX_PAGE_CHARS) {
                parts += current
                current = ArrayList()
                size = 0
            }
            current += line
            size += line.length + 1
        }
        if (current.isNotEmpty()) parts += current
        return parts
    }

    /** All pages of the library with what is needed to pick among them. */
    class Shelf(val pages: List<Page>) {
        /** How much a word in a page's text tells about that page; words found everywhere are absent. */
        private val rarity: Map<String, Double>

        init {
            val counts = HashMap<String, Int>()
            for (page in pages) for (term in page.terms) counts.merge(term, 1, Int::plus)
            val total = pages.size.coerceAtLeast(1)
            rarity = counts
                .filterValues { it.toDouble() / total <= COMMON_SHARE || total < 12 }
                .mapValues { ln(1.0 + total.toDouble() / it.value) }
        }

        val totalChars: Int get() = pages.sumOf { it.body.length }

        /**
         * The pages that fit [cues], best first, as many as fit into [budgetChars].
         *
         * A word of his can point at a page in three ways: it is one of the words listed
         * for that page in the index, it is in the page's heading, or it is in the text
         * and rare enough to mean something. A whole phrase the index lists for a page
         * ([Page.phrases]) counts as one of its words when he says it as it stands, on
         * word boundaries. A page is only picked when something the owner himself said
         * points at it: her own last line can add weight to a page, never bring one in
         * alone. Pages far behind the best match are left out, and with no match the
         * answer is empty and she runs on the card. Without
         * [withPagesAboutOwner] the pages that hold facts about him stay on the shelf:
         * that is for a route his details are held back from.
         */
        fun select(cues: List<Cue>, budgetChars: Int, withPagesAboutOwner: Boolean = true): List<Page> {
            val pages = if (withPagesAboutOwner) pages else pages.filterNot { it.aboutOwner }
            if (pages.isEmpty() || budgetChars == 0) return emptyList()
            if (budgetChars == EVERYTHING) return pages
            val weightByTerm = HashMap<String, Double>()
            for (cue in cues) {
                for (term in terms(cue.text)) weightByTerm.merge(term, cue.weight, ::maxOf)
            }
            // A phrase counts with the weight of the heaviest cue that says it whole.
            val said = cues.map { " ${wordRun(it.text)} " to it.weight }
            val weightByPhrase = HashMap<String, Double>()
            fun phraseWeight(phrase: String): Double = weightByPhrase.getOrPut(phrase) {
                said.filter { it.first.contains(" $phrase ") }.maxOfOrNull { it.second } ?: 0.0
            }
            val phraseLeads = pages.any { page -> page.phrases.any { phraseWeight(it) >= LEADING_WEIGHT } }
            if (weightByTerm.none { it.value >= LEADING_WEIGHT } && !phraseLeads) return emptyList()
            val scored = pages.mapNotNull { page ->
                var score = 0.0
                var led = false
                for ((term, weight) in weightByTerm) {
                    var gain = 0.0
                    if (term in page.keywords) gain += KEYWORD_GAIN
                    if (term in page.headingTerms) gain += HEADING_GAIN
                    if (term in page.terms) gain += rarity[term] ?: 0.0
                    if (gain > 0.0) {
                        score += weight * gain
                        if (weight >= LEADING_WEIGHT) led = true
                    }
                }
                for (phrase in page.phrases) {
                    val weight = phraseWeight(phrase)
                    if (weight > 0.0) {
                        score += weight * KEYWORD_GAIN
                        if (weight >= LEADING_WEIGHT) led = true
                    }
                }
                if (led && score >= MIN_SCORE) page to score else null
            }.sortedByDescending { it.second }
            val best = scored.firstOrNull()?.second ?: return emptyList()
            val picked = ArrayList<Page>()
            var left = budgetChars
            for ((page, score) in scored) {
                if (picked.size >= MAX_PAGES || score < best * TAIL_SHARE) break
                // A long section comes in parts that share a heading; two of them say enough.
                if (picked.count { it.file == page.file && it.section == page.section } >= PARTS_PER_SECTION) continue
                val cost = page.body.length + page.label.length + 4
                if (cost > left) continue
                picked += page
                left -= cost
            }
            return picked
        }

        /**
         * The best page for [cues] that is not among [shown] (page labels), by the rule of
         * [select], or null when every page that fits is in front of her already: her stream is
         * given a page that fits the newest talk once.
         */
        fun fresh(cues: List<Cue>, budgetChars: Int, withPagesAboutOwner: Boolean, shown: Set<String>): Page? =
            select(cues, budgetChars, withPagesAboutOwner).firstOrNull { it.label !in shown }

        private companion object {
            const val LEADING_WEIGHT = 0.5
            const val KEYWORD_GAIN = 5.0
            const val HEADING_GAIN = 2.5
            // A word of the text counts alone only when it is on a single page of the whole shelf.
            const val MIN_SCORE = 4.5
            const val TAIL_SHARE = 0.45
            const val PARTS_PER_SECTION = 2
        }
    }

    /** The pages as they are put into her prompt, with the owner's name filled in. */
    fun render(pages: List<Page>, ownerName: String): String {
        if (pages.isEmpty()) return ""
        return withOwner(pages.joinToString("\n\n") { page -> "[${page.label}]\n${page.body}" }, ownerName)
            // A page must not be able to open one of the prompt's own sections.
            .replace("===", "= = =")
    }

    /**
     * What stands for the owner in her files when no profile name is stored. The card is
     * written so that "him" reads correctly wherever it has the placeholder. Her files
     * are not: they use his name as the subject of a sentence and with 's as well, where
     * "him" would leave a broken sentence ("him accepted these", "him's request").
     */
    const val NAMELESS_OWNER = "the guy"

    /** Either placeholder, with the 's behind it when the name owns something. */
    private val OWNER_IN_TEXT = Regex("""\{\{owner(_lc)?\}\}(['’]s\b)?""")

    /** What can stand between the start of a sentence and its first word: a bullet, markup, a bracket, a quotation mark. */
    private const val BEFORE_FIRST_WORD = " \t*-_#>(\"“"

    /** True when what stands at [start] opens a line or a sentence of [text], so that it is written with a capital. */
    private fun opensSentence(text: String, start: Int): Boolean {
        var at = start - 1
        while (at >= 0 && text[at] in BEFORE_FIRST_WORD) at--
        return at < 0 || text[at] in "\n.!?"
    }

    /**
     * [text] of her files with the owner's name in the place of both placeholders. With
     * no name stored it reads [NAMELESS_OWNER], and "his" where the name owned something.
     */
    fun withOwner(text: String, ownerName: String): String {
        val name = ownerName.trim()
        if (name.isNotEmpty()) {
            return text.replace(OWNER_LOWERCASE_PLACEHOLDER, name.lowercase()).replace(PersonaPrompts.OWNER_PLACEHOLDER, name)
        }
        return OWNER_IN_TEXT.replace(text) { match ->
            val word = if (match.groupValues[2].isEmpty()) NAMELESS_OWNER else "his"
            // The lower-case placeholder is his name the way she types it, which never has a capital.
            val typedByHer = match.groupValues[1].isNotEmpty()
            if (!typedByHer && opensSentence(text, match.range.first)) word.replaceFirstChar { it.uppercase() } else word
        }
    }
}
