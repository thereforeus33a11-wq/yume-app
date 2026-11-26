package com.opendroid.ai.core.agent

import android.content.Context
import android.content.ContextWrapper
import com.opendroid.ai.actions.base.ActionResult
import com.opendroid.ai.core.record.LetThrough
import com.opendroid.ai.core.record.Outcome
import com.opendroid.ai.core.record.PhoneLogEntry
import com.opendroid.ai.core.record.PhoneRecorder
import com.opendroid.ai.core.record.SequenceRun
import com.opendroid.ai.core.record.Starter
import com.opendroid.ai.core.record.StepEnd
import com.opendroid.ai.data.models.PlanStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A macro's or a routine's run goes on the record of what the phone did, with every step inside it. */
class ActionSequenceRecordTest {
    private val context: Context = ContextWrapper(null)
    private val recorded = mutableListOf<PhoneLogEntry>()
    private val recorder = PhoneRecorder { recorded += it }

    private fun executor(execute: suspend (String, Map<String, String>) -> ActionResult) =
        ActionSequenceExecutor({ action, params, _ -> execute(action, params) }, { true }, recorder, clock = { 42L })

    private fun step(id: String, order: Int, action: String, params: Map<String, String> = emptyMap()) =
        PlanStep(stepId = id, order = order, description = "", action = action, params = params)

    @Test
    fun `a macro's run is one entry under its name, with each step and its words, and no results`() = runBlocking {
        val result = executor { action, _ ->
            if (action == "READ_NOTIFICATIONS") ActionResult.Success(mapOf("message" to "Mom: the party is at 8")) else ActionResult.Success()
        }.execute(
            listOf(
                step("s1", 1, "READ_NOTIFICATIONS"),
                step("s2", 2, "SEND_SMS", mapOf("contact" to "Aoi", "message" to "Mom wrote: \$s1"))
            ),
            context,
            SequenceRun.macro("party news")
        )
        assertTrue(result.success)
        val entry = recorded.single()
        assertEquals(Starter.MACRO, entry.who)
        assertEquals("party news", entry.why)
        assertEquals(42L, entry.at)
        assertEquals(null as LetThrough?, entry.letThrough)
        assertEquals(listOf(StepEnd.DONE, StepEnd.DONE), entry.steps.map { it.end })
        assertEquals(Outcome.DONE, entry.outcome)
        assertEquals("Mom wrote: [the answer to step 1]", entry.steps[1].words.single().text)
        assertFalse(Json.encodeToString(entry).contains("party is at 8"))
    }

    @Test
    fun `a routine that stops at a step says what failed, what was left open and what never ran`() = runBlocking {
        executor { action, _ ->
            when (action) {
                "SEND_EMAIL" -> ActionResult.UserActionRequired("Email draft opened. Review it and tap Send; sending was not verified.")
                else -> ActionResult.Success()
            }
        }.execute(
            listOf(
                step("s1", 1, "TOGGLE_WIFI"),
                step("s2", 2, "SEND_EMAIL", mapOf("to" to "a@b.c", "subject" to "hi", "body" to "hello")),
                step("s3", 3, "SET_ALARM")
            ),
            context,
            SequenceRun.routine("weekday morning")
        )
        val entry = recorded.single()
        assertEquals(Starter.ROUTINE, entry.who)
        assertEquals(listOf(StepEnd.DONE, StepEnd.LEFT_OPEN, StepEnd.NOT_RUN), entry.steps.map { it.end })
        assertEquals(Outcome.PARTLY, entry.outcome)

        recorded.clear()
        executor { _, _ -> ActionResult.Failure("No clock app.") }
            .execute(listOf(step("s1", 1, "SET_ALARM")), context, SequenceRun.routine("weekday morning"))
        assertEquals(StepEnd.FAILED, recorded.single().steps.single().end)
        assertEquals("No clock app.", recorded.single().steps.single().reason)
    }

    @Test
    fun `a run that is stopped still goes on the record, with the step under way not called done`() {
        try {
            runBlocking {
                executor { action, _ -> if (action == "SEND_SMS") throw CancellationException("stopped") else ActionResult.Success() }
                    .execute(
                        listOf(step("s1", 1, "TOGGLE_WIFI"), step("s2", 2, "SEND_SMS", mapOf("contact" to "Aoi", "message" to "hi"))),
                        context,
                        SequenceRun.macro("m")
                    )
            }
        } catch (expected: CancellationException) {
            // The run was stopped.
        }
        assertEquals(listOf(StepEnd.DONE, StepEnd.INTERRUPTED), recorded.single().steps.map { it.end })
        assertEquals(Outcome.STOPPED, recorded.single().outcome)
    }

    @Test
    fun `steps run without a name are not recorded here`() = runBlocking {
        executor { _, _ -> ActionResult.Success() }.execute(listOf(step("s1", 1, "TOGGLE_WIFI")), context)
        assertTrue(recorded.isEmpty())
    }

    @Test
    fun `a run is dated by when it began and when it ended`() = runBlocking {
        var now = 100L
        ActionSequenceExecutor({ _, _, _ -> now += 50; ActionResult.Success() }, { true }, recorder, clock = { now })
            .execute(listOf(step("s1", 1, "TOGGLE_WIFI"), step("s2", 2, "SET_ALARM")), context, SequenceRun.routine("morning"))
        val entry = recorded.single()
        assertEquals(100L, entry.at)
        assertEquals(200L, entry.endedAt)
    }

    @Test
    fun `a step whose fallback ran is recorded as the fallback`() = runBlocking {
        val result = executor { action, _ ->
            if (action == "SEND_WHATSAPP") ActionResult.Failure("WhatsApp is not installed.") else ActionResult.Success()
        }.execute(
            listOf(step("s1", 1, "SEND_WHATSAPP", mapOf("contact" to "Mom", "message" to "running late")).copy(fallback = "SEND_SMS")),
            context,
            SequenceRun.routine("leaving work")
        )
        assertTrue(result.success)
        val sent = recorded.single().steps.single()
        assertEquals("Send SMS to Mom", sent.line)
        assertEquals("Messages", sent.app)
        assertEquals("Send whatsapp", sent.insteadOf)
        assertEquals("running late", sent.words.single().text)
        assertEquals(StepEnd.DONE, sent.end)
    }

    @Test
    fun `a run stopped while a fallback was under way names the fallback as the step under way`() {
        try {
            runBlocking {
                executor { action, _ ->
                    when (action) {
                        "SEND_WHATSAPP" -> ActionResult.Failure("WhatsApp is not installed.")
                        else -> throw CancellationException("stopped")
                    }
                }.execute(
                    listOf(step("s1", 1, "SEND_WHATSAPP", mapOf("contact" to "Mom", "message" to "running late")).copy(fallback = "SEND_SMS")),
                    context,
                    SequenceRun.macro("m")
                )
            }
        } catch (expected: CancellationException) {
            // The run was stopped.
        }
        val step = recorded.single().steps.single()
        assertEquals("Send SMS to Mom", step.line)
        assertEquals("Send whatsapp", step.insteadOf)
        assertEquals(StepEnd.INTERRUPTED, step.end)
    }

    @Test
    fun `steps kept back before the run stand in their places on the record, as not run and why`() = runBlocking {
        val dispatched = mutableListOf<String>()
        executor { action, _ -> dispatched += action; ActionResult.Success() }.execute(
            listOf(step("s2", 2, "TOGGLE_WIFI"), step("s4", 4, "SET_ALARM")),
            context,
            SequenceRun.macro(
                "evening",
                leftOut = listOf(
                    SequenceRun.LeftOut(3, step("s3", 3, "SEND_SMS", mapOf("contact" to "56767", "message" to "STOP")), "56767 is an SMS short code, which only sends"),
                    SequenceRun.LeftOut(1, step("s1", 1, "AUTO_REPLY_TOGGLE"), "auto-reply is off in this build"),
                    // A place past the end is not lost: it comes last.
                    SequenceRun.LeftOut(9, step("s9", 9, "OPEN_APP", mapOf("appName" to "Maps")), "it uses what a skipped step would have returned")
                )
            )
        )
        // The executor never saw them.
        assertEquals(listOf("TOGGLE_WIFI", "SET_ALARM"), dispatched)
        val entry = recorded.single()
        assertEquals(
            listOf(StepEnd.NOT_RUN, StepEnd.DONE, StepEnd.NOT_RUN, StepEnd.DONE, StepEnd.NOT_RUN),
            entry.steps.map { it.end }
        )
        assertEquals(
            listOf(
                "auto-reply is off in this build", null, "56767 is an SMS short code, which only sends", null,
                "it uses what a skipped step would have returned"
            ),
            entry.steps.map { it.reason }
        )
        assertEquals("Send SMS to 56767", entry.steps[2].line)
        assertEquals(Outcome.PARTLY, entry.outcome)
    }

    @Test
    fun `a macro none of whose steps ran is on the record as not run`() {
        executor { _, _ -> error("must not dispatch") }.recordNothingRan(
            SequenceRun.macro("bedtime", leftOut = listOf(SequenceRun.LeftOut(1, step("s1", 1, "AUTO_REPLY_TOGGLE"), "auto-reply is off in this build")))
        )
        val entry = recorded.single()
        assertEquals(Starter.MACRO, entry.who)
        assertEquals("bedtime", entry.why)
        assertEquals(listOf(StepEnd.NOT_RUN), entry.steps.map { it.end })
        assertEquals(Outcome.NOT_RUN, entry.outcome)
        assertEquals(null as LetThrough?, entry.letThrough)

        // Without a step kept back there is nothing to tell.
        recorded.clear()
        executor { _, _ -> error("must not dispatch") }.recordNothingRan(SequenceRun.macro("empty"))
        assertTrue(recorded.isEmpty())
    }
}
