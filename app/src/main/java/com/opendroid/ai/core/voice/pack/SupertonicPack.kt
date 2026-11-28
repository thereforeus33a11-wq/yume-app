package com.opendroid.ai.core.voice.pack

import java.io.File
import java.security.MessageDigest

/**
 * Her optional expressive voice pack (1.0.26): Supertonic 3 (Supertone, model under OpenRAIL-M, code MIT), int8 for
 * sherpa-onnx, Japanese and English with simple expression tags. Not in the APK: it comes down only when he taps to get
 * it ([SupertonicPackStore]), each file checked against the SHA-256 pinned here, and it can be deleted whole. Her own
 * voice stays her voice whenever the pack is missing, switched off or fails; the phone's voice never speaks for her.
 *
 * The presets that ship with the model are replaced by her own style ([HerSupertonicStyle], in the APK): a style
 * picked from the presets to come near her, with pitch, pace and level set from the analysis of the clips he gave.
 * Supertonic's public release has no way to take a voice from a recording (no style encoder is published), so the
 * clips steer it; they are not cloned.
 */
object SupertonicPack {

    /** The pack's folder under the app's no-backup storage. */
    const val DIRECTORY = "supertonic_pack"

    /** One file of the pack, from the release mirror pinned at one revision. */
    data class Part(val name: String, val size: Long, val sha256: String) {
        val url: String get() = "$BASE/$name"
    }

    /** The Hugging Face mirror of sherpa-onnx's own release archive, pinned at its revision (same bytes as the archive). */
    const val BASE = "https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11/resolve/cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4"

    val PARTS: List<Part> = listOf(
        Part("duration_predictor.int8.onnx", 3_700_147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
        Part("text_encoder.int8.onnx", 36_416_150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
        Part("vector_estimator.int8.onnx", 78_400_833, "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd"),
        Part("vocoder.int8.onnx", 25_991_073, "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152"),
        Part("tts.json", 8_253, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
        Part("unicode_indexer.bin", 262_144, "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30"),
        Part("LICENSE", 1_070, "0dfe0d0ba84416fe3879d9a34f4909d8d0137c78d1e95834177b0414ac096fa2"),
    )

    /** What the whole pack weighs. */
    val TOTAL_BYTES: Long = PARTS.sumOf { it.size }

    /** True when [part] is in [root] at its size (its hash was checked when it was put there). */
    fun isInstalled(root: File, part: Part): Boolean = File(root, part.name).let { it.isFile && it.length() == part.size }

    fun ready(root: File): Boolean = PARTS.all { isInstalled(root, it) }

    fun sha256(file: File, keepGoing: () -> Boolean = { true }): String? {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                if (!keepGoing()) return null
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ── Reading a line ────────────────────────────────────────────────────────────────

    /** The language a piece of her line is said in: Japanese where it has Japanese script, else English. */
    fun languageOf(text: String): String =
        if (text.any { isJapanese(it) }) "ja" else "en"

    private fun isJapanese(c: Char): Boolean {
        val b = Character.UnicodeBlock.of(c)
        return b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA ||
            b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS || b == Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS ||
            b == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS && c in '\uFF66'..'\uFF9F'
    }

    private val LAUGH_END = Regex("""(?i)(?:\s|^)(?:a?ha(?:ha)+|he(?:he)+|hihi+|ww+|kusa)[\s.!?~]*$""")
    private val SIGH_START = Regex("""(?i)^\s*(?:haa+|hah+\.\.\.|ha+\.\.\.|sigh|はぁ+|はあ+)(?=[\s.,…]|$)[\s.,…]*""")

    /**
     * Her line for Supertonic, with the laugh and the sigh she typed made into its expression tags where they stand
     * (a laugh at the end, a sigh at the start: the places the tags are taken; repeated, as they are taken more often
     * that way). Her words are kept; only a typed laugh or sigh becomes the sound of one.
     */
    fun tagged(text: String): String {
        var t = text
        LAUGH_END.find(t)?.let { m -> t = t.substring(0, m.range.first).trimEnd() + " <laugh> <laugh> <laugh>" }
        SIGH_START.find(t)?.let { m -> if (m.range.first == 0 && m.value.isNotBlank()) t = "<sigh> <sigh> " + t.substring(m.range.last + 1).trimStart() }
        return t.trim()
    }

    private val LEADING_TAGS = Regex("""^(?:<sigh>\s*)+""")
    private val TRAILING_TAGS = Regex("""(?:\s*<laugh>)+$""")

    /**
     * Her line with its words said the way she says English (her accent: each English word as katakana, through her
     * own voice's [convert], with her sentence-end lift), the expression tags left as they are. Japanese passes
     * through [convert] untouched, so the whole line is then said as Japanese.
     */
    fun accented(tagged: String, convert: (String) -> String): String {
        val lead = LEADING_TAGS.find(tagged)?.value.orEmpty()
        val rest = tagged.substring(lead.length)
        val trail = TRAILING_TAGS.find(rest)?.value.orEmpty()
        val words = rest.substring(0, rest.length - trail.length)
        // Spaces between katakana words are read by the model as noise in Japanese: they go.
        return (lead + convert(words).replace(" ", "") + trail).trim()
    }

    /** A piece of text as the codepoints her live track carries, and back ([com.opendroid.ai.core.voice.own.VoiceParts]). */
    fun codepoints(text: String): IntArray = text.codePoints().toArray()
    fun text(codepoints: IntArray): String = String(codepoints, 0, codepoints.size)

    /** [line] into sentences, as codepoints: ends at . ! ? and their Japanese forms, each sentence kept with its mark. */
    fun sentences(line: String): List<IntArray> {
        val out = ArrayList<IntArray>()
        val sb = StringBuilder()
        for (c in line) {
            sb.append(c)
            if (c in ".!?。！？") {
                sb.toString().trim().takeIf { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }?.let { out += codepoints(it) }
                sb.setLength(0)
            }
        }
        sb.toString().trim().takeIf { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }?.let { out += codepoints(it) }
        return out
    }
}
