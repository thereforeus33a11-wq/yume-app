package com.opendroid.ai.core.voice.own

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One clause of one of her sentences, as her voice is given it: the sentence's own
 * phonemes and accent marks, read whole by Open JTalk as before, cut after a pause mark.
 * [rawFrom] until [rawUntil] are the pause-separated pieces of the sentence it is made of.
 */
class PiperClause(
    val codepoints: IntArray,
    val sentence: Int,
    val opensSentence: Boolean,
    val closesSentence: Boolean,
    val rawFrom: Int,
    val rawUntil: Int,
)

/**
 * Her lines are made clause by clause (CONTINUOUS_PLAN Phase 1): a clause is ready sooner
 * than a sentence, a voice that trails off makes nothing more of the line, and each
 * clause's length is known exactly when it is made.
 *
 * The cut is made in the phonemes, not in the text: each sentence is still read whole,
 * so its accents and its pauses are what they were, and a clause keeps the pause mark
 * that ends it. A piece too short to stand on its own joins the next one, so a lone
 * "un," is not said as a line of its own.
 */
object PiperClauses {

    /** The pause mark in her voice's phonemes (Japanese "pau", her English ", "). */
    const val PAUSE = ','.code

    /** A clause under this many codepoints joins the next (the last joins the one before). */
    const val MIN_CODEPOINTS = 10

    // Marks that carry no sound of their own: a piece of nothing else is not a piece.
    private val SILENT = setOf(',', '.', '?', '!', ' ', '#', '↑', '↓', ';', ':', '…').map { it.code }.toSet()

    /** Every sentence of a line cut into clauses, in order. */
    fun split(sentences: List<IntArray>, min: Int = MIN_CODEPOINTS): List<PiperClause> =
        sentences.flatMapIndexed { s, cps -> splitSentence(cps, s, min) }

    /** The ranges of [sentence] between pause marks, each keeping the mark that ends it. */
    fun rawPieces(sentence: IntArray): List<IntRange> {
        val cuts = ArrayList<IntRange>()
        var start = 0
        for (i in sentence.indices) {
            if (sentence[i] == PAUSE) {
                cuts += start..i
                start = i + 1
            }
        }
        if (start < sentence.size) cuts += start until sentence.size
        // A piece of marks alone (",," or a final ".") belongs to the one before it.
        val out = ArrayList<IntRange>()
        for (r in cuts) {
            val sounds = r.any { sentence[it] !in SILENT }
            when {
                sounds || out.isEmpty() -> out += r
                else -> out[out.size - 1] = out.last().first..r.last
            }
        }
        // A first piece of marks alone joins the next.
        if (out.size > 1 && out[0].none { sentence[it] !in SILENT }) {
            out[1] = out[0].first..out[1].last
            out.removeAt(0)
        }
        return out
    }

    private fun splitSentence(sentence: IntArray, index: Int, min: Int): List<PiperClause> {
        if (sentence.isEmpty()) return emptyList()
        val pieces = rawPieces(sentence)
        // Pieces gathered until a clause is long enough.
        val groups = ArrayList<IntRange>()
        var from = 0
        var count = 0
        for ((i, r) in pieces.withIndex()) {
            count += r.last - r.first + 1
            if (count >= min) {
                groups += from..i
                from = i + 1
                count = 0
            }
        }
        if (from < pieces.size) {
            if (groups.isEmpty()) groups += from until pieces.size
            else groups[groups.size - 1] = groups.last().first until pieces.size
        }
        return groups.mapIndexed { g, range ->
            var start = pieces[range.first].first
            val end = pieces[range.last].last
            // Her English joins a clause to the next with ", "; the space starts nothing.
            if (g > 0) while (start < end && sentence[start] == ' '.code) start++
            PiperClause(
                codepoints = sentence.copyOfRange(start, end + 1),
                sentence = index,
                opensSentence = g == 0,
                closesSentence = g == groups.size - 1,
                rawFrom = range.first,
                rawUntil = range.last + 1,
            )
        }
    }
}

/**
 * Where each word of her line ends in her voice, so that her voice can stop at a word and
 * know which word he heard last.
 *
 * Exact at the edges of each clause: a clause is made on its own, so where it starts and
 * ends is known to the sample. Inside a clause the words are placed by how much there is
 * to say in each (its letters and kana, a kanji as two, a digit as three), across the
 * part of the clause that is voiced, as [Breathing] spreads a sentence's time over its
 * phoneme codepoints; and an estimate is moved to the quietest moment close by, since
 * words meet where the voice dips.
 *
 * Words are counted in the line as she wrote it, so a mark's character is a place in her
 * own text. When her text and her voice's clauses agree in number, each clause gets its
 * own words; when not (a word the speech pass took out, an abbreviation's dot), the words
 * are spread over the sentence, or the line, by the same weights. Pure.
 */
object WordMarks {

    /** One word of her line: [start] until [end] in her text. */
    class Word(val start: Int, val end: Int, val weight: Int)

    /** A stretch of her text between clause marks: its [words], and whether a sentence ends after it. */
    class Piece(val words: List<Word>, val endsSentence: Boolean)

    /** Where a word ends inside a clause, as a share of its voiced part (1 is its end), and the character it ends at. */
    data class Mark(val share: Float, val charEnd: Int)

    /** Where a word ends in a clause's samples, and the character it ends at. */
    data class Placed(val sample: Int, val charEnd: Int)

    private const val SENTENCE_ENDS = ".!?。！？．"
    private const val CLAUSE_MARKS = ",、，;:…‥—–―()（）/・"
    private const val CLOSERS = "」』）】〉》”’\"')]"

    /** The words of [text], each with how much there is to say in it. */
    fun words(text: String): List<Word> = pieces(text).flatten().flatMap { it.words }

    /** [text] in sentences, each in its pieces between clause marks. A piece with no word is no piece. */
    fun pieces(text: String): List<List<Piece>> {
        val sentences = ArrayList<List<Piece>>()
        var pieces = ArrayList<Piece>()
        var words = ArrayList<Word>()
        fun endPiece(sentenceEnds: Boolean) {
            if (words.isNotEmpty()) {
                pieces += Piece(words, sentenceEnds)
                words = ArrayList()
            } else if (sentenceEnds && pieces.isNotEmpty()) {
                pieces[pieces.size - 1] = Piece(pieces.last().words, true)
            }
            if (sentenceEnds && pieces.isNotEmpty()) {
                sentences += pieces
                pieces = ArrayList()
            }
        }
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                isLatin(c) || c.isDigit() -> {
                    var j = i + 1
                    while (j < n) {
                        val d = text[j]
                        val inside = (d == '\'' || d == '.' || d == ',') && j + 1 < n &&
                            ((d == '\'' && isLatin(text[j + 1])) || (d != '\'' && text[j - 1].isDigit() && text[j + 1].isDigit()))
                        if (isLatin(d) || d.isDigit() || inside) j++ else break
                    }
                    words += Word(i, j, weight(text, i, j))
                    i = j
                }
                isCjk(c) -> {
                    var j = i
                    while (j < n && isCjk(text[j])) j++
                    // A run of Japanese is counted a word to every two characters.
                    var k = i
                    while (k < j) {
                        val e = min(j, k + 2)
                        words += Word(k, e, weight(text, k, e))
                        k = e
                    }
                    i = j
                }
                c == '\n' -> { endPiece(true); i++ }
                c in SENTENCE_ENDS -> {
                    var j = i
                    while (j < n && text[j] in SENTENCE_ENDS) j++
                    // Two dots or more are a pause she typed, not the end of a sentence.
                    val dots = text.substring(i, j)
                    if (dots.length >= 2 && dots.all { it == '.' }) {
                        endPiece(false)
                    } else {
                        var k = j
                        while (k < n && text[k] in CLOSERS) k++
                        val ends = k >= n || text[k].isWhitespace() || isCjk(text[k]) || c in "。！？"
                        endPiece(ends)
                    }
                    i = j
                }
                c in CLAUSE_MARKS -> { endPiece(false); i++ }
                c == '-' && (i == 0 || text[i - 1] == ' ') && (i + 1 >= n || text[i + 1] == ' ') -> { endPiece(false); i++ }
                else -> i++
            }
        }
        endPiece(true)
        return sentences
    }

    /**
     * The marks of each of [clauses] for [text]: for each clause, where its words end, in
     * order. A clause with no word of its own gets none.
     */
    fun plan(text: String, clauses: List<PiperClause>, sentences: List<IntArray>): List<List<Mark>> {
        val out = List(clauses.size) { ArrayList<Mark>() }
        if (clauses.isEmpty()) return out
        val textSentences = pieces(text)
        if (textSentences.size == sentences.size) {
            for (s in sentences.indices) {
                val inSentence = clauses.indices.filter { clauses[it].sentence == s }
                if (inSentence.isEmpty()) continue
                val textPieces = textSentences[s]
                val raw = PiperClauses.rawPieces(sentences[s]).size
                if (raw == textPieces.size) {
                    // One piece of text to each piece of her voice: each clause gets its own words.
                    for (ci in inSentence) {
                        val c = clauses[ci]
                        val ws = textPieces.subList(c.rawFrom, c.rawUntil).flatMap { it.words }
                        out[ci] += spread(ws)
                    }
                } else {
                    spreadOver(textPieces.flatMap { it.words }, inSentence, clauses, out)
                }
            }
        } else {
            spreadOver(textSentences.flatten().flatMap { it.words }, clauses.indices.toList(), clauses, out)
        }
        return out
    }

    /** [words] in one clause: each ends at its share of what there is to say in all of them. */
    private fun spread(words: List<Word>): List<Mark> {
        val total = words.sumOf { it.weight }.toFloat()
        var sum = 0
        return words.mapIndexed { i, w ->
            sum += w.weight
            Mark(if (i == words.size - 1) 1f else sum / total, w.end)
        }
    }

    /** [words] spread over the clauses [indices] by the same weights against their phoneme counts. */
    private fun spreadOver(words: List<Word>, indices: List<Int>, clauses: List<PiperClause>, out: List<MutableList<Mark>>) {
        if (words.isEmpty() || indices.isEmpty()) return
        val totalW = words.sumOf { it.weight }.toFloat()
        val sizes = indices.map { clauses[it].codepoints.size.coerceAtLeast(1) }
        val totalC = sizes.sum().toFloat()
        val bounds = FloatArray(sizes.size)
        var acc = 0
        for (k in sizes.indices) { acc += sizes[k]; bounds[k] = acc / totalC }
        var sum = 0
        for ((i, w) in words.withIndex()) {
            sum += w.weight
            val f = if (i == words.size - 1) 1f else sum / totalW
            var k = 0
            while (k < bounds.size - 1 && f > bounds[k] + 1e-6f) k++
            val from = if (k == 0) 0f else bounds[k - 1]
            val share = ((f - from) / (bounds[k] - from)).coerceIn(0f, 1f)
            out[indices[k]] += Mark(if (i == words.size - 1) 1f else share, w.end)
        }
        // Each clause's last mark ends where its voice ends, when a word ended near it.
        for (ci in indices) {
            val m = out[ci]
            if (m.isNotEmpty() && m.last().share > 0.85f) m[m.size - 1] = Mark(1f, m.last().charEnd)
        }
    }

    /**
     * [marks] placed in a clause's [samples] at [rate]: across the voiced part, the end of
     * a clause's last word where its voice ends, and every other estimate moved to the
     * quietest moment within [SNAP_SECONDS].
     */
    fun place(marks: List<Mark>, samples: FloatArray, rate: Int): List<Placed> {
        if (marks.isEmpty() || samples.isEmpty()) return emptyList()
        val frame = max(1, (rate * FRAME_SECONDS).toInt())
        val levels = FloatArray((samples.size + frame - 1) / frame) { f ->
            var s = 0.0
            val a = f * frame
            val b = min(samples.size, a + frame)
            for (i in a until b) s += samples[i].toDouble() * samples[i]
            sqrt(s / (b - a)).toFloat()
        }
        val peak = levels.maxOrNull() ?: 0f
        val floor = peak * VOICED_SHARE
        val firstVoiced = levels.indexOfFirst { it > floor }.takeIf { it >= 0 } ?: 0
        val lastVoiced = levels.indexOfLast { it > floor }.takeIf { it >= 0 } ?: (levels.size - 1)
        val v0 = firstVoiced * frame
        val v1 = min(samples.size, (lastVoiced + 1) * frame)
        val reach = (rate * SNAP_SECONDS / frame).toInt()
        val out = ArrayList<Placed>(marks.size)
        var last = v0
        for (m in marks) {
            var at = if (m.share >= 1f) v1 else v0 + ((v1 - v0) * m.share).toInt()
            if (m.share < 1f && peak > 0f) {
                val f0 = at / frame
                var best = f0.coerceIn(0, levels.size - 1)
                for (f in max(0, f0 - reach)..min(levels.size - 1, f0 + reach)) {
                    if (levels[f] < levels[best]) best = f
                }
                if (levels[best] < levels[f0.coerceIn(0, levels.size - 1)] * DIP_SHARE) at = best * frame + frame / 2
            }
            at = at.coerceIn(last, v1)
            out += Placed(at, m.charEnd)
            last = at
        }
        return out
    }

    /** The length of the frames a clause's level is read in. */
    const val FRAME_SECONDS = 0.005f

    /** How far an estimate may move to the quietest moment. */
    const val SNAP_SECONDS = 0.03f

    /** A moment counts as voiced above this share of the clause's loudest. */
    const val VOICED_SHARE = 0.01f

    /** A dip must be at most this share of the level at the estimate to be moved to. */
    const val DIP_SHARE = 0.7f

    private fun weight(text: String, from: Int, until: Int): Int {
        var w = 0
        for (i in from until until) {
            val c = text[i]
            w += when {
                c.isDigit() -> 3
                Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN -> 2
                c.isLetter() -> 1
                else -> 0
            }
        }
        return w.coerceAtLeast(1)
    }

    private fun isLatin(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in 'À'..'ɏ'

    private fun isCjk(c: Char): Boolean {
        val script = Character.UnicodeScript.of(c.code)
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA ||
            script == Character.UnicodeScript.KATAKANA || c == 'ー'
    }
}
