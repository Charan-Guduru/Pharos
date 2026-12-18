package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.local.entity.EduPrimeAttendanceEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class AttendanceDay(val date: String, val zoneId: String) {
    fun millisUntilNextDay(nowMillis: Long): Long =
        (LocalDate.parse(date).plusDays(1).atStartOfDay(ZoneId.of(zoneId)).toInstant().toEpochMilli() - nowMillis)
            .coerceAtLeast(1L)

    companion object {
        fun at(nowMillis: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): AttendanceDay =
            AttendanceDay(Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString(), zone.id)
    }
}

internal data class DailyAttendanceTotals(val attended: Int, val conducted: Int)

internal data class DailyAttendanceBaseline(
    val day: AttendanceDay,
    val cacheTimestamp: Long,
    val totals: Map<String, DailyAttendanceTotals>,
    val generation: Long = 0
) {
    fun changesFor(day: AttendanceDay, cache: List<EduPrimeAttendanceEntity>): List<EduPrimeAttendanceEntity> {
        if (this.day != day || cache.timestamp() <= cacheTimestamp) return emptyList()
        return cache.filter { entry ->
            totals[entry.subjectCode]?.let { old -> old != entry.dailyTotals() } == true
        }
    }

    companion object {
        fun forDay(
            existing: DailyAttendanceBaseline?,
            day: AttendanceDay,
            cache: List<EduPrimeAttendanceEntity>
        ): DailyAttendanceBaseline = existing?.takeIf { it.day == day } ?: capture(day, cache)

        fun acknowledge(
            expected: AttendanceDay,
            expectedCacheTimestamp: Long,
            day: AttendanceDay,
            cache: List<EduPrimeAttendanceEntity>
        ): DailyAttendanceBaseline? =
            if (expected == day && expectedCacheTimestamp == cache.timestamp()) capture(day, cache) else null

        fun capture(day: AttendanceDay, cache: List<EduPrimeAttendanceEntity>) = DailyAttendanceBaseline(
            day,
            cache.timestamp(),
            cache.associate { it.subjectCode to it.dailyTotals() }
        )
    }
}

internal fun List<EduPrimeAttendanceEntity>.timestamp(): Long = maxOfOrNull { it.lastSyncedAt } ?: 0L

private fun EduPrimeAttendanceEntity.dailyTotals() = DailyAttendanceTotals(attendedClasses, conductedClasses)
