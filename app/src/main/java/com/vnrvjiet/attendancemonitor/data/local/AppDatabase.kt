package com.vnrvjiet.attendancemonitor.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.migration.Migration
import com.vnrvjiet.attendancemonitor.data.local.dao.AttendanceDao
import com.vnrvjiet.attendancemonitor.data.local.dao.AttendanceSnapshotDao
import com.vnrvjiet.attendancemonitor.data.local.dao.EduPrimeAttendanceDao
import com.vnrvjiet.attendancemonitor.data.local.dao.NotificationDao
import com.vnrvjiet.attendancemonitor.data.local.dao.SemesterDao
import com.vnrvjiet.attendancemonitor.data.local.dao.SubjectDao
import com.vnrvjiet.attendancemonitor.data.local.dao.SubjectMappingDao
import com.vnrvjiet.attendancemonitor.data.local.dao.TimetableDao
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceSnapshotEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.EduPrimeAttendanceEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.NotificationEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SemesterArchiveEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SemesterStateEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectMappingEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [
        SubjectEntity::class,
        TimetableEntryEntity::class,
        AttendanceRecordEntity::class,
        EduPrimeAttendanceEntity::class,
        SubjectMappingEntity::class,
        NotificationEntity::class,
        AttendanceSnapshotEntity::class,
        SemesterStateEntity::class,
        SemesterArchiveEntity::class
    ],
    version = AppDatabase.SCHEMA_VERSION,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun semesterDao(): SemesterDao
    abstract fun subjectDao(): SubjectDao
    abstract fun timetableDao(): TimetableDao
    abstract fun attendanceDao(): AttendanceDao
    abstract fun eduPrimeAttendanceDao(): EduPrimeAttendanceDao
    abstract fun subjectMappingDao(): SubjectMappingDao
    abstract fun notificationDao(): NotificationDao
    abstract fun attendanceSnapshotDao(): AttendanceSnapshotDao

    companion object {
        const val SCHEMA_VERSION = 9

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "attendance_db"
                )
                .addMigrations(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_9, MIGRATION_8_9)
                .addCallback(DatabaseCallback())
                .build()
                INSTANCE = instance
                instance
            }
        }

        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `attendance_snapshots` (" +
                            "`subjectCode` TEXT NOT NULL, " +
                            "`conductedClasses` INTEGER NOT NULL, " +
                            "`attendedClasses` INTEGER NOT NULL, " +
                            "`lastUpdated` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`subjectCode`))"
                )
            }
        }
        
        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `attendance_records` ADD COLUMN `verificationMessage` TEXT")
            }
        }
        
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Create the new table
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `timetable_new` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`dayOfWeek` INTEGER NOT NULL, " +
                            "`startTime` TEXT NOT NULL, " +
                            "`endTime` TEXT NOT NULL, " +
                            "`subjectId` INTEGER, " +
                            "`customName` TEXT, " +
                            "`isAttendanceTracked` INTEGER NOT NULL DEFAULT 1, " +
                            "FOREIGN KEY(`subjectId`) REFERENCES `subjects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                
                // Copy data from the old table
                db.execSQL(
                    "INSERT INTO `timetable_new` (`id`, `dayOfWeek`, `startTime`, `endTime`, `subjectId`, `customName`, `isAttendanceTracked`) " +
                            "SELECT `id`, `dayOfWeek`, `startTime`, `endTime`, `subjectId`, NULL, 1 FROM `timetable`"
                )
                
                // Drop the old table
                db.execSQL("DROP TABLE `timetable`")
                
                // Rename the new table
                db.execSQL("ALTER TABLE `timetable_new` RENAME TO `timetable`")
                
                // Recreate the index
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_timetable_subjectId` ON `timetable` (`subjectId`)")
            }
        }

        internal val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE subjects ADD COLUMN archiveId INTEGER")
                db.execSQL("ALTER TABLE timetable ADD COLUMN archiveId INTEGER")
                db.execSQL("CREATE TABLE semester_state (id INTEGER NOT NULL PRIMARY KEY, generation INTEGER NOT NULL, portalId TEXT, candidateKey TEXT, candidateJson TEXT, postponed INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE semester_archives (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, archivedAt INTEGER NOT NULL, portalId TEXT, cumulativeJson TEXT NOT NULL, mappingsJson TEXT NOT NULL, snapshotsJson TEXT NOT NULL)")
            }
        }

        internal val MIGRATION_7_9 = object : Migration(7, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE timetable_copy (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, dayOfWeek INTEGER NOT NULL, startTime TEXT NOT NULL, endTime TEXT NOT NULL, subjectId INTEGER, customName TEXT, isAttendanceTracked INTEGER NOT NULL, FOREIGN KEY(subjectId) REFERENCES subjects(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("INSERT INTO timetable_copy (id, dayOfWeek, startTime, endTime, subjectId, isAttendanceTracked) SELECT id, dayOfWeek, startTime, endTime, subjectId, 1 FROM timetable")
                val recordColumns = "id, date, timetableEntryId, status, syncStatus, verificationState, verificationMessage, remarks, lastModified"
                db.execSQL("CREATE TABLE attendance_copy AS SELECT $recordColumns FROM attendance_records")
                val timetableColumns = "id, dayOfWeek, startTime, endTime, subjectId"
                for ((source, copy, columns) in listOf(
                    Triple("timetable", "timetable_copy", timetableColumns),
                    Triple("attendance_records", "attendance_copy", recordColumns)
                )) {
                    db.query("SELECT $columns FROM $source EXCEPT SELECT $columns FROM $copy").use {
                        check(!it.moveToFirst()) { "Incomplete semester migration copy" }
                    }
                }
                db.query("SELECT 1 FROM attendance_copy WHERE NOT EXISTS (SELECT 1 FROM timetable_copy WHERE id = attendance_copy.timetableEntryId)").use {
                    check(!it.moveToFirst()) { "Invalid attendance reference in semester migration" }
                }
                db.execSQL("DROP TABLE attendance_records")
                db.execSQL("DROP TABLE timetable")
                db.execSQL("ALTER TABLE timetable_copy RENAME TO timetable")
                db.execSQL("CREATE TABLE attendance_records (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date INTEGER NOT NULL, timetableEntryId INTEGER NOT NULL, status TEXT NOT NULL, syncStatus TEXT NOT NULL, verificationState TEXT NOT NULL, verificationMessage TEXT, remarks TEXT, lastModified INTEGER NOT NULL, FOREIGN KEY(timetableEntryId) REFERENCES timetable(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("INSERT INTO attendance_records ($recordColumns) SELECT $recordColumns FROM attendance_copy")
                db.execSQL("CREATE INDEX index_timetable_subjectId ON timetable(subjectId)")
                db.execSQL("CREATE INDEX index_attendance_records_timetableEntryId ON attendance_records(timetableEntryId)")
                MIGRATION_8_9.migrate(db)
                db.query("PRAGMA foreign_key_check").use {
                    check(!it.moveToFirst()) { "Invalid foreign key after semester migration" }
                }
                db.query("SELECT $recordColumns FROM attendance_copy EXCEPT SELECT $recordColumns FROM attendance_records").use {
                    check(!it.moveToFirst()) { "Attendance did not survive semester migration" }
                }
                db.execSQL("DROP TABLE attendance_copy")
            }
        }

        private class DatabaseCallback : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                // No prepopulation for production/user-configurable timetable
            }
        }
    }
}
