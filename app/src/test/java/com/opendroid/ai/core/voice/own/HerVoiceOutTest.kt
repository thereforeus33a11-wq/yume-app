package com.opendroid.ai.core.voice.own

import com.opendroid.ai.core.mind.Percept
import com.opendroid.ai.core.mind.PerceptSink
import com.opendroid.ai.core.mind.SpokeAloud
import com.opendroid.ai.core.voice.SpeechTextNormalizer
import com.opendroid.ai.core.voice.VoiceOut
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Her live voice as a whole ([HerVoiceOut]), on the JVM: a voice that makes fixed sound
 * ([HandVoice]), a track the test plays by hand ([HandTrack]) and a clock that moves only as
 * the track plays, so what he heard is exactly what the test let out of the speaker.
 */
class HerVoiceOutTest {

    private val nanos = AtomicLong(5_000_000_000L)
    private val sizes = TrackSizing.of(RATE, 240, 0)
    private val output = HandOutput()
    private val voice = HandVoice()
    private val told: MutableList<Percept> = Collections.synchronizedList(mutableListOf())
    private lateinit var her: HerVoiceOut
    private val savedClock = VoiceOut.clock

    @Before
    fun setUp() {
        VoiceOut.clear()
        VoiceOut.clock = { nanos.get() / 1_000_000 }
        her = HerVoiceOut(output, voice, { 1f }, nanos = { nanos.get() }, wallClock = { WALL + nanos.get() / 1_000_000 })
        her.sink = PerceptSink { told += it }
    }

    @After
    fun tearDown() {
        her.release()
        VoiceOut.clock = savedClock
        VoiceOut.clear()
    }

    // -- the fakes --------------------------------------------------------------------------

    /** Her voice as a test makes it: each phoneme codepoint [PER_CODEPOINT] samples of a steady level. */
    private class HandVoice : VoiceSource, VoiceParts {
        override val sampleRate: Int = VOICE_RATE
        override val speakers: Int = 1
        override val breathing: Breathing? = null
        /** Her laugh and sigh as sounds, when a test gives them. */
        @Volatile override var sounds: Nonverbal.Sounds? = null

        /** Called on the maker's thread before clause k of a line (as makeEach counts) is handed on. */
        @Volatile var gate: (Int) -> Unit = {}
        /** Called on the maker's thread before a line is read; true where the voice cannot read it (another script). */
        @Volatile var cannotRead: (String) -> Boolean = { false }
        val made = AtomicInteger()
        val eachCalls: MutableList<Int> = Collections.synchronizedList(mutableListOf())
        /** The samples of each piece made, in order. */
        val eachSamples: MutableList<Int> = Collections.synchronizedList(mutableListOf())

        override fun read(normalized: String): List<IntArray>? =
            if (cannotRead(normalized)) null else sentencesOf(normalized).map { it.codePoints().toArray() }

        override fun make(codepoints: IntArray, speed: Float, sid: Int): FloatArray {
            made.incrementAndGet()
            return FloatArray(codepoints.size * PER_CODEPOINT) { LEVEL }
        }

        override fun makeEach(pieces: List<IntArray>, speed: Float, sid: Int, each: (Int, FloatArray) -> Boolean) {
            eachCalls += pieces.size
            for ((k, p) in pieces.withIndex()) {
                val samples = FloatArray(p.size * PER_CODEPOINT) { LEVEL }
                eachSamples += samples.size
                gate(k)
                if (!each(k, samples)) return
            }
        }

        override fun <T> withParts(block: (VoiceParts) -> T): T? = synchronized(this) { block(this) }
    }

    /** A track the test plays: it takes frames into a buffer of [capacity]; [play] lets them out of the speaker. */
    private inner class HandTrack(private val capacity: Int) : LiveTrack {
        private val lock = Object()
        private var buffer = FloatArray(0)
        private var inBuffer = 0
        private var position = 0L
        private var playing = false
        @Volatile var released = false
        /** Every frame that left the speaker, in order, from the track's first. */
        val heard = FloatList()

        override fun play() = synchronized(lock) { playing = true; lock.notifyAll() }

        override fun write(frames: FloatArray, offset: Int, count: Int): Int = synchronized(lock) {
            var done = 0
            while (done < count) {
                if (released) return if (done > 0) done else -1
                if (!playing) return done
                val room = capacity - inBuffer
                if (room <= 0) {
                    lock.wait(20)
                    continue
                }
                val n = minOf(room, count - done)
                if (buffer.size < inBuffer + n) buffer = buffer.copyOf(capacity)
                System.arraycopy(frames, offset + done, buffer, inBuffer, n)
                inBuffer += n
                done += n
            }
            done
        }

        override fun pause() = synchronized(lock) { playing = false; lock.notifyAll() }

        override fun flush() = synchronized(lock) { inBuffer = 0; position = 0; lock.notifyAll() }

        override fun release() = synchronized(lock) { released = true; lock.notifyAll() }

        override fun timestamp(): PlaybackTruth.Stamp = synchronized(lock) { PlaybackTruth.Stamp(position, nanos.get()) }

        override fun head(): Long = synchronized(lock) { position }

        /** The speaker plays up to [frames] of what is in the buffer, and the clock moves on by what it played. */
        fun play(frames: Int): Int = synchronized(lock) {
            if (!playing) return 0
            val n = minOf(frames, inBuffer)
            if (n == 0) return 0
            heard.add(buffer, 0, n)
            System.arraycopy(buffer, n, buffer, 0, inBuffer - n)
            inBuffer -= n
            position += n
            nanos.addAndGet(n * 1_000_000_000L / RATE)
            lock.notifyAll()
            n
        }
    }

    private inner class HandOutput : LiveOutput {
        override val sizes: TrackSizing.Sizes get() = this@HerVoiceOutTest.sizes
        val tracks: MutableList<HandTrack> = Collections.synchronizedList(mutableListOf())
        override fun open(): LiveTrack = HandTrack(sizes.capacityFrames).also { tracks += it }
        val track: HandTrack? get() = synchronized(tracks) { tracks.lastOrNull() }
    }

    class FloatList {
        private var a = FloatArray(1 shl 16)
        @Volatile var size = 0
            private set

        @Synchronized fun add(src: FloatArray, from: Int, n: Int) {
            if (size + n > a.size) a = a.copyOf(maxOf(a.size * 2, size + n))
            System.arraycopy(src, from, a, size, n)
            size += n
        }

        @Synchronized fun snapshot(): FloatArray = a.copyOf(size)
    }

    // -- driving it -------------------------------------------------------------------------

    /** Lets her voice out of the speaker a block at a time until [done], as a phone would. */
    private fun playUntil(what: String, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!done()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting: $what")
            val played = output.track?.play(sizes.blockFrames) ?: 0
            if (played == 0) Thread.sleep(1)
        }
    }

    /** Lets the speaker take what it would for a while, where her voice may give it nothing (the clock waits for it). */
    private fun tryToPlay() {
        repeat(100) {
            output.track?.play(sizes.blockFrames)
            Thread.sleep(2)
        }
    }

    private fun playFor(seconds: Float) {
        val until = nanos.get() + (seconds * 1e9).toLong()
        playUntil("$seconds s played") { nanos.get() >= until }
    }

    private fun <T> result(d: Deferred<T>): T = runBlocking { withTimeout(10_000) { d.await() } }

    private fun heard(): FloatArray = output.track?.heard?.snapshot() ?: FloatArray(0)

    private fun spokeAloud(): List<SpokeAloud> = told.toList().filterIsInstance<SpokeAloud>()

    private fun herSpells(): List<VoiceOut.Spell> = VoiceOut.since(0).filter { it.id.startsWith("her:") }

    // Where each word of [text] ends in its one clause, in track frames from the clause's start.
    private fun wordEnds(text: String): Map<Int, Int> {
        val normalized = SpeechTextNormalizer.normalize(text, personaVoice = true, lexicon = emptyMap())
        val sentences = voice.read(normalized)!!
        val clauses = PiperClauses.split(sentences)
        assertEquals("one clause", 1, clauses.size)
        val samples = FloatArray(clauses[0].codepoints.size * PER_CODEPOINT) { LEVEL }
        val draw = Resampler(VOICE_RATE, RATE)
        return WordMarks.place(WordMarks.plan(text, clauses, sentences)[0], samples, VOICE_RATE)
            .associate { it.charEnd to draw.frameOf(it.sample) }
    }

    // -- the tests --------------------------------------------------------------------------

    private fun herWith(gate: Nonverbal.Gate) {
        her.release()
        her = HerVoiceOut(output, voice, { 1f }, nanos = { nanos.get() }, wallClock = { WALL + nanos.get() / 1_000_000 }, nonverbalGate = gate)
        her.sink = PerceptSink { told += it }
    }

    @Test
    fun `a typed laugh is played as her laugh sound, after her words, and not said`() {
        voice.sounds = Nonverbal.Sounds(laugh = FloatArray(4_000) { 0.9f }, sigh = FloatArray(4_000) { -0.9f })
        herWith(Nonverbal.Gate(chance = 1f))
        val line = her.enqueue(21, "you are so slow hahaha")
        playUntil("the line is heard to its end") { line.result.isCompleted }
        val sound = heard()
        // Her words are LEVEL (0.5): the laugh is under them (0.8 of it), and it is not louder than the words.
        assertTrue("her words were heard", sound.any { abs(it - LEVEL) < 0.02f })
        val laughLevel = sound.maxOf { abs(it) }
        assertTrue("the laugh sits at about 0.8 of her words: $laughLevel", laughLevel <= LEVEL * 1.15f)
        assertTrue("the laugh is heard after the words", sound.indexOfLast { abs(it - LEVEL * Nonverbal.LAUGH_LEVEL) < 0.05f } > sound.indexOfFirst { abs(it - LEVEL) < 0.02f })
        // "hahaha" was not read out: only "you are so slow" was made.
        assertEquals("you are so slow".length * PER_CODEPOINT, voice.eachSamples.sum())
    }

    @Test
    fun `a typed laugh is said as typed when the gate holds it back`() {
        voice.sounds = Nonverbal.Sounds(laugh = FloatArray(4_000) { 0.9f }, sigh = FloatArray(4_000) { -0.9f })
        herWith(Nonverbal.Gate(chance = 0f))
        val line = her.enqueue(22, "you are so slow hahaha")
        playUntil("the line is heard to its end") { line.result.isCompleted }
        assertEquals("you are so slow hahaha".length * PER_CODEPOINT, voice.eachSamples.sum())
    }

    @Test
    fun `a voice with no sounds says a typed laugh as typed`() {
        herWith(Nonverbal.Gate(chance = 1f))
        val line = her.enqueue(23, "you are so slow hahaha")
        playUntil("the line is heard to its end") { line.result.isCompleted }
        assertEquals("you are so slow hahaha".length * PER_CODEPOINT, voice.eachSamples.sum())
    }

    @Test
    fun `a laugh on its own is the laugh and the line ends with it`() {
        voice.sounds = Nonverbal.Sounds(laugh = FloatArray(4_000) { 0.9f }, sigh = FloatArray(4_000) { -0.9f })
        herWith(Nonverbal.Gate(chance = 1f))
        val line = her.enqueue(24, "hahaha")
        playUntil("the line is heard to its end") { line.result.isCompleted }
        assertTrue("the laugh was heard", heard().any { abs(it) > 0.01f })
        assertEquals(0, voice.eachSamples.size)
    }

    @Test
    fun `a line heard to its end is finished, and her mind is told so on the wall clock`() {
        val text = "the station is near here."
        val line = her.enqueue(11, text)
        playUntil("her line is heard to its end") { line.result.isCompleted }

        assertEquals(SpokenResult(11, text.length, finished = true, trailedOff = false), result(line.result))
        val spoke = spokeAloud().single()
        assertEquals(SpokeAloud(spoke.atMillis, 11, text.length, finished = true, trailedOff = false), spoke)
        assertNear("stamped on the wall clock her mind keeps", WALL + nanos.get() / 1_000_000, spoke.atMillis, 50)
        assertTrue("not on the boot clock", spoke.atMillis > 1_000_000_000_000L)
        assertEquals(11L to text.length, her.heardUntil())
        assertFalse(her.speaking.value)
        val spell = herSpells().single()
        assertNotNull("VoiceOut knows her line ended", spell.endedAt)
        assertEquals(text.length, spell.heardUntil)
        assertTrue("her words were marked", spell.marks.isNotEmpty())
        assertTrue("she was heard", heard().any { abs(it) > 0.4f })
    }

    @Test
    fun `a line trailing off fades at a word's end with no click, and says which word he heard last`() {
        val text = "one two three four five six seven eight nine ten."
        val line = her.enqueue(3, text)
        playUntil("her voice is under way") { her.speaking.value }
        playFor(0.6f)
        her.trailOff()
        playUntil("the line is over") { line.result.isCompleted }
        playFor(0.3f)

        val r = result(line.result)!!
        assertTrue("trailed off", r.trailedOff)
        assertFalse("not finished", r.finished)
        val until = r.heardUntilChar
        assertTrue("heard some of it: $until", until in 1 until text.length - 1)
        assertTrue("at a word's end: <${text.take(until)}>", text[until - 1].isLetter() && !text[until].isLetter())
        assertEquals(SpokeAloud(spokeAloud().single().atMillis, 3, until, finished = false, trailedOff = true), spokeAloud().single())

        val sound = heard()
        val start = sound.indexOfFirst { it > 0.2f }
        val quiet = sound.indexOfLast { it != 0f } + 1
        assertTrue(start in 1 until quiet)
        // Quiet exactly where the word he heard last ends.
        val wordEnd = wordEnds(text).getValue(until)
        assertNear("quiet where the word he heard last ends, in frames of her line", wordEnd.toLong(), (quiet - start).toLong(), 3)
        // Silent from there on: what she was to say after it never came.
        for (i in quiet until sound.size) assertEquals(0f, sound[i])
        // The fade: 100-150 ms down from her full voice, never a step.
        val fadeFrom = (start until quiet).last { abs(sound[it] - LEVEL) < 1e-4f }
        val fadeMillis = (quiet - fadeFrom) * 1000 / RATE
        assertTrue("fade of $fadeMillis ms", fadeMillis in 90..151)
        var step = 0f
        // From past the ring of her voice's own onset (the resampler's reach) to past the quiet.
        for (i in start + 200 until minOf(sound.size, quiet + 100)) step = maxOf(step, abs(sound[i] - sound[i - 1]))
        assertTrue("no click: the largest step is $step", step < 0.002f)

        val spell = herSpells().single()
        assertEquals(until, spell.heardUntil)
        assertNotNull(spell.endedAt)
        assertFalse(her.speaking.value)
    }

    @Test
    fun `a stop drops the lines still waiting with nothing heard, and her voice is quiet at once`() {
        val first = her.enqueue(1, "one two three four five six seven eight nine ten.")
        val second = her.enqueue(2, "and then another line.")
        val third = her.enqueue(3, "and one more after that.")
        playUntil("her voice is under way") { her.speaking.value }
        playFor(0.3f)
        her.stopNow()

        val a = result(first.result)!!
        assertFalse(a.finished)
        assertFalse(a.trailedOff)
        assertTrue(a.heardUntilChar < 20)
        assertEquals(SpokenResult(2, 0, finished = false, trailedOff = false), result(second.result))
        assertEquals(SpokenResult(3, 0, finished = false, trailedOff = false), result(third.result))
        assertEquals(listOf(1L, 2L, 3L), spokeAloud().map { it.lineId })
        assertEquals(listOf(0, 0), spokeAloud().drop(1).map { it.heardUntilChar })

        val before = heard().size
        tryToPlay()
        val after = heard()
        for (i in before until after.size) assertEquals("nothing of hers after the stop", 0f, after[i])
        assertFalse(her.speaking.value)
        assertTrue("no line of hers left playing for her ears", herSpells().all { it.endedAt != null })
    }

    @Test
    fun `a stop while her first clause is being made puts none of it on the track`() {
        val making = CountDownLatch(1)
        val go = CountDownLatch(1)
        voice.gate = { k -> if (k == 0) { making.countDown(); go.await(5, TimeUnit.SECONDS) } }
        val line = her.enqueue(4, "one two three, four five six.")
        assertTrue(making.await(5, TimeUnit.SECONDS))
        her.stopNow()
        go.countDown()

        assertEquals(SpokenResult(4, 0, finished = false, trailedOff = false), result(line.result))
        tryToPlay()
        assertTrue("nothing of hers was heard", heard().all { it == 0f })
        assertFalse(her.speaking.value)
        assertTrue("her ears were never told a line of hers began", herSpells().isEmpty())
        assertEquals(SpokeAloud(spokeAloud().single().atMillis, 4, 0, finished = false, trailedOff = false), spokeAloud().single())
    }

    @Test
    fun `two lines with the same id from two callers are each her own, and both finish`() {
        val a = her.enqueue(5, "the first of them.")
        val b = her.enqueue(5, "and the second one.")
        playUntil("both lines are heard") { a.result.isCompleted && b.result.isCompleted }

        assertEquals(SpokenResult(5, "the first of them.".length, finished = true, trailedOff = false), result(a.result))
        assertEquals(SpokenResult(5, "and the second one.".length, finished = true, trailedOff = false), result(b.result))
        assertEquals(listOf(true, true), spokeAloud().map { it.finished })
        assertEquals("two spells, one each", 2, herSpells().size)
    }

    @Test
    fun `a line that follows hers at once gets the pause between two sentences`() {
        val a = her.enqueue(1, "the first of them.")
        val b = her.enqueue(2, "and the second one.")
        playUntil("both lines are heard") { a.result.isCompleted && b.result.isCompleted }

        val sound = heard()
        val firstStarts = sound.indices.first { sound[it] > 0.2f }
        val firstEnds = (firstStarts until sound.size).first { sound[it] < 0.01f }
        val secondStarts = (firstEnds until sound.size).first { sound[it] > 0.2f }
        val gapMillis = (secondStarts - firstEnds) * 1000L / RATE
        assertNear("the pause two sentences of one breath get", (OwnVoice.SENTENCE_PAUSE_SECONDS * 1000).toLong(), gapMillis, 5)
    }

    @Test
    fun `a line her voice cannot read, read as the line before it ends, leaves her quiet and is handed back`() {
        val reading = CountDownLatch(1)
        val go = CountDownLatch(1)
        voice.cannotRead = { text ->
            text.contains("second").also { other -> if (other) { reading.countDown(); go.await(5, TimeUnit.SECONDS) } }
        }
        val first = her.enqueue(1, "the first of them.")
        val second = her.enqueue(2, "and the second one.")
        assertTrue("the second line is being read", reading.await(5, TimeUnit.SECONDS))
        playUntil("the first line is heard to its end") { first.result.isCompleted }
        go.countDown()

        assertEquals("another voice may say it", false, result(second.accepted))
        assertEquals(null, result(second.result))
        assertFalse("nothing of hers is sounding", her.speaking.value)
        assertEquals("only the line she said is told of: the other is its caller's", listOf(1L), spokeAloud().map { it.lineId })
    }

    @Test
    fun `a line made ahead at the speed it is said at is said from its first clause made ahead`() {
        val text = "one two three, four five six."
        her.prepare(9, text, speed = 0.8f)
        val deadline = System.currentTimeMillis() + 5_000
        while (voice.made.get() < 1 && System.currentTimeMillis() < deadline) Thread.sleep(2)
        assertEquals("its first clause made ahead", 1, voice.made.get())
        Thread.sleep(50)
        // Her first line of all: no line of hers before it says her speed.
        val line = her.enqueue(9, text, speed = 0.8f)
        playUntil("the line is heard") { line.result.isCompleted }

        assertEquals(SpokenResult(9, text.length, finished = true, trailedOff = false), result(line.result))
        assertEquals("only what was not made ahead is made now", listOf(1), voice.eachCalls.toList())
    }

    @Test
    fun `a line made ahead is said from its first clause made ahead`() {
        val text = "one two three, four five six."
        her.prepare(9, text)
        val deadline = System.currentTimeMillis() + 5_000
        while (voice.made.get() < 1 && System.currentTimeMillis() < deadline) Thread.sleep(2)
        assertEquals("its first clause made ahead", 1, voice.made.get())
        Thread.sleep(50)
        val line = her.enqueue(9, text)
        playUntil("the line is heard") { line.result.isCompleted }

        assertEquals(SpokenResult(9, text.length, finished = true, trailedOff = false), result(line.result))
        assertEquals("only what was not made ahead is made now", listOf(1), voice.eachCalls.toList())
    }

    @Test
    fun `release ends her voice's threads and every line`() {
        val line = her.enqueue(6, "one two three four five six seven eight nine ten.")
        playUntil("her voice is under way") { her.speaking.value }
        assertTrue(her.threadsAlive())
        her.release()

        assertFalse(result(line.result)!!.finished)
        val deadline = System.currentTimeMillis() + 5_000
        while (her.threadsAlive() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertFalse("both threads ended", her.threadsAlive())
        assertTrue("the track was let go", output.track!!.released)
        val late = her.enqueue(7, "too late.")
        assertEquals(false, result(late.accepted))
    }

    private fun assertNear(message: String, expected: Long, actual: Long, delta: Long) =
        assertTrue("$message: expected $expected ± $delta, was $actual", abs(expected - actual) <= delta)

    private companion object {
        const val RATE = 48_000
        const val VOICE_RATE = 16_000
        const val PER_CODEPOINT = 480
        const val LEVEL = 0.5f
        const val WALL = 1_763_900_000_000L

        fun sentencesOf(text: String): List<String> =
            Regex("""[^.!?]+[.!?]*""").findAll(text).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()
    }
}
