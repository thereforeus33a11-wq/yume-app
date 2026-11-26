package com.opendroid.ai.core.record

import com.opendroid.ai.data.db.entities.NotificationEntity
import com.opendroid.ai.data.db.entities.TaskHistoryEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** What the update brings into the record from the app's older history, once. */
class HistoryImportTest {

    private val now = 1_800_000_000_000L
    private val dir: File = Files.createTempDirectory("record-import").toFile()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private var rowId = 0L

    private fun row(
        planId: String,
        action: String,
        params: String,
        at: Long,
        success: Boolean = true,
        result: String? = null,
        error: String? = null
    ) = TaskHistoryEntity(
        id = ++rowId,
        stepId = "s$rowId",
        planId = planId,
        description = "planner words",
        actionType = action,
        paramsJson = params,
        success = success,
        resultData = result,
        errorMessage = error,
        timestamp = at
    )

    private class MemoryFlag : HistoryImport.Flag {
        var set = false
        override fun isSet() = set
        override fun set() {
            set = true
        }
    }

    @Test
    fun `a plan in the history becomes one entry, with no result, no redacted value and no words after a read`() {
        val rows = listOf(
            row("app-1", "READ_NOTIFICATIONS", "{}", now - DAY, result = "Mom: the party is at 8"),
            row("app-1", "SEND_SMS", """{"contact":"Aoi","message":"Mom: the party is at 8"}""", now - DAY + 1),
            row("app-2", "SEND_EMAIL", """{"to":"[REDACTED]","subject":"[REDACTED]","body":"[REDACTED]"}""", now - 2 * DAY,
                success = false, error = "Email draft opened. Review it and tap Send; sending was not verified."),
            row("app-3", "SEND_WHATSAPP", """{"contact":"Nene","message":"on my way"}""", now - 3 * DAY),
            row("n/a", "PLAN_GENERATION", "{}", now - DAY, success = false)
        )
        val entries = HistoryImport.fromTaskHistory(rows).associateBy { it.id }
        assertEquals(setOf("imported-plan-app-1", "imported-plan-app-2", "imported-plan-app-3"), entries.keys)
        assertTrue(entries.values.all { it.who == Starter.IMPORTED && it.why == null && it.letThrough == null })

        val read = entries.getValue("imported-plan-app-1")
        assertEquals(now - DAY, read.at)
        // Dated by its last row as well: that is when it ended.
        assertEquals(now - DAY + 1, read.endedAt)
        assertEquals(listOf(StepEnd.DONE, StepEnd.DONE), read.steps.map { it.end })
        val text = Json.encodeToString(read)
        // Neither what was read, nor a send whose words could be a paste of it.
        assertFalse(text, text.contains("party"))
        assertEquals("Send SMS to Aoi", read.steps[1].line)

        val email = entries.getValue("imported-plan-app-2")
        assertEquals(StepEnd.LEFT_OPEN, email.steps.single().end)
        assertEquals(emptyList<SentWords>(), email.steps.single().words)
        assertFalse(Json.encodeToString(email).contains("REDACTED"))

        assertEquals("on my way", entries.getValue("imported-plan-app-3").steps.single().words.single().text)
    }

    @Test
    fun `an auto-reply keeps who it answered and what it sent, never the message it answered`() {
        val rows = listOf(
            NotificationEntity(id = 1, packageName = "com.whatsapp", appName = "WhatsApp", title = "Nene", text = "are you coming tonight?",
                timestamp = now - DAY, category = "MESSAGE", isAutoReplied = true, autoReplyText = "Ren will get back to you soon.", contactName = "Nene"),
            NotificationEntity(id = 2, packageName = "com.google.android.gm", appName = "Gmail", title = "Tumblr", text = "Your account",
                timestamp = now - 2 * DAY, category = "EMAIL", isAutoReplied = true, autoReplyText = "Thanks, Ren", senderEmail = "staff@tumblr.com"),
            NotificationEntity(id = 3, packageName = "com.whatsapp", appName = "WhatsApp", title = "Aoi", text = "hi",
                timestamp = now - DAY, category = "MESSAGE", isAutoReplied = false)
        )
        val entries = HistoryImport.fromAutoReplies(rows)
        assertEquals(listOf("imported-reply-1", "imported-reply-2"), entries.map { it.id })
        val whatsapp = entries[0]
        assertEquals("Auto-reply to Nene", whatsapp.steps.single().line)
        assertEquals("WhatsApp", whatsapp.steps.single().app)
        assertEquals("Ren will get back to you soon.", whatsapp.steps.single().words.single().text)
        assertEquals(StepEnd.DONE, whatsapp.steps.single().end)
        assertFalse(Json.encodeToString(whatsapp).contains("coming tonight"))
        // An email reply went out through Gmail's own reply where it could, and opened a draft
        // where it could not; the row was marked the same either way. It may have been sent.
        val email = entries[1].steps.single()
        assertEquals(StepEnd.UNKNOWN, email.end)
        assertEquals(Outcome.UNKNOWN, entries[1].outcome)
        assertEquals(HistoryImport.EMAIL_REPLY_UNKNOWN, email.reason)
        assertEquals("Auto-reply to staff@tumblr.com", email.line)
        assertEquals("Thanks, Ren", email.words.single().text)
        // Her line never says the phone did not send it.
        val line = RecordLines.line(entries[1], heldBack = false, age = "2 days ago")
        assertTrue(line, line.contains("\"Thanks, Ren\" - how it ended is not known: it may have gone through"))
        assertFalse(line, line.contains("left open"))
        assertFalse(line, line.contains("not done by the phone"))
    }

    @Test
    fun `the import runs once, takes the last 30 days only, and is done only once written`() = runBlocking {
        val flag = MemoryFlag()
        var historyReads = 0
        val import = HistoryImport(
            taskHistory = {
                historyReads++
                listOf(
                    row("app-new", "TOGGLE_WIFI", "{}", now - DAY),
                    row("app-old", "TOGGLE_WIFI", "{}", now - 40 * DAY)
                )
            },
            notificationsSince = { since ->
                listOf(
                    NotificationEntity(id = 9, packageName = "p", appName = "Telegram", title = "Aoi", text = "x", timestamp = now - DAY,
                        isAutoReplied = true, autoReplyText = "later", contactName = "Aoi")
                ).filter { it.timestamp >= since }
            },
            flag = flag
        )
        val record = PhoneLog(dir, FakeSeal(), { now }, import)
        assertEquals(listOf("imported-reply-9", "imported-plan-app-new").sorted(), record.entries().map { it.id }.sorted())
        assertTrue(flag.set)
        assertEquals(1, historyReads)

        // The next process does not read the history again.
        assertNull(import.pending(now))
        val again = PhoneLog(dir, FakeSeal(), { now }, import)
        assertEquals(2, again.entries().size)
        assertEquals(1, historyReads)
    }

    /** An import over [rows] of the app's history, with no auto-replies, that keeps its flag in memory. */
    private fun importOf(rows: List<TaskHistoryEntity>, flag: MemoryFlag = MemoryFlag()) =
        HistoryImport(taskHistory = { rows }, notificationsSince = { emptyList() }, flag = flag)

    /** The record's own entry of the plan [planId]: what the plan loop puts when it ends. */
    private fun ownEntry(planId: String) =
        textEntry(planId, now - 60_000L, to = "Nene", words = "I'm late").copy(endedAt = now)

    @Test
    fun `a plan that ran after the update, before the record was first opened, is kept once`() = runBlocking {
        // He says "text Nene I'm late": the plan logs its row to the history, then goes on
        // the record. That put is the record's first open, so the import runs then.
        val history = listOf(row("plan-x", "SEND_SMS", """{"contact":"Nene","message":"I'm late"}""", now - 60_000L))
        val record = PhoneLog(dir, FakeSeal(), { now }, importOf(history))
        record.put(ownEntry("plan-x"))
        assertEquals(listOf("plan-x"), record.entries().map { it.id })
        assertEquals(listOf("plan-x"), PhoneLog(dir, FakeSeal(), { now }).entries().map { it.id })
    }

    @Test
    fun `the import's copy of a plan goes when the plan's own entry comes, and is not brought in beside one`() = runBlocking {
        val history = listOf(
            row("plan-x", "SEND_SMS", """{"contact":"Nene","message":"I'm late"}""", now - 60_000L),
            row("plan-old", "TOGGLE_WIFI", "{}", now - 3 * DAY)
        )
        // Her reply opened the record first, while the plan's entry was still on its way.
        val first = PhoneLog(dir, FakeSeal(), { now }, importOf(history))
        assertEquals(
            setOf(HistoryImport.importedPlanId("plan-x"), HistoryImport.importedPlanId("plan-old")),
            first.entries().map { it.id }.toSet()
        )
        first.put(ownEntry("plan-x"))
        assertEquals(listOf(HistoryImport.importedPlanId("plan-old"), "plan-x"), first.entries().map { it.id })
        dir.deleteRecursively()

        // The record already holds the plan (an earlier import could not be written): its copy is not brought in.
        PhoneLog(dir, FakeSeal(), { now }).put(ownEntry("plan-x"))
        val flag = MemoryFlag()
        val later = PhoneLog(dir, FakeSeal(), { now }, importOf(history, flag))
        assertEquals(listOf(HistoryImport.importedPlanId("plan-old"), "plan-x"), later.entries().map { it.id })
        assertTrue(flag.set)
    }
}
