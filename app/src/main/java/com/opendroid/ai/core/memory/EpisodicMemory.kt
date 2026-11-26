package com.opendroid.ai.core.memory

import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.repository.ConversationRepository
import com.opendroid.ai.data.repository.LeavingMessages
import com.opendroid.ai.data.repository.SessionMessage
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EpisodicMemory @Inject constructor(
    private val conversationRepository: ConversationRepository
) {
    /** Stores [message] into whichever session is current at call time. */
    suspend fun storeMessage(message: ChatMessage) {
        conversationRepository.insertMessage(message)
    }

    /**
     * Stores [message] into [sessionId] specifically. Use this from a caller that has
     * already pinned a session for a whole task (see AgentLoop) so the write can't drift
     * to whichever chat happens to be current by the time this call actually runs.
     */
    suspend fun storeMessage(message: ChatMessage, sessionId: String) {
        conversationRepository.insertMessage(sessionId, message)
    }

    /**
     * What was written in any chat after [sinceMillis], oldest first and each row with
     * its chat, [limit] rows at most. Unlike [searchLogs] this is read across chats on
     * purpose: it is for a reader that goes by time and must not miss what was said in a
     * chat the owner has since left.
     */
    suspend fun rowsSince(sinceMillis: Long, limit: Int): List<SessionMessage> =
        conversationRepository.getMessagesSince(sinceMillis, limit)

    /**
     * Whether any chat, the ones the owner has since left included, holds a row that is
     * not his and carries [badge] (or that badge with more after a space). Only yes or no.
     */
    suspend fun anyRowUnder(badge: String): Boolean = conversationRepository.hasMessageUnderBadge(badge)

    /** The last [limit] rows of the chat [sessionId] that are no newer than [untilMillis], oldest first. */
    suspend fun rowsUntil(sessionId: String, untilMillis: Long, limit: Int): List<ChatMessage> =
        conversationRepository.getMessagesUntil(sessionId, untilMillis, limit)

    /**
     * Has [keep] called before the rows of a chat, of every chat, or the ones behind a
     * message that is edited and sent again, are deleted for good, with a way to read
     * the rows that are going. One listener at a time.
     */
    fun beforeRowsGo(keep: suspend (LeavingMessages) -> Unit) {
        conversationRepository.beforeMessagesGo = keep
    }

    /**
     * Searches the current session's recent history only - chats are independent
     * conversations, so a search here deliberately does not bleed across chats.
     */
    suspend fun searchLogs(query: String): List<ChatMessage> {
        return conversationRepository.getLastMessages(100).filter {
            it.text.contains(query, ignoreCase = true)
        }
    }
}
