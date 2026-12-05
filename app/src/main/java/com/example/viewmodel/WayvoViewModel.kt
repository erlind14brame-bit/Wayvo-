package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.GeminiPlannerService
import com.example.data.RateLimitExceededException
import com.example.data.WayvoRepository
import com.example.data.friendlyFirestoreMessage
import com.example.model.DAILY_PLAN_LIMIT
import com.example.model.DueSoonItem
import com.example.model.FollowUpOutcome
import com.example.model.MAX_STEPS_PER_PLAN
import com.example.model.Plan
import com.example.model.PlanGenerationOutcome
import com.example.model.PlanStep
import com.example.model.WAYVO_SHARE_SCHEME_PREFIX
import com.example.util.DateUtils
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "WayvoViewModel"

sealed interface WayvoScreen {
    data object Home : WayvoScreen
    data object CreateFlow : WayvoScreen
    data class PlanDetail(val planId: String) : WayvoScreen
    data class SharedPlanView(val shareId: String) : WayvoScreen
}

sealed interface PlansUiState {
    data object Loading : PlansUiState
    data class Success(
        val plans: List<Plan>,
        val dueSoon: List<DueSoonItem>,
    ) : PlansUiState
    data class Error(val message: String) : PlansUiState
}

enum class CreationPhase {
    FOLLOW_UP,
    GENERATE_PLAN,
}

sealed interface CreationStep {
    data object AnalyzingGoal : CreationStep
    data class FollowUpQuestions(
        val questions: List<String>,
        val answers: List<String>,
    ) : CreationStep
    data class TargetDate(val selectedEpochDay: Long?) : CreationStep
    data object BuildingPlan : CreationStep
    data class SafetyBlock(val message: String, val emergency: Boolean) : CreationStep
    data class Error(val message: String, val retryPhase: CreationPhase) : CreationStep
}

data class CreationState(
    val goal: String = "",
    val qaPairs: List<Pair<String, String>> = emptyList(),
    val targetEpochDay: Long? = null,
    val step: CreationStep = CreationStep.AnalyzingGoal,
)

sealed interface RevisionUiState {
    data object Idle : RevisionUiState
    data object Loading : RevisionUiState
    data class SafetyBlock(val message: String, val emergency: Boolean) : RevisionUiState
    data class Error(val message: String) : RevisionUiState
}

sealed interface SharedPlanUiState {
    data object Idle : SharedPlanUiState
    data object Loading : SharedPlanUiState
    data class Success(val plan: Plan) : SharedPlanUiState
    data object NotFound : SharedPlanUiState
    data class Error(val message: String) : SharedPlanUiState
}

data class ShareDialogData(
    val shareId: String,
    val deepLink: String,
    val plainText: String,
    val planTitle: String,
)

class WayvoViewModel(
    private val repository: WayvoRepository,
    private val planner: GeminiPlannerService = GeminiPlannerService(),
) : ViewModel() {

    private val _screen = MutableStateFlow<WayvoScreen>(WayvoScreen.Home)
    val screen: StateFlow<WayvoScreen> = _screen.asStateFlow()

    private val _goalDraft = MutableStateFlow("")
    val goalDraft: StateFlow<String> = _goalDraft.asStateFlow()

    private val _creationState = MutableStateFlow(CreationState())
    val creationState: StateFlow<CreationState> = _creationState.asStateFlow()

    private val _revisionState = MutableStateFlow<RevisionUiState>(RevisionUiState.Idle)
    val revisionState: StateFlow<RevisionUiState> = _revisionState.asStateFlow()

    private val _sharedPlanState = MutableStateFlow<SharedPlanUiState>(SharedPlanUiState.Idle)
    val sharedPlanState: StateFlow<SharedPlanUiState> = _sharedPlanState.asStateFlow()

    private val _shareDialog = MutableStateFlow<ShareDialogData?>(null)
    val shareDialog: StateFlow<ShareDialogData?> = _shareDialog.asStateFlow()

    private val _isSharing = MutableStateFlow(false)
    val isSharing: StateFlow<Boolean> = _isSharing.asStateFlow()

    private val _snackbar = MutableStateFlow<String?>(null)
    val snackbar: StateFlow<String?> = _snackbar.asStateFlow()

    // Two-tier Flow error unwrapping preserving cooperative CancellationException.
    val plansState: StateFlow<PlansUiState> = repository.observePlans()
        .map<List<Plan>, PlansUiState> { plans ->
            PlansUiState.Success(
                plans = plans,
                dueSoon = computeDueSoon(plans),
            )
        }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            emit(
                PlansUiState.Error(
                    friendlyFirestoreMessage(error, "We couldn't load your plans right now.")
                )
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = PlansUiState.Loading,
        )

    val remainingPlansToday: StateFlow<Int> = repository.observeUserProfile()
        .map { profile ->
            if (profile == null) {
                DAILY_PLAN_LIMIT
            } else {
                val today = DateUtils.todayIsoDate()
                val used = if (profile.rateLimitDate == today) profile.plansCreatedToday.toInt() else 0
                (DAILY_PLAN_LIMIT - used).coerceIn(0, DAILY_PLAN_LIMIT)
            }
        }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            emit(DAILY_PLAN_LIMIT)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = DAILY_PLAN_LIMIT,
        )

    init {
        viewModelScope.launch {
            repository.ensureUserProfile()
        }
    }

    private fun computeDueSoon(plans: List<Plan>): List<DueSoonItem> {
        val today = DateUtils.todayEpochDay()
        val horizon = today + 7L
        val items = mutableListOf<DueSoonItem>()
        for (plan in plans) {
            for (step in plan.orderedSteps) {
                if (step.completed) continue
                if (plan.isStepLocked(step)) continue
                if (step.dueDateEpochDay <= horizon) {
                    items.add(
                        DueSoonItem(
                            planId = plan.id,
                            planTitle = plan.title,
                            step = step,
                            overdue = step.dueDateEpochDay < today,
                            daysDelta = step.dueDateEpochDay - today,
                        )
                    )
                }
            }
        }
        return items.sortedWith(
            compareBy<DueSoonItem> { it.step.dueDateEpochDay }
                .thenBy { it.planTitle.lowercase() }
        )
    }

    fun updateGoalDraft(value: String) {
        _goalDraft.value = value.take(1000)
    }

    fun consumeSnackbar() {
        _snackbar.value = null
    }

    fun showMessage(message: String) {
        _snackbar.value = message
    }

    fun goHome() {
        _revisionState.value = RevisionUiState.Idle
        _screen.value = WayvoScreen.Home
    }

    fun openPlan(planId: String) {
        _revisionState.value = RevisionUiState.Idle
        _screen.value = WayvoScreen.PlanDetail(planId)
    }

    fun startPlanCreation(rawGoal: String = _goalDraft.value) {
        val goal = rawGoal.trim()
        if (goal.isEmpty()) {
            _snackbar.value = "Type what you want to get done first."
            return
        }
        if (remainingPlansToday.value <= 0) {
            _snackbar.value = "You've reached today's limit of $DAILY_PLAN_LIMIT plans. Try again tomorrow."
            return
        }

        _creationState.value = CreationState(
            goal = goal,
            qaPairs = emptyList(),
            targetEpochDay = null,
            step = CreationStep.AnalyzingGoal,
        )
        _screen.value = WayvoScreen.CreateFlow
        fetchFollowUpQuestions(goal)
    }

    private fun fetchFollowUpQuestions(goal: String) {
        viewModelScope.launch {
            _creationState.value = _creationState.value.copy(step = CreationStep.AnalyzingGoal)
            val quotaCheck = repository.canCreatePlanToday()
            if (quotaCheck.isSuccess && (quotaCheck.getOrNull() ?: DAILY_PLAN_LIMIT) <= 0) {
                _creationState.value = _creationState.value.copy(
                    step = CreationStep.Error(
                        message = "You've reached today's limit of $DAILY_PLAN_LIMIT new plans. Come back tomorrow to create more.",
                        retryPhase = CreationPhase.FOLLOW_UP,
                    )
                )
                return@launch
            }

            try {
                when (val outcome = planner.generateFollowUpQuestions(goal)) {
                    is FollowUpOutcome.SafetyBlock -> {
                        _creationState.value = _creationState.value.copy(
                            step = CreationStep.SafetyBlock(outcome.message, outcome.emergency)
                        )
                    }
                    is FollowUpOutcome.Questions -> {
                        if (outcome.questions.isEmpty()) {
                            _creationState.value = _creationState.value.copy(
                                qaPairs = emptyList(),
                                step = CreationStep.TargetDate(null),
                            )
                        } else {
                            _creationState.value = _creationState.value.copy(
                                step = CreationStep.FollowUpQuestions(
                                    questions = outcome.questions,
                                    answers = List(outcome.questions.size) { "" },
                                )
                            )
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Follow-up question generation timed out", e)
                _creationState.value = _creationState.value.copy(
                    step = CreationStep.Error(
                        message = "That took a little too long. Please try again.",
                        retryPhase = CreationPhase.FOLLOW_UP,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Follow-up question generation failed", e)
                _creationState.value = _creationState.value.copy(
                    step = CreationStep.Error(
                        message = friendlyAiError(e),
                        retryPhase = CreationPhase.FOLLOW_UP,
                    )
                )
            }
        }
    }

    fun updateFollowUpAnswer(index: Int, value: String) {
        val current = _creationState.value.step as? CreationStep.FollowUpQuestions ?: return
        if (index !in current.answers.indices) return
        val updated = current.answers.toMutableList().apply { this[index] = value.take(400) }
        _creationState.value = _creationState.value.copy(
            step = current.copy(answers = updated)
        )
    }

    fun submitFollowUpAnswers() {
        val current = _creationState.value.step as? CreationStep.FollowUpQuestions ?: return
        val pairs = current.questions.zip(current.answers).filter { it.second.isNotBlank() }
        _creationState.value = _creationState.value.copy(
            qaPairs = pairs,
            step = CreationStep.TargetDate(_creationState.value.targetEpochDay),
        )
    }

    fun skipFollowUpQuestions() {
        _creationState.value = _creationState.value.copy(
            qaPairs = emptyList(),
            step = CreationStep.TargetDate(_creationState.value.targetEpochDay),
        )
    }

    fun skipFollowUpsAndBuildImmediately() {
        _creationState.value = _creationState.value.copy(
            qaPairs = emptyList(),
            targetEpochDay = null,
        )
        buildPlanNow(targetEpochDay = null)
    }

    fun setTargetDate(epochDay: Long?) {
        _creationState.value = _creationState.value.copy(
            targetEpochDay = epochDay,
            step = CreationStep.TargetDate(epochDay),
        )
    }

    fun buildPlanNow(targetEpochDay: Long? = _creationState.value.targetEpochDay) {
        val state = _creationState.value.copy(
            targetEpochDay = targetEpochDay,
            step = CreationStep.BuildingPlan,
        )
        _creationState.value = state

        viewModelScope.launch {
            try {
                val startDay = DateUtils.todayEpochDay()
                when (
                    val outcome = planner.generatePlan(
                        goal = state.goal,
                        qaPairs = state.qaPairs,
                        startEpochDay = startDay,
                        targetEpochDay = targetEpochDay,
                    )
                ) {
                    is PlanGenerationOutcome.SafetyBlock -> {
                        _creationState.value = _creationState.value.copy(
                            step = CreationStep.SafetyBlock(outcome.message, outcome.emergency)
                        )
                    }
                    is PlanGenerationOutcome.Success -> {
                        val steps = outcome.steps.mapIndexed { index, draft ->
                            val dueDay = DateUtils.computeStepDueDate(
                                startEpochDay = startDay,
                                targetEpochDay = targetEpochDay,
                                dayOffset = draft.dayOffset,
                            )
                            PlanStep(
                                stepId = draft.id,
                                title = draft.title,
                                description = draft.description,
                                dayOffset = draft.dayOffset,
                                dueDateEpochDay = dueDay,
                                cost = draft.cost,
                                documents = draft.documents,
                                dependsOn = draft.dependsOn,
                                sourceHint = draft.sourceHint,
                                completed = false,
                                position = index.toLong(),
                            )
                        }

                        val saveResult = repository.createPlanWithRateLimit(
                            goal = state.goal,
                            title = outcome.title,
                            summary = outcome.summary,
                            startDateEpochDay = startDay,
                            targetDateEpochDay = targetEpochDay,
                            steps = steps,
                        )

                        saveResult.onSuccess { newPlanId ->
                            _goalDraft.value = ""
                            _screen.value = WayvoScreen.PlanDetail(newPlanId)
                            _snackbar.value = "Plan ready!"
                        }.onFailure { err ->
                            val msg = if (err is RateLimitExceededException) {
                                err.message ?: "Daily plan limit reached."
                            } else {
                                friendlyFirestoreMessage(err, "We built your plan, but couldn't save it. Try again.")
                            }
                            _creationState.value = _creationState.value.copy(
                                step = CreationStep.Error(msg, CreationPhase.GENERATE_PLAN)
                            )
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Plan generation timed out", e)
                _creationState.value = _creationState.value.copy(
                    step = CreationStep.Error(
                        message = "Building your plan timed out. Please try again.",
                        retryPhase = CreationPhase.GENERATE_PLAN,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Plan generation failed", e)
                _creationState.value = _creationState.value.copy(
                    step = CreationStep.Error(
                        message = friendlyAiError(e),
                        retryPhase = CreationPhase.GENERATE_PLAN,
                    )
                )
            }
        }
    }

    fun retryCreation() {
        val err = _creationState.value.step as? CreationStep.Error ?: return
        when (err.retryPhase) {
            CreationPhase.FOLLOW_UP -> fetchFollowUpQuestions(_creationState.value.goal)
            CreationPhase.GENERATE_PLAN -> buildPlanNow(_creationState.value.targetEpochDay)
        }
    }

    fun toggleStepDone(plan: Plan, stepId: String) {
        val target = plan.steps.firstOrNull { it.stepId == stepId } ?: return
        if (!target.completed && plan.isStepLocked(target)) {
            _snackbar.value = "Finish the earlier required steps first."
            return
        }
        val updated = plan.orderedSteps.map { step ->
            if (step.stepId == stepId) step.copy(completed = !step.completed) else step
        }
        persistSteps(plan.id, updated)
    }

    fun snoozeStepThreeDays(plan: Plan, stepId: String) {
        val updated = plan.orderedSteps.map { step ->
            if (step.stepId == stepId) {
                val base = maxOf(step.dueDateEpochDay, DateUtils.todayEpochDay())
                val newDue = if (step.dueDateEpochDay >= DateUtils.todayEpochDay()) {
                    step.dueDateEpochDay + 3L
                } else {
                    base + 3L
                }
                step.copy(dueDateEpochDay = newDue.coerceAtMost(100_000L))
            } else {
                step
            }
        }
        persistSteps(plan.id, updated, successToast = "Snoozed 3 days.")
    }

    fun editStep(
        plan: Plan,
        stepId: String,
        newTitle: String,
        newDescription: String,
        newDueEpochDay: Long,
    ) {
        val cleanTitle = newTitle.trim().take(200)
        if (cleanTitle.isEmpty()) {
            _snackbar.value = "Step title can't be empty."
            return
        }
        val updated = plan.orderedSteps.map { step ->
            if (step.stepId == stepId) {
                step.copy(
                    title = cleanTitle,
                    description = newDescription.trim().take(1000),
                    dueDateEpochDay = newDueEpochDay.coerceIn(0L, 100_000L),
                )
            } else {
                step
            }
        }
        persistSteps(plan.id, updated, successToast = "Step updated.")
    }

    fun addCustomStep(
        plan: Plan,
        title: String,
        description: String,
        dueEpochDay: Long,
        cost: String,
    ) {
        val cleanTitle = title.trim().take(200)
        if (cleanTitle.isEmpty()) {
            _snackbar.value = "Give your step a short title."
            return
        }
        if (plan.steps.size >= MAX_STEPS_PER_PLAN) {
            _snackbar.value = "A plan can have up to $MAX_STEPS_PER_PLAN steps."
            return
        }
        val id = "u_${UUID.randomUUID().toString().replace("-", "").take(6)}"
        val ordered = plan.orderedSteps
        val newStep = PlanStep(
            stepId = id,
            title = cleanTitle,
            description = description.trim().take(1000),
            dayOffset = dueEpochDay - plan.startDateEpochDay,
            dueDateEpochDay = dueEpochDay.coerceIn(0L, 100_000L),
            cost = cost.trim().ifBlank { "Varies, check before you pay" }.take(200),
            documents = emptyList(),
            dependsOn = emptyList(),
            sourceHint = "",
            completed = false,
            position = ordered.size.toLong(),
        )
        persistSteps(plan.id, ordered + newStep, successToast = "Step added.")
    }

    fun deleteStep(plan: Plan, stepId: String) {
        val updated = plan.orderedSteps
            .filterNot { it.stepId == stepId }
            .map { step ->
                if (stepId in step.dependsOn) {
                    step.copy(dependsOn = step.dependsOn.filterNot { it == stepId })
                } else {
                    step
                }
            }
        persistSteps(plan.id, updated, successToast = "Step removed.")
    }

    fun moveStep(plan: Plan, stepId: String, direction: Int) {
        val ordered = plan.orderedSteps.toMutableList()
        val idx = ordered.indexOfFirst { it.stepId == stepId }
        val targetIdx = idx + direction
        if (idx == -1 || targetIdx !in ordered.indices) return
        val item = ordered.removeAt(idx)
        ordered.add(targetIdx, item)
        persistSteps(plan.id, ordered)
    }

    private fun persistSteps(
        planId: String,
        steps: List<PlanStep>,
        successToast: String? = null,
    ) {
        viewModelScope.launch {
            repository.updatePlanSteps(planId, steps)
                .onSuccess {
                    if (successToast != null) _snackbar.value = successToast
                }
                .onFailure { err ->
                    _snackbar.value = friendlyFirestoreMessage(err, "Could not save changes.")
                }
        }
    }

    fun revisePlan(plan: Plan, revisionRequest: String) {
        val clean = revisionRequest.trim()
        if (clean.isEmpty()) {
            _snackbar.value = "Describe what you want to change."
            return
        }
        viewModelScope.launch {
            _revisionState.value = RevisionUiState.Loading
            try {
                val today = DateUtils.todayEpochDay()
                when (val outcome = planner.reviseRemainingSteps(plan, clean, today)) {
                    is PlanGenerationOutcome.SafetyBlock -> {
                        _revisionState.value = RevisionUiState.SafetyBlock(outcome.message, outcome.emergency)
                    }
                    is PlanGenerationOutcome.Success -> {
                        val completed = plan.orderedSteps.filter { it.completed }
                        val existingIds = completed.map { it.stepId }.toMutableSet()
                        val newRemaining = outcome.steps.mapIndexed { idx, draft ->
                            val safeId = if (existingIds.add(draft.id)) {
                                draft.id
                            } else {
                                val fallback = "r${idx + 1}_${UUID.randomUUID().toString().take(4)}"
                                existingIds.add(fallback)
                                fallback
                            }
                            val dueDay = DateUtils.computeStepDueDate(
                                startEpochDay = today,
                                targetEpochDay = plan.targetDateEpochDay,
                                dayOffset = draft.dayOffset,
                            )
                            PlanStep(
                                stepId = safeId,
                                title = draft.title,
                                description = draft.description,
                                dayOffset = dueDay - plan.startDateEpochDay,
                                dueDateEpochDay = dueDay,
                                cost = draft.cost,
                                documents = draft.documents,
                                dependsOn = draft.dependsOn,
                                sourceHint = draft.sourceHint,
                                completed = false,
                                position = (completed.size + idx).toLong(),
                            )
                        }
                        val merged = (completed + newRemaining)
                            .take(MAX_STEPS_PER_PLAN)
                            .mapIndexed { i, s -> s.copy(position = i.toLong()) }

                        repository.updateRevisedPlan(
                            planId = plan.id,
                            title = outcome.title.ifBlank { plan.title },
                            summary = outcome.summary.ifBlank { plan.summary },
                            steps = merged,
                        ).onSuccess {
                            _revisionState.value = RevisionUiState.Idle
                            _snackbar.value = "Updated remaining steps. Completed steps kept."
                        }.onFailure { err ->
                            _revisionState.value = RevisionUiState.Error(
                                friendlyFirestoreMessage(err, "Couldn't save the revised plan.")
                            )
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Plan revision timed out", e)
                _revisionState.value = RevisionUiState.Error("Updating took too long. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Plan revision failed", e)
                _revisionState.value = RevisionUiState.Error(friendlyAiError(e))
            }
        }
    }

    fun dismissRevisionFeedback() {
        _revisionState.value = RevisionUiState.Idle
    }

    fun deletePlan(plan: Plan) {
        viewModelScope.launch {
            repository.deletePlan(plan)
                .onSuccess {
                    _screen.value = WayvoScreen.Home
                    _snackbar.value = "Plan deleted."
                }
                .onFailure { err ->
                    _snackbar.value = friendlyFirestoreMessage(err, "Could not delete plan.")
                }
        }
    }

    fun sharePlan(plan: Plan) {
        if (_isSharing.value) return
        viewModelScope.launch {
            _isSharing.value = true
            repository.publishSharedPlan(plan)
                .onSuccess { shareId ->
                    val link = "$WAYVO_SHARE_SCHEME_PREFIX$shareId"
                    val plainText = DateUtils.formatPlanAsPlainText(plan, shareLink = link)
                    _shareDialog.value = ShareDialogData(
                        shareId = shareId,
                        deepLink = link,
                        plainText = plainText,
                        planTitle = plan.title,
                    )
                }
                .onFailure { err ->
                    _snackbar.value = friendlyFirestoreMessage(err, "Could not create a share link.")
                }
            _isSharing.value = false
        }
    }

    fun dismissShareDialog() {
        _shareDialog.value = null
    }

    fun openSharedPlan(rawInput: String) {
        val shareId = extractShareId(rawInput)
        if (shareId.isEmpty()) {
            _snackbar.value = "Enter a valid Wayvo share link or code."
            return
        }
        _screen.value = WayvoScreen.SharedPlanView(shareId)
        viewModelScope.launch {
            _sharedPlanState.value = SharedPlanUiState.Loading
            repository.getSharedPlan(shareId)
                .onSuccess { shared ->
                    _sharedPlanState.value = if (shared == null) {
                        SharedPlanUiState.NotFound
                    } else {
                        SharedPlanUiState.Success(shared.toReadOnlyPlan())
                    }
                }
                .onFailure { err ->
                    _sharedPlanState.value = SharedPlanUiState.Error(
                        friendlyFirestoreMessage(err, err.message ?: "Could not load shared plan.")
                    )
                }
        }
    }

    private fun extractShareId(raw: String): String {
        val trimmed = raw.trim()
        val withoutScheme = when {
            trimmed.startsWith(WAYVO_SHARE_SCHEME_PREFIX, ignoreCase = true) ->
                trimmed.removePrefix(WAYVO_SHARE_SCHEME_PREFIX)
            "/plan/" in trimmed -> trimmed.substringAfterLast("/plan/")
            else -> trimmed
        }
        return withoutScheme.substringBefore("?").substringBefore("#").trim('/')
    }

    private fun friendlyAiError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            "app check" in msg.lowercase() || "403" in msg ->
                "AI service authorization failed (App Check). Please reopen the app or try again."
            "quota" in msg.lowercase() || "429" in msg ->
                "The AI planner is busy right now. Please wait a moment and try again."
            e is org.json.JSONException || e is IllegalArgumentException ->
                "We couldn't build a clean plan from that response. Please tap Try again."
            else -> msg.ifBlank { "Something went wrong while building your plan. Please try again." }
        }
    }
}
