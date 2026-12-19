package com.vnrvjiet.attendancemonitor.ui.screens.setup

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SemesterSetupScreen(
    onComplete: () -> Unit,
    viewModel: SemesterSetupViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(uiState.isComplete) {
        if (uiState.isComplete) {
            onComplete()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Subject Names") }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            Text(
                text = "Name your active subjects",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Saved names update existing timetable periods.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp)
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(uiState.codes, key = { it }) { code ->
                    Column {
                        Text(
                            text = code,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        OutlinedTextField(
                            value = uiState.edits[code] ?: uiState.names[code].orEmpty(),
                            onValueChange = { viewModel.updateMapping(code, it) },
                            placeholder = { Text("e.g. Mathematics - III") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            uiState.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (uiState.codes.isEmpty()) Text("Sync EduPrime to load your subject codes.")
            val canSave = uiState.codes.isNotEmpty() &&
                (uiState.names + uiState.edits).values.all { it.isNotBlank() }

            Button(
                onClick = { viewModel.saveMappings() },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                enabled = canSave && !uiState.isSaving,
                shape = MaterialTheme.shapes.medium
            ) {
                if (uiState.isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text("Save and Continue")
                }
            }
        }
    }
}
