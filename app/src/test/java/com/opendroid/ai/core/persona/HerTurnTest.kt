package com.opendroid.ai.core.persona

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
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

/**
 * Her one turn (HER_PRINCIPLES gate 7, "only one of her"): one lock for every call of her model
 * that thinks, speaks or decides as her, on a fake clock. What stands here: only one has it at a
 * time, it comes back however its holder ends, his words cut a holder's call at once or after the
 * while it is given and never what it puts away, and her stream is told.
 */
class HerTurnTest {

    private fun TestScope.turn() = HerTurn { testScheduler.currentTime }

    @Test
    fun `only one call of hers has her turn, and the next begins when it has ended`() = runTest {
        val turn = turn()
        val log = ArrayList<String>()
        launch {
            turn.take(HerTurn.Holder.WORDS) {
                log += "words begin ${testScheduler.currentTime}"
                delay(3_000)
                log += "words end ${testScheduler.currentTime}"
            }
        }
        launch {
            delay(100)
            turn.take(HerTurn.Holder.PICTURE) { log += "result begins ${testScheduler.currentTime}" }
        }
        advanceTimeBy(10_000)
        assertEquals(listOf("words begin 0", "words end 3000", "result begins 3000"), log)
        assertNull(turn.held)
    }

    @Test
    fun `no beat takes her turn while another call of hers has it, and a call of hers waits for a beat`() = runTest {
        val turn = turn()
        // A beat is in flight: her notebook pass waits.
        val beat = turn.tryBeat()
        assertNotNull(beat)
        var passBegan = -1L
        launch { turn.take(HerTurn.Holder.OUTING_STEP) { passBegan = testScheduler.currentTime; delay(2_000) } }
        advanceTimeBy(5_000)
        assertEquals(-1L, passBegan)
        assertEquals(HerTurn.Holder.BEAT, turn.held?.holder)
        turn.release(beat!!)
        runCurrent()
        assertEquals(5_000L, passBegan)
        // The step is in flight: no beat starts.
        assertNull(turn.tryBeat())
        assertEquals(HerTurn.Holder.OUTING_STEP, turn.held?.holder)
        advanceTimeBy(2_000)
        runCurrent()
        val next = turn.tryBeat()
        assertNotNull(next)
        // Given back twice is given back once: the lock is not opened under a later holder.
        turn.release(next!!)
        turn.release(next)
        val later = turn.tryBeat()
        assertNotNull(later)
        turn.release(beat)
        assertNull(turn.tryBeat())
        turn.release(later!!)
    }

    @Test
    fun `her turn comes back when whoever asked is cancelled, and when the call fails`() = runTest {
        val turn = turn()
        val asked = launch { turn.take(HerTurn.Holder.REPLY) { turn.thinking { delay(60_000) } } }
        advanceTimeBy(1_000)
        assertNull(turn.tryBeat())
        asked.cancelAndJoin()
        val beat = turn.tryBeat()
        assertNotNull("a cancelled holder must give her turn back", beat)
        turn.release(beat!!)

        var failure: Throwable? = null
        launch {
            try {
                turn.take(HerTurn.Holder.WORDS) { turn.thinking { throw IllegalStateException("the call failed") } }
            } catch (e: IllegalStateException) {
                failure = e
            }
        }
        runCurrent()
        assertEquals("the call failed", failure?.message)
        assertNotNull("a failed holder must give her turn back", turn.tryBeat())
    }

    @Test
    fun `whoever asked being stopped is a stop, not a cut`() = runTest {
        val turn = turn()
        var cut = false
        var stopped = false
        val asked = launch {
            try {
                turn.take(HerTurn.Holder.REPLY) { turn.thinking { delay(60_000) } }
            } catch (e: HerTurn.Cut) {
                cut = true
            } catch (e: CancellationException) {
                stopped = true
                throw e
            }
        }
        advanceTimeBy(1_000)
        turn.startle(testScheduler.currentTime)
        asked.cancelAndJoin()
        assertTrue(stopped)
        assertFalse(cut)
    }

    @Test
    fun `his voice cuts nothing she is busy with of her own - her notebook pass's call ends by itself, and nothing she puts away is cut`() = runTest {
        val turn = turn()
        var cut: HerTurn.Cut? = null
        var endedAt = -1L
        launch {
            try {
                turn.take(HerTurn.Holder.NOTEBOOK_PASS) { turn.thinking { delay(30_000) } }
                endedAt = testScheduler.currentTime
            } catch (e: HerTurn.Cut) {
                cut = e
            }
        }
        advanceTimeBy(2_000)
        turn.startle(testScheduler.currentTime)
        runCurrent()
        // His voice came: nothing of hers is cut for it, and her beat (which takes his words) comes once her pass is done.
        assertNull(cut)
        assertNull(turn.tryBeat())
        advanceTimeBy(28_001)
        runCurrent()
        assertNull(cut)
        assertEquals(30_000L, endedAt)
        assertNotNull(turn.tryBeat()?.also(turn::release))

        // The call has come back and what she wrote is being put away: his voice does not cut that.
        advanceTimeBy(HerTurn.QUIET_MILLIS)
        var putAway = false
        var beatWhilePutAway: HerTurn.Hold? = null
        launch {
            turn.take(HerTurn.Holder.SLEEP_PASS) {
                turn.thinking { delay(1_000) }
                delay(500)
                putAway = true
            }
        }
        advanceTimeBy(1_100)
        turn.startle(testScheduler.currentTime)
        runCurrent()
        beatWhilePutAway = turn.tryBeat()
        advanceTimeBy(1_000)
        assertTrue(putAway)
        assertNull("no beat starts while what she wrote is put away", beatWhilePutAway)
        assertNotNull(turn.tryBeat())
    }

    @Test
    fun `her reply is given a while after his voice, and its call is cut when that has passed`() = runTest {
        val turn = turn()
        var cutAt = -1L
        var endedAt = -1L
        launch {
            try {
                turn.take(HerTurn.Holder.REPLY) { turn.thinking { delay(60_000) } }
            } catch (e: HerTurn.Cut) {
                cutAt = testScheduler.currentTime
            }
        }
        advanceTimeBy(5_000)
        turn.startle(testScheduler.currentTime)
        advanceTimeBy(HerTurn.Holder.REPLY.yieldsWithinMillis - 1)
        assertEquals(-1L, cutAt)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(5_000L + HerTurn.Holder.REPLY.yieldsWithinMillis, cutAt)

        // One that ends by itself inside its while is not cut.
        launch {
            turn.take(HerTurn.Holder.REPLY) {
                turn.thinking { delay(4_000) }
                endedAt = testScheduler.currentTime
            }
        }
        runCurrent()
        val began = testScheduler.currentTime
        turn.startle(began)
        advanceTimeBy(5_000)
        assertEquals(began + 4_000, endedAt)
    }

    @Test
    fun `a call that serves him is not cut by the words that asked for it, only by words that come while it runs`() = runTest {
        val turn = turn()
        advanceTimeBy(10_000)
        val asked = testScheduler.currentTime
        var cut: HerTurn.Cut? = null
        var ended = false
        advanceTimeBy(500)
        launch {
            try {
                turn.take(HerTurn.Holder.REPLY) { turn.thinking { delay(30_000) } }
                ended = true
            } catch (e: HerTurn.Cut) {
                cut = e
            }
        }
        runCurrent()
        // Her stream asks for her turn with the words he said before her reply began: the reply is his answer, and goes on.
        turn.startle(asked)
        advanceTimeBy(HerTurn.Holder.REPLY.yieldsWithinMillis + 5_000)
        assertNull(cut)
        advanceTimeBy(30_000)
        assertTrue(ended)

        // A step of her outing is her own: his words, from before it began or while it runs, cut nothing of it.
        val before = testScheduler.currentTime
        advanceTimeBy(500)
        var stepEnded = false
        launch {
            try {
                turn.take(HerTurn.Holder.OUTING_STEP) { turn.thinking { delay(30_000) } }
                stepEnded = true
            } catch (e: HerTurn.Cut) {
                cut = e
            }
        }
        runCurrent()
        turn.startle(before)
        turn.startle(testScheduler.currentTime)
        advanceTimeBy(30_001)
        runCurrent()
        assertNull(cut)
        assertTrue(stepEnded)
        // Every holder but a beat of her stream has a name for her, and those that serve him are the ones he asked for.
        assertTrue(HerTurn.Holder.entries.all { it.said.isNotBlank() && it.said == it.said.lowercase() })
        assertEquals(
            setOf(HerTurn.Holder.REPLY, HerTurn.Holder.WORDS, HerTurn.Holder.PICTURE),
            HerTurn.Holder.entries.filter { it.forHim }.toSet()
        )
    }

    @Test
    fun `a call that keeps her turn longer than its holder may is cut`() = runTest {
        val turn = turn()
        var cut: HerTurn.Cut? = null
        launch {
            try {
                turn.take(HerTurn.Holder.WORDS) { turn.thinking { delay(10 * 60_000) } }
            } catch (e: HerTurn.Cut) {
                cut = e
            }
        }
        advanceTimeBy(HerTurn.Holder.WORDS.maxMillis - 1)
        assertNull(cut)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(HerTurn.Why.TOO_LONG, cut?.why)
        assertNotNull(turn.tryBeat())
    }

    @Test
    fun `her notebook pass begins only once he has been quiet, and waits again when he speaks first`() = runTest {
        val turn = turn()
        advanceTimeBy(60_000)
        turn.startle(testScheduler.currentTime)
        var began = -1L
        launch { turn.take(HerTurn.Holder.NOTEBOOK_PASS) { began = testScheduler.currentTime } }
        advanceTimeBy(HerTurn.QUIET_MILLIS - 5_000)
        assertEquals(-1L, began)
        // He speaks again: the wait for his quiet starts again.
        turn.startle(testScheduler.currentTime)
        advanceTimeBy(HerTurn.QUIET_MILLIS - 1)
        assertEquals(-1L, began)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(60_000L + 2 * HerTurn.QUIET_MILLIS - 5_000, began)

        // A holder that does not wait for his quiet begins at once.
        turn.startle(testScheduler.currentTime)
        var wordsBegan = -1L
        launch { turn.take(HerTurn.Holder.WORDS) { wordsBegan = testScheduler.currentTime } }
        runCurrent()
        assertEquals(testScheduler.currentTime, wordsBegan)
    }

    @Test
    fun `a call of hers made inside another of hers runs in the turn that is already hers`() = runTest {
        val turn = turn()
        val log = ArrayList<String>()
        launch {
            turn.take(HerTurn.Holder.MOMENT) {
                log += "moment"
                turn.take(HerTurn.Holder.NOTEBOOK_PASS) { log += "notebook inside " + turn.held?.holder }
                turn.take(HerTurn.Holder.SLEEP_PASS) { turn.thinking { log += "sleep inside " + turn.held?.holder } }
            }
        }
        advanceTimeBy(1_000)
        assertEquals(listOf("moment", "notebook inside MOMENT", "sleep inside MOMENT"), log)
        assertNull(turn.held)
    }

    @Test
    fun `work a holder starts and waits for runs in its turn, and not once that turn was given back`() = runTest {
        val turn = turn()
        val log = ArrayList<String>()
        var late: kotlinx.coroutines.Job? = null
        launch {
            turn.take(HerTurn.Holder.MOMENT) {
                // As her sleep does with her notebook pass: started beside, with her turn handed on, and waited for.
                val here = turn.here()
                launch(here) { turn.take(HerTurn.Holder.NOTEBOOK_PASS) { log += "pass in " + turn.held?.holder } }.join()
                // One that outlives the turn it was handed has no turn: it waits for her turn like any other.
                late = backgroundScope.launch(here) {
                    delay(5_000)
                    turn.take(HerTurn.Holder.WORDS) { log += "late in " + turn.held?.holder }
                }
            }
        }
        runCurrent()
        assertEquals(listOf("pass in MOMENT"), log)
        assertNull(turn.held)
        val beat = turn.tryBeat()!!
        advanceTimeBy(6_000)
        assertEquals(listOf("pass in MOMENT"), log)
        turn.release(beat)
        runCurrent()
        assertEquals(listOf("pass in MOMENT", "late in WORDS"), log)
        late?.cancel()
        assertEquals(kotlin.coroutines.EmptyCoroutineContext, turn.here())
    }

    @Test
    fun `a call that can wait only so long for her turn is given up when it does not come free`() = runTest {
        val turn = turn()
        val beat = turn.tryBeat()!!
        var cut: HerTurn.Cut? = null
        var ran = false
        launch {
            try {
                turn.take(HerTurn.Holder.PICTURE, waitMillis = 4_000) { ran = true }
            } catch (e: HerTurn.Cut) {
                cut = e
            }
        }
        advanceTimeBy(3_999)
        assertNull(cut)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(HerTurn.Why.NOT_FREE, cut?.why)
        assertFalse(ran)
        // It left nothing behind: the beat still has her turn, and gives it back as ever.
        assertEquals(HerTurn.Holder.BEAT, turn.held?.holder)
        turn.release(beat)
        assertNotNull(turn.tryBeat())
    }

    @Test
    fun `her stream is told of what ran outside it, in order, and not of what waited too long`() = runTest {
        val turn = turn()
        turn.tell(0, "your notebook pass was cut short: it took too long. nothing of it was written, and what it would have read stays for your next pass.")
        turn.tell(10, "   ")
        advanceTimeBy(1_000)
        turn.tell(1_000, "you told him, in a line of yours outside your stream (what the phone did): \"alarm's set\"")
        assertEquals(
            listOf(
                0L to "your notebook pass was cut short: it took too long. nothing of it was written, and what it would have read stays for your next pass.",
                1_000L to "you told him, in a line of yours outside your stream (what the phone did): \"alarm's set\""
            ),
            turn.drain().map { it.atMillis to it.line }
        )
        assertEquals(emptyList<HerTurn.Told>(), turn.drain())
        // Never her words in a log by way of toString (I8).
        assertEquals("Told(chars=3)", HerTurn.Told(0, "abc").toString())

        turn.tell(testScheduler.currentTime, "old")
        advanceTimeBy(HerTurn.TOLD_KEEP_MILLIS + 1)
        turn.tell(testScheduler.currentTime, "new")
        assertEquals(listOf("new"), turn.drain().map { it.line })
        repeat(HerTurn.MAX_TOLD + 5) { turn.tell(testScheduler.currentTime, "line $it") }
        assertEquals(HerTurn.MAX_TOLD, turn.drain().size)
    }

    @Test
    fun `she is told when she goes out and when she is back, and an outing that no longer runs does not hold her stream`() = runTest {
        val turn = turn()
        var running = true
        var changes = 0
        val watching = launch { turn.changes.collect { changes++ } }
        runCurrent()
        turn.goOut("read about tide pools", testScheduler.currentTime) { running }
        runCurrent()
        assertEquals("read about tide pools", turn.outNow()?.words)
        assertEquals(1, changes)
        advanceTimeBy(18 * 60_000)
        turn.back(testScheduler.currentTime)
        runCurrent()
        assertNull(turn.outNow())
        assertEquals(2, changes)
        assertEquals(
            listOf(
                "you went out on your own (go: read about tide pools): your stream goes on meanwhile, and the steps of your outing take turns with the rest of your beats, one at a time. what reaches you from him or the phone reaches you out there too, and your outing goes on unless you end it.",
                "you are back from your outing after 18 min (go: read about tide pools). what you thought out there is kept among your thoughts."
            ),
            turn.drain().map { it.line }
        )
        // Back twice is back once.
        turn.back(testScheduler.currentTime)
        assertEquals(emptyList<HerTurn.Told>(), turn.drain())

        // An outing whose end was never told (its host went away) counts as over when her mind next looks.
        turn.goOut("news", testScheduler.currentTime) { running }
        advanceTimeBy(20_000)
        running = false
        assertNull(turn.outNow())
        assertEquals(
            "you are back from your outing after under a minute (go: news). what you thought out there is kept among your thoughts.",
            turn.drain().last().line
        )
        watching.cancel()
    }

    @Test
    fun `what the app says to her about her turn is plain, lower case, and never calls her a thing`() {
        val lines = listOf(
            HerTurn.wentOutLine("read \"the sea\"\n=== heading ==="),
            HerTurn.backLine("news", 5 * 60_000),
            HerTurn.cutLine("your notebook pass", HerTurn.Why.HE_SPOKE, "nothing of it was written, and it is tried again."),
            HerTurn.cutLine("your reply to him", HerTurn.Why.TOO_LONG, "what you had written of it is in the chat."),
            HerTurn.cutLine("your line about what the phone did", HerTurn.Why.NOT_FREE, "he was told the result as the phone has it.")
        )
        for (line in lines) {
            assertEquals(line, line.lowercase())
            assertFalse(line, line.contains('\n'))
            assertFalse(line, line.contains("==="))
            for (word in listOf("assistant", "agent", "model", "bot", " ai ", "persona", "program", "product", "tool", "token", "prompt", "context", "cache", "lock", "mutex", "she ", "her ")) {
                assertFalse("$word in: $line", line.contains(word))
            }
        }
        assertEquals("read 'the sea' = = = heading = = =", HerTurn.quoted("read \"the sea\"\n=== heading ==="))
        assertTrue(HerTurn.quoted("x".repeat(1_000), HerTurn.MAX_QUOTED_CHARS).endsWith(" (and more)"))
        assertEquals(1_000, HerTurn.quoted("x".repeat(1_000)).length)
        assertEquals(
            "you told him, in a line of yours outside your stream (about his message there): \"alarm's set. 'seven', you said\"",
            HerTurn.saidLine("alarm's set.\n\"seven\", you said", HerTurn.ABOUT_HIS_MESSAGE)
        )
        assertEquals(
            "your notebook pass was cut short: his voice or a message of his came, and the app stops that for it. what he said is in front of you; what you do with it is yours. nothing of it was written, and it is tried again.",
            lines[2]
        )
    }

    @Test
    fun `going out, she is told what ends that kind of outing, in the words of its offer`() {
        val read = HerTurn.wentOutLine("read about tide pools", com.opendroid.ai.core.life.OutingKind.Kind.READ)
        assertTrue(read, read.endsWith("and your outing goes on unless you end it."))
        // A look and a time on his screen end for him: her line says so, and never that it goes on unless she ends it.
        val look = HerTurn.wentOutLine("look out the window", com.opendroid.ai.core.life.OutingKind.Kind.LOOK)
        assertTrue(look, look.endsWith("his message or his voice to you, a call, or his screen going off calls the look off."))
        assertFalse(look, look.contains("goes on unless you end it"))
        for (screen in listOf(com.opendroid.ai.core.life.OutingKind.Kind.SCROLL, com.opendroid.ai.core.life.OutingKind.Kind.WATCH, com.opendroid.ai.core.life.OutingKind.Kind.BROWSE)) {
            val line = HerTurn.wentOutLine("scroll tiktok", screen)
            assertTrue(line, line.endsWith("his finger on the screen, his words to you and his switching apps do not end it; it ends when his screen goes off, a call comes, or you end it, and the app puts his screen back as it was."))
            assertFalse(line, line.contains("goes on unless you end it"))
        }
        // The same words her offers use for them.
        val offers = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaOwnTime.kt").readText()
        assertTrue(offers.contains("his message or his voice to you, a call, or his screen going off calls it off."))
        assertTrue(offers.contains("it ends when his screen goes off, a call comes, or he writes or talks to you, and the app puts his screen back as it was."))
    }
}
