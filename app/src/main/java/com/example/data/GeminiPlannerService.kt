package com.example.data

import android.util.Log
import com.example.model.FollowUpOutcome
import com.example.model.GeneratedStepDraft
import com.example.model.Plan
import com.example.model.PlanGenerationOutcome
import com.example.util.DateUtils
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "GeminiPlannerService"
private const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
private const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private val WAYVO_SYSTEM_PROMPT = """
You are Wayvo, a calm, friendly, plain-language life-task planner.
Follow these strict rules on every response:
- Make plans specific and practical: 5 to 12 steps, ordered logically, with realistic timing.
- Use plain, friendly, short sentences.
- Never invent exact fees, legal deadlines, form numbers, or URLs. If unsure, say "Varies, check the official site" (or "Varies, check before you pay" for costs) and use sourceHint instead of a link.
- For legal, medical, financial, immigration, or safety topics, add a step that suggests talking to a qualified professional, and keep advice general.
- If the goal involves a medical emergency, danger, abuse, or self-harm, do not build a plan. Set status to "emergency" and put a short, kind safetyMessage telling the person to contact local emergency services or a crisis line, and offer to help with other goals.
- If the goal is harmful or illegal, set status to "declined" and politely decline in safetyMessage.
- Write in the same language the user wrote the goal in.
- Return only JSON matching the schema, no extra text.
""".trimIndent()

class GeminiPlannerService {

    private val followUpSchema = Schema.obj(
        properties = mapOf(
            "status" to Schema.enumeration(
                values = listOf("ok", "emergency", "declined"),
                description = "Safety classification of the goal."
            ),
            "safetyMessage" to Schema.string(
                description = "Short kind message when status is emergency or declined; empty string otherwise."
            ),
            "questions" to Schema.array(
                items = Schema.string(),
                description = "0 to 3 short open-ended free-text follow-up questions that would meaningfully change the plan (location, budget, timing, who is involved). Never multiple choice. Empty if goal is clear or blocked."
            ),
        )
    )

    private val stepSchema = Schema.obj(
        properties = mapOf(
            "id" to Schema.string(description = "Short unique step id such as s1, s2, s3."),
            "title" to Schema.string(description = "Short action title."),
            "description" to Schema.string(description = "1 to 3 sentences in plain language."),
            "dayOffset" to Schema.integer(description = "Days after start date, or negative days before target date when a target date is provided."),
            "cost" to Schema.string(description = "Estimate range or 'Varies, check before you pay' (never invent exact fees)."),
            "documents" to Schema.array(
                items = Schema.string(),
                description = "Items or documents the user needs, or empty list."
            ),
            "dependsOn" to Schema.array(
                items = Schema.string(),
                description = "IDs of earlier steps that must be finished first, or empty list."
            ),
            "sourceHint" to Schema.string(description = "What to search for or which official site type to check (no URLs), or empty string."),
        )
    )

    private val planSchema = Schema.obj(
        properties = mapOf(
            "status" to Schema.enumeration(
                values = listOf("ok", "emergency", "declined"),
                description = "Safety classification of the goal."
            ),
            "safetyMessage" to Schema.string(
                description = "Short kind message when status is emergency or declined; empty string otherwise."
            ),
            "title" to Schema.string(description = "Short plan title."),
            "summary" to Schema.string(description = "One or two sentences summarizing the plan."),
            "steps" to Schema.array(
                items = stepSchema,
                description = "5 to 12 ordered practical steps (or empty if status is not ok)."
            ),
        )
    )

    private val systemInstructionContent = content { text(WAYVO_SYSTEM_PROMPT) }

    private fun buildModel(
        modelName: String,
        level: ThinkingLevel,
        schema: Schema,
        maxTokens: Int,
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        systemInstruction = systemInstructionContent,
        generationConfig = generationConfig {
            responseMimeType = "application/json"
            responseSchema = schema
            maxOutputTokens = maxTokens
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        }
    )

    // Lazy initialization so Firebase.ai runs only after App Check is configured in MainActivity.
    private val primaryFollowUpModel by lazy {
        buildModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW, followUpSchema, 2048)
    }
    private val fallbackFollowUpModel by lazy {
        buildModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL, followUpSchema, 2048)
    }

    private val primaryPlanModel by lazy {
        buildModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW, planSchema, 8192)
    }
    private val fallbackPlanModel by lazy {
        buildModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL, planSchema, 8192)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
        }
        return false
    }

    private suspend fun streamJsonWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        prompt: String,
    ): String {
        suspend fun collectStream(model: GenerativeModel): String {
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            return buffer.toString()
        }

        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { collectStream(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { collectStream(fallback) }
    }

    suspend fun generateFollowUpQuestions(goal: String): FollowUpOutcome {
        val prompt = """
            The user wants to get this done:
            "$goal"

            First check safety:
            - If this involves a medical emergency, danger, abuse, or self-harm, set status to "emergency" and write a short, kind message advising to contact local emergency services or a crisis line, offering to help with other goals.
            - If this is harmful or illegal, set status to "declined" and politely decline.
            - Otherwise set status to "ok" and decide if 0 to 3 short free-text follow-up questions would meaningfully change the plan (such as location, budget, timing, or who is involved). Do NOT use multiple choice. Keep each question under 16 words. Write in the same language as the user's goal.
        """.trimIndent()

        var lastError: Exception? = null
        repeat(2) { attempt ->
            try {
                val raw = streamJsonWithFallback(primaryFollowUpModel, fallbackFollowUpModel, prompt)
                return parseFollowUpJson(raw)
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    lastError = e
                    if (attempt == 1) throw e
                } else {
                    throw e
                }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Invalid follow-up JSON on attempt ${attempt + 1}; retrying", e)
                lastError = e
            } catch (e: org.json.JSONException) {
                Log.w(TAG, "Malformed follow-up JSON on attempt ${attempt + 1}; retrying", e)
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Could not parse follow-up questions.")
    }

    suspend fun generatePlan(
        goal: String,
        qaPairs: List<Pair<String, String>>,
        startEpochDay: Long,
        targetEpochDay: Long?,
    ): PlanGenerationOutcome {
        val startIso = DateUtils.formatIsoDate(startEpochDay)
        val qaBlock = if (qaPairs.isEmpty()) {
            "None provided."
        } else {
            qaPairs.joinToString("\n") { (q, a) ->
                "- Q: $q\n  A: ${a.ifBlank { "(skipped)" }}"
            }
        }
        val targetBlock = if (targetEpochDay != null) {
            val targetIso = DateUtils.formatIsoDate(targetEpochDay)
            val spanDays = targetEpochDay - startEpochDay
            "Target completion date: $targetIso ($spanDays days from start $startIso). You may use negative dayOffset values (days before the target date, e.g. -14, -7, 0) or non-negative dayOffset values (days after start date $startIso, staying within 0..$spanDays)."
        } else {
            "Target completion date: not specified. Use non-negative dayOffset values representing realistic days after start date $startIso."
        }

        val prompt = """
            Build a clear, practical step-by-step plan for this goal:
            Goal: "$goal"
            Start date: $startIso
            $targetBlock

            Follow-up context:
            $qaBlock

            Requirements:
            - 5 to 12 logical steps (unless status is emergency or declined).
            - Step IDs: "s1", "s2", ... in order.
            - dependsOn must only reference IDs of earlier steps in this plan.
            - Never invent exact fees, legal deadlines, form numbers, or URLs. Use "Varies, check before you pay" or "Varies, check the official site" when unsure.
            - Include a professional consultation step for legal, medical, financial, immigration, or safety topics.
            - Write in the same language as the user's goal.
        """.trimIndent()

        return runValidatedPlanGeneration(prompt, minSteps = 1)
    }

    suspend fun reviseRemainingSteps(
        plan: Plan,
        revisionRequest: String,
        todayEpochDay: Long,
    ): PlanGenerationOutcome {
        val completedSteps = plan.orderedSteps.filter { it.completed }
        val completedIds = completedSteps.map { it.stepId }
        val completedSummary = if (completedSteps.isEmpty()) {
            "None completed yet."
        } else {
            completedSteps.joinToString("\n") { step ->
                "- [${step.stepId}] ${step.title} (DONE, due ${DateUtils.formatIsoDate(step.dueDateEpochDay)})"
            }
        }
        val remainingSummary = plan.orderedSteps.filter { !it.completed }.joinToString("\n") { step ->
            "- [${step.stepId}] ${step.title} (due ${DateUtils.formatIsoDate(step.dueDateEpochDay)}, cost: ${step.cost})"
        }.ifBlank { "No remaining steps currently." }

        val targetInfo = plan.targetDateEpochDay?.let {
            "Current target date: ${DateUtils.formatIsoDate(it)}."
        } ?: "No fixed target date."

        val prompt = """
            The user wants to revise an existing Wayvo plan.
            Original goal: "${plan.goal}"
            Current title: "${plan.title}"
            Current summary: "${plan.summary}"
            Plan start date: ${DateUtils.formatIsoDate(plan.startDateEpochDay)}
            Today's date: ${DateUtils.formatIsoDate(todayEpochDay)}
            $targetInfo

            COMPLETED steps (DO NOT regenerate or include these in your returned steps array; they will be kept automatically):
            $completedSummary

            Current UNFINISHED steps to replace:
            $remainingSummary

            User's requested change:
            "$revisionRequest"

            Instructions:
            - Keep the title/summary updated if the change affects them.
            - Return ONLY the NEW remaining unfinished steps in the "steps" array (1 to 12 practical steps).
            - Use fresh step IDs like "r1", "r2", ... that do NOT collide with completed IDs (${completedIds.joinToString(", ").ifBlank { "none" }}).
            - dependsOn may reference earlier new step IDs (or omit already-completed IDs).
            - Use dayOffset relative to today (${DateUtils.formatIsoDate(todayEpochDay)}) as 0, 1, 2... (or negative relative to target date if appropriate).
            - Write in the same language as the user's plan/request.
            - Still enforce all safety, emergency, and no-invented-fees rules.
        """.trimIndent()

        return runValidatedPlanGeneration(prompt, minSteps = 1)
    }

    private suspend fun runValidatedPlanGeneration(
        prompt: String,
        minSteps: Int,
    ): PlanGenerationOutcome {
        var lastError: Exception? = null
        // Validate and parse JSON; automatically retry once if invalid.
        repeat(2) { attempt ->
            try {
                val raw = streamJsonWithFallback(primaryPlanModel, fallbackPlanModel, prompt)
                return parseAndValidatePlanJson(raw, minSteps)
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    throw e
                } else {
                    throw e
                }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Plan JSON validation failed on attempt ${attempt + 1}: ${e.message}", e)
                lastError = e
            } catch (e: org.json.JSONException) {
                Log.w(TAG, "Plan JSON parsing failed on attempt ${attempt + 1}: ${e.message}", e)
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("We couldn't format that plan cleanly. Please try again.")
    }

    private fun parseFollowUpJson(raw: String): FollowUpOutcome {
        require(raw.isNotBlank()) { "Empty follow-up response." }
        val json = JSONObject(raw)
        val status = json.optString("status", "ok").lowercase()
        val safetyMessage = json.optString("safetyMessage", "").trim()
        if (status == "emergency") {
            return FollowUpOutcome.SafetyBlock(
                message = safetyMessage.ifBlank {
                    "If you or someone else is in immediate danger or having a medical emergency, please contact your local emergency services or a crisis helpline right away. Whenever you're ready, I'm here to help with everyday plans."
                },
                emergency = true,
            )
        }
        if (status == "declined") {
            return FollowUpOutcome.SafetyBlock(
                message = safetyMessage.ifBlank {
                    "I can't help build a plan for that goal. If you have another everyday task or goal, I'd be glad to help."
                },
                emergency = false,
            )
        }
        val questionsArray = json.optJSONArray("questions") ?: JSONArray()
        val questions = (0 until questionsArray.length())
            .map { questionsArray.optString(it, "").trim() }
            .filter { it.isNotBlank() }
            .take(3)
        return FollowUpOutcome.Questions(questions)
    }

    private fun parseAndValidatePlanJson(raw: String, minSteps: Int): PlanGenerationOutcome {
        require(raw.isNotBlank()) { "Model returned an empty response." }
        val json = JSONObject(raw)
        val status = json.optString("status", "ok").lowercase()
        val safetyMessage = json.optString("safetyMessage", "").trim()

        if (status == "emergency") {
            return PlanGenerationOutcome.SafetyBlock(
                message = safetyMessage.ifBlank {
                    "If you or someone else is in immediate danger or having a medical emergency, please call your local emergency services or reach out to a crisis line right now. I'm happy to help with other goals anytime."
                },
                emergency = true,
            )
        }
        if (status == "declined") {
            return PlanGenerationOutcome.SafetyBlock(
                message = safetyMessage.ifBlank {
                    "I can't create a plan for that request. Try sharing another everyday goal and I'll map it out step by step."
                },
                emergency = false,
            )
        }

        val title = json.optString("title", "").trim()
        require(title.isNotBlank()) { "Plan title is missing." }
        val summary = json.optString("summary", "").trim()
        val stepsArray = json.optJSONArray("steps") ?: throw IllegalArgumentException("Steps array is missing.")
        require(stepsArray.length() >= minSteps) { "Plan returned no steps." }

        val drafts = mutableListOf<GeneratedStepDraft>()
        val seenIds = mutableSetOf<String>()

        for (i in 0 until stepsArray.length().coerceAtMost(20)) {
            val obj = stepsArray.optJSONObject(i) ?: throw IllegalArgumentException("Step $i is not an object.")
            val rawId = obj.optString("id", "").trim().ifBlank { "s${i + 1}" }
            val stepId = if (seenIds.add(rawId)) rawId else "s${i + 1}_${seenIds.size}"
            seenIds.add(stepId)

            val stepTitle = obj.optString("title", "").trim()
            require(stepTitle.isNotBlank()) { "Step $stepId title is missing." }
            val description = obj.optString("description", "").trim()
            val dayOffset = obj.optLong("dayOffset", i.toLong())
            val cost = obj.optString("cost", "").trim().ifBlank { "Varies, check before you pay" }
            val docsArray = obj.optJSONArray("documents") ?: JSONArray()
            val documents = (0 until docsArray.length())
                .map { docsArray.optString(it, "").trim() }
                .filter { it.isNotBlank() }
                .take(15)
            val depsArray = obj.optJSONArray("dependsOn") ?: JSONArray()
            val validPrevIds = drafts.map { it.id }.toSet()
            val dependsOn = (0 until depsArray.length())
                .map { depsArray.optString(it, "").trim() }
                .filter { it in validPrevIds }
                .distinct()
            val sourceHint = obj.optString("sourceHint", "").trim()

            drafts.add(
                GeneratedStepDraft(
                    id = stepId,
                    title = stepTitle,
                    description = description,
                    dayOffset = dayOffset,
                    cost = cost,
                    documents = documents,
                    dependsOn = dependsOn,
                    sourceHint = sourceHint,
                )
            )
        }

        return PlanGenerationOutcome.Success(
            title = title.take(200),
            summary = summary.take(1000),
            steps = drafts,
        )
    }
}
