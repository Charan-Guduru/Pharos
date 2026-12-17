package com.vnrvjiet.attendancemonitor

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.repository.NotificationRepository
import com.vnrvjiet.attendancemonitor.data.repository.SyncFailure
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncFailureNotificationTest {
    @Test
    fun deduplicatesEvenAfterReadAndClearsOnlySyncFailuresOnRecovery() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val notifications = NotificationRepository(database.notificationDao())
            notifications.addNotification("Attendance Updated", "An update is available.", "EDUPRIME_UPDATE")
            val message = SyncFailure.NETWORK.message
            assertTrue(notifications.recordSyncFailure(message))
            notifications.markAsRead(notifications.allNotifications.first().single { it.type == "SYNC_FAILED" }.id)
            assertFalse(notifications.recordSyncFailure(message))
            assertEquals(1, notifications.allNotifications.first().count { it.type == "SYNC_FAILED" })
            assertEquals(1, notifications.clearSyncFailures())
            assertEquals(listOf("EDUPRIME_UPDATE"), notifications.allNotifications.first().map { it.type })
            assertTrue(notifications.recordSyncFailure(message))
        } finally {
            database.close()
        }
    }
}
