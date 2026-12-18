package com.vnrvjiet.attendancemonitor.ui.screens.statistics

import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.AttendanceRules
import com.vnrvjiet.attendancemonitor.util.TimeUtils
import java.time.Instant
import java.time.ZoneId

internal data class LeaveSelection(val periodIds: Set<Long>? = null) {
    fun includes(id: Long) = periodIds == null || id in periodIds
}

internal data class ForecastPeriod(val id: Long, val label: String, val selectable: Boolean, val selected: Boolean)
internal data class ForecastDay(val date: Long, val periods: List<ForecastPeriod>)
internal data class SubjectForecast(val name: String, val current: Double?, val projected: Double, val belowThreshold: Boolean)
internal data class LeaveForecastUiState(
    val current: Double?, val projected: Double?, val missedUnits: Long, val minimum: Double,
    val days: List<ForecastDay>, val subjects: List<SubjectForecast>
)

private data class Totals(var attended: Long = 0, var conducted: Long = 0) {
    fun percentage(): Double? = if (conducted == 0L) null else attended.toDouble() / conducted * 100
}

internal fun calculateLeaveForecast(
    remote: List<EduPrimeAttendanceEntity>,
    timetable: List<TimetableEntryEntity>,
    subjects: List<SubjectEntity>,
    records: List<AttendanceRecordEntity>,
    selections: Map<Long, LeaveSelection>,
    names: Map<String, String>,
    nowMillis: Long,
    zone: ZoneId,
    minimum: Double = AttendanceRules.MINIMUM_PERCENT
): LeaveForecastUiState {
    val now = Instant.ofEpochMilli(nowMillis)
    val today = now.atZone(zone).toLocalDate()
    val byId = subjects.associateBy { it.id }
    val active = timetable.filter { it.archiveId == null }.groupBy { it.dayOfWeek }
    val recorded = records.map { it.date to it.timetableEntryId }.toSet()
    val official = AttendanceRules.officialTotals(remote, subjects)
    val byCode = official.associateBy { it.subjectCode }
    val current = official.associate { it.subjectCode to Totals(it.attendedClasses.toLong(), it.conductedClasses.toLong()) }
    val projected = current.mapValues { it.value.copy() }.toMutableMap()
    val dates = selections.keys.filter { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() >= today }.sorted()
    val days = mutableListOf<ForecastDay>()
    val affected = linkedMapOf<String, String>()
    var missed = 0L
    var date = today
    val last = dates.lastOrNull()?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    while (last != null && date <= last) {
        val startOfDay = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val selection = selections[startOfDay]
        val periods = active[date.dayOfWeek.value].orEmpty().sortedBy { TimeUtils.parsePeriodTime(it.startTime) }
        val options = periods.map { entry ->
            val subject = byId[entry.subjectId]
            val code = subject?.subjectCode
            val units = AttendanceRules.units(entry)
            val endMinutes = TimeUtils.parsePeriodTime(entry.endTime)
            val end = endMinutes?.let { date.atStartOfDay().plusMinutes(it.toLong()).atZone(zone).toInstant() }
            val portalCovered = code?.let { byCode[it]?.lastSyncedAt } ?: 0L
            val selectable = AttendanceRules.eligible(entry, subject) && units > 0 && end != null &&
                end > now && end.toEpochMilli() > portalCovered && (startOfDay to entry.id) !in recorded
            val absent = selectable && selection?.includes(entry.id) == true
            if (selectable && code != null) {
                val totals = projected.getOrPut(code) { Totals() }
                totals.conducted += units.toLong()
                if (absent) {
                    missed += units.toLong()
                    affected[code] = names[code] ?: subject.subjectName
                } else {
                    totals.attended += units.toLong()
                }
            }
            val name = code?.let { names[it] } ?: subject?.subjectName ?: entry.customName ?: "Scheduled period"
            ForecastPeriod(entry.id, "$name · ${entry.startTime}–${entry.endTime}", selectable, absent)
        }
        if (selection != null) days.add(ForecastDay(startOfDay, options))
        date = date.plusDays(1)
    }
    fun overall(totals: Collection<Totals>) =
        Totals(totals.sumOf { it.attended }, totals.sumOf { it.conducted }).percentage()
    return LeaveForecastUiState(
        overall(current.values), overall(projected.values), missed, minimum, days,
        affected.map { (code, name) ->
            val prediction = checkNotNull(projected.getValue(code).percentage())
            SubjectForecast(name, current[code]?.percentage(), prediction, prediction < minimum)
        }
    )
}
