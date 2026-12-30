/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Execute one reviewed step. Only this layer can invoke a phone command. */
internal suspend fun TaskProgress.performStep(
    context: Context,
    provider: Provider,
    session: String,
    question: String,
    active: () -> Boolean,
    execute: suspend (Command) -> ActionReceipt,
): StepResult {
    suspend fun checkForeground() {
        currentCoroutineContext().ensureActive()
        if (!active()) throw CancellationException()
    }
    check(phase == TaskPhase.RUNNING)
    checkForeground()
    skipReason()?.let {
        return StepResult(it, skipped = true)
    }
    return when (val step = checkNotNull(next)) {
        is TaskStep.WeatherCheck -> {
            val observation = RequestCall.run { Weather.observe(step.forecast, it) }
            StepResult(observation.text, observation.dailyChance, dailyHigh = observation.high)
        }
        is TaskStep.Prices -> {
            val summary = RequestCall.run { step.search.summary(step.search.lookup(it)) }
            StepResult(summary)
        }
        TaskStep.Summarize -> {
            val facts = observations()
            if (plan.localComparison) {
                StepResult(WeatherComparison.summary(this))
            } else if (plan.localSummary) {
                // Keep both the recipient and the message-writing request on the phone.
                StepResult(WeatherComparison.draft(facts))
            } else {
                val goal =
                    plan.comparisonGoal?.let {
                        assistantText(R.string.plan_revise_date, it, question)
                    } ?: question
                StepResult(RequestCall.run { provider.summarize(session, goal, facts, it) })
            }
        }
        is TaskStep.PrepareDraft -> {
            val draft =
                if (step.fromSummary) step.draft.copy(body = results.last().text) else step.draft
            require(Draft.validBody(draft.body))
            StepResult(assistantText(R.string.plan_draft_ready, draft.recipient), draft = draft)
        }
        is TaskStep.Device -> {
            checkForeground()
            execute(step.command).result()
        }
    }
}
