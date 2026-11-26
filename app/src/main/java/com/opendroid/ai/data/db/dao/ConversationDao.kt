package com.opendroid.ai.data.db.dao

import androidx.room.*
import com.opendroid.ai.data.db.entities.ConversationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY timestamp ASC")
    fun getAllConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getLastMessages(limit: Int): List<ConversationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ConversationEntity)

    /**
     * Changes the badge and the text of a stored message where it stands. [insertMessage]
     * replaces the row, which moves it to the end of the insertion order that
     * [deleteMessageAndAfter] goes by; this keeps the row's place. Returns how many rows
     * were changed: 0 when the message is no longer there.
     */
    @Query("UPDATE conversations SET modelBadge = :modelBadge, text = :text WHERE id = :messageId AND sessionId = :sessionId")
    suspend fun updateBadgeAndText(sessionId: String, messageId: String, modelBadge: String?, text: String): Int

    @Query("DELETE FROM conversations")
    suspend fun clearAll()

    /** Messages of a single chat session, oldest first, reactive to inserts/deletes. */
    @Query("SELECT * FROM conversations WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getMessagesForSession(sessionId: String): Flow<List<ConversationEntity>>

    /** Newest-first, capped at [limit]; callers wanting chronological order should reverse it. */
    @Query("SELECT * FROM conversations WHERE sessionId = :sessionId ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getLastMessagesForSession(sessionId: String, limit: Int): List<ConversationEntity>

    /**
     * Messages of every chat that are newer than [sinceMillis], oldest first, at most
     * [limit] of them. Read by time and not by chat, so that nothing is missed because
     * it was said in another chat or because many rows were written after it.
     */
    @Query("SELECT * FROM conversations WHERE timestamp > :sinceMillis ORDER BY timestamp ASC, rowid ASC LIMIT :limit")
    suspend fun getMessagesSince(sinceMillis: Long, limit: Int): List<ConversationEntity>

    /**
     * Whether any chat holds a message that is not the owner's and carries [badge], or a
     * badge that starts with it and a space ("Yume", "Yume (stopped)"). Only a yes or no
     * is read: no text of any message.
     */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM conversations WHERE sender != 'USER' " +
            "AND (modelBadge = :badge OR substr(modelBadge, 1, length(:badge) + 1) = :badge || ' '))"
    )
    suspend fun hasMessageUnderBadge(badge: String): Boolean

    /** The same for the messages of one chat. */
    @Query(
        "SELECT * FROM conversations WHERE sessionId = :sessionId AND timestamp > :sinceMillis " +
            "ORDER BY timestamp ASC, rowid ASC LIMIT :limit"
    )
    suspend fun getSessionMessagesSince(sessionId: String, sinceMillis: Long, limit: Int): List<ConversationEntity>

    /** Newest-first: the [limit] messages of one chat that are no newer than [untilMillis]. */
    @Query(
        "SELECT * FROM conversations WHERE sessionId = :sessionId AND timestamp <= :untilMillis " +
            "ORDER BY timestamp DESC, rowid DESC LIMIT :limit"
    )
    suspend fun getSessionMessagesUntil(sessionId: String, untilMillis: Long, limit: Int): List<ConversationEntity>

    /**
     * The messages of one chat that were inserted after [messageId] and are newer than
     * [sinceMillis], oldest first: what [deleteMessageAndAfter] is about to delete with
     * that message, without the message itself.
     */
    @Query(
        """
        SELECT * FROM conversations
        WHERE sessionId = :sessionId AND timestamp > :sinceMillis
        AND rowid > (
            SELECT rowid FROM conversations WHERE id = :messageId AND sessionId = :sessionId
        )
        ORDER BY timestamp ASC, rowid ASC LIMIT :limit
        """
    )
    suspend fun getSessionMessagesAfter(
        sessionId: String,
        messageId: String,
        sinceMillis: Long,
        limit: Int
    ): List<ConversationEntity>

    /** Deletes a single message by id, regardless of which session it belongs to. */
    @Query("DELETE FROM conversations WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)

    /**
     * Deletes [messageId] together with every message inserted after it in
     * [sessionId] (by insertion order, i.e. SQLite rowid). This is the
     * "edit and resend" primitive: drop the edited message and every reply
     * that followed it so the edited text can be resubmitted as a new turn.
     */
    @Query(
        """
        DELETE FROM conversations
        WHERE sessionId = :sessionId
        AND rowid >= (
            SELECT rowid FROM conversations WHERE id = :messageId AND sessionId = :sessionId
        )
        """
    )
    suspend fun deleteMessageAndAfter(sessionId: String, messageId: String)

    /** Clears every message of a single session, leaving other sessions untouched. */
    @Query("DELETE FROM conversations WHERE sessionId = :sessionId")
    suspend fun clearSession(sessionId: String)
}
