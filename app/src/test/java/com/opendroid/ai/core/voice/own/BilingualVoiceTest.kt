package com.opendroid.ai.core.voice.own

import com.opendroid.ai.core.voice.own.MixedPhonemesParityTest.Companion.cases
import com.opendroid.ai.core.voice.own.MixedPhonemesParityTest.Companion.cmu
import com.opendroid.ai.core.voice.own.MixedPhonemesParityTest.Companion.labelsOf
import com.opendroid.ai.core.voice.own.MixedPhonemesParityTest.Companion.mixed
import com.opendroid.ai.core.voice.own.MixedPhonemesParityTest.Companion.string
import com.opendroid.ai.core.voice.own.MixedPhonemesParityTest.Companion.table
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Which way her own voice reads her English, by what its files say, and the guard on the
 * phonemes it is given. Her voice today (yume-20261118-f037defb1012) learned Japanese
 * phonemes only and must go on reading English as katakana, sounding exactly as it does;
 * only a voice packed as bilingual by make_own_voice.sh reads English as English.
 */
class BilingualVoiceTest {

    private val tableBytes = resource("own_voice/en_ipa_table.json")
    private val tokensTxt = resource("own_voice/mixed/tokens.txt").decodeToString()

    /**
     * A config.json shaped like her voice's today: Piper's fields, Japanese phonemes, and no
     * yume_english (the real one is not in the repository: it is part of her voice).
     */
    private val todaysConfig = """
        {"audio": {"sample_rate": 22050}, "espeak": {"voice": "ja"}, "phoneme_type": "japanese",
         "num_symbols": 256, "num_speakers": 1,
         "inference": {"noise_scale": 0.667, "length_scale": 1.0, "noise_w": 0.8},
         "phoneme_id_map": {"_": [0], "^": [1], "$": [2], " ": [3], "a": [14]},
         "speaker_id_map": {}, "hop_length": 256, "default_speaker_id": 0, "piper_version": "1.5.0"}
    """.trimIndent()

    /** The same config as make_own_voice.sh writes it with ENGLISH_TABLE set. */
    private fun bilingualConfig(sha: String = table.sha256, phonemes: String = "en_ipa_table") = """
        {"audio": {"sample_rate": 22050}, "phoneme_type": "japanese",
         "yume_english": {"phonemes": "$phonemes", "table": "${table.name}", "table_version": ${table.version},
                          "table_sha256": "$sha"}}
    """.trimIndent()

    @Test
    fun `her voice today reads English as katakana`() {
        val reading = BilingualVoice.choose(todaysConfig, tableBytes, tokensTxt)
        assertTrue(reading is BilingualVoice.Reading.Katakana)
        // Not a fault: the voice simply knows Japanese phonemes only.
        assertFalse((reading as BilingualVoice.Reading.Katakana).broken)
        // Whatever else is or is not beside it.
        assertTrue(BilingualVoice.choose(todaysConfig, null, null) is BilingualVoice.Reading.Katakana)
    }

    @Test
    fun `the voice on this machine, when there is one, reads as its files say`() {
        // OWN_VOICE_DIR=<opendroid/own_voice> checks the real voice (never committed).
        val dir = System.getenv("OWN_VOICE_DIR")?.let(::File)
        assumeTrue(dir != null && File(dir, "voice/config.json").exists())
        val config = File(dir, "voice/config.json").readText()
        val reading = BilingualVoice.choose(
            config, File(dir, "en_ipa_table.json").takeIf { it.exists() }?.readBytes(),
            File(dir, "voice/tokens.txt").takeIf { it.exists() }?.readText(),
        )
        val marked = Json.parseToJsonElement(config).jsonObject.containsKey(BilingualVoice.MARKER)
        assertEquals(marked, reading is BilingualVoice.Reading.English)
        if (File(dir, "VERSION").readText().trim() == "yume-20261118-f037defb1012") {
            assertTrue(reading is BilingualVoice.Reading.Katakana)
        }
    }

    @Test
    fun `a voice packed as bilingual reads English as English`() {
        val reading = BilingualVoice.choose(bilingualConfig(), tableBytes, tokensTxt)
        assertTrue(reading is BilingualVoice.Reading.English)
        val english = reading as BilingualVoice.Reading.English
        assertEquals(table.sha256, english.table.sha256)
        assertEquals(BilingualVoice.tokenCodepoints(tokensTxt), english.tokens)
        // The digest may be written in capitals.
        assertTrue(BilingualVoice.choose(bilingualConfig(table.sha256.uppercase()), tableBytes, tokensTxt) is BilingualVoice.Reading.English)
    }

    @Test
    fun `files that disagree keep katakana, and say why`() {
        fun broken(r: BilingualVoice.Reading) = r is BilingualVoice.Reading.Katakana && r.broken
        // Another table than the one the voice was trained with.
        assertTrue(broken(BilingualVoice.choose(bilingualConfig("0".repeat(64)), tableBytes, tokensTxt)))
        val edited = tableBytes.decodeToString().replaceFirst("\"ɑː\"", "\"a\"").encodeToByteArray()
        assertTrue(broken(BilingualVoice.choose(bilingualConfig(), edited, tokensTxt)))
        // A voice trained with another table and packed with it, its files agreeing: still not
        // a table this build's reader was checked against, so it is not read as English.
        val packedWithEdited = BilingualVoice.choose(bilingualConfig(EnglishTable.sha256Hex(edited)), edited, tokensTxt)
        assertTrue(broken(packedWithEdited))
        assertTrue((packedWithEdited as BilingualVoice.Reading.Katakana).why.contains("not a table this build was checked against"))
        // No table, no tokens, a way of reading this build does not know.
        assertTrue(broken(BilingualVoice.choose(bilingualConfig(), null, tokensTxt)))
        assertTrue(broken(BilingualVoice.choose(bilingualConfig(), tableBytes, null)))
        assertTrue(broken(BilingualVoice.choose(bilingualConfig(phonemes = "espeak"), tableBytes, tokensTxt)))
        assertTrue(broken(BilingualVoice.choose("""{"yume_english": true}""", tableBytes, tokensTxt)))
        // A voice without a token the table can give (ɹ) is not the voice the table was trained into.
        val noR = tokensTxt.lines().filterNot { it.startsWith("ɹ ") }.joinToString("\n")
        val r = BilingualVoice.choose(bilingualConfig(), tableBytes, noR)
        assertTrue(broken(r))
        assertTrue((r as BilingualVoice.Reading.Katakana).why.contains("U+0279"))
        // An unreadable config.json is not a bilingual one.
        assertFalse(broken(BilingualVoice.choose("{not json", tableBytes, tokensTxt)))
        assertTrue(BilingualVoice.choose("{not json", tableBytes, tokensTxt) is BilingualVoice.Reading.Katakana)
    }

    @Test
    fun `tokens are read as sherpa-onnx and the training side read them`() {
        val tokens = BilingualVoice.tokenCodepoints(tokensTxt)
        assertEquals(161, tokensTxt.lines().count { it.isNotEmpty() })
        assertEquals(161, tokens.size)
        // The space token's line is "  3": its symbol is all before the last space.
        assertTrue(' '.code in tokens)
        assertTrue('ɡ'.code in tokens && 'ˈ'.code in tokens && '↓'.code in tokens)
        assertEquals(setOf('a'.code), BilingualVoice.tokenCodepoints("a 14\r\nab 99\n\nnoid\n"))
    }

    @Test
    fun `every phoneme of every fixture line is a token of the voice`() {
        val tokens = BilingualVoice.tokenCodepoints(tokensTxt)
        val missing = HashMap<Int, String>()
        for (case in cases) {
            val text = string(case, "text")
            for (s in mixed.phonemize(text, labelsOf).orEmpty()) for (p in s) {
                if (p.codePointAt(0) !in tokens) missing.putIfAbsent(p.codePointAt(0), text)
            }
        }
        assertEquals("phonemes with no token, with a line that gives each", emptyMap<Int, String>(), missing)
    }

    @Test
    fun `a phoneme the voice has no token for is left out, as in training`() {
        val tokens = BilingualVoice.tokenCodepoints(tokensTxt) - 'ɹ'.code
        val kept = BilingualVoice.keepKnown(listOf(listOf("ɹ", "ˈ", "ɛ", "d", "."), listOf("ɹ")), tokens)
        assertEquals(setOf('ɹ'.code), kept.dropped)
        // The second sentence had nothing else: it is not given at all.
        assertEquals(1, kept.sentences.size)
        assertArrayEquals("ˈɛd.".codePoints().toArray(), kept.sentences[0])
        // Nothing to leave out: the phonemes go as they are.
        val all = BilingualVoice.keepKnown(listOf(listOf("a", "↓")), BilingualVoice.tokenCodepoints(tokensTxt))
        assertEquals(emptySet<Int>(), all.dropped)
        assertArrayEquals(intArrayOf('a'.code, '↓'.code), all.sentences[0])
    }

    @Test
    fun `the English reader gives the port's phonemes as codepoints, guarded by the tokens`() {
        val tokens = BilingualVoice.tokenCodepoints(tokensTxt)
        val fallback = LineReader { error("not used") }
        val reader = LineReaders.english(mixed, tokens, labelsOf, fallback)
        for (text in listOf("maji? that's crazy ne", "あんたってほんとに crazy だね", "okay, whatever.")) {
            val want = mixed.phonemize(text, labelsOf)!!.map { s -> s.map { it.codePointAt(0) } }
            assertEquals(text, want, reader.read(text)!!.map { it.toList() })
        }
        // A line her voice cannot read is not hers to say: another voice says it.
        assertNull(reader.read("안녕"))
        // A missing token is reported and left out.
        val dropped = ArrayList<Set<Int>>()
        val noR = LineReaders.english(mixed, tokens - 'ɹ'.code, labelsOf, fallback, onDropped = { dropped += it })
        val crazy = noR.read("crazy")!!
        assertFalse('ɹ'.code in crazy[0])
        assertEquals(listOf(setOf('ɹ'.code)), dropped)
    }

    @Test
    fun `a line the port fails on is still said in her voice, the katakana way`() {
        val tokens = BilingualVoice.tokenCodepoints(tokensTxt)
        val katakana = LineReader { listOf(intArrayOf('a'.code)) }
        val errors = ArrayList<Exception>()
        val reader = LineReaders.english(mixed, tokens, { throw IllegalStateException("labels broke") }, katakana, onError = { errors += it })
        assertEquals(listOf(listOf('a'.code)), reader.read("ねえ")!!.map { it.toList() })
        assertEquals(1, errors.size)
    }

    @Test
    fun `the katakana reader is today's path, unchanged`() {
        // One label set per sentence, of one mora each.
        val sil = "xx^xx-sil+xx=xx/A:xx+xx+xx/F:xx_xx#xx_xx@xx_xx|xx_xx"
        val labels = listOf(sil, "xx^sil-a+sil=xx/A:0+1+1/F:1_1#0_xx@1_1|1_1", sil)
        val kana = KanaText { cmu[it] }
        val reader = LineReaders.katakana(kana, { labels })
        for (text in listOf("smoke? whatever. ねえ", "maji de, i love her", "5時に来て")) {
            val want = JapanesePhonemes.phonemizeAll(kana.convert(text)) { labels }!!
                .map { s -> s.map { it.codePointAt(0) } }
            assertEquals(text, want, reader.read(text)!!.map { it.toList() })
        }
        assertNull(LineReaders.katakana(kana) { null }.read("ねえ"))
    }

    @Test
    fun `pure Japanese reads the same on both paths, byte for byte`() {
        // Piper's own phonemes for her Japanese lines (JapanesePhonemesTest's cases).
        val ja = Json.parseToJsonElement(resource("own_voice/ja_phonemes.json").decodeToString()).jsonObject["cases"]!!.jsonArray
        var checked = 0
        for (case in ja.map { it.jsonObject }) {
            val text = case["text"]!!.jsonPrimitive.content
            if (text.any { it in 'a'..'z' || it in 'A'..'Z' }) continue
            val sentences = case["sentences"]!!.jsonArray.map { it.jsonPrimitive.content }
            val labels = case["labels"]!!.jsonArray.map { s -> s.jsonArray.map { it.jsonPrimitive.content } }
            val bySentence = sentences.zip(labels).toMap()
            val japanese = JapanesePhonemes.phonemizeAll(text) { bySentence[it] }
            assertEquals(text, japanese, mixed.phonemize(text) { bySentence[it] })
            checked++
        }
        assertTrue(checked >= 40)
    }

    private fun resource(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream(name)!!.use { it.readBytes() }
}
