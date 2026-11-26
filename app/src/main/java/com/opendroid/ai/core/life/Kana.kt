package com.opendroid.ai.core.life

import com.opendroid.ai.core.voice.own.Romaji

/**
 * A name written in Latin letters, written in kana as it sounds: "Ren" as れん and レン,
 * "Mizuno" as みずの and ミズノ. Used by [OutgoingGuard] so that his name does not leave
 * the phone in Japanese script either. A part that is not romaji (it has a letter Japanese
 * does not use this way) has no kana form.
 *
 * Read with the app's one romaji table, the one her voice reads with ([Romaji]), and what
 * a name needs beside it: the Kunrei and Nihon-shiki spellings (sya, tya, zya; ti, di, du
 * read as ち, ぢ, づ as well as ティ, ディ, ドゥ), long vowels written with a macron or a
 * circumflex, an h after o that opens no syllable (Ohno, Satoh) as a long o, and l read as r.
 */
internal object Kana {

    private val SMALL = mapOf("a" to "ゃ", "u" to "ゅ", "o" to "ょ")

    /** The y sounds in Kunrei and Nihon-shiki spelling, and cy, which her voice does not read. */
    private val NAME_READINGS: Map<String, String> = buildMap {
        for ((written, stem) in listOf("sy" to "し", "ty" to "ち", "cy" to "ち", "zy" to "じ")) {
            SMALL.forEach { (vowel, kana) -> put(written + vowel, stem + kana) }
        }
    }

    /** Where Kunrei and Nihon-shiki read a syllable otherwise than a loanword does. */
    private val KUNREI: Map<String, String> = mapOf("ti" to "ち", "di" to "ぢ", "du" to "づ", "wo" to "お")

    private val AS_LOANWORD = Romaji.with(NAME_READINGS)
    private val AS_KUNREI = Romaji.with(NAME_READINGS + KUNREI)

    private val LONG = mapOf('ā' to "aa", 'ī' to "ii", 'ū' to "uu", 'ē' to "ee", 'ō' to "ou", 'â' to "aa", 'î' to "ii", 'û' to "uu", 'ê' to "ee", 'ô' to "ou")

    // Ohno, Satoh: an h after o that opens no syllable lengthens the o.
    private val OH_LONG = Regex("""oh(?![aiueoy])""")

    // An apostrophe parts n from what follows (Shin'ichi); anywhere else it is only left out.
    private val STRAY_APOSTROPHE = Regex("""(?<!n)'""")

    /** [part] spelled the way the table reads it, or null when it holds what no romaji does. */
    private fun spelled(part: String): String? {
        val text = buildString { part.lowercase().forEach { append(LONG[it] ?: it.toString()) } }
        if (text.isEmpty() || text.any { it !in 'a'..'z' && it != '\'' }) return null
        return text.replace('l', 'r').replace(OH_LONG, "oo").replace(STRAY_APOSTROPHE, "")
    }

    /** [part] in hiragana: as a loanword reads it, then as Kunrei does where that differs. Empty when it is not romaji. */
    fun hiragana(part: String): List<String> {
        val text = spelled(part) ?: return emptyList()
        return listOfNotNull(Romaji.toHiragana(text, AS_LOANWORD), Romaji.toHiragana(text, AS_KUNREI)).distinct()
    }

    private val LONG_O = Regex("""([オコソトノホモヨロゴゾドボポョォ])[ウオ]""")
    private val LONG_U = Regex("""([ウクスツヌフムユルグズヅブプュゥ])ウ""")

    /** The kana forms of [part]: hiragana, katakana, and katakana with a long vowel written ー. Two characters at least. */
    fun of(part: String): List<String> =
        hiragana(part).flatMap { hira ->
            val kata = Romaji.katakana(hira)
            listOf(hira, kata, LONG_U.replace(LONG_O.replace(kata, "$1ー"), "$1ー"))
        }.distinct().filter { it.length >= 2 }
}
