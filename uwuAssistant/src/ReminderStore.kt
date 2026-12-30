/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal const val SHOW_REMINDERS = "org.uwuaosp.assistant.SHOW_REMINDERS"
internal const val SHOW_TASK = "org.uwuaosp.assistant.SHOW_TASK"
internal val Context.reminders: ReminderStore
    get() = (applicationContext as AssistantApplication).reminderStore

internal enum class ReminderOption {
    HOME,
    ALERTS,
    CALENDAR,
    MEETING,
    DIGEST,
    TASKS,
    EXACT,
}

/** Per-user credential-protected settings. Paused tasks and notification counts are memory-only. */
internal class ReminderStore(val app: Context) {
    val prefs = app.getSharedPreferences("assistant_reminders", Context.MODE_PRIVATE)
    val revision = MutableStateFlow(0L)
    private val ephemeral = mutableMapOf<CardKind, AlertCard>()
    private val notifier = app.getSystemService(NotificationManager::class.java)!!
    private val bridge = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun enabled(option: ReminderOption) = prefs.getBoolean(option.name, false)

    fun canReadAgenda() =
        app.checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    fun canSeeNotifications() =
        notifier.isNotificationListenerAccessGranted(ComponentName(app, WeChatReplies::class.java))

    fun exactAvailable() = app.getSystemService(AlarmManager::class.java)!!.canScheduleExactAlarms()

    fun canNotify() =
        notifier.areNotificationsEnabled() &&
            notifier.getNotificationChannel(CHANNEL)?.importance !=
                NotificationManager.IMPORTANCE_NONE

    /** Re-granting a permission for a one-time lookup cannot silently re-enable a revoked rule. */
    @Synchronized
    fun revokeUnavailable() {
        if (enabled(ReminderOption.CALENDAR) && !canReadAgenda())
            configure(ReminderOption.CALENDAR, false)
        if (enabled(ReminderOption.DIGEST) && !canSeeNotifications())
            configure(ReminderOption.DIGEST, false)
        if (enabled(ReminderOption.ALERTS) && !canNotify()) configure(ReminderOption.ALERTS, false)
        if (enabled(ReminderOption.EXACT) && !exactAvailable())
            configure(ReminderOption.EXACT, false)
    }

    @Synchronized
    fun configure(option: ReminderOption, value: Boolean) {
        val wasHome = enabled(ReminderOption.HOME)
        val edit = prefs.edit().putBoolean(option.name, value)
        if (option == ReminderOption.CALENDAR && !value) {
            edit.putBoolean(ReminderOption.MEETING.name, false)
            edit.remove("last_event").remove("notified_events")
        }
        edit.apply()
        if (!value)
            when (option) {
                ReminderOption.TASKS -> dismiss(TASK_ID)
                ReminderOption.DIGEST -> dismiss(DIGEST_ID)
                ReminderOption.CALENDAR -> dismiss(AGENDA_ID)
                ReminderOption.ALERTS -> notifier.cancelAll()
                else -> Unit
            }
        changed(wasHome || enabled(ReminderOption.HOME))
        if (option == ReminderOption.DIGEST) WeChatReplies.refreshCounts()
        if (option in setOf(ReminderOption.CALENDAR, ReminderOption.MEETING, ReminderOption.EXACT))
            ReminderEngine.refresh(app)
    }

    fun rules() =
        prefs.all
            .mapNotNull { (key, value) ->
                if (key.startsWith("rule_") && value is String)
                    ReminderRule.decode(value)?.takeIf { it.key == key }
                else null
            }
            .sortedBy { it.due(java.time.ZoneId.systemDefault()) }

    @Synchronized
    fun save(rule: ReminderRule, previous: ReminderRule?): Boolean {
        if (previous != null && current(previous.key) != previous) return false
        if (previous == null && rules().size >= MAX_RULES) return false
        val edit = prefs.edit()
        if (previous != null) edit.remove(previous.key)
        edit.putString(rule.key, rule.encode()).apply()
        changed(false)
        ReminderEngine.refresh(app)
        return true
    }

    @Synchronized
    fun delete(rule: ReminderRule) {
        if (current(rule.key) != rule) return
        prefs.edit().remove(rule.key).apply()
        changed(false)
        ReminderEngine.refresh(app)
    }

    fun current(key: String) = prefs.getString(key, null)?.let(ReminderRule::decode)

    /** A changed, deleted or already processed rule cannot fire from an old weather request. */
    @Synchronized
    fun finish(rule: ReminderRule, now: ZonedDateTime, alert: AlertCard?) {
        if (current(rule.key) != rule || rule.due(now.zone) > now.toInstant().toEpochMilli()) return
        val next = rule.advance(now)
        val edit = prefs.edit().putString(rule.key, next?.encode())
        if (alert != null) edit.putString(alert.key, alert.encode())
        edit.apply()
        if (alert != null) publish(alert) else changed(false)
    }

    private fun stored() =
        prefs.all.mapNotNull { (key, value) ->
            if (key.startsWith("card_") && value is String)
                AlertCard.decode(value)?.takeIf { it.key == key }
            else null
        }

    @Synchronized
    fun cards(now: Long = System.currentTimeMillis()): List<AlertCard> {
        val cards =
            (stored() + ephemeral.values).filter {
                when (it.kind) {
                    CardKind.CALENDAR -> enabled(ReminderOption.CALENDAR) && canReadAgenda()
                    CardKind.INBOX -> enabled(ReminderOption.DIGEST) && canSeeNotifications()
                    CardKind.TASK -> enabled(ReminderOption.TASKS)
                    else -> true
                }
            }
        return AlertCard.visible(cards, now)
    }

    fun nextExpiry() = stored().minOfOrNull { it.expires }

    @Synchronized
    fun prune(now: Long = System.currentTimeMillis()) {
        val all = stored() + ephemeral.values
        val keep = AlertCard.visible(all, now)
        for (card in all) if (card !in keep) dismiss(card.id)
    }

    @Synchronized
    fun retainEvents(slots: List<BusySlot>) {
        val current = slots.map { it.start.toString() }.toSet()
        val previous = prefs.getStringSet("notified_events", emptySet()).orEmpty()
        val retained = previous.intersect(current)
        if (retained != previous) prefs.edit().putStringSet("notified_events", retained).apply()
        if (
            prefs.getLong("last_event", -1L).toString() !in current && prefs.contains("last_event")
        ) {
            prefs.edit().remove("last_event").apply()
            dismiss(AGENDA_ID)
        }
    }

    @Synchronized
    fun event(card: AlertCard, stamp: Long) {
        val seen = prefs.getStringSet("notified_events", emptySet()).orEmpty()
        if (!enabled(ReminderOption.CALENDAR) || !canReadAgenda() || stamp.toString() in seen)
            return
        prefs
            .edit()
            .putLong("last_event", stamp)
            .putStringSet("notified_events", seen + stamp.toString())
            .putString(card.key, card.encode())
            .apply()
        publish(card)
    }

    @Synchronized
    fun task(remaining: Int) {
        if (remaining <= 0 || !enabled(ReminderOption.TASKS)) return dismiss(TASK_ID)
        val now = System.currentTimeMillis()
        val detail = app.getString(R.string.remind_pending, remaining)
        if (ephemeral[CardKind.TASK]?.detail == detail) return
        publish(AlertCard(TASK_ID, CardKind.TASK, detail, now, now + 5 * MINUTE_MS))
    }

    @Synchronized
    fun digest(counts: InboxCount?) {
        if (
            counts == null ||
                counts.total == 0 ||
                !enabled(ReminderOption.DIGEST) ||
                !canSeeNotifications()
        )
            return dismiss(DIGEST_ID)
        val now = System.currentTimeMillis()
        val detail =
            app.getString(R.string.remind_counts, counts.messages, counts.emails, counts.reminders)
        if (ephemeral[CardKind.INBOX]?.detail == detail) return
        publish(AlertCard(DIGEST_ID, CardKind.INBOX, detail, now, now + HOUR_MS))
    }

    @Synchronized
    fun dismiss(id: String) {
        val key = "card_$id"
        val local = ephemeral.values.removeAll { it.id == id }
        if (!local && !prefs.contains(key)) return
        prefs.edit().remove(key).apply()
        notifier.cancel(id, NOTIFICATION_ID)
        if (!local) ReminderEngine.scheduleExpiry(this)
        changed()
    }

    private fun publish(card: AlertCard) {
        val temporary = card.kind == CardKind.TASK || card.kind == CardKind.INBOX
        if (temporary) ephemeral[card.kind] = card else ReminderEngine.scheduleExpiry(this)
        prune()
        changed()
        // Counts and checkpoints are quiet in-app / home hints, never an extra notification.
        if (temporary || card !in cards() || !enabled(ReminderOption.ALERTS) || !canNotify()) return
        runCatching {
            notifier.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    app.getString(R.string.remind_channel),
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            )
            val open =
                PendingIntent.getActivity(
                    app,
                    0,
                    Intent(app, AssistantActivity::class.java).setAction(SHOW_REMINDERS),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            val note =
                Notification.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.reminder)
                    .setContentTitle(app.getString(card.kind.title))
                    .setContentText(app.getString(R.string.remind_open))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_SECRET)
                    .setTimeoutAfter((card.expires - System.currentTimeMillis()).coerceAtLeast(1))
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .build()
            notifier.notify(card.id, NOTIFICATION_ID, note)
        }
    }

    private fun changed(refresh: Boolean = enabled(ReminderOption.HOME)) {
        revision.update { it + 1 }
        if (!refresh) return
        // Never send private payloads or let a slow launcher hold the store lock.
        bridge.launch {
            runCatching {
                val authority = "org.uwuaosp.intelligence.assistant"
                val pm = app.packageManager
                val target = pm.resolveContentProvider(authority, 0) ?: return@runCatching
                if (
                    target.packageName == "org.uwuaosp.intelligence" &&
                        pm.checkSignatures(app.packageName, target.packageName) ==
                            PackageManager.SIGNATURE_MATCH
                )
                    app.contentResolver.call(
                        Uri.parse("content://$authority"),
                        "refresh",
                        null,
                        null,
                    )
            }
        }
    }

    companion object {
        const val MAX_RULES = 24
        const val TASK_ID = "pending_task"
        const val DIGEST_ID = "digest"
        const val AGENDA_ID = "agenda"
        private const val CHANNEL = "assistant_reminders"
        private const val NOTIFICATION_ID = 801
    }
}
