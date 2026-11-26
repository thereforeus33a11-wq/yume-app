package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras
import com.opendroid.ai.data.models.LLMConfig
import kotlin.random.Random

/**
 * The ears probe (ALIVE 2.2's `EarsProbe`, beside [com.opendroid.ai.core.life.eyes.SightProbe]):
 * the phone makes a short clip in her own voice saying a number it picked at random, sends it
 * as an `input_audio` part to a model, in WAV, FLAC and Ogg Opus, and asks which number it
 * heard. A model that names the number heard the clip. It is asked whether or not Venice's
 * list says the model takes sound: the list can leave it out of one that hears (D39, MiMo).
 *
 * Only what came of it is kept ([Record]): the result, the format, the status Venice answered
 * with, the clip's size and how long the answer took. The clip is made in memory and its bytes
 * are zeroed once sent; the number and the answer are judged and let go (I6, I8). The clip
 * holds nothing of his and nothing she said: it is her voice reading a number.
 */
object EarsProbe {

    /** The formats the clip goes in, with the names `input_audio.format` is given for each, the first tried first. */
    enum class Format(val label: String, val names: List<String>) {
        WAV("WAV", listOf("wav")),
        FLAC("FLAC", listOf("flac")),

        /** Ogg Opus: "ogg" first; where that name is turned down, "opus". */
        OGG_OPUS("Ogg Opus", listOf("ogg", "opus"))
    }

    /** What a probe found. */
    enum class Result(val words: String) {
        HEARD("heard the number right"),
        MISHEARD("answered, but not with the number in the clip"),
        REFUSED("turned the clip down"),
        FAILED("could not be asked (no answer, or an error that says nothing about sound)"),
        NO_CLIP("was not sent a clip: the phone could not make one in this format")
    }

    /** A voice of hers made for one probe: a line said into memory at 16 kHz (null where she cannot say it), then let go. */
    interface Voice {
        fun say(line: String): FloatArray?

        fun close()
    }

    /** The system line of a probe. */
    const val SYSTEM = "You answer questions about test sound clips in a few plain words."

    /** The one question a probe asks, beside the clip. */
    const val QUESTION =
        "This is a test clip: a voice says a number in Japanese. Which number is it? Answer with the digits only."

    /** Room for the digits, and a little more. */
    const val MAX_TOKENS = 20

    /** The numbers a probe picks from: two digits, so a guess is right one time in 79. */
    val NUMBERS = 21..99

    fun pick(random: Random): Int = random.nextInt(NUMBERS.first, NUMBERS.last + 1)

    private val KANA_DIGITS = listOf("", "いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう")

    /** [n] (1 to 99) read in kana, the way her voice says it: 47 is よんじゅうなな. */
    fun kana(n: Int): String {
        require(n in 1..99)
        val tens = n / 10
        val ones = n % 10
        val tensPart = when (tens) {
            0 -> ""
            1 -> "じゅう"
            else -> KANA_DIGITS[tens] + "じゅう"
        }
        return tensPart + KANA_DIGITS[ones]
    }

    /** What her voice says in the clip: "the number is [n]". */
    fun line(n: Int): String = "ばんごうは、${kana(n)}、です。"

    // ── Reading the answer ───────────────────────────────────────────────────────────

    private val DIGITS = Regex("""[0-9０-９]+""")
    private val KANJI = Regex("""[一二三四五六七八九十]+""")
    private const val KANJI_DIGITS = "〇一二三四五六七八九"
    // Two-kana readings before the one-kana ones they start with, so しち is not read as し.
    private val KANA_DIGIT = "(いち|しち|きゅう|さん|よん|ろく|なな|はち|に|し|ご|く)"
    private val KANA_NUMBER = Regex("${KANA_DIGIT}?じゅう${KANA_DIGIT}?|$KANA_DIGIT")
    private val KANA_VALUE = mapOf(
        "いち" to 1, "に" to 2, "さん" to 3, "よん" to 4, "し" to 4, "ご" to 5, "ろく" to 6,
        "なな" to 7, "しち" to 7, "はち" to 8, "きゅう" to 9, "く" to 9
    )
    private val ENGLISH_ONES = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9
    )
    private val ENGLISH_TEENS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19
    )
    private val ENGLISH_TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fourty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70,
        "eighty" to 80, "ninety" to 90
    )
    private val ENGLISH = Regex(
        """\b(${ENGLISH_TENS.keys.joinToString("|")})(?:[\s-]+(${ENGLISH_ONES.keys.joinToString("|")}))?\b|""" +
            """\b(${(ENGLISH_TEENS.keys + ENGLISH_ONES.keys).joinToString("|")})\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * The number an answer names: the first written in digits (ASCII or full-width), else in
     * kanji, else in kana (hiragana or katakana), else in English words; null where it names
     * none. Reasoning written inline comes off first.
     */
    fun heardNumber(answer: String): Int? {
        val text = OpenAiCompatExtras.stripReasoning(answer)
        DIGITS.find(text)?.let { found ->
            val ascii = found.value.map { c -> if (c in '０'..'９') '0' + (c - '０') else c }.joinToString("")
            return ascii.takeLast(9).toIntOrNull()
        }
        KANJI.find(text)?.let { found -> kanjiValue(found.value)?.let { return it } }
        val hiragana = text.map { c -> if (c in 'ァ'..'ヶ') c - 0x60 else c }.joinToString("")
        KANA_NUMBER.find(hiragana)?.let { found -> kanaValue(found)?.let { return it } }
        ENGLISH.find(text)?.let { found ->
            val tens = found.groupValues[1].lowercase()
            if (tens.isNotEmpty()) return ENGLISH_TENS.getValue(tens) + (ENGLISH_ONES[found.groupValues[2].lowercase()] ?: 0)
            val single = found.groupValues[3].lowercase()
            return ENGLISH_TEENS[single] ?: ENGLISH_ONES[single]
        }
        return null
    }

    /** A kanji numeral up to 99 (四十七, 十五, 二十, 七); null for anything else. */
    internal fun kanjiValue(text: String): Int? {
        val ten = text.indexOf('十')
        if (ten < 0) return if (text.length == 1) KANJI_DIGITS.indexOf(text[0]).takeIf { it > 0 } else null
        if (text.count { it == '十' } > 1 || ten > 1 || text.length - ten > 2) return null
        val tens = if (ten == 0) 1 else KANJI_DIGITS.indexOf(text[0]).takeIf { it > 0 } ?: return null
        val ones = if (ten == text.length - 1) 0 else KANJI_DIGITS.indexOf(text[ten + 1]).takeIf { it > 0 } ?: return null
        return tens * 10 + ones
    }

    private fun kanaValue(found: MatchResult): Int? {
        if (!found.value.contains("じゅう")) return KANA_VALUE[found.groupValues[3]]
        val tens = found.groupValues[1].let { if (it.isEmpty()) 1 else KANA_VALUE[it] ?: return null }
        val ones = found.groupValues[2].let { if (it.isEmpty()) 0 else KANA_VALUE[it] ?: return null }
        return tens * 10 + ones
    }

    /** What an answer says of the model that was sent a clip of [said]. */
    fun judge(answer: String, said: Int): Result = if (heardNumber(answer) == said) Result.HEARD else Result.MISHEARD

    /** Words of an error that is about the sound: "unsupported" or "format" alone can be about any option. */
    private val ABOUT_THE_SOUND = Regex("""(?i)audio|sound|\bwav\b|\bflac\b|\bogg\b|\bopus\b|modalit""")

    /**
     * What an error answer says of the model: it turned the clip down where the request was
     * refused (400, 415, 422) with words about the sound; anything else says nothing of its ears.
     */
    fun judgeFailure(code: Int?, text: String): Result =
        if (code in setOf(400, 415, 422) && ABOUT_THE_SOUND.containsMatchIn(text)) Result.REFUSED else Result.FAILED

    // ── The clip ────────────────────────────────────────────────────────────────────

    /** Samples (-1..1) as 16-bit PCM. */
    fun pcm16(samples: FloatArray): ShortArray =
        ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort() }

    /**
     * [samples] (16 kHz, mono) as the bytes of a file in [format]: WAV ([HeardClip]), FLAC
     * ([FlacClip]), or Ogg Opus from [ogg] (the phone's encoder, [OpusClip]). Null where that
     * encoder could not make one. The 16-bit copy made on the way is zeroed.
     */
    fun clip(samples: FloatArray, format: Format, ogg: (ShortArray) -> ByteArray?): ByteArray? = when (format) {
        Format.WAV -> HeardClip.wavBytes(samples)
        Format.FLAC -> pcm16(samples).let { pcm -> try { FlacClip.encode(pcm, HeardClip.SAMPLE_RATE) } finally { pcm.fill(0) } }
        Format.OGG_OPUS -> pcm16(samples).let { pcm -> try { ogg(pcm) } finally { pcm.fill(0) } }
    }

    // ── What is kept ────────────────────────────────────────────────────────────────

    /**
     * One probe's finding: of which model and format, what it found, when, the name the format
     * went under, the status Venice answered with, the clip's size and length, how long the
     * whole answer and its first word took, the prompt tokens Venice counted for it (how the
     * clip's sound is billed, D39), and whether Venice's list named the model as taking sound
     * then ([listedHears]; null where that was not known). Numbers and names only.
     */
    data class Record(
        val model: String,
        val format: Format,
        val result: Result,
        val atMillis: Long,
        val formatName: String,
        val code: Int?,
        val clipBytes: Int,
        val roundTripMillis: Long?,
        val firstTokenMillis: Long?,
        val clipMillis: Long? = null,
        val promptTokens: Int? = null,
        val listedHears: Boolean? = null
    )

    /** The key a finding is kept under in [LLMConfig.earsProbes]. */
    fun key(model: String, format: Format): String = model.trim().lowercase() + "|" + format.name

    fun encode(record: Record): String = listOf(
        record.result.name,
        record.atMillis.toString(),
        record.formatName,
        record.code?.toString().orEmpty(),
        record.clipBytes.toString(),
        record.roundTripMillis?.toString().orEmpty(),
        record.firstTokenMillis?.toString().orEmpty(),
        record.clipMillis?.toString().orEmpty(),
        record.promptTokens?.toString().orEmpty(),
        when (record.listedHears) {
            true -> "1"
            false -> "0"
            null -> ""
        }
    ).joinToString(";")

    /** [encode] read back for [model] and [format]; null for anything else. */
    fun decode(model: String, format: Format, text: String): Record? {
        val parts = text.split(';')
        if (parts.size < 7) return null
        val result = Result.entries.firstOrNull { it.name == parts[0] } ?: return null
        val at = parts[1].toLongOrNull() ?: return null
        if (parts[2] !in format.names) return null
        return Record(
            model = model.trim().lowercase(),
            format = format,
            result = result,
            atMillis = at,
            formatName = parts[2],
            code = parts[3].toIntOrNull(),
            clipBytes = parts[4].toIntOrNull() ?: return null,
            roundTripMillis = parts[5].toLongOrNull(),
            firstTokenMillis = parts[6].toLongOrNull(),
            clipMillis = parts.getOrNull(7)?.toLongOrNull(),
            promptTokens = parts.getOrNull(8)?.toIntOrNull(),
            listedHears = when (parts.getOrNull(9)) {
                "1" -> true
                "0" -> false
                else -> null
            }
        )
    }

    /** The settings with [record] kept. */
    fun withRecord(config: LLMConfig, record: Record): LLMConfig =
        config.copy(earsProbes = config.earsProbes + (key(record.model, record.format) to encode(record)))

    /** Every finding kept, newest first. */
    fun recorded(config: LLMConfig): List<Record> = config.earsProbes.mapNotNull { (key, text) ->
        val model = key.substringBeforeLast('|')
        val format = Format.entries.firstOrNull { it.name == key.substringAfterLast('|') } ?: return@mapNotNull null
        decode(model, format, text)
    }.sortedByDescending { it.atMillis }

    /** Whether the probe found that [model] heard the clip in [format]. */
    fun heardIn(config: LLMConfig, model: String, format: Format): Boolean {
        val id = model.trim().lowercase()
        return recorded(config).any { it.model == id && it.format == format && it.result == Result.HEARD }
    }

    /** Whether the probe found that [model] hears: it named the number in at least one format. */
    fun hears(config: LLMConfig, model: String): Boolean? {
        val id = model.trim().lowercase()
        val mine = recorded(config).filter { it.model == id && it.result != Result.FAILED && it.result != Result.NO_CLIP }
        if (mine.isEmpty()) return null
        return mine.any { it.result == Result.HEARD }
    }
}
