package com.example.data

import android.content.Context
import com.example.R
import com.example.model.DAILY_PLAN_LIMIT
import com.example.model.MAX_STEPS_PER_PLAN
import com.example.model.Plan
import com.example.model.PlanStep
import com.example.model.SharedPlan
import com.example.model.UserProfile
import com.example.util.DateUtils
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

class WayvoRepository(private val db: FirebaseFirestore) {

    // Always initialize with the named database from R.string.firestore_database_id
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("Please sign in with Google first.")
        }
        return uid
    }

    private fun userDocRef(uid: String) = db.collection("users").document(uid)
    private fun plansCollection(uid: String) = userDocRef(uid).collection("plans")
    private fun sharedPlansCollection() = db.collection("shared_plans")

    suspend fun ensureUserProfile(): Result<Unit> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Not signed in."))
        val path = "users/$uid"
        return try {
            val user = auth.currentUser ?: throw IllegalStateException("Not signed in.")
            val ref = userDocRef(uid)
            val snapshot = ref.get().await()
            val displayName = (user.displayName ?: "Wayvo User").trim().take(120)
            val email = user.email?.trim()?.take(256)?.takeIf { it.isNotBlank() }
            val photoUrl = user.photoUrl?.toString()?.trim()?.take(500)?.takeIf { it.isNotBlank() }

            if (!snapshot.exists()) {
                val payload = mutableMapOf<String, Any?>(
                    "userId" to uid,
                    "displayName" to displayName,
                    "email" to email,
                    "photoUrl" to photoUrl,
                    "rateLimitDate" to DateUtils.todayIsoDate(),
                    "plansCreatedToday" to 0L,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                ref.set(payload).await()
            } else {
                val updates = mutableMapOf<String, Any?>(
                    "displayName" to displayName,
                    "email" to email,
                    "photoUrl" to photoUrl,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                ref.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeUserProfile(): Flow<UserProfile?> = flow {
        val uid = requireUserId()
        val path = "users/$uid"
        emitAll(
            userDocRef(uid)
                .snapshots()
                .map { snapshot ->
                    if (!snapshot.exists()) null
                    else snapshot.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observePlans(): Flow<List<Plan>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/plans"
        emitAll(
            plansCollection(uid)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc ->
                        doc.toObject(Plan::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun canCreatePlanToday(): Result<Int> {
        val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("Not signed in."))
        val path = "users/$uid"
        return try {
            val today = DateUtils.todayIsoDate()
            val snap = userDocRef(uid).get().await()
            val savedDate = snap.getString("rateLimitDate").orEmpty()
            val count = (snap.data?.get("plansCreatedToday") as? Number)?.toInt() ?: 0
            val usedToday = if (savedDate == today) count else 0
            val remaining = (DAILY_PLAN_LIMIT - usedToday).coerceAtLeast(0)
            Result.success(remaining)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun createPlanWithRateLimit(
        goal: String,
        title: String,
        summary: String,
        startDateEpochDay: Long,
        targetDateEpochDay: Long?,
        steps: List<PlanStep>,
    ): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/plans"
        return try {
            val uid = requireUserId()
            val cleanGoal = goal.trim().take(1000)
            val cleanTitle = title.trim().take(200)
            require(cleanGoal.isNotEmpty()) { "Goal cannot be empty." }
            require(cleanTitle.isNotEmpty()) { "Plan title cannot be empty." }

            val boundedSteps = steps.take(MAX_STEPS_PER_PLAN).mapIndexed { index, step ->
                step.copy(position = index.toLong())
            }
            val completedCount = boundedSteps.count { it.completed }.toLong()
            val totalCount = boundedSteps.size.toLong()
            val today = DateUtils.todayIsoDate()

            val userRef = userDocRef(uid)
            val planRef = plansCollection(uid).document()
            docPath = planRef.path

            val planPayload = mutableMapOf<String, Any?>(
                "userId" to uid,
                "goal" to cleanGoal,
                "title" to cleanTitle,
                "summary" to summary.trim().take(1000),
                "startDateEpochDay" to startDateEpochDay,
                "targetDateEpochDay" to targetDateEpochDay,
                "steps" to boundedSteps.map { it.toFirestoreMap() },
                "completedCount" to completedCount,
                "totalCount" to totalCount,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }

            val user = auth.currentUser
            db.runTransaction { tx ->
                val userSnap = tx.get(userRef)
                if (!userSnap.exists()) {
                    val profilePayload = mutableMapOf<String, Any?>(
                        "userId" to uid,
                        "displayName" to (user?.displayName ?: "Wayvo User").trim().take(120),
                        "email" to user?.email?.trim()?.take(256)?.takeIf { it.isNotBlank() },
                        "photoUrl" to user?.photoUrl?.toString()?.trim()?.take(500)?.takeIf { it.isNotBlank() },
                        "rateLimitDate" to today,
                        "plansCreatedToday" to 1L,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ).filterValues { it != null }
                    tx.set(userRef, profilePayload)
                } else {
                    val savedDate = userSnap.getString("rateLimitDate").orEmpty()
                    val currentCount = (userSnap.data?.get("plansCreatedToday") as? Number)?.toLong() ?: 0L
                    val nextCount = if (savedDate == today) currentCount + 1L else 1L
                    if (nextCount > DAILY_PLAN_LIMIT) {
                        throw RateLimitExceededException()
                    }
                    tx.update(
                        userRef,
                        mapOf(
                            "rateLimitDate" to today,
                            "plansCreatedToday" to nextCount,
                            "updatedAt" to FieldValue.serverTimestamp(),
                        )
                    )
                }
                tx.set(planRef, planPayload)
            }.await()

            Result.success(planRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RateLimitExceededException) {
            Result.failure(e)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updatePlanSteps(planId: String, steps: List<PlanStep>): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/plans/$planId"
        return try {
            val uid = requireUserId()
            require(planId.isNotBlank()) { "Plan ID must not be blank." }
            val normalized = steps.take(MAX_STEPS_PER_PLAN).mapIndexed { index, step ->
                step.copy(position = index.toLong())
            }
            val ref = plansCollection(uid).document(planId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "steps" to normalized.map { it.toFirestoreMap() },
                    "completedCount" to normalized.count { it.completed }.toLong(),
                    "totalCount" to normalized.size.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateRevisedPlan(
        planId: String,
        title: String,
        summary: String,
        steps: List<PlanStep>,
    ): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/plans/$planId"
        return try {
            val uid = requireUserId()
            require(planId.isNotBlank()) { "Plan ID must not be blank." }
            val normalized = steps.take(MAX_STEPS_PER_PLAN).mapIndexed { index, step ->
                step.copy(position = index.toLong())
            }
            val ref = plansCollection(uid).document(planId)
            docPath = ref.path
            ref.update(
                mapOf(
                    "title" to title.trim().take(200),
                    "summary" to summary.trim().take(1000),
                    "steps" to normalized.map { it.toFirestoreMap() },
                    "completedCount" to normalized.count { it.completed }.toLong(),
                    "totalCount" to normalized.size.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deletePlan(plan: Plan): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/plans/${plan.id}"
        return try {
            val uid = requireUserId()
            require(plan.id.isNotBlank()) { "Plan ID must not be blank." }
            val ref = plansCollection(uid).document(plan.id)
            docPath = ref.path
            ref.delete().await()

            // Best-effort cleanup of any published read-only snapshot
            val shareId = plan.shareId
            if (!shareId.isNullOrBlank()) {
                try {
                    sharedPlansCollection().document(shareId).delete().await()
                } catch (e: Exception) {
                    handleFirestoreError(e, OperationType.DELETE, "shared_plans/$shareId")
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    suspend fun publishSharedPlan(plan: Plan): Result<String> {
        var docPath = "shared_plans"
        return try {
            val uid = requireUserId()
            val existingShareId = plan.shareId?.takeIf { it.isNotBlank() }
            val shareId = existingShareId ?: UUID.randomUUID().toString().replace("-", "").take(16)
            val sharedRef = sharedPlansCollection().document(shareId)
            docPath = sharedRef.path

            val normalized = plan.orderedSteps.take(MAX_STEPS_PER_PLAN).mapIndexed { index, step ->
                step.copy(position = index.toLong())
            }

            if (existingShareId != null) {
                val snap = sharedRef.get().await()
                if (snap.exists()) {
                    val updates = mutableMapOf<String, Any?>(
                        "title" to plan.title.trim().take(200),
                        "summary" to plan.summary.trim().take(1000),
                        "targetDateEpochDay" to plan.targetDateEpochDay,
                        "steps" to normalized.map { it.toFirestoreMap() },
                        "completedCount" to normalized.count { it.completed }.toLong(),
                        "totalCount" to normalized.size.toLong(),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ).filterValues { it != null }
                    sharedRef.update(updates).await()
                    return Result.success(shareId)
                }
            }

            val payload = mutableMapOf<String, Any?>(
                "ownerId" to uid,
                "sourcePlanId" to plan.id,
                "title" to plan.title.trim().take(200),
                "summary" to plan.summary.trim().take(1000),
                "startDateEpochDay" to plan.startDateEpochDay,
                "targetDateEpochDay" to plan.targetDateEpochDay,
                "steps" to normalized.map { it.toFirestoreMap() },
                "completedCount" to normalized.count { it.completed }.toLong(),
                "totalCount" to normalized.size.toLong(),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }
            sharedRef.set(payload).await()

            plansCollection(uid).document(plan.id).update(
                mapOf(
                    "shareId" to shareId,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()

            Result.success(shareId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun getSharedPlan(shareId: String): Result<SharedPlan?> {
        val cleanId = shareId.trim()
        val path = "shared_plans/$cleanId"
        return try {
            requireUserId()
            require(cleanId.matches(Regex("^[a-zA-Z0-9_\\-]{1,64}$"))) {
                "That share link doesn't look valid."
            }
            val snap = sharedPlansCollection().document(cleanId).get().await()
            if (!snap.exists()) {
                Result.success(null)
            } else {
                Result.success(
                    snap.toObject(SharedPlan::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }
}

class RateLimitExceededException :
    Exception("You've reached today's limit of $DAILY_PLAN_LIMIT new plans. Come back tomorrow to build more.")
