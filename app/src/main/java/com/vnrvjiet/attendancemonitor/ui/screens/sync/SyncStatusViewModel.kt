package com.vnrvjiet.attendancemonitor.ui.screens.sync

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.local.entity.EduPrimeAttendanceEntity
import com.vnrvjiet.attendancemonitor.data.local.entity.SubjectMappingEntity
import com.vnrvjiet.attendancemonitor.data.repository.*
import com.vnrvjiet.attendancemonitor.util.observeAttendanceDays
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class SyncUiState(
    val lastManualSyncAt: Long = 0L,
    val lastAutoSyncAt: Long = 0L,
    val lastStartupSyncAt: Long = 0L,
    val isSyncing: Boolean = false,
    val isAutoSyncEnabled: Boolean = true,
    val comparisonDate: String? = null,
    val comparisonZone: String? = null,
    val comparisonCacheTimestamp: Long = 0L,
    val showAttendancePercentage: Boolean = false,
    val dailyChanges: List<DailyChange> = emptyList(),
    val overallPrevious: Float? = null,
    val overallLatest: Float? = null,
    val overallChange: Float? = null,
    val error: String? = null,
    val navigateToSetup: Boolean = false
) {
    val latestAutomaticSyncAt: Long get() = maxOf(lastAutoSyncAt, lastStartupSyncAt)
    val latestSuccessfulSyncAt: Long get() = maxOf(lastManualSyncAt, latestAutomaticSyncAt)
    val success: Boolean get() = latestSuccessfulSyncAt > 0L
}

data class DailyChange(
    val subjectName: String,
    val subjectCode: String,
    val prevConducted: Int,
    val prevAttended: Int,
    val currConducted: Int,
    val currAttended: Int
)

class SyncStatusViewModel(application: Application) : AndroidViewModel(application) {
    private val db = AppDatabase.getDatabase(application)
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

    private val lastManualSyncAt = settingsRepo.lastManualSyncAt
    private val lastAutoSyncAt = settingsRepo.lastAutoSyncAt
    private val lastStartupSyncAt = settingsRepo.lastStartupSyncAt
    val autoSyncEnabled = settingsRepo.autoSync

    val uiState: StateFlow<SyncUiState> = combine(
        listOf(
            lastManualSyncAt,
            lastAutoSyncAt,
            lastStartupSyncAt,
            autoSyncEnabled,
            observeAttendanceDays(application),
            settingsRepo.showAttendancePercentage,
            db.eduPrimeAttendanceDao().getAllAttendance(),
            settingsRepo.dailyAttendanceBaseline,
            db.subjectMappingDao().getAllMappings(),
            db.semesterDao().observeState().map { it?.generation ?: 0L }
        )
    ) { params ->
        val manual = params[0] as Long
        val auto = params[1] as Long
        val startup = params[2] as Long
        val enabled = params[3] as Boolean
        val day = params[4] as AttendanceDay
        val showPercentage = params[5] as Boolean
        val current = params[6] as List<EduPrimeAttendanceEntity>
        val baseline = params[7] as DailyAttendanceBaseline?
        val mappings = params[8] as List<SubjectMappingEntity>

        val mappingMap = mappings.associate { it.subjectCode to it.subjectName }

        val dailyChanges = if (baseline?.day == day && baseline.generation == params[9] as Long) {
            baseline.changesFor(day, current).map { curr ->
                val totals = baseline.totals.getValue(curr.subjectCode)
                DailyChange(
                    subjectName = mappingMap[curr.subjectCode] ?: curr.subjectName ?: curr.subjectCode,
                    subjectCode = curr.subjectCode,
                    prevConducted = totals.conducted,
                    prevAttended = totals.attended,
                    currConducted = curr.conductedClasses,
                    currAttended = curr.attendedClasses
                )
            }
        } else emptyList()

        var overallPrevious: Float? = null
        var overallLatest: Float? = null
        var overallChange: Float? = null

        if (showPercentage && baseline != null && dailyChanges.isNotEmpty()) {
            val totalPreviousConducted = baseline.totals.values.sumOf { it.conducted }
            val totalPreviousAttended = baseline.totals.values.sumOf { it.attended }
            
            val totalLatestConducted = current.sumOf { it.conductedClasses }
            val totalLatestAttended = current.sumOf { it.attendedClasses }

            if (totalPreviousConducted > 0) {
                overallPrevious = (totalPreviousAttended.toFloat() / totalPreviousConducted) * 100
            }
            if (totalLatestConducted > 0) {
                overallLatest = (totalLatestAttended.toFloat() / totalLatestConducted) * 100
            }

            if (overallPrevious != null && overallLatest != null) {
                overallChange = overallLatest - overallPrevious
            }
        }

        SyncUiState(
            lastManualSyncAt = manual,
            lastAutoSyncAt = auto,
            lastStartupSyncAt = startup,
            isAutoSyncEnabled = enabled,
            comparisonDate = day.date,
            comparisonZone = day.zoneId,
            comparisonCacheTimestamp = current.timestamp(),
            showAttendancePercentage = showPercentage,
            dailyChanges = dailyChanges,
            overallPrevious = overallPrevious,
            overallLatest = overallLatest,
            overallChange = overallChange
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SyncUiState()
    )

    private val _isSyncing = MutableStateFlow(false)
    private val _error = MutableStateFlow<String?>(null)
    private val _navigateToSetup = MutableStateFlow(false)

    // Merge manual states into the uiState
    val fullUiState: StateFlow<SyncUiState> = combine(uiState, _isSyncing, _error, _navigateToSetup) { state, syncing, error, navigate ->
        state.copy(isSyncing = syncing, error = error, navigateToSetup = navigate)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SyncUiState())

    fun syncNow() {
        if (_isSyncing.value) return
        _isSyncing.value = true
        _error.value = null
        _navigateToSetup.value = false

        viewModelScope.launch {
            try {
                when (val outcome = syncRepo.performSync(SyncSource.MANUAL)) {
                    is SyncOutcome.Success -> _navigateToSetup.value = outcome.hasMissingMappings
                    is SyncOutcome.Failed -> _error.value = outcome.category.message
                    is SyncOutcome.Skipped -> _error.value = when (outcome.reason) {
                        SyncSkipReason.SEMESTER_REVIEW -> "Review the possible semester change to continue."
                        SyncSkipReason.INCOMPLETE_SUBJECT_SET -> "The EduPrime subject list is incomplete or still changing. The previous attendance was kept."
                        else -> "A synchronization is already in progress."
                    }
                }
            } finally {
                _isSyncing.value = false
            }
        }
    }

    fun onNavigatedToSetup() {
        _navigateToSetup.value = false
    }

    fun acknowledgeChanges(state: SyncUiState) {
        val date = state.comparisonDate ?: return
        val zone = state.comparisonZone ?: return
        viewModelScope.launch {
            syncRepo.acknowledgeChanges(AttendanceDay(date, zone), state.comparisonCacheTimestamp)
        }
    }

}
