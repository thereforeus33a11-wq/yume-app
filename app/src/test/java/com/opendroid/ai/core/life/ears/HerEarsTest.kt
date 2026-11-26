package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.voice.VoiceOut
import com.opendroid.ai.data.models.LLMConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

/**
 * Her ears' lifecycle and what becomes of what they hear, with a fake engine: open while she
 * is awake and the switch is on, closed and cleared on sleep and switch-off, paused for a
 * call and push-to-talk; what is said to her becomes a message with how it sounded, his voice
 * not to her is overheard, others are counted; his voice over hers stops her; and nothing
 * heard reaches a file or the log (I6, I8).
 */
class HerEarsTest {

    private class FakeEngine : HearingEngine {
        var listener: HearingEngine.Listener? = null
        var opens = 0
        var closes = 0
        var pauses = 0
        var resumes = 0
        var refuse: HearingEngine.Closed? = null
        override val isOpen: Boolean get() = listener != null
        override fun open(listener: HearingEngine.Listener): HearingEngine.Closed? {
            refuse?.let { return it }
            opens++
            this.listener = listener
            return null
        }
        override fun pause() { pauses++ }
        override fun resume() { resumes++ }
        override fun close() {
            closes++
            listener = null
        }
    }

    private class Said(val text: String, val aloud: HeardAloud)

    private val utc = TimeZone.getTimeZone("UTC")
    private var wall = 1_800_000_000_000L
    private var mono = 5_000_000L
    private val minute = 60_000L
    private val hour = 60 * minute
    private lateinit var dir: File
    private lateinit var log: HerLog
    private val overheard = Overheard { wall }
    private val engine = FakeEngine()
    private var pick: (LLMConfig) -> EarsEngines.Pick = { EarsEngines.Pick.Engine(engine, "fake:" + it.personaEarsModel) }
    private val engines = object : EarsEngines {
        override fun pick(config: LLMConfig, othersMayTalk: () -> Boolean): EarsEngines.Pick = pick(config)
    }
    private lateinit var ears: HerEars
    private val said = ArrayList<Said>()
    private var cutOff = 0
    private var broughtSooner = 0
    private val config = LLMConfig(personaOwnLife = true, personaOpenMic = true)
    private val awake = EarsGate.Input(switchedOn = true, awake = true, permitted = true, micHeld = true)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("her-ears").toFile()
        log = HerLog({ File(dir, "her_log.json") }, { wall })
        ears = HerEars(engines, overheard, log, { wall }, { utc })
        ears.room = object : HerEars.Room {
            override fun saidToHer(text: String, aloud: HeardAloud) {
                said += Said(text, aloud)
            }
            override fun overHer() {
                cutOff++
            }
            override fun heardHimAfterQuiet() {
                broughtSooner++
            }
        }
        VoiceOut.clock = { mono }
        VoiceOut.clear()
        ChatInFront.shown(false)
    }

    @After
    fun tearDown() {
        VoiceOut.clear()
        VoiceOut.clock = { System.nanoTime() / 1_000_000 }
        dir.deleteRecursively()
    }

    private fun heard(text: String?, voice: Voice = Voice.NOT_ENROLLED, millis: Long = 2_000, kind: Kind = Kind.SPEECH, sound: HowItSounded? = null) =
        Heard(mono - millis, mono, voice, null, text, "en", false, sound, kind)

    private fun hear(h: Heard) = engine.listener!!.heard(h)

    @Test
    fun `the ears open while every gate holds, once, and not before`() {
        ears.apply(awake.copy(switchedOn = false), config)
        assertEquals(0, engine.opens)
        assertEquals(HerEars.State.CLOSED, ears.status.value.state)
        assertFalse(ears.holdsTheMic)
        ears.apply(awake, config)
        ears.apply(awake, config)
        assertEquals(1, engine.opens)
        assertTrue(ears.isOpen)
        assertEquals(wall, ears.status.value.openSince)
        // A change of recogniser opens them anew.
        ears.apply(awake, config.copy(personaEarsModel = "MOONSHINE"))
        assertEquals(1, engine.closes)
        assertEquals(2, engine.opens)
    }

    @Test
    fun `she lies down to sleep, so the ears close and what they overheard is cleared`() {
        ears.apply(awake, config)
        hear(heard("where did I put my keys", Voice.HIM))
        assertEquals(1, overheard.size())
        ears.apply(awake.copy(awake = false), config)
        assertEquals(1, engine.closes)
        assertEquals(0, overheard.size())
        assertEquals(HerEars.State.CLOSED, ears.status.value.state)
        assertEquals(EarsGate.Closed.ASLEEP.words, ears.status.value.why)
        assertEquals("Ears: off (she is asleep); heard you 1 time today (0 to her).", HerEars.statusLine(ears.status.value, utc))
    }

    @Test
    fun `the switch going off closes and clears them, and the status card says nothing more`() {
        ears.apply(awake, config)
        hear(heard("where did I put my keys", Voice.HIM))
        ears.apply(awake.copy(switchedOn = false), config.copy(personaOpenMic = false))
        assertEquals(0, overheard.size())
        assertFalse(engine.isOpen)
        assertNull(HerEars.statusLine(ears.status.value, utc))
    }

    @Test
    fun `a phone call pauses them and they come back after it`() {
        ears.apply(awake, config)
        ears.apply(awake.copy(inCall = true), config)
        assertEquals(1, engine.pauses)
        assertEquals(HerEars.State.PAUSED, ears.status.value.state)
        assertEquals("a phone call", ears.status.value.why)
        assertTrue(ears.holdsTheMic)
        ears.apply(awake, config)
        assertEquals(1, engine.resumes)
        assertTrue(ears.isOpen)
        // A call while they are closed does not open them.
        ears.apply(awake.copy(awake = false), config)
        ears.apply(awake.copy(inCall = true), config)
        assertEquals(1, engine.opens)
    }

    @Test
    fun `a low battery off the charger pauses them, and charger only closes them off it`() {
        ears.apply(awake, config)
        ears.apply(awake.copy(batteryPercent = 15, charging = false), config)
        assertEquals(1, engine.pauses)
        ears.apply(awake.copy(onlyCharging = true, charging = false), config.copy(personaOpenMicOnlyCharging = true))
        assertFalse(engine.isOpen)
        assertEquals(EarsGate.Closed.NOT_CHARGING.words, ears.status.value.why)
    }

    @Test
    fun `push-to-talk borrows the microphone and gives it back, but not into a call`() {
        ears.apply(awake, config)
        ears.lend(true)
        assertEquals(1, engine.pauses)
        assertEquals(EarsGate.Paused.MIC_LENT.words, ears.status.value.why)
        ears.lend(false)
        assertEquals(1, engine.resumes)
        ears.lend(true)
        ears.apply(awake.copy(inCall = true), config)
        ears.lend(false)
        assertEquals(2, engine.pauses)
        assertEquals(1, engine.resumes)
    }

    @Test
    fun `what was still on its way when they closed or paused goes nowhere`() {
        ears.apply(awake, config)
        val late = engine.listener!!
        // A call pauses them: a result that was in flight is handed on nowhere.
        ears.apply(awake.copy(inCall = true), config)
        late.heard(heard("yume, are you there"))
        late.heard(heard("where are my keys", Voice.HIM))
        assertTrue(said.isEmpty())
        assertEquals(0, overheard.size())
        ears.apply(awake, config)
        // She lies down: what was cleared stays cleared, and nothing wakes her.
        ears.apply(awake.copy(awake = false), config)
        late.heard(heard("yume, are you there"))
        late.heard(heard("where are my keys", Voice.HIM))
        assertTrue(said.isEmpty())
        assertEquals(0, overheard.size())
        assertEquals(0, ears.status.value.toHer)
    }

    @Test
    fun `after the service went away nothing opens them until it starts again`() {
        ears.apply(awake, config)
        ears.shutDown()
        assertFalse(engine.isOpen)
        // A look of the service that was already on its way.
        ears.apply(awake, config)
        assertFalse(engine.isOpen)
        assertEquals(1, engine.opens)
        ears.startUp()
        ears.apply(awake, config)
        assertTrue(engine.isOpen)
    }

    @Test
    fun `mute is kept, so a restart within the hour keeps them closed`() {
        val kept = HerEars.MuteKeep.Memory()
        val first = HerEars(engines, overheard, log, { wall }, { utc }, kept)
        first.apply(awake, config)
        first.mute(wall + EarsGate.MUTE_MILLIS)
        first.shutDown()
        engine.close()
        // The service starts again: a new ears, the same keep.
        val again = HerEars(engines, overheard, log, { wall }, { utc }, kept)
        again.apply(awake, config)
        assertFalse(engine.isOpen)
        assertEquals(EarsGate.Closed.MUTED.words, again.status.value.why)
        wall += EarsGate.MUTE_MILLIS
        again.apply(awake, config)
        assertTrue(engine.isOpen)
    }

    @Test
    fun `mute closes them for an hour`() {
        ears.apply(awake, config)
        ears.mute(wall + EarsGate.MUTE_MILLIS)
        ears.apply(awake, config)
        assertFalse(engine.isOpen)
        assertEquals(EarsGate.Closed.MUTED.words, ears.status.value.why)
        wall += EarsGate.MUTE_MILLIS
        ears.apply(awake, config)
        assertTrue(engine.isOpen)
    }

    @Test
    fun `what is said to her becomes a message to her, carrying how it sounded`() {
        ears.apply(awake, config)
        val how = HowItSounded(null, listOf(SoundEvent.LAUGHTER), Manner.ORDINARY, null, null, null, null, null, null, null, null)
        hear(heard("yume, what are you doing", sound = how))
        assertEquals(1, said.size)
        assertEquals("yume, what are you doing", said[0].text)
        assertTrue(said[0].aloud.fromHim)
        assertFalse(said[0].aloud.enrolled)
        assertEquals(listOf("laughing"), said[0].aloud.how)
        // Not said to her, before enrolment: counted only.
        hear(heard("pass the salt", millis = 12_000))
        assertEquals(1, said.size)
        assertEquals(12_000L, overheard.take()!!.anyoneMillis)
    }

    @Test
    fun `within 30 s after her line he is talking to her`() {
        ears.apply(awake, config)
        VoiceOut.started("line", "kyou wa egg wo yonda")
        mono += 3_000
        VoiceOut.ended("line")
        mono += 10_000
        hear(heard("and what did you think of it"))
        assertEquals(1, said.size)
        assertEquals(EarsRouting.Why.AFTER_HER, said[0].aloud.why)
    }

    @Test
    fun `his voice not said to her is overheard, in memory only, and others are counted`() {
        ears.apply(awake, config)
        hear(heard("where are my keys", Voice.HIM))
        hear(heard(null, Voice.OTHER, millis = 6 * minute))
        hear(heard(null, Voice.HIM, millis = 800, kind = Kind.SOUND))
        assertTrue(said.isEmpty())
        val taken = overheard.take()!!
        assertEquals(listOf("where are my keys", null), taken.lines.map { it.text })
        assertEquals(6 * minute, taken.othersMillis)
        assertEquals(1, ears.status.value.heardHim)
        assertEquals(0, ears.status.value.toHer)
        assertEquals(360, ears.status.value.othersSeconds)
    }

    @Test
    fun `another voice is counted for the seconds it talked, not the time between its first and last`() {
        ears.apply(awake, config)
        // A child in second 1 and in second 8 of one stretch, with his talk between: two parts of 1 s.
        hear(Heard(mono - 9_000, mono - 8_000, Voice.OTHER, null, null, null, false))
        hear(Heard(mono - 2_000, mono - 1_000, Voice.OTHER, null, null, null, false))
        // Pieces joined around his speech: 0-10 s, of which 2 s were the other voice's.
        hear(Heard(mono - 10_000, mono, Voice.OTHER, null, null, null, false, millis = 2_000))
        assertEquals(4_000L, overheard.take()!!.othersMillis)
        assertEquals(4, ears.status.value.othersSeconds)
    }

    @Test
    fun `another voice talks to her only while he lets it, marked as not his`() {
        ears.apply(awake, config)
        hear(heard("yume, hello", Voice.OTHER))
        assertTrue(said.isEmpty())
        ears.apply(awake, config.copy(personaEarsOthersMayTalk = true))
        hear(heard("yume, hello", Voice.OTHER))
        assertEquals(1, said.size)
        assertFalse(said[0].aloud.fromHim)
    }

    @Test
    fun `his voice over hers stops her`() {
        ears.apply(awake, config)
        engine.listener!!.overHer()
        assertEquals(1, cutOff)
    }

    @Test
    fun `his voice after a long quiet brings her next moment sooner, at most once in two hours, never for talk to her`() {
        ears.apply(awake, config)
        hear(heard("hm", Voice.HIM))
        assertEquals(0, broughtSooner)
        wall += 2 * hour
        hear(heard("yume, are you there", Voice.HIM))
        assertEquals(0, broughtSooner)
        wall += 2 * hour
        hear(heard("where are my keys", Voice.HIM))
        assertEquals(1, broughtSooner)
        wall += 3 * hour
        hear(heard("found them", Voice.HIM))
        assertEquals(2, broughtSooner)
        wall += 30 * minute
        hear(heard("ok", Voice.HIM))
        assertEquals(2, broughtSooner)
        // The rule itself.
        assertTrue(HerEars.bringsHerSooner(wall - 2 * hour, 0, wall))
        assertFalse(HerEars.bringsHerSooner(wall - 2 * hour + 1, 0, wall))
        assertFalse(HerEars.bringsHerSooner(wall - 3 * hour, wall - hour, wall))
        assertFalse(HerEars.bringsHerSooner(0, 0, wall))
    }

    @Test
    fun `an engine that cannot open leaves them closed with why, tried again after a while`() {
        engine.refuse = HearingEngine.Closed.LOAD_FAILED
        ears.apply(awake, config)
        assertEquals(HerEars.State.CLOSED, ears.status.value.state)
        assertEquals(HearingEngine.Closed.LOAD_FAILED.words, ears.status.value.why)
        engine.refuse = null
        ears.apply(awake, config)
        assertFalse(engine.isOpen)
        wall += HerEars.RETRY_MILLIS
        ears.apply(awake, config)
        assertTrue(engine.isOpen)
        // An engine that stops by itself: closed with why.
        engine.listener!!.failed(HearingEngine.Closed.MIC_UNAVAILABLE)
        assertEquals(HearingEngine.Closed.MIC_UNAVAILABLE.words, ears.status.value.why)
    }

    @Test
    fun `without an engine that stays on the phone the ears stay closed, with what to do`() {
        pick = { EarsEngines.Pick.None(EarsEngines.NO_ENGINE) }
        ears.apply(awake, config)
        assertEquals(0, engine.opens)
        assertEquals(EarsEngines.NO_ENGINE, ears.status.value.why)
        assertFalse(ears.holdsTheMic)
    }

    @Test
    fun `the engine order is sherpa with its models, else only a recogniser that stays on the phone`() {
        assertEquals(EarsEngines.Choice.SHERPA, EarsEngines.choose(modelsReady = true, onDeviceAvailable = false))
        assertEquals(EarsEngines.Choice.SHERPA, EarsEngines.choose(modelsReady = true, onDeviceAvailable = true))
        // The phone's own recogniser chimes on every start: never her ears, even where it stays on the phone.
        assertEquals(EarsEngines.Choice.NONE, EarsEngines.choose(modelsReady = false, onDeviceAvailable = true))
        assertEquals(EarsEngines.Choice.NONE, EarsEngines.choose(modelsReady = false, onDeviceAvailable = false))
    }

    @Test
    fun `one log entry a day, counts only`() {
        ears.apply(awake, config)
        hear(heard("yume, hi"))
        wall += 30 * minute
        ears.apply(awake, config)
        hear(heard("yume, look"))
        ears.shutDown()
        val days = log.entries().filter { it.kind == HerLog.Kind.EARS_DAY }
        assertEquals(1, days.size)
        assertEquals(2, days.single().counts[EarsDay.TO_HER])
        assertEquals(30, days.single().counts[EarsDay.OPEN_MINUTES])
        // The next day has an entry of its own (the service started again).
        wall += 24 * hour
        ears.startUp()
        ears.apply(awake, config)
        hear(heard("yume, morning"))
        ears.shutDown()
        assertEquals(2, log.entries().count { it.kind == HerLog.Kind.EARS_DAY })
    }

    @Test
    fun `I6 and I8 - nothing heard reaches a file, the log or a status line`() {
        val secret = "SENTINEL-kiwi-umbrella"
        ears.apply(awake, config.copy(personaEarsOthersMayTalk = true))
        hear(heard("yume, $secret"))
        hear(heard("$secret not to her"))
        hear(heard("$secret overheard", Voice.HIM))
        hear(heard("yume $secret", Voice.OTHER))
        engine.listener!!.dropped(Dropped.HER_VOICE, 1_000)
        ears.shutDown()
        // Every file the ears could have written: none holds a word heard.
        dir.walkTopDown().filter { it.isFile }.forEach { file ->
            assertFalse(file.name, file.readText().contains("SENTINEL"))
        }
        assertTrue(log.entries().isNotEmpty())
        log.entries().forEach { entry ->
            assertFalse(entry.toString().contains("SENTINEL"))
            assertTrue(entry.what.isEmpty())
            assertEquals("", entry.where)
        }
        assertFalse(ears.status.value.toString().contains("SENTINEL"))
        assertFalse(HerEars.statusLine(ears.status.value, utc).orEmpty().contains("SENTINEL"))
        assertFalse(heard("yume, $secret").toString().contains("SENTINEL"))
        // What was said to her went on to her, and only there.
        assertEquals(2, said.size)
    }
}
