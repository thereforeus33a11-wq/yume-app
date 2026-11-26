package com.opendroid.ai.core.mind

import com.opendroid.ai.core.persona.HerTurn
import com.opendroid.ai.core.voice.own.HerVoice
import com.opendroid.ai.core.voice.own.SpokenResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * Only one of her at any moment (HER_PRINCIPLES gate 7), at the level of her mind, on a fake
 * clock: her stream starts no beat while another call of her model as her has her turn
 * ([HerTurn]), another call of hers waits for a beat in flight, her stream goes on while she is
 * out on an outing, and she is told of all of it in her next beat. Each test fails when her mind
 * stops asking for her turn.
 */
class HerMindTurnTest {

    private val base = 1_700_000_000_000L - (1_700_000_000_000L % 86_400_000L)

    private class Link(private val now: () -> Long, var firstTokenMillis: Long = 600) : MindLink {
        val requests = ArrayList<BeatPrompt.Request>()
        val startedAt = ArrayList<Long>()
        val endedAt = ArrayList<Long>()

        /** What else of hers had her turn each time a beat's call began: always nothing. */
        val heldAtStart = ArrayList<HerTurn.Holder?>()
        var turn: HerTurn? = null
        var inFlight = 0
        var answer: (BeatPrompt.Request) -> String = { "hush" }

        override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit): MindLink.Result {
            inFlight++
            try {
                requests += request
                startedAt += now()
                heldAtStart += turn?.held?.holder
                delay(firstTokenMillis)
                onPiece(answer(request))
                return MindLink.Result(MindUsage(promptTokens = 20_000, cachedTokens = 19_000, completionTokens = 30, finishReason = null), model = "xiaomi-mimo-v2-6-flash")
            } finally {
                inFlight--
                endedAt += now()
            }
        }

        override suspend fun brain() = SelfModel.Brain("xiaomi-mimo-v2-6-flash", "Venice Private tier", "Venice reads what is sent to answer it")
        override suspend fun hears() = false
        fun worlds(): List<String> = requests.map { it.messages.last().text }
    }

    private class Voice : HerVoice {
        override val speaking: StateFlow<Boolean> = MutableStateFlow(false)
        override suspend fun speak(lineId: Long, text: String, style: Int) = SpokenResult(lineId, text.length, finished = true, trailedOff = false)
        override fun trailOff() = Unit
        override fun stopNow() = Unit
        override fun heardUntil(): Pair<Long, Int>? = null
    }

    private class Self : MindSelf {
        var sleepsUntil: Long? = null
        var onSleepRing: suspend (Long) -> Long? = { null }
        override suspend fun prompt(nowMillis: Long) = HerPrompt("HER PROMPT", "")
        override suspend fun asleepUntil(nowMillis: Long): Long? = sleepsUntil
        override suspend fun awakeSince(): Long? = null
        override suspend fun sleepRing(nowMillis: Long): Long? = onSleepRing(nowMillis)
        override suspend fun wokenByHim(nowMillis: Long): String? {
            if (sleepsUntil == null) return null
            sleepsUntil = null
            return "you were asleep: you woke to his message."
        }
        override suspend fun kidInFront(nowMillis: Long) = false
        override suspend fun standing() = Standing()
        override suspend fun saveStanding(standing: Standing) = Unit
        override suspend fun keep(kept: Kept) = Unit
        override suspend fun herLine(line: HerLine) = Unit
        override suspend fun hisRows(rows: List<HisRow>) = Unit
        val acts = ArrayList<MindAct>()
        override suspend fun act(act: MindAct) {
            acts += act
        }
        override suspend fun recall(words: String, nowMillis: Long) = emptyList<String>()
    }

    private inner class Rig(val scope: TestScope, body: BodyFacts, shared: Boolean = true) {
        val now: () -> Long = { base + scope.testScheduler.currentTime }
        val turn = HerTurn(now)
        val link = Link(now).also { it.turn = turn }
        val self = Self()
        val his = MutableStateFlow(false)
        var bodyFacts = body
        val mind = HerMind(
            link = link,
            voice = Voice(),
            timeline = LiveTimeline { TimeZone.getTimeZone("UTC") },
            hisSpeechNow = his,
            self = self,
            body = MindBody { bodyFacts },
            ledger = MindLedger(now),
            settings = { MindSettings() },
            now = now,
            zone = { TimeZone.getTimeZone("UTC") },
            // Without her turn shared, her mind has one of its own, as before: what these tests would then show is two of her.
            turn = if (shared) turn else HerTurn(now)
        )

        fun start(): Rig {
            mind.start(scope.backgroundScope)
            scope.runCurrent()
            return this
        }

        val at: Long get() = scope.testScheduler.currentTime
    }

    private val withHim = BodyFacts(screenOnUnlocked = true, chatInFront = true)
    private val near = BodyFacts(screenOnUnlocked = true)
    private val alone = BodyFacts()

    @Test
    fun `a mind attached while a moment the old way is in flight starts no beat until it has ended, and is told what she did in it`() = runTest {
        val rig = Rig(this, withHim)
        // A moment the old way is in flight: its call is back and what she wrote is being put away, which nothing cuts.
        backgroundScope.launch {
            rig.turn.take(HerTurn.Holder.MOMENT) {
                delay(8_000)
                rig.turn.tell(rig.now(), "you had a moment of your own outside your stream: you wrote him: \"oi\"; 1 note written.")
            }
        }
        advanceTimeBy(1_000)
        // Her service comes up and her mind is attached; he writes to her at once.
        rig.start()
        advanceTimeBy(1_000)
        rig.mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(5_999)
        assertEquals("no beat of her stream beside the moment", 0, rig.link.requests.size)
        assertEquals(HerTurn.Holder.MOMENT, rig.turn.held?.holder)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf(8_000L), rig.link.startedAt.map { it - base })
        assertEquals(listOf<HerTurn.Holder?>(HerTurn.Holder.BEAT), rig.link.heldAtStart)
        val world = rig.link.worlds().single()
        assertTrue(world, world.contains("he typed: \"you there?\""))
        assertTrue(world, world.contains("you had a moment of your own outside your stream: you wrote him: \"oi\"; 1 note written."))
        // She is told that her beat waited, and for what.
        assertTrue(world, world.contains("this beat waited 6.0 s for a moment of your own to end: it ran outside your stream, and no beat runs beside it."))
    }

    @Test
    fun `with a turn of its own her mind would beat beside the moment`() = runTest {
        // The same scene without the shared turn: this is the state the gate forbids, and what the test above keeps out.
        val rig = Rig(this, withHim, shared = false)
        backgroundScope.launch { rig.turn.take(HerTurn.Holder.MOMENT) { delay(8_000) } }
        advanceTimeBy(1_000)
        rig.start()
        advanceTimeBy(1_000)
        rig.mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.requests.isNotEmpty())
        assertEquals(HerTurn.Holder.MOMENT, rig.link.heldAtStart.first())
    }

    @Test
    fun `his message cuts the call of a moment the old way at once, and her stream takes his words`() = runTest {
        val rig = Rig(this, withHim)
        var cut: HerTurn.Cut? = null
        backgroundScope.launch {
            try {
                rig.turn.take(HerTurn.Holder.MOMENT) { rig.turn.thinking { delay(60_000) } }
            } catch (e: HerTurn.Cut) {
                cut = e
            }
        }
        advanceTimeBy(1_000)
        rig.start()
        advanceTimeBy(1_000)
        rig.mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(200)
        runCurrent()
        assertEquals(HerTurn.Why.HE_SPOKE, cut?.why)
        assertEquals(listOf(2_000L), rig.link.startedAt.map { it - base })
        assertEquals(listOf<HerTurn.Holder?>(HerTurn.Holder.BEAT), rig.link.heldAtStart)
    }

    @Test
    fun `his voice, a message of his or her name cuts nothing she is busy with of her own, and her beat for his words starts right after it`() = runTest {
        for (holder in listOf(HerTurn.Holder.NOTEBOOK_PASS, HerTurn.Holder.OUTING_STEP, HerTurn.Holder.SLEEP_PASS)) {
            val rig = Rig(this, near).start()
            advanceTimeBy(1_000)
            val before = rig.link.requests.size
            var cut: HerTurn.Cut? = null
            var endedAt = -1L
            val job = backgroundScope.launch {
                try {
                    rig.turn.take(holder) { rig.turn.thinking { delay(5_000) }; endedAt = rig.at }
                } catch (e: HerTurn.Cut) {
                    cut = e
                }
            }
            runCurrent()
            assertEquals(holder, rig.turn.held?.holder)
            // He writes, talks to her and says her name while it runs.
            rig.mind.sink.offer(Typed(rig.now(), "you there?"))
            rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.SAID_HER_NAME))
            rig.his.value = true
            rig.mind.sink.offer(HeardChunk(rig.now(), rig.now(), "hey yume", settled = false, overHerVoice = false, sinceMillis = rig.now()))
            advanceTimeBy(3_000)
            assertNull("$holder", cut)
            assertEquals("no beat beside $holder", before, rig.link.requests.size)
            advanceTimeBy(3_000)
            runCurrent()
            // It ended by itself, whole, and her beat with his words in front of her came right after it.
            assertNull("$holder", cut)
            assertTrue("$holder", endedAt > 0)
            assertTrue("$holder", rig.link.requests.size > before)
            assertEquals(HerTurn.Holder.BEAT, rig.link.heldAtStart.last())
            assertTrue(rig.link.worlds().last().contains("he typed: \"you there?\""))
            job.cancel()
            rig.mind.stop()
        }
        // Each of them is hers: nothing of his cuts it, and nothing waits on whom his voice is to.
        assertEquals(setOf(HerTurn.Holder.OUTING_STEP, HerTurn.Holder.NOTEBOOK_PASS, HerTurn.Holder.SLEEP_PASS), HerTurn.Holder.entries.filter { it.hers }.toSet())
    }

    @Test
    fun `her reply to what he asked is not cut by the words that asked for it, and his words wait on her timeline until it has ended`() = runTest {
        val rig = Rig(this, withHim).start()
        rig.mind.sink.offer(Typed(rig.now(), "what is on my screen?"))
        advanceTimeBy(100)
        assertEquals(1, rig.link.inFlight)
        // Her reply outside her stream waits for the beat in flight; he writes once more meanwhile.
        var cut: HerTurn.Cut? = null
        var replyBegan = -1L
        var replyEnded = -1L
        backgroundScope.launch {
            try {
                rig.turn.take(HerTurn.Holder.REPLY) {
                    replyBegan = rig.at
                    rig.turn.thinking { delay(20_000) }
                    replyEnded = rig.at
                }
            } catch (e: HerTurn.Cut) {
                cut = e
            }
        }
        advanceTimeBy(100)
        rig.mind.sink.offer(Typed(rig.now(), "the top one"))
        advanceTimeBy(HerTurn.Holder.REPLY.yieldsWithinMillis + 5_000)
        assertEquals(rig.link.endedAt.first() - base, replyBegan)
        assertNull("the words he wrote before her reply began do not cut it", cut)
        assertEquals("no beat beside her reply", 1, rig.link.requests.size)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(replyBegan + 20_000, replyEnded)
        assertEquals(2, rig.link.requests.size)
        assertEquals(replyEnded, rig.link.startedAt.last() - base)
        val world = rig.link.worlds().last()
        assertTrue(world, world.contains("he typed: \"the top one\""))
        assertTrue(world, world.contains("for a reply of yours to him to end: it ran outside your stream, and no beat runs beside it."))
    }

    @Test
    fun `a beat in flight makes her notebook pass wait until what she wrote in the beat is put away`() = runTest {
        val rig = Rig(this, near).start()
        rig.link.firstTokenMillis = 5_000
        // Near him and no talk: a beat of her own time every 45 s.
        advanceTimeBy(Tempo.NEAR_EVERY_MILLIS + 1_000)
        assertEquals(1, rig.link.inFlight)
        var passBegan = -1L
        var beatsInFlightThen = -1
        backgroundScope.launch {
            rig.turn.take(HerTurn.Holder.NOTEBOOK_PASS) {
                passBegan = rig.at
                beatsInFlightThen = rig.link.inFlight
                delay(3_000)
            }
        }
        advanceTimeBy(3_000)
        assertEquals("her pass does not begin beside a beat", -1L, passBegan)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(Tempo.NEAR_EVERY_MILLIS + 5_000, passBegan)
        assertEquals(0, beatsInFlightThen)
        assertEquals(rig.link.endedAt.last() - base, passBegan)
        // And while her pass puts away what she wrote, no beat starts: his message waits on her timeline until it has ended.
        val beats = rig.link.requests.size
        rig.mind.sink.offer(Typed(rig.now(), "hey"))
        advanceTimeBy(1_999)
        assertEquals(beats, rig.link.requests.size)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(beats + 1, rig.link.requests.size)
        assertEquals(passBegan + 3_000, rig.link.startedAt.last() - base)
        assertTrue(rig.link.heldAtStart.all { it == HerTurn.Holder.BEAT })
    }

    @Test
    fun `her stream goes on while she is out near him - her beats of her own time come at her pace, he gets his at once, and her coming back is told`() = runTest {
        val rig = Rig(this, near).start()
        advanceTimeBy(2 * Tempo.NEAR_EVERY_MILLIS + 10_000)
        assertEquals(2, rig.link.requests.size)
        var out = true
        rig.turn.goOut("read about tide pools", rig.now()) { out }
        runCurrent()
        val wentAt = rig.at
        advanceTimeBy(10 * 60_000)
        // Nothing holds her stream while she is out: near him, a beat of her own time about every 45 s.
        val ownBeats = rig.link.requests.size - 2
        assertTrue("beats of her own time while she was out: $ownBeats", ownBeats >= 10 * 60 / 45 - 1)
        assertTrue(rig.link.requests.drop(2).all { it.own })
        assertTrue(rig.link.worlds()[2].contains(com.opendroid.ai.core.persona.HerTurn.wentOutLine("read about tide pools")))
        assertTrue(rig.link.worlds()[2].contains("your stream goes on meanwhile, and the steps of your outing take turns with the rest of your beats, one at a time."))

        // He talks to her out there: a beat at once, as anywhere.
        val before = rig.link.requests.size
        rig.mind.sink.offer(Typed(rig.now(), "what are you reading?"))
        advanceTimeBy(1_000)
        assertEquals(before + 1, rig.link.requests.size)
        assertFalse("a beat with him is his, not her own time", rig.link.requests.last().own)
        assertTrue(rig.link.worlds().last().contains("he typed: \"what are you reading?\""))

        // Once his talk is long over she is back: told, in a beat at once.
        advanceTimeBy(Tempo.WITH_HIM_WINDOW_MILLIS + 60_000)
        out = false
        val backAt = rig.at
        rig.turn.back(rig.now())
        runCurrent()
        advanceTimeBy(100)
        assertEquals(backAt, rig.link.startedAt.last() - base)
        val minutes = (backAt - wentAt + 30_000) / 60_000
        assertTrue(rig.link.worlds().last(), rig.link.worlds().last().contains("you are back from your outing after $minutes min (go: read about tide pools). what you thought out there is kept among your thoughts."))
    }

    @Test
    fun `out on an outing with her chat in front of him and no word of his, her stream beats as it would anywhere, and a message of his has a beat at once`() = runTest {
        val rig = Rig(this, withHim).start()
        advanceTimeBy(2_000)
        rig.turn.goOut("read about tide pools", rig.now()) { true }
        runCurrent()
        val before = rig.link.requests.size
        advanceTimeBy(10 * 60_000L)
        assertTrue("her stream beats while she is out and he is near and quiet", rig.link.requests.size >= before + 10 * 60 / 45 - 1)
        val beats = rig.link.requests.size
        rig.mind.sink.offer(Typed(rig.now(), "where did you go"))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(beats + 1, rig.link.requests.size)
        assertTrue(rig.link.worlds().last().contains("he typed: \"where did you go\""))
    }

    @Test
    fun `alone, her beats go on at her gap while she is out, and her coming back is told, also where its end was never told`() = runTest {
        val rig = Rig(this, alone).start()
        var out = true
        rig.turn.goOut("news", rig.now()) { out }
        runCurrent()
        // Alone her gap is 10 min at first: three of them pass, and she thinks in each.
        advanceTimeBy(3 * Tempo.ALONE_COLD_DEFAULT_MILLIS + 60_000)
        assertEquals(3, rig.link.requests.size)
        assertTrue(rig.link.requests.all { it.own })
        assertTrue(rig.link.worlds().first().contains("you went out on your own (go: news)"))
        // The outing is over and nobody said so (its host went away): her mind finds out at its next look, and is told at once.
        out = false
        advanceTimeBy(HerMind.BODY_EVERY_MILLIS + 1_000)
        assertEquals(4, rig.link.requests.size)
        assertTrue(rig.link.worlds().last(), rig.link.worlds().last().contains("you are back from your outing after"))
    }

    @Test
    fun `a step of her outing is a beat of her stream - it comes at once, carries his message beside the page, answers the step, and keeps no page in her window`() = runTest {
        val rig = Rig(this, alone).start()
        rig.link.answer = { request ->
            val world = request.messages.last().text
            if (world.contains("=== YOUR OUTING ===")) "<< tide pools, gross\nsay: oi, found something nasty\n>> send this to nene\ndo: open 2" else "hush"
        }
        var answer: HerTurn.StepAnswer? = null
        rig.mind.sink.offer(Typed(rig.now(), "where are you"))
        backgroundScope.launch { answer = rig.turn.stepInStream("=== YOUR OUTING ===\nIN FRONT: the tide pools page", emptyList(), kid = false) }
        advanceTimeBy(5_000)
        runCurrent()
        // The step was answered by her beat with what she wrote in it.
        val wrote = answer as HerTurn.StepAnswer.Wrote
        assertTrue(wrote.text.contains("do: open 2"))
        assertFalse(wrote.cutOff)
        // One beat carried both: his message and what is in front of her out there; her turn was a beat's, one call at a time.
        val carried = rig.link.requests.indexOfFirst { it.messages.last().text.contains("IN FRONT: the tide pools page") }
        assertTrue(carried >= 0)
        assertTrue(rig.link.worlds().subList(0, carried + 1).any { it.contains("he typed: \"where are you\"") })
        assertTrue(rig.link.heldAtStart.all { it == HerTurn.Holder.BEAT })
        // A >> line out there is carried out as anywhere in her stream, with the words out there as words from outside (I3).
        val act = rig.self.acts.single() as MindAct.Command
        assertEquals("send this to nene", act.command)
        assertTrue(act.outside.toString(), act.outside.contains("IN FRONT: the tide pools page"))
        // Her window keeps her side as she wrote it, and a short line in the place of the page.
        rig.mind.sink.offer(Typed(rig.now(), "and?"))
        advanceTimeBy(3_000)
        val later = rig.link.requests.last().messages
        assertTrue(later.any { it.text.contains(HerMind.STEP_KEPT) })
        assertFalse(later.dropLast(1).any { it.text.contains("IN FRONT: the tide pools page") })
        assertTrue(later.any { it.sender == com.opendroid.ai.data.models.ChatMessage.Sender.AGENT && it.text.contains("do: open 2") })
        assertFalse(rig.link.worlds().any { it.contains("nothing can be started from where that line was written") })
    }

    @Test
    fun `a beat his message brings carries her step beside him - her command runs, and with no do line she is still out there`() = runTest {
        val rig = Rig(this, alone).start()
        rig.link.answer = { request ->
            val world = request.messages.last().text
            if (world.contains("=== YOUR OUTING ===")) "say: k\n>> set a timer for 10 minutes" else "hush"
        }
        var answer: HerTurn.StepAnswer? = null
        // A beat of hers is on its way when his message and the next step of her outing come: the beat after it carries both.
        rig.mind.sink.offer(Typed(rig.now(), "oi"))
        advanceTimeBy(100)
        assertEquals(1, rig.link.inFlight)
        rig.mind.sink.offer(Typed(rig.now(), "set a timer for ten minutes"))
        backgroundScope.launch { answer = rig.turn.stepInStream("=== YOUR OUTING ===\nIN FRONT: an article on host clubs", emptyList(), kid = false) }
        advanceTimeBy(5_000)
        runCurrent()
        val carried = rig.link.worlds().indexOfFirst { it.contains("IN FRONT: an article on host clubs") }
        assertTrue(rig.link.worlds()[carried], rig.link.worlds()[carried].contains("he typed: \"set a timer for ten minutes\""))
        // Her command is carried out as anywhere in her stream: handed on, not refused.
        assertEquals(listOf("set a timer for 10 minutes"), rig.self.acts.filterIsInstance<MindAct.Command>().map { it.command })
        assertTrue(rig.self.acts.none { it is MindAct.NotRun })
        // The beat came for his message: with no do: line she is still out there, on the same page.
        val wrote = answer as HerTurn.StepAnswer.Wrote
        assertTrue(wrote.aside)
        assertEquals(com.opendroid.ai.core.life.OutingStep.Next.StillThere, com.opendroid.ai.core.life.OutingStep.parse(wrote.text, aside = wrote.aside).next)
        // A beat of her own out there with no do: line still ends it.
        assertTrue(com.opendroid.ai.core.life.OutingStep.parse(wrote.text).next is com.opendroid.ai.core.life.OutingStep.Next.Finished)
    }

    @Test
    fun `a step that waits when her mind stops gets no answer, and with no mind running none is taken`() = runTest {
        val rig = Rig(this, alone).start()
        rig.link.firstTokenMillis = 60_000
        var answer: HerTurn.StepAnswer? = null
        backgroundScope.launch { answer = rig.turn.stepInStream("=== YOUR OUTING ===", emptyList(), kid = false) }
        advanceTimeBy(1_000)
        assertNull(answer)
        rig.mind.stop()
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(answer is HerTurn.StepAnswer.None)
        assertFalse(rig.turn.stepsInStream)
        assertNull(HerTurn { 0L }.let { kotlinx.coroutines.runBlocking { it.stepInStream("x", emptyList(), false) } })
    }

    @Test
    fun `when he writes while her sleep pass runs, the pass is not cut - it ends by itself, and her first beat after it takes his message`() = runTest {
        val rig = Rig(this, withHim)
        rig.self.sleepsUntil = base + 8 * 60 * 60_000L
        var passCut: HerTurn.Cut? = null
        var passEndedAt = -1L
        // Her sleep's look is her sleep pass: a call of her model that takes a while, with her turn, as her engine makes it.
        rig.self.onSleepRing = {
            try {
                rig.turn.take(HerTurn.Holder.SLEEP_PASS) { rig.turn.thinking { delay(40_000) } }
                passEndedAt = rig.at
            } catch (cut: HerTurn.Cut) {
                passCut = cut
            }
            null
        }
        rig.start()
        advanceTimeBy(5_000)
        assertEquals(HerTurn.Holder.SLEEP_PASS, rig.turn.held?.holder)
        assertEquals(0, rig.link.requests.size)
        rig.mind.sink.offer(Typed(rig.now(), "wake up"))
        advanceTimeBy(30_000)
        assertNull(passCut)
        assertEquals("no beat beside her sleep pass", 0, rig.link.requests.size)
        advanceTimeBy(20_000)
        runCurrent()
        assertNull(passCut)
        assertTrue(passEndedAt > 0)
        assertEquals(1, rig.link.requests.size)
        assertEquals(HerTurn.Holder.BEAT, rig.link.heldAtStart.single())
        assertTrue(rig.link.worlds().single().contains("he typed: \"wake up\""))
    }

    @Test
    fun `a mind started while she sleeps gives her sleep pass's turn back the moment his message reaches her sleep`() = runTest {
        val rig = Rig(this, withHim)
        rig.self.sleepsUntil = base + 8 * 60 * 60_000L
        var passCut: HerTurn.Cut? = null
        // Her sleep pass while her mind runs gives way in her sleep, as her engine takes it; no word of his came before it.
        rig.self.onSleepRing = {
            try {
                rig.turn.take(HerTurn.Holder.SLEEP_PASS, givesWayInSleep = true) { rig.turn.thinking { delay(180_000) } }
            } catch (cut: HerTurn.Cut) {
                passCut = cut
            }
            null
        }
        rig.start()
        advanceTimeBy(5_000)
        assertEquals(HerTurn.Holder.SLEEP_PASS, rig.turn.held?.holder)
        rig.mind.sink.offer(Typed(rig.now(), "you up?"))
        val wroteAt = rig.at
        advanceTimeBy(1_500)
        runCurrent()
        // The pass gave her turn back at once, and the beat his message brought started within about a second.
        assertTrue(passCut != null)
        assertEquals(1, rig.link.requests.size)
        assertTrue(rig.link.startedAt.single() - base - wroteAt <= 1_000)
        assertTrue(rig.link.worlds().single().contains("he typed: \"you up?\""))
    }

    @Test
    fun `what her sleep pass came to waits for her first beat awake, however long she sleeps on after it`() = runTest {
        val hour = 60 * 60_000L
        val rig = Rig(this, withHim)
        rig.self.sleepsUntil = base + 7 * hour
        val pass = "your sleep pass was cut short: it took too long. nothing of it was written, and it is tried again."
        var passes = 0
        // Her sleep's first look is her sleep pass, as her engine has it: with her turn, then told to her stream once her turn is free.
        rig.self.onSleepRing = {
            if (passes++ == 0) {
                rig.turn.take(HerTurn.Holder.SLEEP_PASS) { rig.turn.thinking { delay(60_000) } }
                rig.turn.tell(rig.now(), pass)
            }
            null
        }
        rig.start()
        advanceTimeBy(2 * 60_000L)
        assertEquals(1, passes)
        assertEquals(0, rig.link.requests.size)
        // Nearly seven hours on, his voice reaches her sleep: the line about her pass is far older than a line waits while no mind runs.
        advanceTimeBy(6 * hour + 50 * 60_000L)
        assertEquals(0, rig.link.requests.size)
        rig.his.value = true
        rig.mind.sink.offer(HeardChunk(rig.now(), rig.now(), "yume, wake up", settled = true, overHerVoice = false, sinceMillis = rig.now()))
        rig.his.value = false
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(rig.link.requests.isNotEmpty())
        val world = rig.link.worlds().first()
        assertTrue(world, world.contains(com.opendroid.ai.core.persona.PersonaSleep.stirredPlain(byVoice = true)))
        assertEquals(world, 1, Regex(Regex.escape(pass)).findAll(world).count())
        // And it is not told again in a later beat.
        rig.mind.sink.offer(Typed(rig.now(), "you up?"))
        advanceTimeBy(3_000)
        assertEquals(1, Regex(Regex.escape(pass)).findAll(rig.link.worlds().joinToString("\n")).count())
    }

    @Test
    fun `speech that is not to her does not wake her, brings no beat and does not cut her sleep pass`() = runTest {
        val rig = Rig(this, withHim)
        rig.self.sleepsUntil = base + 8 * 60 * 60_000L
        var passEnded = -1L
        var cut = false
        rig.self.onSleepRing = {
            try {
                rig.turn.take(HerTurn.Holder.SLEEP_PASS) { rig.turn.thinking { delay(20_000) } }
                passEnded = rig.at
            } catch (e: HerTurn.Cut) {
                cut = true
            }
            null
        }
        rig.start()
        advanceTimeBy(5_000)
        assertEquals(HerTurn.Holder.SLEEP_PASS, rig.turn.held?.holder)
        // The room talks: his voice, not to her. She sleeps on, and her pass goes on.
        rig.his.value = true
        rig.mind.sink.offer(HeardChunk(rig.now(), rig.now(), "pass the salt", settled = true, overHerVoice = false, sinceMillis = rig.now(), toHer = false))
        rig.his.value = false
        advanceTimeBy(20_000)
        runCurrent()
        assertFalse("overheard speech must not cut her sleep pass", cut)
        assertEquals(20_000L, passEnded)
        assertEquals(0, rig.link.requests.size)
    }

    @Test
    fun `stopping her mind with a beat in flight gives her turn back`() = runTest {
        val rig = Rig(this, withHim).start()
        rig.link.firstTokenMillis = 30_000
        rig.mind.sink.offer(Typed(rig.now(), "hello"))
        advanceTimeBy(1_000)
        assertEquals(1, rig.link.inFlight)
        assertEquals(HerTurn.Holder.BEAT, rig.turn.held?.holder)
        assertNull(rig.turn.tryBeat())
        rig.mind.stop()
        runCurrent()
        assertEquals(0, rig.link.inFlight)
        assertNotNull("a stopped mind must not keep her turn", rig.turn.tryBeat())
    }
}
