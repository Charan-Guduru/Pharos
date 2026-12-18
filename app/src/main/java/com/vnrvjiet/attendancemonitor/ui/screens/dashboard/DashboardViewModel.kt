package com.vnrvjiet.attendancemonitor.ui.screens.dashboard

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.*
import com.vnrvjiet.attendancemonitor.data.model.AttendanceRules
import com.vnrvjiet.attendancemonitor.data.model.AttendanceStatus
import com.vnrvjiet.attendancemonitor.util.observeAttendanceDays
import kotlinx.coroutines.CancellationException
import com.vnrvjiet.attendancemonitor.data.repository.*
import com.vnrvjiet.attendancemonitor.util.TimeUtils
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.*

data class DashboardUiState(
    val timetable: List<DashboardItem> = emptyList(),
    val weeklyTimetable: List<WeeklyDayGroup> = emptyList(),
    val selectedDay: Int = Calendar.getInstance().get(Calendar.DAY_OF_WEEK).let { if (it == Calendar.SUNDAY) 7 else it - 1 },
    val selectedDate: Long = 0L,
    val overallPercentage: Float = 0f,
    val isSynced: Boolean = false,
    val isTimetableConfigured: Boolean = true,
    val isUserLoggedIn: Boolean = false,
    val isLoading: Boolean = true,
    val classesChange: Int = 0,
    val isLead: Boolean = true
)

data class WeeklyDayGroup(
    val dayOfWeek: Int,
    val dayName: String,
    val items: List<DashboardItem>
)

data class DashboardItem(
    val entry: TimetableEntryEntity,
    val subject: SubjectEntity?,
    val attendanceRecord: AttendanceRecordEntity? = null,
    val remoteAttendance: EduPrimeAttendanceEntity? = null
)

class DashboardViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
    private val timetableRepo = RoomTimetableRepository(db)
    private val subjectRepo = RoomSubjectRepository(db.subjectDao())
    private val attendanceRepo = RoomAttendanceRepository(db.attendanceDao())
    private val dashboardAttendance = DashboardAttendanceRepository(db)
    private val settingsRepo = SettingsRepository.getInstance(application)
    private val mappingDao = db.subjectMappingDao()
    private val eduPrimeDao = db.eduPrimeAttendanceDao()

    private val currentDayOfWeek: Int
        get() = Calendar.getInstance().get(Calendar.DAY_OF_WEEK).let { 
            if (it == Calendar.SUNDAY) 7 else it - 1
        }

    private val _selectedDay = MutableStateFlow(currentDayOfWeek)

    private fun getMidnightForDay(dayOfWeek: Int): Long {
        val calendar = Calendar.getInstance()
        val today = if (calendar.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) 7 else calendar.get(Calendar.DAY_OF_WEEK) - 1
        val diff = dayOfWeek - today
        calendar.add(Calendar.DAY_OF_YEAR, diff)
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<DashboardUiState> = combine(_selectedDay, observeAttendanceDays(application)) { weekday, _ ->
        weekday to getMidnightForDay(weekday)
    }.flatMapLatest { (selectedDay, selectedDayMidnight) ->
        combine(
            timetableRepo.getAllTimetableEntries(),
            subjectRepo.getAllSubjects(),
            attendanceRepo.getRecordsForDate(selectedDayMidnight),
            eduPrimeDao.getAllAttendance(),
            mappingDao.getAllMappings(),
            settingsRepo.lastVerified
        ) { params ->
            val allEntries = params[0] as List<TimetableEntryEntity>
            val subjects = params[1] as List<SubjectEntity>
            val records = params[2] as List<AttendanceRecordEntity>
            val remoteData = params[3] as List<EduPrimeAttendanceEntity>
            val mappings = params[4] as List<SubjectMappingEntity>
            val lastVerified = params[5] as Long

            val mappingMap = mappings.associate { it.subjectCode to it.subjectName }
            
            val allDashboardItems = allEntries.map { entry ->
                val subject = if (entry.subjectId != null) subjects.find { it.id == entry.subjectId } else null
                
                val record = if (entry.dayOfWeek == selectedDay) {
                    records.find { it.timetableEntryId == entry.id }
                } else null
                
                val remote = if (subject != null) remoteData.find { it.subjectCode == subject.subjectCode } else null
                
                val mappedSubject = subject?.copy(
                    subjectName = mappingMap[subject.subjectCode] ?: subject.subjectName
                )
                
                DashboardItem(entry, mappedSubject, record, remote)
            }

            val filteredItems = allDashboardItems.filter { it.entry.dayOfWeek == selectedDay }
                .sortedBy { TimeUtils.parseTimeToMinutes(it.entry.startTime) }

            val dayNames = listOf("", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
            val weeklyGroups = (1..6).map { day ->
                WeeklyDayGroup(
                    dayOfWeek = day,
                    dayName = dayNames[day],
                    items = allDashboardItems.filter { it.entry.dayOfWeek == day }
                        .sortedBy { TimeUtils.parseTimeToMinutes(it.entry.startTime) }
                )
            }.filter { it.items.isNotEmpty() }
            
            val official = AttendanceRules.officialTotals(remoteData, subjects)
            val overallPresent = official.sumOf { it.attendedClasses }
            val overallTotal = official.sumOf { it.conductedClasses }
            val percentage = if (overallTotal > 0) (overallPresent.toFloat() / overallTotal) * 100 else 0f
            
            val threshold = (AttendanceRules.MINIMUM_PERCENT / 100).toFloat()
            val isLead = (overallPresent.toFloat() / (if (overallTotal == 0) 1 else overallTotal)) >= threshold
            
            val classesChange = if (isLead) {
                if (overallTotal == 0) 0 else kotlin.math.floor(overallPresent.toFloat() / threshold - overallTotal).toInt()
            } else {
                if (overallTotal == 0) 0 else kotlin.math.ceil((threshold * overallTotal - overallPresent) / (1 - threshold)).toInt()
            }

            DashboardUiState(
                timetable = filteredItems,
                weeklyTimetable = weeklyGroups,
                selectedDay = selectedDay,
                selectedDate = selectedDayMidnight,
                overallPercentage = percentage,
                isSynced = remoteData.isNotEmpty(),
                isTimetableConfigured = allEntries.isNotEmpty(),
                isUserLoggedIn = lastVerified > 0L,
                isLoading = false,
                classesChange = kotlin.math.max(0, classesChange),
                isLead = isLead
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DashboardUiState()
    )

    fun setDay(day: Int) {
        _selectedDay.value = day
    }

    private val _wholeDayPlan = MutableStateFlow<WholeDayPlan?>(null)
    internal val wholeDayPlan = _wholeDayPlan.asStateFlow()
    private val _actionError = MutableStateFlow<String?>(null)
    val actionError = _actionError.asStateFlow()

    fun clearActionError() { _actionError.value = null }

    fun recordAttendance(timetableEntryId: Long, status: AttendanceStatus, remarks: String? = null) {
        val day = uiState.value
        runAttendanceAction {
            if (!dashboardAttendance.record(timetableEntryId, day.selectedDate, day.selectedDay, status, remarks)) {
                _actionError.value = "This period is no longer eligible or has conflicting records."
            }
        }
    }

    fun reviewWholeDay(status: AttendanceStatus) {
        val day = uiState.value
        runAttendanceAction {
            _wholeDayPlan.value = dashboardAttendance.plan(day.selectedDate, day.selectedDay, status)
        }
    }

    fun cancelWholeDay() { _wholeDayPlan.value = null }

    fun markWholeDay() {
        val plan = _wholeDayPlan.value ?: return
        cancelWholeDay()
        if (plan.affectedCount == 0) return
        runAttendanceAction {
            if (!dashboardAttendance.apply(plan)) {
                _actionError.value = "Attendance changed since review. Review the day again before applying."
            }
        }
    }

    private fun runAttendanceAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                _actionError.value = "Unable to save attendance. Try again."
            }
        }
    }
}
