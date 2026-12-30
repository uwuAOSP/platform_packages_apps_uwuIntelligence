/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.*

/** Single writer for both one-shot and multi-step actions. No executable state is parcelled. */
internal class TaskCoordinator : ViewModel() {
    data class Checkpoint(val question: String, val session: String, val progress: TaskProgress)

    private var reminders: ReminderStore? = null
    private val scope = MainScope()
    private var worker: Job? = null
    private var delivered = false
    private var external: String? = null
    private var dispatching = false
    private var task: TaskPlan? = null
    private var question = ""
    private var session = ""
    private var state by mutableStateOf<TaskProgress?>(null)
    val progress
        get() = requireNotNull(state)

    var preparing by mutableStateOf(false)
        private set

    var missing by mutableStateOf(emptyList<ActionGrant>())
        private set

    var selected by mutableStateOf(emptySet<ActionGrant>())
        private set

    var autostart by mutableStateOf(false)
        private set

    private var authorized = false
    private var allowStored = false
    private var trusted = false
    private var approvedPlan: TaskPlan? = null

    fun mayResume(context: Context, automatic: Boolean): Boolean {
        if (
            !canStart ||
                progress.results.lastOrNull()?.receipt?.outcome in
                    setOf(Outcome.HANDOFF, Outcome.CANCELLED, Outcome.REQUESTED)
        )
            return false
        if (progress.phase == TaskPhase.PAUSED && approvedPlan === progress.plan) return true
        val access = ActionAccess(context)
        return progress.plan.steps.drop(progress.index).all {
            when (it) {
                is TaskStep.Device -> automatic && trusted && access.allowed(it.command.grant)
                is TaskStep.PrepareDraft -> false
                else -> true
            }
        }
    }

    val running
        get() = state?.phase == TaskPhase.RUNNING

    val canStart
        get() = !preparing && state?.ready == true && progress.next != null && !running

    fun progressFor(plan: TaskPlan) = state?.takeIf { task === plan }

    fun checkpoint() = state?.let { Checkpoint(question, session, it) }

    fun attach(plan: TaskPlan, q: String, id: String, allowAuto: Boolean, local: Boolean) {
        if (task === plan) return
        if (state?.plan === plan) {
            task = plan
            return
        }
        clearCheckpoint()
        task = plan
        question = q
        session = id
        state = TaskProgress(plan)
        preparing = true
        allowStored = allowAuto
        trusted = local
    }

    suspend fun prepare(context: Context, automatic: Boolean) {
        val snapshot = state ?: return
        reminders = context.reminders
        val plan = snapshot.plan
        val commands =
            plan.steps.drop(snapshot.index).filterIsInstance<TaskStep.Device>().map { it.command }
        val access = ActionAccess(context)
        val grants =
            withContext(Dispatchers.IO) {
                commands.map { command ->
                    try {
                        command.prepare(context.applicationContext)
                        command.grant?.takeIf { it.current(context) }
                    } catch (e: AppError) {
                        null // Resolve again at execution so that the failing step can be
                        // corrected.
                    }
                }
            }
        if (state?.plan !== plan) return
        missing =
            if (automatic)
                grants
                    .filterNotNull()
                    .filter { it.capability.reusable && !access.allowed(it) }
                    .distinct()
            else emptyList()
        selected = selected.intersect(missing.toSet())
        val readOnly = plan.steps.all { it is TaskStep.WeatherCheck || it == TaskStep.Summarize }
        autostart =
            preparing &&
                allowStored &&
                automatic &&
                snapshot.phase == TaskPhase.REVIEW &&
                snapshot.ready &&
                (readOnly ||
                    trusted &&
                        commands.isNotEmpty() &&
                        plan.steps.none { it is TaskStep.PrepareDraft } &&
                        grants.all { access.allowed(it) })
        preparing = false
    }

    fun select(grant: ActionGrant, checked: Boolean) {
        if (!running && grant in missing)
            selected = if (checked) selected + grant else selected - grant
    }

    fun revise(revised: TaskProgress) {
        if (running || revised.index != progress.index || revised.results != progress.results)
            return
        state = revised
        publishPending()
        approvedPlan = null
        trusted = false
        allowStored = false
        autostart = false
        preparing = true
        selected = emptySet()
        missing = emptyList()
    }

    private fun publishPending() {
        val paused = state?.takeIf { it.phase == TaskPhase.FAILED || it.phase == TaskPhase.PAUSED }
        reminders?.task(if (paused == null) 0 else paused.plan.steps.size - paused.index)
    }

    fun pause() {
        val before = state ?: return
        val job = worker
        worker = null
        authorized = false
        autostart = false
        if (dispatching) AppTaskService.current?.stop()
        state = interrupted(before)
        external = null
        delivered = false
        dispatching = false
        job?.cancel()
        publishPending()
    }

    private fun interrupted(before: TaskProgress): TaskProgress {
        if (before.phase != TaskPhase.RUNNING) return before
        // A click/Intent may have reached another process. Never replay an uncertain side effect.
        if (delivered && before.next is TaskStep.Device) {
            val receipt = ActionReceipt(Outcome.HANDOFF, assistantText(R.string.exec_changed))
            return before.advance(receipt.result()).pause()
        }
        return before.pause()
    }

    fun onBackground() {
        if (!dispatching && external == null) pause()
    }

    fun clearCheckpoint() {
        pause()
        task = null
        approvedPlan = null
        state = null
        publishPending()
        question = ""
        session = ""
        missing = emptyList()
        selected = emptySet()
        preparing = false
        allowStored = false
        trusted = false
    }

    override fun onCleared() {
        clearCheckpoint()
        scope.cancel()
    }

    fun run(
        activity: AssistantActivity,
        provider: Provider,
        active: () -> Boolean,
        automatic: Boolean = false,
    ) {
        if (!canStart || worker != null || !active() || automatic && !autostart) return
        val app = activity.applicationContext
        val access = ActionAccess(app)
        if (!automatic) {
            access.remember(selected.filter { it.current(app) })
            missing = missing.filterNot(access::allowed)
            selected = emptySet()
        }
        val lock = app.getSystemService(KeyguardManager::class.java)!!
        val power = app.getSystemService(PowerManager::class.java)!!
        authorized = true
        approvedPlan = progress.plan
        autostart = false
        state = progress.start()
        publishPending()
        worker =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext.job
                fun unlocked() =
                    self.isActive &&
                        worker === self &&
                        authorized &&
                        !lock.isDeviceLocked &&
                        !lock.isKeyguardLocked &&
                        power.isInteractive
                fun foreground() =
                    unlocked() &&
                        (external?.let { AppTaskService.current?.isForeground(it) == true }
                            ?: active())
                try {
                    while (running && worker === self) {
                        if (!foreground()) {
                            state = progress.pause()
                            return@launch
                        }
                        val snapshot = progress
                        val result =
                            snapshot.performStep(app, provider, session, question, ::foreground) {
                                command ->
                                withContext(Dispatchers.IO) { command.prepare(app) }
                                val grant = command.grant
                                fun valid() =
                                    unlocked() &&
                                        (grant == null || grant.current(app)) &&
                                        (!automatic || access.allowed(grant))
                                if (!foreground() || !valid())
                                    throw AppError(app.getString(R.string.access_changed))
                                val prev = external
                                val context: Context =
                                    if (prev != null)
                                        AppTaskService.current
                                            ?: throw AppError(
                                                app.getString(R.string.task_enable_actions)
                                            )
                                    else activity
                                dispatching = !command.staysInPanel
                                val receipt =
                                    command.perform(context, prev, ::valid) { delivered = true }
                                if (receipt.outcome == Outcome.VERIFIED && !command.staysInPanel)
                                    external = receipt.target
                                dispatching = false
                                receipt
                            }
                        ensureActive()
                        if (worker !== self) return@launch
                        delivered = false
                        state = snapshot.advance(result)
                        if (progress.phase != TaskPhase.RUNNING) return@launch
                        yield()
                    }
                } catch (e: CancellationException) {
                    if (worker === self) state = interrupted(progress)
                    throw e
                } catch (e: Exception) {
                    if (worker === self) {
                        val reason =
                            when {
                                e is AppError -> e.reason
                                e is Weather.UnknownCity ->
                                    app.getString(R.string.plan_city_unknown)
                                e is ProviderError ->
                                    app.getString(R.string.assistant_provider_error, e.status)
                                e is java.net.SocketTimeoutException ->
                                    app.getString(R.string.plan_timeout)
                                progress.next is TaskStep.WeatherCheck ->
                                    app.getString(R.string.assistant_weather_error)
                                progress.next is TaskStep.Prices ->
                                    app.getString(R.string.assistant_price_error)
                                progress.next == TaskStep.Summarize ->
                                    app.getString(R.string.plan_summary_failed)
                                else -> app.getString(R.string.assistant_action_error)
                            }
                        state =
                            if (delivered) {
                                progress
                                    .advance(ActionReceipt(Outcome.HANDOFF, reason).result())
                                    .pause()
                            } else progress.failed(reason, e is Weather.UnknownCity)
                    }
                } finally {
                    if (worker === self) {
                        worker = null
                        publishPending()
                        dispatching = false
                        delivered = false
                        authorized = false
                        external = null
                    }
                }
            }
        worker?.start()
    }
}
