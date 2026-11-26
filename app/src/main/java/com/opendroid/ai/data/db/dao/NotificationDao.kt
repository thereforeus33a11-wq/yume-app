package com.opendroid.ai.data.db.dao

import androidx.room.*
import com.opendroid.ai.data.db.entities.NotificationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface NotificationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotification(notification: NotificationEntity): Long

    // Filters run in SQL, before the limit, so an older row still appears under its filter.
    @Query("""
        SELECT * FROM notifications
        WHERE (:category IS NULL OR category = :category)
        ORDER BY timestamp DESC
        LIMIT :limit
    """)
    fun getNotificationHistoryFlow(
        category: String?,
        limit: Int
    ): Flow<List<NotificationEntity>>

    @Query("""
        SELECT COUNT(*) AS total,
               COUNT(CASE WHEN category = 'MESSAGE' THEN 1 END) AS messages
        FROM notifications
    """)
    fun getNotificationHistoryStatsFlow(): Flow<NotificationHistoryStats>

    @Query("SELECT * FROM notifications ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentNotifications(limit: Int = 50): List<NotificationEntity>

    @Query("SELECT * FROM notifications WHERE packageName = :packageName ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getNotificationsByApp(packageName: String, limit: Int = 50): List<NotificationEntity>

    @Query("SELECT * FROM notifications WHERE timestamp > :since ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getNotificationsSince(since: Long, limit: Int = 100): List<NotificationEntity>

    @Query("SELECT * FROM notifications WHERE category = 'MESSAGE' AND timestamp > :since ORDER BY timestamp DESC")
    suspend fun getMessageNotificationsSince(since: Long): List<NotificationEntity>

    @Query("UPDATE notifications SET isRead = 1 WHERE id = :id")
    suspend fun markAsRead(id: Long)

    @Query("""
        SELECT packageName, COUNT(*) as count 
        FROM notifications 
        WHERE timestamp > :since 
        GROUP BY packageName 
        ORDER BY count DESC
    """)
    suspend fun getNotificationCountByApp(since: Long): List<AppNotificationCount>

    // Only message and email rows name a sender; other apps' titles are headlines or promos.
    @Query("""
        SELECT contactName, COUNT(*) as count
        FROM notifications
        WHERE contactName IS NOT NULL AND category IN ('MESSAGE', 'EMAIL') AND timestamp > :since
        GROUP BY contactName 
        ORDER BY count DESC 
        LIMIT :limit
    """)
    suspend fun getMostActiveContacts(since: Long, limit: Int = 10): List<ContactNotificationCount>

    @Query("DELETE FROM notifications WHERE timestamp < :olderThan")
    suspend fun deleteOldNotifications(olderThan: Long)

    @Query("SELECT COUNT(*) FROM notifications")
    suspend fun getTotalCount(): Int

    @Delete
    suspend fun deleteNotification(notification: NotificationEntity)

    @Query("DELETE FROM notifications")
    suspend fun clearAll(): Int

    @Query("DELETE FROM notifications WHERE packageName = :packageName")
    suspend fun deleteNotificationsByApp(packageName: String): Int

    @Query("DELETE FROM notifications WHERE id = :id")
    suspend fun deleteNotificationById(id: Long): Int
}

data class NotificationHistoryStats(
    val total: Int,
    val messages: Int
)

data class AppNotificationCount(
    val packageName: String,
    val count: Int
)

data class ContactNotificationCount(
    val contactName: String?,
    val count: Int
)
