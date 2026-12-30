/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

internal enum class TaskPhase {
    REVIEW,
    RUNNING,
    PAUSED,
    FAILED,
    FINISHED,
}

internal data class StepResult
@JvmOverloads
constructor(
    val text: String,
    val rainChance: Int? = null,
    val draft: Draft? = null,
    val skipped: Boolean = false,
    val requested: Boolean = false,
    val actualVolume: Int? = null,
    val receipt: ActionReceipt? = null,
    val dailyHigh: Double? = null,
)

/** Only confirmed steps advance the cursor. No completed phone action can be replayed. */
internal data class TaskProgress
@JvmOverloads
constructor(
    val plan: TaskPlan,
    val results: List<StepResult> = emptyList(),
    val phase: TaskPhase = TaskPhase.REVIEW,
    val issue: String? = null,
) {
    val index
        get() = results.size

    val next
        get() = plan.steps.getOrNull(index)

    val recheckForecast
        get() =
            phase in listOf(TaskPhase.PAUSED, TaskPhase.FAILED) &&
                (next as? TaskStep.Device)?.ifRainAtLeast != null

    val missingCity
        get() =
            plan.steps.drop(index).filterIsInstance<TaskStep.WeatherCheck>().firstOrNull {
                it.forecast.city.isBlank()
            }

    val missingThreshold
        get() =
            plan.steps.drop(index).filterIsInstance<TaskStep.Device>().firstOrNull {
                it.needsThreshold
            }

    val ready
        get() = missingCity == null && missingThreshold == null

    fun editParameter(index: Int): TaskProgress {
        check(phase == TaskPhase.REVIEW && ready)
        val steps = plan.steps.toMutableList()
        steps[index] =
            when (val step = steps[index]) {
                is TaskStep.WeatherCheck -> step.copy(forecast = step.forecast.copy(city = ""))
                is TaskStep.Device -> {
                    require(step.ifRainAtLeast != null)
                    step.copy(ifRainAtLeast = null, needsThreshold = true)
                }
                else -> throw IllegalArgumentException("No editable parameter")
            }
        return copy(plan = plan.withSteps(steps))
    }

    fun withThreshold(value: Int): TaskProgress {
        require(phase == TaskPhase.REVIEW && value in 0..100)
        val missing = requireNotNull(missingThreshold)
        return copy(
            plan =
                plan.withSteps(
                    plan.steps.map {
                        if (it === missing)
                            missing.copy(ifRainAtLeast = value, needsThreshold = false)
                        else it
                    }
                )
        )
    }

    fun withCity(city: String): TaskProgress {
        require(phase != TaskPhase.RUNNING && AssistantRouter.validCity(city))
        val missing = requireNotNull(missingCity)
        return copy(
            plan =
                plan.withSteps(
                    plan.steps.map {
                        if (it === missing)
                            missing.copy(forecast = missing.forecast.copy(city = city))
                        else it
                    }
                ),
            issue = null,
        )
    }

    fun start(): TaskProgress {
        check(phase in listOf(TaskPhase.REVIEW, TaskPhase.FAILED, TaskPhase.PAUSED))
        check(next != null && ready)
        // Revalidate the read-only evidence before a resumed conditional action. The
        // weather cache checks the destination date and freshness, including after sleep.
        return copy(
            results = if (recheckForecast) results.dropLast(1) else results,
            phase = TaskPhase.RUNNING,
            issue = null,
        )
    }

    fun pause(): TaskProgress =
        if (phase == TaskPhase.RUNNING) copy(phase = TaskPhase.PAUSED) else this

    fun failed(reason: String, unknownCity: Boolean = false): TaskProgress {
        check(phase == TaskPhase.RUNNING)
        val revised =
            if (unknownCity && next is TaskStep.WeatherCheck) {
                plan.withSteps(
                    plan.steps.mapIndexed { i, step ->
                        if (i == index && step is TaskStep.WeatherCheck)
                            step.copy(forecast = step.forecast.copy(city = ""))
                        else step
                    }
                )
            } else plan
        return copy(plan = revised, phase = TaskPhase.FAILED, issue = reason)
    }

    // Evaluate only the structured observation from the preceding daily forecast.
    // A missing value never satisfies the condition, even at a zero threshold.
    fun skipReason(): String? = skipReasonAt(index)

    private fun skipReasonAt(i: Int): String? {
        val step = plan.steps.getOrNull(i) as? TaskStep.Device ?: return null
        check(!step.needsThreshold)
        if (step.followsRain) {
            val prior = results[i - 1]
            return if (prior.skipped) skipReasonAt(i - 1) ?: prior.text else null
        }
        val threshold = step.ifRainAtLeast ?: return null
        val actual =
            results.getOrNull(i - 1)?.rainChance?.takeIf { it in 0..100 }
                ?: return assistantText(R.string.plan_no_rain_data)
        return if (actual < threshold) assistantText(R.string.plan_rain_below, actual, threshold)
        else null
    }

    fun advance(result: StepResult): TaskProgress {
        check(phase == TaskPhase.RUNNING)
        val step = checkNotNull(next)
        check((skipReason() != null) == result.skipped)
        val nextPhase =
            when {
                index + 1 == plan.steps.size -> TaskPhase.FINISHED
                result.receipt?.outcome == Outcome.VERIFIED -> TaskPhase.RUNNING
                result.receipt != null && result.receipt.outcome != Outcome.VERIFIED ->
                    TaskPhase.PAUSED
                !result.skipped && step is TaskStep.Device && !step.command.staysInPanel ->
                    TaskPhase.PAUSED
                else -> TaskPhase.RUNNING
            }
        return copy(results = results + result, phase = nextPhase)
    }

    val onlyWeather
        get() =
            phase == TaskPhase.FINISHED &&
                plan.steps.all { it is TaskStep.WeatherCheck || it == TaskStep.Summarize }

    // Put a read-only analysis first. Device and draft receipts must always stay visible.
    val conclusion: String?
        get() =
            if (
                phase == TaskPhase.FINISHED &&
                    plan.steps.last() == TaskStep.Summarize &&
                    plan.steps.dropLast(1).all {
                        it is TaskStep.WeatherCheck || it is TaskStep.Prices
                    }
            )
                results.last().text
            else null

    val handedOff
        get() =
            results.lastOrNull()?.requested == true &&
                (plan.steps.getOrNull(index - 1) as? TaskStep.Device)?.command?.staysInPanel ==
                    false

    // Never send device receipts, messages, or the rest of the conversation to a summary call.
    fun observations(): List<String> =
        results.mapIndexedNotNull { i, result ->
            when (plan.steps[i]) {
                is TaskStep.WeatherCheck,
                is TaskStep.Prices -> result.text
                else -> null
            }
        }

    fun displayResult(i: Int): String {
        val result = results[i]
        val step = plan.steps[i]
        return when {
            result.skipped -> skipReasonAt(i) ?: result.text
            result.actualVolume != null ->
                assistantText(R.string.task_actual_volume, result.actualVolume)
            result.receipt != null -> result.receipt.text
            result.requested && step is TaskStep.Device ->
                assistantText(R.string.assistant_requested, step.command.label)
            result.draft != null -> assistantText(R.string.plan_draft_ready, result.draft.recipient)
            else -> result.text
        }
    }

    fun receipt(): String =
        results
            .mapIndexed { i, result ->
                val text =
                    if (result.skipped)
                        assistantText(R.string.plan_skipped, plan.steps[i].label, displayResult(i))
                    else displayResult(i)
                assistantText(R.string.assistant_numbered_title, i + 1, text)
            }
            .joinToString("\n\n")
}
