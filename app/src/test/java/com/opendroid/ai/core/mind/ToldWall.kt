package com.opendroid.ai.core.mind

import java.io.File

/**
 * Reads the app's Kotlin sources for the wall of words said to her ([ToldWallTest]): every place
 * that hands a line to her stream (a `tell…(` call, or a percept whose words her timeline shows,
 * [CALLS]) and every string literal that line can be made of, followed through the constants and
 * the functions it names, as far as [DEPTH] steps. A line added later at any such place is read
 * the same way, so it cannot slip past the wall.
 *
 * A small reader of Kotlin, enough for this: comments, char literals, plain and raw strings with
 * their templates. A string's own words are kept (a template stands as a space), and the code in
 * its templates is read again for the names and strings it holds.
 */
internal object ToldWall {

    /** A string literal of a source: its words, and the code of its templates (which may hold more literals). */
    class Lit(val text: String, val templateCode: String)

    /** One source, with its literals replaced by tokens (\u0001n\u0002) in [code], so that names and parentheses can be read safely. */
    class Scan(val path: String, src: String) {
        val lits = ArrayList<Lit>()
        val code: String

        init {
            val out = StringBuilder()
            readCode(src, 0, inTemplate = false, out = out)
            code = out.toString()
        }

        private fun readCode(s: String, start: Int, inTemplate: Boolean, out: StringBuilder): Int {
            var i = start
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    s.startsWith("//", i) -> {
                        val end = s.indexOf('\n', i)
                        i = if (end < 0) s.length else end
                    }
                    s.startsWith("/*", i) -> {
                        val end = s.indexOf("*/", i + 2)
                        i = if (end < 0) s.length else end + 2
                        out.append(' ')
                    }
                    c == '\'' -> {
                        i = skipChar(s, i)
                        out.append(' ')
                    }
                    s.startsWith("\"\"\"", i) -> i = readString(s, i + 3, raw = true, out = out)
                    c == '"' -> i = readString(s, i + 1, raw = false, out = out)
                    inTemplate && c == '{' -> {
                        depth++
                        out.append(c)
                        i++
                    }
                    inTemplate && c == '}' -> {
                        if (depth == 0) return i + 1
                        depth--
                        out.append(c)
                        i++
                    }
                    else -> {
                        out.append(c)
                        i++
                    }
                }
            }
            return i
        }

        private fun skipChar(s: String, at: Int): Int {
            if (at + 1 < s.length && s[at + 1] == '\\') {
                val end = s.indexOf('\'', at + 3)
                return if (end < 0) s.length else end + 1
            }
            return minOf(s.length, at + 3)
        }

        private fun readString(s: String, start: Int, raw: Boolean, out: StringBuilder): Int {
            val text = StringBuilder()
            val templates = StringBuilder()
            var i = start
            while (i < s.length) {
                if (raw && s.startsWith("\"\"\"", i)) {
                    var j = i
                    while (j < s.length && s[j] == '"') j++
                    repeat(j - i - 3) { text.append('"') }
                    i = j
                    break
                }
                val c = s[i]
                if (!raw && c == '"') {
                    i++
                    break
                }
                if (!raw && c == '\\' && i + 1 < s.length) {
                    when (val next = s[i + 1]) {
                        'n', 't', 'r' -> text.append(' ')
                        'u' -> {
                            text.append(' ')
                            i += 4
                        }
                        else -> text.append(next)
                    }
                    i += 2
                    continue
                }
                if (c == '$' && i + 1 < s.length && s[i + 1] == '{') {
                    text.append(' ')
                    templates.append(' ')
                    i = readCode(s, i + 2, inTemplate = true, out = templates)
                    templates.append(' ')
                    continue
                }
                if (c == '$' && i + 1 < s.length && (s[i + 1].isLetter() || s[i + 1] == '_')) {
                    var j = i + 1
                    while (j < s.length && (s[j].isLetterOrDigit() || s[j] == '_')) j++
                    templates.append(' ').append(s, i + 1, j).append(' ')
                    text.append(' ')
                    i = j
                    continue
                }
                text.append(c)
                i++
            }
            lits += Lit(text.toString(), templates.toString())
            out.append('\u0001').append(lits.size - 1).append('\u0002')
            return i
        }

        /** The index of the parenthesis that closes the one at [open] in [code]. */
        fun closing(text: String, open: Int): Int {
            var depth = 0
            for (i in open until text.length) {
                when (text[i]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return i
                }
            }
            return text.length - 1
        }
    }

    /** A place that hands a line to her stream: the call, its file, where it stands in the file's code, and the code of what it hands on. */
    class Site(val scan: Scan, val call: String, val args: String, val at: Int) {
        val where: String get() = scan.path.substringAfterLast("/") + ": " + plain(scan, lineOf()).replace(Regex("""\s+"""), " ").trim()

        /** The code of the line the call stands on, from its start to the end of the call. */
        fun lineOf(): String {
            val start = scan.code.lastIndexOf('\n', at) + 1
            return scan.code.substring(start, minOf(scan.code.length, scan.closing(scan.code, scan.code.indexOf('(', at)) + 1))
        }

        /** The code on its line before the call: where a lambda's `it` comes from. */
        val before: String get() = scan.code.substring(scan.code.lastIndexOf('\n', at) + 1, at)

        /** Its arguments that can hold words: all but the times. */
        val wordArgs: List<String> get() = split(args).filterNot { TIME.matches(it.trim()) }
    }

    /** An argument that is a time, not words. */
    private val TIME = Regex("""(?:t|at|now|began|nowMillis|atMillis|it\.atMillis|now\(\)|clock\(\)|System\.currentTimeMillis\(\)|minOf\(.*\)|maxOf\(.*\)|[a-z]\w*Millis(?:\s*[+-]\s*\d+)?)""")

    /** [args] split at their top-level commas. */
    fun split(args: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var from = 0
        for (i in args.indices) {
            when (args[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) {
                    out += args.substring(from, i)
                    from = i + 1
                }
            }
        }
        if (args.substring(from).isNotBlank()) out += args.substring(from)
        return out
    }

    /**
     * The calls that hand a line to her stream: her timeline's, her mind's door's, her turn's, the
     * wrappers around them and the fixed lines' question to him; and the percepts whose words her
     * timeline shows, with the service's door for the phone's events.
     */
    val CALLS = Regex("""(?<![\w])(tell\w*|asksHim|phoneEvent|ActResult|PhoneEvent)\s*\(""")

    /** How many steps a line is followed through the constants and functions it names. */
    const val DEPTH = 4

    /** Names that are never followed: the language's own, and the clocks. */
    private val NOT_FOLLOWED = setOf(
        "let", "also", "apply", "run", "with", "takeIf", "takeUnless", "map", "mapNotNull", "filter", "forEach", "joinToString", "replace",
        "trim", "trimEnd", "trimStart", "lowercase", "uppercase", "format", "orEmpty", "toString", "listOf", "setOf", "mutableListOf", "buildString",
        "append", "substring", "take", "drop", "first", "last", "firstOrNull", "lastOrNull", "minOf", "maxOf", "now", "clock", "coerceAtLeast",
        "coerceAtMost", "coerceIn", "plus", "minus", "isEmpty", "isNotEmpty", "isBlank", "isNotBlank", "contains", "startsWith", "endsWith",
        "split", "lines", "Regex", "require", "check", "checkNotNull", "requireNotNull", "error", "println", "launch", "async", "withContext"
    )

    fun plain(scan: Scan, code: String): String = Regex("\u0001(\\d+)\u0002").replace(code) { m -> "\"" + scan.lits[m.groupValues[1].toInt()].text + "\"" }

    /** Every site in [scans] whose call is one of [CALLS], declarations (`fun tell(`) left out. */
    fun sites(scans: List<Scan>): List<Site> = scans.flatMap { scan ->
        CALLS.findAll(scan.code).mapNotNull { m ->
            val before = scan.code.substring(maxOf(0, m.range.first - 80), m.range.first)
            if (Regex("""\b(fun|class)\s+(?:[\w.<>, ]+\.)?$""").containsMatchIn(before)) return@mapNotNull null
            val open = m.range.last
            val close = scan.closing(scan.code, open)
            Site(scan, m.groupValues[1], scan.code.substring(open + 1, close), m.range.first)
        }.toList()
    }

    /** A constant or a function of the sources, by name, with the file it is in and the code of its value or body. */
    class Decl(val scan: Scan, val name: String, val body: String)

    class Index(val scans: List<Scan>) {
        private val byName = HashMap<String, MutableList<Decl>>()
        private val ownersOf = HashMap<String, MutableSet<String>>()

        init {
            for (scan in scans) {
                val code = scan.code
                Regex("""\b(?:object|class|interface)\s+(\w+)""").findAll(code).forEach { ownersOf.getOrPut(it.groupValues[1]) { HashSet() } += scan.path }
                Regex("""\bval\s+([A-Za-z_]\w*)\s*(?::\s*[\w<>?, .]+?)?\s*=(?!=)""").findAll(code).forEach { m ->
                    byName.getOrPut(m.groupValues[1]) { ArrayList() } += Decl(scan, m.groupValues[1], expression(code, m.range.last + 1))
                }
                Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?([A-Za-z_]\w*)\s*\(""").findAll(code).forEach { m ->
                    byName.getOrPut(m.groupValues[1]) { ArrayList() } += Decl(scan, m.groupValues[1], functionBody(scan, code, m.range.last))
                }
            }
        }

        /**
         * The declarations [name] may stand for, seen from [from]: in the files of its [owner] where it
         * has one, else in [from] itself, else anywhere; [strict], only in its owner's files or in [from].
         */
        fun find(name: String, owner: String?, from: Scan, strict: Boolean = false): List<Decl> {
            val all = byName[name].orEmpty()
            if (all.isEmpty()) return all
            if (owner != null) {
                val files = ownersOf[owner].orEmpty()
                val owned = all.filter { it.scan.path in files }
                if (owned.isNotEmpty() || strict) return owned
            }
            val here = all.filter { it.scan === from }
            return if (strict) here else here.ifEmpty { all }
        }

        /** The code of a function's body: a block, or the expression after `=`. */
        private fun functionBody(scan: Scan, code: String, openParen: Int): String {
            var i = scan.closing(code, openParen) + 1
            var depth = 0
            while (i < code.length) {
                val c = code[i]
                if (c == '(' || c == '<') depth++
                if (c == ')' || c == '>') depth--
                if (depth <= 0 && c == '{') {
                    var d = 0
                    for (j in i until code.length) {
                        if (code[j] == '{') d++
                        if (code[j] == '}' && --d == 0) return code.substring(i + 1, j)
                    }
                    return code.substring(i + 1)
                }
                if (depth <= 0 && c == '=' && code.getOrNull(i + 1) != '=' && code.getOrNull(i - 1) != '!' && code.getOrNull(i - 1) != '>' && code.getOrNull(i - 1) != '<') {
                    return expression(code, i + 1)
                }
                if (c == '\n' && depth <= 0 && code.substring(i).trimStart().let { it.startsWith("fun ") || it.startsWith("val ") || it.startsWith("}") || it.startsWith("private ") || it.startsWith("internal ") || it.startsWith("override ") || it.startsWith("@") }) {
                    return ""
                }
                i++
            }
            return ""
        }

        private fun expression(code: String, start: Int): String = expressionAt(code, start)

        companion object {
            /** The code of one expression from [start]: to the end of the line where nothing goes on past it. */
            fun expressionAt(code: String, start: Int): String {
                var depth = 0
                var i = start
                while (i < code.length) {
                    val c = code[i]
                    when (c) {
                        '(', '[', '{' -> depth++
                        ')', ']', '}' -> {
                            if (depth == 0) return code.substring(start, i)
                            depth--
                        }
                        '\n' -> if (depth == 0) {
                            val before = code.substring(start, i).trimEnd()
                            val after = code.substring(i + 1).trimStart()
                            val goesOn = before.isEmpty() || before.last() in "+(,=.:>|&?" || after.startsWith("+") || after.startsWith(".") || after.startsWith("?:") || after.startsWith("&&") || after.startsWith("||")
                            if (!goesOn) return code.substring(start, i)
                        }
                    }
                    i++
                }
                return code.substring(start)
            }
        }
    }

    /** What is done with the words of a site or a body before it is read: the arguments of a log line and the label of a guarded call are not said to her. */
    private fun spoken(scan: Scan, code: String): String {
        var out = code
        while (true) {
            val m = Regex("""\bLog\.[a-z]\s*\(""").find(out) ?: break
            val close = scan.closing(out, m.range.last)
            out = out.substring(0, m.range.first) + out.substring(close + 1)
        }
        return Regex("""\bguarded\s*\(\s*\u0001\d+\u0002""").replace(out, "guarded(")
    }

    /** Every literal a site's line can be made of: its own, and those of the constants and functions it names, [DEPTH] steps deep. */
    fun literals(site: Site, index: Index): Words {
        val words = Words()
        for (arg in site.wordArgs) {
            collect(site.scan, spoken(site.scan, arg), index, 0, words, HashSet())
            // A lambda's own value ("it"): what the code before the call on its line hands it, and the values that code names.
            if (Regex("""\bit\b""").containsMatchIn(TOKEN.replace(arg, " "))) {
                // Read strictly: only what that code names in its own file or by its owner, so that a common name does not pull in another file's words.
                collect(site.scan, spoken(site.scan, site.before), index, 0, words, HashSet(), strict = true)
                Regex("""(?<![.\w])([a-z]\w*)\s*(?:\?\.|\.)(?:let|also|forEach|takeIf|takeUnless)\b""").findAll(TOKEN.replace(site.before, " ")).forEach { m ->
                    local(site, m.groupValues[1])?.let { made ->
                        words.followed += "local:" + m.groupValues[1]
                        collect(site.scan, spoken(site.scan, made), index, 0, words, HashSet(), strict = true)
                    }
                }
            }
            // A word argument that names a value made just before the site, in the same function: what that value is made of.
            Regex("""^\s*([a-z]\w*)\s*$""").find(TOKEN.replace(arg, " "))?.groupValues?.get(1)?.let { name ->
                local(site, name)?.let { made ->
                    words.followed += "local:" + name
                    collect(site.scan, spoken(site.scan, made), index, 0, words, HashSet())
                }
            }
        }
        return words
    }

    /** The code a value [name] is made of, where it is made with `val` or `var` shortly before [site]. */
    private fun local(site: Site, name: String): String? {
        val code = site.scan.code
        val from = maxOf(0, site.at - 6_000)
        val before = code.substring(from, site.at)
        val plainVal = Regex("""\b(?:val|var)\s+$name\b\s*(?::\s*[\w<>?, .]+?)?\s*=(?!=)""").findAll(before).lastOrNull()
        val pair = Regex("""\b(?:val|var)\s*\([^)]*\b$name\b[^)]*\)\s*=(?!=)""").findAll(before).lastOrNull()
        val m = listOfNotNull(plainVal, pair).maxByOrNull { it.range.first } ?: return null
        return Index.expressionAt(code, from + m.range.last + 1)
    }

    class Words {
        /** Each literal, with the file it is in. */
        val texts = LinkedHashSet<Pair<String, String>>()

        /** The names it followed. */
        val followed = LinkedHashSet<String>()
    }

    private val NAME = Regex("""((?:[A-Za-z_]\w*\.)*)([A-Za-z_]\w*)(\s*\()?""")
    private val TOKEN = Regex("\u0001(\\d+)\u0002")

    private fun collect(scan: Scan, code: String, index: Index, depth: Int, words: Words, seen: MutableSet<Decl>, strict: Boolean = false) {
        TOKEN.findAll(code).forEach { m ->
            val lit = scan.lits[m.groupValues[1].toInt()]
            words.texts += scan.path to lit.text
            collect(scan, lit.templateCode, index, depth, words, seen, strict)
        }
        if (depth >= DEPTH) return
        val names = TOKEN.replace(code, " ")
        NAME.findAll(names).forEach { m ->
            val owner = m.groupValues[1].trimEnd('.').substringAfterLast('.').ifEmpty { null }
            val name = m.groupValues[2]
            val call = m.groupValues[3].isNotEmpty()
            val constant = Regex("""[A-Z][A-Z0-9_]+""").matches(name) && name.length > 1
            val qualifiedValue = !call && owner != null && owner.first().isUpperCase() && name.first().isLowerCase()
            if (name in NOT_FOLLOWED) return@forEach
            if (!(call && name.first().isLowerCase()) && !constant && !qualifiedValue) return@forEach
            for (decl in index.find(name, owner, scan, strict)) {
                if (!seen.add(decl)) continue
                words.followed += decl.scan.path.substringAfterLast('/') + ":" + name
                collect(decl.scan, spoken(decl.scan, decl.body), index, depth + 1, words, seen, strict)
            }
        }
    }

    /** The main sources, read once. */
    val main: List<Scan> by lazy {
        File("src/main/java/com/opendroid/ai").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { Scan(it.invariantSeparatorsPath, it.readText()) }.toList()
    }
}
