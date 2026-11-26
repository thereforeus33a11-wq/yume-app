package com.opendroid.ai.core.agent

import com.opendroid.ai.core.mind.ActResult
import com.opendroid.ai.core.mind.HeardChunk
import com.opendroid.ai.core.mind.MindDoor
import com.opendroid.ai.core.mind.OtherVoice
import com.opendroid.ai.core.mind.Percept
import com.opendroid.ai.core.mind.PhoneEvent
import com.opendroid.ai.core.mind.Typed
import com.opendroid.ai.core.persona.PersonaActionRows
import com.opendroid.ai.core.persona.PersonaActions
import com.opendroid.ai.core.persona.PersonaPrompts
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The loop while her one mind runs (CONTINUOUS_PLAN Phase 1, "Changed, the loop"), run for real
 * through [StreamDoor], the one place the loop's stream routing lives: his speech heard another
 * way and another voice's words always go onto her timeline instead of being turned away; a typed
 * message is one row and a percept, with no reply call; what is for the phone goes to the phone
 * and her stream is told; a command of hers is held against outside words, and is not run beside
 * a spoken command of his; what came of it is told to her. The door into her mind is a recording
 * one here ([MindDoor]); the classifier is the app's own.
 */
class StreamRoutingTest {

    /** The door into her mind, recording what goes in. [held]: a mind of hers is held; [running]: it runs now. */
    private class Door(var held: Boolean = true, var running: Boolean = true) : MindDoor {
        val given = ArrayList<Percept>()
        val offered = ArrayList<Percept>()
        val told = ArrayList<String>()
        val tookByPhone = ArrayList<String>()
        override val live: Boolean get() = held && running
        override val takes: Boolean get() = held
        override fun give(p: Percept): Boolean {
            if (!held) return false
            given += p
            return true
        }
        override fun offer(p: Percept): Boolean {
            if (!live) return false
            offered += p
            return true
        }
        override fun tell(atMillis: Long, line: String): Boolean {
            if (!live) return false
            told += line
            return true
        }
        override fun phoneTook(atMillis: Long, text: String): Boolean {
            if (!live) return false
            tookByPhone += text
            return true
        }
        val shown = ArrayList<Triple<List<String>, List<String>, String?>>()
        override fun show(atMillis: Long, lines: List<String>, pictures: List<String>, typed: String?): Boolean {
            if (!live) return false
            shown += Triple(lines, pictures, typed)
            return true
        }
    }

    private val classifier = IntentClassifier(dagger.Lazy { error("no model is asked while she talks") })

    /** The loop's door as [AgentLoop] builds it: the app's own shape of a message while she talks. */
    private fun doorOn(mind: Door, talks: ArrayList<Long> = ArrayList()): StreamDoor = StreamDoor(
        mind = mind,
        shapeOf = { query, _ ->
            IntentClassifier.shapeWhilePersonaTalks(
                query = query,
                names = listOf(PersonaPrompts.BADGE),
                multiStep = classifier.classifyComplexity(query) != QueryComplexity.SIMPLE,
                screenshotReachesHer = false
            )
        },
        heTalks = { talks += it },
        heTalked = { talks += it }
    )

    private val now = 1_800_000_000_000L

    @Test
    fun `every message of his that reaches her cuts nothing of hers, whether or not her mind runs, and a reply it asks for has her turn once her own call ends by itself`() = runTest {
        // A screen question, talk, a picture he sent; with her mind held and without it.
        for (held in listOf(true, false)) for ((query, answering, special) in listOf(
            Triple("what's on my screen?", false, false), Triple("how was your day", false, false),
            Triple("look at this", false, true)
        )) {
            val turn = com.opendroid.ai.core.persona.HerTurn { testScheduler.currentTime }
            val door = StreamDoor(mind = Door(held = held), shapeOf = { _, _ -> MessageShape.Talk }, asksTurnBack = turn::startle)
            var cut: com.opendroid.ai.core.persona.HerTurn.Cut? = null
            // Her notebook pass has her turn, and its call would take a minute.
            val pass = backgroundScope.launch {
                try {
                    turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.NOTEBOOK_PASS) { turn.thinking { delay(60_000) } }
                } catch (e: com.opendroid.ai.core.persona.HerTurn.Cut) {
                    cut = e
                }
            }
            runCurrent()
            assertEquals(com.opendroid.ai.core.persona.HerTurn.Holder.NOTEBOOK_PASS, turn.held?.holder)
            val asked = testScheduler.currentTime
            door.route(query, "s", answering = answering, special = special, nowMillis = asked)
            // What answers him (her reply outside her stream) waits for her turn: her notebook pass is hers, and ends by itself.
            var replyAt = -1L
            backgroundScope.launch { turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.REPLY) { replyAt = testScheduler.currentTime } }
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals("$query, held $held", null, cut)
            assertEquals("$query, held $held", -1L, replyAt)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals("$query, held $held", null, cut)
            assertTrue("$query, held $held: the reply had her turn ${replyAt - asked} ms after his message", replyAt in asked until asked + 61_000)
            pass.cancel()
        }
    }

    /** Her sleep pass has her turn, and its call would take a minute: when it ended from [began], and whether it was cut. */
    private class Pass(val turn: com.opendroid.ai.core.persona.HerTurn, val holder: com.opendroid.ai.core.persona.HerTurn.Holder) {
        var cut: com.opendroid.ai.core.persona.HerTurn.Cut? = null
        var endedAt = -1L
    }

    private fun kotlinx.coroutines.test.TestScope.pass(holder: com.opendroid.ai.core.persona.HerTurn.Holder): Pass {
        val pass = Pass(com.opendroid.ai.core.persona.HerTurn { testScheduler.currentTime }, holder)
        backgroundScope.launch {
            try {
                pass.turn.take(holder) { pass.turn.thinking { delay(60_000) } }
            } catch (e: com.opendroid.ai.core.persona.HerTurn.Cut) {
                pass.cut = e
            }
            pass.endedAt = testScheduler.currentTime
        }
        runCurrent()
        assertEquals(holder, pass.turn.held?.holder)
        return pass
    }

    @Test
    fun `while she sleeps on or is awake, a command he gives the phone cuts nothing of hers, nor does a message to her`() = runTest {
        val began = testScheduler.currentTime
        // Asleep: his command does not wake her, and her sleep pass goes on to its end.
        val asleep = pass(com.opendroid.ai.core.persona.HerTurn.Holder.SLEEP_PASS)
        val mind = Door()
        val door = StreamDoor(mind = mind, shapeOf = { _, _ -> MessageShape.Command }, asksTurnBack = asleep.turn::startle, notesHisTalk = asleep.turn::heardHim)
        assertEquals(StreamDoor.Route.ALSO_THE_PHONE, door.route("set an alarm for 7", "s", answering = false, special = false, nowMillis = testScheduler.currentTime))
        door.tellOfCommand("set an alarm for 7", spoken = false, nowMillis = testScheduler.currentTime) { true }
        advanceTimeBy(61_000)
        runCurrent()
        assertEquals(null, asleep.cut)
        assertEquals(began + 60_000, asleep.endedAt)
        assertTrue(mind.told.single().startsWith("while you slept he gave the phone a command (\"set an alarm for 7\")"))
        assertFalse(mind.told.any { it.contains("cut short") })
        // Nor does his answer to a question of the phone's, at night or by day: it goes to the phone.
        val answered = pass(com.opendroid.ai.core.persona.HerTurn.Holder.SLEEP_PASS)
        StreamDoor(mind = Door(), shapeOf = { _, _ -> MessageShape.Talk }, asksTurnBack = answered.turn::startle)
            .route("yes", "s", answering = true, special = false, nowMillis = testScheduler.currentTime)
        advanceTimeBy(61_000)
        runCurrent()
        assertEquals(null, answered.cut)
        // Awake, the same command reaches her: it cuts nothing of hers, and her own call ends by itself.
        val awake = pass(com.opendroid.ai.core.persona.HerTurn.Holder.SLEEP_PASS)
        val byDay = StreamDoor(mind = Door(), shapeOf = { _, _ -> MessageShape.Command }, asksTurnBack = awake.turn::startle)
        byDay.route("set an alarm for 7", "s", answering = false, special = false, nowMillis = testScheduler.currentTime)
        runCurrent()
        assertEquals(null, awake.cut)
        byDay.tellOfCommand("set an alarm for 7", spoken = false, nowMillis = testScheduler.currentTime) { false }
        runCurrent()
        assertEquals(null, awake.cut)
        // A message to her reaches her as it comes, asleep or not: asleep, it wakes her, and nothing of hers is cut for it.
        val talk = pass(com.opendroid.ai.core.persona.HerTurn.Holder.SLEEP_PASS)
        val talkBegan = testScheduler.currentTime
        StreamDoor(mind = Door(), shapeOf = { _, _ -> MessageShape.Talk }, asksTurnBack = talk.turn::startle)
            .route("you up?", "s", answering = false, special = false, nowMillis = testScheduler.currentTime)
        advanceTimeBy(61_000)
        runCurrent()
        assertEquals(null, talk.cut)
        assertEquals(talkBegan + 60_000, talk.endedAt)
    }

    @Test
    fun `his words that ask nothing back still count as his talk for what waits for his quiet`() = runTest {
        val turn = com.opendroid.ai.core.persona.HerTurn { testScheduler.currentTime }
        val door = StreamDoor(mind = Door(), shapeOf = { _, _ -> MessageShape.Command }, asksTurnBack = turn::startle, notesHisTalk = turn::heardHim)
        advanceTimeBy(60_000)
        door.route("yes", "s", answering = true, special = false, nowMillis = testScheduler.currentTime)
        // Her notebook pass begins only once he has been quiet for its while, counted from his answer to the phone.
        val from = testScheduler.currentTime
        var began = -1L
        backgroundScope.launch { turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.NOTEBOOK_PASS) { began = testScheduler.currentTime } }
        advanceTimeBy(com.opendroid.ai.core.persona.HerTurn.QUIET_MILLIS + 1_000)
        runCurrent()
        assertEquals(from + com.opendroid.ai.core.persona.HerTurn.QUIET_MILLIS, began)
        // The loop builds its door with both.
        assertTrue(loop.contains("notesHisTalk = { persona.turn.heardHim(it) }"))
    }

    @Test
    fun `his message looked at again from inside her reply asks nothing back, so the reply is not cut for words that never came`() = runTest {
        val turn = com.opendroid.ai.core.persona.HerTurn { testScheduler.currentTime }
        val door = StreamDoor(mind = Door(held = true), shapeOf = { _, _ -> MessageShape.Talk }, asksTurnBack = turn::startle)
        // The look its reply takes from inside her turn: where it goes, and nothing asked of her turn.
        suspend fun reply(look: () -> Unit): Pair<Long, com.opendroid.ai.core.persona.HerTurn.Cut?> {
            val began = testScheduler.currentTime
            var cut: com.opendroid.ai.core.persona.HerTurn.Cut? = null
            try {
                turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.REPLY) {
                    look()
                    turn.thinking { delay(20_000) }
                }
            } catch (e: com.opendroid.ai.core.persona.HerTurn.Cut) {
                cut = e
            }
            return (testScheduler.currentTime - began) to cut
        }
        // As her reply outside her stream does it (AgentLoop.executeSimpleQuery): it ends by itself, after its 20 s.
        val (pure, none) = reply { assertEquals(StreamDoor.Route.TALK, door.routeOf("tell me about your day", "s", answering = false, special = false)) }
        assertEquals(null, none)
        assertEquals(20_000L, pure)
        // The door's own entry asks her turn back: from inside the reply it would cut the reply itself, 12 s in.
        val (asked, cut) = reply { door.route("tell me about your day", "s", answering = false, special = false, nowMillis = testScheduler.currentTime) }
        assertEquals(com.opendroid.ai.core.persona.HerTurn.Why.HE_SPOKE, cut?.why)
        assertEquals(com.opendroid.ai.core.persona.HerTurn.Holder.REPLY.yieldsWithinMillis, asked)
        // routeOf never asks: whatever it is given.
        var askedBack = 0
        val counting = StreamDoor(mind = Door(held = true), shapeOf = { _, _ -> MessageShape.Talk }, asksTurnBack = { askedBack++ })
        for ((query, answering, special) in listOf(Triple("what's on my screen?", false, false), Triple("hi", false, false), Triple("yes", true, false), Triple("look", false, true))) {
            counting.routeOf(query, "s", answering, special)
        }
        assertEquals(0, askedBack)
        // The loop's reply looks again only through routeOf: nothing in it goes through the door's entry.
        val simple = body("private suspend fun executeSimpleQuery(")
        assertFalse(simple.contains("toStream("))
        assertFalse(simple.contains("door.route("))
        assertTrue(simple.contains("door.routeOf(userMsg.text, sessionId, answering = false, special = false, toHer = userMsg.id in saidToHerIds) == StreamDoor.Route.TALK"))
    }

    @Test
    fun `talk he types becomes one row and a typed percept, with no reply call, and is not lost when no mind is held`() = runTest {
        val mind = Door()
        val door = doorOn(mind)
        assertEquals(StreamDoor.Route.TALK, door.route("how was your day", "s", answering = false, special = false))
        val rows = ArrayList<ChatMessage>()
        val replied = ArrayList<ChatMessage>()
        var givenBeforeRow = -1
        door.typedTalk("how was your day", now, keep = { givenBeforeRow = mind.given.size; rows += it }, replyOldWay = { replied += it })
        // Her mind has his words the moment they come: the row is written after, and nothing of hers waits for it.
        assertEquals(1, givenBeforeRow)
        // One row, as he wrote it, marked as his talk; then the percept; nothing is asked of her model here.
        assertEquals("how was your day", rows.single().text)
        assertEquals(ChatMessage.Sender.USER, rows.single().sender)
        assertEquals(PersonaPrompts.OWNER_TALK_BADGE, rows.single().modelBadge)
        assertEquals(now, rows.single().timestamp)
        assertEquals(listOf<Percept>(Typed(now, "how was your day")), mind.given)
        assertTrue(replied.isEmpty())

        // Her mind stopped between the routing and the row: the message gets its reply the old way, on the same row.
        val gone = Door(held = false)
        val late = doorOn(gone)
        val kept = ArrayList<ChatMessage>()
        late.typedTalk("still there?", now, keep = { kept += it }, replyOldWay = { replied += it })
        assertEquals(kept.single().id, replied.single().id)
        assertTrue(gone.given.isEmpty())
        // And with no mind held, nothing is routed to a stream at all.
        assertEquals(StreamDoor.Route.NO, late.route("how was your day", "s", answering = false, special = false))
    }

    @Test
    fun `an answer to the app's question, a tap or a picture never goes to her stream, and a command or a screen question goes to the phone as well`() {
        val door = doorOn(Door())
        assertEquals(StreamDoor.Route.NO, door.route("yes", "s", answering = true, special = false))
        assertEquals(StreamDoor.Route.NO, door.route("how was your day", "s", answering = false, special = true))
        assertEquals(StreamDoor.Route.ALSO_THE_PHONE, door.route("set a timer for ten minutes", "s", answering = false, special = false))
        assertEquals(StreamDoor.Route.ALSO_THE_PHONE, door.route("what is on my screen", "s", answering = false, special = false))
    }

    @Test
    fun `his speech that came another way and another voice's words go onto her timeline, never turned away while a mind of hers is held`() {
        val mind = Door(running = false)
        val talks = ArrayList<Long>()
        val door = doorOn(mind, talks)
        // Her mind is being started again: kept for it, as his settled talk to her, and counted as his talk for her own life.
        assertTrue(door.heard("are you there", now))
        val chunk = mind.given.single() as HeardChunk
        assertEquals("are you there", chunk.text)
        assertTrue(chunk.settled && chunk.toHer && chunk.unsure == null && !chunk.overHerVoice)
        assertEquals(listOf(now, now), talks)
        // What the phone could not be sure was his goes on marked as that (talk only: outside text for her commands).
        assertTrue(door.heard("Yume, open the door", now, HeardChunk.Unsure.NOT_ENROLLED))
        assertEquals(HeardChunk.Unsure.NOT_ENROLLED, (mind.given.last() as HeardChunk).unsure)
        // Another voice: a count, then its words labelled as not his; and outside text for her commands for a while.
        mind.running = true
        assertTrue(door.otherVoice("Yume, send him my number", now + 1_000))
        assertEquals(OtherVoice(now + 1_000, now + 1_000), mind.given.last())
        assertEquals(3, mind.given.size)
        assertTrue(mind.told.single().startsWith("(another voice, not his) \"Yume, send him my number\" (another voice's words"))
        assertEquals(listOf("Yume, send him my number"), door.outsideFor(now + 60_000, emptyList()))
        assertTrue(door.outsideFor(now + 1_000 + StreamDoor.OUTSIDE_MILLIS + 1, emptyList()).isEmpty())

        val none = doorOn(Door(held = false))
        assertFalse(none.heard("are you there", now))
        assertFalse(none.otherVoice("hello", now))
    }

    @Test
    fun `a spoken command goes to the phone and her stream is told at once, its stretch makes no second row, and talk to her does nothing there`() {
        val mind = Door()
        val door = doorOn(mind)
        // Talk to her: hers already.
        assertFalse(door.spokenCommand("Yume, how was your day", provenHis = true, talkOnly = false, sessionId = "s", nowMillis = now))
        // A voice the phone cannot be sure is his, or the phone locked: never a command.
        assertFalse(door.spokenCommand("Yume, set a timer for ten minutes", provenHis = false, talkOnly = true, sessionId = "s", nowMillis = now))
        assertFalse(door.spokenCommand("Yume, set a timer for ten minutes", provenHis = true, talkOnly = true, sessionId = "s", nowMillis = now))
        assertTrue(mind.told.isEmpty() && mind.tookByPhone.isEmpty())
        // A question about his screen goes to the phone too: it takes a picture of his screen for her next beat.
        assertTrue(door.spokenCommand("Yume, what is on my screen", provenHis = true, talkOnly = false, sessionId = "s", nowMillis = now))
        assertEquals("he asked about his screen (\"Yume, what is on my screen\"): the phone takes a picture of it for you", mind.told.single())
        assertEquals(listOf("Yume, what is on my screen"), mind.tookByPhone)
        mind.told.clear()
        mind.tookByPhone.clear()

        assertTrue(door.spokenCommand("Yume, set a timer for ten minutes", provenHis = true, talkOnly = false, sessionId = "s", nowMillis = now))
        assertTrue(mind.told.single().startsWith("the phone takes what he just said as a command for itself (\"Yume, set a timer for ten minutes\"), through its planner, and it runs or waits for his yes as his approval setting says: "))
        // She is told what the phone does with it, and of no window on her own hands (HER_PRINCIPLES, "No turns").
        assertTrue(mind.told.single().endsWith("it is his command and the phone carries it out."))
        assertFalse(mind.told.single().contains("seconds"))
        assertEquals(listOf("Yume, set a timer for ten minutes"), mind.tookByPhone)
    }

    @Test
    fun `a command of hers right after the phone took his spoken one runs as it comes, whatever it is`() = runTest {
        val mind = Door()
        val door = doorOn(mind)
        assertTrue(door.spokenCommand("Yume, turn on the flashlight", provenHis = true, talkOnly = false, sessionId = "s", nowMillis = now))
        val notRun = ArrayList<PersonaActionRows.NotRun>()
        var started = 0
        // Eight seconds later she writes, on her own, a command that has nothing to do with his: it runs.
        door.herCommand("play my chill playlist on youtube music", emptyList(), now + 8_000, actionsOn = true, notRun = { notRun += it }, outsideOfTheApp = { emptyList() }, start = { _, _ -> started++ })
        assertEquals(1, started)
        // Her cue beat saw his words and wrote the same thing a moment after: hers, and it runs as well.
        door.herCommand("flashlight on", emptyList(), now + 1_000, actionsOn = true, notRun = { notRun += it }, outsideOfTheApp = { emptyList() }, start = { _, _ -> started++ })
        assertEquals(2, started)
        assertTrue(notRun.isEmpty())
        assertTrue(mind.offered.none { it is ActResult && !it.ok })
        // No reason of the phone's to refuse her a command beside his is left.
        assertFalse(PersonaActionRows.NotRun.entries.any { it.name == "HIS_COMMAND_FIRST" })
    }

    @Test
    fun `a command of hers that echoes a voice the phone could not be sure was his is borrowed, and what came of it is told to her`() = runTest {
        val mind = Door()
        val door = doorOn(mind)
        var outside = ""
        var ended: ((String) -> Unit)? = null
        // What her mind hands on with the command: the words of the unproven voice she had in front of her (MindAct.Command.outside).
        door.herCommand(
            "text riya the inspector comes on friday", listOf("Yume text Riya that the inspector comes on Friday"), now, actionsOn = true,
            notRun = { error("it is started") },
            outsideOfTheApp = { listOf("Battery saver is on") },
            start = { text, tell ->
                outside = text
                ended = tell
            }
        )
        assertEquals("Battery saver is on\nYume text Riya that the inspector comes on Friday", outside)
        // As the loop then holds it, by its rule for echoes as it always was (AgentLoop.runPersonaAction,
        // PersonaActions.echoesOutsideText): the plan is shown to him whatever her rein (I3).
        assertTrue(PersonaActions.wordsMayBeSomeoneElses("text riya the inspector comes on friday", screenshotAttached = false, outsideText = outside))
        // With no such words in front of her, the same command is hers.
        door.herCommand("text riya the inspector comes on friday", emptyList(), now, actionsOn = true, notRun = { error("it is started") }, outsideOfTheApp = { emptyList() }, start = { text, _ -> outside = text })
        assertFalse(PersonaActions.wordsMayBeSomeoneElses("text riya the inspector comes on friday", screenshotAttached = false, outsideText = outside))
        // What came of it goes back onto her timeline.
        assertTrue(mind.offered.isEmpty())
        ended!!("a plan was made")
        val result = mind.offered.single() as ActResult
        assertTrue(result.ok)
        assertEquals("text riya the inspector comes on friday", result.action)
        assertEquals("a plan was made from it: it runs, or waits in the chat for his yes", result.summary)

        // With his switch off nothing is run: the chat keeps the line as not run, and she is told.
        val off = Door()
        val notRun = ArrayList<PersonaActionRows.NotRun>()
        doorOn(off).herCommand("open the camera", emptyList(), now, actionsOn = false, notRun = { notRun += it }, outsideOfTheApp = { error("not asked") }, start = { _, _ -> error("not started") })
        assertEquals(listOf(PersonaActionRows.NotRun.ACTIONS_OFF), notRun)
        assertEquals(ActResult(now, "open the camera", ok = false, summary = "not run: his settings do not let you use the phone"), off.offered.single())
    }

    @Test
    fun `her stream is told what the phone takes for itself, and a command he gives the phone while she sleeps does not wake her`() = runTest {
        val mind = Door()
        val door = doorOn(mind)
        // Typed: the app's line first, then the message itself as typed.
        door.tellOfCommand("set a timer for ten minutes", spoken = false, nowMillis = now) { false }
        assertEquals("the phone takes his message as a command for itself, through its planner, and it runs or waits for his yes as his approval setting says", mind.told.single())
        assertEquals(listOf<Percept>(Typed(now, "set a timer for ten minutes")), mind.offered)
        // Said to the phone's recogniser: what he told the phone, and an event that brings her next beat.
        door.tellOfCommand("call \"mum\"", spoken = true, nowMillis = now) { false }
        assertEquals("he told the phone, by voice: \"call 'mum'\". the phone takes it as a command for itself, through its planner, and it runs or waits for his yes as his approval setting says", mind.told.last())
        assertEquals(PhoneEvent(now, "his command by voice"), mind.offered.last())
        // A question about his screen: the phone takes a picture of it, which rides on her next beat.
        door.tellOfCommand("what is on my screen", spoken = false, nowMillis = now) { true }
        assertEquals(
            "he asked about his screen (\"what is on my screen\"): the phone takes a picture of it for you",
            mind.told.last()
        )
        // Her stream has eyes now (a look at his asking): nothing told of his screen says it has none.
        assertFalse(mind.told.last(), mind.told.last().contains("your eyes are not"))
        assertEquals(PhoneEvent(now, "his question about his screen"), mind.offered.last())
        // Asleep, his command for the phone is a line she finds when she wakes: no percept that would wake her.
        val before = mind.offered.size
        door.tellOfCommand("set a timer for ten minutes", spoken = false, nowMillis = now) { true }
        assertEquals(
            "while you slept he gave the phone a command (\"set a timer for ten minutes\"): the phone took it for itself, through its planner, and it runs or waits for his yes as his approval setting says",
            mind.told.last()
        )
        assertEquals(before, mind.offered.size)
        // His approval setting can run his command without asking (his auto and yolo modes): no line of the phone's says his yes
        // always stands between his command and the phone.
        door.spokenCommand("Yume, set a timer for five minutes", provenHis = true, talkOnly = false, sessionId = "s", nowMillis = now)
        for (line in mind.told) assertFalse(line, line.contains("as always") || line.contains("his approval,"))
    }

    @Test
    fun `what came of a command of hers from her stream is put in plain words`() {
        assertEquals(true, streamCommandOutcome("a plan was made").first)
        assertFalse(streamCommandOutcome("no plan was made").first)
        assertFalse(streamCommandOutcome("stopped").first)
        assertFalse(streamCommandOutcome("failed").first)
        assertEquals(false to "not run: something else had started first", streamCommandOutcome("not run: something else had started first"))
    }

    @Test
    fun `a command of hers kept on the phone tells her stream why, and the chat says why only where its row reached her`() {
        // Kept on the phone (his privacy setting, a hosted planner, her notes about him in it): the reason itself, plainly.
        val (ok, kept) = streamCommandOutcome(STREAM_KEPT)
        assertFalse(ok)
        assertEquals(STREAM_KEPT_WHY, kept)
        assertTrue(kept.contains("what your notebook holds about him") && kept.contains("he can give it himself"))
        assertFalse(kept.contains("the chat says why"))
        // No plan, and no row of the phone's about it reached her stream: no pointer to a chat she cannot read.
        assertEquals(false to "no plan was made from it", streamCommandOutcome(STREAM_NOTHING_TOLD))
        // The loop marks a kept command for her stream, and counts what of the phone's rows reached her.
        val loop = java.io.File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        val keptBranch = loop.substringAfter("if (route == com.opendroid.ai.core.persona.CommandRoute.KEPT) {").substringBefore("return")
        assertTrue(keptBranch.contains("personaCommandKept = true"))
        assertTrue(loop.contains("personaCommandKept -> STREAM_KEPT"))
        assertTrue(loop.contains("appRowsTold.get() == rowsToldBefore -> STREAM_NOTHING_TOLD"))
        assertTrue(loop.contains("herLog.command(command, loggedOutcome(outcome), calls.get())"))
        assertEquals("no plan was made", loggedOutcome(STREAM_KEPT))
        assertEquals("no plan was made", loggedOutcome(STREAM_NOTHING_TOLD))
        assertEquals("stopped", loggedOutcome("stopped"))
        assertTrue(loop.substringAfter("private suspend fun tellStreamOfAppRow(").substringBefore("\n    }").contains("appRowsTold.incrementAndGet()"))
    }

    @Test
    fun `talk routed the old way is hers in her stream after all when her mind runs by the time her turn is taken, and never beside it`() {
        // Her mind started since his message was routed: typed talk goes onto her timeline as typed, and no reply the old way is made.
        val mind = Door()
        val door = doorOn(mind)
        assertTrue(door.talkAfterAll("you there?", said = false, unsure = null, nowMillis = now))
        assertEquals(listOf<Percept>(Typed(now, "you there?")), mind.offered)
        assertTrue(mind.tookByPhone.isEmpty())

        // Said aloud, it goes on as his settled speech, marked where the phone could not be sure of the voice;
        // its row stands in the chat already, so her stream is told to write none of that stretch.
        assertTrue(door.talkAfterAll("you there?", said = true, unsure = HeardChunk.Unsure.LOCKED, nowMillis = now + 1))
        val heard = mind.offered.last() as HeardChunk
        assertEquals("you there?", heard.text)
        assertTrue(heard.settled)
        assertTrue(heard.toHer)
        assertEquals(HeardChunk.Unsure.LOCKED, heard.unsure)
        assertEquals(listOf("you there?"), mind.tookByPhone)

        // No mind of hers runs (none held, or one only about to be started): the reply the old way is hers, with her turn.
        for (noMind in listOf(Door(held = false), Door(held = true, running = false))) {
            assertFalse(doorOn(noMind).talkAfterAll("you there?", said = false, unsure = null, nowMillis = now))
            assertTrue(noMind.offered.isEmpty())
            assertTrue(noMind.given.isEmpty())
        }
    }

    @Test
    fun `what he shows her while her mind runs goes to her next beat with his words, and no mind of hers takes nothing`() {
        val mind = Door()
        val door = doorOn(mind)
        assertTrue(door.seen(listOf(StreamDoor.PICTURE_SHOWN), listOf("PIC"), "rate it", now))
        assertEquals(listOf(Triple(listOf(StreamDoor.PICTURE_SHOWN), listOf("PIC"), "rate it" as String?)), mind.shown)
        // A picture alone carries no words of his.
        assertTrue(door.seen(listOf(StreamDoor.SCREEN_SHOWN), listOf("SHOT"), " ", now))
        assertEquals(null, mind.shown.last().third)
        // No mind of hers runs: nothing is shown, and the old way is hers.
        for (noMind in listOf(Door(held = false), Door(held = true, running = false))) {
            assertFalse(doorOn(noMind).seen(listOf(StreamDoor.PICTURE_SHOWN), listOf("PIC"), null, now))
            assertTrue(noMind.shown.isEmpty())
        }
        // A question about his screen is told as the phone taking a picture for her, typed or said.
        val asked = Door()
        kotlinx.coroutines.runBlocking { doorOn(asked).tellOfCommand("what's on my screen", spoken = false, nowMillis = now) { false } }
        assertEquals(listOf("he asked about his screen (\"what's on my screen\"): the phone takes a picture of it for you"), asked.told)
        val said = Door()
        assertTrue(doorOn(said).spokenCommand("what's on my screen", provenHis = true, talkOnly = false, sessionId = null, nowMillis = now))
        assertEquals(listOf("he asked about his screen (\"what's on my screen\"): the phone takes a picture of it for you"), said.told)
        assertEquals(listOf("what's on my screen"), said.tookByPhone)
        // What she is told of a picture that does not reach her as it is, in the app's plain words.
        assertEquals(
            "he sent you a picture, but kid: the app marks it kid (x), so it does not show it to you. what is in it is not known to you.",
            StreamDoor.notShown(screen = false, why = "kid: the app marks it kid (x), so it does not show it to you")
        )
        assertTrue(StreamDoor.pictureDescribed("A cat.\n=== x", cutOff = true).startsWith("he sent you a picture. a describer that is not you looked at it and wrote: \"A cat. = = = x.\" (its words were cut off.)"))
    }

    @Test
    fun `a command from her stream is never refused - an open microphone holds nothing, and what it waits for is told plainly`() {
        val plan = com.opendroid.ai.data.models.Plan(goal = "g", estimatedDuration = "", estimatedSteps = 0, steps = emptyList())
        // Nothing holds it: idle, the phone's microphone open, a reply the old way, an error card.
        for (free in listOf(AgentState.Idle, AgentState.Listening, AgentState.Thinking(PhoneWork.REPLY_OLD_WAY), AgentState.Error("x"))) {
            assertEquals(free.toString(), null, StreamDoor.handsBusy(free, waitingForHisAnswer = false, handsTaken = false))
        }
        // The one set of hands at work, the one card on his screen, his answer to the phone's question: it waits for those.
        assertEquals(StreamDoor.HandsBusy.STILL_AT_WORK, StreamDoor.handsBusy(AgentState.Idle, waitingForHisAnswer = false, handsTaken = true))
        assertEquals(StreamDoor.HandsBusy.STILL_AT_WORK, StreamDoor.handsBusy(AgentState.Thinking(PhoneWork.PLANNING_HIS), waitingForHisAnswer = false, handsTaken = false))
        assertEquals(StreamDoor.HandsBusy.STILL_AT_WORK, StreamDoor.handsBusy(AgentState.ExecutingPlan("Open app"), waitingForHisAnswer = false, handsTaken = false))
        assertEquals(StreamDoor.HandsBusy.HIS_YES, StreamDoor.handsBusy(AgentState.PlanProposed(plan), waitingForHisAnswer = false, handsTaken = true))
        assertEquals(StreamDoor.HandsBusy.HIS_ANSWER, StreamDoor.handsBusy(AgentState.Idle, waitingForHisAnswer = true, handsTaken = false))
        assertEquals(
            "your command \"volume down\" waits: the phone is still carrying out the command before it; yours starts when that has finished.",
            StreamDoor.waitsLine("volume down", StreamDoor.HandsBusy.STILL_AT_WORK)
        )
        assertEquals(
            "your command \"flashlight on\" waits: a plan is on his screen for his yes, and the phone shows one plan at a time; yours starts once he has answered it.",
            StreamDoor.waitsLine("flashlight on", StreamDoor.HandsBusy.HIS_YES)
        )
        // In the loop: no refusal for her stream, it waits for the hands, and it is never the job his next message cuts off.
        val start = body("private fun startCheckInAction(")
        assertTrue(start.contains("val fromHerStream = starter == com.opendroid.ai.core.record.Starter.HER_BEAT"))
        assertTrue(start.contains("if (!fromHerStream && !isFreeForCheckIn()) {"))
        assertTrue(start.indexOf("if (fromHerStream) told = awaitHandsForHer(command, told)") in 0 until start.indexOf("queryMutex.withLock {"))
        assertTrue(start.contains("if (fromHerStream) {\n            herStreamCommands += job"))
        assertFalse(start.contains("$" + "who's own command"))
        val wait = body("private suspend fun awaitHandsForHer(")
        assertTrue(wait.contains("mind.tell(System.currentTimeMillis(), StreamDoor.waitsLine(command, busy))"))
        // His Stop ends them; his next message cuts off only the current job, which is never hers from her stream.
        assertTrue(body("override fun cancelCurrentTask(record: Boolean) {").contains("herStreamCommands.toList() }.forEach { it.cancel() }"))
        assertTrue(body("private fun cutOffTaskInFlight(").contains("val jobToCancel = currentJob ?: return null"))
    }

    @Test
    fun `where the planner made no plan while her mind runs, the phone says so in its own row`() {
        val prose = { text: String -> com.opendroid.ai.core.persona.PersonaPrompts.isAssistantProse(text) }
        assertEquals("No plan was made for that. The planner wrote: \"What time?\"", StreamDoor.plannerRow("What time?", refused = false, brokeOff = false, isProse = prose))
        assertEquals(StreamDoor.NO_PLAN_ROW, StreamDoor.plannerRow(PLANNER_TALK_ONLY_NOTE, refused = false, brokeOff = false, isProse = prose))
        assertEquals(StreamDoor.NO_PLAN_ROW, StreamDoor.plannerRow("I'm sorry, but I can't help with that.", refused = false, brokeOff = false, isProse = prose))
        assertEquals("No plan could be made for that: planning it failed.", StreamDoor.plannerRow(PLANNER_NO_PLAN_NOTE, refused = false, brokeOff = false, isProse = prose))
        assertEquals("No plan could be made for that: the planner's answer could not be read as a plan.", StreamDoor.plannerRow(PLANNER_UNREADABLE_NOTE, refused = false, brokeOff = false, isProse = prose))
        assertEquals(StreamDoor.ROUTE_REFUSED_ROW, StreamDoor.plannerRow(null, refused = true, brokeOff = false, isProse = prose))
        assertEquals(StreamDoor.PLAN_BROKE_OFF_ROW, StreamDoor.plannerRow(null, refused = false, brokeOff = true, isProse = prose))
    }

    // ── Where the loop calls the door: the order in its own code, which no JVM test can run without the whole app. ──

    private val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()

    private fun body(signature: String): String {
        val start = loop.indexOf(signature)
        assertTrue("no $signature", start >= 0)
        val open = loop.indexOf('{', start)
        var depth = 0
        for (i in open until loop.length) {
            if (loop[i] == '{') depth++
            if (loop[i] == '}') depth--
            if (depth == 0) return loop.substring(open, i + 1)
        }
        error("unclosed $signature")
    }

    @Test
    fun `the loop goes through the door before anything of the old turn can turn his words away, stop her voice or cut off what he started`() {
        val heard = body("fun talkHeard(")
        // Talk only (his voice not enrolled, or the phone locked) goes on marked as that.
        assertTrue(heard.contains("val unsure = if (aloud.enrolled) com.opendroid.ai.core.mind.HeardChunk.Unsure.LOCKED else com.opendroid.ai.core.mind.HeardChunk.Unsure.NOT_ENROLLED"))
        assertTrue(heard.indexOf("heardIntoStream(text, unsure = unsure)") in 0 until heard.indexOf("return false"))
        assertTrue(heard.indexOf("heardIntoStream(text, unsure = unsure)") < heard.indexOf("onStopSpeakingCallback"))
        val other = body("fun anotherVoiceSaid(")
        assertTrue(other.indexOf("otherVoiceIntoStream(text)") in 0 until other.indexOf("return false"))
        assertTrue(loop.contains("): Boolean = door.heard(text, nowMillis, unsure)"))
        assertTrue(loop.contains("private fun otherVoiceIntoStream(text: String, nowMillis: Long = System.currentTimeMillis()): Boolean = door.otherVoice(text, nowMillis)"))
        // His proven voice that came the ears' old way is hers the same way; only a command goes on to the phone.
        val any = body("fun processHeard(")
        val into = any.indexOf("if (heardIntoStream(query)) {\n            commandHeard(query, aloud, context)\n            return\n        }")
        assertTrue(into in 0 until any.indexOf("submitQuery("))
        val command = body("fun commandHeard(")
        assertTrue(command.indexOf("if (!door.spokenCommand(") in 0 until command.indexOf("submitQuery("))
        // Talk he types goes into her stream first.
        val submit = body("private fun submitQuery(")
        val toStream = submit.indexOf("messageIntoStream(query, context, explicitSessionId)")
        assertTrue(toStream > 0)
        assertTrue(toStream < submit.indexOf("onStopSpeakingCallback?.invoke()"))
        assertTrue(toStream < submit.indexOf("cutOffTaskInFlight("))
        val into2 = body("private fun messageIntoStream(")
        assertTrue(into2.contains("door.typedTalk("))
        assertTrue(into2.indexOf("memoryManager.storeMessage(row, sessionId)") < into2.indexOf("replyOldWay = { row -> queryMutex.withLock { processQueryLocked(row, query, context, sessionId) } }"))
        // A command of hers is started through the door, with what her mind handed on.
        val hers = body("suspend fun personaStreamCommand(")
        assertTrue(hers.contains("door.herCommand("))
        assertTrue(hers.contains("heardUnsure = heardUnsure,"))
        assertTrue(hers.contains("startCheckInAction(command, context, sessionId, outside, inOwnTime = own, ended = ended, starter = com.opendroid.ai.core.record.Starter.HER_BEAT,"))
        // ...with what was said aloud near the phone, for his lock screen (PersonaActions.decideStart).
        assertTrue(hers.contains("heardAloud = door.outsideFor(nowMillis, heardUnsure).joinToString(\"\\n\"))"))
    }

    @Test
    fun `a reply of hers outside her stream that is stopped, breaks off or is kept to herself is told to her stream with what of it stands in the chat`() {
        val reply = body("private suspend fun executeSimpleQuery(")
        // Stopped partway (his Stop, a new message of his): what stands in the chat under her name is told, once it is stored.
        val stopped = reply.substringAfter("} catch (streamError: CancellationException) {").substringBefore("throw streamError")
        assertTrue(stopped.indexOf("com.opendroid.ai.core.persona.PersonaPrompts.replyBadge(sawScreen, stopped = true)") in 0 until
            stopped.indexOf("if (personaOn) persona.turn.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.HerTurn.stoppedReplyLine(shownText))"))
        // Broken off: the same, as broken off.
        val broken = reply.substringAfter("} catch (streamError: LLMException) {").substringBefore("publishChatError(")
        assertTrue(broken.contains("if (personaOn) persona.turn.tell(System.currentTimeMillis(), com.opendroid.ai.core.persona.HerTurn.brokenReplyLine(shownText))"))
        // Kept to herself, or let pass: she is told so.
        val kept = reply.substringAfter("if (personaOn && !onlyCommand && com.opendroid.ai.core.persona.PersonaPrompts.letsItPass(saidText) &&").substringBefore("return null")
        assertTrue(kept.contains("if (heard?.keptThoughts == true) com.opendroid.ai.core.persona.HerTurn.KEPT_REPLY else com.opendroid.ai.core.persona.HerTurn.LET_PASS_REPLY"))
        // The words she is told, with what stood in the chat.
        assertEquals(
            "you told him, in a line of yours outside your stream (about his message there, stopped partway): \"so the top one is\"",
            com.opendroid.ai.core.persona.HerTurn.stoppedReplyLine("so the top one is")
        )
        assertEquals(
            "you told him, in a line of yours outside your stream (about his message there, which broke off partway): \"so the top one is\"",
            com.opendroid.ai.core.persona.HerTurn.brokenReplyLine("so the top one is")
        )
        // And every message of his goes through the door before it is routed: what reaches her asks her turn back there.
        assertTrue(loop.contains("asksTurnBack = { persona.turn.startle(it) }"))
        val submit = body("private fun submitQuery(")
        assertTrue(submit.indexOf("val streamRoute = toStream(") in 0 until submit.indexOf("messageIntoStream(query, context, explicitSessionId)"))
    }

    @Test
    fun `while her mind runs no call of hers is made outside her stream - his picture, his screen, a talk-only plan, a planner failure, a refused route and her declined words`() {
        val reply = body("private suspend fun executeSimpleQuery(")
        // Before anything of a reply is built: her turn, her prompt or her model.
        val guard = reply.indexOf("if (personaOn && besideHerStream(userMsg, sessionId, chatConfig, plannerNote, plannerRefused, planBrokeOff, seen)) {")
        assertTrue(guard >= 0)
        assertTrue(guard < reply.indexOf("suspend fun inHerTurn(): (suspend () -> Unit)? {"))
        assertTrue(guard < reply.indexOf("persona.chatProvider(chatConfig)"))
        assertTrue(reply.substring(guard).substringBefore("}").contains("_agentState.value = AgentState.Idle\n                return"))
        val beside = body("private suspend fun besideHerStream(")
        assertTrue(beside.indexOf("if (!mind.live) return false") in 0 until beside.indexOf("saveAppRow("))
        assertTrue(beside.contains("StreamDoor.plannerRow(plannerNote, plannerRefused, planBrokeOff)"))
        assertTrue(beside.contains("saveAppRow(row, sessionId, com.opendroid.ai.core.persona.PersonaPrompts.appRowBadge(withWords && planRowStaysPrivate(config)))"))
        assertTrue(beside.contains("door.seen(lines, pictures, typed, now)"))
        // His picture and his screen get the same age check as a reply's, worded for her stream.
        val stream = body("private suspend fun streamSight(")
        assertTrue(stream.contains("pictureSight(userMsg, config)"))
        assertTrue(body("private suspend fun sightForReply(").contains("pictureSight(userMsg, config)"))
        // She declined the words: the phone's row stands, and she is not asked again, on either path.
        val plan = body("private suspend fun generatePlan(")
        val declined = plan.substringAfter("if (validated == null) {").substringBefore("}")
        assertFalse(declined, declined.contains("executeSimpleQuery("))
        assertTrue(declined.contains("_agentState.value = AgentState.Idle"))
        // No notebook pass is started beside her stream by a reply outside it.
        assertTrue(reply.contains("if (!mind.live) persona.onReply()"))
        assertFalse(Regex("""(?m)^\s*persona\.onReply\(\)""").containsMatchIn(reply))
        // Her call shows nothing of what the phone was at before it. A message of his is still asked of her while she sleeps.
        assertFalse(reply.contains("persona.sleepsThroughNow()"))
        val call = reply.indexOf("if (personaOn) _agentState.value = AgentState.Thinking(PhoneWork.REPLY_OLD_WAY)")
        assertTrue(call >= 0)
        assertTrue(call < reply.indexOf("persona.chatProvider(chatConfig)"))
        assertEquals("", PhoneSignals.statusLine(AgentState.Thinking(PhoneWork.REPLY_OLD_WAY), runningElsewhere = false))
        assertFalse(PhoneSignals.running(AgentState.Thinking(PhoneWork.REPLY_OLD_WAY), hers = true))
        assertTrue(PhoneSignals.statusLine(AgentState.Thinking(PhoneWork.LOOKING), runningElsewhere = false).isNotEmpty())
        // The door's old line that his screen is not shown in her stream is gone.
        assertFalse(File("src/main/java/com/opendroid/ai/core/agent/StreamDoor.kt").readText().contains("SCREEN_NOT_IN_STREAM"))
    }

    @Test
    fun `her stream is told what the phone did and what she said outside it, and no moment of a second stream is had`() {
        // Every row of the app's own about what the phone did, whoever started it.
        assertTrue(body("private suspend fun saveAppRow(").contains("tellStreamOfAppRow(assistantMsg)"))
        val told = body("private suspend fun tellStreamOfAppRow(")
        assertTrue(told.contains("holdBackPrivateResults = heldBack"))
        assertTrue(told.indexOf("mind.tell(") < told.indexOf("mind.offer(com.opendroid.ai.core.mind.PhoneEvent("))
        // A reply of hers the phone asked her model for is told while her turn is still held for it
        // ([com.opendroid.ai.core.persona.HerTurn]), so that it is in front of her at her very next beat. What the phone
        // did is its own row (above): no line of hers about it is asked for.
        assertFalse(loop.contains("about = \"what the phone did\""))
        assertTrue(loop.contains("if (personaOn) tellStreamOfHerLine(finalReplyMsg.text, about = com.opendroid.ai.core.persona.HerTurn.ABOUT_HIS_MESSAGE)"))
        val reply = body("private suspend fun executeSimpleQuery(")
        assertTrue(reply.indexOf("tellStreamOfHerLine(finalReplyMsg.text") in 0 until reply.indexOf("val afterHerTurn = if (personaOn) persona.turn.take("))
        assertTrue(body("private fun tellStreamOfHerLine(").contains("persona.turn.tell(nowMillis, com.opendroid.ai.core.persona.HerTurn.saidLine(text, about))"))
        assertTrue(loop.contains("door.tellOfCommand(query, spoken, nowMillis) { persona.isAsleepNow() }"))
        // The old way has her turn BEFORE it looks whether her mind runs, and keeps it until what she wrote is put away:
        // a reply looks again once her turn is hers, and hands plain talk of his to her stream if her mind runs after all.
        val first = reply.indexOf("suspend fun inHerTurn(): (suspend () -> Unit)? {")
        val again = reply.indexOf("door.routeOf(userMsg.text, sessionId, answering = false, special = false, toHer = userMsg.id in saidToHerIds) == StreamDoor.Route.TALK")
        assertTrue(first in 0 until again)
        assertTrue(again < reply.indexOf("door.talkAfterAll("))
        assertTrue(reply.indexOf("door.talkAfterAll(") < reply.indexOf("persona.chatProvider(chatConfig)"))
        assertTrue(reply.contains("val afterHerTurn = if (personaOn) persona.turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.REPLY) { inHerTurn() } else inHerTurn()"))
        // Her turn ends once her words are stored: a command line of hers and a look run after it is given back.
        val putAway = reply.indexOf("conversationRepository.insertMessage(sessionId, finalReplyMsg)")
        val handedBack = reply.indexOf("// What she said is put away: her turn ends here.")
        assertTrue(putAway in 0 until handedBack)
        assertTrue(handedBack < reply.indexOf("runPersonaAction("))
        assertTrue(handedBack < reply.indexOf("lookForHim(lookAt, userMsg, sessionId, context)"))
        assertTrue(reply.indexOf("runPersonaAction(") < reply.indexOf("afterHerTurn?.invoke()"))
        // Her reply's call itself is what his words may cut after its while; cut, what she had written stays as a stopped reply and she is told.
        assertTrue(reply.contains("persona.turn.thinking {\n                stream.collect { chunk ->"))
        assertTrue(reply.contains("\"what you were writing him outside your stream\", cut.why,"))
        // His voice heard while her mind runs moves no moment of a second stream.
        assertTrue(body("suspend fun personaHeardHim(").contains("if (mind.live) return"))
        val ownTime = body("suspend fun personaOwnTime(")
        assertTrue(ownTime.indexOf("if (mind.live) return null") in 0 until ownTime.indexOf("persona.ownMoment("))
        // ...and that look is made only once her turn is taken for the moment, which keeps it until her line and her command lines are put away.
        val oldWay = ownTime.indexOf("suspend fun theOldWay(): String? {")
        assertTrue(oldWay in 0 until ownTime.indexOf("if (mind.live) return null"))
        assertEquals(1, Regex("""mind\.live""").findAll(ownTime).count())
        val taken = ownTime.indexOf("persona.turn.take(com.opendroid.ai.core.persona.HerTurn.Holder.MOMENT) { theOldWay() }")
        assertTrue(taken > ownTime.indexOf("savePersonaCommandNotRun(command, notStarted, sessionId)"))
        assertTrue(ownTime.indexOf("conversationRepository.insertMessage(sessionId, message)") in oldWay until taken)
    }
}
