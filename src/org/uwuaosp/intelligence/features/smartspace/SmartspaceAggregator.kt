/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence.features.smartspace

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.smartspace.SmartspaceTarget
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.UserManager
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.util.Log
import org.uwuaosp.intelligence.R
import org.uwuaosp.intelligence.core.flags.FeatureFlags
import org.uwuaosp.intelligence.core.model.LiveActivity
import org.uwuaosp.intelligence.core.store.LiveActivityStore
import java.util.Date

/**
 * Aggregates live activities from LiveActivityStore plus local system signals
 * (upcoming alarms, Do Not Disturb state, and imminent calendar events) into
 * an ordered list of SmartspaceTargets.
 */
class SmartspaceAggregator(
    private val context: Context,
    private val store: LiveActivityStore,
    private val flags: FeatureFlags,
    private val renderer: SmartspaceCardRenderer = SmartspaceCardRenderer(context),
) {
    fun buildTargets(): List<SmartspaceTarget> {
        if (!flags.smartspaceEnabled) return emptyList()

        val items = ArrayList<LiveActivity>(store.snapshot())
        if (flags.smartspaceAlarmsEnabled) {
            buildUpcomingAlarmActivity()?.let { items.add(it) }
        }
        buildDndActivity()?.let { items.add(it) }
        buildUpcomingCalendarActivity()?.let { items.add(it) }

        return items
            .sortedWith(
                compareByDescending<LiveActivity> { it.priority }
                    .thenByDescending { it.createdAtMillis }
            )
            .take(MAX_TARGETS)
            .map { renderer.toSmartspaceTarget(it) }
    }

    private fun buildUpcomingAlarmActivity(): LiveActivity? {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return null
        val next = alarmManager.nextAlarmClock ?: return null
        val triggerTime = next.triggerTime
        val now = System.currentTimeMillis()
        if (triggerTime <= now || triggerTime - now > TWELVE_HOURS_MILLIS) return null

        val timeText = DateFormat.getTimeFormat(context).format(Date(triggerTime))
        return LiveActivity(
            id = "uwu_local_next_alarm",
            sourcePackage = context.packageName,
            category = LiveActivity.Category.ALARM,
            title = context.getString(R.string.uwu_smartspace_next_alarm),
            subtitle = timeText,
            priority = LiveActivity.PRIORITY_LOW,
            createdAtMillis = now,
            expiresAtMillis = triggerTime,
            clickPendingIntent = next.showIntent,
        )
    }

    private fun buildDndActivity(): LiveActivity? {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return null
        val filter = nm.currentInterruptionFilter
        if (filter == NotificationManager.INTERRUPTION_FILTER_ALL ||
            filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        ) {
            return null
        }
        val now = System.currentTimeMillis()
        return LiveActivity(
            id = "uwu_local_dnd",
            sourcePackage = context.packageName,
            category = LiveActivity.Category.GENERAL,
            title = context.getString(R.string.uwu_smartspace_dnd_active),
            priority = LiveActivity.PRIORITY_LOW - 1,
            createdAtMillis = now,
            expiresAtMillis = now + TWELVE_HOURS_MILLIS,
            clickIntent = Intent(android.provider.Settings.ACTION_ZEN_MODE_SETTINGS),
            isSensitive = false,
        )
    }

    private fun buildUpcomingCalendarActivity(): LiveActivity? {
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return null
        if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val now = System.currentTimeMillis()
        val windowEnd = now + THIRTY_MINUTES_MILLIS
        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, now)
        ContentUris.appendId(uriBuilder, windowEnd)

        val projection =
            arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.ALL_DAY,
            )

        return try {
            context.contentResolver
                .query(
                    uriBuilder.build(),
                    projection,
                    "${CalendarContract.Instances.ALL_DAY}=0",
                    null,
                    "${CalendarContract.Instances.BEGIN} ASC",
                )
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return null
                    val eventId = cursor.getLong(0)
                    val title = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: return null
                    val begin = cursor.getLong(2)
                    val end = cursor.getLong(3).coerceAtLeast(begin + THIRTY_MINUTES_MILLIS)
                    val location = cursor.getString(4)?.takeIf { it.isNotBlank() }
                    val timeText = DateFormat.getTimeFormat(context).format(Date(begin))
                    val subtitle = if (location != null) "$timeText · $location" else timeText
                    val eventUri =
                        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)

                    LiveActivity(
                        id = "uwu_local_calendar_$eventId",
                        sourcePackage = context.packageName,
                        category = LiveActivity.Category.GENERAL,
                        title = title,
                        subtitle = subtitle,
                        priority = LiveActivity.PRIORITY_NORMAL,
                        createdAtMillis = now,
                        expiresAtMillis = end,
                        clickIntent = Intent(Intent.ACTION_VIEW, eventUri),
                    )
                }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to query upcoming calendar events", e)
            null
        }
    }

    companion object {
        private const val TAG = "SmartspaceAggregator"
        private const val MAX_TARGETS = 10
        private const val THIRTY_MINUTES_MILLIS = 30 * 60 * 1000L
        private const val TWELVE_HOURS_MILLIS = 12 * 60 * 60 * 1000L
    }
}
