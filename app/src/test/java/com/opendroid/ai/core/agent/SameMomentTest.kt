package com.opendroid.ai.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No window refuses a command of hers (HER_PRINCIPLES, "No turns, no pauses, no waiting"): what
 * stands in its place is only that the very same step, asked for by him and by her at one moment,
 * is done once ([SameMoment]), and she is told so as a fact.
 */
class SameMomentTest {

    private val timer = SameMoment.key("SET_TIMER", mapOf("seconds" to "600", "label" to "Tea"))

    @Test
    fun `the same step of his and hers at one moment is done once, the other way round too`() {
        val once = SameMoment()
        once.ran(timer, hers = false, atMillis = 1_000)
        // Her cue beat heard his command and wrote the same: it is not done a second time.
        assertNotNull(once.earlier(timer, hers = true, atMillis = 5_000))
        val other = SameMoment()
        other.ran(timer, hers = true, atMillis = 1_000)
        // His came a moment after hers and asks for the same: done once as well.
        assertNotNull(other.earlier(timer, hers = false, atMillis = 9_000))
    }

    @Test
    fun `anything else of hers runs as it comes, right after his or not`() {
        val once = SameMoment()
        once.ran(timer, hers = false, atMillis = 1_000)
        // Another step, at the same moment: it runs.
        assertNull(once.earlier(SameMoment.key("FLASHLIGHT", mapOf("on" to "true")), hers = true, atMillis = 1_500))
        // The same action with another value is another thing: it runs.
        assertNull(once.earlier(SameMoment.key("SET_TIMER", mapOf("seconds" to "300", "label" to "Tea")), hers = true, atMillis = 1_500))
        // Her own step twice is hers to do twice: nothing of hers is held against her own.
        val mine = SameMoment()
        mine.ran(timer, hers = true, atMillis = 1_000)
        assertNull(mine.earlier(timer, hers = true, atMillis = 1_200))
        // Past the moment it is a new ask, and it runs.
        assertNull(once.earlier(timer, hers = true, atMillis = 1_000 + SameMoment.MILLIS + 1))
    }

    @Test
    fun `a step is the same whatever its case, spaces or the order of its values`() {
        assertEquals(
            SameMoment.key("set_timer", mapOf("label" to " tea ", "seconds" to "600")),
            SameMoment.key("SET_TIMER", mapOf("seconds" to "600", "label" to "Tea"))
        )
    }

    @Test
    fun `she is told what happened, plainly, and never a value of the step`() {
        val hers = SameMoment.toldToHer("SET_TIMER", hers = true)
        assertEquals("the phone did not do \"set timer\" a second time for your command: it had done the same for a command of his a moment before. it was done once.", hers)
        assertEquals("the phone did not do \"set timer\" a second time for his command: it had done the same for yours a moment before. it was done once.", SameMoment.toldToHer("SET_TIMER", hers = false))
        assertFalse(hers.contains("600"))
    }

    @Test
    fun `the loop asks before a step runs and keeps each step that ran, and nothing else waits`() {
        val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        val steps = loop.substringAfter("private suspend fun runPlanSteps(").substringBefore("private suspend fun ")
        val asked = steps.indexOf("sameMoment.earlier(")
        val dispatched = steps.indexOf("actionSequenceExecutor.dispatch(stepToExecute.action")
        val kept = steps.indexOf("sameMoment.ran(")
        assertTrue(asked in 0 until dispatched)
        assertTrue(kept > dispatched)
        assertTrue(steps.substring(asked, dispatched).contains("SameMoment.DONE_ONCE"))
        assertTrue(steps.substring(asked, dispatched).contains("SameMoment.toldToHer("))
        // The old window is gone with every word of it.
        val door = File("src/main/java/com/opendroid/ai/core/agent/StreamDoor.kt").readText()
        assertFalse(door.contains("GUARD"))
        assertFalse(door.contains("phoneTookAt"))
    }
}
