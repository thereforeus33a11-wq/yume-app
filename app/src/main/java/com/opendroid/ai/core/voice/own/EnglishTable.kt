package com.opendroid.ai.core.voice.own

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.security.MessageDigest

/**
 * en_ipa_table.json, read: how her bilingual voice says English. It is the very file her
 * voice was trained with (voice/scripts/pod/en_ipa_table.json, shipped beside the voice
 * by make_own_voice.sh), so the phone and the training read every word alike. This class
 * only holds the table's data; [EnglishPhonemes] and [MixedPhonemes] apply it, each a
 * port of the training side's reference code (en_phonemize.py, mix_phonemize.py).
 *
 * Every map keeps the file's order, because some rules are tried in that order (the
 * currency signs, the suffix rules, the ordinal suffixes, the number scales).
 */
class EnglishTable private constructor(root: JsonObject, val sha256: String) {

    /** One weak form of a function word: [ipa] inside a sentence, [strong] where it ends one. */
    class WeakForm(val ipa: String, val strong: String?)

    /** One way to find a suffixed word's base: [drop] letters off, [append] on. */
    class SuffixBase(val drop: Int, val append: String, val double: Boolean, val sibilant: Boolean)

    class SuffixRule(val suffix: String, val bases: List<SuffixBase>, val add: String)

    val name: String = root.string("name")
    val version: Int = root["version"]!!.jsonPrimitive.int
    val cmudictSha256: String = root.obj("cmudict").string("sha256")

    val vowels: Map<String, String> = root.obj("vowels").strings()
    val vowelsByStress: Map<String, Map<String, String>> =
        root.obj("vowels_by_stress").mapValuesOrdered { it.jsonObject.strings() }
    val consonants: Map<String, String> = root.obj("consonants").strings()
    val rVowelBeforeVowel: Map<String, Map<String, String>> =
        root.obj("r_vowel_before_vowel").obj("vowels").mapValuesOrdered { it.jsonObject.strings() }
    val stressMarks: Map<String, String> = root.obj("stress_marks").strings()

    val weakForms: Map<String, WeakForm> = root.obj("weak_forms").obj("words").mapValuesOrdered {
        val o = it.jsonObject
        WeakForm(o.string("ipa"), (o["strong"] as? JsonPrimitive)?.content)
    }
    val overrides: Map<String, List<String>> =
        root.obj("word_overrides").obj("words").mapValuesOrdered { pyWords(it.jsonPrimitive.content) }
    val capsAsLetters: Set<String> = root.obj("caps_as_letters").array("words").stringSet()
    val letters: Map<String, List<String>> = root.obj("letters").mapValuesOrdered { pyWords(it.jsonPrimitive.content) }
    val jaWords: Map<String, String> = root.obj("ja_words").obj("words").strings()

    val suffixRules: List<SuffixRule> = root.obj("suffixes").array("rules").map { r ->
        val o = r.jsonObject
        SuffixRule(
            suffix = o.string("suffix"),
            bases = o.array("bases").map { b ->
                val bo = b.jsonObject
                SuffixBase(
                    drop = bo["drop"]!!.jsonPrimitive.int,
                    append = (bo["append"] as? JsonPrimitive)?.content ?: "",
                    double = (bo["double"] as? JsonPrimitive)?.booleanOrNull == true,
                    sibilant = (bo["sibilant"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            },
            add = o.string("add"),
        )
    }
    val voicing: Map<String, Map<String, String>> =
        root.obj("suffixes").obj("voicing").mapValuesOrdered { it.jsonObject.strings() }
    val sibilants: Set<String> = root.obj("suffixes").array("sibilants").stringSet()
    val voiceless: Set<String> = root.obj("suffixes").array("voiceless").stringSet()
    val tOrD: Set<String> = root.obj("suffixes").array("t_d").stringSet()
    val minBaseLetters: Int = root.obj("suffixes")["min_base_letters"]!!.jsonPrimitive.int
    val compoundMinPart: Int = root.obj("compound")["min_part"]!!.jsonPrimitive.int
    val heldKeep: Int = root.obj("held_letter")["keep"]!!.jsonPrimitive.int

    // Numbers.
    private val numbers = root.obj("numbers")
    val ones: List<String> = numbers.array("ones").map { it.jsonPrimitive.content }
    val tens: List<String> = numbers.array("tens").map { it.jsonPrimitive.content }
    val hundred: String = numbers.string("hundred")
    val scales: List<Pair<Long, String>> = numbers.array("scales").map {
        val pair = it.jsonArray
        pair[0].jsonPrimitive.long to pair[1].jsonPrimitive.content
    }
    val maxNumber: Long = numbers["max"]!!.jsonPrimitive.long
    val ordinalWords: Map<String, String> = numbers.obj("ordinal_words").strings()
    val ordinalSuffixes: List<String> = numbers.array("ordinal_suffixes").map { it.jsonPrimitive.content }
    val point: String = numbers.string("point")
    val oClock: String = numbers.string("o_clock")
    val oh: String = numbers.string("oh")
    val percent: String = numbers.string("percent")
    val thousandsSeparator: String = numbers.string("thousands_separator")
    val currencyBefore: Map<String, String> = numbers.obj("currency_before").strings()
    val currencySingular: Map<String, String> = numbers.obj("currency_singular").strings()
    val timeWords: Map<String, List<String>> = numbers.obj("time_words").mapValuesOrdered { pyWords(it.jsonPrimitive.content) }

    /** Symbols said as a word next to English (& and, + plus, @ at, = equals). */
    val symbolWords: Map<String, String> = root.obj("symbols").obj("words").strings()

    // Cutting a line into sentences and segments.
    private val segmentation = root.obj("segmentation")
    val abbreviations: Set<String> = segmentation.array("abbreviations").stringSet()
    val jaEdgePunct: Set<Char> = segmentation.string("ja_edge_punct").toSet()
    val spaceCodepoints: Set<Int> = segmentation.array("space_codepoints").map { it.jsonPrimitive.int }.toSet()
    val clausePunct: Set<String> = segmentation.array("clause_punct").stringSet()
    val terminalPunct: Map<String, String> = segmentation.obj("terminal_punct").strings()

    // Joining the pieces.
    private val boundaries = root.obj("boundaries")
    val wordSeparator: String = boundaries.string("word")
    val clauseMark: String = boundaries.string("clause")
    val afterClause: String = boundaries.string("after_clause")
    val switchMark: String = boundaries.string("switch")
    val sentenceEndDefault: String = boundaries.string("sentence_end_default")

    /**
     * Every codepoint an English reading of this table can give the voice: the same list
     * make_own_voice.sh checks against a voice's tokens before it marks the voice as
     * reading English this way. Japanese pieces give Open JTalk's phonemes, which every
     * voice of hers has.
     */
    fun symbols(): Set<Int> {
        val texts = ArrayList<String>()
        texts += vowels.values
        texts += consonants.values
        texts += stressMarks.values
        vowelsByStress.values.forEach { texts += it.values }
        rVowelBeforeVowel.values.forEach { texts += it.values }
        weakForms.values.forEach { w -> texts += w.ipa; w.strong?.let { texts += it } }
        texts += listOf(wordSeparator, clauseMark, afterClause, switchMark, sentenceEndDefault)
        texts += terminalPunct.values
        return texts.flatMap { it.codePoints().toArray().asList() }.toSet()
    }

    companion object {
        /** Reads the table from its file's bytes (UTF-8 JSON). Throws if it is not one. */
        fun parse(bytes: ByteArray): EnglishTable {
            val root = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
            return EnglishTable(root, sha256Hex(bytes))
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** Python's str.split(): pieces between runs of whitespace, none empty. */
        internal fun pyWords(s: String): List<String> = s.split(' ', '\t', '\n', '\r').filter { it.isNotEmpty() }

        private fun JsonObject.obj(key: String): JsonObject = this[key]!!.jsonObject
        private fun JsonObject.array(key: String): JsonArray = this[key]!!.jsonArray
        private fun JsonObject.string(key: String): String = this[key]!!.jsonPrimitive.content
        private fun JsonObject.strings(): Map<String, String> = mapValuesOrdered { it.jsonPrimitive.content }
        private fun JsonArray.stringSet(): Set<String> = mapTo(LinkedHashSet()) { it.jsonPrimitive.content }
        private fun <T> JsonObject.mapValuesOrdered(f: (kotlinx.serialization.json.JsonElement) -> T): Map<String, T> {
            val out = LinkedHashMap<String, T>(size * 2)
            for ((k, v) in this) out[k] = f(v)
            return out
        }
    }
}
