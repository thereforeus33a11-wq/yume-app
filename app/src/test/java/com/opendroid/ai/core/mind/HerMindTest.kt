package com.opendroid.ai.core.mind

import com.opendroid.ai.core.voice.own.HerVoice
import com.opendroid.ai.core.voice.own.SpokenResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * Her mind as one loop of beats, with a fake brain that streams its words, a fake voice that
 * takes as long as its words and can trail off, and a fake clock (the test scheduler's). These
 * stand behind N1, N3, N5, N8 and I12-I14 on the phone.
 */
class HerMindTest {

    private val base = 1_700_000_000_000L - (1_700_000_000_000L % 86_400_000L)

    /** A brain that answers each beat after [firstTokenMillis], in pieces of a few characters. */
    private class FakeLink(
        private val now: () -> Long,
        private val hisSpeech: StateFlow<Boolean>,
        var firstTokenMillis: Long = 600,
        var hears: Boolean = false,
        var answer: (BeatPrompt.Request) -> String = { "hush" }
    ) : MindLink {
        /** How the host says the answer ended, by its text: "length" where it ran into its room. */
        var finishReason: (String) -> String? = { null }
        val requests = ArrayList<BeatPrompt.Request>()
        val startedAt = ArrayList<Long>()
        val startedWhileHeTalked = ArrayList<Boolean>()
        var inFlight = 0
        var maxInFlight = 0

        /** Every piece this brain wrote, beat by beat: what her side of her window may hold, and nothing else. */
        val wrote = ArrayList<StringBuilder>()

        /** While set, a beat breaks off this way after it has written this many pieces. */
        var breakAfterPieces: Pair<Int, MindLinkException>? = null

        /** While set, every beat fails this way after its wait, as a brain that cannot be reached does. */
        var fail: MindLinkException? = null

        override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): MindLink.Result {
            inFlight++
            maxInFlight = maxOf(maxInFlight, inFlight)
            try {
                requests += request
                startedAt += now()
                startedWhileHeTalked += hisSpeech.value
                delay(firstTokenMillis)
                fail?.let { throw it }
                val text = answer(request)
                val mine = StringBuilder().also { wrote += it }
                for ((i, piece) in text.chunked(6).withIndex()) {
                    breakAfterPieces?.let { (after, how) -> if (i >= after) throw how }
                    mine.append(piece)
                    onPiece(piece)
                    delay(PIECE_MILLIS)
                }
                return MindLink.Result(MindUsage(promptTokens = 20_000, cachedTokens = 19_000, completionTokens = 30, finishReason = finishReason(text)), model = "xiaomi-mimo-v2-6-flash")
            } finally {
                inFlight--
            }
        }

        override suspend fun brain() = SelfModel.Brain("xiaomi-mimo-v2-6-flash", "Venice Private tier", "Venice reads what is sent to answer it")
        override suspend fun hears() = hears

        fun newestWorlds(): List<String> = requests.map { it.messages.last().text }

        companion object {
            const val PIECE_MILLIS = 40L
        }
    }

    /** A voice that takes [millisPerChar] a character and fades at a word when told to; it reports what was heard. */
    private class FakeVoice(private val now: () -> Long, private val millisPerChar: Long = 50) : HerVoice {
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
            val finished = withTimeoutOrNull(text.length * millisPerChar) { signal.await() } == null
            val chars = if (finished) text.length else wordEdge(text, ((now() - started) / millisPerChar).toInt())
            flag.value = false
            val result = SpokenResult(lineId, chars, finished, trailedOff = !finished)
            results += result
            sink?.offer(SpokeAloud(now(), lineId, chars, finished, !finished))
            return result
        }

        private fun wordEdge(text: String, upTo: Int): Int {
            val cut = text.take(upTo.coerceIn(0, text.length))
            val edge = cut.lastIndexOf(' ')
            return if (edge < 0) cut.length else edge
        }

        override fun trailOff() {
            trailOffs++
            stop?.complete(Unit)
        }

        override fun stopNow() {
            stop?.complete(Unit)
        }

        override fun heardUntil(): Pair<Long, Int>? = null
    }

    private class FakeSelf : MindSelf {
        val herLines = ArrayList<HerLine>()
        val hisRows = ArrayList<HisRow>()
        val kept = ArrayList<Kept>()
        val acts = ArrayList<MindAct>()
        var standing = Standing()

        /** Runs while her prompt is built, as a percept arriving then would. */
        var onPrompt: (() -> Unit)? = null
        override suspend fun prompt(nowMillis: Long): HerPrompt {
            onPrompt?.invoke()
            return HerPrompt("HER PROMPT", "")
        }

        /** Her sleep as her engine would hold it: until when she sleeps, when she last woke, and what a look at it does. */
        var sleepsUntil: Long? = null
        /** She lay down asking not to be woken. */
        var sleepsThrough = false
        override suspend fun sleepsThrough(nowMillis: Long): Boolean = sleepsThrough && sleepsUntil != null
        var wokeAt: Long? = null
        val sleepLooks = ArrayList<Long>()
        var onSleepRing: suspend (Long) -> Long? = { null }
        var onAct: ((MindAct) -> Unit)? = null
        override suspend fun asleepUntil(nowMillis: Long): Long? = sleepsUntil
        override suspend fun awakeSince(): Long? = wokeAt
        override suspend fun sleepRing(nowMillis: Long): Long? {
            sleepLooks += nowMillis
            return onSleepRing(nowMillis)
        }
        override suspend fun wokenByHim(nowMillis: Long): String? = wokenByHim(nowMillis, byVoice = false)
        override suspend fun wokenByHim(nowMillis: Long, byVoice: Boolean): String? {
            if (sleepsUntil == null) return null
            sleepsUntil = null
            wokeAt = nowMillis
            return if (byVoice) "you were asleep: you woke to his voice." else "you were asleep: you woke to his message."
        }

        /** What her own time offers, for the rules of her stream ([MindSelf.ownMarks]). */
        var marks: com.opendroid.ai.core.persona.PersonaOwnTime.StreamMarks? = null
        override suspend fun ownMarks(nowMillis: Long) = marks
        var kidInFront = false
        override suspend fun kidInFront(nowMillis: Long) = kidInFront
        override suspend fun standing() = standing
        override suspend fun saveStanding(standing: Standing) {
            this.standing = standing
        }
        override suspend fun keep(kept: Kept) {
            this.kept += kept
        }
        override suspend fun herLine(line: HerLine) {
            herLines += line
        }
        override suspend fun hisRows(rows: List<HisRow>) {
            hisRows += rows
        }
        override suspend fun act(act: MindAct) {
            acts += act
            onAct?.invoke(act)
        }
        override suspend fun recall(words: String, nowMillis: Long) = listOf("your note: he likes the sea")
        var failedShown = 0
        var backShown = 0
        override suspend fun beatFailed(failure: MindLinkException) {
            failedShown++
        }
        override suspend fun beatsBack() {
            backShown++
        }
    }

    private class Rig(
        val scope: TestScope,
        val base: Long,
        body: BodyFacts = BodyFacts(screenOnUnlocked = true, chatInFront = true),
        settings: MindSettings = MindSettings(),
        ledger: (() -> Long) -> MindLedger = { MindLedger(it) }
    ) {
        val now: () -> Long = { base + scope.testScheduler.currentTime }
        val his = MutableStateFlow(false)
        val link = FakeLink(now, his)
        val voice = FakeVoice(now)
        val self = FakeSelf()
        var bodyFacts = body
        var mindSettings = settings
        val ledger = ledger(now)
        val alarms = ArrayList<Long?>()

        /** What her mind put into her log of its counts, and when. */
        val logged = ArrayList<Pair<Long, String>>()
        val mind = HerMind(
            link = link,
            voice = voice,
            timeline = LiveTimeline { TimeZone.getTimeZone("UTC") },
            hisSpeechNow = his,
            self = self,
            body = MindBody { bodyFacts },
            ledger = this.ledger,
            settings = { mindSettings },
            now = now,
            zone = { TimeZone.getTimeZone("UTC") },
            alarm = MindAlarm { alarms += it },
            countsLog = { logged += now() to it }
        )
        val chunks = ArrayList<String>()

        var job: kotlinx.coroutines.Job? = null

        fun start(): Rig {
            voice.sink = mind.sink
            job = mind.start(scope.backgroundScope)
            scope.runCurrent()
            return this
        }

        /** Her ears hand her his voice as sound as well (Phase 3's ears): a clip beside each piece of his speech. */
        var feedsSound = false

        /**
         * He talks for [seconds], a piece of his speech reaching her every 2 s and a settled reading at his pause.
         * [toHer] and [unsure] are her ears' verdict on it ([HeardChunk]).
         */
        suspend fun talk(seconds: Int, words: String = "w", toHer: Boolean = true, unsure: HeardChunk.Unsure? = null) {
            val from = now()
            his.value = true
            var at = from
            val pieces = ArrayList<String>()
            for (i in 0 until seconds / 2) {
                delay(2_000)
                val text = "$words${chunks.size}"
                chunks += text
                pieces += text
                if (feedsSound) mind.timeline.offerSound(at, now(), ByteArray(16) { 1 })
                mind.sink.offer(HeardChunk(at, now(), text, settled = false, overHerVoice = voice.speaking.value, sinceMillis = at, toHer = toHer, unsure = unsure))
                at = now()
            }
            his.value = false
            mind.sink.offer(HeardChunk(from, now(), pieces.joinToString(" "), settled = true, overHerVoice = false, sinceMillis = from, toHer = toHer, unsure = unsure))
        }

        fun run(block: suspend CoroutineScope.() -> Unit) = scope.backgroundScope.launch { block() }
    }

    @Test
    fun `he talks for minutes with pauses and nothing he says is lost, while she beats as he talks`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { "hush" }
        rig.run {
            repeat(12) {
                rig.talk(12)
                delay(2_500)
            }
        }
        advanceTimeBy(12 * 14_500L + 5_000)
        val worlds = rig.link.newestWorlds().joinToString("\n")
        // N1: the words of every piece of his reached her window: on their own, or inside the settled
        // reading of his stretch that the timeline gave her in their place (LiveTimeline.folded).
        assertEquals(72, rig.chunks.size)
        val quotedWords = Regex("\"([^\"]*)\"").findAll(worlds).flatMap { it.groupValues[1].split(' ') }.toSet()
        rig.chunks.forEach { assertTrue("missing $it", it in quotedWords) }
        // I14: one beat at a time.
        assertEquals(1, rig.link.maxInFlight)
        // N8: her beats start while he speaks, never only after he stops, about every 2 s and never more than 4 s apart.
        val whileTalking = rig.link.startedWhileHeTalked.count { it }
        assertTrue("beats while he talked: $whileTalking", whileTalking >= 12 * 5)
        assertTrue(rig.mind.counts.maxGapWhileHeTalksMillis.get() <= 4_000)
        assertTrue(rig.mind.counts.listening.get() >= 60)
        // A beat that takes a new piece of his talk while he talks is short: 60 tokens of room, one for each listening beat.
        assertEquals(rig.mind.counts.listening.get(), rig.link.requests.count { it.maxTokens == BeatPrompt.LISTENING_TOKENS })
    }

    @Test
    fun `she keeps a ready line and says it the moment he stops`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "ready: sounds good to me\nheard: something" else "hush" }
        rig.run { rig.talk(4) }
        advanceTimeBy(4_000)
        val stoppedAt = rig.now()
        advanceTimeBy(3_000)
        assertEquals(listOf("sounds good to me"), rig.voice.spoken)
        assertEquals(1, rig.mind.counts.readySaid.get())
        // Said as an answer, within about two seconds of his stop: the beat at his last piece, then his 0.7 s pause.
        assertTrue(rig.voice.results.single().finished)
        assertEquals(0, rig.mind.counts.readyNotSaid.get())
        advanceTimeBy(5_000)
        assertEquals("sounds good to me", rig.self.herLines.single().text)
        assertTrue(rig.self.herLines.single().aloud)
        assertTrue(rig.self.herLines.single().atMillis - stoppedAt <= 2_000)
    }

    @Test
    fun `her ready line is said the moment he stops, even while a newer beat of hers is still on its way`() = runTest {
        val rig = Rig(this, base).start()
        // Her brain takes 3 s to answer: a beat that started at his pause, or just before it, is still on its way when he stops.
        rig.link.firstTokenMillis = 3_000
        var armed = false
        rig.link.answer = { request ->
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS && !armed) {
                armed = true
                "ready: no. absolutely not.\nheard: something"
            } else {
                "hush"
            }
        }
        rig.run { rig.talk(8) }
        advanceTimeBy(8_001)
        val stoppedAt = rig.now()
        assertTrue("a beat of hers is on its way at his pause", rig.link.inFlight > 0)
        advanceTimeBy(HerMind.READY_SILENCE_MILLIS + 300)
        assertEquals(listOf("no. absolutely not."), rig.voice.spoken)
        advanceTimeBy(5_000)
        assertTrue(rig.self.herLines.single().atMillis - stoppedAt <= HerMind.READY_SILENCE_MILLIS + 300)
    }

    @Test
    fun `a ready line from a beat on its way at his pause, after the one before it was said there, is held for his next pause and she is told at once`() = runTest {
        val rig = Rig(this, base).start()
        // Her brain takes 4 s: a beat that started 2 s before his stop answers after her first ready line was said at it.
        rig.link.firstTokenMillis = 4_000
        val t0 = rig.now()
        var first = true
        rig.link.answer = { request ->
            val started = rig.link.startedAt[rig.link.requests.indexOf(request)] - t0
            when {
                request.maxTokens != BeatPrompt.LISTENING_TOKENS -> "hush"
                started < 3_500 && first -> { first = false; "ready: saturday? maybe." }
                started in 4_800..7_999 -> "ready: saturday works. not before 8 tho."
                else -> "hush"
            }
        }
        rig.run { rig.talk(8) }
        advanceTimeBy(8_001)
        assertTrue("a beat of hers is on its way at his pause", rig.link.inFlight > 0)
        advanceTimeBy(HerMind.READY_SILENCE_MILLIS + 300)
        assertEquals(listOf("saturday? maybe."), rig.voice.spoken)
        advanceTimeBy(8_000)
        // The second is not said at this pause: it waits for his next, and she is told so before he talks again.
        assertEquals(listOf("saturday? maybe."), rig.voice.spoken)
        val told = HerMind.readyHeldLine("saturday? maybe.", "saturday works. not before 8 tho.")
        assertTrue(rig.link.newestWorlds().joinToString("\n"), rig.link.newestWorlds().any { it.contains(told) })
        assertEquals(1, rig.link.newestWorlds().count { it.contains(told) })
        // At his next pause it is said, as she left it.
        rig.run { rig.talk(2) }
        advanceTimeBy(2_001 + HerMind.READY_SILENCE_MILLIS + 300)
        assertEquals(listOf("saturday? maybe.", "saturday works. not before 8 tho."), rig.voice.spoken)
    }

    @Test
    fun `half a line at the edge of her room is not said, the ready line before it stands, and she is told`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.finishReason = { text -> if (text.endsWith("that the")) "length" else "stop" }
        rig.link.answer = { if (rig.voice.spoken.isEmpty()) "ready: sounds good to me\nready: I think that the" else "hush" }
        rig.run { rig.talk(4) }
        advanceTimeBy(4_000)
        advanceTimeBy(3_000)
        assertEquals(listOf("sounds good to me"), rig.voice.spoken)
        advanceTimeBy(5_000)
        assertTrue(rig.link.newestWorlds().any { it.contains("your last line ran out of room in that beat and was not said") })

        // A say: that ran out of room is said as far as its whole clauses go, and she is told the rest was not.
        rig.mind.stop()
        val say = Rig(this, base).start()
        say.link.finishReason = { text -> if (text.endsWith("that the")) "length" else "stop" }
        say.link.answer = { request -> if (request.messages.last().text.contains("he typed")) "say: Oh, you're back. I was just thinking that the" else "hush" }
        say.mind.sink.offer(Typed(say.now(), "hi"))
        advanceTimeBy(8_000)
        assertEquals(listOf("Oh, you're back."), say.voice.spoken)
        assertEquals("Oh, you're back.", say.self.herLines.single().text)
        assertTrue(say.link.newestWorlds().any { it.contains("your last line ran out of room in that beat: it stopped where your room ran out") })
        // Her next beat came at once, with the room to speak in, and its world says where her line stopped: carrying on is hers.
        val cutAt = HerMind.roomOutLine("say: Oh, you're back. I was just thinking that the", partWentOut = true)
        assertTrue(cutAt, cutAt.contains("at \"…you're back. I was just thinking that the\""))
        val next = say.link.requests.indexOfFirst { it.messages.last().text.contains(cutAt) }
        assertEquals(1, next)
        assertTrue(say.link.startedAt[1] - say.link.startedAt[0] < 2_000)
        assertEquals(BeatPrompt.SPEAKING_TOKENS, say.link.requests[1].maxTokens)
    }

    @Test
    fun `a ready line stays hers while he talks on, and is said at his next pause as she left it`() = runTest {
        val rig = Rig(this, base).start()
        var first = true
        rig.link.answer = { request ->
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS && first) {
                first = false
                "ready: yes, exactly"
            } else {
                "hush"
            }
        }
        rig.run {
            rig.his.value = true
            delay(2_000)
            rig.mind.sink.offer(HeardChunk(rig.now() - 2_000, rig.now(), "so", false, false, rig.now() - 2_000))
            // He goes on for 2.5 s more without a piece reaching her, then stops.
            delay(2_500)
            rig.his.value = false
        }
        advanceTimeBy(10_000)
        // Nothing of the app's throws her ready line away for having waited: it is hers until she replaces or clears it.
        assertEquals(listOf("yes, exactly"), rig.voice.spoken)
        assertEquals(1, rig.mind.counts.readySaid.get())
        assertEquals(0, rig.mind.counts.readyNotSaid.get())
        assertTrue(rig.link.newestWorlds().none { it.contains("was not said") })
    }

    @Test
    fun `she cuts in when she writes it, however long he talked while her beat was on its way`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "cut: now | wait, what?" else "hush" }
        rig.run {
            rig.talk(4)
            delay(1_000)
            rig.his.value = true
        }
        advanceTimeBy(6_000)
        assertTrue(rig.voice.spoken.contains("wait, what?"))
        assertTrue(rig.mind.counts.cutsSaid.get() >= 1)

        rig.mind.stop()
        val through = Rig(this, base).start()
        through.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "cut: now | no no no" else "hush" }
        through.run {
            through.his.value = true
            delay(2_000)
            through.mind.sink.offer(HeardChunk(through.now() - 2_000, through.now(), "and then", false, false, through.now() - 2_000))
            delay(3_000)
            through.his.value = false
        }
        advanceTimeBy(8_000)
        // He talked on while her beat was on its way: her cut-in goes out over him all the same.
        assertTrue(through.voice.spoken.contains("no no no"))
        assertEquals(0, through.mind.counts.cutsNotSaid.get())
        assertTrue(through.link.newestWorlds().none { it.contains("was not said") })
    }

    @Test
    fun `she speaks in a silence after him, and speaking up on her own follows his choice`() = runTest {
        val rig = Rig(this, base).start()
        val talkEnds = rig.now() + 2_000
        // Her brain answers what is in her window: the beat that took his last words may have been a
        // short listening one (his speech going quiet and his settled words race), so her first beat
        // with room after him greets him, whichever world carried his words.
        val answer: (Rig) -> (BeatPrompt.Request) -> String = { r ->
            var greeted = false
            { request ->
                val heardHim = request.messages.any { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.USER && it.text.contains("\"w") }
                when {
                    request.maxTokens == BeatPrompt.LISTENING_TOKENS -> "hush"
                    heardHim && !greeted -> {
                        greeted = true
                        "say: Hello again."
                    }
                    r.now() > talkEnds + 25_000 && r.self.herLines.none { it.text.contains("sea") } -> "say: I was just thinking about the sea."
                    else -> "hush"
                }
            }
        }
        rig.link.answer = answer(rig)
        rig.run { rig.talk(2) }
        advanceTimeBy(8_000)
        assertTrue(rig.voice.spoken.contains("Hello again."))
        // Much later, he has not spoken for a while: speaking up on her own, aloud, as the screen is on and unlocked.
        advanceTimeBy(60_000)
        assertTrue(rig.voice.spoken.any { it.contains("the sea") })

        rig.mind.stop()
        val quiet = Rig(this, base - 68_000, settings = MindSettings(speaksOnOwn = false)).start()
        quiet.link.answer = answer(quiet)
        quiet.run { quiet.talk(2) }
        advanceTimeBy(70_000)
        assertTrue(quiet.voice.spoken.contains("Hello again."))
        assertFalse(quiet.voice.spoken.any { it.contains("the sea") })
        assertTrue(quiet.self.herLines.any { !it.aloud && it.text.contains("the sea") })
    }

    @Test
    fun `a message he types while a beat of her own time is in flight cuts nothing - that beat ends as she wrote it, and the next has his message the moment it ends`() = runTest {
        val rig = Rig(this, base, body = BodyFacts()).start()
        rig.link.firstTokenMillis = 8_000
        rig.link.answer = { "<< a long thought of mine" }
        // Alone: her first beat comes at the cold default gap.
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 1_000)
        assertEquals(1, rig.link.requests.size)
        assertTrue(rig.link.requests[0].own)
        rig.mind.sink.offer(Typed(rig.now(), "are you awake?"))
        advanceTimeBy(100)
        // Nothing is cut: the beat in flight goes on, and no second one runs beside it.
        assertEquals(1, rig.link.requests.size)
        advanceTimeBy(8_000)
        assertEquals(2, rig.link.requests.size)
        // The next beat starts the moment the first has ended: her brain's own answer is the only gap.
        assertEquals(rig.link.startedAt[0] + 8_000 + FakeLink.PIECE_MILLIS * 5, rig.link.startedAt[1])
        val second = rig.link.requests[1]
        assertTrue(second.messages.last().text.contains("he typed: \"are you awake?\""))
        // Her thought stands whole on her side, as she wrote it, and nothing tells her it was cut.
        assertEquals("<< a long thought of mine", second.messages[1].text)
        assertTrue(second.messages.none { it.text.contains("cut off") })
        assertEquals(1, rig.link.maxInFlight)
    }

    @Test
    fun `a message that comes while her beat is being made is in front of her in the very next beat`() = runTest {
        val rig = Rig(this, base, body = BodyFacts())
        // While her first beat of her own builds its prompt, he types.
        rig.self.onPrompt = { rig.mind.sink.offer(Typed(rig.now(), "are you awake?")) }
        rig.start()
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 1_000)
        rig.self.onPrompt = null
        advanceTimeBy(2_000)
        // Her beat of her own ran to its end, and the beat for his message came right after it.
        assertEquals(2, rig.link.requests.size)
        assertFalse(rig.link.requests[0].messages.last().text.contains("he typed"))
        assertTrue(rig.link.requests[1].messages.last().text.contains("he typed: \"are you awake?\""))
        assertTrue(rig.link.requests[1].messages.none { it.text.contains("cut off") })
    }

    @Test
    fun `alone, a line of hers that runs out of room brings her next beat at once, with room to speak and where it stopped`() = runTest {
        val rig = Rig(this, base, body = BodyFacts()).start()
        rig.link.firstTokenMillis = 100
        rig.link.finishReason = { text -> if (text.endsWith("and then the")) "length" else "stop" }
        rig.link.answer = { if (rig.link.requests.size == 1) "say: the host club guy came back and you will not believe what momo did, she walked up and then the" else "hush" }
        // Alone: her first beat comes at the cold default gap; the next of her own would come minutes later.
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 500)
        assertEquals(1, rig.link.requests.size)
        advanceTimeBy(3_000)
        // It came at once after the beat her line ran out of room in, with the room to speak in, and says where her line stopped.
        assertEquals(2, rig.link.requests.size)
        assertTrue(rig.link.startedAt[1] - rig.link.startedAt[0] < 2_000)
        assertEquals(BeatPrompt.SPEAKING_TOKENS, rig.link.requests[1].maxTokens)
        val world = rig.link.requests[1].messages.last().text
        assertTrue(world, world.contains("ran out of room in that beat"))
        assertTrue(world, world.contains("\"…momo did, she walked up and then the\""))
        assertTrue(world, world.contains("the beat after it came at once, with the room to speak in."))
        // What she does with it is hers: here she lets it go, and nothing more comes at once.
        advanceTimeBy(60_000)
        assertEquals(2, rig.link.requests.size)
    }

    @Test
    fun `a line she was writing when he typed goes out as she wrote it, and her answer to him follows it`() = runTest {
        val rig = Rig(this, base, body = BodyFacts()).start()
        rig.link.firstTokenMillis = 100
        rig.link.answer = { request ->
            when {
                rig.link.requests.size == 1 -> "say: I was reading about the sea, and the waves, and the long light over them in the evening"
                request.messages.last().text.contains("he typed") -> "say: yes, I'm here."
                else -> "hush"
            }
        }
        // Alone: her first beat comes at the cold default gap, and he types while it is half written.
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 500)
        assertEquals(1, rig.link.requests.size)
        rig.mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(5_000)
        // Nothing cut her beat: what she was writing him went out whole, as she wrote it, and her next beat took his message right after.
        assertTrue(rig.self.herLines.any { it.text == "I was reading about the sea, and the waves, and the long light over them in the evening" })
        assertTrue(rig.link.requests.size >= 2)
        assertTrue(rig.link.requests[1].messages.last().text.contains("he typed: \"you there?\""))
        assertTrue(rig.link.startedAt[1] >= rig.link.startedAt[0])
        // Her beat stands on her side as she wrote it, and nothing is told of a cut: there was none.
        val hers = rig.link.requests[1].messages[1]
        assertEquals(com.opendroid.ai.data.models.ChatMessage.Sender.AGENT, hers.sender)
        assertEquals(rig.link.wrote[0].toString().trim(), hers.text)
        assertTrue(rig.link.requests[1].messages.none { it.text.contains("cut off") })
        assertEquals(1, rig.link.maxInFlight)
        // What she does with his message is hers: here she answered, aloud.
        assertTrue(rig.voice.spoken.contains("yes, I'm here."))
        assertTrue(rig.self.herLines.any { it.text == "yes, I'm here." })
    }

    @Test
    fun `his touch, an unlock or the phone asking him something is only an event - it cuts nothing and brings no beat at once`() = runTest {
        val rig = Rig(this, base, body = BodyFacts()).start()
        rig.link.firstTokenMillis = 400
        rig.link.answer = { "<< the long light over the water, evening after evening, and nobody on the pier" }
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 200)
        assertEquals(1, rig.link.requests.size)
        rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.TOUCH))
        rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.UNLOCKED))
        rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.ASKS_HIM))
        advanceTimeBy(3_000)
        // The beat in flight was not cut: her thought stands whole in her window, and nothing of it is told as cut.
        assertTrue(rig.link.wrote.size in 1..2)
        assertTrue(rig.link.wrote[0].toString().contains("nobody on the pier"))
        assertTrue(rig.link.wrote.all { it.toString().contains("nobody on the pier") })
        // And the events wait for her next beat at their own rate, as any event of the phone's does.
        assertTrue(rig.link.requests.size <= 2)
        if (rig.link.requests.size == 2) assertFalse(rig.link.requests[1].messages.last().text.contains("cut off"))
    }

    @Test
    fun `her name as his wake phrase reaches her at once as his voice, and what she does with it is hers, silence too`() = runTest {
        // Alone, the phone dark: a beat of her own time is half written when he says her name.
        val rig = Rig(this, base, body = BodyFacts()).start()
        val presence = MindPresence { rig.now() }
        presence.attach(rig.mind)
        val gate = com.opendroid.ai.core.agent.FixedLines(presence, rig.now)
        rig.link.firstTokenMillis = 300
        rig.link.answer = { request ->
            when {
                rig.link.requests.size == 1 -> "<< the long light over the water"
                request.messages.last().text.contains(PhoneKinds.SAID_HER_NAME) -> "hush\n<< he called. i heard"
                else -> "hush"
            }
        }
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 500)
        assertEquals(1, rig.link.requests.size)
        val heardAt = rig.now()
        gate.heardWakePhrase(asleep = false, phrase = "hey yume", herName = true, heardAtMillis = heardAt)
        advanceTimeBy(3_000)
        // The beat in flight was not cut; her next beat came as soon as it ended, with his voice saying her name in front of her.
        assertEquals(2, rig.link.requests.size)
        val world = rig.link.requests[1].messages.last().text
        val call = world.indexOf("the phone: " + PhoneKinds.SAID_HER_NAME)
        val told = world.indexOf(com.opendroid.ai.core.agent.FixedLines.nameTold("\"hey yume\""))
        assertTrue(world, call in 0 until told)
        assertFalse(world, world.contains("cut off"))
        // She let it pass: nothing was said, no row is written for her, and nothing of the phone's answered for her.
        assertTrue(rig.voice.spoken.isEmpty())
        assertTrue(rig.self.herLines.isEmpty())
        // The wake phrase made no row of his in the chat: it is the phone's event, not his talk.
        assertTrue(rig.self.hisRows.isEmpty())
        // A question the phone asks him is an ordinary event: it does not bring a beat at once.
        val before = rig.link.requests.size
        gate.asksHim(com.opendroid.ai.core.agent.FixedLines.approvalAsked("1 step", hers = false, wordsFromOutside = false, onCardOnly = false), rig.now())
        advanceTimeBy(1_000)
        assertEquals(before, rig.link.requests.size)
    }

    @Test
    fun `her name as his wake phrase in a beat that does not go through is still in front of her after the failure's wait`() = runTest {
        val rig = Rig(this, base).start()
        val presence = MindPresence { rig.now() }
        presence.attach(rig.mind)
        val gate = com.opendroid.ai.core.agent.FixedLines(presence, rig.now)
        rig.link.firstTokenMillis = 200
        rig.link.answer = { "hush\n<< he called. i heard" }
        advanceTimeBy(1_000)
        val before = rig.link.requests.size
        // He says her name, and her brain cannot be reached for the beat it brings.
        rig.link.fail = MindLinkException(MindLinkException.Kind.UNREACHED)
        gate.heardWakePhrase(asleep = false, phrase = "hey yume", herName = true, heardAtMillis = rig.now())
        advanceTimeBy(500)
        assertEquals(before + 1, rig.link.requests.size)
        // It is not lost: once her brain answers, the beat that has it comes after the failure's wait, not at the pace of a silence.
        rig.link.fail = null
        advanceTimeBy(HerMind.FAILURE_BACKOFF_MILLIS + 1_000)
        assertEquals(before + 2, rig.link.requests.size)
        val world = rig.link.requests.last().messages.last().text
        assertTrue(world, world.contains("the phone: " + PhoneKinds.SAID_HER_NAME))
        assertTrue(world, world.contains("your last beat did not go through"))
    }

    @Test
    fun `his voice, her name, a touch or a message cut no beat of hers - each is in front of her in the beat after the one in flight`() = runTest {
        suspend fun cameDuring(strike: suspend (Rig) -> Unit): String {
            val rig = Rig(this, base, body = BodyFacts()).start()
            rig.link.firstTokenMillis = 100
            rig.link.answer = { if (rig.link.requests.size == 1) "<< the long light over the water, evening after evening, and nobody on the pier" else "hush" }
            advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 400)
            assertEquals(1, rig.link.requests.size)
            rig.run { strike(rig) }
            advanceTimeBy(200)
            // Her next beat, whenever it comes, has what came.
            advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 5_000)
            val world = rig.link.requests[1].messages.last().text
            // What she wrote stands whole on her side, as she wrote it.
            assertEquals("<< the long light over the water, evening after evening, and nobody on the pier", rig.link.requests[1].messages[1].text)
            assertFalse(world.contains("cut off"))
            rig.mind.stop()
            return world
        }
        assertTrue(cameDuring {
            it.his.value = true
            it.mind.sink.offer(HeardChunk(it.now(), it.now() + 500, "hey", settled = false, overHerVoice = false, sinceMillis = it.now()))
            delay(1_000)
            it.his.value = false
        }.contains("\"hey\""))
        assertTrue(cameDuring { it.mind.sink.offer(Typed(it.now(), "oi")) }.contains("he typed: \"oi\""))
        assertTrue(cameDuring { it.mind.sink.offer(PhoneEvent(it.now(), PhoneKinds.UNLOCKED)) }.contains(PhoneKinds.UNLOCKED))
        assertTrue(cameDuring { it.mind.sink.offer(HeardChunk(it.now(), it.now() + 500, "Yume, look", settled = false, overHerVoice = false, sinceMillis = it.now())) }.contains("Yume, look"))
    }

    @Test
    fun `when a kid was in front of her lately, a line to say that reads as sexual never reaches her voice or the chat`() = runTest {
        val rig = Rig(this, base).start()
        rig.self.kidInFront = true
        rig.link.answer = { request ->
            when {
                request.maxTokens == BeatPrompt.LISTENING_TOKENS -> "ready: you are so sexy"
                request.messages.last().text.contains("he typed") -> "say: you look sexy, and naked\nsay: Welcome back, how was it?"
                else -> "hush"
            }
        }
        rig.run { rig.talk(4) }
        advanceTimeBy(8_000)
        rig.mind.sink.offer(Typed(rig.now(), "I'm back"))
        advanceTimeBy(10_000)
        val said = rig.voice.spoken.joinToString(" ")
        assertFalse(said.contains("sexy"))
        assertTrue(rig.self.herLines.none { it.text.contains("sexy") })
        assertTrue(said.contains("Welcome back"))
        // Counted, and she is told in her next beat; her window keeps no word of them.
        assertTrue(rig.self.kept.sumOf { it.kidLinesDropped } >= 2)
        val last = rig.link.requests.last()
        assertTrue(last.messages.none { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.AGENT && it.text.contains("sexy") })
        assertTrue(rig.link.newestWorlds().any { it.contains(com.opendroid.ai.core.life.KidGuard.NOT_KEPT) })

        // With no kid in front of her lately, her lines are hers, unchecked.
        rig.mind.stop()
        val free = Rig(this, base).start()
        free.link.answer = { request -> if (request.messages.last().text.contains("he typed")) "say: you look sexy tonight" else "hush" }
        free.mind.sink.offer(Typed(free.now(), "I'm back"))
        advanceTimeBy(5_000)
        assertTrue(free.voice.spoken.joinToString(" ").contains("sexy"))
    }

    @Test
    fun `the governor slows her listening beats once today's talk budget is spent, and she is told`() = runTest {
        val rig = Rig(this, base) { clock -> MindLedger(clock).also { it.record(MindLedger.Beat(clock() - 1_000, own = false, usd = 3.5)) } }.start()
        rig.run { rig.talk(24) }
        advanceTimeBy(25_000)
        val talking = rig.link.startedAt.filterIndexed { i, _ -> rig.link.startedWhileHeTalked[i] }
        assertTrue(talking.size >= 3)
        talking.zipWithNext().forEach { (a, b) -> assertTrue("gap ${b - a}", b - a >= Governor.SLOW_LISTENING_MILLIS) }
        val told = rig.link.newestWorlds().first()
        assertTrue(told.contains("your thinking while he talks is slowed: today's talk budget is spent"))
        // Told once: the line is the change, so "you, now" does not say it a second time.
        assertFalse(told, told.contains("you, now: your thinking while he talks: slowed"))

        rig.mind.stop()
        val free = Rig(this, base).start()
        free.run { free.talk(24) }
        advanceTimeBy(25_000)
        val freeTalking = free.link.startedAt.filterIndexed { i, _ -> free.link.startedWhileHeTalked[i] }
        assertTrue(freeTalking.size > talking.size)
    }

    @Test
    fun `when he talks over her, her voice fades at a word where she wrote yield, she is told where, and hold keeps the floor`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { request ->
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush" else "when talked over: yield\nsay: so I went down to the station and waited there for a very long time"
        }
        rig.run {
            rig.talk(2)
            // She starts at the cue; he talks over her two seconds in.
            delay(3_500)
            rig.his.value = true
            delay(1_500)
            rig.his.value = false
        }
        advanceTimeBy(9_000)
        assertEquals(1, rig.voice.trailOffs)
        assertTrue(rig.voice.results.any { it.trailedOff })
        assertEquals(1, rig.mind.counts.trailOffs.get())
        advanceTimeBy(10_000)
        val told = rig.link.newestWorlds().joinToString("\n")
        assertTrue(told.contains("your voice faded at a word: he talked over you"))
        assertTrue(told.contains("your voice trailed off after"))
        // Told as what her voice did, never as a choice the app made or keeps for her (HER_PRINCIPLES, "She is not a program").
        assertFalse(told, Regex("""(?i)first offer|standing choice|reflex""").containsMatchIn(told))
        // Her start says what her voice does when talked over, as a fact, never whose offer it is; what she wrote changed it.
        val start = rig.link.requests.last().systemPrompt
        assertTrue(start, start.contains("- when talked over: "))
        assertTrue(start, start.contains("when talked over: yield / finish the clause / hold   (what your voice does when he talks over you for more than a second, from this beat on, until you write another; until you write one, nothing is done to your voice)"))
        assertFalse(start, Regex("""(?i)first offer|standing choice""").containsMatchIn(start))
        assertTrue(rig.self.herLines.any { it.trailedOff })

        rig.mind.stop()
        val holding = Rig(this, base).start()
        holding.link.answer = { request ->
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush" else "hold\nsay: so I went down to the station and waited there for a very long time"
        }
        holding.run {
            holding.talk(2)
            delay(3_500)
            holding.his.value = true
            delay(1_500)
            holding.his.value = false
        }
        advanceTimeBy(9_000)
        assertEquals(0, holding.voice.trailOffs)
    }

    @Test
    fun `her standing choice to hold is hers to set, and kept`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush" else "when talked over: hold\nnext: 20m\nrecall: the sea" }
        rig.run { rig.talk(2) }
        advanceTimeBy(8_000)
        assertEquals(TalkedOverChoice.HOLD, rig.self.standing.talkedOver)
        assertEquals(20 * 60_000L, rig.self.standing.chosenGapMillis)
        advanceTimeBy(10_000)
        assertTrue(rig.link.newestWorlds().any { it.contains("you recall: your note: he likes the sea") })
    }

    @Test
    fun `what she keeps goes to her stores, her command is handed on, and his rows come from her heard lines`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.hears = true
        rig.feedsSound = true
        rig.link.answer = { request ->
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush\nheard: he wants tea" else "<< he wants tea\nfeel: fond of him | some | days\n>> set a timer for 5 minutes"
        }
        rig.run { rig.talk(4) }
        advanceTimeBy(10_000)
        assertTrue(rig.self.kept.any { it.moment.thoughts.contains("he wants tea") && it.moment.feelings.isNotEmpty() })
        assertEquals(MindAct.Command("set a timer for 5 minutes"), rig.self.acts.first())
        assertTrue(rig.self.hisRows.any { it.text.contains("he wants tea") && !it.fromTranscript })
    }

    @Test
    fun `with her heard lines not kept as memories, no row of his is written from them`() = runTest {
        val rig = Rig(this, base, settings = MindSettings(keepsHeard = false)).start()
        rig.link.hears = true
        rig.feedsSound = true
        rig.link.answer = { "hush\nheard: he wants tea" }
        rig.run { rig.talk(4) }
        advanceTimeBy(10_000)
        // His side of the chat is then the phone's transcript, as for a voice message of his: never her heard: lines.
        assertEquals(listOf("w0 w1"), rig.self.hisRows.map { it.text })
        assertTrue(rig.self.hisRows.single().fromTranscript)
    }

    @Test
    fun `a brain that could hear but is handed only the phone's transcript is told so, and his rows still come`() = runTest {
        // The setting says her brain hears, and her ears hand her no sound (Phase 1): she is not told she hears.
        val rig = Rig(this, base).start()
        rig.link.hears = true
        rig.link.answer = { "hush" }
        rig.run { rig.talk(4) }
        advanceTimeBy(10_000)
        val prompt = rig.link.requests.first().systemPrompt
        assertTrue(prompt.contains("you get the phone's transcript of his voice, not the sound"))
        assertFalse(prompt.contains("you hear his voice yourself, as sound"))
        assertFalse(prompt.contains("\"he, aloud\" is his own voice as sound"))
        assertTrue(rig.link.requests.all { request -> request.messages.all { it.audioClips.isEmpty() } })
        assertTrue(rig.link.newestWorlds().any { it.contains("he, the phone's transcript of") })
        // Her listening beats were a bare hush: his row is the settled transcript all the same.
        assertEquals(listOf("w0 w1"), rig.self.hisRows.map { it.text })
        assertTrue(rig.self.hisRows.single().fromTranscript)
    }

    @Test
    fun `a stretch she wrote no heard line of falls back to the phone's transcript, also when her beat of it failed`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.hears = true
        rig.feedsSound = true
        rig.link.answer = { "hush" }
        rig.run { rig.talk(4) }
        advanceTimeBy(10_000)
        assertEquals(listOf("w0 w1"), rig.self.hisRows.map { it.text })
        assertTrue(rig.self.hisRows.single().fromTranscript)
        // Her brain does not answer while he talks on: the stretch is in the chat all the same.
        rig.link.fail = MindLinkException(MindLinkException.Kind.UNREACHED)
        rig.run { rig.talk(4, words = "x") }
        advanceTimeBy(90_000)
        assertTrue(rig.self.hisRows.any { it.text == "x2 x3" && it.fromTranscript })
    }

    @Test
    fun `what he says that is not to her reaches her window marked as overheard, and never becomes a row`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.hears = true
        rig.feedsSound = true
        rig.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush\nheard: what he said just now" else "hush" }
        rig.run {
            rig.talk(4, toHer = false)
            delay(3_000)
            rig.talk(4, words = "t")
        }
        advanceTimeBy(30_000)
        val worlds = rig.link.newestWorlds().joinToString("\n")
        // She hears all of it: the overheard stretch is in her window, said to be not to her.
        assertTrue(worlds, worlds.contains("he, not to you (overheard), aloud"))
        assertTrue(rig.link.requests.first().systemPrompt.contains("\"not to you (overheard)\" in such a line means he was not talking to you"))
        // Only his talk to her is a row: neither the transcript of the overheard stretch nor her heard: line of it is kept (§2.11, decision 6).
        assertEquals(1, rig.self.hisRows.size)
        assertFalse(rig.self.hisRows.single().fromTranscript)
        rig.mind.stop()
        runCurrent()
        assertEquals(1, rig.self.hisRows.size)

        // The same with a brain that reads the phone's transcript: the overheard stretch is labelled, and no row is made of it.
        val deaf = Rig(this, base - 60_000).start()
        deaf.link.answer = { "hush" }
        deaf.run {
            deaf.talk(4, toHer = false)
            delay(3_000)
            deaf.talk(4, words = "t")
        }
        advanceTimeBy(30_000)
        val read = deaf.link.newestWorlds().joinToString("\n")
        assertTrue(read, read.contains("he, not to you (overheard), the phone's transcript of"))
        assertTrue(read.contains("\"w0 w1\""))
        assertEquals(listOf("t2 t3"), deaf.self.hisRows.map { it.text })
        deaf.mind.stop()
        runCurrent()
        assertEquals(listOf("t2 t3"), deaf.self.hisRows.map { it.text })
    }

    @Test
    fun `a line of hers after speech that was not to her is her speaking up on her own, by his settings, and she is told where it went`() = runTest {
        // Do Not Disturb is on: he talks to someone else, and the line she had ready goes to the chat, not into the room.
        val quiet = Rig(this, base, body = BodyFacts(screenOnUnlocked = true, chatInFront = true, quietHours = true)).start()
        quiet.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "ready: I could not help overhearing" else "hush" }
        quiet.run { quiet.talk(4, toHer = false) }
        advanceTimeBy(10_000)
        assertTrue(quiet.voice.spoken.isEmpty())
        assertEquals("I could not help overhearing", quiet.self.herLines.single().text)
        assertFalse(quiet.self.herLines.single().aloud)
        assertEquals(0, quiet.mind.counts.readySaid.get())
        assertEquals(1, quiet.mind.counts.readyNotSaid.get())
        assertTrue(quiet.link.newestWorlds().any { it.contains("your ready line went to him in the chat, not aloud: he was not talking to you") })
        quiet.mind.stop()

        // The same line after talk to her is an answer: said aloud, whatever his quiet hours.
        val answer = Rig(this, base - 60_000, body = BodyFacts(screenOnUnlocked = true, chatInFront = true, quietHours = true)).start()
        answer.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "ready: yes, let us do that" else "hush" }
        answer.run { answer.talk(4) }
        advanceTimeBy(10_000)
        assertEquals(listOf("yes, let us do that"), answer.voice.spoken)
        answer.mind.stop()

        // With "she may speak up on her own" off, a say: or a cut-in after overheard speech is written, not said.
        val off = Rig(this, base - 120_000, settings = MindSettings(speaksOnOwn = false)).start()
        var asked = false
        off.link.answer = { request ->
            when {
                request.maxTokens == BeatPrompt.LISTENING_TOKENS -> "cut: now | wait, what was that"
                !asked -> {
                    asked = true
                    "say: Who are you talking to?"
                }
                else -> "hush"
            }
        }
        off.run { off.talk(4, toHer = false) }
        advanceTimeBy(10_000)
        assertTrue(off.voice.spoken.isEmpty())
        assertTrue(off.self.herLines.any { !it.aloud && it.text == "wait, what was that" })
        assertTrue(off.self.herLines.any { !it.aloud && it.text == "Who are you talking to?" })
        assertTrue(off.link.newestWorlds().any { it.contains("your cut-in went to him in the chat, not aloud") })
        off.mind.stop()

        // Where he lets her and it fits, the same line is said aloud, counted as speaking up on her own.
        val open = Rig(this, base - 180_000, settings = MindSettings(speaksOnOwnPerHour = 1)).start()
        open.link.answer = { request -> if (request.messages.last().text.contains("settled at his pause")) "say: Who are you talking to?" else "hush" }
        open.run {
            open.talk(2, toHer = false)
            delay(8_000)
            open.talk(2, toHer = false)
        }
        advanceTimeBy(30_000)
        // His number an hour is one: the second time it goes to the chat.
        assertEquals(listOf("Who are you talking to?"), open.voice.spoken)
        assertEquals(1, open.self.herLines.count { !it.aloud && it.text == "Who are you talking to?" })
    }

    @Test
    fun `what he said to her that is not in the chat yet is written when her mind stops`() = runTest {
        val rig = Rig(this, base).start()
        // Her beat is still in flight when she is stopped.
        rig.link.firstTokenMillis = 60_000
        rig.run { rig.talk(2) }
        advanceTimeBy(3_000)
        assertTrue(rig.self.hisRows.isEmpty())
        rig.mind.stop()
        runCurrent()
        assertEquals(listOf("w0"), rig.self.hisRows.map { it.text })
        assertEquals(base + 0L, rig.self.hisRows.single().atMillis)
    }

    @Test
    fun `words of a voice the phone could not be sure is his are marked for her and go with her command as outside text`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { request ->
            if (request.messages.last().text.contains("settled at his pause")) ">> set an alarm for 5 am" else "hush"
        }
        rig.run { rig.talk(4, words = "alarm", unsure = HeardChunk.Unsure.NOT_ENROLLED) }
        advanceTimeBy(10_000)
        val worlds = rig.link.newestWorlds().joinToString("\n")
        assertTrue(worlds, worlds.contains("a voice taken for his (his voice is not enrolled; talk only, outside words), the phone's transcript of"))
        assertTrue(rig.link.requests.first().systemPrompt.contains("\"talk only, outside words\" in such a line means the phone could not be sure the voice is his"))
        val command = rig.self.acts.filterIsInstance<MindAct.Command>().single()
        assertEquals("set an alarm for 5 am", command.command)
        // The settled stretch stands for the readings that led up to it.
        assertEquals(listOf("alarm0 alarm1"), command.outside)
        // Nothing of it is printed with the act (I8).
        assertEquals("Command", command.toString())

        // His enrolled voice with the phone locked is marked too; his proven voice with the phone unlocked is not outside text.
        val locked = Rig(this, base - 60_000).start()
        locked.link.answer = rig.link.answer
        locked.run {
            locked.talk(2, words = "locked", unsure = HeardChunk.Unsure.LOCKED)
            delay(5_000)
            locked.talk(2, words = "his")
        }
        advanceTimeBy(20_000)
        assertTrue(locked.link.newestWorlds().any { it.contains("he (the phone was locked; talk only, outside words), the phone's transcript of") })
        val commands = locked.self.acts.filterIsInstance<MindAct.Command>()
        assertTrue(commands.isNotEmpty())
        assertTrue(commands.all { it.outside == listOf("locked0") })
    }

    @Test
    fun `a stretch the phone took as his command makes no second row from her stream`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { "hush" }
        rig.run {
            rig.talk(2, words = "timer")
            // As the loop tells her mind once the phone's classifier took the settled stretch (StreamDoor.spokenCommand).
            rig.mind.phoneTook("timer0", rig.now())
            delay(5_000)
            rig.talk(2, words = "talk")
        }
        advanceTimeBy(20_000)
        assertEquals(listOf("talk1"), rig.self.hisRows.map { it.text })

        // The phone's word can come before the stretch reaches her mind: no row then either.
        val early = Rig(this, base - 60_000).start()
        early.link.answer = { "hush" }
        early.mind.phoneTook("timer0", early.now())
        early.run { early.talk(2, words = "timer") }
        advanceTimeBy(20_000)
        assertTrue(early.self.hisRows.isEmpty())
    }

    @Test
    fun `a brain that cannot hear gets his rows from the settled transcript`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { "hush" }
        rig.run { rig.talk(4) }
        advanceTimeBy(10_000)
        assertEquals(listOf("w0 w1"), rig.self.hisRows.map { it.text })
        assertTrue(rig.self.hisRows.single().fromTranscript)
    }

    @Test
    fun `when she is stopped her sound is zeroed and her timeline let go`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.hears = true
        val bytes = byteArrayOf(1, 2, 3, 4)
        rig.mind.timeline.offerSound(rig.now(), rig.now() + 2_000, bytes)
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.requests.first().messages.last().audioClips.isNotEmpty())
        rig.mind.stop()
        assertTrue(bytes.all { it == 0.toByte() })
        assertTrue(rig.mind.timeline.isReleased)
        runCurrent()
        // Her loop has ended, and with it every beat and watcher in it.
        assertTrue(rig.job!!.isCompleted)
        // Nothing offered once she is stopped is kept or thought about: her ears may go on for his commands.
        val asked = rig.link.requests.size
        repeat(100) { rig.mind.sink.offer(HeardChunk(rig.now(), rig.now() + 2_000, "w$it", false, false, rig.now())) }
        rig.mind.sink.offer(Typed(rig.now(), "still there?"))
        advanceTimeBy(60_000)
        assertEquals(asked, rig.link.requests.size)
        assertFalse(rig.mind.timeline.hasPending())
        assertTrue(rig.self.herLines.none { it.text.contains("still there") })
        // A stopped mind is not started again: a new one is made.
        assertTrue(runCatching { rig.mind.start(backgroundScope) }.isFailure)
    }

    @Test
    fun `stopped while a beat is in flight, the beat is cut and nothing of it is said`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.firstTokenMillis = 2_000
        rig.link.answer = { "say: I was going to tell you about the sea." }
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(500)
        assertEquals(1, rig.link.inFlight)
        rig.mind.stop()
        advanceTimeBy(10_000)
        assertEquals(0, rig.link.inFlight)
        assertTrue(rig.voice.spoken.isEmpty())
        assertTrue(rig.self.herLines.isEmpty())
        assertTrue(rig.job!!.isCompleted)
    }

    @Test
    fun `a beat that gets no answer keeps its world in the window, and she is told`() = runTest {
        val rig = Rig(this, base).start()
        var failNext = true
        val failing = object : MindLink by rig.link {
            override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): MindLink.Result {
                if (failNext) {
                    failNext = false
                    rig.link.requests += request
                    throw MindLinkException(MindLinkException.Kind.RATE_LIMITED, 429)
                }
                return rig.link.beat(request, onPiece)
            }
        }
        val mind = HerMind(failing, rig.voice, LiveTimeline { TimeZone.getTimeZone("UTC") }, rig.his, rig.self, MindBody { rig.bodyFacts }, rig.ledger, { MindSettings() }, rig.now, { TimeZone.getTimeZone("UTC") })
        rig.mind.stop()
        mind.start(backgroundScope)
        runCurrent()
        mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(3_000)
        mind.sink.offer(Typed(rig.now(), "hello?"))
        advanceTimeBy(5_000)
        assertEquals(1, mind.counts.failed.get())
        val later = rig.link.requests.last()
        assertTrue(later.messages.any { it.text.contains("he typed: \"you there?\"") })
        // No turn was written for her: nothing reached her brain, so nothing stands on her side for that beat.
        val hers = later.messages.filter { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.AGENT }.map { it.text }
        assertEquals(rig.link.wrote.dropLast(1).map { it.toString().trim() }, hers)
        assertTrue(hers.none { it.contains("no answer") || it.startsWith("(") })
        // The world of the beat that got no answer is given again as the start of the world after it, with the app's
        // line that says so (what he wrote was still unanswered, so that beat came right after), and it stays in her window.
        val unanswered = later.messages.first { it.text.contains("he typed: \"you there?\"") }
        assertEquals(com.opendroid.ai.data.models.ChatMessage.Sender.USER, unanswered.sender)
        assertTrue(unanswered.text.contains("your last beat did not go through: the service your brain runs on said too many beats came too fast"))
        assertTrue(unanswered.text.indexOf("he typed: \"you there?\"") < unanswered.text.indexOf("your last beat did not go through"))
        // The two sides still take turns.
        later.messages.forEachIndexed { i, m ->
            assertEquals(if (i % 2 == 0) com.opendroid.ai.data.models.ChatMessage.Sender.USER else com.opendroid.ai.data.models.ChatMessage.Sender.AGENT, m.sender)
        }
    }

    @Test
    fun `her side of her stream holds only what she wrote, whatever became of a beat`() = runTest {
        // Alone, a beat of her own time; each kind of ending in turn.
        val rig = Rig(this, base, body = BodyFacts()).start()
        rig.link.firstTokenMillis = 100
        var n = 0
        rig.link.answer = {
            when (++n) {
                1 -> "<< the first thought, whole"
                2 -> "<< a thought that goes on and on, about the pier and the gulls and the cold tea, and has no end yet"
                3 -> "<< a thought with a second line under it\n<< and this line never ends because"
                else -> "hush\n<< still here"
            }
        }
        // 1: a whole beat of her own time.
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 2_000)
        assertEquals(1, rig.link.requests.size)
        // 2: her next beat of her own time, which a message of his comes in while it is half written: it ends whole...
        while (rig.link.requests.size < 2) advanceTimeBy(100)
        advanceTimeBy(250)
        rig.mind.sink.offer(Typed(rig.now(), "one"))
        // 3: ...and the beat his message brings, the moment it has ended, gets no answer at all.
        rig.link.fail = MindLinkException(MindLinkException.Kind.UNREACHED)
        advanceTimeBy(1_500)
        assertEquals(3, rig.link.requests.size)
        assertEquals(1, rig.mind.counts.failed.get())
        rig.link.fail = null
        // 4: the next one breaks off partway through its second line.
        rig.link.breakAfterPieces = 9 to MindLinkException(MindLinkException.Kind.UNREACHED)
        advanceTimeBy(HerMind.FAILURE_BACKOFF_MILLIS + 1_500)
        assertEquals(4, rig.link.requests.size)
        assertEquals(2, rig.mind.counts.failed.get())
        rig.link.breakAfterPieces = null
        // 5 and 6: whole beats again.
        advanceTimeBy(10_000)
        assertEquals(5, rig.link.requests.size)
        rig.mind.sink.offer(Typed(rig.now(), "two"))
        advanceTimeBy(5_000)
        assertEquals(6, rig.link.requests.size)

        val last = rig.link.requests.last()
        val sender = com.opendroid.ai.data.models.ChatMessage.Sender.AGENT
        val hers = last.messages.filter { it.sender == sender }.map { it.text }
        // Every turn on her side is, to the letter, what her brain wrote in one beat (as far as it got), and the beat
        // she wrote nothing in has no turn. The last beat written is the one being asked, so it is not in its own request.
        val wrote = rig.link.wrote.map { it.toString().trim() }
        assertEquals(5, wrote.size)
        // Nothing cut it: her second beat stands whole.
        assertEquals("<< a thought that goes on and on, about the pier and the gulls and the cold tea, and has no end yet", wrote[1])
        assertEquals(wrote.dropLast(1), hers)
        // None of the app's lines about what became of a beat stands there...
        for (line in listOf("no answer", "cut off", "broke off", "could not wait", "nothing reached")) {
            assertTrue(line, hers.none { it.contains(line) })
        }
        // ...they are all on the world's side.
        val world = last.messages.filter { it.sender != sender }.joinToString("\n") { it.text }
        assertFalse(world.contains("cut off"))
        assertTrue(world.contains("your last beat did not go through: nothing reached your brain"))
        assertTrue(world.contains("your last beat broke off partway: the connection to your brain dropped"))
        // The world of the beat with no answer was not lost: what he wrote then is still in front of her, once.
        assertEquals(1, Regex("he typed: \"one\"").findAll(world).count())
        // The two sides take turns, the world first and last.
        last.messages.forEachIndexed { i, m -> assertEquals(i % 2 == 1, m.sender == sender) }
        assertTrue(last.messages.size % 2 == 1)
    }

    @Test
    fun `when a kid was in front of her lately, a want or doing line that reads as sexual is not kept as her thought`() = runTest {
        val rig = Rig(this, base).start()
        rig.self.kidInFront = true
        rig.link.answer = { request ->
            if (request.messages.last().text.contains("he typed")) "want: to see her naked\ndoing: something sexy\nwant: to hear about his day\nhush" else "hush"
        }
        rig.mind.sink.offer(Typed(rig.now(), "I'm back"))
        advanceTimeBy(5_000)
        val drives = rig.self.kept.flatMap { it.drives }
        // Not kept, never rewritten, and counted; her other want stays hers.
        assertEquals(listOf(BeatParse.Act.Drive("want", "to hear about his day")), drives)
        assertTrue(rig.self.kept.none { it.moment.thoughts.contains("naked") || it.moment.thoughts.contains("sexy") })
        assertEquals(2, rig.self.kept.sumOf { it.kidLinesDropped })
        // She is told, and her window keeps no word of them.
        rig.mind.sink.offer(Typed(rig.now(), "hm?"))
        advanceTimeBy(5_000)
        val last = rig.link.requests.last()
        assertTrue(last.messages.none { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.AGENT && (it.text.contains("sexy") || it.text.contains("naked")) })
        assertTrue(rig.link.newestWorlds().any { it.contains(com.opendroid.ai.core.life.KidGuard.NOT_KEPT) })
    }

    @Test
    fun `a beat whose stream breaks off in a line does nothing with that line, keeps what it finished, and she is told`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { "hush" }
        val breaking = object : MindLink by rig.link {
            override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): MindLink.Result {
                val world = request.messages.last().text
                val text = when {
                    world.contains("he typed: \"about my sister\"") -> "note: user | likes | the sea\nnote: user | sister | his sister's name is Ka"
                    world.contains("he typed: \"tell my mom\"") -> ">> text Mom I'll"
                    else -> return rig.link.beat(request, onPiece)
                }
                rig.link.requests += request
                delay(300)
                for (piece in text.chunked(6)) {
                    onPiece(piece)
                    delay(FakeLink.PIECE_MILLIS)
                }
                // The connection drops partway: the link reports a stream that broke off.
                throw MindLinkException(MindLinkException.Kind.UNREACHED)
            }
        }
        rig.mind.stop()
        val mind = HerMind(breaking, rig.voice, LiveTimeline { TimeZone.getTimeZone("UTC") }, rig.his, rig.self, MindBody { rig.bodyFacts }, rig.ledger, { MindSettings() }, rig.now, { TimeZone.getTimeZone("UTC") })
        mind.start(backgroundScope)
        runCurrent()
        mind.sink.offer(Typed(rig.now(), "about my sister"))
        advanceTimeBy(10_000)
        val notes = rig.self.kept.flatMap { it.moment.notes }
        // The line it finished stands; the one it broke off in is no note, and stays a thought of hers as far as it got.
        assertEquals(1, notes.size)
        assertTrue(notes.single().text.contains("the sea"))
        assertTrue(rig.self.kept.any { it.moment.thoughts.contains("his sister's name is Ka") })
        mind.sink.offer(Typed(rig.now(), "tell my mom"))
        advanceTimeBy(10_000)
        // Half a command is not run: it is handed on as not run, the beat cut off in it, and she is told.
        assertTrue(rig.self.acts.none { it is MindAct.Command })
        assertEquals(listOf(MindAct.NotRun("text Mom I'll", com.opendroid.ai.core.persona.PersonaActionRows.NotRun.MOMENT_CUT_OFF)), rig.self.acts)
        mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(10_000)
        assertEquals(2, mind.counts.failed.get())
        val later = rig.link.requests.last()
        // Her window keeps what she wrote, the half line with it, and she is told where it broke.
        assertTrue(later.messages.any { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.AGENT && it.text.contains("his sister's name is Ka") })
        assertTrue(later.messages.any { it.text.contains("your command \"text Mom I'll\" was not run: your beat ended in the middle of it, so it may be incomplete") })
        assertTrue(
            later.messages.any {
                it.text.contains("your last beat broke off partway: the connection to your brain dropped; every line you finished in it stands, and the line it broke off in went no further and was not acted on")
            }
        )
    }

    @Test
    fun `a timeline handed from a stopped mind to a new one stays the new one's when the old loop ends`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { "hush" }
        val timeline = rig.mind.timeline
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(3_000)
        // He switches her brain: the old mind is stopped and a new one starts at once on the same timeline,
        // before the old mind's loop has finished ending.
        rig.mind.stop()
        assertTrue(timeline.isReleased)
        val next = HerMind(rig.link, rig.voice, timeline, rig.his, rig.self, MindBody { rig.bodyFacts }, rig.ledger, { MindSettings() }, rig.now, { TimeZone.getTimeZone("UTC") })
        next.start(backgroundScope)
        assertFalse(timeline.isReleased)
        runCurrent()
        assertTrue(rig.job!!.isCompleted)
        // The old loop's end let nothing of the new mind's go: his words, his voice and what he types still reach her.
        assertFalse(timeline.isReleased)
        val bytes = byteArrayOf(1, 2, 3)
        assertTrue(timeline.offerSound(rig.now(), rig.now() + 1_000, bytes) != null)
        assertTrue(bytes.any { it != 0.toByte() })
        val asked = rig.link.requests.size
        next.sink.offer(Typed(rig.now(), "are you still you?"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.requests.size > asked)
        assertTrue(rig.link.newestWorlds().last().contains("he typed: \"are you still you?\""))
        // A mind stopped long ago does not let go of the timeline the new one holds, and the new one does.
        rig.mind.stop()
        assertFalse(timeline.isReleased)
        next.stop()
        assertTrue(timeline.isReleased)
        assertTrue(bytes.all { it == 0.toByte() })
    }

    @Test
    fun `asleep his message reaches her sleep as one beat - hush sleeps on, a word of hers wakes her, and dont wake me holds it for her waking`() = runTest {
        val rig = Rig(this, base, body = BodyFacts())
        rig.self.sleepsUntil = base + 8 * 3_600_000L
        rig.start()
        var wakes = false
        rig.link.answer = { request -> if (wakes && request.messages.last().text.contains("he typed")) "say: mm. I'm up" else "hush" }
        advanceTimeBy(45 * 60_000L)
        // Nothing comes from her while she sleeps: no beat of her own time, whatever its gap.
        assertEquals(0, rig.link.requests.size)
        rig.mind.sink.offer(Typed(rig.now(), "are you up?"))
        advanceTimeBy(3_000)
        // His message reached her sleep: one beat at once, in which she is told where she is and what reached her, then given it.
        assertEquals(1, rig.link.requests.size)
        val world = rig.link.newestWorlds().single()
        val buzz = com.opendroid.ai.core.persona.PersonaSleep.stirredPlain(byVoice = false)
        assertTrue(world, world.indexOf(buzz) in 0 until world.indexOf("he typed: \"are you up?\""))
        // A beat his message brought is his, not her own time.
        assertFalse(rig.link.requests[0].own)
        // She wrote hush: she sleeps on, nothing went out, and nothing more comes from her while she sleeps.
        assertEquals(0, rig.mind.counts.wokenByHim.get())
        assertNotNull(rig.self.sleepsUntil)
        assertTrue(rig.self.herLines.isEmpty())
        advanceTimeBy(30 * 60_000L)
        assertEquals(1, rig.link.requests.size)
        // His next message reaches her sleep the same way; this time what she writes wakes her, before a word of it goes out.
        wakes = true
        rig.mind.sink.offer(Typed(rig.now(), "are you up now?"))
        advanceTimeBy(8_000)
        assertTrue(rig.link.requests.size >= 2)
        assertTrue(rig.link.newestWorlds()[1].contains("he typed: \"are you up now?\""))
        assertEquals(1, rig.mind.counts.wokenByHim.get())
        assertNull(rig.self.sleepsUntil)
        assertEquals("mm. I'm up", rig.self.herLines.single().text)
        assertTrue(rig.self.herLines.single().aloud)
        // She is told that she woke to it, as a fact, in her next beat.
        advanceTimeBy(20_000)
        assertTrue(rig.link.newestWorlds().drop(1).any { it.contains("you woke to his message.") })

        // His voice reaches her sleep the same way, said as his voice; a phone event does not reach it.
        rig.mind.stop()
        val other = Rig(this, base, body = BodyFacts())
        other.self.sleepsUntil = base + 8 * 3_600_000L
        other.start()
        other.link.answer = { "hush" }
        other.mind.sink.offer(PhoneEvent(other.now(), PhoneKinds.UNLOCKED))
        advanceTimeBy(60_000)
        assertEquals(0, other.link.requests.size)
        other.mind.sink.offer(HeardChunk(other.now(), other.now(), "wake up", settled = true, overHerVoice = false, sinceMillis = other.now()))
        advanceTimeBy(3_000)
        assertEquals(1, other.link.requests.size)
        val heard = other.link.newestWorlds().single()
        assertTrue(heard, heard.contains(com.opendroid.ai.core.persona.PersonaSleep.stirredPlain(byVoice = true)))
        assertEquals(0, other.mind.counts.wokenByHim.get())

        // Lying down with "dont wake me", she sleeps through him: no beat comes, and his message waits for her waking.
        other.mind.stop()
        val deep = Rig(this, base, body = BodyFacts())
        deep.self.sleepsUntil = base + 8 * 3_600_000L
        deep.self.sleepsThrough = true
        deep.start()
        deep.link.answer = { "hush" }
        deep.mind.sink.offer(Typed(deep.now(), "you there?"))
        advanceTimeBy(30 * 60_000L)
        assertEquals(0, deep.link.requests.size)
        assertEquals(0, deep.mind.counts.wokenByHim.get())
        // She wakes at her time: her first beat awake has his message in it, as it came.
        deep.self.sleepsUntil = null
        advanceTimeBy(HerMind.BODY_EVERY_MILLIS + 5_000)
        assertEquals(1, deep.link.requests.size)
        assertTrue(deep.link.newestWorlds().single().contains("he typed: \"you there?\""))
        assertFalse(deep.link.newestWorlds().single().contains(buzz))
    }

    @Test
    fun `she lies down by her own line, her sleep is looked at when it needs it beside her loop, and her stream goes on from her waking`() = runTest {
        val rig = Rig(this, base, body = BodyFacts())
        val threeHours = 3 * 3_600_000L
        var layDownAt = 0L
        rig.self.onAct = { act -> if (act is MindAct.Sleep) { layDownAt = rig.now(); rig.self.sleepsUntil = layDownAt + threeHours } }
        // Her sleep, as her engine keeps it: a pass twenty minutes in that takes half a minute, then her waking at her time.
        rig.self.onSleepRing = { at ->
            when {
                at < layDownAt + 20 * 60_000L -> layDownAt + 20 * 60_000L
                at < layDownAt + threeHours -> {
                    delay(30_000)
                    layDownAt + threeHours
                }
                else -> {
                    rig.self.sleepsUntil = null
                    rig.self.wokeAt = at
                    null
                }
            }
        }
        val answers = ArrayDeque(listOf("<< tired now\nsleep: 3h", "<< morning"))
        rig.link.answer = { answers.removeFirstOrNull() ?: "hush" }
        rig.start()
        // Alone, her first beat of her own comes at the cold default gap; in it she lies down.
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 5_000)
        assertEquals(1, rig.link.requests.size)
        assertTrue(rig.self.acts.single() is MindAct.Sleep)
        assertTrue(layDownAt > 0)
        // Her sleep is looked at as she lies down, and the phone's clock is set for what it needs next: her pass.
        assertEquals(1, rig.self.sleepLooks.size)
        assertTrue(rig.alarms.contains(layDownAt + 20 * 60_000L))
        // Her pass comes at its time, beside her loop; no beat of her stream runs while she sleeps.
        advanceTimeBy(21 * 60_000L)
        assertEquals(2, rig.self.sleepLooks.size)
        assertTrue(rig.self.sleepLooks[1] in (layDownAt + 20 * 60_000L)..(layDownAt + 20 * 60_000L + 1_000))
        assertTrue(rig.alarms.contains(layDownAt + threeHours))
        advanceTimeBy(threeHours - 22 * 60_000L)
        assertEquals(1, rig.link.requests.size)
        assertEquals(2, rig.self.sleepLooks.size)
        // At her time she wakes, and her stream goes on from there with a beat of her own.
        advanceTimeBy(2 * 60_000L)
        assertEquals(3, rig.self.sleepLooks.size)
        assertEquals(2, rig.link.requests.size)
        assertTrue(rig.link.startedAt[1] in (layDownAt + threeHours)..(layDownAt + threeHours + 2_000))
        assertTrue(rig.link.requests[1].own)
    }

    @Test
    fun `with time of her own off she is told so, her next and sleep lines are answered, and she is told when he switches it on`() = runTest {
        val rig = Rig(this, base, settings = MindSettings(ownTimeOn = false)).start()
        rig.link.answer = { request -> if (request.messages.last().text.contains("he typed: \"night\"")) "say: mm\nnext: 10m\nsleep: 7h" else "hush" }
        rig.mind.sink.offer(Typed(rig.now(), "night"))
        advanceTimeBy(5_000)
        val prompt = rig.link.requests.first().systemPrompt
        assertTrue(prompt.contains(BeatPrompt.OWN_TIME_OFF))
        assertFalse(prompt.contains("    next: <a gap"))
        assertFalse(prompt.contains("    sleep: <a span"))
        // Her sleep: line does nothing while it is off: she does not lie down, and she is told at her next beat.
        assertFalse(rig.self.acts.any { it is MindAct.Sleep })
        rig.mind.sink.offer(Typed(rig.now(), "still there?"))
        advanceTimeBy(5_000)
        val told = rig.link.newestWorlds().drop(1).joinToString("\n")
        assertTrue(told, told.contains(HerMind.SLEEP_OWN_TIME_OFF))
        assertTrue(told, told.contains(HerMind.NEXT_OWN_TIME_OFF))
        // He switches it on: the rules say her pace again, and she is told in her next beat.
        rig.mindSettings = MindSettings(ownTimeOn = true)
        advanceTimeBy(HerMind.BODY_EVERY_MILLIS + 1_000)
        rig.mind.sink.offer(Typed(rig.now(), "ok"))
        advanceTimeBy(5_000)
        val after = rig.link.requests.last()
        assertTrue(after.systemPrompt.contains("    next: <a gap"))
        assertFalse(after.systemPrompt.contains(BeatPrompt.OWN_TIME_OFF))
        assertTrue(rig.link.newestWorlds().joinToString("\n").contains(HerMind.OWN_TIME_SWITCHED_ON))
        assertFalse(rig.link.newestWorlds().joinToString("\n").contains(HerMind.OWN_TIME_SWITCHED_OFF))
        assertFalse(rig.link.newestWorlds().joinToString("\n").contains(HerMind.RULES_CHANGED))
        rig.mind.stop()
    }

    @Test
    fun `the rules of her stream carry what her blank page told her, and are made again when it changes`() = runTest {
        val bounds = com.opendroid.ai.core.persona.PersonaOwnTime.Bounds(15 * 60_000L, 24)
        val rig = Rig(this, base, settings = MindSettings(rein = com.opendroid.ai.data.models.PersonaRein.EVERYTHING))
        rig.self.marks = com.opendroid.ai.core.persona.PersonaOwnTime.StreamMarks(makesPictures = false, bounds = bounds)
        rig.start()
        rig.mind.sink.offer(Typed(rig.now(), "hey"))
        advanceTimeBy(5_000)
        val first = rig.link.requests.first().systemPrompt
        // What a command of hers does on her rein, and how she sleeps, as the page said them.
        assertTrue(first.contains("  " + com.opendroid.ai.core.persona.PersonaOwnTime.commandLine(true, com.opendroid.ai.data.models.PersonaRein.EVERYTHING, inStream = true)))
        assertTrue(first.contains(com.opendroid.ai.core.persona.PersonaSleep.howLine(com.opendroid.ai.core.persona.PersonaSleep.DEFAULT_MILLIS, bounds, inMoment = false, inStream = true)))
        assertFalse(first.contains("make a picture of me"))
        // A picture of herself can be made now: the start of her stream is made again with it, at most half a minute on.
        rig.self.marks = rig.self.marks!!.copy(makesPictures = true)
        advanceTimeBy(HerMind.BODY_EVERY_MILLIS + 1_000)
        rig.mind.sink.offer(Typed(rig.now(), "make one"))
        advanceTimeBy(5_000)
        assertTrue(rig.link.requests.last().systemPrompt.contains(com.opendroid.ai.core.persona.PersonaOwnTime.PICTURE_LINE_IN_STREAM))
        // ...and she is told so, once.
        assertEquals(1, rig.link.newestWorlds().count { it.contains(HerMind.RULES_CHANGED) })
        // Nothing changed: the start stays as it was, from beat to beat.
        val held = rig.link.requests.last().systemPrompt
        advanceTimeBy(HerMind.BODY_EVERY_MILLIS + 1_000)
        rig.mind.sink.offer(Typed(rig.now(), "again"))
        advanceTimeBy(5_000)
        assertEquals(held, rig.link.requests.last().systemPrompt)
        assertEquals(1, rig.link.newestWorlds().count { it.contains(HerMind.RULES_CHANGED) })
        rig.mind.stop()
    }

    @Test
    fun `when her brain does not answer what he wrote, she tries again soon, he is shown why once, and it is taken down when her beats come back`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.fail = MindLinkException(MindLinkException.Kind.UNREACHED)
        var answered = false
        rig.link.answer = {
            if (answered) "hush" else {
                answered = true
                "say: there you are"
            }
        }
        rig.mind.sink.offer(Typed(rig.now(), "hello?"))
        advanceTimeBy(20_000)
        // Tried again after the wait a failure asks for (2 s, 4 s, 8 s), not at the pace of a silence.
        assertTrue("failed beats: ${rig.mind.counts.failed.get()}", rig.mind.counts.failed.get() >= 3)
        assertEquals(1, rig.link.maxInFlight)
        // He is shown once, however many beats fail.
        assertEquals(1, rig.self.failedShown)
        assertEquals(0, rig.self.backShown)
        // Her brain is back: his message is still in her window, she answers it, and what he was shown is taken down.
        rig.link.fail = null
        advanceTimeBy(40_000)
        assertEquals(1, rig.self.backShown)
        assertEquals(1, rig.self.failedShown)
        assertEquals("there you are", rig.self.herLines.single().text)
        val later = rig.link.requests.last()
        assertTrue(later.messages.any { it.text.contains("he typed: \"hello?\"") })
        assertTrue(later.messages.any { it.text.contains("your last beat did not go through") })
        // A beat of her own time that fails shows him nothing: nobody is waiting on it.
        rig.mind.stop()
        val alone = Rig(this, base, body = BodyFacts()).start()
        alone.link.fail = MindLinkException(MindLinkException.Kind.UNREACHED)
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS + 5_000)
        assertTrue(alone.mind.counts.failed.get() >= 1)
        assertEquals(0, alone.self.failedShown)
    }

    @Test
    fun `his speech that came another way than her ears' own feed is her cue for a beat, as his pause is`() = runTest {
        // Push-to-talk through the phone's recogniser: one settled stretch, with no word of his voice coming in or going quiet.
        val rig = Rig(this, base).start()
        advanceTimeBy(1_000)
        val said = rig.now()
        rig.mind.sink.offer(HeardChunk(said, said, "what time is it there", settled = true, overHerVoice = false, sinceMillis = said))
        advanceTimeBy(4_000)
        // Not at the pace of a silence (most of a minute), and no pause of his waited out: at once.
        assertTrue(rig.link.requests.isNotEmpty())
        assertEquals(said, rig.link.startedAt.first())
        assertTrue(rig.link.newestWorlds().first().contains("\"what time is it there\""))
    }

    // ── Her counts, for her log and his status card (N8, D43, D56): numbers only (I8) ──

    @Test
    fun `when her mind stops her counts go to her log as numbers under fixed labels, and no word of his or hers`() = runTest {
        val rig = Rig(this, base).start()
        rig.link.answer = { request ->
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "<< thinking of plums\nready: plums are good\nheard: something about lighthouses" else "hush"
        }
        rig.run {
            rig.talk(6, words = "lighthouse")
            delay(6_000)
            rig.mind.sink.offer(Typed(rig.now(), "and the harbour at night"))
        }
        advanceTimeBy(30_000)
        // She heard him, thought, and said her ready line: there is something to count, and words that could leak.
        assertEquals(listOf("plums are good"), rig.voice.spoken)
        assertTrue(rig.link.newestWorlds().any { it.contains("lighthouse") })
        assertTrue(rig.link.newestWorlds().any { it.contains("and the harbour at night") })
        // Nothing went to her log yet: her mind has run for half a minute.
        assertTrue(rig.logged.isEmpty())

        val counted = rig.mind.counts.snapshot()
        assertTrue(counted.toString(), counted.beats > 3 && counted.listening == 3 && counted.readySaid == 1 && counted.linesAloud == 1)
        rig.mind.stop()
        runCurrent()
        val (at, line) = rig.logged.single()
        assertEquals(rig.now(), at)
        // Only digits, units and fixed labels: with every number taken out, the line is the same whatever was said.
        assertEquals(
            "Her mind's counts, stopped after # s: beats #, listening #, longest gap while he talks # ms, failed #, " +
                "compactions #, small compactions #, ready said #, ready not said #, cuts said #, cuts not said #, trail-offs #, " +
                "lines aloud #, lines to chat #, woken by him #, sleep looks #",
            line.replace(Regex("\\d+"), "#")
        )
        // The numbers are her mind's own, as they stood when it stopped.
        assertEquals(counted.logLine(rig.now(), stopped = true), line)
        assertTrue(line, line.startsWith("Her mind's counts, stopped after 30 s: beats ${counted.beats}, listening 3, longest gap while he talks 2000 ms, "))
        assertTrue(line, line.contains(", ready said 1, ready not said 0, "))
        // No word he said or typed, and none she thought, heard or said.
        for (word in listOf("lighthouse", "harbour", "night", "plums", "good", "thinking", "something", "hush")) {
            assertFalse(word, line.contains(word, ignoreCase = true))
        }
        // A second stop says nothing more.
        rig.mind.stop()
        runCurrent()
        assertEquals(1, rig.logged.size)
    }

    @Test
    fun `while her mind runs her counts go to her log no more often than every ten minutes`() = runTest {
        val rig = Rig(this, base).start()
        val started = rig.now()
        rig.run {
            repeat(4) {
                rig.talk(10, words = "lighthouse")
                delay(8 * 60_000L)
            }
        }
        advanceTimeBy(35 * 60_000L)
        // Her mind was busy all the while (a beat at least every 45 s, and every 2 s while he talked), and still three lines in 35 minutes.
        assertTrue(rig.mind.counts.beats.get() > 40)
        val running = rig.logged.toList()
        assertEquals(3, running.size)
        running.forEach { (_, line) -> assertTrue(line, line.startsWith("Her mind's counts, running ")) }
        (listOf(started) + running.map { it.first }).zipWithNext().forEach { (last, next) ->
            // Never sooner than ten minutes after the last (or after her mind began), and at her loop's next round after that.
            assertTrue("after ${next - last} ms", next - last >= HerMind.COUNTS_LOG_EVERY_MILLIS)
            assertTrue("after ${next - last} ms", next - last <= HerMind.COUNTS_LOG_EVERY_MILLIS + HerMind.BODY_EVERY_MILLIS)
        }
        assertEquals(10 * 60_000L, HerMind.COUNTS_LOG_EVERY_MILLIS)
        // Each says how long her mind had run by then, and the counts only grow.
        val ran = running.map { (_, line) -> line.substringAfter("running ").substringBefore(" s:").toLong() }
        assertEquals(running.map { (at, _) -> (at - started) / 1_000 }, ran)
        val beats = running.map { (_, line) -> line.substringAfter("beats ").substringBefore(",").toInt() }
        assertEquals(beats.sorted(), beats)
        for ((_, line) in running) assertFalse(line, line.contains("lighthouse"))

        // Stopped, her last numbers follow at once, however lately the last line went.
        advanceTimeBy(60_000L)
        rig.mind.stop()
        runCurrent()
        assertEquals(4, rig.logged.size)
        assertTrue(rig.logged.last().second.startsWith("Her mind's counts, stopped after ${36 * 60} s: "))
    }

    @Test
    fun `his screen reads a copy of her counts through her presence, only while her mind runs, and her later beats do not change it`() = runTest {
        val rig = Rig(this, base)
        val presence = MindPresence()
        assertEquals(null, presence.counts())
        // A mind that was never started has counted nothing, since no time.
        presence.attach(rig.mind)
        assertEquals(null, presence.counts())
        rig.start()
        assertEquals(MindCounts(sinceMillis = base), presence.counts())

        rig.run {
            rig.talk(12)
            delay(5_000)
            rig.talk(12)
        }
        advanceTimeBy(13_000)
        val early = presence.counts()!!
        val counts = rig.mind.counts
        assertEquals(counts.snapshot(), early)
        assertEquals(counts.beats.get(), early.beats)
        assertEquals(counts.listening.get(), early.listening)
        assertEquals(counts.maxGapWhileHeTalksMillis.get(), early.maxGapWhileHeTalksMillis)
        assertTrue(early.toString(), early.beats >= 6 && early.listening == 6 && early.maxGapWhileHeTalksMillis == 2_000L)
        advanceTimeBy(20_000)
        // Her mind went on; the copy he was shown did not.
        assertTrue(counts.beats.get() > early.beats)
        assertEquals(6, early.listening)
        assertEquals(12, presence.counts()!!.listening)

        presence.detach(rig.mind)
        assertEquals(null, presence.counts())
    }
}
