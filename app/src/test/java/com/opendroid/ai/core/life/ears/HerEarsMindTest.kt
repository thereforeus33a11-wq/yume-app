package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.mind.HeardChunk
import com.opendroid.ai.core.mind.OtherVoice
import com.opendroid.ai.core.mind.Percept
import com.opendroid.ai.core.mind.PerceptSink
import com.opendroid.ai.core.mind.SoundSink
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.core.voice.VoiceOut
import com.opendroid.ai.data.models.LLMConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

/**
 * Her ears with her mind live ([HerEars.mind]), with a fake engine: his speech goes to her
 * mind as percepts on the wall clock, and never as a message (N1, I12: no chat row is made
 * from what the VAD heard); another voice as a count; his settled speech said to her goes to
 * the phone's own mechanics too; "his speech now" and the said-to-her window are told; his
 * voice over hers is left to her reflex; nothing is handed on once the ears pause or close.
 * How he sounds reaches her mind too: the phone's notes with each settled stretch, his sounds
 * with no words by the rule they always went by, and his voice itself as a clip where her brain
 * hears, only his talk to her in his enrolled voice.
 */
class HerEarsMindTest {

    private class FakeEngine : HearingEngine {
        var listener: HearingEngine.Listener? = null
        override val isOpen: Boolean get() = listener != null
        override fun open(listener: HearingEngine.Listener): HearingEngine.Closed? {
            this.listener = listener
            return null
        }
        override fun pause() = Unit
        override fun resume() = Unit
        override fun close() {
            listener = null
        }
    }

    private val utc = TimeZone.getTimeZone("UTC")
    private var wall = 1_800_000_000_000L
    private var mono = 5_000_000L
    private lateinit var dir: File
    private val engine = FakeEngine()
    private val engines = object : EarsEngines {
        override fun pick(config: LLMConfig, othersMayTalk: () -> Boolean): EarsEngines.Pick = EarsEngines.Pick.Engine(engine, "fake")
    }
    private lateinit var ears: HerEars
    private val percepts = ArrayList<Percept>()
    private val said = ArrayList<String>()
    private val forPhone = ArrayList<Pair<String, HeardAloud>>()
    private var cutOff = 0
    private val config = LLMConfig(personaOwnLife = true, personaOpenMic = true)
    private val awake = EarsGate.Input(switchedOn = true, awake = true, permitted = true, micHeld = true)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("her-ears-mind").toFile()
        ears = HerEars(engines, Overheard { wall }, HerLog({ File(dir, "her_log.json") }, { wall }), { wall }, { utc })
        ears.room = object : HerEars.Room {
            override fun saidToHer(text: String, aloud: HeardAloud) {
                said += text
            }
            override fun forThePhone(text: String, aloud: HeardAloud) {
                forPhone += text to aloud
            }
            override fun overHer() {
                cutOff++
            }
        }
        ears.mind = PerceptSink { percepts += it }
        VoiceOut.clock = { mono }
        VoiceOut.clear()
        ChatInFront.shown(false)
        ears.apply(awake, config)
    }

    @After
    fun tearDown() {
        VoiceOut.clear()
        VoiceOut.clock = { System.nanoTime() / 1_000_000 }
        ChatInFront.shown(false)
        dir.deleteRecursively()
    }

    private val listener get() = engine.listener!!

    // A reading of the last [millis] ms, the newest 2 s of it new.
    private fun piece(text: String?, settled: Boolean = false, millis: Long = 6_000, voice: Voice = Voice.HIM, others: List<LongRange> = emptyList(), stretch: Long = 1) =
        HeardPiece(stretch, mono - millis, mono, if (settled) mono - millis else mono - 2_000, text, "en", settled, false, voice, others, millis)

    @Test
    fun `with her mind live the ears take his speech as it comes`() {
        assertTrue(listener.continuous)
        ears.mind = null
        assertFalse(listener.continuous)
    }

    @Test
    fun `his speech reaches her mind as it comes, on the wall clock, and is never a message`() {
        listener.piece(piece("so I was thinking we could"))
        mono += 2_000
        wall += 2_000
        listener.piece(piece("we could go to the station", settled = true, millis = 8_000))
        assertEquals(2, percepts.size)
        val first = percepts[0] as HeardChunk
        assertFalse(first.settled)
        assertEquals(wall - 2_000 - 2_000, first.atMillis)
        assertEquals(wall - 2_000 - 6_000, first.sinceMillis)
        assertEquals(wall - 2_000, first.endMillis)
        val second = percepts[1] as HeardChunk
        assertTrue(second.settled)
        assertEquals(wall - 8_000, second.sinceMillis)
        // N1, I12: no chat row is made from what was heard; nothing waited for him to finish.
        assertTrue(said.isEmpty())
    }

    @Test
    fun `a whole stretch from another engine reaches her mind settled, not as a message`() {
        listener.heard(Heard(mono - 3_000, mono, Voice.HIM, 0.7f, "turn it down", "en", overHer = false))
        assertTrue((percepts.single() as HeardChunk).settled)
        assertTrue(said.isEmpty())
    }

    @Test
    fun `another voice is a count of seconds for her mind, and never its words`() {
        listener.piece(piece(null, others = listOf((mono - 3_000) until (mono - 1_000))))
        assertEquals(listOf(OtherVoice(wall - 3_000, wall - 1_000)), percepts)
        assertEquals(2, ears.status.value.othersSeconds)
        listener.heard(Heard(mono - 1_000, mono, Voice.OTHER, 0.1f, null, null, overHer = false))
        assertTrue(percepts.last() is OtherVoice)
        assertTrue(said.isEmpty())
    }

    @Test
    fun `his settled speech said to her goes to the phone's own mechanics, his enrolled voice only as his`() {
        // Said to her by name.
        listener.piece(piece("yume, yes do it", settled = true))
        val (text, aloud) = forPhone.single()
        assertEquals("yume, yes do it", text)
        assertTrue(aloud.provenHis)
        assertEquals(EarsRouting.Why.NAME, aloud.why)
        // A trailing reading is never for the phone: it is not final.
        listener.piece(piece("yume, no"))
        assertEquals(1, forPhone.size)
        // Not said to her: her mind has it, the phone does nothing with it.
        listener.piece(piece("where are my keys", settled = true))
        assertEquals(1, forPhone.size)
        // Before enrolment it may be anyone's: talk only.
        listener.piece(piece("yume, yes", settled = true, voice = Voice.NOT_ENROLLED))
        assertFalse(forPhone.last().second.provenHis)
        assertTrue(forPhone.last().second.talkOnly)
        assertTrue(said.isEmpty())
    }

    private val laughing = HowItSounded.judge(null, Tone.HAPPY, listOf(SoundEvent.LAUGHTER), words = 4, language = "en", usual = null)

    @Test
    fun `a settled stretch reaches her mind with the phone's notes on how it sounded, and the phone's mechanics get them too`() {
        listener.piece(HeardPiece(1, mono - 4_000, mono, mono - 4_000, "yume, yes do it", "en", true, false, Voice.HIM, emptyList(), 4_000, sound = laughing))
        val chunk = percepts.single() as HeardChunk
        assertEquals(listOf("laughing", "the phone guessed it sounded happy"), chunk.how)
        assertEquals(listOf("laughing", "the phone guessed it sounded happy"), forPhone.single().second.how)
        // A reading still coming has none: its seconds are read again.
        listener.piece(piece("and another thing"))
        assertEquals(null, (percepts.last() as HeardChunk).how)
    }

    /** Her mind's timeline, as her ears see it: what was offered as sound, and when they said none comes. */
    private class FakeSound(private val order: MutableList<Any>) : SoundSink {
        class Offer(val at: Long, val end: Long, val bytes: ByteArray, val format: String)

        val offers = ArrayList<Offer>()
        var offs = 0
        val whys = ArrayList<String>()
        var offAt = 0L
        override fun offerSound(atMillis: Long, endMillis: Long, bytes: ByteArray, format: String): Long? {
            val offer = Offer(atMillis, endMillis, bytes.copyOf(), format)
            offers += offer
            order += offer
            return offers.size.toLong()
        }

        override fun soundOff(atMillis: Long, why: String) {
            offs++
            whys += why
            offAt = atMillis
        }
    }

    private val hearing: LLMConfig = HerBrain.move(BuildDefaults.fresh().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "k")))
        .copy(personaChatModel = "xiaomi-mimo-v2-5", personaChatHearsAudio = true, personaOwnLife = true, personaOpenMic = true)

    private fun clip() = FloatArray(32_000) { 0.1f }

    // A reading of the last 6 s whose newest 2 s are kept as his voice itself, as the engine keeps them for a brain that hears.
    private fun withClip(text: String, clip: FloatArray, voice: Voice = Voice.HIM, stretch: Long = 1) =
        HeardPiece(stretch, mono - 6_000, mono, mono - 2_000, text, "en", false, false, voice, emptyList(), 6_000, clip = clip, clipFrom = mono - 2_000)

    @Test
    fun `his talk to her in his enrolled voice goes to her mind as sound where her brain hears, as the WAV clip it went as before`() {
        val order = ArrayList<Any>()
        val sound = FakeSound(order)
        ears.mind = PerceptSink { order += it }
        ears.mindSound = sound
        ears.apply(awake, hearing)
        ChatInFront.shown(true)
        val his = clip()
        listener.piece(withClip("so I was thinking", his))
        val offer = sound.offers.single()
        // The newest 2 s, on the wall clock her mind keeps, in the encoding his spoken message carried.
        assertEquals(wall - 2_000, offer.at)
        assertEquals(wall, offer.end)
        assertEquals("wav", offer.format)
        assertTrue(offer.bytes.contentEquals(HeardClip.wavBytes(clip())))
        // The sound before its reading, so her next beat finds them together; and the ears keep nothing of it (I6).
        assertTrue(order[0] is FakeSound.Offer)
        assertTrue(order[1] is HeardChunk)
        assertTrue(his.all { it == 0f })
        assertEquals(0, sound.offs)
    }

    @Test
    fun `what he says to someone else, a voice not enrolled, and anything once the ears pause never go as sound, and every clip is zeroed`() {
        val sound = FakeSound(ArrayList())
        ears.mindSound = sound
        ears.apply(awake, hearing)
        // Not to her (no name, her chat not in front, no talk with her going on): the phone's transcript only.
        val overheard = clip()
        listener.piece(withClip("where are my keys", overheard))
        assertEquals(1, percepts.size)
        assertFalse((percepts.single() as HeardChunk).toHer)
        assertTrue(sound.offers.isEmpty())
        assertTrue(overheard.all { it == 0f })
        // Before his voice is enrolled the voice could be anyone's, whatever the engine kept.
        val anyone = clip()
        listener.piece(withClip("yume, are you there", anyone, voice = Voice.NOT_ENROLLED, stretch = 2))
        assertTrue(sound.offers.isEmpty())
        assertTrue(anyone.all { it == 0f })
        // Neither is a reason to tell her that no sound comes: his talk to her still goes as sound.
        assertEquals(0, sound.offs)
        // Paused (the microphone is lent): nothing is handed on, and the clip goes nowhere.
        val l = listener
        ears.lend(true)
        val late = clip()
        l.piece(withClip("yume, listen", late, stretch = 3))
        assertTrue(sound.offers.isEmpty())
        assertTrue(late.all { it == 0f })
        ears.lend(false)
        // With no mind's timeline to take it, nothing is made of it either.
        ears.mindSound = null
        val nowhere = clip()
        listener.piece(withClip("yume, listen", nowhere, stretch = 4))
        assertTrue(nowhere.all { it == 0f })
    }

    @Test
    fun `where his voice cannot go as sound her mind is told so - his settings, or mobile data without a small clip`() {
        val sound = FakeSound(ArrayList())
        ears.mindSound = sound
        ChatInFront.shown(true)
        // Her brain takes no sound as he has it set (the config of this test's start): told, and nothing offered.
        val kept = clip()
        listener.piece(withClip("so I was thinking", kept))
        assertTrue(sound.offers.isEmpty())
        assertEquals(1, sound.offs)
        assertEquals(StreamSound.OFF_HIS_SETTINGS, sound.whys.last())
        assertEquals(wall, sound.offAt)
        assertTrue(kept.all { it == 0f })
        // Her brain hears, but he is on mobile data with "Slower on mobile data" on: a WAV file is too many bytes (decision 8).
        ears.apply(awake, hearing)
        ears.onMobileData = { true }
        listener.piece(withClip("so I was thinking we", clip()))
        assertTrue(sound.offers.isEmpty())
        assertEquals(2, sound.offs)
        assertEquals(StreamSound.OFF_MOBILE_DATA, sound.whys.last())
        // Where the ears probe found her brain hears Ogg Opus and the phone can make it, it goes as that, on mobile data too.
        val found = EarsProbe.withRecord(hearing, EarsProbe.Record("xiaomi-mimo-v2-5", EarsProbe.Format.OGG_OPUS, EarsProbe.Result.HEARD, 1L, "ogg", 200, 900, 800L, 300L))
        ears.apply(awake, found)
        ears.opus = { pcm -> ByteArray(8) { 7 } + ByteArray(pcm.size / 1_000) }
        listener.piece(withClip("so I was thinking we could", clip()))
        assertEquals("ogg", sound.offers.single().format)
        assertEquals(7.toByte(), sound.offers.single().bytes[0])
        assertEquals(2, sound.offs)
        // A network that cannot be read is taken for mobile data: the side that sends less.
        ears.apply(awake, hearing)
        ears.onMobileData = { error("no network to read") }
        listener.piece(withClip("so I was thinking we could go", clip()))
        assertEquals(1, sound.offers.size)
        assertEquals(3, sound.offs)
        // An encoder that breaks leaves no clip, and she is told that too; no word of it is logged.
        ears.apply(awake, found)
        ears.onMobileData = { false }
        ears.opus = { error("the encoder broke") }
        val broken = clip()
        listener.piece(withClip("so I was thinking we could go to", broken))
        assertEquals(1, sound.offers.size)
        assertEquals(StreamSound.OFF_NOT_MADE, sound.whys.last())
        assertTrue(broken.all { it == 0f })
        // What her next beat is told is plain and lower case, with no machine words.
        listOf(StreamSound.OFF_HIS_SETTINGS, StreamSound.OFF_MOBILE_DATA, StreamSound.OFF_NOT_MADE).forEach { why ->
            assertEquals(why, why.lowercase())
            listOf("token", "window", "context", "prompt", "cache", "codec", "encoder", "format", "model", "wav", "opus").forEach { assertFalse(why.contains(it)) }
        }
    }

    @Test
    fun `a sound of his with no words reaches her mind as a sound, by the rule it always went by, and is never a message`() {
        val laugh = HowItSounded.judge(null, null, listOf(SoundEvent.LAUGHTER), 0, null, null)
        // His enrolled voice: his.
        listener.heard(Heard(mono - 1_400, mono, Voice.HIM, 0.7f, null, null, overHer = false, sound = laugh, kind = Kind.SOUND))
        val his = percepts.single() as HeardChunk
        assertEquals(HeardChunk.NoWords.HIS, his.noWords)
        assertEquals(listOf("laughing"), his.how)
        assertEquals(wall - 1_400, his.atMillis)
        assertFalse(his.toHer)
        // Too short to tell whose, and not right after a line of hers: counted only.
        listener.heard(Heard(mono - 600, mono, Voice.UNSURE, null, null, null, overHer = false, sound = laugh, kind = Kind.SOUND))
        assertEquals(1, percepts.size)
        // Another voice's is counted only, never told (the other-voice rule).
        listener.heard(Heard(mono - 1_400, mono, Voice.OTHER, 0.1f, null, null, overHer = false, sound = HowItSounded.ofAnother(listOf(SoundEvent.LAUGHTER), null), kind = Kind.SOUND))
        assertEquals(1, percepts.size)
        // Right after a line of hers, one whose voice cannot be told is a sound near the phone.
        VoiceOut.started("line", "they are on the table")
        mono += 1_000
        VoiceOut.ended("line")
        mono += 2_000
        wall += 3_000
        listener.heard(Heard(mono - 600, mono, Voice.UNSURE, null, null, null, overHer = false, sound = laugh, kind = Kind.SOUND))
        assertEquals(HeardChunk.NoWords.NEAR, (percepts.last() as HeardChunk).noWords)
        // Before his voice is enrolled the same holds, and never as his.
        listener.heard(Heard(mono - 600, mono, Voice.NOT_ENROLLED, null, null, null, overHer = false, sound = laugh, kind = Kind.SOUND))
        assertEquals(HeardChunk.NoWords.NEAR, (percepts.last() as HeardChunk).noWords)
        assertEquals(3, percepts.size)
        // None of it is a message, a row or a word for the phone's mechanics.
        assertTrue(said.isEmpty())
        assertTrue(forPhone.isEmpty())
    }

    @Test
    fun `his speech to her keeps her with him for 30 s after it, for her tempo`() {
        assertEquals(0L, ears.saidToHerUntil.value)
        listener.piece(piece("where are my keys", settled = true))
        assertEquals(0L, ears.saidToHerUntil.value)
        // Within 30 s after her voice ended: said to her.
        VoiceOut.started("line", "they are on the table")
        mono += 1_000
        VoiceOut.ended("line")
        mono += 3_000
        wall += 4_000
        listener.piece(piece("oh thanks", settled = true, millis = 1_500))
        assertEquals(wall + EarsRouting.AFTER_HER_MILLIS, ears.saidToHerUntil.value)
    }

    @Test
    fun `his speech now is told while the ears hear, and is false once they pause or close`() {
        listener.hisSpeech(true)
        assertTrue(ears.hisSpeechNow.value)
        listener.hisSpeech(false)
        assertFalse(ears.hisSpeechNow.value)
        listener.hisSpeech(true)
        ears.lend(true)
        assertFalse(ears.hisSpeechNow.value)
        // Paused, the engine's word does not hold.
        listener.hisSpeech(true)
        assertFalse(ears.hisSpeechNow.value)
        ears.lend(false)
        listener.hisSpeech(true)
        ears.apply(awake.copy(awake = false), config)
        assertFalse(ears.hisSpeechNow.value)
    }

    @Test
    fun `his voice over hers is left to her reflex, not cut by the ears`() {
        listener.overHer()
        assertEquals(0, cutOff)
        ears.mind = null
        listener.overHer()
        assertEquals(1, cutOff)
    }

    @Test
    fun `nothing heard is handed on once the ears have paused or closed`() {
        val l = listener
        ears.lend(true)
        l.piece(piece("are you there", settled = true))
        ears.lend(false)
        ears.apply(awake.copy(awake = false), config)
        l.piece(piece("are you there", settled = true))
        assertTrue(percepts.isEmpty())
        assertTrue(forPhone.isEmpty())
    }

    @Test
    fun `the rules the ears go by are shown, and on earbuds the card says she hears him over her voice`() {
        listener.mode(HearingMode(EarsOutput.EARBUDS))
        assertEquals(EarsOutput.EARBUDS, ears.mode.value?.output)
        assertEquals(EarsOutput.EARBUDS, ears.status.value.output)
        assertTrue(HerEars.statusLine(ears.status.value, utc)!!.contains("earbuds: she hears you over her voice"))
        listener.mode(HearingMode.LOUDSPEAKER)
        assertFalse(HerEars.statusLine(ears.status.value, utc)!!.contains("earbuds"))
        val l = listener
        ears.apply(awake.copy(awake = false), config)
        assertEquals(null, ears.mode.value)
        // A word from the engine that comes after they closed is not kept, and neither is his speech now.
        l.mode(HearingMode(EarsOutput.EARBUDS))
        assertEquals(null, ears.mode.value)
        l.hisSpeech(true)
        assertFalse(ears.hisSpeechNow.value)
    }

    @Test
    fun `without her mind his settled stretch is still talk to her the old way`() {
        ears.mind = null
        listener.heard(Heard(mono - 2_000, mono, Voice.NOT_ENROLLED, null, "hello there", "en", overHer = false))
        ChatInFront.shown(true)
        listener.heard(Heard(mono - 2_000, mono, Voice.NOT_ENROLLED, null, "hello there", "en", overHer = false))
        assertEquals(listOf("hello there"), said)
        assertTrue(percepts.isEmpty())
    }

    @Test
    fun `before his voice is enrolled she overhears nothing, only a stretch said to her reaches her mind, all of it`() {
        // Talk in the room, not to her: counted once it settles, never handed on.
        listener.piece(piece("did you feed the cat", voice = Voice.NOT_ENROLLED, stretch = 1))
        listener.piece(piece("did you feed the cat yet", settled = true, voice = Voice.NOT_ENROLLED, stretch = 1))
        assertTrue(percepts.isEmpty())
        assertEquals(6, ears.status.value.othersSeconds)
        // Her name in it: that piece and the rest of its stretch reach her.
        listener.piece(piece("yume, are you", voice = Voice.NOT_ENROLLED, stretch = 2))
        listener.piece(piece("are you awake", voice = Voice.NOT_ENROLLED, stretch = 2))
        assertEquals(2, percepts.size)
        // A stretch soon after, within the window his talk to her keeps open, reaches her too.
        mono += 3_000
        wall += 3_000
        listener.piece(piece("i made tea", settled = true, millis = 1_500, voice = Voice.NOT_ENROLLED, stretch = 3))
        assertEquals(3, percepts.size)
        // A whole stretch from another engine goes by the same rule.
        mono += 60_000
        wall += 60_000
        listener.heard(Heard(mono - 2_000, mono, Voice.NOT_ENROLLED, null, "the game starts at nine", "en", overHer = false))
        assertEquals(3, percepts.size)
        assertTrue(said.isEmpty())
    }
}
