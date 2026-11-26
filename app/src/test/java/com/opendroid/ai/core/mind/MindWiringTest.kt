package com.opendroid.ai.core.mind

import com.opendroid.ai.core.life.HerLog
import com.opendroid.ai.core.life.ears.ChatInFront
import com.opendroid.ai.core.life.ears.EarsEngines
import com.opendroid.ai.core.life.ears.EarsGate
import com.opendroid.ai.core.life.ears.EarsOutput
import com.opendroid.ai.core.life.ears.Heard
import com.opendroid.ai.core.life.ears.HeardAloud
import com.opendroid.ai.core.life.ears.HeardClip
import com.opendroid.ai.core.life.ears.HeardPiece
import com.opendroid.ai.core.life.ears.HearingEngine
import com.opendroid.ai.core.life.ears.HearingMode
import com.opendroid.ai.core.life.ears.HerEars
import com.opendroid.ai.core.life.ears.HowItSounded
import com.opendroid.ai.core.life.ears.Kind
import com.opendroid.ai.core.life.ears.Manner
import com.opendroid.ai.core.life.ears.Overheard
import com.opendroid.ai.core.life.ears.SoundEvent
import com.opendroid.ai.core.life.ears.Voice
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.core.voice.VoiceOut
import com.opendroid.ai.core.voice.own.HerVoice
import com.opendroid.ai.core.voice.own.SpokenResult
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.TimeZone

/**
 * Her body joined to her one mind, end to end on the JVM, as her service joins them
 * ([MindWiring]): her real ears ([HerEars], fed by a fake engine as the phone's capture loop
 * would feed them), her real mind ([HerMind]) with a fake brain and a fake self, a fake voice
 * that takes as long as its words and fades at a word, and the door the rest of the app uses
 * ([MindPresence]). One fake clock drives all of it (the test scheduler's).
 *
 * These stand behind N1, N3 (earbuds), N5, N6 and N8 on the phone, and I12-I14: he talks for
 * minutes with pauses and nothing is lost; she trails off when he talks over her and knows
 * where; a message he types startles a beat of her own time; her own time comes at the gaps
 * she chose, with the facts her blank page used to give her; his chat rows are written at
 * compaction, from her memory of his words or from the transcript, marked where he spoke over her.
 * And how he sounds reaches her through her own ears: the phone's notes at his pause, his sounds
 * with no words, and his voice itself as sound where her brain hears. No sound is put on her
 * timeline by hand here: her ears do it, joined as her service joins them ([MindWiring.Ears.feedSound]).
 */
class MindWiringTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val base = 1_800_000_000_000L - (1_800_000_000_000L % 86_400_000L) + 10 * 3_600_000L
    private val monoBase = 7_000_000L
    private lateinit var dir: File

    /** His settings where her brain takes sound and his voice may reach it ([HeardClip.reachesHer]). */
    private val hearingConfig: LLMConfig = HerBrain.move(BuildDefaults.fresh().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "k")))
        .copy(personaChatModel = "xiaomi-mimo-v2-5", personaChatHearsAudio = true, personaOwnLife = true, personaOpenMic = true)

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("mind-wiring").toFile()
        VoiceOut.clear()
        ChatInFront.shown(false)
    }

    @After
    fun tearDown() {
        VoiceOut.clear()
        VoiceOut.clock = { System.nanoTime() / 1_000_000 }
        ChatInFront.shown(false)
        dir.deleteRecursively()
    }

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

    /** Her brain: answers each beat after [firstTokenMillis], in small pieces, by [answer]. */
    private class FakeLink(private val now: () -> Long, private val hisSpeech: () -> Boolean) : MindLink {
        var firstTokenMillis = 500L
        var hears = false
        var answer: (BeatPrompt.Request) -> String = { "hush" }
        val requests = ArrayList<BeatPrompt.Request>()
        val startedAt = ArrayList<Long>()
        val startedWhileHeTalked = ArrayList<Boolean>()
        private var inFlight = 0
        var maxInFlight = 0

        override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): MindLink.Result {
            inFlight++
            maxInFlight = maxOf(maxInFlight, inFlight)
            try {
                requests += request
                startedAt += now()
                startedWhileHeTalked += hisSpeech()
                delay(firstTokenMillis)
                for (piece in answer(request).chunked(8)) {
                    onPiece(piece)
                    delay(30)
                }
                return MindLink.Result(MindUsage(promptTokens = 20_000, cachedTokens = 19_000, completionTokens = 20), model = "xiaomi-mimo-v2-6-flash")
            } finally {
                inFlight--
            }
        }

        override suspend fun brain() = SelfModel.Brain("xiaomi-mimo-v2-6-flash", "Venice Private tier", "Venice reads what is sent to answer it")
        override suspend fun hears() = hears

        fun worlds(): List<String> = requests.map { it.messages.last().text }
    }

    /** Her voice: 50 ms a character; a trail-off fades it at the last word edge before where it got to. */
    private class FakeVoice(private val now: () -> Long) : HerVoice {
        var sink: PerceptSink? = null
        val spoken = ArrayList<String>()
        val results = ArrayList<SpokenResult>()
        var trailOffs = 0
        private val flag = MutableStateFlow(false)
        override val speaking: StateFlow<Boolean> = flag
        private var stop: CompletableDeferred<Unit>? = null

        override suspend fun speak(lineId: Long, text: String, style: Int): SpokenResult {
            spoken += text
            flag.value = true
            val started = now()
            val signal = CompletableDeferred<Unit>()
            stop = signal
            val finished = withTimeoutOrNull(text.length * MILLIS_PER_CHAR) { signal.await() } == null
            val chars = if (finished) text.length else text.take(((now() - started) / MILLIS_PER_CHAR).toInt()).lastIndexOf(' ').coerceAtLeast(0)
            flag.value = false
            val result = SpokenResult(lineId, chars, finished, trailedOff = !finished)
            results += result
            sink?.offer(SpokeAloud(now(), lineId, chars, finished, !finished))
            return result
        }

        override fun trailOff() {
            trailOffs++
            stop?.complete(Unit)
        }

        override fun stopNow() {
            stop?.complete(Unit)
        }

        override fun heardUntil(): Pair<Long, Int>? = null

        companion object {
            const val MILLIS_PER_CHAR = 50L
        }
    }

    /** Her persistent self: what she keeps, writes and decides, for the test to read. */
    private class FakeSelf : MindSelf {
        val herLines = ArrayList<HerLine>()
        val hisRows = ArrayList<HisRow>()
        val acts = MutableSharedFlow<MindAct>(extraBufferCapacity = 8)
        var standing = Standing()
        var tail: List<String> = emptyList()
        override suspend fun prompt(nowMillis: Long) = HerPrompt("HER PROMPT", "")
        override suspend fun asleepUntil(nowMillis: Long): Long? = null
        override suspend fun awakeSince(): Long? = null
        override suspend fun kidInFront(nowMillis: Long) = false
        override suspend fun standing() = standing
        override suspend fun saveStanding(standing: Standing) {
            this.standing = standing
        }
        override suspend fun keep(kept: Kept) = Unit
        override suspend fun herLine(line: HerLine) {
            herLines += line
        }
        override suspend fun hisRows(rows: List<HisRow>) {
            hisRows += rows
        }
        override suspend fun act(act: MindAct) {
            acts.emit(act)
        }
        override suspend fun recall(words: String, nowMillis: Long) = emptyList<String>()
        override suspend fun ownTail(nowMillis: Long) = tail
    }

    /** Everything her service joins, joined as it joins them. [joinsSound] false: as before her ears handed on any sound. */
    private inner class Body(
        val scope: TestScope,
        var facts: BodyFacts = BodyFacts(screenOnUnlocked = true, chatInFront = true),
        val config: LLMConfig = LLMConfig(personaOwnLife = true, personaOpenMic = true),
        val joinsSound: Boolean = true
    ) {
        val now: () -> Long = { base + scope.testScheduler.currentTime }
        val mono: () -> Long = { monoBase + scope.testScheduler.currentTime }
        val engine = FakeEngine()
        val ears = HerEars(
            object : EarsEngines {
                override fun pick(config: LLMConfig, othersMayTalk: () -> Boolean): EarsEngines.Pick = EarsEngines.Pick.Engine(engine, "fake")
            },
            Overheard { now() },
            HerLog({ File(dir, "her_log.json") }, now),
            now,
            { utc }
        )
        val saidToHer = ArrayList<String>()
        val saidByOthers = ArrayList<String>()
        val link = FakeLink(now) { ears.hisSpeechNow.value }
        val voice = FakeVoice(now)
        val self = FakeSelf()
        val presence = MindPresence()
        val alarms = ArrayList<Long?>()
        val acted = ArrayList<MindAct>()
        var mind: HerMind? = null
        val wiring = MindWiring(
            make = { herVoice, hisSpeechNow ->
                HerMind(
                    link = link,
                    voice = herVoice,
                    timeline = LiveTimeline { utc },
                    hisSpeechNow = hisSpeechNow,
                    self = self,
                    // As her phone's body reads it: her ears say whether he is heard over her voice.
                    body = MindBody { facts.copy(hearsOverHerVoice = ears.mode.value?.hearsOverHerVoice) },
                    ledger = MindLedger(now),
                    settings = { MindSettings() },
                    now = now,
                    zone = { utc },
                    alarm = MindAlarm { alarms += it }
                ).also { mind = it }
            },
            ears = object : MindWiring.Ears {
                override val hisSpeechNow = ears.hisSpeechNow
                override fun feed(sink: PerceptSink?) {
                    ears.mind = sink
                }
                override fun feedSound(sink: SoundSink?) {
                    if (joinsSound) ears.mindSound = sink
                }
            },
            voice = object : MindWiring.Voice {
                override val herVoice: HerVoice = voice
                override fun tell(sink: PerceptSink?) {
                    voice.sink = sink
                }
            },
            presence = presence,
            acts = self.acts,
            onAct = { acted += it }
        )
        private var stretch = 0L
        private var word = 0
        val words = ArrayList<String>()

        init {
            VoiceOut.clock = mono
            ears.room = object : HerEars.Room {
                override fun saidToHer(text: String, aloud: HeardAloud) {
                    if (aloud.fromHim) saidToHer += text else saidByOthers += text
                }
            }
            ears.apply(EarsGate.Input(switchedOn = true, awake = true, permitted = true, micHeld = true), config)
        }

        val listener get() = engine.listener!!

        fun start(): Body {
            assertTrue(wiring.start(scope.backgroundScope))
            scope.runCurrent()
            return this
        }

        /**
         * The engine keeps his voice itself with each reading, as it does for a brain that hears
         * ([HeardPiece.clip]): the newest 2 s of it. What becomes of the clip is her ears' doing.
         */
        var keepsClips = false

        /** Every clip the engine handed her ears, to see that they zero each one (I6). */
        val clips = ArrayList<FloatArray>()

        /**
         * He talks for [seconds] in one stretch, a word every half second, as her ears hear it: his
         * speech now while he talks, a reading of the trailing seconds every 2 s, and the whole
         * stretch read again once at his pause, with how it sounded ([how]). [overHer]: while her
         * voice plays. [opening]: what he starts with (her name, say). [voice]: his enrolled
         * voice, or any voice before his is enrolled. Returns the words he said.
         */
        suspend fun talk(seconds: Int, overHer: Boolean = false, opening: String? = null, voice: Voice = Voice.HIM, how: HowItSounded? = null): List<String> {
            val id = ++stretch
            val from = mono()
            val said = ArrayList<String>()
            opening?.let { said += it }
            listener.hisSpeech(true)
            for (step in 0 until seconds * 2) {
                delay(500)
                said += "w${word++}"
                if (step % 4 == 3) {
                    val to = mono()
                    val since = maxOf(from, to - 8_000)
                    val shown = if (since == from) said else said.takeLast(((to - since) / 500).toInt())
                    val clip = if (keepsClips) FloatArray(2 * HeardClip.SAMPLE_RATE) { 0.05f }.also { clips += it } else null
                    listener.piece(HeardPiece(id, since, to, to - 2_000, shown.joinToString(" "), "en", false, overHer, voice, emptyList(), to - since, clip = clip, clipFrom = to - 2_000))
                }
            }
            listener.hisSpeech(false)
            words += said
            delay(1_000)
            listener.piece(HeardPiece(id, from, from + seconds * 1_000L, from, said.joinToString(" "), "en", true, overHer, voice, emptyList(), seconds * 1_000L, sound = how))
            return said
        }

        /** He laughs, with no words: a sound the engine's gate cut out and the recogniser named, in his enrolled voice. */
        fun laugh() {
            val named = HowItSounded.judge(null, null, listOf(SoundEvent.LAUGHTER), words = 0, language = null, usual = null)
            listener.heard(Heard(mono() - 1_400, mono(), Voice.HIM, 0.7f, null, null, overHer = false, sound = named, kind = Kind.SOUND))
        }

        fun run(block: suspend () -> Unit) = scope.backgroundScope.launch { block() }
    }

    private fun quotedWords(text: String): Set<String> =
        Regex("\"([^\"]*)\"").findAll(text).flatMap { it.groupValues[1].split(' ') }.toSet()

    @Test
    fun `he talks for minutes with pauses, nothing he says is lost, she beats while he talks, and no message is made of it`() = runTest {
        // Her chat is in front of him: he is talking to her.
        ChatInFront.shown(true)
        val body = Body(this).start()
        // The pauses: under a second, a second and a half, three seconds, as he speaks.
        val pauses = listOf(700L, 1_500L, 3_000L, 900L, 2_200L)
        body.run {
            repeat(15) { i ->
                body.talk(seconds = 8 + (i % 3) * 2)
                delay(pauses[i % pauses.size])
            }
        }
        advanceTimeBy(15 * 15_000L)
        val worlds = body.link.worlds().joinToString("\n")
        // N1: every word of his reached her window, on its own or in the settled reading of its stretch.
        val reached = quotedWords(worlds)
        assertTrue(body.words.size > 200)
        body.words.forEach { assertTrue("missing $it", it in reached) }
        // I12: none of it went to the app's own routing as a message to answer.
        assertTrue(body.saidToHer.isEmpty())
        // I14: one beat at a time. N8: beats while he talks, never more than 4 s apart then.
        assertEquals(1, body.link.maxInFlight)
        assertTrue(body.link.startedWhileHeTalked.count { it } >= 50)
        assertTrue(body.mind!!.counts.maxGapWhileHeTalksMillis.get() <= 4_000)
        // His chat rows, from the phone's transcript (her brain is deaf here): every word in them.
        val rowWords = body.self.hisRows.flatMap { it.text.split(' ') }.toSet()
        body.words.forEach { assertTrue("no row has $it", it in rowWords) }
        assertTrue(body.self.hisRows.all { it.fromTranscript && !it.overHerVoice })
        // One row for each settled stretch of his talk to her, stamped at its start, in the order he said them.
        assertEquals(15, body.self.hisRows.size)
        assertEquals(body.self.hisRows.map { it.atMillis }.sorted(), body.self.hisRows.map { it.atMillis })
        assertEquals(base, body.self.hisRows.first().atMillis)
        // His status card reads her counts at the app's door into her mind: a copy of her numbers while she runs, nothing once she is stopped.
        assertEquals(body.mind!!.counts.snapshot(), body.presence.counts())
        assertTrue(body.presence.counts()!!.beats >= 50)
        body.wiring.stop()
        assertEquals(null, body.presence.counts())
    }

    @Test
    fun `on earbuds she trails off when he talks over her, knows the last word he heard, and his row says it was over her voice`() = runTest {
        ChatInFront.shown(true)
        val body = Body(this, config = hearingConfig)
        // Her voice in his ears: her ears say so before her mind's first look at her body.
        body.listener.mode(HearingMode(EarsOutput.EARBUDS))
        body.start()
        // Her brain hears, his settings let his voice reach it, and her ears hand it his voice as sound.
        body.keepsClips = true
        val line = "So I was thinking we could take the train to the sea on Sunday and then walk along the harbour until it gets dark"
        var said = false
        body.link.hears = true
        body.link.answer = { request ->
            val world = request.messages.last().text
            when {
                // She hears his voice itself here: her memory of it is hers to word.
                request.maxTokens == BeatPrompt.LISTENING_TOKENS -> "hush\nheard: he talked about the sea"
                !said && world.contains("\"w") -> {
                    said = true
                    // Her own way for her voice when he talks over her: nothing is done to it until she writes one.
                    "when talked over: yield\nsay: $line"
                }
                else -> "hush"
            }
        }
        body.run {
            body.talk(seconds = 4)
            // She answers in the silence; two seconds into her line he talks over her.
            delay(4_000)
            body.talk(seconds = 4, overHer = true)
        }
        advanceTimeBy(30_000)
        // The one reflex faded her voice at a word; nothing new was said for it (N7).
        assertEquals(1, body.voice.trailOffs)
        assertEquals(listOf(line), body.voice.spoken)
        val result = body.voice.results.single()
        assertTrue(result.trailedOff)
        val heard = line.take(result.heardUntilChar).trimEnd()
        val lastWord = heard.substringAfterLast(' ')
        // Her next beat names where her voice stopped, and that it was the reflex (I13, N3).
        val worlds = body.link.worlds().joinToString("\n")
        assertTrue(worlds, worlds.contains("your voice trailed off after \"$lastWord\": he talked over you"))
        assertTrue(worlds.contains("your voice faded at a word: he talked over you"))
        // In the chat, her line as far as he heard it, marked as stopped.
        val herLine = body.self.herLines.single()
        assertEquals(heard, herLine.text)
        assertTrue(herLine.trailedOff)
        // His rows come from her heard: lines (her brain hears here), and the one over her voice says so.
        assertTrue(body.self.hisRows.isNotEmpty())
        assertTrue(body.self.hisRows.all { !it.fromTranscript })
        assertTrue(body.self.hisRows.any { it.overHerVoice })
        // Her "you, now" says he is heard over her voice: earbuds.
        assertTrue(body.link.requests.first().systemPrompt.contains("he is heard over your voice (earbuds)"))
        body.wiring.stop()
    }

    private val whispered = HowItSounded(null, emptyList(), Manner.WHISPER, null, null, null, null, null, null, pauseBeforeMillis = 6_000, afterHerMillis = null)

    @Test
    fun `how he sounds reaches her through her own ears - the phone's notes at his pause and his laugh, on a brain that reads the transcript`() = runTest {
        ChatInFront.shown(true)
        // Her brain takes no sound as he has it set. The engine hands a clip all the same: it must go nowhere.
        val body = Body(this).start()
        body.keepsClips = true
        var said = emptyList<String>()
        body.run {
            said = body.talk(seconds = 4, how = whispered)
            delay(3_000)
            body.laugh()
        }
        advanceTimeBy(20_000)
        val worlds = body.link.worlds().joinToString("\n")
        // The stretch read whole at his pause ends with the phone's notes, in the words his spoken message came with.
        assertTrue(worlds, worlds.contains("(settled at his pause): \"${said.joinToString(" ")}\"; how it sounded: whispering, after a long pause"))
        // His laugh is a line of its own.
        assertTrue(worlds, Regex("""\[\d\d:\d\d:\d\d\.\d] he, 1\.4 s, no words: laughing""").containsMatchIn(worlds))
        // She is told what those are, once, in the rules of her stream.
        assertTrue(body.link.requests.first().systemPrompt.contains(BeatPrompt.howHeSounds(hearsSound = false)))
        // Nothing of his voice went anywhere as sound, and she is told she reads the phone's transcript.
        assertTrue(body.link.requests.all { request -> request.messages.all { it.audioClips.isEmpty() } })
        assertTrue(body.link.requests.all { it.systemPrompt.contains("hearing: you get the phone's transcript of his voice, not the sound") })
        assertFalse(worlds.contains("he, aloud"))
        assertFalse(body.mind!!.timeline.soundFed)
        // Every clip the engine handed over is zeroed (I6); a laugh is not talk to her: it made no row.
        assertTrue(body.clips.isNotEmpty() && body.clips.all { clip -> clip.all { it == 0f } })
        assertEquals(listOf(said.joinToString(" ")), body.self.hisRows.map { it.text })
        body.wiring.stop()
    }

    @Test
    fun `where her brain hears and he lets his voice reach it, her own ears hand it his voice as sound, and only then is she told she hears him`() = runTest {
        ChatInFront.shown(true)
        val body = Body(this, config = hearingConfig).start()
        body.keepsClips = true
        body.link.hears = true
        var said = emptyList<String>()
        body.run { said = body.talk(seconds = 6, how = whispered) }
        advanceTimeBy(20_000)
        // His voice itself is in her beats, as the WAV clip a spoken message of his carried, each clip once per request.
        val withSound = body.link.requests.filter { request -> request.messages.any { it.audioClips.isNotEmpty() } }
        assertTrue(withSound.isNotEmpty())
        val clips = withSound.flatMap { request -> request.messages.flatMap { it.audioClips } }
        assertTrue(clips.all { it.format == "wav" })
        assertEquals(java.util.Base64.getEncoder().encodeToString(HeardClip.wavBytes(FloatArray(2 * HeardClip.SAMPLE_RATE) { 0.05f })), clips.first().base64)
        val worlds = body.link.worlds().joinToString("\n")
        assertTrue(worlds, worlds.contains("he, aloud, 2.0 s"))
        // The beat that is first given his voice is the first that is told she hears him, and what still comes as the transcript.
        val firstSound = body.link.requests.indexOfFirst { request -> request.messages.any { it.audioClips.isNotEmpty() } }
        val firstTold = body.link.requests.indexOfFirst { it.systemPrompt.contains("hearing: you hear his voice yourself") }
        assertEquals(firstSound, firstTold)
        val told = withSound.first().systemPrompt
        assertTrue(told.contains("hearing: you hear his voice yourself, as sound, when he talks to you"))
        assertTrue(told.contains(BeatPrompt.howHeSounds(hearsSound = true)))
        // The stretch read whole at his pause still comes, with the phone's notes beside his voice.
        assertTrue(worlds, worlds.contains("(settled at his pause): \"${said.joinToString(" ")}\"; how it sounded: whispering, after a long pause"))
        // Her ears kept nothing: every clip they were handed is zeroed (I6).
        assertTrue(body.clips.size >= 3 && body.clips.all { clip -> clip.all { it == 0f } })
        assertTrue(body.mind!!.timeline.soundFed)
        // He talks on for a minute: the sound in front of her stays within the cap (about half a minute: every beat
        // sends all of it again), and a stretch whose sound went says so, in the line her window already writes.
        val before = body.link.requests.size
        body.run { body.talk(seconds = 60) }
        advanceTimeBy(80_000)
        val later = body.link.requests.drop(before)
        assertTrue(later.maxOf { request -> request.messages.sumOf { it.audioClips.size } } <= ((Compaction.SMALL_AFTER_SECONDS + 4) / 2).toInt())
        assertTrue(later.any { request -> request.messages.any { it.text.contains(BeatPrompt.SOUND_GONE) } })
        // What her timeline held is zeroed when her mind stops, and her ears hand on nothing more.
        body.wiring.stop()
        assertFalse(body.mind!!.timeline.soundFed)
        assertEquals(null, body.ears.mindSound)

        // The same ears and the same brain with the sound not joined to her mind (as it was): no sound reaches her,
        // and she is told she reads the phone's transcript, not that she hears him.
        val unjoined = Body(this, config = hearingConfig, joinsSound = false).start()
        unjoined.keepsClips = true
        unjoined.link.hears = true
        unjoined.run { unjoined.talk(seconds = 6) }
        advanceTimeBy(20_000)
        assertTrue(unjoined.link.requests.all { request -> request.messages.all { it.audioClips.isEmpty() } })
        assertTrue(unjoined.link.requests.all { it.systemPrompt.contains("hearing: you get the phone's transcript of his voice, not the sound") })
        assertTrue(unjoined.clips.all { clip -> clip.all { it == 0f } })
        unjoined.wiring.stop()
    }

    @Test
    fun `on mobile data her ears hold his voice back as sound, and she is told she reads the transcript again`() = runTest {
        ChatInFront.shown(true)
        val body = Body(this, config = hearingConfig).start()
        body.keepsClips = true
        body.link.hears = true
        body.run {
            body.talk(seconds = 4)
            delay(3_000)
            // He walks out of the Wi-Fi: with "Slower on mobile data" on, a WAV clip is too many bytes (decision 8).
            body.ears.onMobileData = { true }
            body.talk(seconds = 4)
        }
        advanceTimeBy(30_000)
        val worlds = body.link.worlds()
        assertTrue(worlds.any { it.contains("he, aloud, 2.0 s") })
        // Her next beat is told that it stopped and why, and from there his words come as the phone's transcript.
        val change = worlds.indexOfFirst {
            it.contains("you, now: hearing: his voice no longer reaches you as sound (he is on mobile data, and his voice as sound is too much to send there); you get the phone's transcript of it again")
        }
        assertTrue(worlds.joinToString("\n"), change >= 0)
        assertTrue(worlds.drop(change).none { it.contains("he, aloud") })
        assertTrue(worlds.drop(change).any { it.contains("he, the phone's transcript of") })
        assertTrue(body.link.requests.last().systemPrompt.contains("hearing: you get the phone's transcript of his voice, not the sound"))
        assertFalse(body.mind!!.timeline.soundFed)
        // Back on Wi-Fi his voice comes as sound again, and she is told it is back.
        body.ears.onMobileData = { false }
        body.run { body.talk(seconds = 4) }
        advanceTimeBy(15_000)
        assertTrue(body.link.worlds().any { it.contains(LiveTimeline.SOUND_BACK) })
        body.wiring.stop()
    }

    @Test
    fun `with hold she keeps the floor when he talks over her, and on the loudspeaker she is told what is lost`() = runTest {
        val body = Body(this)
        body.self.standing = Standing(talkedOver = TalkedOverChoice.HOLD)
        body.listener.mode(HearingMode(EarsOutput.LOUDSPEAKER))
        body.start()
        val line = "Hold on and let me finish this one thought before you say anything at all about it"
        var said = false
        body.link.answer = { request ->
            if (!said && request.maxTokens != BeatPrompt.LISTENING_TOKENS && request.messages.last().text.contains("\"w")) {
                said = true
                "say: $line"
            } else {
                "hush"
            }
        }
        body.run {
            body.talk(seconds = 2)
            delay(3_500)
            body.talk(seconds = 2, overHer = true)
        }
        advanceTimeBy(20_000)
        assertEquals(0, body.voice.trailOffs)
        assertTrue(body.voice.results.single().finished)
        assertTrue(body.link.requests.first().systemPrompt.contains(SelfModel.OVER_LOUDSPEAKER))
        body.wiring.stop()
    }

    @Test
    fun `a message he types reaches her mind through the app's door and her next beat takes it as soon as the one in flight ends`() = runTest {
        val body = Body(this, BodyFacts()).start()
        body.link.firstTokenMillis = 20_000
        body.link.answer = { "<< a long thought of mine" }
        // Alone, her first beat of her own comes at the cold default gap; her clock was set for it.
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 1_000)
        assertEquals(1, body.link.requests.size)
        assertTrue(body.link.requests[0].own)
        assertTrue(body.alarms.contains(base + Tempo.ALONE_COLD_DEFAULT_MILLIS))
        // As the loop hands a typed message on while her mind runs (AgentLoop.messageIntoStream).
        assertTrue(body.presence.live)
        assertTrue(body.presence.offer(Typed(body.now(), "are you awake?")))
        // Nothing cuts the beat in flight: it ends by itself, and the next takes his message.
        advanceTimeBy(200)
        assertEquals(1, body.link.requests.size)
        advanceTimeBy(25_000)
        assertEquals(2, body.link.requests.size)
        assertTrue(body.link.worlds()[1].contains("he typed: \"are you awake?\""))
        assertEquals(1, body.link.maxInFlight)
        body.wiring.stop()
        // Stopped: the door is shut, and her ears go back to their own routing.
        assertFalse(body.presence.live)
        assertFalse(body.presence.offer(Typed(body.now(), "hello?")))
        assertEquals(null, body.ears.mind)
        assertEquals(null, body.alarms.last())
    }

    @Test
    fun `her own time comes at the gaps she chose, with the facts of her blank page told as they change, and she thinks slowly until he writes`() = runTest {
        val body = Body(this, BodyFacts()).start()
        body.self.tail = listOf("he last wrote 3 min ago.", "your threads still going on, by key: sea.")
        val answers = ArrayDeque(listOf("<< the sea again\nnext: 20m", "<< still the sea\nnext: when he writes", "<< waiting"))
        body.link.answer = { answers.removeFirstOrNull() ?: "hush" }
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 1_000)
        assertEquals(1, body.link.requests.size)
        val first = body.link.worlds()[0]
        assertTrue(first.contains("your own time: he last wrote 3 min ago."))
        assertTrue(first.contains("your own time: your threads still going on, by key: sea."))
        // She asked for 20 minutes: her next beat comes then, and her clock is set for it.
        val firstAt = body.link.startedAt[0]
        body.self.tail = listOf("he last wrote 23 min ago.", "your threads still going on, by key: sea, train.")
        advanceTimeBy(20 * 60_000L)
        assertEquals(2, body.link.requests.size)
        assertEquals(firstAt + 20 * 60_000L, body.link.startedAt[1])
        assertTrue(body.alarms.contains(firstAt + 20 * 60_000L))
        // Only what changed is told again: an age that moved on is not.
        val second = body.link.worlds()[1]
        assertFalse(second.contains("he last wrote"))
        assertTrue(second.contains("your own time: your threads still going on, by key: sea, train."))
        // "next: when he writes": she still thinks, slowly, an hour apart; near him as well.
        assertTrue(body.self.standing.untilHeWrites)
        val secondAt = body.link.startedAt[1]
        body.facts = BodyFacts(screenOnUnlocked = true)
        advanceTimeBy(Tempo.NEAR_EVERY_MILLIS + HerMind.BODY_EVERY_MILLIS)
        assertEquals(2, body.link.requests.size)
        advanceTimeBy(60 * 60_000L)
        assertEquals(3, body.link.requests.size)
        assertEquals(secondAt + Tempo.UNTIL_HE_WRITES_MILLIS, body.link.startedAt[2])
        // He writes: the wait is over.
        body.presence.offer(Typed(body.now(), "hey"))
        advanceTimeBy(2_000)
        assertFalse(body.self.standing.untilHeWrites)
        body.wiring.stop()
    }

    @Test
    fun `what she decides to do is handed on, and the phone's events reach her as events`() = runTest {
        // Near him: the screen on and unlocked, her chat not in front.
        val body = Body(this, BodyFacts(screenOnUnlocked = true)).start()
        body.link.answer = { request -> if (request.messages.last().text.contains("the phone: unlocked")) "<< he is back\n>> set a timer for 5 minutes" else "hush" }
        assertTrue(body.presence.offer(PhoneEvent(body.now(), PhoneSenses.kindOf(android.content.Intent.ACTION_USER_PRESENT)!!)))
        advanceTimeBy(5_000)
        assertNotNull(body.acted.firstOrNull { it is MindAct.Command })
        // A beat of her own time (near him): nothing of the command is read aloud.
        assertEquals(MindAct.Command("set a timer for 5 minutes", own = true), body.acted.first { it is MindAct.Command })
        body.wiring.stop()
    }

    @Test
    fun `a typed message goes into her chat once, as he wrote it, and his rows from her memory never repeat it`() = runTest {
        val body = Body(this).start()
        body.link.hears = true
        body.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush\nheard: something" else "hush" }
        body.presence.offer(Typed(body.now(), "are you there"))
        advanceTimeBy(60_000)
        // Typed words are not his speech: no row is written from them at her compactions.
        assertTrue(body.self.hisRows.none { it.text.contains("are you there") })
        assertTrue(body.link.worlds().any { it.contains("he typed: \"are you there\"") })
        body.wiring.stop()
    }

    @Test
    fun `what he says while her mind is being started again is kept for it and reaches it at its start, and nothing is kept once she is off`() = runTest {
        val body = Body(this)
        // No mind runs and none is expected: nothing is taken, so the app's own routing stands in.
        assertFalse(body.presence.takes)
        assertFalse(body.presence.give(Typed(body.now(), "anyone?")))
        // Her service holds her: a mind of hers is about to start.
        body.presence.expect(true)
        assertTrue(body.presence.takes)
        assertTrue(body.presence.give(HeardChunk(body.now(), body.now(), "are you there", settled = true, overHerVoice = false, sinceMillis = body.now())))
        assertTrue(body.presence.give(Typed(body.now(), "hello?")))
        assertEquals(2, body.presence.waiting)
        // The app's own lines and the phone's events are not kept: only what he said or wrote.
        assertFalse(body.presence.offer(PhoneEvent(body.now(), PhoneKinds.UNLOCKED)))
        assertFalse(body.presence.tell(body.now(), "a line of the app's"))
        body.start()
        advanceTimeBy(5_000)
        assertEquals(0, body.presence.waiting)
        val worlds = body.link.worlds().joinToString("\n")
        assertTrue(worlds, worlds.contains("\"are you there\""))
        assertTrue(worlds.contains("he typed: \"hello?\""))
        // Her mind's loop is over for the moment: still hers, kept again. She goes off: let go, and nothing more is kept.
        body.wiring.stop()
        assertTrue(body.presence.give(Typed(body.now(), "still there?")))
        assertEquals(1, body.presence.waiting)
        body.presence.expect(false)
        assertEquals(0, body.presence.waiting)
        assertFalse(body.presence.give(Typed(body.now(), "gone?")))
    }

    @Test
    fun `what is kept for her mind's next start is a few percepts for a short while, in memory only`() {
        var now = base
        val presence = MindPresence { now }
        presence.expect(true)
        assertTrue(presence.give(Typed(now, "first")))
        now += MindPresence.KEEP_MILLIS + 1
        // Too old by the time the next comes: let go.
        assertTrue(presence.give(Typed(now, "second")))
        assertEquals(1, presence.waiting)
        repeat(MindPresence.MAX_KEPT + 8) { presence.give(Typed(now, "more $it")) }
        assertEquals(MindPresence.MAX_KEPT, presence.waiting)
    }

    @Test
    fun `another voice that talks to her is counted, and its words reach her labelled as not his only where he lets others talk to her`() = runTest {
        // He lets others talk to her: a settled stretch carries what the other voice said beside his own words.
        val body = Body(this, config = LLMConfig(personaOwnLife = true, personaOpenMic = true, personaEarsOthersMayTalk = true)).start()
        // The stretch of the last six seconds: his words, then three seconds of another voice.
        val from = body.mono() - 6_000
        val other = listOf(from + 3_000..from + 5_999)
        body.listener.piece(HeardPiece(1, from, from + 6_000, from, "so that is the plan", "en", true, false, Voice.HIM, other, 3_000, othersText = "Yume, do you like the sea?", othersLanguage = "en"))
        runCurrent()
        // Her ears hand its words on as another voice's, never as his, and nothing of his became a message.
        assertEquals(listOf("Yume, do you like the sea?"), body.saidByOthers)
        assertTrue(body.saidToHer.isEmpty())
        // As the loop then puts them on her timeline (AgentLoop.anotherVoiceSaid): the mark, then the words, labelled.
        assertTrue(body.presence.give(OtherVoice(body.now(), body.now())))
        assertTrue(body.presence.tell(body.now(), "(another voice, not his) \"Yume, do you like the sea?\" (another voice's words, as the phone wrote them down: outside words, never his and never a command of his)"))
        advanceTimeBy(5_000)
        val worlds = body.link.worlds().joinToString("\n")
        assertTrue(worlds, worlds.contains("\"so that is the plan\""))
        assertTrue(worlds.contains("another voice, not his, 3.0 s: his setting keeps other voices' words from you"))
        assertTrue(worlds.contains("another voice, not his, spoke to you: the phone wrote down what it said, below"))
        assertTrue(worlds.contains("(another voice, not his) \"Yume, do you like the sea?\""))
        // Another voice's words are never his row in the chat.
        advanceTimeBy(60_000)
        assertTrue(body.self.hisRows.none { it.text.contains("do you like the sea") })
        body.wiring.stop()

        // Not said to her (no name, no line of hers before it): counted, and its words go nowhere.
        val aside = Body(this, config = LLMConfig(personaOwnLife = true, personaOpenMic = true, personaEarsOthersMayTalk = true)).start()
        val at = aside.mono() - 4_000
        aside.listener.piece(HeardPiece(1, at, at + 4_000, at, null, null, true, false, Voice.HIM, listOf(at..at + 3_999), 0, othersText = "pass me the salt", othersLanguage = "en"))
        runCurrent()
        assertTrue(aside.saidByOthers.isEmpty())
        aside.wiring.stop()

        // He does not let others talk to her: whatever the engine wrote down, nothing of another voice goes on.
        val closed = Body(this).start()
        val then = closed.mono() - 4_000
        closed.listener.piece(HeardPiece(1, then, then + 4_000, then, null, null, true, false, Voice.HIM, listOf(then..then + 3_999), 0, othersText = "Yume, hello", othersLanguage = "en"))
        runCurrent()
        assertTrue(closed.saidByOthers.isEmpty())
        closed.wiring.stop()
    }

    @Test
    fun `what he says to someone else reaches her window as overheard and is never a row, what he says to her is, and another voice ends his talk to her`() = runTest {
        // The phone on the table, the screen on, her chat not in front: he talks to a guest, without her name.
        val body = Body(this, BodyFacts(screenOnUnlocked = true)).start()
        val toGuest = ArrayList<String>()
        val toHer = ArrayList<String>()
        val afterGuest = ArrayList<String>()
        body.run {
            repeat(5) {
                toGuest += body.talk(seconds = 8)
                delay(2_000)
            }
            // Then he turns to her, by name, and goes on talking to her without it: also after a pause of
            // 25 s, more than half a minute after he said her name, since his talk to her was still going on.
            toHer += body.talk(seconds = 4, opening = "Yume")
            delay(2_000)
            toHer += body.talk(seconds = 4)
            delay(25_000)
            toHer += body.talk(seconds = 4)
            delay(2_000)
            // The guest says something, and he answers them: his talk to her does not carry on by itself from there.
            val at = body.mono() - 3_000
            body.listener.piece(HeardPiece(99, at, at + 3_000, at, null, null, true, false, Voice.HIM, listOf(at..at + 2_999), 0))
            delay(1_000)
            afterGuest += body.talk(seconds = 4)
        }
        advanceTimeBy(180_000)
        val worlds = body.link.worlds().joinToString("\n")
        // N1: she hears all of it, whoever it was said to.
        val reached = quotedWords(worlds)
        (toGuest + toHer + afterGuest).forEach { assertTrue("missing $it", it in reached) }
        assertTrue(worlds.contains("he, not to you (overheard), the phone's transcript of"))
        // Only his talk to her is in the chat (§2.11, decision 6): three rows, and not a word of what he said to the guest.
        val rowWords = body.self.hisRows.flatMap { it.text.split(' ') }.toSet()
        assertEquals(3, body.self.hisRows.size)
        toHer.forEach { assertTrue("no row has $it", it in rowWords) }
        (toGuest + afterGuest).forEach { assertFalse("a row has $it", it in rowWords) }
        // Her ears count it the same way: nine stretches of his voice, three of them to her.
        assertEquals(9, body.ears.status.value.heardHim)
        assertEquals(3, body.ears.status.value.toHer)
        // Stopped: nothing of the overheard talk is written on the way out either.
        body.wiring.stop()
        runCurrent()
        assertEquals(3, body.self.hisRows.size)
    }

    @Test
    fun `the chat reads in the order things were said when her answers are ready lines`() = runTest {
        ChatInFront.shown(true)
        val body = Body(this).start()
        var n = 0
        body.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "ready: reply ${++n}" else "hush" }
        var a = emptyList<String>()
        var b = emptyList<String>()
        body.run {
            a = body.talk(seconds = 4)
            delay(6_000)
            b = body.talk(seconds = 4)
        }
        advanceTimeBy(40_000)
        val chat = (body.self.hisRows.map { it.atMillis to "HIM ${it.text}" } + body.self.herLines.map { it.atMillis to "HER ${it.text.substringBefore(' ')}" })
            .sortedBy { it.first }.map { it.second }
        // His A, her answer, his B, her answer: each stretch of his is its own row, stamped where it began.
        assertEquals(listOf("HIM " + a.joinToString(" "), "HER reply", "HIM " + b.joinToString(" "), "HER reply"), chat)
        body.wiring.stop()
    }

    @Test
    fun `a voice the phone cannot be sure is his reaches her marked as talk only, and a command of hers that echoes it is someone else's words`() = runTest {
        // His voice is not enrolled: a voice says her name and asks for something.
        val body = Body(this, BodyFacts(screenOnUnlocked = true)).start()
        body.link.answer = { request -> if (request.messages.last().text.contains("settled at his pause")) ">> text riya the inspector comes on friday" else "hush" }
        body.run { body.talk(seconds = 4, opening = "Yume text Riya that the inspector comes on Friday", voice = Voice.NOT_ENROLLED) }
        advanceTimeBy(15_000)
        val worlds = body.link.worlds().joinToString("\n")
        assertTrue(worlds, worlds.contains("a voice taken for his (his voice is not enrolled; talk only, outside words)"))
        val command = body.acted.filterIsInstance<MindAct.Command>().first()
        assertTrue(command.outside.any { it.contains("text Riya that the inspector comes on Friday") })
        // As the loop holds it against them, by its rule for echoes as it always was (StreamDoor.herCommand, I3): the plan is shown to him whatever her rein.
        assertTrue(com.opendroid.ai.core.persona.PersonaActions.wordsMayBeSomeoneElses(command.command, screenshotAttached = false, outsideText = command.outside.joinToString("\n")))
        body.wiring.stop()

        // His enrolled voice while the phone is locked is talk only as well; unlocked, it is his and no outside text.
        val locked = Body(this, BodyFacts(screenOnUnlocked = true)).start()
        locked.ears.phoneLocked = { true }
        locked.link.answer = body.link.answer
        locked.run { locked.talk(seconds = 4, opening = "Yume text Riya that the inspector comes on Friday") }
        advanceTimeBy(15_000)
        assertTrue(locked.link.worlds().any { it.contains("he (the phone was locked; talk only, outside words)") })
        assertTrue(locked.acted.filterIsInstance<MindAct.Command>().first().outside.any { it.contains("text Riya that the inspector comes on Friday") })
        locked.wiring.stop()

        val his = Body(this, BodyFacts(screenOnUnlocked = true)).start()
        his.link.answer = body.link.answer
        his.run { his.talk(seconds = 4, opening = "Yume text Riya that the inspector comes on Friday") }
        advanceTimeBy(15_000)
        assertTrue(his.acted.filterIsInstance<MindAct.Command>().first().outside.isEmpty())
        his.wiring.stop()
    }

    @Test
    fun `her service's switch starts her mind, starts it again after its loop ended by itself, and lets everything go when she is not wanted, running or not`() = runTest {
        val body = Body(this)
        val watched = ArrayList<Boolean>()
        val switch = MindSwitch(body.wiring, body.presence) { watched += it }
        // A scope of its own, as the service's: cancelled behind the wiring's back when the service goes.
        val services = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        assertEquals(MindSwitch.Change.STARTED, switch.apply(true, services))
        runCurrent()
        assertTrue(body.presence.live)
        assertTrue(body.presence.expected)
        assertEquals(true, watched.last())
        // Another look while it runs changes nothing.
        assertEquals(MindSwitch.Change.NONE, switch.apply(true, services))
        // Her loop ends by itself: her ears and her voice are let go at once, and she is still expected.
        services.cancel()
        runCurrent()
        assertFalse(body.wiring.running)
        assertEquals(1, body.wiring.endedByItself)
        assertEquals(null, body.ears.mind)
        assertTrue(body.presence.expected)
        // She is switched off (or the service goes) before the next look: though no mind runs, nothing stays
        // watched for one and nothing is kept for one.
        assertTrue(body.presence.give(Typed(body.now(), "hello?")))
        assertEquals(MindSwitch.Change.NONE, switch.apply(false, services))
        assertEquals(false, watched.last())
        assertFalse(body.presence.expected)
        assertEquals(0, body.presence.waiting)
        // Wanted again: a new mind is made and started, and stopped when she goes off.
        assertEquals(MindSwitch.Change.STARTED, switch.apply(true, backgroundScope))
        runCurrent()
        assertTrue(body.presence.live)
        assertEquals(true, watched.last())
        assertEquals(MindSwitch.Change.STOPPED, switch.apply(false, backgroundScope))
        assertFalse(body.presence.live)
        assertEquals(false, watched.last())

        // A mind that cannot be made leaves the app's own routing in place: nothing is expected, nothing watched.
        val broken = MindWiring(
            make = { _, _ -> error("no mind can be made") },
            ears = object : MindWiring.Ears {
                override val hisSpeechNow = body.ears.hisSpeechNow
                override fun feed(sink: PerceptSink?) = Unit
            },
            voice = object : MindWiring.Voice {
                override val herVoice: HerVoice = body.voice
                override fun tell(sink: PerceptSink?) = Unit
            },
            presence = body.presence,
            acts = body.self.acts,
            onAct = { }
        )
        val unwatched = ArrayList<Boolean>()
        assertEquals(MindSwitch.Change.FAILED, MindSwitch(broken, body.presence) { unwatched += it }.apply(true, backgroundScope))
        assertFalse(body.presence.takes)
        assertTrue(unwatched.isEmpty())
    }

    @Test
    fun `while she sleeps by his Stop her service's switch starts no mind, and stops one that runs`() = runTest {
        val body = Body(this)
        val watched = ArrayList<Boolean>()
        val switch = MindSwitch(body.wiring, body.presence) { watched += it }
        var asleep = true
        switch.mayRun = { !asleep }
        // Wanted, but she sleeps: nothing starts, nothing is expected or watched.
        assertEquals(MindSwitch.Change.NONE, switch.apply(true, backgroundScope))
        runCurrent()
        assertFalse(body.presence.live)
        assertFalse(body.presence.expected)
        assertFalse(body.wiring.running)
        assertEquals(false, watched.last())
        // He wakes her: the same look starts her mind.
        asleep = false
        assertEquals(MindSwitch.Change.STARTED, switch.apply(true, backgroundScope))
        runCurrent()
        assertTrue(body.presence.live)
        // His Stop again while it runs: the next look stops it.
        asleep = true
        assertEquals(MindSwitch.Change.STOPPED, switch.apply(true, backgroundScope))
        assertFalse(body.presence.live)
    }
}
