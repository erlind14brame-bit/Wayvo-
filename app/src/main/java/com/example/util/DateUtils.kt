package com.example.util

import com.example.model.Plan
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val MILLIS_PER_DAY = 86_400_000L

object DateUtils {
    private val utcTz: TimeZone = TimeZone.getTimeZone("UTC")

    fun todayEpochDay(): Long {
        val local = Calendar.getInstance()
        val utc = Calendar.getInstance(utcTz).apply {
            clear()
            set(
                local.get(Calendar.YEAR),
                local.get(Calendar.MONTH),
                local.get(Calendar.DAY_OF_MONTH),
                0,
                0,
                0
            )
            set(Calendar.MILLISECOND, 0)
        }
        return utc.timeInMillis / MILLIS_PER_DAY
    }

    fun todayIsoDate(): String = formatIsoDate(todayEpochDay())

    fun epochDayToUtcMillis(epochDay: Long): Long = epochDay * MILLIS_PER_DAY

    fun utcMillisToEpochDay(utcMillis: Long): Long = Math.floorDiv(utcMillis, MILLIS_PER_DAY)

    fun formatIsoDate(epochDay: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = utcTz }
        return sdf.format(Date(epochDayToUtcMillis(epochDay)))
    }

    fun formatShortDate(epochDay: Long): String {
        val today = todayEpochDay()
        val sdf = if (yearOf(epochDay) == yearOf(today)) {
            SimpleDateFormat("MMM d", Locale.getDefault())
        } else {
            SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
        }
        sdf.timeZone = utcTz
        return sdf.format(Date(epochDayToUtcMillis(epochDay)))
    }

    fun formatRelativeDueLabel(dueEpochDay: Long, todayEpochDay: Long = todayEpochDay()): String {
        val diff = dueEpochDay - todayEpochDay
        val dateText = formatShortDate(dueEpochDay)
        return when {
            diff < -1 -> "Overdue by ${-diff} days · $dateText"
            diff == -1L -> "Overdue by 1 day · $dateText"
            diff == 0L -> "Due today · $dateText"
            diff == 1L -> "Due tomorrow · $dateText"
            diff <= 7L -> "In $diff days · $dateText"
            else -> "Due $dateText"
        }
    }

    private fun yearOf(epochDay: Long): Int {
        val cal = Calendar.getInstance(utcTz).apply {
            timeInMillis = epochDayToUtcMillis(epochDay)
        }
        return cal.get(Calendar.YEAR)
    }

    fun computeStepDueDate(
        startEpochDay: Long,
        targetEpochDay: Long?,
        dayOffset: Long,
    ): Long {
        return when {
            targetEpochDay != null && dayOffset < 0L -> targetEpochDay + dayOffset
            targetEpochDay != null && dayOffset == 0L -> startEpochDay
            else -> startEpochDay + dayOffset
        }.coerceIn(0L, 100_000L)
    }

    fun formatPlanAsPlainText(plan: Plan, shareLink: String? = null): String {
        val sb = StringBuilder()
        sb.appendLine(plan.title)
        if (plan.summary.isNotBlank()) {
            sb.appendLine(plan.summary)
        }
        sb.appendLine("Progress: ${plan.steps.count { it.completed }}/${plan.steps.size} (${plan.progressPercent}%)")
        plan.targetDateEpochDay?.let {
            sb.appendLine("Target date: ${formatShortDate(it)}")
        }
        sb.appendLine()
        plan.orderedSteps.forEachIndexed { index, step ->
            val mark = if (step.completed) "[x]" else "[ ]"
            sb.appendLine("${index + 1}. $mark ${step.title} (${formatShortDate(step.dueDateEpochDay)})")
            if (step.description.isNotBlank()) {
                sb.appendLine("   ${step.description}")
            }
            if (step.cost.isNotBlank()) {
                sb.appendLine("   Cost: ${step.cost}")
            }
            if (step.documents.isNotEmpty()) {
                sb.appendLine("   You need: ${step.documents.joinToString(", ")}")
            }
            if (step.sourceHint.isNotBlank()) {
                sb.appendLine("   Where to check: ${step.sourceHint}")
            }
            sb.appendLine()
        }
        if (!shareLink.isNullOrBlank()) {
            sb.appendLine("Open read-only in Wayvo: $shareLink")
            sb.appendLine()
        }
        sb.append("Note: This plan is a general guide made by AI. Rules, prices, and deadlines change, so confirm important details with official sources.")
        return sb.toString().trim()
    }
}
