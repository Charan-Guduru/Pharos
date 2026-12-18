package com.vnrvjiet.attendancemonitor.ui.screens.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vnrvjiet.attendancemonitor.data.repository.AttendanceDay
import com.vnrvjiet.attendancemonitor.util.TimeUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncStatusScreen(
    onBack: () -> Unit,
    onNavigateToSetup: () -> Unit,
    onReviewSemester: (() -> Unit)? = null,
    viewModel: SyncStatusViewModel = viewModel()
) {
    val uiState by viewModel.fullUiState.collectAsStateWithLifecycle()

    LaunchedEffect(uiState.navigateToSetup) {
        if (uiState.navigateToSetup) {
            onNavigateToSetup()
            viewModel.onNavigatedToSetup()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("System Sync") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = CircleShape,
                color = if (uiState.error != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
                modifier = Modifier.size(120.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (uiState.isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(64.dp))
                    } else {
                        Icon(
                            when {
                                uiState.error != null -> Icons.Default.Warning
                                uiState.success -> Icons.Default.CheckCircle
                                else -> Icons.Default.Sync
                            },
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = if (uiState.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = when {
                    uiState.isSyncing -> "Syncing..."
                    uiState.error != null -> "Sync Failed"
                    uiState.success -> "Synced Successfully"
                    else -> "Not Yet Synced"
                },
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = uiState.error ?: if (uiState.success) {
                    "Last successful synchronization: ${formatTimestamp(uiState.latestSuccessfulSyncAt)}"
                } else {
                    "Attendance has not been synchronized yet."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(32.dp))

            SyncInfoCard(
                lastManual = formatTimestamp(uiState.lastManualSyncAt),
                lastAuto = formatTimestamp(uiState.latestAutomaticSyncAt),
                isAutoEnabled = uiState.isAutoSyncEnabled
            )

            val currentDay = AttendanceDay.at()
            if (onReviewSemester != null) {
                androidx.compose.material3.TextButton(onClick = onReviewSemester) {
                    Text("Review Possible Semester Change")
                }
            }
            if (uiState.comparisonDate == currentDay.date && uiState.comparisonZone == currentDay.zoneId &&
                uiState.dailyChanges.isNotEmpty()
            ) {
                Spacer(modifier = Modifier.height(24.dp))
                DailyChangesSection(
                    changes = uiState.dailyChanges,
                    showPercentage = uiState.showAttendancePercentage,
                    overallPrevious = uiState.overallPrevious,
                    overallLatest = uiState.overallLatest,
                    overallChange = uiState.overallChange,
                    onAcknowledge = { viewModel.acknowledgeChanges(uiState) }
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
            
            Text(
                text = "Attendance is synchronized automatically in the background while your device is connected to the internet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp)
            )

            Spacer(modifier = Modifier.height(32.dp))

            Button(
                onClick = { viewModel.syncNow() },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                enabled = !uiState.isSyncing,
                shape = MaterialTheme.shapes.medium
            ) {
                Icon(Icons.Default.Sync, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Sync Now")
            }
        }
    }
}

@Composable
fun DailyChangesSection(
    changes: List<DailyChange>,
    showPercentage: Boolean,
    overallPrevious: Float?,
    overallLatest: Float?,
    overallChange: Float?,
    onAcknowledge: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.1f)),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Attendance Changes",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                IconButton(onClick = onAcknowledge, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.Close, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            
            Spacer(modifier = Modifier.height(12.dp))
            
            changes.forEach { change ->
                DailyChangeItem(change)
                if (change != changes.last() || (showPercentage && overallLatest != null)) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
            }

            if (showPercentage && overallLatest != null) {
                OverallAttendanceComparison(
                    previous = overallPrevious,
                    latest = overallLatest,
                    change = overallChange
                )
            }
        }
    }
}

@Composable
fun OverallAttendanceComparison(previous: Float?, latest: Float, change: Float?) {
    Column {
        Text(
            text = "Overall Attendance",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        
        Spacer(modifier = Modifier.height(8.dp))
        
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Previous check", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(previous?.let { "${String.format(java.util.Locale.getDefault(), "%.2f", it)}%" } ?: "--", fontWeight = FontWeight.Medium)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Column(horizontalAlignment = Alignment.End) {
                Text("Latest sync", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${String.format(java.util.Locale.getDefault(), "%.2f", latest)}%", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        }

        if (change != null) {
            val absChange = kotlin.math.abs(change)
            val sign = if (change > 0) "+" else if (change < 0) "−" else ""
            val label = if (change == 0f) "No change" else "$sign${String.format(java.util.Locale.getDefault(), "%.2f", absChange)} percentage points"
            
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (change > 0) MaterialTheme.colorScheme.primary else if (change < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}

@Composable
fun DailyChangeItem(change: DailyChange) {
    Column {
        Text(
            text = change.subjectName,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("Yesterday", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${change.prevAttended} / ${change.prevConducted}", fontWeight = FontWeight.Medium)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Column(horizontalAlignment = Alignment.End) {
                Text("Today", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${change.currAttended} / ${change.currConducted}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
fun SyncInfoCard(lastManual: String, lastAuto: String, isAutoEnabled: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            SyncDetailItem("BACKGROUND SYNC", if (isAutoEnabled) "Enabled" else "Disabled")
            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            SyncDetailItem("LAST MANUAL SYNC", lastManual)
            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            SyncDetailItem("LAST AUTO SYNC", lastAuto)
        }
    }
}

@Composable
fun SyncDetailItem(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
    }
}

private fun formatTimestamp(timestamp: Long): String {
    return TimeUtils.formatTo12Hour(timestamp)
}
