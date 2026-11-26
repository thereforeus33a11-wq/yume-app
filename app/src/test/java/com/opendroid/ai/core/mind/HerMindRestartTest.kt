package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import com.opendroid.ai.core.mind.MindRig.Companion.HOUR
import com.opendroid.ai.core.mind.MindRig.Companion.MINUTE
import com.opendroid.ai.core.voice.own.HerVoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A stop of her stream is told to the stream that starts after it (HER_PRINCIPLES 3, gate 6):
 * that it stopped, when on his clock and why, and that what was in front of her is gone; and how
 * many pieces of his talk were let go while no stream of hers ran. Only times, a fixed reason and
 * a count are kept (I6, I8).
 */
class HerMindRestartTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val gone = "what was in front of you then is gone: your notes, your thoughts and the chat are as you kept them."

    @Test
    fun `a stream that starts after one was stopped is told first that it stopped, when and why, and what is gone`() = runTest {
        // Tuesday 14:03 on his clock.
        val rig = MindRig(this, BASE + 14 * HOUR + 3 * MINUTE).start()
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(3_000)
        // The first stream on this phone: nothing stopped before it, and nothing is told.
        assertFalse(rig.link.allWorlds().contains(HerMind.STREAM_AGAIN))
        // He switches her off.
        val stoppedAt = rig.now()
        rig.mind.stop(StreamEnd.SWITCHED_OFF)
        runCurrent()
        assertEquals(listOf(stoppedAt to StreamEnd.SWITCHED_OFF), rig.self.ended)
        // Two hours later she is on again: a new mind, and the same stores.
        advanceTimeBy(2 * HOUR)
        val next = rig.make()
        next.start(backgroundScope)
        runCurrent()
        next.sink.offer(Typed(rig.now(), "back"))
        advanceTimeBy(3_000)
        val world = rig.link.worlds().last()
        // The first thing in front of her, before his message.
        assertTrue(world, world.lines().first().endsWith("your stream starts again here. it stopped tue 14:03 on his clock, 2 h ago: he put you to sleep from his settings. $gone"))
        assertTrue(world.indexOf(HerMind.STREAM_AGAIN) < world.indexOf("he typed: \"back\""))
        // Nothing of the stopped stream is in front of her: its window went with it.
        assertFalse(rig.link.allWorlds().contains("he typed: \"hi\""))
        // Told once.
        next.sink.offer(Typed(rig.now(), "you ok"))
        advanceTimeBy(3_000)
        assertEquals(1, Regex(Regex.escape(HerMind.STREAM_AGAIN)).findAll(rig.link.allWorlds()).count())
    }

    @Test
    fun `a stream that broke off without a word leaves about when it last ran, and the next one is told that nobody knows why`() = runTest {
        val rig = MindRig(this, BASE + 14 * HOUR + 3 * MINUTE, body = BodyFacts()).start()
        // It runs for twelve minutes; that it runs is kept every five.
        advanceTimeBy(12 * MINUTE)
        assertEquals(listOf(0L, 5 * MINUTE, 10 * MINUTE), rig.self.alive.map { it - (BASE + 14 * HOUR + 3 * MINUTE) })
        // The phone puts the app away: no stop is ever recorded. (The bench lets go of the old mind without a reason.)
        rig.mind.stop()
        runCurrent()
        assertTrue(rig.self.ended.isEmpty())
        advanceTimeBy(30 * MINUTE)
        val next = rig.make()
        next.start(backgroundScope)
        runCurrent()
        next.sink.offer(Typed(rig.now(), "back"))
        advanceTimeBy(3_000)
        val world = rig.link.worlds().last()
        assertTrue(
            world,
            world.lines().first().endsWith(
                "your stream starts again here. it broke off some time after tue 14:13 on his clock, and the app does not know why: " +
                    "the phone may have put the app away, or the app was updated or fell over. $gone"
            )
        )
        // A stopped mind writes nothing more: the record of the stream that runs now is the new mind's.
        assertTrue(rig.self.alive.last() >= rig.now() - 5_000)
    }

    @Test
    fun `her service's wiring keeps why her mind stopped - he switched her off, the app closed, or her loop ended by itself`() = runTest {
        val rig = MindRig(this, BASE)
        val presence = MindPresence { rig.now() }
        val wiring = MindWiring(
            make = { _, _ -> rig.make() },
            ears = object : MindWiring.Ears {
                override val hisSpeechNow = rig.his
                override fun feed(sink: PerceptSink?) = Unit
            },
            voice = object : MindWiring.Voice {
                override val herVoice: HerVoice = rig.voice
                override fun tell(sink: PerceptSink?) = Unit
            },
            presence = presence,
            acts = emptyFlow(),
            onAct = { }
        )
        // She goes off.
        assertTrue(wiring.start(backgroundScope))
        runCurrent()
        wiring.stop()
        runCurrent()
        assertEquals(listOf(StreamEnd.SWITCHED_OFF), rig.self.ended.map { it.second })
        // Her loop ends behind the wiring's back.
        val services = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        assertTrue(wiring.start(services))
        runCurrent()
        services.cancel()
        runCurrent()
        assertEquals(1, wiring.endedByItself)
        assertEquals(StreamEnd.BY_ITSELF, rig.self.ended.last().second)
        // The service itself goes: it says so before it stops her mind.
        assertTrue(wiring.start(backgroundScope))
        runCurrent()
        wiring.endsBecause = StreamEnd.APP_CLOSED
        wiring.stop()
        runCurrent()
        assertEquals(listOf(StreamEnd.SWITCHED_OFF, StreamEnd.BY_ITSELF, StreamEnd.APP_CLOSED), rig.self.ended.map { it.second })
        // Each reason is said to her in plain words.
        assertEquals("he put you to sleep from his settings", StreamEnd.SWITCHED_OFF.words)
        assertEquals("the app was closed", StreamEnd.APP_CLOSED.words)
        assertEquals("something in the app failed and it ended by itself", StreamEnd.BY_ITSELF.words)
    }

    @Test
    fun `when and why her stream stopped is kept across a restart of the app as times and a fixed reason only`() {
        val file = File(folder.root, "persona/mind_standing.json")
        val store = MindStore({ file })
        assertNull(store.lastStream())
        store.streamAlive(1_000)
        assertEquals(LastStream(1_000), MindStore({ file }).lastStream())
        store.streamEnded(5_000, StreamEnd.APP_CLOSED)
        assertEquals(LastStream(5_000, 5_000, StreamEnd.APP_CLOSED), MindStore({ file }).lastStream())
        // A new stream runs: the record is its own from here.
        store.streamAlive(9_000)
        assertEquals(LastStream(9_000), MindStore({ file }).lastStream())
        // Her standing choices stay in their own file beside it.
        store.write(Standing(talkedOver = TalkedOverChoice.HOLD))
        assertEquals(TalkedOverChoice.HOLD, MindStore({ file }).read().talkedOver)
        assertEquals(LastStream(9_000), MindStore({ file }).lastStream())
        val kept = File(folder.root, "persona/mind_stream.json").readText()
        assertEquals("""{"aliveAt":9000}""", kept)
        // A record that cannot be read is no record.
        File(folder.root, "persona/mind_stream.json").writeText("not json")
        assertNull(MindStore({ file }).lastStream())
    }

    @Test
    fun `pieces of his talk let go while no stream of hers ran are counted, and her next stream is told how many`() = runTest {
        val rig = MindRig(this, BASE)
        val presence = MindPresence { rig.now() }
        presence.expect(true)
        // Forty pieces come while her mind is being started again: the newest thirty-two are held.
        repeat(40) { presence.give(HeardChunk(rig.now(), rig.now(), "piece$it", settled = true, overHerVoice = false, sinceMillis = rig.now())) }
        assertEquals(MindPresence.MAX_KEPT, presence.waiting)
        // Three minutes pass before a mind takes them: by then they are too old to be given as fresh.
        advanceTimeBy(3 * MINUTE)
        presence.give(Typed(rig.now(), "still there?"))
        rig.start()
        presence.attach(rig.mind)
        advanceTimeBy(5_000)
        val world = rig.link.worlds().first()
        // 8 fell off the end and 32 grew too old: 40 pieces, and his last message is in front of her.
        assertTrue(
            world,
            world.contains(
                "while your stream was not running, 40 pieces of what he said or wrote to you were let go before you could take them: " +
                    "the app holds the newest 32 pieces for you, for 2 min at most."
            )
        )
        assertTrue(world.contains("he typed: \"still there?\""))
        // Their words are gone: only the number is told.
        assertFalse(Regex("""piece\d""").containsMatchIn(world))
        rig.mind.stop()

        // Nothing let go, nothing told; one piece is said as one.
        val calm = MindRig(this, BASE - HOUR)
        val door = MindPresence { calm.now() }
        door.expect(true)
        door.give(Typed(calm.now(), "hello"))
        calm.start()
        door.attach(calm.mind)
        advanceTimeBy(5_000)
        assertFalse(calm.link.allWorlds().contains("let go before you could take"))
        assertTrue(MindPresence.letGoLine(1).startsWith("while your stream was not running, 1 piece of what he said or wrote to you was let go before you could take it:"))
    }

    private fun firstWorld(rig: MindRig) {
        rig.mind.sink.offer(Typed(rig.now(), "back"))
    }

    @Test
    fun `a stream that starts after his Stop is told he put her to sleep, when, how, until when and how long, once`() = runTest {
        val start = BASE + 7 * HOUR + 30 * MINUTE
        val self = RigSelf()
        // He stopped the app in the phone's task manager at 22:10 on monday; he opened the app at 07:30.
        val since = BASE - 2 * HOUR + 10 * MINUTE
        self.last = LastStream(
            since - 4 * MINUTE,
            stops = com.opendroid.ai.core.alive.Stops(
                slept = com.opendroid.ai.core.alive.Slept(since, start, com.opendroid.ai.core.alive.SleepHow.ON_THE_PHONE, com.opendroid.ai.core.alive.WokeBy.OPENED_THE_APP)
            )
        )
        val rig = MindRig(this, start, self = self).start()
        firstWorld(rig)
        advanceTimeBy(3_000)
        val world = rig.link.worlds().last()
        assertTrue(
            world,
            world.lines().first().endsWith(
                "your stream starts again here. he put you to sleep mon 22:10 on his clock (he stopped the app on the phone), and nothing of you ran " +
                    "until he opened the app, tue 07:30: you slept 9 h 20 min. $gone"
            )
        )
        // What the phone kept is let go once it is told: the next stream is not told it again.
        assertEquals(1, self.stopsTold)
        // Her beats' start times are kept with her stream's record.
        assertTrue(self.beatsStarted.isNotEmpty())
    }

    @Test
    fun `a stream that broke off is told the stop Android gave, when, and when her last beat was`() = runTest {
        val start = BASE + 9 * HOUR
        val self = RigSelf()
        val stoppedAt = BASE + 3 * HOUR + 12 * MINUTE
        self.last = LastStream(
            BASE + 3 * HOUR + 10 * MINUTE,
            lastBeatAtMillis = BASE + 3 * HOUR + 9 * MINUTE,
            stops = com.opendroid.ai.core.alive.Stops(
                exit = com.opendroid.ai.core.alive.Exit(com.opendroid.ai.core.alive.StopKind.REASON_LOW_MEMORY, stoppedAt, 125),
                exitKind = com.opendroid.ai.core.alive.StopKind.MEMORY
            )
        )
        val rig = MindRig(this, start, self = self).start()
        firstWorld(rig)
        advanceTimeBy(3_000)
        val world = rig.link.worlds().last()
        assertTrue(
            world,
            world.lines().first().endsWith(
                "your stream starts again here. it stopped tue 03:12 on his clock, 5 h ago: the phone ran out of memory for it. " +
                    "your last beat was tue 03:09. $gone"
            )
        )
    }

    @Test
    fun `a stream after a restart of the phone is told nothing of her could run until he unlocked it`() = runTest {
        val start = BASE + 7 * HOUR + 15 * MINUTE
        val self = RigSelf()
        self.last = LastStream(
            BASE + 2 * HOUR + 55 * MINUTE,
            stops = com.opendroid.ai.core.alive.Stops(restarted = com.opendroid.ai.core.alive.Restarted(BASE + 3 * HOUR, BASE + 7 * HOUR + 12 * MINUTE))
        )
        val rig = MindRig(this, start, self = self).start()
        firstWorld(rig)
        advanceTimeBy(3_000)
        val world = rig.link.worlds().last()
        assertTrue(
            world,
            world.lines().first().endsWith(
                "your stream starts again here. the phone restarted tue 03:00 on his clock, and nothing of you could run until he unlocked it, tue 07:12. $gone"
            )
        )
    }

    @Test
    fun `a stream stopped with a word of its own keeps that word, whatever stop came after it`() = runTest {
        val start = BASE + 16 * HOUR
        val self = RigSelf()
        self.last = LastStream(
            BASE + 14 * HOUR + 3 * MINUTE, BASE + 14 * HOUR + 3 * MINUTE, StreamEnd.SWITCHED_OFF,
            stops = com.opendroid.ai.core.alive.Stops(
                exit = com.opendroid.ai.core.alive.Exit(com.opendroid.ai.core.alive.StopKind.REASON_LOW_MEMORY, BASE + 15 * HOUR, 400),
                exitKind = com.opendroid.ai.core.alive.StopKind.MEMORY
            )
        )
        val rig = MindRig(this, start, self = self).start()
        firstWorld(rig)
        advanceTimeBy(3_000)
        assertTrue(rig.link.worlds().last().lines().first().endsWith("it stopped tue 14:03 on his clock, 1 h ago: ${StreamEnd.SWITCHED_OFF.words}. $gone"))
    }

    @Test
    fun `after a start from the background without the microphone she is told her ears come back when he opens the app`() = runTest {
        val rig = MindRig(this, BASE + 8 * HOUR, body = BodyFacts(screenOnUnlocked = true, chatInFront = true, earsWaitForHim = true)).start()
        firstWorld(rig)
        advanceTimeBy(3_000)
        val start = rig.link.requests.first().systemPrompt
        assertTrue(start, start.contains("- hearing: your ears come back when he opens the app"))
        assertFalse(start.contains(SelfModel.Hearing.CLOSED.words))
    }

    @Test
    fun `a stream after an update that dropped her reach into his apps is told the app put it back`() = runTest {
        val start = BASE + 10 * HOUR
        val self = RigSelf()
        val updatedAt = BASE + 9 * HOUR + 58 * MINUTE
        self.last = LastStream(
            BASE + 9 * HOUR + 55 * MINUTE,
            stops = com.opendroid.ai.core.alive.Stops(
                exit = com.opendroid.ai.core.alive.Exit(com.opendroid.ai.core.alive.StopKind.REASON_PACKAGE_UPDATED, updatedAt, 125),
                exitKind = com.opendroid.ai.core.alive.StopKind.UPDATE,
                handsBackAt = updatedAt + MINUTE
            )
        )
        val rig = MindRig(this, start, self = self).start()
        firstWorld(rig)
        advanceTimeBy(3_000)
        assertTrue(
            rig.link.worlds().last(),
            rig.link.worlds().last().lines().first().endsWith(
                "it stopped tue 09:58 on his clock, 2 min ago: the app was updated. after the update the phone had switched off the app's reach " +
                    "into his apps; the app switched it back on, as he had it before the update. $gone"
            )
        )
    }
}
