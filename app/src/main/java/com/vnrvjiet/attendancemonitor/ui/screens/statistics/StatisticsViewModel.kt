package com.vnrvjiet.attendancemonitor.ui.screens.statistics

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.EduPrimeAttendanceEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.TimetableEntryEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.AttendanceRecordEntity
import com.vnrvjiet.attendancemonitor.data.model.AttendanceRules
import com.vnrvjiet.attendancemonitor.data.model.AttendanceStatus
import kotlinx.coroutines.delay
import java.time.ZoneId
import com.vnrvjiet.attendancemonitor.data.repository.*
import kotlinx.coroutines.flow.*
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

data class StatisticsUiState(
    val overallPercentage: Float = 0f,
    val totalConducted: Int = 0,
    val totalAttended: Int = 0,
    val classesChange: Int = 0,
    val isLead: Boolean = true,
    val riskLevel: String = "SAFE",
    val lastSyncFormatted: String = "Never",
    val localAbsences: Int = 0,
    val localHolidays: Int = 0,
    val safeLeave75: Int = 0,
    val safeLeave80: Int = 0,
    val classesNeeded75: Int = 0,
    val classesNeeded80: Int = 0,
    val subjectStats: List<SubjectStatUiModel> = emptyList(),
    val isEmpty: Boolean = true
)

data class SubjectStatUiModel(
    val subjectName: String,
    val subjectCode: String,
    val percentage: Int,
    val attended: Int,
    val conducted: Int,
    val color: Int,
    val status: String
)

class StatisticsViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val subjectRepo = RoomSubjectRepository(db.subjectDao())
    private val timetableRepo = RoomTimetableRepository(db)
    private val settingsRepo = SettingsRepository.getInstance(application)
    private val syncRepo = SyncRepository(
        EduPrimeRepository(),
        db.eduPrimeAttendanceDao(),
        db.subjectMappingDao(),
        NotificationRepository(db.notificationDao()),
        db.attendanceSnapshotDao(),
        settingsRepo,
        application
    )

    private val selections = MutableStateFlow<Map<Long, LeaveSelection>>(emptyMap())
    val selectedDates = selections.map { it.keys }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    private val _showForecast = MutableStateFlow(false)
    val showForecast = _showForecast.asStateFlow()

    fun toggleForecastDate(date: Long) {
        selections.update { if (date in it) it - date else it + (date to LeaveSelection()) }
    }

    fun clearForecastDates() { selections.value = emptyMap() }

    fun setShowForecast(show: Boolean) { _showForecast.value = show }

    fun setAllPeriods(date: Long, selected: Boolean) {
        selections.update { previous ->
            if (date in previous) previous + (date to LeaveSelection(if (selected) null else emptySet())) else previous
        }
    }

    fun togglePeriod(date: Long, entryId: Long) {
        val options = forecastState.value?.days?.find { it.date == date }?.periods.orEmpty()
        if (options.none { it.id == entryId && it.selectable }) return
        selections.update { previous ->
            val selection = previous[date] ?: return@update previous
            val selected = selection.periodIds ?: options.filter { it.selectable }.map { it.id }.toSet()
            previous + (date to LeaveSelection(if (entryId in selected) selected - entryId else selected + entryId))
        }
    }

    private val forecastClock = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(30_000)
        }
    }

    private val forecastInputs = combine(
        syncRepo.syncedAttendance, timetableRepo.getAllTimetableEntries(), subjectRepo.getAllSubjects(),
        db.attendanceDao().observeActiveRecords(), db.subjectMappingDao().getAllMappings()
    ) { remote, timetable, subjects, records, mappings ->
        ForecastInputs(remote, timetable, subjects, records, mappings.associate { it.subjectCode to it.subjectName })
    }

    internal val forecastState = forecastInputs.combine(selections) { inputs, selected -> inputs to selected }
        .combine(forecastClock) { (inputs, selected), now ->
            calculateLeaveForecast(inputs.remote, inputs.timetable, inputs.subjects, inputs.records,
                selected, inputs.names, now, ZoneId.systemDefault())
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private data class ForecastInputs(
        val remote: List<EduPrimeAttendanceEntity>, val timetable: List<TimetableEntryEntity>,
        val subjects: List<SubjectEntity>, val records: List<AttendanceRecordEntity>, val names: Map<String, String>
    )

    val uiState: StateFlow<StatisticsUiState> = forecastInputs.combine(settingsRepo.lastVerified) { inputs, lastSync ->
        val subjects = inputs.subjects
        val byId = subjects.associateBy { it.id }
        val eligibleIds = inputs.timetable.filter { AttendanceRules.eligible(it, byId[it.subjectId]) }.map { it.id }.toSet()
        val local = inputs.records.filter { it.timetableEntryId in eligibleIds }
            .distinctBy { it.date to it.timetableEntryId }
        val localAbsences = local.count { it.status == AttendanceStatus.ABSENT }
        val localHolidays = local.count { it.status == AttendanceStatus.HOLIDAY }
        val official = AttendanceRules.officialTotals(inputs.remote, subjects)
        if (official.isEmpty()) {
            return@combine StatisticsUiState(localAbsences = localAbsences, localHolidays = localHolidays)
        }

        val mappingMap = inputs.names
        val threshold = (AttendanceRules.MINIMUM_PERCENT / 100).toFloat()

        // Aggregate Overall Stats
        val overallPresent = official.sumOf { it.attendedClasses }
        val overallTotal = official.sumOf { it.conductedClasses }
        val overallPercentage = if (overallTotal > 0) (overallPresent.toFloat() / overallTotal) * 100 else 0f
        
        val isOverallLead = (overallPresent.toFloat() / (if (overallTotal == 0) 1 else overallTotal)) >= threshold
        val overallClassesChange = if (isOverallLead) {
            calculateSafeLeave(overallPresent, overallTotal, threshold)
        } else {
            calculateClassesNeeded(overallPresent, overallTotal, threshold)
        }

        // Subject-wise Stats
        val subjectStats = official.map { remote ->
            val localSubject = subjects.find { it.subjectCode == remote.subjectCode }
            val mappedName = mappingMap[remote.subjectCode] ?: remote.subjectName ?: remote.subjectCode
            
            SubjectStatUiModel(
                subjectName = mappedName,
                subjectCode = remote.subjectCode,
                percentage = remote.attendancePercentage.toInt(),
                attended = remote.attendedClasses,
                conducted = remote.conductedClasses,
                color = localSubject?.color ?: 0xFF9E9E9E.toInt(),
                status = getStatusLabel(remote.attendancePercentage.toFloat())
            )
        }

        val sdf = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
        val lastSyncStr = if (lastSync == 0L) "Never" else sdf.format(Date(lastSync))

        StatisticsUiState(
            overallPercentage = overallPercentage,
            totalConducted = overallTotal,
            totalAttended = overallPresent,
            classesChange = overallClassesChange,
            isLead = isOverallLead,
            riskLevel = getStatusLabel(overallPercentage),
            lastSyncFormatted = lastSyncStr,
            localAbsences = localAbsences,
            localHolidays = localHolidays,
            safeLeave75 = calculateSafeLeave(overallPresent, overallTotal, threshold),
            safeLeave80 = calculateSafeLeave(overallPresent, overallTotal, (AttendanceRules.SAFE_PERCENT / 100).toFloat()),
            classesNeeded75 = calculateClassesNeeded(overallPresent, overallTotal, threshold),
            classesNeeded80 = calculateClassesNeeded(overallPresent, overallTotal, (AttendanceRules.SAFE_PERCENT / 100).toFloat()),
            subjectStats = subjectStats,
            isEmpty = false
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = StatisticsUiState()
    )

    private fun calculateSafeLeave(present: Int, total: Int, threshold: Float): Int {
        if (total == 0) return 0
        val currentPercentage = present.toFloat() / total
        if (currentPercentage < threshold) return 0
        
        val maxTotal = present / threshold
        return floor(maxTotal - total).toInt()
    }

    private fun calculateClassesNeeded(present: Int, total: Int, threshold: Float): Int {
        if (total == 0) return 0
        val currentPercentage = present.toFloat() / total
        if (currentPercentage >= threshold) return 0
        
        val needed = ceil((threshold * total - present) / (1 - threshold))
        return max(0, needed.toInt())
    }

    private fun getStatusLabel(percentage: Float): String {
        return when {
            percentage >= AttendanceRules.SAFE_PERCENT -> "SAFE"
            percentage >= AttendanceRules.MINIMUM_PERCENT -> "AT RISK"
            else -> "LOW"
        }
    }
}
