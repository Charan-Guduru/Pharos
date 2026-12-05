package com.vnrvjiet.attendancemonitor.ui.screens.timetable

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vnrvjiet.attendancemonitor.ui.components.WheelTimePickerDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenshotReviewScreen(
    drafts: List<DraftTimetableEntry>,
    subjects: List<SubjectDisplayModel>,
    onUpdateDraft: (Int, DraftTimetableEntry) -> Unit,
    onDeleteDraft: (Int) -> Unit,
    onImportConfirmed: () -> Unit,
    onCancel: () -> Unit
) {
    // Check if there are any critical uncertainties preventing import
    val hasUnresolvedIssues = drafts.any { it.isUncertain || (it.subjectCode.isNullOrEmpty() && !it.isScheduleOnly) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Review Timetable") },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancel Import")
                    }
                },
                actions = {
                    TextButton(
                        onClick = onImportConfirmed,
                        enabled = !hasUnresolvedIssues
                    ) {
                        Text("Import", fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            if (hasUnresolvedIssues) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Please resolve highlighted issues before importing.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            } else {
                Text(
                    text = "${drafts.size} entries ready for import.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(drafts) { index, draft ->
                    DraftReviewCard(
                        draft = draft,
                        subjects = subjects,
                        onUpdate = { updated -> onUpdateDraft(index, updated) },
                        onDelete = { onDeleteDraft(index) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DraftReviewCard(
    draft: DraftTimetableEntry,
    subjects: List<SubjectDisplayModel>,
    onUpdate: (DraftTimetableEntry) -> Unit,
    onDelete: () -> Unit
) {
    var showTimeEditor by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    val days = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    val dayName = days.getOrNull(draft.dayOfWeek - 1) ?: "Unknown"

    val isMissingSubject = draft.subjectCode.isNullOrEmpty() && !draft.isScheduleOnly
    val cardColor = if (draft.isUncertain || isMissingSubject) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f) else MaterialTheme.colorScheme.surface

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = cardColor),
        border = if (draft.isUncertain || isMissingSubject) BorderStroke(1.dp, MaterialTheme.colorScheme.error) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header Row: Day & Time
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = dayName,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${draft.startTime} - ${draft.endTime}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(onClick = { showTimeEditor = true }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit Time", modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // OCR Original Text reference
            Text(
                text = "Scanned: \"${draft.recognizedText}\"",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            // Mapping Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    ExposedDropdownMenuBox(
                        expanded = expanded,
                        onExpandedChange = { expanded = !expanded }
                    ) {
                        val displayVal = if (draft.isScheduleOnly) {
                            draft.recognizedText
                        } else {
                            if (!draft.subjectCode.isNullOrEmpty()) {
                                subjects.find { it.code == draft.subjectCode }?.displayName ?: draft.subjectCode
                            } else {
                                "Select Subject"
                            }
                        }
                        
                        OutlinedTextField(
                            value = displayVal,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(if (draft.isScheduleOnly) "Event Name" else "Subject") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(),
                            colors = if (isMissingSubject) OutlinedTextFieldDefaults.colors(
                                unfocusedBorderColor = MaterialTheme.colorScheme.error,
                                unfocusedLabelColor = MaterialTheme.colorScheme.error
                            ) else OutlinedTextFieldDefaults.colors()
                        )
                        ExposedDropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { expanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Mark as Schedule Event (Untracked)", color = MaterialTheme.colorScheme.secondary) },
                                onClick = {
                                    onUpdate(draft.copy(isScheduleOnly = true, subjectCode = null, isUncertain = false))
                                    expanded = false
                                }
                            )
                            HorizontalDivider()
                            subjects.forEach { subject ->
                                DropdownMenuItem(
                                    text = { Text(subject.displayName) },
                                    onClick = {
                                        onUpdate(draft.copy(subjectCode = subject.code, isScheduleOnly = false, isUncertain = false))
                                        expanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Discard Entry", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (showTimeEditor) {
        // Quick time editor dialog for fixing OCR time mistakes
        TimeEditorDialog(
            initialStart = draft.startTime,
            initialEnd = draft.endTime,
            onDismiss = { showTimeEditor = false },
            onConfirm = { s, e ->
                onUpdate(draft.copy(startTime = s, endTime = e))
                showTimeEditor = false
            }
        )
    }
}

@Composable
fun TimeEditorDialog(
    initialStart: String,
    initialEnd: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var start by remember { mutableStateOf(initialStart) }
    var end by remember { mutableStateOf(initialEnd) }
    var editingStart by remember { mutableStateOf(false) }
    var editingEnd by remember { mutableStateOf(false) }

    if (editingStart) {
        WheelTimePickerDialog(
            initialTime = start,
            onDismiss = { editingStart = false },
            onConfirm = { start = it; editingStart = false }
        )
    }
    if (editingEnd) {
        WheelTimePickerDialog(
            initialTime = end,
            onDismiss = { editingEnd = false },
            onConfirm = { end = it; editingEnd = false }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Time") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton(onClick = { editingStart = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Start: $start")
                }
                OutlinedButton(onClick = { editingEnd = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("End: $end")
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(start, end) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
