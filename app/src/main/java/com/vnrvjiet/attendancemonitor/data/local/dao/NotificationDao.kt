package com.vnrvjiet.attendancemonitor.data.local.dao

import androidx.room.*
import com.vnrvjiet.attendancemonitor.data.local.entity.NotificationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface NotificationDao {
    @Query("SELECT * FROM notifications ORDER BY timestamp DESC")
    fun getAllNotifications(): Flow<List<NotificationEntity>>

    @Query("SELECT COUNT(*) FROM notifications WHERE isRead = 0")
    fun getUnreadCount(): Flow<Int>

    @Query("SELECT * FROM notifications WHERE title = :title AND message = :message AND isRead = 0 ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestUnreadByTitleAndMessage(title: String, message: String): NotificationEntity?

    @Query("SELECT COUNT(*) FROM notifications WHERE type = 'SYNC_FAILED' AND title = :title AND message = :message")
    suspend fun countMatchingSyncFailures(title: String, message: String): Int

    @Query("DELETE FROM notifications WHERE type = 'SYNC_FAILED'")
    suspend fun clearSyncFailures(): Int

    @Transaction
    suspend fun recordSyncFailure(notification: NotificationEntity): Boolean {
        if (countMatchingSyncFailures(notification.title, notification.message) > 0) return false
        clearSyncFailures()
        insertNotification(notification)
        return true
    }

    @Update
    suspend fun updateNotification(notification: NotificationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNotification(notification: NotificationEntity)

    @Query("UPDATE notifications SET isRead = 1 WHERE id = :id")
    suspend fun markAsRead(id: Long)

    @Query("UPDATE notifications SET isRead = 1")
    suspend fun markAllAsRead()

    @Delete
    suspend fun deleteNotification(notification: NotificationEntity)

    @Query("UPDATE notifications SET isRead = 1 WHERE type IN ('VERIFIED', 'MISMATCH', 'EDUPRIME_UPDATE')")
    suspend fun resolveSemesterNotifications()

    @Query("DELETE FROM notifications")
    suspend fun deleteAll()
}
