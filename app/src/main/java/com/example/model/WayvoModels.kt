package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

const val DAILY_PLAN_LIMIT = 10
const val MAX_STEPS_PER_PLAN = 50
const val WAYVO_SHARE_SCHEME_PREFIX = "wayvo://plan/"

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String? = null,
    val photoUrl: String? = null,
    val rateLimitDate: String = "",
    val plansCreatedToday: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class PlanStep(
    val stepId: String = "",
    val title: String = "",
    val description: String = "",
    val dayOffset: Long = 0L,
    val dueDateEpochDay: Long = 0L,
    val cost: String = "Varies, check before you pay",
    val documents: List<String> = emptyList(),
    val dependsOn: List<String> = emptyList(),
    val sourceHint: String = "",
    val completed: Boolean = false,
    val position: Long = 0L,
) {
    fun toFirestoreMap(): Map<String, Any> = mapOf(
        "stepId" to stepId.take(64),
        "title" to title.take(200),
        "description" to description.take(1000),
        "dayOffset" to dayOffset,
        "dueDateEpochDay" to dueDateEpochDay,
        "cost" to cost.ifBlank { "Varies, check before you pay" }.take(200),
        "documents" to documents.filter { it.isNotBlank() }.take(20).map { it.take(150) },
        "dependsOn" to dependsOn.filter { it.isNotBlank() }.take(20).map { it.take(64) },
        "sourceHint" to sourceHint.take(300),
        "completed" to completed,
        "position" to position,
    )
}

@Keep
@IgnoreExtraProperties
data class Plan(
    @DocumentId val id: String = "",
    val userId: String = "",
    val goal: String = "",
    val title: String = "",
    val summary: String = "",
    val startDateEpochDay: Long = 0L,
    val targetDateEpochDay: Long? = null,
    val shareId: String? = null,
    val steps: List<PlanStep> = emptyList(),
    val completedCount: Long = 0L,
    val totalCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val orderedSteps: List<PlanStep>
        get() = steps.sortedBy { it.position }

    val progressFraction: Float
        get() {
            val total = steps.size
            if (total == 0) return 0f
            return steps.count { it.completed }.toFloat() / total.toFloat()
        }

    val progressPercent: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)

    fun unfinishedDependencyTitles(step: PlanStep): List<String> {
        if (step.dependsOn.isEmpty()) return emptyList()
        val byId = steps.associateBy { it.stepId }
        return step.dependsOn.mapNotNull { depId ->
            val dep = byId[depId]
            if (dep != null && !dep.completed) dep.title else null
        }
    }

    fun isStepLocked(step: PlanStep): Boolean =
        !step.completed && unfinishedDependencyTitles(step).isNotEmpty()
}

@Keep
@IgnoreExtraProperties
data class SharedPlan(
    @DocumentId val id: String = "",
    val ownerId: String = "",
    val sourcePlanId: String = "",
    val title: String = "",
    val summary: String = "",
    val startDateEpochDay: Long = 0L,
    val targetDateEpochDay: Long? = null,
    val steps: List<PlanStep> = emptyList(),
    val completedCount: Long = 0L,
    val totalCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toReadOnlyPlan(): Plan = Plan(
        id = id,
        userId = ownerId,
        goal = "",
        title = title,
        summary = summary,
        startDateEpochDay = startDateEpochDay,
        targetDateEpochDay = targetDateEpochDay,
        shareId = id,
        steps = steps,
        completedCount = completedCount,
        totalCount = totalCount,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}

data class DueSoonItem(
    val planId: String,
    val planTitle: String,
    val step: PlanStep,
    val overdue: Boolean,
    val daysDelta: Long,
)

sealed interface FollowUpOutcome {
    data class Questions(val questions: List<String>) : FollowUpOutcome
    data class SafetyBlock(val message: String, val emergency: Boolean) : FollowUpOutcome
}

data class GeneratedStepDraft(
    val id: String,
    val title: String,
    val description: String,
    val dayOffset: Long,
    val cost: String,
    val documents: List<String>,
    val dependsOn: List<String>,
    val sourceHint: String,
)

sealed interface PlanGenerationOutcome {
    data class Success(
        val title: String,
        val summary: String,
        val steps: List<GeneratedStepDraft>,
    ) : PlanGenerationOutcome

    data class SafetyBlock(
        val message: String,
        val emergency: Boolean,
    ) : PlanGenerationOutcome
}
