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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What became of a message of the owner's is written onto the row it already has. The
 * row keeps its place in the chat, so "edit and resend", which removes a message and
 * everything stored after it, still removes what the app wrote in answer to it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConversationRepositoryRemarkTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var database: OpenDroidDatabase
    private lateinit var repository: ConversationRepository
    private lateinit var chat: String

    private val his = ChatMessage(id = "his", text = "set an alarm for 7", sender = ChatMessage.Sender.USER, timestamp = 1_000, modelBadge = "said")
    private val announcement = ChatMessage(id = "app", text = "alarm. ok", sender = ChatMessage.Sender.AGENT, timestamp = 2_000, modelBadge = "alias")

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, OpenDroidDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ConversationRepository(database, database.conversationDao(), database.chatSessionDao())
        chat = runBlocking { repository.createSession("chat") }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun rows(): List<ChatMessage> = runBlocking { repository.getMessages(chat).first() }

    @Test
    fun `marking his message as a command changes its badge and leaves everything else as it was`() = runBlocking {
        repository.insertMessage(chat, his)
        repository.insertMessage(chat, announcement)

        assertTrue(repository.remarkMessage(chat, his.copy(modelBadge = "command")))

        assertEquals(listOf(his.copy(modelBadge = "command"), announcement), rows())
    }

    @Test
    fun `an edit of a message that was marked still removes the rows the app wrote after it`() = runBlocking {
        repository.insertMessage(chat, his)
        repository.insertMessage(chat, announcement)
        repository.remarkMessage(chat, his.copy(modelBadge = "command"))

        repository.deleteMessageAndAfter(chat, his.id)

        assertEquals(emptyList<ChatMessage>(), rows())
    }

    @Test
    fun `storing the row again is what moved it behind the app's row`() = runBlocking {
        // What marking used to do, kept here so that the reason for the update stays visible.
        repository.insertMessage(chat, his)
        repository.insertMessage(chat, announcement)
        repository.insertMessage(chat, his.copy(modelBadge = "command"))

        repository.deleteMessageAndAfter(chat, his.id)

        assertEquals(listOf(announcement), rows())
    }

    @Test
    fun `a secret leaves the row with the badge, in place`() = runBlocking {
        repository.insertMessage(chat, his.copy(text = "save my door code 4471 as a secret"))
        repository.insertMessage(chat, announcement)

        repository.remarkMessage(chat, his.copy(modelBadge = "secret", text = "(a secret, kept in the phone's secure store)"))

        val stored = rows()
        assertEquals("(a secret, kept in the phone's secure store)", stored.first().text)
        assertEquals("secret", stored.first().modelBadge)
        assertFalse(stored.joinToString { it.text }.contains("4471"))
    }

    @Test
    fun `a message he has deleted is not brought back, and one in another chat is not touched`() = runBlocking {
        repository.insertMessage(chat, his)
        repository.clearSession(chat)
        assertFalse(repository.remarkMessage(chat, his.copy(modelBadge = "command")))
        assertEquals(emptyList<ChatMessage>(), rows())

        val other = repository.createSession("other")
        repository.insertMessage(other, his)
        assertFalse(repository.remarkMessage(chat, his.copy(modelBadge = "command")))
        assertEquals("said", repository.getMessages(other).first().single().modelBadge)
    }
}
