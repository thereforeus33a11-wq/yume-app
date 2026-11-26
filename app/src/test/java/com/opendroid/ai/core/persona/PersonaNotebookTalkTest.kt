package com.opendroid.ai.core.persona

import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.ChatMessage.Sender
import com.opendroid.ai.data.repository.SessionMessage
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What her notebook pass reads of the chats: everything that is unread, by time, in pages
 * of a fixed room, so that nothing he told her is passed over. And what it does not
 * read: her own line about a result, which is the phone's facts in her words.
 */
class PersonaNotebookTalkTest {

    private var nextId = 0
    private fun his(text: String, at: Long, chat: String = "chat-1", badge: String? = PersonaPrompts.OWNER_TALK_BADGE) =
        SessionMessage(chat, ChatMessage(id = "m${nextId++}", text = text, sender = Sender.USER, timestamp = at, modelBadge = badge))
    private fun hers(text: String, at: Long, chat: String = "chat-1", badge: String = PersonaPrompts.BADGE) =
        SessionMessage(chat, ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = badge))
    private fun app(text: String, at: Long, chat: String = "chat-1", badge: String = "System") =
        SessionMessage(chat, ChatMessage(id = "m${nextId++}", text = text, sender = Sender.AGENT, timestamp = at, modelBadge = badge))

    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 24 * 60 * 60_000L

    // ── When a pass is due ───────────────────────────────────────────────────────────

    @Test
    fun `replies are counted chat by chat, and a pass is due at three of them wherever they were said`() {
        val rows = listOf(
            his("the second hive is up", 1_000, "chat-1"), hers("finally", 1_010, "chat-1"),
            his("flashlight on", 1_500, "chat-1", PersonaPrompts.OWNER_COMMAND_BADGE), app("Flashlight on.", 1_510, "chat-1"),
            hers("light's on", 1_520, "chat-1", PersonaPrompts.RESULT_BADGE),
            his("melon soda is too sweet", 2_000, "chat-2"), hers("it is mine", 2_010, "chat-2")
        )
        assertEquals(2, PersonaNotebookTalk.replies(rows))
        assertFalse(PersonaNotebookTalk.isDue(rows))

        val third = rows + listOf(his("fine", 3_000, "chat-3"), hers("mm", 3_010, "chat-3"))
        assertEquals(3, PersonaNotebookTalk.replies(third))
        assertTrue(PersonaNotebookTalk.isDue(third))
        // A row of hers that opens a chat answers nothing in it, whatever was said last in another chat.
        assertEquals(0, PersonaNotebookTalk.replies(listOf(his("hi", 1_000, "chat-1"), hers("the boots are still in the window", 2_000, "chat-2"))))
        assertFalse(PersonaNotebookTalk.isDue(emptyList()))
    }

    @Test
    fun `so many unread rows that one look is full make a pass due whatever the count of replies`() {
        val commands = (1..PersonaNotebookTalk.ROWS_PER_LOOK).map { app("Flashlight on.", it.toLong()) }
        assertEquals(0, PersonaNotebookTalk.replies(commands))
        assertTrue(PersonaNotebookTalk.isDue(commands))
        assertFalse(PersonaNotebookTalk.isDue(commands.dropLast(1)))
    }

    // ── A page ───────────────────────────────────────────────────────────────────────

    @Test
    fun `a page takes rows oldest first until the talk fills its room, and says up to when it read`() {
        val rows = listOf(
            his("a".repeat(40), 1_000), hers("b".repeat(40), 1_010),
            app("an app line costs nothing ".repeat(40), 1_020),
            his("c".repeat(40), 2_000), hers("d".repeat(40), 2_010),
            his("e".repeat(40), 3_000)
        )
        // Each row of talk costs its 40 characters and a little: room for three of them.
        val page = PersonaNotebookTalk.page(rows, maxChars = 150)

        assertEquals(rows.take(4), page.rows)
        assertEquals(2_000L, page.readUpTo)
        assertTrue(page.more)
        assertEquals("chat-1", page.firstChat)
        assertEquals(1_000L, page.startsAt)

        // The next page begins with the first row this one did not take.
        val next = PersonaNotebookTalk.page(rows.filter { it.message.timestamp > page.readUpTo }, maxChars = 150)
        assertEquals(rows.drop(4), next.rows)
        assertEquals(3_000L, next.readUpTo)
        assertFalse(next.more)

        val whole = PersonaNotebookTalk.page(rows)
        assertEquals(rows, whole.rows)
        assertFalse(whole.more)
        val nothing = PersonaNotebookTalk.page(emptyList())
        assertEquals(0L, nothing.readUpTo)
        assertEquals(null, nothing.firstChat)
    }

    @Test
    fun `a row that is longer than the page is still read, shortened and marked, and the app's rows behind it go along`() {
        val long = "the whole story. " + "it went on ".repeat(500)
        val rows = listOf(his(long, 1_000), app("Flashlight on.", 1_005), hers("long story", 1_010), his("anyway", 2_000))

        val page = PersonaNotebookTalk.page(rows, maxChars = 100)

        // One row of talk is always taken; the next one that does not fit ends the page.
        assertEquals(2, page.rows.size)
        assertEquals(1_005L, page.readUpTo)
        val text = page.rows.first().message.text
        assertTrue(text.length <= PersonaNotebookTalk.ROW_MAX_CHARS + PersonaPrompts.CUT_MARK.length)
        assertTrue(text.length > PersonaNotebookTalk.ROW_MAX_CHARS - 10)
        assertTrue(text.endsWith(PersonaPrompts.CUT_MARK))
        assertTrue(text.startsWith("the whole story. it went on"))
        // A short row is handed on as it is.
        assertEquals(rows[3], PersonaNotebookTalk.page(rows.drop(3)).rows.single())
    }

    @Test
    fun `rows written in the same millisecond as the last one taken go with it, so the mark never passes an unread row`() {
        val rows = listOf(
            his("a".repeat(60), 1_000), hers("b".repeat(60), 1_010),
            his("c".repeat(60), 1_010), hers("d".repeat(60), 1_010),
            his("e".repeat(60), 1_020)
        )
        val page = PersonaNotebookTalk.page(rows, maxChars = 140)

        assertEquals(rows.take(4), page.rows)
        assertEquals(1_010L, page.readUpTo)
        assertEquals(listOf(rows[4]), rows.filter { it.message.timestamp > page.readUpTo })
    }

    // ── What the pass is shown of a page ─────────────────────────────────────────────

    @Test
    fun `the talk says on which day it was said and where another chat begins`() {
        val rows = listOf(
            his("my mom has surgery tomorrow", 10 * day + 1_000, "chat-1"), hers("which hospital", 10 * day + 1_010, "chat-1"),
            his("the one by the river", 11 * day + 1_000, "chat-1"), hers("ok", 11 * day + 1_010, "chat-1"),
            his("new chat, same day", 11 * day + 2_000, "chat-2"), hers("i can see that", 11 * day + 2_010, "chat-2")
        )
        val turns = PersonaNotebookTalk.dialogue(PersonaNotebookTalk.page(rows), heldBack = false, zone = utc)

        assertEquals(
            listOf(
                "(said on Sunday, January 11, 1970) my mom has surgery tomorrow",
                "which hospital",
                "(said on Monday, January 12, 1970) the one by the river",
                "ok",
                PersonaNotebookTalk.NEW_CHAT_LABEL + "new chat, same day",
                "i can see that"
            ),
            turns.map { it.text }
        )
        assertEquals(listOf(Sender.USER, Sender.AGENT, Sender.USER, Sender.AGENT, Sender.USER, Sender.AGENT), turns.map { it.sender })
        assertEquals("Monday, January 12, 1970", PersonaNotebookTalk.day(11 * day + 1_000, utc))
    }

    @Test
    fun `a page that begins with a line of hers keeps it, and a chat with no talk in it opens nothing`() {
        // She wrote first, hours later, and he answered. The page before ended with her last reply.
        val rows = listOf(
            app("Battery is at 80%.", 500, "chat-0"),
            hers("the boots are still in the window", 1_000, "chat-1"),
            hers("eleven thousand yen to go", 1_005, "chat-1"),
            his("which boots", 1_100, "chat-1"),
            hers("the ones you will hear about until i have them", 1_110, "chat-1")
        )
        val turns = PersonaNotebookTalk.dialogue(PersonaNotebookTalk.page(rows), heldBack = false, zone = utc)

        assertEquals(
            listOf(
                "(said on Thursday, January 1, 1970) the boots are still in the window\neleven thousand yen to go",
                "which boots",
                "the ones you will hear about until i have them"
            ),
            turns.map { it.text }
        )
        assertEquals(listOf(Sender.AGENT, Sender.USER, Sender.AGENT), turns.map { it.sender })
        val transcript = PersonaPrompts.reflectionUserPrompt("", turns)
        assertTrue(transcript, transcript.contains("i: (said on Thursday, January 1, 1970) the boots are still in the window / eleven thousand yen to go\nhe: which boots"))

        // A reply she wrote with his screen in front of her says so there as well, and
        // her line about a private result does not open a page a host could read.
        val screen = listOf(
            app("From Mom: dad is back in hospital", 900, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers("mom says dad is back in hospital", 910),
            hers("bob is moving to osaka", 1_000, badge = PersonaPrompts.SCREEN_BADGE),
            his("so he is", 1_100)
        )
        val held = PersonaNotebookTalk.dialogue(PersonaNotebookTalk.page(screen), heldBack = true, zone = utc)
        assertEquals(
            listOf("(said on Thursday, January 1, 1970) " + PersonaPrompts.SCREEN_REPLY_LABEL + "bob is moving to osaka", "so he is"),
            held.map { it.text }
        )
    }

    @Test
    fun `her line about a result is not a row of talk, for the count, for the page's room and for the pass`() {
        val exact = "From Mom: \"dad is back in hospital, call me\""
        val rows = listOf(
            his("read my last message", 1_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app(exact, 1_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers("mom says dad is back in hospital, call me", 1_020, badge = PersonaPrompts.resultBadge(staysPrivate = true)),
            his("i should call her", 2_000),
            hers("then call her", 2_010)
        )
        assertTrue(PersonaPrompts.isHers(rows[2].message))
        assertTrue(PersonaPrompts.isResultLine(rows[2].message))
        assertFalse(PersonaNotebookTalk.isTalk(rows[2].message))
        assertFalse(PersonaNotebookTalk.isTalk(rows[1].message))
        assertTrue(PersonaNotebookTalk.isTalk(rows[0].message) && PersonaNotebookTalk.isTalk(rows[4].message))
        assertEquals(1, PersonaNotebookTalk.replies(rows))

        // On a private route too: what the message said is not something he told her.
        val turns = PersonaNotebookTalk.dialogue(PersonaNotebookTalk.page(rows), heldBack = false, zone = utc)
        val transcript = PersonaPrompts.reflectionUserPrompt("", turns)
        assertFalse(transcript, transcript.contains("hospital"))
        assertTrue(transcript, transcript.contains(PersonaPrompts.HANDLED_COMMAND_LABEL + "read my last message / i should call her"))
        assertTrue(transcript, transcript.contains("i: then call her"))
    }

    // ── What is kept of a chat that is deleted ───────────────────────────────────────

    @Test
    fun `of a deleted chat his rows and hers are kept as they are, and of every other row only its place and badge`() {
        val rows = listOf(
            his("i keep bees by the way", 1_000),
            hers("of course you do", 1_010),
            his("read my notifications", 2_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("Riya: the hive inspector comes on friday", 2_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers("riya says the inspector comes on friday", 2_020, badge = PersonaPrompts.resultBadge(staysPrivate = true)),
            his("Riya Fernhill", 2_500, badge = PersonaPrompts.OWNER_PICK_BADGE)
        ).map { it.copy(message = it.message.copy(imageBase64 = "aGk=", contactPickerData = "{}")) }

        val kept = PersonaNotebookTalk.toKeep(rows)

        assertEquals(rows.map { it.message.id }, kept.map { it.message.id })
        assertEquals(rows.map { it.message.modelBadge }, kept.map { it.message.modelBadge })
        assertEquals(
            listOf("i keep bees by the way", "of course you do", "read my notifications", "-", "-", "Riya Fernhill"),
            kept.map { it.message.text }
        )
        assertTrue(kept.all { it.message.imageBase64 == null && it.message.contactPickerData == null })
        // The name he tapped keeps its badge, so a pass on a route a host could read still holds it back.
        val held = PersonaPrompts.reflectionUserPrompt("", PersonaNotebookTalk.dialogue(PersonaNotebookTalk.page(kept), heldBack = true, zone = utc))
        assertFalse(held, held.contains("Fernhill"))
        assertFalse(held, held.contains("inspector"))
        assertTrue(held, held.contains("he: (said on Thursday, January 1, 1970) i keep bees by the way"))

        // A chat with no talk in it leaves nothing.
        assertTrue(PersonaNotebookTalk.toKeep(listOf(app("Battery is at 80%.", 1_000))).isEmpty())
        assertTrue(PersonaNotebookTalk.toKeep(emptyList()).isEmpty())
    }

    // ── Her line about a result in her chat prompt ───────────────────────────────────

    @Test
    fun `her line about a private result goes where the exact row may go, and nowhere else`() {
        val exact = "From Mom: \"dad is back in hospital, call me\""
        fun rows(herBadge: String) = listOf(
            his("read my last message", 1_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app(exact, 1_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers("mom says dad is back in hospital, call me", 1_020, badge = herBadge),
            his("ok", 2_000)
        ).map { it.message }

        // Stored now under her result badge, and before that under her plain one.
        for (badge in listOf(PersonaPrompts.resultBadge(staysPrivate = true), PersonaPrompts.BADGE)) {
            val held = PersonaPrompts.shapeHistory(rows(badge), holdBackPrivateResults = true)
            val sent = held.dialogue.joinToString("\n") { it.text } + held.deviceActivity.joinToString("\n")
            assertFalse(badge, sent.contains("hospital"))
            assertEquals(listOf(PersonaPrompts.PRIVATE_RESULT_PLACEHOLDER), held.deviceActivity)
            // On a private route her line is replayed as she said it.
            val open = PersonaPrompts.shapeHistory(rows(badge))
            assertTrue(open.dialogue.any { it.text == "mom says dad is back in hospital, call me" })
        }
        // A result that may go anywhere: so may her line about it.
        val plain = listOf(
            his("flashlight on", 1_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE).message,
            app("Flashlight on.", 1_010).message,
            hers("light's on", 1_020, badge = PersonaPrompts.resultBadge(staysPrivate = false)).message
        )
        assertTrue(PersonaPrompts.shapeHistory(plain, holdBackPrivateResults = true).dialogue.any { it.text == "light's on" })
        // A reply of hers behind a row of his is never taken for one.
        val reply = listOf(his("hi", 1_000).message, hers("mm", 1_010).message)
        assertEquals(listOf("hi", "mm"), PersonaPrompts.shapeHistory(reply, holdBackPrivateResults = true).dialogue.map { it.text })

        assertEquals("Yume (result)", PersonaPrompts.RESULT_BADGE)
        assertEquals("Yume (result) (private)", PersonaPrompts.resultBadge(staysPrivate = true))
        assertFalse(PersonaPrompts.isResultLine(hers("mm", 1).message))
        assertFalse(PersonaPrompts.isResultLine(app("x", 1, badge = PersonaPrompts.RESULT_BADGE).message.copy(sender = Sender.USER)))
        // It is hers: the stock chat is not handed it, and it is no row of the app's that shows him his data.
        assertTrue(PersonaPrompts.stockHistory(rows(PersonaPrompts.resultBadge(true)), holdBack = false).none { it.text.contains("mom says") })
        assertFalse(PersonaPrompts.isPrivateResult(rows(PersonaPrompts.resultBadge(true))[2]))
    }

    // ── A line of hers that only stands behind a marked row ──────────────────────────

    private val hour = 60 * 60_000L

    @Test
    fun `a line she wrote unprompted behind a marked row stays in her own history on a route that holds it back`() {
        // On such a route she words no result, so the marked row is the last row of his command.
        val rows = listOf(
            his("read my notifications", 1_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("Riya: the hive inspector comes on friday at 9:30", 1_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers("still alive over there?", 1_010 + 2 * hour),
            his("what?", 1_020 + 2 * hour)
        )

        val held = PersonaPrompts.shapeHistory(rows.map { it.message }, holdBackPrivateResults = true)

        assertEquals(
            listOf(PersonaPrompts.HANDLED_COMMAND_LABEL + "read my notifications", "still alive over there?", "what?"),
            held.dialogue.map { it.text }
        )
        assertEquals(listOf(PersonaPrompts.PRIVATE_RESULT_PLACEHOLDER), held.deviceActivity)
        // Her notebook pass on that route reads the line too.
        val pass = PersonaNotebookTalk.dialogue(PersonaNotebookTalk.page(rows), heldBack = true, zone = utc).map { it.text }
        assertTrue(pass.toString(), pass.contains("still alive over there?"))
        assertFalse(pass.toString(), pass.joinToString().contains("inspector"))
    }

    @Test
    fun `a reply she gave after his plan broke off behind a marked row stays in her own history too`() {
        // Written seconds after the plan's last row, and it does not repeat what that row says.
        val rows = listOf(
            his("text riya that i am late", 1_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("Running: 1 step\n\u2022 Send SMS to Riya", 1_010, badge = PersonaPrompts.privateBadge("YOLO")),
            app("Got it! Using Riya Fernhill.", 1_020, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers("it broke off. no idea if that went out", 1_500),
            his("try again", 9_000)
        ).map { it.message }

        val held = PersonaPrompts.shapeHistory(rows, holdBackPrivateResults = true)

        assertEquals(
            listOf(PersonaPrompts.HANDLED_COMMAND_LABEL + "text riya that i am late", "it broke off. no idea if that went out", "try again"),
            held.dialogue.map { it.text }
        )
        assertFalse(held.deviceActivity.joinToString().contains("Fernhill"))
    }

    @Test
    fun `a line under her plain badge is taken for her line about a marked result only when everything says so`() {
        val exact = "Alarm set for 7:30."
        fun kept(line: String, exactRow: SessionMessage, after: Long): Boolean {
            val rows = listOf(
                his("set an alarm", 1_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE), exactRow,
                hers(line, exactRow.message.timestamp + after), his("ok", 5 * hour)
            ).map { it.message }
            return PersonaPrompts.shapeHistory(rows, holdBackPrivateResults = true).dialogue.any { it.text.contains(line) }
        }
        val marked = app(exact, 1_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE)

        // Stored before her result lines had a badge: right behind the exact row, with its facts kept.
        assertTrue(PersonaTruth.keepsFacts(exact, "7:30 it is", success = true))
        assertFalse(kept("7:30 it is", marked, after = 3_000))
        // The same words an hour later were not her line about that result.
        assertTrue(kept("7:30 it is", marked, after = hour))
        // A line that does not keep the facts of the row was never stored as one.
        assertFalse(PersonaTruth.keepsFacts(exact, "eight. you are welcome", success = true))
        assertTrue(kept("eight. you are welcome", marked, after = 3_000))
        // Behind a row that is not the exact row of a result: another badge, or too long to have been put to her.
        assertTrue(kept("7:30 it is", app(exact, 1_010, badge = PersonaPrompts.privateBadge(PersonaPrompts.PLANNER_BADGE)), after = 3_000))
        val long = "Alarm set for 7:30. " + "It rings every day. ".repeat(20)
        assertTrue(long.length > PersonaTruth.MAX_CHARS)
        assertTrue(kept("7:30 it is", app(long, 1_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE), after = 3_000))
        // Behind a row that may go anywhere nothing is held back at all.
        assertTrue(kept("7:30 it is", app(exact, 1_010), after = 3_000))
        // A line that failed, told as failed, was stored as well: either reading of the result counts.
        val failed = app("Failed: set alarm for 7:30. A permission is missing.", 1_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE)
        assertTrue(PersonaTruth.keepsFacts(failed.message.text, "7:30 alarm didnt go. permission is missing", success = false))
        assertFalse(kept("7:30 alarm didnt go. permission is missing", failed, after = 3_000))
    }

    @Test
    fun `holding the rows back twice takes out no more than once, in her prompt and in her notebook pass`() {
        // Written on a private route: the exact row, her line about it, and hours later a line of her own.
        val rows = listOf(
            his("is the light on", 1_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app("Flashlight is on.", 1_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers("light is on", 1_020, badge = PersonaPrompts.resultBadge(staysPrivate = true)),
            hers("mm. bright", 1_030),
            his("what?", 2 * hour)
        )
        val messages = rows.map { it.message }

        val once = PersonaPrompts.withPrivateResultsHeldBack(messages)
        assertEquals(listOf("is the light on", PersonaPrompts.PRIVATE_RESULT_PLACEHOLDER, "mm. bright", "what?"), once.map { it.text })
        // Her own line now stands right behind the marked row, seconds after it. It is not judged by that.
        assertEquals(once, PersonaPrompts.withPrivateResultsHeldBack(once))

        val expected = listOf(PersonaPrompts.HANDLED_COMMAND_LABEL + "is the light on", "mm. bright", "what?")
        assertEquals(expected, PersonaPrompts.shapeHistory(messages, holdBackPrivateResults = true).dialogue.map { it.text })
        // The notebook pass is given the same lines as her chat prompt, not fewer.
        assertEquals(expected, PersonaNotebookTalk.shaped(messages, heldBack = true).map { it.text })
        assertEquals(expected, PersonaNotebookTalk.shaped(once, heldBack = true).map { it.text })
        // A row with no words left is no exact row either: what is kept of a deleted chat is not judged by it.
        val stubbed = listOf(
            messages[0], messages[1].copy(text = PersonaNotebookTalk.APP_ROW_STUB), hers("mm. bright", 1_030).message, messages[4]
        )
        assertEquals(expected, PersonaNotebookTalk.shaped(stubbed, heldBack = true).map { it.text })
    }

    @Test
    fun `her line about a marked result from before such lines had a badge is known for one on the page and in what is kept`() {
        val exact = "From Mom: \"dad is back in hospital, call me\""
        val line = "mom says dad is back in hospital, call me"
        assertTrue(PersonaTruth.keepsFacts(exact, line, success = true))
        val rows = listOf(
            his("i keep bees by the way", 1_000), hers("of course you do", 1_010),
            his("read my last message", 2_000, badge = PersonaPrompts.OWNER_COMMAND_BADGE),
            app(exact, 2_010, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            hers(line, 2_020),
            // The same in another chat, written in between: each line is judged by the row before it in its own chat.
            app("Battery is at 80%.", 2_015, chat = "chat-2")
        ).sortedBy { it.message.timestamp }
        val resultBadge = PersonaPrompts.resultBadge(staysPrivate = true)

        val marked = PersonaNotebookTalk.withResultLinesMarked(rows)
        assertEquals(rows.map { it.message.text }, marked.map { it.message.text })
        assertEquals(resultBadge, marked.single { it.message.text == line }.message.modelBadge)
        assertEquals(rows.filterNot { it.message.text == line }, marked.filterNot { it.message.text == line })

        // On the page it is no talk: it costs no room, is not among what was said, and no pass reads it.
        val page = PersonaNotebookTalk.page(rows)
        assertEquals(resultBadge, page.rows.single { it.message.text == line }.message.modelBadge)
        assertEquals(listOf("i keep bees by the way", "of course you do", "read my last message"), page.said)
        for (heldBack in listOf(true, false)) {
            val read = PersonaNotebookTalk.dialogue(page, heldBack, zone = utc).joinToString { it.text }
            assertFalse(read, read.contains("hospital"))
            assertTrue(read, read.contains("i keep bees by the way"))
        }
        // A page with room for the three rows of talk and no more: her line goes along with the exact row,
        // and is not left to open the next page with nothing to tell it by.
        val small = PersonaNotebookTalk.page(rows, maxChars = 90)
        assertEquals(rows.size, small.rows.size)
        assertFalse(small.more)

        // Of a deleted chat it is kept without its words, under the badge that says what it was.
        val kept = PersonaNotebookTalk.toKeep(rows)
        assertEquals("-", kept.single { it.message.id == rows.single { row -> row.message.text == line }.message.id }.message.text)
        assertEquals(resultBadge, kept.single { it.message.id == rows.single { row -> row.message.text == line }.message.id }.message.modelBadge)
        assertFalse(kept.joinToString { it.message.text }.contains("hospital"))
        val later = PersonaNotebookTalk.dialogue(PersonaNotebookTalk.page(kept), heldBack = true, zone = utc).joinToString { it.text }
        assertTrue(later, later.contains("i keep bees by the way"))
        assertFalse(later, later.contains("hospital"))
    }

    // ── What the pass is told ────────────────────────────────────────────────────────

    @Test
    fun `the pass is told today's date, what it has read before, and which lines of its last pass were not taken`() {
        val talk = listOf(his("the one by the river", 1_000).message, hers("ok", 1_010).message)
        val earlier = listOf(his("my mom has surgery tomorrow", 500).message, hers("which hospital", 510).message)

        val prompt = PersonaPrompts.reflectionUserPrompt(
            notebook = "me | soda | melon soda is mine",
            dialogue = talk,
            today = "Tuesday, November 17, 2026",
            earlier = earlier,
            notTaken = listOf("mood | x1 | something i felt", "user | bees")
        )

        assertTrue(prompt.startsWith("TODAY: Tuesday, November 17, 2026 (on his clock)\n\nYOUR NOTEBOOK NOW:\nme | soda | melon soda is mine\n"))
        assertTrue(prompt.contains(
            "(Before this pass you wrote 2 lines the notebook could not take, so nothing of them is in it: " +
                "mood | x1 | something i felt / user | bees. A line needs a kind from the list, a key and a note; " +
                "the notebook takes 5 lines at a time; and a line that broke off where your answer ran out is not kept as a note.)"
        ))
        val before = prompt.substringAfter("EARLIER (you have read this before; it is here only so that the talk below makes sense):\n")
            .substringBefore("\n\nTHE RECENT TALK:\n")
        assertEquals("he: my mom has surgery tomorrow\ni: which hospital", before)
        assertTrue(prompt.endsWith("THE RECENT TALK:\nhe: the one by the river\ni: ok\n\nYour notebook changes:"))

        // Where a host could read the pass, a line that can be about him is not repeated: she is told how many
        // there are and why. What is repeated is what PersonaNotes.quotable lets through.
        val aboutHim: (PersonaNotes.Note) -> Boolean = PersonaNotes.aboutHim("Sam")
        val lines = listOf(
            "user | sister | his sister gets married in june", "me | boots | the boots are mine at last",
            "mood | x1 | sam was in a mood", "me | sam-joke | sam laughed at it"
        )
        assertEquals(listOf("me | boots | the boots are mine at last"), PersonaNotes.quotable(lines, aboutHim))
        assertEquals(lines, PersonaNotes.quotable(lines, leftOut = null))
        fun told(shown: List<String>, heldBack: Int) = PersonaPrompts.reflectionUserPrompt(
            "", talk, notesAboutHimHeldBack = true, notTaken = shown, notTakenHeldBack = heldBack
        ).substringAfter("\n(Before this pass you wrote ").substringBefore(" A line needs a kind from the list")
        val notRepeated = "not repeated here: this goes through a hosted service that can read what it is sent, " +
            "and a line is repeated on it only when it is a note that cannot be about him."
        assertEquals(
            "4 lines the notebook could not take, so nothing of them is in it: me | boots | the boots are mine at last. " +
                "The other 3 are $notRepeated",
            told(listOf("me | boots | the boots are mine at last"), heldBack = 3)
        )
        assertEquals(
            "2 lines the notebook could not take, so nothing of them is in it: me | boots | the boots are mine at last. " +
                "The other one is $notRepeated",
            told(listOf("me | boots | the boots are mine at last"), heldBack = 1)
        )
        assertEquals("a line the notebook could not take, so nothing of it is in it. It is $notRepeated", told(emptyList(), heldBack = 1))
        assertEquals("3 lines the notebook could not take, so nothing of them is in it. They are $notRepeated", told(emptyList(), heldBack = 3))
        val heldPrompt = PersonaPrompts.reflectionUserPrompt("", talk, notesAboutHimHeldBack = true, notTakenHeldBack = 2)
        assertFalse(heldPrompt.contains("sister"))
        assertTrue(heldPrompt.contains("the notebook takes 5 lines at a time"))

        // With none of it given the prompt is the notebook and the talk, as it was.
        val bare = PersonaPrompts.reflectionUserPrompt("me | soda | melon soda is mine", talk)
        assertEquals("YOUR NOTEBOOK NOW:\nme | soda | melon soda is mine\n\nTHE RECENT TALK:\nhe: the one by the river\ni: ok\n\nYour notebook changes:", bare)
        // A turn of several rows keeps them apart, and no line of the talk is cut here.
        val long = "x".repeat(5_000)
        val merged = PersonaPrompts.reflectionUserPrompt("", listOf(his("flashlight on\n$long", 1).message))
        assertTrue(merged.contains("he: flashlight on / $long\n"))
    }

    @Test
    fun `what the notebook prompt says about days, the talk and a blind line is what the code does`() {
        val text = PersonaPrompts.REFLECTION_SYSTEM_PROMPT
        assertTrue(text.contains(
            "- What you are given to read opens with today's date, and the talk says on which day each part of it was said. " +
                "A note keeps your words as you wrote them: \"tomorrow\", \"yesterday\" or a bare weekday in it stop being true " +
                "the next day, and a date like \"on november 18\" stays true."
        ))
        assertTrue(PersonaPrompts.reflectionUserPrompt("", emptyList(), today = "x").startsWith("TODAY: "))
        assertTrue(PersonaNotebookTalk.dayLabel("x").startsWith("(said on "))
        assertTrue(text.contains(
            "- The talk you are given is the part of your talk with him that this notebook has not read yet, oldest first, " +
                "from every chat. The app's own lines and what you said about a result of the phone are not in it, " +
                "except what you did yourself, which is marked as such. A line that ends in \"[cut]\" was shortened."
        ))
        assertEquals(" [cut]", PersonaPrompts.CUT_MARK)
        // A blind line never replaces a note: the first is kept under key-unseen, later ones under a number.
        assertTrue(text.contains(
            "it is kept beside that note, with \"-unseen\" at the end of its key. If that key is taken too, a number " +
                "follows it. A line that only says again what such a note says is not kept twice."
        ))
        assertTrue(text.contains(
            "note is in plain words, at most 200 characters. One that runs a little over is kept as you wrote it; " +
                "past 400 it is cut and ends in \"[cut]\", and a thread keeps its status."
        ))
        assertEquals("x".repeat(300) + " | closed", PersonaNotes.parseLine("thread | k1 | " + "x".repeat(300) + " | closed")!!.text)
        assertTrue(PersonaNotes.parseLine("thread | k1 | " + "x".repeat(500) + " | closed")!!.text.endsWith(" [cut] | closed"))
        assertEquals(400, PersonaNotes.parseLine("thread | k1 | " + "x".repeat(500) + " | closed")!!.text.length)
        // The age behind a note is the notebook's, and is said to be: a thread that is still going on, a thing she saw,
        // a me note and an opinion carry it.
        assertTrue(text.contains(
            "- Behind a thread that is still going on, a thing you saw, a me note and an opinion, the notebook says how old the note is, " +
                "like \"(written 3 days ago)\". A starting note that still has the words your files gave it says \"(from your files)\" " +
                "instead, whatever its kind. The notebook puts those there and takes them off a line that comes back with them: " +
                "they are not part of the note. Under an opinion whose view you changed, it shows what you thought before and from when to when."
        ))
        val dated = listOf(
            PersonaNotes.Note(PersonaNotes.Kind.THREAD, "mom", "his mom has surgery on november 18 | open"),
            PersonaNotes.Note(PersonaNotes.Kind.THREAD, "rig", "the rig waits for payday | stalled"),
            PersonaNotes.Note(PersonaNotes.Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread"),
            PersonaNotes.Note(PersonaNotes.Kind.ME, "soda", "melon soda is mine"),
            PersonaNotes.Note(PersonaNotes.Kind.OPINION, "rain", "rain is better than sun"),
            PersonaNotes.Note(PersonaNotes.Kind.THREAD, "tab", "street story: the tab is paid | closed"),
            PersonaNotes.Note(PersonaNotes.Kind.USER, "bees", "he keeps bees")
        )
        val shown = PersonaNotes.review(
            dated, times = PersonaNotes.Times(dated.associate { it.storageKey to 0L }, nowMillis = 3 * 24 * 60 * 60_000L)
        ).text.lines()
        assertEquals(
            listOf(true, true, true, true, true, false, false),
            dated.map { note -> shown.single { it.contains(note.key) }.endsWith(" (written 3 days ago)") }
        )
        for (line in shown) assertEquals(dated.single { line.contains(it.key) }, PersonaNotes.parseLine(line))
        // Where what she learns about him is filed is said, because what is filed elsewhere is what a readable route is given.
        assertTrue(text.contains(
            "- A me note, a fix note and a street story are about you; user notes and threads hold what is about him and his life."
        ))
        for (kind in listOf(PersonaNotes.Kind.ME, PersonaNotes.Kind.FIX)) {
            assertFalse(PersonaNotes.canBeAboutHim(PersonaNotes.Note(kind, "key", "a note that is about her alone")))
        }
        assertTrue(PersonaNotes.canBeAboutHim(PersonaNotes.Note(PersonaNotes.Kind.USER, "key", "anything")))
        assertTrue(PersonaNotes.canBeAboutHim(PersonaNotes.Note(PersonaNotes.Kind.THREAD, "key", "anything | open")))
    }

    @Test
    fun `what she is told is left out on a readable route is what the test for a note about him leaves out`() {
        val told = PersonaPrompts.NOTES_ABOUT_HIM_ARE
        assertEquals(
            "Noted about him means every note that can be about him: your notes about him and about the two of you, " +
                "your threads and opinions that are not street stories, and any other note that speaks of him " +
                "(he, him, his, we, us, our, or his name).",
            told
        )
        fun note(kind: PersonaNotes.Kind, text: String) = PersonaNotes.Note(kind, "key", text)
        // "your notes about him and about the two of you"
        assertTrue(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.USER, "plain")))
        assertTrue(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.REL, "plain")))
        // "your threads and opinions that are not street stories"
        assertTrue(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.THREAD, "plain | open")))
        assertTrue(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.OPINION, "plain")))
        assertFalse(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.THREAD, "street story: plain | open")))
        assertFalse(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.OPINION, "street story: plain")))
        // "any other note that speaks of him (he, him, his, we, us, our, or his name)"
        for (word in listOf("he", "him", "his", "we", "us", "our", "Sam")) {
            assertTrue(word, PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.ME, "plain $word plain"), ownerName = "Sam"))
            assertTrue(word, PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.THREAD, "street story: $word | open"), ownerName = "Sam"))
        }
        assertFalse(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.ME, "plain"), ownerName = "Sam"))
        // Both places that tell her say it in these words, and both add what she saw.
        val chat = PersonaPrompts.chatSystemPrompt(
            card = "You are Yume.", ownerName = "Sam", autoModeLabel = "OFF", relevantContext = "", notes = "",
            deviceActivity = emptyList(), screenshotAttached = false, hostCanRead = true, notesAboutHimHeldBack = true
        )
        // In her chat prompt her own thoughts are left out with them, and the one sentence names both.
        assertTrue(
            chat.contains(
                "so what you have noted about him, and what you saw on his screen, is left out this time, and so are " +
                    "your own thoughts, which can be about him. $told Those notes are not gone, and neither are your thoughts"
            )
        )
        val pass = PersonaPrompts.reflectionUserPrompt("", emptyList(), notesAboutHimHeldBack = true)
        assertTrue(pass.contains("(Not shown: what you have noted about him, and what you saw on his screen."))
        assertTrue(pass.contains("$told A new note about him is kept beside them and replaces none of them.)"))
        assertTrue(PersonaNotes.canBeAboutHim(note(PersonaNotes.Kind.ME, "saw: plain")))
    }
}
