package com.opendroid.ai.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.data.db.OpenDroidDatabase
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The chats read by time and not by chat, and what is told before messages are deleted
 * for good. Both are there for a reader that must not miss what was said: it reads what
 * is newer than the last thing it read, wherever it stands, and it is given the chance
 * to take what it has not read out of a chat that is about to go.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConversationRepositoryLeavingTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var database: OpenDroidDatabase
    private lateinit var repository: ConversationRepository
    private lateinit var first: String
    private lateinit var second: String

    private fun row(id: String, at: Long, his: Boolean = true) = ChatMessage(
        id = id,
        text = "line $id",
        sender = if (his) ChatMessage.Sender.USER else ChatMessage.Sender.AGENT,
        timestamp = at
    )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        runBlocking {
            first = repository.createSession("first")
            second = repository.createSession("second")
            repository.insertMessage(first, row("a", 1_000))
            repository.insertMessage(first, row("b", 1_010, his = false))
            repository.insertMessage(second, row("c", 2_000))
            repository.insertMessage(first, row("d", 3_000))
            repository.insertMessage(second, row("e", 3_000, his = false))
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `messages newer than a time are read across chats, oldest first, each with its chat`() = runBlocking {
        val all = repository.getMessagesSince(0, 100)
        assertEquals(listOf("a", "b", "c", "d", "e"), all.map { it.message.id })
        assertEquals(listOf(first, first, second, first, second), all.map { it.sessionId })

        // Only what is newer, and no more than asked for: the oldest of them.
        assertEquals(listOf("c", "d", "e"), repository.getMessagesSince(1_010, 100).map { it.message.id })
        assertEquals(listOf("a", "b"), repository.getMessagesSince(0, 2).map { it.message.id })
        assertTrue(repository.getMessagesSince(3_000, 100).isEmpty())
    }

    @Test
    fun `the messages of one chat up to a time are read newest last`() = runBlocking {
        assertEquals(listOf("a", "b"), repository.getMessagesUntil(first, 2_999, 10).map { it.id })
        assertEquals(listOf("b", "d"), repository.getMessagesUntil(first, 3_000, 2).map { it.id })
        assertTrue(repository.getMessagesUntil(second, 1_999, 10).isEmpty())
        assertTrue(repository.getMessagesUntil("no such chat", 9_000, 10).isEmpty())
    }

    @Test
    fun `before a chat is cleared or deleted its messages can still be read, and then they are gone`() = runBlocking {
        val seen = ArrayList<List<String>>()
        repository.beforeMessagesGo = { leaving -> seen += leaving(1_000, 100).map { "${it.sessionId == first}:${it.message.id}" } }

        repository.clearSession(first)
        // Only that chat's messages, and only those newer than the time asked for.
        assertEquals(listOf(listOf("true:b", "true:d")), seen)
        assertTrue(repository.getMessages(first).first().isEmpty())
        assertEquals(2, repository.getMessages(second).first().size)

        repository.deleteSession(second)
        assertEquals(listOf("false:c", "false:e"), seen.last())
        assertTrue(repository.getMessagesSince(0, 100).isEmpty())
    }

    @Test
    fun `before a message is edited and sent again, what stood behind it can still be read, and it is not among that`() = runBlocking {
        // The first chat holds a, b and d; two more rows follow d.
        repository.insertMessage(first, row("g", 3_500, his = false))
        repository.insertMessage(first, row("h", 4_000))
        val seen = ArrayList<List<String>>()
        repository.beforeMessagesGo = { leaving -> seen += leaving(1_000, 100).map { "${it.sessionId == first}:${it.message.id}" } }

        repository.deleteMessageAndAfter(first, "b")

        // What was written behind the edited message, newer than the time asked for.
        // Not the message itself, whose new wording is sent again, and nothing before it.
        assertEquals(listOf(listOf("true:d", "true:g", "true:h")), seen)
        assertEquals(listOf("a"), repository.getMessages(first).first().map { it.id })
        assertEquals(2, repository.getMessages(second).first().size)

        // No more than asked for, the oldest first; and a message that is not there hands over nothing.
        repository.insertMessage(first, row("i", 5_000))
        repository.insertMessage(first, row("j", 5_010, his = false))
        repository.insertMessage(first, row("k", 5_020))
        repository.beforeMessagesGo = { leaving -> seen += leaving(0, 1).map { it.message.id } }
        repository.deleteMessageAndAfter(first, "no such message")
        assertTrue(seen.last().isEmpty())
        repository.deleteMessageAndAfter(first, "i")
        assertEquals(listOf("j"), seen.last())
        assertEquals(listOf("a"), repository.getMessages(first).first().map { it.id })
    }

    @Test
    fun `a wipe of every chat hands over the messages of all of them, and a listener that fails stops nothing`() = runBlocking {
        var handed = emptyList<String>()
        repository.beforeMessagesGo = { leaving ->
            handed = leaving(0, 100).map { it.message.id }
            throw IllegalStateException("the listener broke")
        }

        repository.clearAllSessions()

        assertEquals(listOf("a", "b", "c", "d", "e"), handed)
        assertTrue(repository.getMessagesSince(0, 100).isEmpty())

        // With nobody listening the chats are deleted as they always were.
        repository.beforeMessagesGo = null
        repository.insertMessage(first, row("f", 4_000))
        repository.clearCurrentSession()
        repository.clearSession(first)
        assertTrue(repository.getMessagesSince(0, 100).isEmpty())
    }
}
