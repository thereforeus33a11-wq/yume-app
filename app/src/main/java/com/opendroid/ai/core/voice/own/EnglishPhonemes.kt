package com.opendroid.ai.core.voice.own

import java.text.Normalizer

/** Which language a piece of her line is read in. */
enum class Lang(val code: String) { EN("en"), JA("ja") }

/**
 * How one Latin word of hers is read: in English as [ipa] (words separated by a space),
 * or in Japanese as [kana] for Open JTalk. [source] names the step of the table's
 * latin_word_route that knew the word (cmu, weak, override, ja_words, romaji, ...).
 */
data class WordReading(val route: Lang, val source: String, val ipa: String = "", val kana: String = "")

/**
 * Her English words to the phonemes her bilingual voice reads (IPA, one codepoint each),
 * from en_ipa_table.json and the CMU dictionary. A line-for-line port of the training
 * side's en_phonemize.py (EnglishWords), so the phone gives the voice the very phonemes
 * it learned her English from. It is held to that code by the parity fixture
 * (MixedPhonemesParityTest): every word of her lines, read here and there, must match.
 *
 * [pronunciations] is the CMU dictionary: a lowercase word to its first pronunciation
 * (ARPAbet), or null. Nothing here touches the network or a file.
 */
class EnglishPhonemes(
    private val table: EnglishTable,
    private val pronunciations: (String) -> List<String>?,
) {

    /** How one Latin word (letters, with ' inside) is read; [final]: it ends its sentence. */
    fun read(typed: String, final: Boolean = false): WordReading {
        val raw = HELD.replace(typed) { it.groupValues[1].repeat(table.heldKeep) }.trim('\'')
        val lower = raw.lowercase()
        if (lower.isEmpty()) return WordReading(Lang.EN, "empty")
        table.jaWords[lower]?.let { return WordReading(Lang.JA, "ja_words", kana = it) }
        // A word typed in capitals is said letter by letter when the table says so, or
        // when it is no word at all (NHK); a shouted word stays a word (NO, LINE).
        if (raw.length in 2..5 && raw.all { it in 'A'..'Z' }) {
            val known = heldVariants(lower).any { known(it) != null || it in table.weakForms }
            if (lower in table.capsAsLetters || !known) return WordReading(Lang.EN, "caps", ipa = lettersIpa(lower))
        }
        table.weakForms[lower]?.let { wf ->
            return WordReading(Lang.EN, "weak", ipa = if (final && wf.strong != null) wf.strong else wf.ipa)
        }
        table.overrides[lower]?.let { return WordReading(Lang.EN, "override", ipa = arpabetToIpa(it)) }
        for (v in heldVariants(lower)) {
            pronunciations(v)?.let { return WordReading(Lang.EN, "cmu", ipa = arpabetToIpa(it)) }
            if (v != lower) table.overrides[v]?.let { return WordReading(Lang.EN, "override", ipa = arpabetToIpa(it)) }
            if (v != lower) table.weakForms[v]?.let { return WordReading(Lang.EN, "weak", ipa = it.ipa) }
        }
        if ('\'' in lower) {
            val bare = lower.replace("'", "")
            table.overrides[bare]?.let { return WordReading(Lang.EN, "override", ipa = arpabetToIpa(it)) }
            pronunciations(bare)?.let { return WordReading(Lang.EN, "cmu", ipa = arpabetToIpa(it)) }
        }
        suffix(lower)?.let { return WordReading(Lang.EN, "suffix", ipa = arpabetToIpa(it)) }
        if ('\'' !in lower) Romaji.toHiragana(lower)?.let { return WordReading(Lang.JA, "romaji", kana = it) }
        compound(lower.replace("'", ""))?.let { return WordReading(Lang.EN, "compound", ipa = arpabetToIpa(it)) }
        if (lower.length == 1 && lower in table.letters) return WordReading(Lang.EN, "letter", ipa = lettersIpa(lower))
        return WordReading(Lang.JA, "loose", kana = Romaji.toKatakanaLoose(lower.replace("'", "")))
    }

    /**
     * ARPAbet (stress digits allowed, "_" a word break) to IPA in espeak's style: the
     * stress mark right before the stressed vowel. Throws on a phone the table lacks.
     */
    fun arpabetToIpa(phones: List<String>): String {
        val out = StringBuilder()
        for ((k, p) in phones.withIndex()) {
            if (p == "_") {
                out.append(' ')
                continue
            }
            val base = p.trimEnd('0', '1', '2')
            val stress = p.substring(base.length).ifEmpty { null }
            if (base in table.vowelsByStress || base in table.vowels) {
                var v = table.vowelsByStress[base]?.get(stress ?: "0")?.takeIf { it.isNotEmpty() }
                    ?: table.vowels[base] ?: throw IllegalArgumentException("no vowel for ARPAbet $p")
                val next = phones.getOrNull(k + 1)?.trimEnd('0', '1', '2') ?: ""
                if (base in table.rVowelBeforeVowel && (next in table.vowels || next in table.vowelsByStress)) {
                    // hurry HH ER1 IY0: the r is said before the next vowel (hˈɜːɹi), as espeak writes it.
                    v = table.rVowelBeforeVowel.getValue(base)[stress ?: "0"]
                        ?: throw IllegalArgumentException("no r-vowel for ARPAbet $p")
                }
                out.append(table.stressMarks[stress ?: ""] ?: "").append(v)
            } else {
                out.append(table.consonants[base] ?: throw IllegalArgumentException("unknown ARPAbet phone $p"))
            }
        }
        return out.toString()
    }

    /** A word's letter names as one word (DJ dˌiːdʒˈeɪ): every letter but the last loses its main stress. */
    fun lettersIpa(word: String): String {
        val ls = word.lowercase().map { it.toString() }.filter { it in table.letters }
        val phones = ArrayList<String>()
        for ((k, c) in ls.withIndex()) {
            var ps = table.letters.getValue(c)
            if (k < ls.size - 1) ps = ps.map { if (it.endsWith("1")) it.dropLast(1) + "2" else it }
            phones += ps
        }
        return arpabetToIpa(phones)
    }

    private fun known(w: String): List<String>? = table.overrides[w] ?: pronunciations(w)

    /** sooo -> [sooo, so, soo]: each run of 3 identical letters cut to 1, then to 2. */
    private fun heldVariants(w: String): List<String> {
        if (!TRIPLE.containsMatchIn(w)) return listOf(w)
        return listOf(w, TRIPLE.replace(w, "$1"), TRIPLE.replace(w, "$1$1"))
    }

    private fun lastPhone(phones: List<String>): String = phones.lastOrNull()?.trimEnd('0', '1', '2') ?: ""

    private fun suffix(w: String): List<String>? {
        for (rule in table.suffixRules) {
            val suf = rule.suffix
            if (!w.endsWith(suf) || w.length <= suf.length) continue
            for (b in rule.bases) {
                val cut = w.length - b.drop
                if (cut < table.minBaseLetters) continue
                if (b.double && !(cut >= 1 && w[cut - 1] == w[cut])) continue
                val phones = known(w.substring(0, cut) + b.append) ?: continue
                if (b.sibilant && lastPhone(phones) !in table.sibilants) continue
                return phones + suffixPhones(rule.add, phones)
            }
        }
        return null
    }

    private fun suffixPhones(add: String, base: List<String>): List<String> {
        val last = lastPhone(base)
        val v = table.voicing[add] ?: return EnglishTable.pyWords(add)
        val chosen = when {
            "after_sibilant" in v && last in table.sibilants -> v.getValue("after_sibilant")
            "after_t_d" in v && last in table.tOrD -> v.getValue("after_t_d")
            last in table.voiceless -> v.getValue("after_voiceless")
            else -> v.getValue("else")
        }
        return EnglishTable.pyWords(chosen)
    }

    private fun compound(w: String): List<String>? {
        for (i in (w.length - table.compoundMinPart) downTo table.compoundMinPart) {
            val left = known(w.substring(0, i)) ?: continue
            val right = known(w.substring(i)) ?: continue
            return left + right
        }
        return null
    }

    // -- numbers ----------------------------------------------------------------------------

    /** 0 up to the table's max, in English words (2026: two thousand twenty six). */
    fun spellInt(n: Long): List<String> {
        require(n >= 0 && n <= table.maxNumber) { "number out of range: $n" }
        if (n < 20) return listOf(table.ones[n.toInt()])
        if (n < 100) return listOf(table.tens[(n / 10).toInt()]) + if (n % 10 != 0L) listOf(table.ones[(n % 10).toInt()]) else emptyList()
        if (n < 1000) return listOf(table.ones[(n / 100).toInt()], table.hundred) + if (n % 100 != 0L) spellInt(n % 100) else emptyList()
        for ((value, name) in table.scales) {
            if (n >= value) return spellInt(n / value) + name + if (n % value != 0L) spellInt(n % value) else emptyList()
        }
        throw IllegalStateException("no scale for $n")
    }

    /** The cardinal's words as an ordinal: its last word changed (twenty one -> twenty first). */
    fun ordinal(words: List<String>): List<String> {
        var last = words.last()
        last = table.ordinalWords[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return words.dropLast(1) + last
    }

    /**
     * A number token (digits with , . : inside, an ordinal suffix, a currency sign before,
     * % after) to English words: ¥500 five hundred yen, 7:05 seven oh five, 1st first.
     */
    fun spellNumber(token: String): List<String> {
        var tok = Normalizer.normalize(token, Normalizer.Form.NFKC)
        var currency: String? = null
        for ((sym, word) in table.currencyBefore) {
            val s = Normalizer.normalize(sym, Normalizer.Form.NFKC)
            if (tok.startsWith(s)) {
                currency = word
                tok = tok.substring(s.length)
                break
            }
        }
        val percent = tok.endsWith("%")
        if (percent) tok = tok.dropLast(1)
        var suffix: String? = null
        for (suf in table.ordinalSuffixes) {
            if (tok.lowercase().endsWith(suf) && pyIsDigits(tok.dropLast(suf.length))) {
                suffix = suf
                tok = tok.dropLast(suf.length)
                break
            }
        }
        if (THOUSANDS.matches(tok)) tok = tok.replace(table.thousandsSeparator, "")
        var words: List<String> = when {
            TIME.matches(tok) -> {
                val (h, m) = tok.split(":")
                val minutes = m.toInt()
                spellInt(h.toLong()) + when {
                    minutes == 0 -> listOf(table.oClock)
                    minutes < 10 -> listOf(table.oh) + spellInt(minutes.toLong())
                    else -> spellInt(minutes.toLong())
                }
            }
            DECIMAL.matches(tok) -> {
                val (a, b) = tok.split(".")
                spellDigitsOrInt(a) + table.point + b.map { table.ones[it.digitToInt()] }
            }
            DIGITS.matches(tok) -> spellDigitsOrInt(tok).let { if (suffix != null) ordinal(it) else it }
            // Anything else made of digits and marks: digit by digit.
            else -> tok.filter { it.isDigit() }.map { table.ones[it.digitToInt()] }
        }
        if (percent) words = words + table.percent
        if (currency != null) {
            if (words == listOf("one")) currency = table.currencySingular[currency] ?: currency
            words = words + currency
        }
        return words
    }

    private fun spellDigitsOrInt(digits: String): List<String> {
        if (digits.length > 1 && digits.startsWith("0")) return digits.map { table.ones[it.digitToInt()] }
        // More digits than the largest number has: digit by digit (never overflows).
        if (digits.length > table.maxNumber.toString().length || digits.toLong() > table.maxNumber) {
            return digits.map { table.ones[it.digitToInt()] }
        }
        return spellInt(digits.toLong())
    }

    companion object {
        private val HELD = Regex("([A-Za-z])\\1{3,}")
        private val TRIPLE = Regex("([a-z])\\1\\1")
        private val THOUSANDS = Regex("[0-9]{1,3}(?:,[0-9]{3})+")
        private val TIME = Regex("[0-9]{1,2}:[0-9]{2}")
        private val DECIMAL = Regex("[0-9]+\\.[0-9]+")
        private val DIGITS = Regex("[0-9]+")

        /** Python's str.isdigit() for the ASCII digits a number token holds after NFKC. */
        private fun pyIsDigits(s: String): Boolean = s.isNotEmpty() && s.all { it in '0'..'9' }
    }
}
