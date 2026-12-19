package com.vnrvjiet.attendancemonitor

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SemesterMigrationTest {
    @Test
    fun populatedSupportedVersionsMigrateWithoutLosingRelationships() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (version in 5..8) {
            val name = "semester_migration_${version}_${System.nanoTime()}"
            val directory = checkNotNull(context.getDatabasePath(name).parentFile)
            check(directory.isDirectory || directory.mkdirs()) { "Unable to create the migration fixture directory" }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                    override fun onConfigure(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(true)
                    }

                    override fun onCreate(db: SupportSQLiteDatabase) = createLegacy(db, version)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Fixture only")
                }).build()
            FrameworkSQLiteOpenHelperFactory().create(configuration).use { helper ->
                assertEquals(version, helper.writableDatabase.version)
            }
            val database = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_5_6, AppDatabase.MIGRATION_6_7,
                    AppDatabase.MIGRATION_7_9, AppDatabase.MIGRATION_8_9).build()
            try {
                val entries = database.timetableDao().getAllTimetableEntriesList()
                assertEquals(12L, entries.single { it.id == 4L }.subjectId)
                if (version == 8) {
                    assertNull(entries.single { it.id == 5L }.subjectId)
                    assertEquals("Lunch", entries.single { it.id == 5L }.customName)
                    assertFalse(entries.single { it.id == 5L }.isAttendanceTracked)
                }
                val record = database.attendanceDao().getAllRecordsList().single()
                assertEquals(99L, record.id)
                assertEquals(4L, record.timetableEntryId)
                assertEquals("Legacy remark", record.remarks)
                assertEquals(if (version >= 7) "Evidence" else null, record.verificationMessage)
                assertEquals("mapped", database.subjectMappingDao().getAllMappingsList().single().subjectName)
                val snapshots = database.attendanceSnapshotDao().getAllSnapshotsList()
                if (version >= 6) assertEquals(2, snapshots.single().conductedClasses)
                else assertTrue(snapshots.isEmpty())
                database.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally {
                database.close()
                context.deleteDatabase(name)
            }
        }
    }

    private fun createLegacy(db: SupportSQLiteDatabase, version: Int) {
        db.execSQL("CREATE TABLE subjects (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, subjectCode TEXT NOT NULL, subjectName TEXT NOT NULL, facultyName TEXT NOT NULL, roomNumber TEXT NOT NULL, color INTEGER NOT NULL, isAttendanceSubject INTEGER NOT NULL)")
        val timetableColumns = if (version < 8) "subjectId INTEGER NOT NULL" else "subjectId INTEGER, customName TEXT, isAttendanceTracked INTEGER NOT NULL"
        db.execSQL("CREATE TABLE timetable (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, dayOfWeek INTEGER NOT NULL, startTime TEXT NOT NULL, endTime TEXT NOT NULL, $timetableColumns, FOREIGN KEY(subjectId) REFERENCES subjects(id) ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX index_timetable_subjectId ON timetable(subjectId)")
        val messageColumn = if (version >= 7) "verificationMessage TEXT," else ""
        db.execSQL("CREATE TABLE attendance_records (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date INTEGER NOT NULL, timetableEntryId INTEGER NOT NULL, status TEXT NOT NULL, syncStatus TEXT NOT NULL, verificationState TEXT NOT NULL, remarks TEXT, lastModified INTEGER NOT NULL, $messageColumn FOREIGN KEY(timetableEntryId) REFERENCES timetable(id) ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX index_attendance_records_timetableEntryId ON attendance_records(timetableEntryId)")
        db.execSQL("CREATE TABLE eduprime_attendance (subjectCode TEXT PRIMARY KEY NOT NULL, subjectName TEXT, conductedClasses INTEGER NOT NULL, attendedClasses INTEGER NOT NULL, attendancePercentage REAL NOT NULL, lastSyncedAt INTEGER NOT NULL)")
        if (version >= 6) db.execSQL("CREATE TABLE attendance_snapshots (subjectCode TEXT PRIMARY KEY NOT NULL, conductedClasses INTEGER NOT NULL, attendedClasses INTEGER NOT NULL, lastUpdated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE subject_mappings (subjectCode TEXT PRIMARY KEY NOT NULL, subjectName TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE notifications (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, message TEXT NOT NULL, type TEXT NOT NULL, timestamp INTEGER NOT NULL, isRead INTEGER NOT NULL)")
        db.execSQL("INSERT INTO subjects VALUES (12, 'OLD', 'Subject', '', '', 0, 1)")
        if (version < 8) db.execSQL("INSERT INTO timetable VALUES (4, 1, '10:00 AM', '11:00 AM', 12)")
        else {
            db.execSQL("INSERT INTO timetable VALUES (4, 1, '10:00 AM', '11:00 AM', 12, NULL, 1)")
            db.execSQL("INSERT INTO timetable VALUES (5, 1, '12:00 PM', '01:00 PM', NULL, 'Lunch', 0)")
        }
        val messageValue = if (version >= 7) ", 'Evidence'" else ""
        db.execSQL("INSERT INTO attendance_records VALUES (99, 1, 4, 'PRESENT', 'PENDING', 'VERIFIED', 'Legacy remark', 2$messageValue)")
        db.execSQL("INSERT INTO subject_mappings VALUES ('OLD', 'mapped', 1, 2)")
        if (version >= 6) db.execSQL("INSERT INTO attendance_snapshots VALUES ('OLD', 2, 1, 2)")
    }
}
