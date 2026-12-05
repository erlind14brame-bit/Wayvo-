package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.Plan
import com.example.model.PlanStep
import com.example.ui.components.StepEditorDialog
import com.example.util.DateUtils
import com.example.viewmodel.RevisionUiState
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlanDetailScreen(
    plan: Plan,
    readOnly: Boolean,
    isSharing: Boolean = false,
    revisionState: RevisionUiState = RevisionUiState.Idle,
    onBack: () -> Unit,
    onCopyPlan: () -> Unit,
    onSharePlan: () -> Unit = {},
    onDeletePlan: () -> Unit = {},
    onToggleStep: (String) -> Unit = {},
    onSnoozeStep: (String) -> Unit = {},
    onEditStep: (stepId: String, title: String, description: String, dueEpochDay: Long) -> Unit = { _, _, _, _ -> },
    onAddStep: (title: String, description: String, dueEpochDay: Long, cost: String) -> Unit = { _, _, _, _ -> },
    onDeleteStep: (String) -> Unit = {},
    onMoveStep: (stepId: String, direction: Int) -> Unit = { _, _ -> },
    onRevisePlan: (String) -> Unit = {},
    onDismissRevisionFeedback: () -> Unit = {},
    contentPadding: PaddingValues,
) {
    BackHandler(onBack = onBack)

    var confirmDelete by remember(plan.id) { mutableStateOf(false) }
    var editingStep by remember { mutableStateOf<PlanStep?>(null) }
    var addingStep by remember { mutableStateOf(false) }
    var revisionText by remember(plan.id) { mutableStateOf("") }

    // Auto-reset second-tap delete confirmation after 4 seconds
    LaunchedEffect(confirmDelete) {
        if (confirmDelete) {
            delay(4_000L)
            confirmDelete = false
        }
    }

    // Clear revision draft when revision finishes cleanly
    var wasRevising by remember { mutableStateOf(false) }
    LaunchedEffect(revisionState) {
        if (revisionState is RevisionUiState.Loading) {
            wasRevising = true
        } else if (wasRevising && revisionState is RevisionUiState.Idle) {
            revisionText = ""
            wasRevising = false
        }
    }

    val orderedSteps = remember(plan.steps) { plan.orderedSteps }
    val doneCount = orderedSteps.count { it.completed }
    val today = DateUtils.todayEpochDay()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 700.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Top bar
            item(key = "top_bar") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("plan_detail_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                    if (readOnly) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Visibility,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.read_only_badge),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                }
            }

            // Plan title, summary, progress card
            item(key = "plan_header") {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = plan.title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (plan.summary.isNotBlank()) {
                            Text(
                                text = plan.summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "$doneCount of ${orderedSteps.size} steps done",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "${plan.progressPercent}% complete",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        LinearProgressIndicator(
                            progress = { plan.progressFraction },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            strokeCap = StrokeCap.Round,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(RoundedCornerShape(5.dp)),
                        )

                        plan.targetDateEpochDay?.let { target ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CalendarToday,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "Target date: ${DateUtils.formatShortDate(target)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        // Action buttons: Copy plan, Share, Delete (with 2nd tap confirm)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(
                                onClick = onCopyPlan,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("copy_plan_button"),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.copy_plan))
                            }

                            if (!readOnly) {
                                FilledTonalButton(
                                    onClick = onSharePlan,
                                    enabled = !isSharing,
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("share_plan_button"),
                                ) {
                                    if (isSharing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.share_plan))
                                }

                                val deleteBg by animateColorAsState(
                                    targetValue = if (confirmDelete) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    label = "delete_btn_bg",
                                )
                                val deleteFg by animateColorAsState(
                                    targetValue = if (confirmDelete) {
                                        MaterialTheme.colorScheme.onError
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                    label = "delete_btn_fg",
                                )
                                Button(
                                    onClick = {
                                        if (confirmDelete) {
                                            confirmDelete = false
                                            onDeletePlan()
                                        } else {
                                            confirmDelete = true
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = deleteBg,
                                        contentColor = deleteFg,
                                    ),
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("delete_plan_button"),
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = if (confirmDelete) {
                                            stringResource(R.string.confirm_delete_plan)
                                        } else {
                                            stringResource(R.string.delete_plan)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Mandatory AI general guide disclaimer on every plan
            item(key = "ai_disclaimer") {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.ai_disclaimer),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            // Steps trail header
            item(key = "trail_header") {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Your steps",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (!readOnly) {
                        TextButton(
                            onClick = { addingStep = true },
                            modifier = Modifier.testTag("add_step_button"),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.add_step))
                        }
                    }
                }
            }

            if (orderedSteps.isEmpty()) {
                item(key = "steps_empty") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "No steps left in this plan.",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (readOnly) {
                                    "This shared plan currently has no steps."
                                } else {
                                    "Tap \"Add step\" or use \"Revise plan\" below to add new steps."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(
                    items = orderedSteps,
                    key = { _, step -> "step_${step.stepId}" },
                ) { index, step ->
                    val missingDeps = plan.unfinishedDependencyTitles(step)
                    val locked = !step.completed && missingDeps.isNotEmpty()
                    val overdue = !step.completed && step.dueDateEpochDay < today

                    StepTrailRow(
                        step = step,
                        stepNumber = index + 1,
                        isFirst = index == 0,
                        isLast = index == orderedSteps.lastIndex,
                        locked = locked,
                        missingDeps = missingDeps,
                        overdue = overdue,
                        readOnly = readOnly,
                        onToggleDone = { onToggleStep(step.stepId) },
                        onSnooze = { onSnoozeStep(step.stepId) },
                        onEdit = { editingStep = step },
                        onMoveUp = { onMoveStep(step.stepId, -1) },
                        onMoveDown = { onMoveStep(step.stepId, 1) },
                        onDelete = { onDeleteStep(step.stepId) },
                    )
                }
            }

            // Revise plan box (hidden in read-only mode)
            if (!readOnly) {
                item(key = "revise_box") {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.revise_plan_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Completed steps stay checked off. Wayvo updates only your remaining steps.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = revisionText,
                                onValueChange = { revisionText = it.take(600) },
                                placeholder = { Text(stringResource(R.string.revise_plan_placeholder)) },
                                minLines = 2,
                                maxLines = 4,
                                enabled = revisionState !is RevisionUiState.Loading,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("revise_plan_input"),
                            )

                            when (revisionState) {
                                is RevisionUiState.Error -> {
                                    Surface(
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(12.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = revisionState.message,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(onClick = onDismissRevisionFeedback) {
                                                Text("OK")
                                            }
                                        }
                                    }
                                }
                                is RevisionUiState.SafetyBlock -> {
                                    Surface(
                                        color = if (revisionState.emergency) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerHigh
                                        },
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Text(
                                                text = revisionState.message,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (revisionState.emergency) {
                                                    MaterialTheme.colorScheme.onErrorContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                            )
                                        }
                                    }
                                }
                                else -> Unit
                            }

                            Button(
                                onClick = { onRevisePlan(revisionText) },
                                enabled = revisionText.isNotBlank() && revisionState !is RevisionUiState.Loading,
                                shape = MaterialTheme.shapes.large,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("revise_plan_button"),
                            ) {
                                if (revisionState is RevisionUiState.Loading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text("Updating remaining steps...")
                                } else {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.revise_plan_button))
                                }
                            }
                        }
                    }
                }
            }

            item(key = "detail_bottom_spacer") {
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    editingStep?.let { target ->
        StepEditorDialog(
            initialStep = target,
            onDismiss = { editingStep = null },
            onSave = { title, desc, dueDay, _ ->
                onEditStep(target.stepId, title, desc, dueDay)
                editingStep = null
            },
        )
    }

    if (addingStep) {
        val suggestedDue = (orderedSteps.maxOfOrNull { it.dueDateEpochDay } ?: DateUtils.todayEpochDay()) + 2L
        StepEditorDialog(
            initialStep = null,
            defaultEpochDay = suggestedDue,
            onDismiss = { addingStep = false },
            onSave = { title, desc, dueDay, cost ->
                onAddStep(title, desc, dueDay, cost)
                addingStep = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepTrailRow(
    step: PlanStep,
    stepNumber: Int,
    isFirst: Boolean,
    isLast: Boolean,
    locked: Boolean,
    missingDeps: List<String>,
    overdue: Boolean,
    readOnly: Boolean,
    onToggleDone: () -> Unit,
    onSnooze: () -> Unit,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    val lineColor = if (step.completed) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    val nodeBg = when {
        step.completed -> MaterialTheme.colorScheme.primary
        locked -> MaterialTheme.colorScheme.surfaceContainerHigh
        overdue -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val nodeFg = when {
        step.completed -> MaterialTheme.colorScheme.onPrimary
        locked -> MaterialTheme.colorScheme.onSurfaceVariant
        overdue -> MaterialTheme.colorScheme.onError
        else -> MaterialTheme.colorScheme.primary
    }

    val cardBorder = when {
        overdue -> MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
        step.completed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val cardContainer = when {
        overdue -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
        step.completed -> MaterialTheme.colorScheme.surfaceContainerLow
        else -> MaterialTheme.colorScheme.surfaceContainerLowest
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.Top,
    ) {
        // Vertical trail indicator column
        Column(
            modifier = Modifier
                .width(40.dp)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(16.dp)
                    .background(if (isFirst) MaterialTheme.colorScheme.background.copy(alpha = 0f) else lineColor)
            )
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(nodeBg)
                    .then(
                        if (!readOnly && !locked) {
                            Modifier.clickable(onClick = onToggleDone)
                        } else {
                            Modifier
                        }
                    )
                    .testTag("step_node_${step.stepId}"),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    step.completed -> Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Completed",
                        tint = nodeFg,
                        modifier = Modifier.size(18.dp),
                    )
                    locked -> Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Locked",
                        tint = nodeFg,
                        modifier = Modifier.size(16.dp),
                    )
                    else -> Text(
                        text = "$stepNumber",
                        style = MaterialTheme.typography.labelMedium,
                        color = nodeFg,
                    )
                }
            }
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .weight(1f)
                        .background(lineColor)
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        // Step Card
        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = cardContainer),
            border = BorderStroke(1.dp, cardBorder),
            modifier = Modifier
                .weight(1f)
                .alpha(if (locked) 0.78f else 1f)
                .testTag("step_card_${step.stepId}"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = step.title,
                            style = MaterialTheme.typography.titleMedium,
                            textDecoration = if (step.completed) TextDecoration.LineThrough else TextDecoration.None,
                            color = if (step.completed) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (step.completed) {
                                "Done · ${DateUtils.formatShortDate(step.dueDateEpochDay)}"
                            } else {
                                DateUtils.formatRelativeDueLabel(step.dueDateEpochDay)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = when {
                                step.completed -> MaterialTheme.colorScheme.primary
                                overdue -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }

                if (locked && missingDeps.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Finish first: ${missingDeps.joinToString(", ")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (step.description.isNotBlank()) {
                    Text(
                        text = step.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (step.cost.isNotBlank()) {
                    MetadataLine(
                        icon = Icons.Rounded.Payments,
                        label = "Cost: ${step.cost}",
                    )
                }

                if (step.documents.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MetadataLine(
                            icon = Icons.Rounded.Description,
                            label = "You'll need:",
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            step.documents.forEach { doc ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Text(
                                        text = doc,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (step.sourceHint.isNotBlank()) {
                    MetadataLine(
                        icon = Icons.Rounded.Search,
                        label = "Where to check: ${step.sourceHint}",
                    )
                }

                if (!readOnly) {
                    Spacer(Modifier.height(2.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (!locked) {
                            FilledTonalButton(
                                onClick = onToggleDone,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("step_toggle_${step.stepId}"),
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (step.completed) "Mark undone" else "Mark done")
                            }
                        }
                        if (!step.completed) {
                            OutlinedButton(
                                onClick = onSnooze,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("step_snooze_${step.stepId}"),
                            ) {
                                Icon(Icons.Rounded.Snooze, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.snooze_3_days))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = onEdit,
                            modifier = Modifier.testTag("step_edit_${step.stepId}"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "Edit step",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = onMoveUp,
                            enabled = !isFirst,
                            modifier = Modifier.testTag("step_up_${step.stepId}"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = "Move step up",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = onMoveDown,
                            enabled = !isLast,
                            modifier = Modifier.testTag("step_down_${step.stepId}"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ArrowDownward,
                                contentDescription = "Move step down",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = onDelete,
                            modifier = Modifier.testTag("step_delete_${step.stepId}"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete step",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetadataLine(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(15.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
