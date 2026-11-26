package com.opendroid.ai.core.voice.own

/**
 * Open JTalk full-context labels to the phonemes her phone voice was trained on: IPA
 * plus pitch-accent marks. A line-for-line port of Piper 1.8's `phonemize_japanese.py`
 * (piper1-gpl 46c3c71), so the phone gives the voice exactly what it learned from.
 * Tested against that module's own output.
 *
 * Prosody marks: ↑ accent rise, ↓ accent fall (the nucleus), # accent phrase boundary,
 * "," pause, "." end of a statement, "?" end of a question.
 */
object JapanesePhonemes {

    const val ACCENT_RISE = "↑"
    const val ACCENT_FALL = "↓"
    const val ACCENT_PHRASE_BOUNDARY = "#"
    const val PAUSE = ","
    const val DECLARATIVE_END = "."
    const val INTERROGATIVE_END = "?"

    private val PROSODY_SYMBOLS = setOf(
        ACCENT_RISE, ACCENT_FALL, ACCENT_PHRASE_BOUNDARY, PAUSE, DECLARATIVE_END, INTERROGATIVE_END
    )

    /** Open JTalk phone to IPA, as in Piper. Multi-symbol IPA becomes separate phonemes. */
    val OPENJTALK_TO_IPA: Map<String, String> = mapOf(
        "a" to "a", "i" to "i", "u" to "ɯ", "e" to "e", "o" to "o",
        "k" to "k", "ky" to "kʲ", "kw" to "kʷ",
        "g" to "ɡ", "gy" to "ɡʲ", "gw" to "ɡʷ",
        "s" to "s", "sh" to "ɕ", "z" to "z", "j" to "dʑ",
        "t" to "t", "ts" to "ts", "ty" to "tʲ", "ch" to "tɕ",
        "d" to "d", "dy" to "dʲ",
        "n" to "n", "ny" to "nʲ",
        "h" to "h", "hy" to "hʲ", "f" to "ɸ",
        "b" to "b", "by" to "bʲ", "p" to "p", "py" to "pʲ",
        "m" to "m", "my" to "mʲ",
        "y" to "j", "r" to "ɾ", "ry" to "ɾʲ", "w" to "w", "v" to "v",
        "N" to "ɴ", "cl" to "ʔ"
    )

    /** Open JTalk writes a devoiced vowel in capitals (desU). */
    private val DEVOICED_VOWELS = setOf("A", "I", "U", "E", "O")

    private val MORA_FINAL_PHONES = setOf("a", "i", "u", "e", "o", "A", "I", "U", "E", "O", "N", "cl")

    // Python's \s on text is Unicode whitespace; Java's is ASCII unless asked.
    private val SENTENCE_END = Regex("[。．！？!?]+[」』）】〉》”’\"')\\]\\p{IsWhite_Space}]*")

    private val CURRENT_PHONE = Regex("-(.*?)\\+")
    private val A1 = Regex("/A:([0-9\\-]+)\\+")
    private val A2 = Regex("\\+(\\d+)\\+")
    private val A3 = Regex("\\+(\\d+)/")
    private val F1 = Regex("/F:(\\d+)_")
    private val QUESTION = Regex("!(\\d+)_")
    private const val NO_FEATURE = -50

    /** Splits [text] into sentences, keeping each one's final punctuation (Piper's _split_sentences). */
    fun splitSentences(text: String): List<String> {
        val sentences = mutableListOf<String>()
        var start = 0
        for (match in SENTENCE_END.findAll(text)) {
            if (isDecimalPoint(text, match)) continue
            val sentence = text.substring(start, match.range.last + 1).pyStrip()
            if (sentence.isNotEmpty()) sentences += sentence
            start = match.range.last + 1
        }
        val tail = text.substring(start).pyStrip()
        if (tail.isNotEmpty()) sentences += tail
        return sentences
    }

    private fun isDecimalPoint(text: String, match: MatchResult): Boolean {
        if (match.value != ".") return false
        val before = if (match.range.first > 0) text[match.range.first - 1] else ' '
        val after = if (match.range.last + 1 < text.length) text[match.range.last + 1] else ' '
        return before.isDigit() && after.isDigit()
    }

    /**
     * One sentence's labels (as Open JTalk made them) to Open JTalk phones plus prosody
     * marks: Piper's `_phonemize_sentence` after its labels are made.
     */
    fun phonesFromLabels(labels: List<String>, dropDevoicedVowels: Boolean = true): List<String> {
        val phones = mutableListOf<String>()
        val n = labels.size
        for ((index, label) in labels.withIndex()) {
            var phone = CURRENT_PHONE.find(label)?.groupValues?.get(1) ?: continue
            if (dropDevoicedVowels && phone in DEVOICED_VOWELS) phone = phone.lowercase()

            if (phone == "sil") {
                // The leading one needs no symbol; the trailing one carries the intonation.
                if (index == n - 1) {
                    phones += if (numeric(QUESTION, label) == 1) INTERROGATIVE_END else DECLARATIVE_END
                }
                continue
            }
            if (phone == "pau") {
                phones += PAUSE
                continue
            }
            phones += phone
            if (index >= n - 1) continue

            val a1 = numeric(A1, label)
            val a2 = numeric(A2, label)
            val a3 = numeric(A3, label)
            val f1 = numeric(F1, label)
            val a2Next = numeric(A2, labels[index + 1])

            if (a3 == 1 && a2Next == 1 && phone in MORA_FINAL_PHONES) {
                phones += ACCENT_PHRASE_BOUNDARY
            } else if (a1 == 0 && a2Next == a2 + 1 && a2 != f1) {
                phones += ACCENT_FALL
            } else if (a2 == 1 && a2Next == 2) {
                phones += ACCENT_RISE
            }
        }
        return phones
    }

    /** Open JTalk phones and marks to the single-codepoint phonemes the voice reads. */
    fun ipa(phones: List<String>): List<String> {
        val out = mutableListOf<String>()
        for (phone in phones) {
            if (phone in PROSODY_SYMBOLS) {
                out += phone
                continue
            }
            val ipa = OPENJTALK_TO_IPA[phone] ?: continue
            var i = 0
            while (i < ipa.length) {
                val cp = ipa.codePointAt(i)
                out += String(Character.toChars(cp))
                i += Character.charCount(cp)
            }
        }
        return out
    }

    /**
     * [text] to one phoneme list per sentence, reading each sentence's labels with
     * [labelsOf] (Open JTalk on the phone). Sentences that come out empty are dropped,
     * as in Piper.
     */
    fun phonemize(text: String, labelsOf: (String) -> List<String>?): List<List<String>> =
        splitSentences(text).mapNotNull { sentence ->
            val labels = labelsOf(sentence) ?: return@mapNotNull null
            ipa(phonesFromLabels(labels)).takeIf { it.isNotEmpty() }
        }

    /**
     * [phonemize] for a line that is said in her voice or not at all: null when a sentence
     * with something to read in it gives nothing, because Open JTalk refused it or knows
     * none of it (another script: Cyrillic, Hangul), so that another voice says the line.
     * A sentence of punctuation alone that gives nothing is dropped, as in [phonemize].
     */
    fun phonemizeAll(text: String, labelsOf: (String) -> List<String>?): List<List<String>>? {
        val out = ArrayList<List<String>>()
        for (sentence in splitSentences(text)) {
            val phonemes = labelsOf(sentence)?.let { ipa(phonesFromLabels(it)) }.orEmpty()
            when {
                phonemes.isNotEmpty() -> out += phonemes
                sentence.any { it.isLetterOrDigit() } -> return null
            }
        }
        return out
    }

    private fun numeric(pattern: Regex, label: String): Int =
        pattern.find(label)?.groupValues?.get(1)?.toIntOrNull() ?: NO_FEATURE

    /** Python's str.strip(): Unicode whitespace at both ends. */
    private fun String.pyStrip(): String = trim { Character.isWhitespace(it) || Character.isSpaceChar(it) }
}
