/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.*
import android.os.UserManager
import android.provider.CalendarContract
import java.time.ZonedDateTime
import kotlinx.coroutines.*

/** One next-alarm, one network-constrained batch, and an optional calendar change trigger. */
internal object ReminderEngine {
    const val WEATHER = 9301
    const val AGENDA = 9302
    private val background = Dispatchers.IO.limitedParallelism(1)
    private val serial = CoroutineScope(SupervisorJob() + background)

    fun refresh(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        serial.launch {
            try {
                if (app.getSystemService(UserManager::class.java)!!.isUserUnlocked) reconcile(app)
            } catch (error: RuntimeException) {
                android.util.Log.w("AssistantReminders", error.javaClass.simpleName)
            } finally {
                done()
            }
        }
    }

    suspend fun calendarChanged(app: Context) =
        withContext(background) {
            app.getSystemService(UserManager::class.java)!!.isUserUnlocked && reconcile(app, true)
        }

    private fun reconcile(app: Context, triggered: Boolean = false): Boolean {
        val store = app.reminders
        val clock = ZonedDateTime.now()
        val now = clock.toInstant().toEpochMilli()
        val scheduler = app.getSystemService(JobScheduler::class.java)!!
        val component = ComponentName(app, ReminderJob::class.java)
        var weather = false
        store.revokeUnavailable()
        store.prune(now)
        scheduleExpiry(store)
        for (rule in store.rules()) {
            val age = now - rule.due(clock.zone)
            when {
                age < 0 -> continue
                !rule.readyAt(clock) -> {
                    val missed = if (age < 24 * HOUR_MS) unavailable(store, rule, now) else null
                    store.finish(rule, clock, missed)
                }
                rule.type == RuleType.TIME ->
                    store.finish(
                        rule,
                        clock,
                        AlertCard(rule.id, CardKind.TIME, rule.message, now, now + 4 * HOUR_MS),
                    )
                else -> weather = true
            }
        }
        val work = scheduler.getPendingJob(WEATHER)
        if (weather && work == null) {
            runCatching {
                scheduler.schedule(
                    JobInfo.Builder(WEATHER, component)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setBackoffCriteria(MINUTE_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                        .build()
                )
            }
        } else if (!weather && work != null) scheduler.cancel(WEATHER)
        val agenda = AgendaReminders.refresh(store, now)
        val next =
            store.rules().minOfOrNull { rule ->
                val due = rule.due(clock.zone)
                if (due <= now && rule.type != RuleType.TIME) due + DELIVERY_GRACE else due
            }
        val deadline = listOfNotNull(agenda, next).minOrNull()
        val alarms = app.getSystemService(AlarmManager::class.java)!!
        val pending =
            PendingIntent.getBroadcast(
                app,
                0,
                Intent(app, ReminderReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        if (deadline == null) alarms.cancel(pending)
        else {
            val exact =
                store.enabled(ReminderOption.EXACT) &&
                    alarms.canScheduleExactAlarms() &&
                    runCatching {
                            alarms.setExactAndAllowWhileIdle(
                                AlarmManager.RTC_WAKEUP,
                                deadline,
                                pending,
                            )
                        }
                        .isSuccess
            if (!exact) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending)
        }

        // Replace a fired content trigger only after reading the changes. This preserves
        // notifications delivered while the old job was running.
        val calendar = store.enabled(ReminderOption.CALENDAR) && store.canReadAgenda()
        val trigger = scheduler.getPendingJob(AGENDA)
        if (calendar && (triggered || trigger == null)) {
            return scheduler.schedule(
                JobInfo.Builder(AGENDA, component)
                    .addTriggerContentUri(
                        JobInfo.TriggerContentUri(
                            CalendarContract.CONTENT_URI,
                            JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS,
                        )
                    )
                    .setTriggerContentUpdateDelay(2000)
                    .setTriggerContentMaxDelay(15_000)
                    .build()
            ) == JobScheduler.RESULT_SUCCESS
        }
        if (!calendar && trigger != null && !triggered) scheduler.cancel(AGENDA)
        return false
    }

    // Expiry is also checked on each read. Remove the actual saved text without waking a
    // sleeping phone, independently of the next wake-up alarm for a user-scheduled event.
    fun scheduleExpiry(store: ReminderStore) =
        synchronized(store) {
            val app = store.app
            val next = store.nextExpiry()
            val mode =
                if (next == null) PendingIntent.FLAG_NO_CREATE
                else PendingIntent.FLAG_UPDATE_CURRENT
            val token =
                PendingIntent.getBroadcast(
                    app,
                    1,
                    Intent(app, ReminderReceiver::class.java),
                    PendingIntent.FLAG_IMMUTABLE or mode,
                ) ?: return@synchronized
            val alarms = app.getSystemService(AlarmManager::class.java)!!
            if (next == null) alarms.cancel(token) else alarms.set(AlarmManager.RTC, next, token)
        }

    private fun unavailable(store: ReminderStore, rule: ReminderRule, now: Long) =
        AlertCard(
            rule.id,
            CardKind.UNAVAILABLE,
            store.app.getString(
                R.string.remind_missed,
                if (rule.type == RuleType.TIME) rule.message else rule.city,
                rule.time.toString(),
            ),
            now,
            now + HOUR_MS,
        )

    suspend fun checkWeather(app: Context): Boolean {
        val store = app.reminders
        var retry = false
        val byCity = store.rules().filter { it.type != RuleType.TIME }.groupBy { it.city }
        fun due(rule: ReminderRule): Boolean {
            val clock = ZonedDateTime.now()
            return store.current(rule.key) == rule && rule.readyAt(clock)
        }
        for ((city, rules) in byCity) {
            val batch = rules.filter(::due)
            if (batch.isEmpty()) continue
            val observed =
                try {
                    RequestCall.run { Weather.observe(Forecast(city, 0), it) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Weather.UnknownCity) {
                    null
                } catch (_: Exception) {
                    retry = true
                    continue
                }
            for (rule in batch) {
                currentCoroutineContext().ensureActive()
                if (!due(rule)) continue
                val clock = ZonedDateTime.now()
                val now = clock.toInstant().toEpochMilli()
                val card =
                    when (
                        observed?.let { rule.matches(it.dailyChance, it.high, it.tomorrowHigh) }
                    ) {
                        null -> unavailable(store, rule, now)
                        false -> null
                        true -> {
                            val detail =
                                when (rule.type) {
                                    RuleType.RAIN ->
                                        app.getString(
                                            R.string.remind_precipitation,
                                            city,
                                            observed.dailyChance,
                                        )
                                    RuleType.HEAT ->
                                        app.getString(R.string.remind_hot, city, observed.high)
                                    RuleType.CHANGE ->
                                        app.getString(
                                            R.string.remind_delta,
                                            city,
                                            observed.high,
                                            observed.tomorrowHigh,
                                        )
                                    RuleType.TIME -> continue
                                }
                            AlertCard(
                                rule.id,
                                CardKind.valueOf(rule.type.name),
                                listOf(detail, rule.message)
                                    .filter { it.isNotBlank() }
                                    .joinToString("\n"),
                                now,
                                now + 4 * HOUR_MS,
                            )
                        }
                    }
                store.finish(rule, clock, card)
            }
        }
        return retry
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = goAsync()
        ReminderEngine.refresh(context) { token.finish() }
    }
}

class ReminderJob : JobService() {
    private val scope = MainScope()
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val agenda = params.jobId == ReminderEngine.AGENDA
        if (!agenda && params.jobId != ReminderEngine.WEATHER) return false
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val retry =
                    try {
                        if (agenda) {
                            val rearmed = ReminderEngine.calendarChanged(applicationContext)
                            if (rearmed) {
                                running.remove(params.jobId)
                                return@launch
                            }
                            false
                        } else
                            withContext(Dispatchers.IO) {
                                ReminderEngine.checkWeather(applicationContext)
                            }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        true
                    }
                running.remove(params.jobId)
                jobFinished(params, retry)
                if (!agenda) ReminderEngine.refresh(applicationContext)
            }
        running[params.jobId] = job
        job.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return params.jobId == ReminderEngine.WEATHER
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
