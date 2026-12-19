package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import java.util.Locale
import java.util.UUID

internal data class ScanBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2
    val width get() = right - left
    val height get() = bottom - top
}

internal data class ScanWord(val text: String, val box: ScanBox, val line: Int)
internal data class ScanRule(val at: Double, val from: Double, val to: Double)
internal data class ScanGrid(val horizontal: List<ScanRule>, val vertical: List<ScanRule>)

internal data class ScannedColumn(val start: Int?, val end: Int?, val source: String) {
    val valid get() = start != null && end != null && start < end
}

internal sealed interface ScanAssignment {
    data class Subject(val id: Long) : ScanAssignment
    data class Event(val name: String) : ScanAssignment
    data object Ignore : ScanAssignment
}

internal data class ScanSubject(
    val id: Long, val code: String, val name: String, val originalName: String, val tracked: Boolean
)

internal data class DraftTimetableEntry(
    val day: Int,
    val text: String,
    val firstColumn: Int? = null,
    val lastColumn: Int? = firstColumn,
    val explicitTime: ScannedColumn? = null,
    val confirmSpan: Boolean = false,
    val override: ScanAssignment? = null,
    val id: String = UUID.randomUUID().toString(),
    val sourceText: String = text
) {
    val key get() = scannedSubjectKey(text)
}

internal enum class CellRepairKind { StackedText, RomanSuffix }
internal data class CellRepair(val key: String, val box: ScanBox, val text: String, val kind: CellRepairKind)

internal data class ScanTable(
    val days: List<Int>,
    val columns: List<ScannedColumn>,
    val entries: List<DraftTimetableEntry>,
    val notes: List<String> = emptyList(),
    val repairZones: List<CellRepair> = emptyList()
) {
    // A correction at either endpoint automatically applies to every cell spanning that column.
    fun time(entry: DraftTimetableEntry): ScannedColumn {
        entry.explicitTime?.let { return it }
        val first = entry.firstColumn
        val last = entry.lastColumn
        if (first == null || last == null || first !in columns.indices || last !in first..columns.lastIndex) {
            return ScannedColumn(null, null, "")
        }
        val covered = columns.subList(first, last + 1)
        val contiguous = covered.all { it.valid } && covered.zipWithNext().all { (a, b) -> a.end == b.start }
        return ScannedColumn(covered.first().start, covered.last().end, "").let {
            if (contiguous) it else it.copy(end = null)
        }
    }
}

internal data class ScanSuggestion(
    val automatic: ScanAssignment? = null,
    val candidates: List<ScanSubject> = emptyList(),
    val eventSuggested: Boolean = false,
    val explanation: String = "Choose a classification."
)

internal data class ScreenshotDraft(
    val generation: Long,
    val table: ScanTable,
    val subjects: List<ScanSubject>,
    val suggestions: Map<String, ScanSuggestion>,
    val confirmed: Map<String, ScanAssignment> = emptyMap()
) {
    fun assignment(entry: DraftTimetableEntry) =
        (entry.override ?: confirmed[entry.key] ?: suggestions[entry.key]?.automatic)
            ?.takeUnless { it is ScanAssignment.Subject && subject(it.id) == null }

    fun subject(id: Long) = subjects.firstOrNull { it.id == id }

    fun mappingGroups() = table.entries.filter { it.override == null }.groupBy { it.key }
        .filterValues { group -> group.first().let { assignment(it) == null || it.key in confirmed } }

    fun rows(): List<ReviewPeriod> {
        val rows = table.entries.filter { assignment(it) != ScanAssignment.Ignore }.map { entry ->
            val time = table.time(entry)
            val assignment = assignment(entry)
            val subject = (assignment as? ScanAssignment.Subject)?.let { subject(it.id) }
            val name = when (assignment) {
                is ScanAssignment.Event -> assignment.name
                is ScanAssignment.Subject -> subject?.name
                else -> null
            }
            ReviewPeriod(entry, time, name, name.isNullOrBlank(),
                !time.valid || entry.confirmSpan || entry.day !in 1..6, overlap = false)
        }
        return rows.map { row ->
            row.copy(overlap = row.time.valid && rows.any { other ->
                row.entry.id != other.entry.id && row.entry.day == other.entry.day &&
                    other.time.valid && overlaps(row.time, other.time)
            })
        }.sortedWith(compareBy({ it.entry.day }, { it.time.start ?: Int.MAX_VALUE }))
    }

    fun entities(): List<TimetableEntryEntity>? {
        val rows = rows()
        if (rows.isEmpty() || rows.any { it.blocked }) return null
        return rows.map { row ->
            val entry = row.entry
            val assignment = checkNotNull(assignment(entry))
            val subject = (assignment as? ScanAssignment.Subject)?.let { checkNotNull(subject(it.id)) }
            TimetableEntryEntity(
                dayOfWeek = entry.day, startTime = TimetableTimes.display(checkNotNull(row.time.start)),
                endTime = TimetableTimes.display(checkNotNull(row.time.end)), subjectId = subject?.id,
                customName = (assignment as? ScanAssignment.Event)?.name,
                isAttendanceTracked = subject?.tracked == true
            )
        }
    }
}

internal data class ReviewPeriod(
    val entry: DraftTimetableEntry, val time: ScannedColumn, val name: String?,
    val unresolved: Boolean, val timingIssue: Boolean, val overlap: Boolean
) {
    val blocked get() = unresolved || timingIssue || overlap
    val unusual get() = time.start?.let { it !in 540..1080 } == true
}

internal fun overlaps(first: ScannedColumn, second: ScannedColumn): Boolean =
    first.valid && second.valid && first.start!! < second.end!! && second.start!! < first.end!!

internal fun scannedSubjectKey(text: String): String = text.uppercase(Locale.ROOT)
    .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
    .let { key ->
        val words = key.split(' ')
        if (words.size > 1 && words.all { it.length == 1 && it[0].isLetter() }) words.joinToString("") else key
    }
