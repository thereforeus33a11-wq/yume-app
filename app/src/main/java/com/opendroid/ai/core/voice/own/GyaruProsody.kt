package com.opendroid.ai.core.voice.own

/**
 * Her sentence-final intonation, gyaru style (1.0.26), on the kana her voice reads ([LineReaders.katakana]).
 *
 * Two things a Tokyo gyaru does at the end of a sentence, and only those, so nothing she typed is changed in meaning:
 *  - the confirmation tails go up: じゃん, くない, でしょ, っしょ, じゃね end on a rise (read as a question by Open JTalk),
 *    the "right?" lift: "ii jan" is いいじゃん？
 *  - the softening tails are drawn out: ね, よね, よ, ねえ at the end of a statement get a long vowel (ねー), still falling.
 * A statement otherwise stays declarative and falls: confident, no up-talk on plain English. Her words are never added
 * or dropped; only the end mark or a long vowel changes.
 */
object GyaruProsody {

    private val RISING = Regex("(じゃん|くない|でしょ|っしょ|じゃね)([。！!]*)(?=\\s*$|\\s*[」』])")
    private val DRAWN = Regex("(よね|ねえ|ね|よ)([。]?)(?=\\s*$)")

    /** [kana] (one line, possibly several sentences) with her sentence ends shaped. */
    fun apply(kana: String): String {
        if (kana.isEmpty()) return kana
        return JapanesePhonemes.splitSentences(kana).joinToString("") { sentence(it) }
    }

    /** One sentence, its end shaped. */
    fun sentence(s: String): String {
        if (s.endsWith("？") || s.endsWith("?")) return s
        RISING.find(s)?.let { m -> return s.substring(0, m.range.first) + m.groupValues[1] + "？" }
        DRAWN.find(s)?.let { m ->
            if (m.groupValues[1].endsWith("ー")) return s
            return s.substring(0, m.range.first) + m.groupValues[1] + "ー" + m.groupValues[2]
        }
        return s
    }
}
