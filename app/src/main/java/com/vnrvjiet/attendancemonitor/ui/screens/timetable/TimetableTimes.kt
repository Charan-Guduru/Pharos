package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import java.util.Locale

internal object TimetableTimes {
    private const val MINUTES_PER_DAY = 24 * 60
    private val format = Regex("""(\p{Nd}{1,2}):(\p{Nd}{2})\s+(AM|PM)""", RegexOption.IGNORE_CASE)
    private val commonMinutes = listOf(0, 40)

    fun parse(text: String): Int? {
        val match = format.matchEntire(text.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val minute = match.groupValues[2].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        return (hour % 12) * 60 + minute + if (match.groupValues[3].equals("PM", true)) 720 else 0
    }

    fun display(minutes: Int): String = String.format(
        Locale.ROOT, "%02d:%02d %s", hourOnWheel(minutes), minutes % 60, if (minutes >= 720) "PM" else "AM"
    )

    fun hourOnWheel(minutes: Int): Int = (minutes / 60 % 12).let { if (it == 0) 12 else it }

    fun minuteOptions(expanded: Boolean, retainedMinute: Int): List<Int> =
        if (expanded) (0..59).toList() else (commonMinutes + retainedMinute).distinct().sorted()

    fun isUnusualStart(time: String): Boolean = parse(time)?.let { it !in 540..1080 } == true

    data class PeriodDefaults(val start: String, val end: String)

    fun defaults(existing: TimetableEntryEntity?, day: Int, timetable: List<TimetableEntryEntity>): PeriodDefaults {
        if (existing != null) return PeriodDefaults(existing.startTime, existing.endTime)
        val start = timetable.asSequence()
            .filter { it.dayOfWeek == day && it.archiveId == null }
            .mapNotNull { validRange(it.startTime, it.endTime)?.second }
            .maxOrNull() ?: 540
        val end = start + 60
        return PeriodDefaults(display(start), if (end < MINUTES_PER_DAY) display(end) else "")
    }

    fun validationError(
        start: String, end: String, day: Int, timetable: List<TimetableEntryEntity>, editingId: Long? = null
    ): String? {
        val range = validRange(start, end) ?: return "Choose valid times with the end after the start on the same day."
        if (timetable.any { entry ->
                entry.archiveId == null && entry.dayOfWeek == day && entry.id != editingId &&
                    validRange(entry.startTime, entry.endTime)?.let { other ->
                        range.first < other.second && other.first < range.second
                    } == true
            }) return "This period overlaps another period on the selected day."
        return null
    }

    private fun validRange(start: String, end: String): Pair<Int, Int>? {
        val first = parse(start) ?: return null
        val last = parse(end) ?: return null
        return if (last > first) first to last else null
    }
}
