package com.vnrvjiet.attendancemonitor.ui.screens.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vnrvjiet.attendancemonitor.data.repository.SemesterReview

@Composable
fun SemesterReviewDialog(
    candidate: SemesterReview,
    busy: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onLater: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onLater() },
        title = { Text("Possible Semester Change") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Previous subjects: ${candidate.previousCodes.size} · Detected subjects: ${candidate.incomingSubjects.size}")
                Text("Added: " + candidate.added.sorted().joinToString { code ->
                    val name = candidate.incomingSubjects[code]
                    if (name.isNullOrBlank() || name == code) code else "$name ($code)"
                }.ifEmpty { "None" })
                Text("No longer present: " + candidate.removed.sorted().joinToString().ifEmpty { "None" })
                Text("Check that EduPrime is showing your new semester. A partial result or an elective change can also change the subject list.")
                Text("Starting a new semester archives the active timetable and its records in History. Statistics and forecasts switch to the new subjects. You can then set up a new timetable.")
                error?.let { Text(it) }
            }
        },
        confirmButton = { Button(onClick = onConfirm, enabled = !busy) { Text("Start New Semester") } },
        dismissButton = { TextButton(onClick = onLater, enabled = !busy) { Text("Review Later") } }
    )
}
