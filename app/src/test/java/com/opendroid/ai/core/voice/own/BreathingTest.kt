package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Her breathing while she talks: only between sentences, only when her lungs need it, as
 * quiet as her own breaths, never the same breath twice, and her voice falling a little
 * across a breath.
 */
class BreathingTest {

    @get:Rule val folder = TemporaryFolder()

    private val rate = 22050

    private fun noise(seconds: Float, seed: Int, amp: Float = 0.05f, sr: Int = rate): FloatArray {
        val r = Random(seed)
        return FloatArray((seconds * sr).toInt()) { (r.nextFloat() * 2 - 1) * amp }
    }

    private val bank = BreathBank(mapOf(
        Breathing.Kind.CATCH to noise(0.26f, 1),
        Breathing.Kind.SOFT to noise(0.28f, 2),
        Breathing.Kind.QUICK to noise(0.31f, 3),
        Breathing.Kind.DEEP to noise(0.65f, 4),
    ))

    /** A sentence of [seconds]: a steady voiced tone, about as loud as her speech. */
    private fun sentence(seconds: Float) = FloatArray((seconds * rate).toInt()) { (0.3 * sin(2 * PI * 220 * it / rate)).toFloat() }

    private var now = 1_000_000L
    private fun breathing(seed: Int = 7) = Breathing(bank, rate, Random(seed)) { now }

    /** Says sentences of these lengths as one line; what came before each. */
    private fun say(b: Breathing, vararg seconds: Float): List<Pair<Breathing.Before, FloatArray>> {
        val line = b.line(IntArray(seconds.size) { (seconds[it] / 0.075f).toInt() })
        return seconds.map { line.next(sentence(it)) }.also { line.ended() }
    }

    @Test
    fun `a short line is said on the air she has`() {
        repeat(20) { seed ->
            val out = say(breathing(seed), 0.6f, 0.5f)
            assertEquals(Breathing.Before.Air, out[0].first)
            assertTrue(out[1].first is Breathing.Before.Pause)
            now += 60_000
        }
    }

    @Test
    fun `she breathes only between sentences, before her air would run out`() {
        val lengths = floatArrayOf(1.5f, 1.4f, 1.6f, 1.2f, 1.5f, 1.7f, 1.3f, 1.4f)
        val out = say(breathing(), *lengths)
        var sinceBreath = 0f
        var breaths = 0
        out.forEachIndexed { i, (before, _) ->
            if (before is Breathing.Before.Breath) { breaths++; sinceBreath = 0f }
            sinceBreath += lengths[i]
            // A group's air never goes past what one breath holds (one sentence may, alone).
            assertTrue("group at sentence $i holds ${sinceBreath}s", Breathing.AIR_PER_SECOND * sinceBreath <= Breathing.GROUP_MAX_L + 1e-4f || sinceBreath == lengths[i])
        }
        assertTrue("an 11.6 s line takes breaths on the way ($breaths)", breaths >= 2)
        // Every boundary is either a breath or a pause; never nothing in the middle of a line.
        out.drop(1).forEach { assertFalse(it.first == Breathing.Before.Air) }
    }

    @Test
    fun `a breath is as quiet as hers, under her speech`() {
        val out = say(breathing(), 2.5f, 2.4f, 2.6f, 2.2f)
        val speech = Breathing.speechLevel(sentence(1f), rate)
        val breaths = out.mapNotNull { it.first as? Breathing.Before.Breath }
        assertTrue(breaths.isNotEmpty())
        for (b in breaths) {
            val level = Breathing.percentile(Breathing.frameLevels(b.samples, rate), 0.90f)
            val under = speech - level
            assertTrue("${b.kind} sits $under dB under her speech", under in 24f..39f)
            assertTrue(b.holdSeconds in Breathing.HOLD_MIN_S..Breathing.HOLD_MAX_S)
        }
    }

    @Test
    fun `never the same breath twice`() {
        val b = breathing()
        val drawn = (0 until 12).map { b.breath(0.3f, -10f).samples }
        for (i in drawn.indices) for (j in i + 1 until drawn.size) {
            val same = drawn[i].size == drawn[j].size && drawn[i].indices.all { abs(drawn[i][it] - drawn[j][it]) < 1e-6f }
            assertFalse("breaths $i and $j are the same", same)
        }
    }

    @Test
    fun `a breath is deeper before a longer group`() {
        val b = breathing()
        val catch = b.breath(0.15f, -10f)
        val deep = b.breath(0.55f, -10f)
        assertEquals(Breathing.Kind.CATCH, catch.kind)
        assertEquals(Breathing.Kind.DEEP, deep.kind)
        assertTrue(deep.samples.size > catch.samples.size)
    }

    @Test
    fun `her voice falls a little across a breath and comes back after the next`() {
        val lengths = floatArrayOf(1.5f, 1.5f, 1.5f, 1.5f, 1.5f, 1.5f)
        val out = say(breathing(), *lengths)
        val n = (0.05f * rate).toInt()
        fun ratio(i: Int, atStart: Boolean): Float {
            val src = sentence(lengths[i]); val y = out[i].second
            val range = if (atStart) 0 until n else (y.size - n) until y.size
            return sqrt(range.sumOf { (y[it] * y[it]).toDouble() } / range.sumOf { (src[it] * src[it]).toDouble() }).toFloat()
        }
        val next = (1 until out.size).first { out[it].first is Breathing.Before.Breath }
        val start = ratio(0, true); val end = ratio(next - 1, false)
        assertTrue("starts full: $start", start > 0.98f)
        assertTrue("falls: $start -> $end", end < start - 0.05f)
        assertTrue("by no more than ${Breathing.DECLINE_DB} dB: $end", end >= 10f.pow(-Breathing.DECLINE_DB / 20f) - 0.005f)
        assertTrue("full again after the breath", ratio(next, true) > 0.98f)
    }

    @Test
    fun `a line right after her last goes on the same breath`() {
        val b = breathing()
        say(b, 1.5f, 1.2f)
        now += 800
        val next = say(b, 0.8f)
        assertEquals(Breathing.Before.Air, next[0].first)
        // Long after, a new line starts fresh: a short one on the air she has.
        now += 60_000
        assertEquals(Breathing.Before.Air, say(b, 0.7f)[0].first)
        // Right after a long line that used her breath, the next sentence needs a new one.
        now += 60_000
        say(b, 2.5f, 2.3f)
        now += 500
        assertTrue(say(b, 1.5f)[0].first is Breathing.Before.Breath)
    }

    @Test
    fun `pauses follow her speech rate`() {
        val slow = say(breathing(3), 0.5f, 0.5f)[1].first as Breathing.Before.Pause
        now += 60_000
        val b = breathing(3)
        val line = b.line(intArrayOf(6, 6))
        line.next(sentence(0.5f), pace = 2f)
        val fast = line.next(sentence(0.5f), pace = 2f).first as Breathing.Before.Pause
        assertEquals(slow.seconds / 2f, fast.seconds, 1e-4f)
        assertTrue(slow.seconds in 0.29f..0.41f)
    }

    // ── Clause by clause (her live voice) ───────────────────────────────────────────

    @Test
    fun `a sentence said as one clause breathes exactly as it does sentence by sentence`() {
        val lengths = floatArrayOf(1.5f, 1.4f, 2.6f, 1.2f, 3.1f, 1.7f, 0.9f, 2.2f)
        val counts = IntArray(lengths.size) { (lengths[it] / 0.075f).toInt() }
        for (seed in 0 until 6) {
            now += 60_000
            val byNext = breathing(seed).let { b -> val line = b.line(counts); lengths.map { line.next(sentence(it)) } }
            now += 60_000
            val byClause = breathing(seed).let { b -> val line = b.line(counts); lengths.mapIndexed { i, l -> line.clause(sentence(l), counts[i], opensSentence = true) } }
            for (i in lengths.indices) {
                val (a, x) = byNext[i]
                val (b, y) = byClause[i]
                assertEquals("sentence $i, seed $seed", a::class, b::class)
                if (a is Breathing.Before.Pause) assertEquals(a.seconds, (b as Breathing.Before.Pause).seconds, 0f)
                if (a is Breathing.Before.Breath) assertTrue(a.samples.contentEquals((b as Breathing.Before.Breath).samples))
                assertTrue("her voice the same in sentence $i", x.contentEquals(y))
            }
        }
    }

    @Test
    fun `in clauses she breathes only where a sentence opens, and her voice falls on across its clauses`() {
        val b = breathing(11)
        // Three sentences; the second said in three clauses.
        val second = floatArrayOf(0.9f, 0.8f, 1.0f)
        val counts = intArrayOf(20, (second.sum() / 0.075f).toInt(), 18)
        val line = b.line(counts)
        line.clause(sentence(1.5f), counts[0], opensSentence = true)
        val parts = second.mapIndexed { k, l -> line.clause(sentence(l), (l / 0.075f).toInt(), opensSentence = k == 0) }
        assertTrue(parts.drop(1).all { it.first == Breathing.Before.Air })
        assertFalse("the second sentence still gets its pause or breath", parts[0].first == Breathing.Before.Air)
        // The fall runs on from one clause into the next, with no jump.
        val n = (0.02f * rate).toInt()
        fun gainAt(y: FloatArray, src: FloatArray, start: Boolean): Float {
            val range = if (start) 0 until n else (y.size - n) until y.size
            return sqrt(range.sumOf { (y[it] * y[it]).toDouble() } / range.sumOf { (src[it] * src[it]).toDouble() }).toFloat()
        }
        for (k in 0 until parts.size - 1) {
            val end = gainAt(parts[k].second, sentence(second[k]), start = false)
            val next = gainAt(parts[k + 1].second, sentence(second[k + 1]), start = true)
            assertTrue("clause $k ends at $end, the next starts at $next", abs(end - next) < 0.01f && next <= end + 1e-4f)
        }
    }

    @Test
    fun `the pause between two of her sentences is her usual one, at her pace`() {
        val b = breathing(5)
        val p = b.sentencePause()
        assertTrue(p in (Breathing.SENTENCE_PAUSE_S * Breathing.PAUSE_SCALE * 0.85f)..(Breathing.SENTENCE_PAUSE_S * Breathing.PAUSE_SCALE * 1.15f))
        assertTrue(b.sentencePause(pace = 2f) < p)
    }

    private fun writeBank(dir: File, sr: Int, kinds: List<Breathing.Kind> = Breathing.Kind.entries) {
        dir.mkdirs()
        // As breath_bank.py --format f32 writes it, extra fields and all.
        File(dir, "bank.json").writeText("""{"sr": $sr, "breaths": {"catch": {"source": "yume_07.wav", "from": 2.9, "to": 3.16, "seconds": 0.26, "level_re_speech_db": -30.7}}}""")
        for (k in kinds) {
            val x = noise(0.3f, k.ordinal, sr = sr)
            val buf = ByteBuffer.allocate(x.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            x.forEach { buf.putFloat(it) }
            File(dir, "${k.asset}.f32").writeBytes(buf.array())
        }
    }

    @Test
    fun `the bank loads as the build ships it, at her voice's sample rate`() {
        val same = folder.newFolder("same").also { writeBank(it, rate) }
        val bankSame = BreathBank.load(same, rate)
        assertNotNull(bankSame)
        assertEquals((0.3f * rate).toInt(), bankSame!!.clip(Breathing.Kind.DEEP).size)
        val other = folder.newFolder("other").also { writeBank(it, 44100) }
        val bankOther = BreathBank.load(other, rate)
        assertNotNull(bankOther)
        val want = (0.3f * 44100).toInt() / 2
        assertTrue(abs(bankOther!!.clip(Breathing.Kind.CATCH).size - want) <= 2)
    }

    @Test
    fun `no bank, or a broken one, means no breath`() {
        assertNull(BreathBank.load(File(folder.root, "absent"), rate))
        val missing = folder.newFolder("missing").also { writeBank(it, rate, listOf(Breathing.Kind.CATCH)) }
        assertNull(BreathBank.load(missing, rate))
        val torn = folder.newFolder("torn").also { writeBank(it, rate) }
        File(torn, "deep.f32").writeBytes(byteArrayOf(1, 2, 3))
        assertNull(BreathBank.load(torn, rate))
    }

    @Test
    fun `the friend's breaths are used some of the time and are drawn at the level of her words`() {
        val loud = Breathing.Kind.entries.associateWith { noise(0.5f, 9, amp = 0.9f) }
        val withExtras = bank.withExtras(loud)
        val rnd = Random(3)
        var extra = 0
        repeat(200) { if (withExtras.clip(Breathing.Kind.DEEP, rnd).any { kotlin.math.abs(it) > 0.5f }) extra++ }
        assertTrue("some, not all: $extra of 200", extra in 40..110)
        // Whatever bank they came from, a breath comes out at a level set from her words, not from the clip's own.
        val levels = (0 until 30).mapNotNull { seed ->
            val b = Breathing(withExtras, rate, Random(seed)) { now }
            say(b, 3.0f, 3.0f)[1].first as? Breathing.Before.Breath
        }.map { Breathing.speechLevel(it.samples, rate) }
        assertTrue(levels.isNotEmpty())
        assertTrue("levels stay together: ${levels.min()}..${levels.max()}", levels.max() - levels.min() < 3.5f)
    }
}
