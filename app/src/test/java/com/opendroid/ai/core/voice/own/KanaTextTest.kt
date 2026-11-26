package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Her typed line to Japanese her voice can read. The pronunciations below are the CMU
 * dictionary's own entries for these words.
 */
class KanaTextTest {

    private val cmu = mapOf(
        "smoke" to "S M OW1 K", "cigarette" to "S IH2 G ER0 EH1 T", "whatever" to "W AH2 T EH1 V ER0",
        "bitch" to "B IH1 CH", "money" to "M AH1 N IY0", "night" to "N AY1 T", "hot" to "HH AA1 T",
        "car" to "K AA1 R", "cute" to "K Y UW1 T", "drink" to "D R IH1 NG K", "street" to "S T R IY1 T",
        "camp" to "K AE1 M P", "cat" to "K AE1 T", "never" to "N EH1 V ER0", "go" to "G OW1",
        "home" to "HH OW1 M", "baka" to "B AA1 K AH0", "ne" to "N IY1", "dame" to "D EY1 M",
        "don't" to "D OW1 N T", "slow" to "S L OW1", "down" to "D AW1 N", "rate" to "R EY1 T",
        "nails" to "N EY1 L Z", "careful" to "K EH1 R F AH0 L", "singer" to "S IH1 NG ER0",
        "it's" to "IH1 T S", "that's" to "DH AE1 T S", "cats" to "K AE1 T S", "kids" to "K IH1 D Z",
        "friends" to "F R EH1 N D Z", "knights" to "N AY1 T S", "kusa" to "K UW1 Z AH0",
        "muri" to "M UH1 R IY0", "yoshi" to "Y OW1 SH IY0", "de" to "D IY1", "yo" to "Y OW1"
    ).mapValues { it.value.split(' ') }

    private val kana = KanaText { cmu[it] }

    @Test
    fun `english words take her accent`() {
        assertEquals("スモーク", kana.word("smoke"))
        assertEquals("シガレット", kana.word("cigarette"))
        assertEquals("ビッチ", kana.word("bitch"))
        assertEquals("マニー", kana.word("money"))
        assertEquals("ナイト", kana.word("night"))
        assertEquals("ホット", kana.word("hot"))
        assertEquals("カー", kana.word("car"))
        assertEquals("キュート", kana.word("cute"))
        assertEquals("ドリンク", kana.word("drink"))
        assertEquals("ストリート", kana.word("street"))
        assertEquals("キャンプ", kana.word("camp"))
        assertEquals("キャット", kana.word("cat"))
        assertEquals("ネバー", kana.word("never"))
        assertEquals("ゴー", kana.word("go"))
        assertEquals("ホーム", kana.word("home"))
        assertEquals("シンガー", kana.word("singer"))
    }

    @Test
    fun `her japanese words read as japanese even where the english dictionary has them`() {
        assertEquals("ばか", kana.word("baka"))
        assertEquals("ね", kana.word("ne"))
        assertEquals("だめ", kana.word("dame"))
        assertEquals("ちっ", kana.word("tch"))
        assertEquals("ねね", kana.word("nene"))
    }

    @Test
    fun `romaji outside the dictionary becomes hiragana`() {
        assertEquals("まじ", kana.word("maji"))
        assertEquals("うるせえ", kana.word("urusee"))
        assertEquals("やばい", kana.word("yabai"))
        assertEquals("きって", kana.word("kitte"))
        assertEquals("しゃっちょう", Romaji.toHiragana("shatchou"))
        assertEquals("こんにちは", Romaji.toHiragana("konnichiha"))
        assertEquals("せんぱい", Romaji.toHiragana("senpai"))
        assertEquals("きゃー", Romaji.toHiragana("kya-"))
    }

    @Test
    fun `strict romaji refuses what is not romaji`() {
        assertNull(Romaji.toHiragana("gunnar"))
        assertNull(Romaji.toHiragana("strzk"))
    }

    @Test
    fun `a name in neither reads as japanese would read its letters`() {
        assertEquals("グンナー", kana.word("gunnar"))
    }

    @Test
    fun `set phrases and capitals`() {
        assertEquals("オッケー", kana.word("ok"))
        assertEquals("ディーエム", kana.word("DM"))
    }

    @Test
    fun `a whole line keeps japanese, converts the rest, and turns punctuation japanese`() {
        assertEquals("ゴー ホーム。まじ？", kana.convert("go home. maji?"))
        assertEquals("ねえねえ、なに？スロー ダウン、", kana.convert("ねえねえ、なに？ slow down..."))
    }

    @Test
    fun `apostrophes inside a word go to the dictionary as typed`() {
        assertEquals("ドーント", kana.word("don't"))
    }

    @Test
    fun `cmu dictionary lines parse, variants skipped`() {
        assertEquals("smoke" to listOf("S", "M", "OW1", "K"), CmuDict.parseLine("smoke S M OW1 K"))
        assertNull(CmuDict.parseLine("read(2) R EH1 D"))
        assertEquals("abc" to listOf("EY1", "B"), CmuDict.parseLine("abc EY1 B # comment"))
    }

    @Test
    fun `t s and d z at the end of a syllable are one sound`() {
        assertEquals("イッツ", kana.word("it's"))
        assertEquals("ザッツ", kana.word("that's"))
        assertEquals("キャッツ", kana.word("cats"))
        assertEquals("キッズ", kana.word("kids"))
        assertEquals("フレンズ", kana.word("friends"))
        assertEquals("ナイツ", kana.word("knights"))
    }

    @Test
    fun `her japanese words that the english dictionary also lists read as japanese`() {
        assertEquals("くさ", kana.word("kusa"))
        assertEquals("むり", kana.word("muri"))
        assertEquals("よし", kana.word("yoshi"))
        assertEquals("で", kana.word("de"))
        assertEquals("よ", kana.word("yo"))
    }

    @Test
    fun `a decimal point and a thousands comma stay inside their number`() {
        assertEquals("23.5", kana.convert("23.5"))
        assertEquals("1,299", kana.convert("1,299"))
        // Next to a word they are punctuation as before.
        assertEquals("5。ゴー", kana.convert("5. go"))
        assertEquals("ゴー、5", kana.convert("go, 5"))
    }

    @Test
    fun `a curly apostrophe, an accent or full-width letters do not break a word`() {
        assertEquals("ドーント", kana.convert("don\u2019t"))
        assertEquals(kana.convert("cafe"), kana.convert("caf\u00e9"))
        assertEquals(kana.convert("cafe"), kana.convert("cafe\u0301"))
        assertEquals("オッケー", kana.convert("\uFF2F\uFF2B"))
        // Kana keep their voiced marks.
        assertEquals("がっこう、ゲーム", kana.convert("がっこう、ゲーム"))
        assertEquals("が", kana.convert("か\u3099"))
    }

    @Test
    fun `a letter held for ever is read as held`() {
        assertEquals("んー", kana.word("mmmmm"))
        assertEquals(kana.word("zzz"), kana.word("zzzzzzzzzzzz"))
    }
}
