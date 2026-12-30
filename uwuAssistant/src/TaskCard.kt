/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskCard(
    task: TaskPlan,
    coordinator: TaskCoordinator,
    provider: Provider,
    session: String,
    question: String,
    automatic: Boolean,
    allowAuto: Boolean,
    locallyParsed: Boolean,
    closing: Boolean,
    generation: () -> Int,
    active: (Int) -> Boolean,
    edit: () -> Unit,
    finish: (TaskProgress) -> Unit,
) {
    val activity = LocalContext.current as AssistantActivity
    val keyboard = LocalSoftwareKeyboardController.current
    val completed by rememberUpdatedState(finish)
    val currentActive by rememberUpdatedState(active)
    remember(task) {
        coordinator.attach(task, question, session, allowAuto, locallyParsed)
        Unit
    }
    val progress = coordinator.progressFor(task) ?: return
    var resume by remember { mutableIntStateOf(0) }
    DisposableEffect(activity, task) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resume++
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    fun pause() = coordinator.pause()
    fun runRemaining(auto: Boolean = false) {
        val ticket = generation()
        if (!currentActive(ticket) || !coordinator.canStart) return
        keyboard?.hide()
        coordinator.run(activity, provider, { currentActive(ticket) }, auto)
    }
    LaunchedEffect(progress.plan, automatic) {
        coordinator.prepare(activity.applicationContext, automatic)
    }
    LaunchedEffect(coordinator.autostart, resume) {
        if (coordinator.autostart && !closing) runRemaining(true)
    }
    LaunchedEffect(progress, resume) {
        if (
            progress.phase == TaskPhase.FINISHED &&
                !closing &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        )
            completed(progress)
    }
    val running = progress.phase == TaskPhase.RUNNING
    val total = progress.plan.steps.size
    val status =
        when (progress.phase) {
            TaskPhase.REVIEW ->
                if (total == 1) stringResource(R.string.change_single)
                else stringResource(R.string.plan_review, total)
            TaskPhase.RUNNING -> stringResource(R.string.plan_step, progress.index + 1, total)
            TaskPhase.PAUSED -> stringResource(R.string.plan_paused, progress.index, total)
            TaskPhase.FAILED -> stringResource(R.string.plan_failed, progress.index + 1)
            TaskPhase.FINISHED -> stringResource(R.string.plan_complete)
        }
    Text(
        status,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.titleMedium,
    )
    if (total > 1 || running)
        LinearProgressIndicator(
            progress = { progress.index.toFloat() / total },
            modifier = Modifier.fillMaxWidth(),
        )
    if (running) {
        OutlinedButton({ pause() }) { Text(stringResource(R.string.plan_pause)) }
    } else if (progress.phase == TaskPhase.REVIEW && total > 1) {
        Text(
            stringResource(
                if (progress.plan.steps.last() is TaskStep.PrepareDraft) R.string.plan_review_hint
                else R.string.plan_review_steps
            ),
            style = MaterialTheme.typography.bodySmall,
        )
    } else if (progress.recheckForecast) {
        Text(
            stringResource(R.string.plan_refresh_forecast),
            style = MaterialTheme.typography.bodySmall,
        )
    } else if (progress.phase == TaskPhase.PAUSED) {
        Text(
            if (
                progress.handedOff ||
                    progress.results.lastOrNull()?.receipt?.outcome in
                        setOf(Outcome.HANDOFF, Outcome.CANCELLED)
            )
                stringResource(R.string.exec_handoff)
            else stringResource(R.string.plan_resume_here, progress.index + 1),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    progress.plan.steps.forEachIndexed { i, step ->
        val result = progress.results.getOrNull(i)
        val selected = i == progress.index && progress.phase != TaskPhase.REVIEW
        val color =
            if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHighest
        Surface(color = color, shape = MaterialTheme.shapes.medium) {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    when {
                        result == null -> (i + 1).toString()
                        result.skipped -> "–"
                        result.receipt != null && result.receipt.outcome != Outcome.VERIFIED -> "↗"
                        result.requested -> "↗"
                        else -> "✓"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (step == TaskStep.Summarize && progress.plan.localSummary)
                            stringResource(
                                if (progress.plan.localComparison) R.string.weather_compare_here
                                else R.string.weather_draft_here
                            )
                        else step.label,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (
                        !coordinator.preparing &&
                            step is TaskStep.Device &&
                            step.command.usingBrowser
                    )
                        Text(
                            stringResource(R.string.exec_browser_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    if (progress.phase == TaskPhase.REVIEW && progress.ready) {
                        val label =
                            when {
                                step is TaskStep.WeatherCheck -> R.string.plan_change_city
                                step is TaskStep.Device && step.conditional ->
                                    R.string.plan_change_threshold
                                else -> null
                            }
                        if (label != null)
                            TextButton({
                                if (
                                    progress.phase == TaskPhase.REVIEW &&
                                        progress.ready &&
                                        progress.plan.steps.getOrNull(i) === step
                                ) {
                                    coordinator.revise(progress.editParameter(i))
                                }
                            }) {
                                Text(stringResource(label))
                            }
                    }
                    if (result != null) {
                        var expanded by remember(task, i) { mutableStateOf(false) }
                        val text = progress.displayResult(i)
                        val long = text.length > 100 || '\n' in text
                        Text(
                            text,
                            maxLines = if (expanded) Int.MAX_VALUE else 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (long)
                            TextButton({ expanded = !expanded }) {
                                Text(
                                    stringResource(
                                        if (expanded) R.string.plan_less else R.string.plan_more
                                    )
                                )
                            }
                    }
                    if (selected)
                        progress.issue?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                }
            }
        }
    }
    val missing = progress.missingCity
    if (missing != null && !running) {
        var city by remember(progress.plan) { mutableStateOf("") }
        fun applyCity() {
            if (AssistantRouter.validCity(city.trim()) && progress.missingCity === missing) {
                coordinator.revise(progress.withCity(city.trim()))
                keyboard?.hide()
            }
        }
        OutlinedTextField(
            city,
            { city = it.take(36) },
            Modifier.fillMaxWidth(),
            label = {
                Text(
                    stringResource(
                        R.string.plan_city,
                        progress.plan.steps.indexOfFirst { it === missing } + 1,
                    )
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { applyCity() }),
        )
        TextButton({ applyCity() }, enabled = AssistantRouter.validCity(city.trim())) {
            Text(stringResource(R.string.plan_set_city))
        }
    }
    if (missing == null && !running && progress.missingThreshold != null) {
        var value by remember(progress.plan) { mutableStateOf("") }
        val percent = value.toIntOrNull()?.takeIf { it in 0..100 }
        fun choose(amount: Int) {
            if (progress.missingThreshold == null) return
            coordinator.revise(progress.withThreshold(amount))
            keyboard?.hide()
        }
        Text(
            stringResource(R.string.plan_threshold_help),
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (amount in listOf(30, 50, 70)) {
                SuggestionChip(
                    onClick = { choose(amount) },
                    label = { Text(stringResource(R.string.plan_percent, amount)) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value,
                { value = it.filter(Char::isDigit).take(3) },
                Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.plan_threshold)) },
                isError = value.isNotEmpty() && percent == null,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { percent?.let { choose(it) } }),
            )
            TextButton({ percent?.let { choose(it) } }, enabled = percent != null) {
                Text(stringResource(R.string.plan_apply))
            }
        }
    }
    if (!running && progress.phase != TaskPhase.FINISHED) {
        if (coordinator.preparing) Text(stringResource(R.string.access_checking))
        else {
            if (progress.plan.steps.any { it is TaskStep.Device && it.command.spec.screen != null })
                Text(
                    stringResource(R.string.screen_detail),
                    style = MaterialTheme.typography.bodySmall,
                )
            if (coordinator.missing.isNotEmpty()) {
                Text(
                    stringResource(R.string.access_once_info),
                    style = MaterialTheme.typography.bodySmall,
                )
                coordinator.missing.forEach { grant ->
                    GrantChoice(grant, grant in coordinator.selected) {
                        coordinator.select(grant, it)
                    }
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({
                pause()
                completed(progress)
            }) {
                Text(
                    stringResource(
                        if (progress.index == 0) R.string.assistant_cancel else R.string.plan_end
                    )
                )
            }
            if (progress.index == 0)
                TextButton({
                    pause()
                    edit()
                }) {
                    Text(stringResource(R.string.plan_edit))
                }
            Button({ runRemaining() }, enabled = coordinator.canStart && !closing) {
                Text(
                    stringResource(
                        when (progress.phase) {
                            TaskPhase.FAILED -> R.string.plan_retry_step
                            TaskPhase.PAUSED -> R.string.plan_continue
                            else ->
                                when {
                                    progress.next.let {
                                        it is TaskStep.Device && it.command.usingBrowser
                                    } -> R.string.exec_browser
                                    coordinator.selected.isNotEmpty() -> R.string.access_and_run
                                    coordinator.missing.isNotEmpty() -> R.string.access_once
                                    else -> R.string.plan_start
                                }
                        }
                    )
                )
            }
        }
    }
}

@Composable
internal fun QuerySources(reports: List<String>) {
    if (reports.isEmpty()) return
    var expanded by remember(reports) { mutableStateOf(false) }
    TextButton({ expanded = !expanded }) {
        Text(
            if (expanded) stringResource(R.string.plan_hide_sources)
            else stringResource(R.string.plan_sources, reports.size)
        )
    }
    if (expanded)
        reports.forEach { report ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = MaterialTheme.shapes.medium,
            ) {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        report,
                        Modifier.fillMaxWidth().padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
}
