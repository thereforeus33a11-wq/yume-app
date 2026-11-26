package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.persona.measure.BeatLines.Act
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The listening round: his recording cut into 2 s stretches and played in real time, one
 * beat in flight carrying all the talk that ended since the last, her window append-only
 * with old sound let go, what she is told of her ready and cut lines, and out of it only
 * numbers and the kinds of her lines.
 */
class ListeningRoundTest {

    private val rate = 16_000

    @Test
    fun `the talk is cut into 2 s stretches, and a short last one goes with the one before`() {
        assertEquals(listOf(0 until 32_000, 32_000 until 64_000, 64_000 until 72_000), ListeningBeats.chunks(72_000, rate))
        // 0.3 s left over is too short for a stretch of its own.
        assertEquals(listOf(0 until 32_000, 32_000 until 68_800), ListeningBeats.chunks(68_800, rate))
        assertEquals(listOf(0 until 32_000), ListeningBeats.chunks(32_000, rate))
        assertEquals(listOf(0 until 4_000), ListeningBeats.chunks(4_000, rate))
        assertEquals(emptyList<IntRange>(), ListeningBeats.chunks(0, rate))
        assertEquals(4, ListeningBeats.beatsAtMost(72_000, rate))
        assertEquals(2, ListeningBeats.due(listOf(2_000, 4_000, 6_000), 4_500))
        assertEquals(0, ListeningBeats.due(listOf(2_000, 4_000), 1_999))
    }

    @Test
    fun `her window is stamped and worded as the plan writes the world`() {
        assertEquals("[00:04.0]", ListeningBeats.stamp(4_000))
        assertEquals("[01:02.5]", ListeningBeats.stamp(62_530))
        assertEquals("[00:04.0] he, aloud, 2.0 s (his voice, as you hear it)", ListeningBeats.worldLine(4_000, 2.0))
        assertTrue(ListeningBeats.silenceLine(60_000).startsWith("[01:00.0] silence, 1.2 s: he has stopped talking."))
        val rules = ListeningBeats.RULES
        assertTrue(rules.contains("you get the newest stretch of his voice as sound"))
        assertTrue(rules.contains("heard: <the newest stretch, as you heard it>"))
        for (part in listOf("hush", "stance: <how you listen> | mm: un / mm / tch / fuun / hee~ / hah? / pfft / heh / haa / a laugh / none", "A beat has room for a line or two, about 30 words, so keep it short.", "ready: none", "cut: now | <words>", "cut: at his breath | <words>", "heard:", "<<", "say: <words>")) {
            assertTrue(part, rules.contains(part))
        }
        assertTrue("she is told it is a test of his recording", rules.contains("He recorded himself talking and chose the recording for this test"))
        assertTrue(rules.contains("Nothing you write in this test is said aloud, and none of it is kept"))
        val her = ListeningBeats.herMessages("her card and her notes", listOf(ChatMessage("1", "earlier", ChatMessage.Sender.USER)))
        assertEquals("system", her[0]["role"])
        assertTrue((her[0]["content"] as String).startsWith("her card and her notes\n\n=== LISTENING"))
        assertEquals("earlier", her[1]["content"])
    }

    @Test
    fun `the lines of the round said to her hold none of the gate's words, as her stream's lines do not`() {
        // The round puts her real prompt in front, so what it adds is said to her. His button is named as his screen names it.
        val lines = listOf(ListeningBeats.RULES, ListeningBeats.TRANSCRIPT_RULES, ListeningBeats.SOUND_GONE, ListeningBeats.NO_ANSWER, ListeningBeats.silenceLine(60_000), ListeningBeats.worldLine(4_000, 2.0)) +
            listOf(true, false).flatMap { goesOn -> listOf("ready: no way", "cut: now | stop").flatMap { ListeningBeats.toldLines(BeatLines.read(it), talkGoesOn = goesOn) } }
        for (line in lines) {
            val read = line.replace("(\"Measure her brain\")", "")
            assertFalse(line, com.opendroid.ai.core.mind.StreamWordsTest.NOT_HER_WORDS.containsMatchIn(read))
        }
        // A stretch whose sound has gone says what her stream says of it.
        assertEquals(com.opendroid.ai.core.mind.BeatPrompt.SOUND_GONE, ListeningBeats.SOUND_GONE)
        assertTrue(ListeningBeats.TRANSCRIPT_RULES.contains("you get the newest of his words as the phone wrote them down"))
    }

    @Test
    fun `she is told what became of her ready and cut lines`() {
        assertEquals(emptyList<String>(), ListeningBeats.toldLines(null, talkGoesOn = true))
        assertEquals(emptyList<String>(), ListeningBeats.toldLines(BeatLines.read("hush"), talkGoesOn = true))
        assertEquals(listOf("your ready line was not said: he kept talking"), ListeningBeats.toldLines(BeatLines.read("ready: no way"), talkGoesOn = true))
        assertEquals(emptyList<String>(), ListeningBeats.toldLines(BeatLines.read("ready: none"), talkGoesOn = true))
        assertEquals(listOf("your ready line was not said: nothing is spoken in this test"), ListeningBeats.toldLines(BeatLines.read("ready: no way"), talkGoesOn = false))
        assertEquals(listOf("your cut-in was not said: a recording plays on and cannot be talked over"), ListeningBeats.toldLines(BeatLines.read("cut: now | stop"), talkGoesOn = true))
    }

    @Test
    fun `old sound leaves the window once 30 s of it is there, and the newest 10 s stays`() {
        assertEquals(emptySet<Int>(), ListeningBeats.compaction(List(15) { 2.0 }))
        assertEquals((0 until 11).toSet(), ListeningBeats.compaction(List(16) { 2.0 }))
        assertEquals("a beat whose sound is gone is passed over", setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), ListeningBeats.compaction(listOf(0.0) + List(16) { 2.0 }))
        assertEquals(setOf(0, 1), ListeningBeats.compaction(listOf(10.0, 12.0, 4.0, 6.0)))
    }

    @Test
    fun `what a round costs without the cache is every beat at full price, the window growing`() {
        val p = MeasureMaths.Prices(0.175, 0.35, 0.00375)
        val about = ListeningBeats.aboutUsd(3, 13_000, p)
        assertEquals(listOf(13_000, 13_100, 13_200).sumOf { MeasureMaths.usd(it, 0, 60, p) }, about, 1e-15)
        val written = ListeningBeats.aboutUsd(3, 25_000, p, byTranscript = true)
        assertEquals(listOf(25_000, 25_120, 25_240).sumOf { MeasureMaths.usd(it, 0, 60, p) }, written, 1e-15)
    }

    @Test
    fun `her prompt is weighed as it is sent, her own with the rules after it and her talk rows`() {
        val card = "x".repeat(30_000)
        val rows = listOf(ChatMessage("1", "y".repeat(3_000), ChatMessage.Sender.USER), ChatMessage("2", "", ChatMessage.Sender.AGENT))
        val weighed = ListeningBeats.promptTokens(card, rows)
        val expected = com.opendroid.ai.core.llm.PromptBudget.estimateTokens(card + "\n\n" + ListeningBeats.RULES) +
            com.opendroid.ai.core.llm.PromptBudget.estimateTokens("y".repeat(3_000)) + 3 * 4
        assertEquals(expected, weighed)
        assertTrue("her real prompt, not the research's typical one", weighed > 10_000)
    }

    @Test
    fun `a brain that cannot hear is told it gets a transcript, and gets his words instead of sound`() = runBlocking {
        val rules = ListeningBeats.TRANSCRIPT_RULES
        assertTrue(rules.contains("It is a transcript, not his voice, and it can be wrong"))
        assertTrue(rules.contains("heard: <the newest of his words, as you took them>"))
        assertFalse(rules.contains("as sound"))
        for (part in listOf("hush", "ready: none", "cut: at his breath | <words>", "<<", "say: <words>")) assertTrue(part, rules.contains(part))
        val her = ListeningBeats.herMessages("HER", emptyList(), byTranscript = true)
        assertTrue((her[0]["content"] as String).endsWith(rules))

        val talk = FloatArray(6 * rate) { 0.25f }
        val words = TalkWords.write(talk, rate, ListeningBeats.ends(talk.size, rate), { listOf(16_000 until 80_000) }, write = { part -> "w${part.size / rate}" })
        val wire = brain(800, "hush\nheard: a", "hush\nheard: b", "ready: so?\nheard: c", "say: hi")
        val outcome = ListeningRound(wire, wire.pause).run("glm-5-3-flash-uncensored", "r2", talk, her = ListeningRound.Her(her, 0.9f, null, null), ears = ListeningRound.Ears.Transcript(words)) { }
        assertTrue(outcome.byTranscript)
        assertEquals(4, outcome.beats.size)
        val sent = wire.asks.map { it.messages.last().asJsonObject.get("content") }
        assertTrue("no sound goes to a brain that cannot hear", sent.all { it.isJsonPrimitive })
        assertEquals("[00:01.0] he, aloud, still talking, transcript of the newest 1.0 s: w1", sent[0].asString)
        assertEquals("[00:01.0] he, aloud, 4.0 s, transcript: w4", sent[2].asString.lines().last())
        assertTrue(sent[3].asString.endsWith("The floor is open."))
        // Her window keeps the transcript lines as they were sent, never marked as sound that left it.
        assertFalse(wire.asks.last().body.contains(ListeningBeats.SOUND_GONE))
        assertTrue(ListeningSummary.of(outcome, null).byTranscript)
    }

    /** A brain that answers [beats] in turn, the last again for any beat after them, each taking [millis]. */
    private fun brain(millis: Long, vararg beats: String): FakeWire {
        var i = 0
        return FakeWire { _ ->
            val text = beats[minOf(i++, beats.size - 1)]
            FakeWire.answer(listOf(text), firstMillis = millis - 50, everyMillis = 10, prompt = 14_000, cached = 13_000).let {
                FakeWire.Reply(it.code, it.lines, millis)
            }
        }
    }

    private val her = ListeningRound.Her(
        messages = ListeningBeats.herMessages("HER PROMPT", emptyList()),
        temperature = 0.9f,
        options = """{"reasoning_effort":"none"}""",
        providerOptions = null
    )

    @Test
    fun `a quick brain gets one stretch a beat, in real time, and one beat on the open floor`() = runBlocking {
        val wire = brain(800, "hush\nheard: one", "ready: really?\nheard: two", "cut: at his breath | wait\nheard: three", "say: welcome")
        val talk = FloatArray(6 * rate) { 0.25f }
        val outcome = ListeningRound(wire, wire.pause).run("xiaomi-mimo-v2-6-flash", "r1", talk, her) { }
        assertNull(outcome.stoppedBecause)
        assertEquals(4, outcome.beats.size)
        assertEquals(listOf(false, false, false, true), outcome.beats.map { it.closing })
        assertEquals(listOf(2_000L, 4_000L, 6_000L), outcome.beats.dropLast(1).map { it.talkToMillis })
        // Each beat sets off as its stretch ends, and is never late with a brain this quick.
        assertEquals(listOf(2_000L, 4_000L, 6_000L, 7_200L), outcome.beats.map { it.startedAtMillis })
        assertTrue(outcome.beats.all { it.lagMillis == 0L })
        // The window: her prompt, then her earlier beats as hers, append-only, then the newest stretch with its sound.
        val third = wire.asks[2]
        assertEquals(1 + 2 * 2 + 1, third.messages.size())
        assertEquals("HER PROMPT", third.messages[0].asJsonObject.get("content").asString.substringBefore("\n"))
        assertEquals("hush\nheard: one", third.messages[2].asJsonObject.get("content").asString)
        assertEquals("assistant", third.messages[2].asJsonObject.get("role").asString)
        val newest = third.messages.last().asJsonObject.getAsJsonArray("content")
        assertEquals("your ready line was not said: he kept talking\n[00:04.0] he, aloud, 2.0 s (his voice, as you hear it)", newest[0].asJsonObject.get("text").asString)
        val wav = Base64.getDecoder().decode(newest[1].asJsonObject.getAsJsonObject("input_audio").get("data").asString)
        assertEquals("2 s of 16 kHz 16-bit sound and its header", 44 + 2 * 2 * rate, wav.size)
        assertEquals("wav", newest[1].asJsonObject.getAsJsonObject("input_audio").get("format").asString)
        for (i in 0 until wire.asks.size - 1) {
            val a = wire.asks[i].messages
            val b = wire.asks[i + 1].messages
            for (j in 0 until a.size()) assertEquals("append-only at beat $i, message $j", a[j], b[j])
        }
        val closing = wire.asks.last().messages.last().asJsonObject.get("content").asString
        assertTrue(closing, closing.endsWith("[00:06.0] silence, 1.2 s: he has stopped talking. The floor is open."))
        assertTrue(closing.contains("your cut-in was not said"))
        assertTrue(wire.asks.all { it.json.get("max_tokens").asInt == ListeningBeats.MAX_TOKENS })
        assertTrue(wire.asks.all { it.json.get("prompt_cache_key").asString == "listen-r1-xiaomi-mimo-v2-6-flash" })
        assertTrue(wire.asks.all { it.json.get("reasoning_effort").asString == "none" })

        val summary = ListeningSummary.of(outcome, MeasureMaths.Prices(0.175, 0.35, 0.00375))
        assertEquals(3, summary.beats)
        assertEquals(3, summary.answered)
        assertEquals(1, summary.hush)
        assertEquals(1.0 / 3, summary.hushShare!!, 1e-9)
        assertEquals(1, summary.readyLines)
        assertEquals(listOf(4.0), summary.readyAtSeconds)
        assertEquals(listOf(1), summary.readyPlaces)
        assertEquals(1, summary.cutAtBreath)
        assertEquals(listOf(6.0), summary.cutAtSeconds)
        assertEquals(3, summary.heardInPlace)
        assertEquals(Act.SAY, summary.closingAct)
        assertEquals(800.0, summary.roundTripMedian!!, 0.0)
        assertEquals(2_000.0, summary.gapMedian!!, 0.0)
        assertEquals(13_000.0 / 14_000, summary.cacheShare!!, 1e-9)
        assertTrue(summary.usd!! > 0)
    }

    @Test
    fun `a slow brain makes the beats carry more of the talk, late, one in flight`() = runBlocking {
        val wire = brain(3_000, "hush")
        val talk = FloatArray(10 * rate)
        val outcome = ListeningRound(wire, wire.pause).run("slow-brain", "r2", talk, her) { }
        val listening = outcome.beats.filter { !it.closing }
        // Beats at 2 s (one stretch), 5 s (one: 2-4 s), 8 s (two: 4-8 s), 11 s (one: 8-10 s).
        assertEquals(listOf(2_000L, 5_000L, 8_000L, 11_000L), listening.map { it.startedAtMillis })
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 10_000L), listening.map { it.talkToMillis })
        assertEquals(listOf(0L, 1_000L, 0L, 1_000L), listening.map { it.lagMillis })
        val carried = wire.asks[2].messages.last().asJsonObject.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        assertEquals("[00:04.0] he, aloud, 4.0 s (his voice, as you hear it)", carried)
        // Never two at once: each starts after the last one ended.
        wire.asks.zipWithNext { a, b -> assertTrue(b.startMillis >= a.startMillis + 3_000) }
        val summary = ListeningSummary.of(outcome, null)
        assertEquals(3_000.0, summary.gapMedian!!, 0.0)
        assertEquals(1_000.0, summary.lagMax!!, 0.0)
        assertNull(summary.usd)
    }

    @Test
    fun `sound older than the newest 10 s leaves her window, and her heard lines stand for it`() = runBlocking {
        val wire = brain(500, "hush\nheard: words")
        val outcome = ListeningRound(wire, wire.pause).run("m-1", "r3", FloatArray(40 * rate), her) { }
        assertTrue(outcome.compactions >= 1)
        fun sounds(ask: FakeWire.Ask) = (0 until ask.messages.size()).count { ask.messages[it].asJsonObject.get("content").isJsonArray }
        // Sound piles up to a little over 30 s, then all but the newest 10 s of it goes.
        assertTrue(wire.asks.all { sounds(it) <= 16 })
        assertEquals(16, wire.asks.maxOf { sounds(it) })
        assertEquals("the beat after the compaction carries the newest 10 s and its own stretch", 6, sounds(wire.asks[16]))
        val last = wire.asks.last().messages
        val gone = (0 until last.size()).map { last[it].asJsonObject.get("content") }.filter { it.isJsonPrimitive && it.asString.contains(ListeningBeats.SOUND_GONE) }
        assertTrue(gone.size >= 10)
    }

    @Test
    fun `a round stops on his key's limits, and keeps going past a beat that got no answer`() = runBlocking {
        var i = 0
        val wire = FakeWire { _ -> if (i++ == 1) FakeWire.Reply(503) else FakeWire.answer(listOf("hush")) }
        val outcome = ListeningRound(wire, wire.pause).run("m-1", "r4", FloatArray(6 * rate), her) { }
        assertNull(outcome.stoppedBecause)
        assertEquals(4, outcome.beats.size)
        assertNull(outcome.beats[1].lines)
        assertEquals(ListeningBeats.NO_ANSWER, wire.asks[2].messages[4].asJsonObject.get("content").asString)
        val limited = FakeWire { FakeWire.Reply(429) }
        val stopped = ListeningRound(limited, limited.pause).run("m-1", "r5", FloatArray(6 * rate), her) { }
        assertEquals(1, stopped.beats.size)
        assertTrue(stopped.stoppedBecause!!.contains("429"))
        assertFalse(stopped.beats.single().closing)
    }

    @Test
    fun `a beat of nothing, or of thoughts only, is hush and never out of grammar`() = runBlocking {
        val wire = brain(800, "", "<< not now", "hush", "what")
        val outcome = ListeningRound(wire, wire.pause).run("m-1", "r6", FloatArray(8 * rate), her) { }
        val summary = ListeningSummary.of(outcome, null)
        assertEquals(4, summary.answered)
        // The empty beat and the beat of a thought are hush, as her rules say; only the stray line is out of grammar.
        assertEquals(3, summary.hush)
        assertEquals(1, summary.beatsOutOfGrammar)
        assertEquals(3.0 / 4, summary.hushShare!!, 1e-9)
    }

    @Test
    fun `nothing she writes comes out of a round, only numbers and the kinds of her lines`() {
        val fields = ListeningRound.Beat::class.java.declaredFields.map { it.type }
        assertFalse(fields.contains(String::class.java))
        assertFalse(ListeningSummary::class.java.declaredFields.any { it.type == String::class.java })
        assertFalse(BeatLines.Read::class.java.declaredFields.any { it.type == String::class.java })
    }
}
