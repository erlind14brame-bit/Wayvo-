package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.PlanStep
import com.example.util.DateUtils
import com.example.viewmodel.ShareDialogData

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WayvoDatePickerDialog(
    initialEpochDay: Long?,
    onDismiss: () -> Unit,
    onDateSelected: (Long) -> Unit,
) {
    val initialMillis = DateUtils.epochDayToUtcMillis(initialEpochDay ?: DateUtils.todayEpochDay())
    val pickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)

    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val millis = pickerState.selectedDateMillis
                    if (millis != null) {
                        onDateSelected(DateUtils.utcMillisToEpochDay(millis))
                    }
                    onDismiss()
                },
                modifier = Modifier.testTag("date_picker_confirm"),
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    ) {
        DatePicker(state = pickerState)
    }
}

@Composable
fun StepEditorDialog(
    initialStep: PlanStep?,
    defaultEpochDay: Long = DateUtils.todayEpochDay() + 1L,
    onDismiss: () -> Unit,
    onSave: (title: String, description: String, dueEpochDay: Long, cost: String) -> Unit,
) {
    var title by remember(initialStep) { mutableStateOf(initialStep?.title.orEmpty()) }
    var description by remember(initialStep) { mutableStateOf(initialStep?.description.orEmpty()) }
    var dueEpochDay by remember(initialStep) {
        mutableLongStateOf(initialStep?.dueDateEpochDay ?: defaultEpochDay)
    }
    var cost by remember(initialStep) { mutableStateOf(initialStep?.cost.orEmpty()) }
    var showDatePicker by remember { mutableStateOf(false) }

    val isEdit = initialStep != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (isEdit) "Edit step" else "Add a step",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(200) },
                    label = { Text("Step title") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("step_editor_title_input"),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it.take(1000) },
                    label = { Text("Details (optional)") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("step_editor_desc_input"),
                )
                if (!isEdit) {
                    OutlinedTextField(
                        value = cost,
                        onValueChange = { cost = it.take(200) },
                        label = { Text("Estimated cost (optional)") },
                        placeholder = { Text("Varies, check before you pay") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OutlinedButton(
                    onClick = { showDatePicker = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("step_editor_date_button"),
                ) {
                    Icon(Icons.Rounded.CalendarMonth, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Due: ${DateUtils.formatShortDate(dueEpochDay)}")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (title.isNotBlank()) {
                        onSave(title.trim(), description.trim(), dueEpochDay, cost.trim())
                    }
                },
                enabled = title.isNotBlank(),
                modifier = Modifier.testTag("step_editor_save_button"),
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )

    if (showDatePicker) {
        WayvoDatePickerDialog(
            initialEpochDay = dueEpochDay,
            onDismiss = { showDatePicker = false },
            onDateSelected = { dueEpochDay = it },
        )
    }
}

@Composable
fun SharePlanDialog(
    data: ShareDialogData,
    onCopyLink: () -> Unit,
    onSystemShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Read-only link ready", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Anyone signed into Wayvo with this link can view a read-only snapshot of your plan. They cannot edit your copy.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = data.deepLink,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onCopyLink,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("share_dialog_copy_link"),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Copy link")
                    }
                    Button(
                        onClick = onSystemShare,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("share_dialog_system_share"),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Send")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
}

@Composable
fun OpenSharedLinkDialog(
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.open_shared_plan), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Paste a Wayvo share link (wayvo://plan/...) or share code to view it read-only.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(120) },
                    placeholder = { Text("wayvo://plan/abc123...") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_shared_link_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onOpen(input) },
                enabled = input.isNotBlank(),
                modifier = Modifier.testTag("open_shared_link_confirm"),
            ) {
                Text("Open")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
