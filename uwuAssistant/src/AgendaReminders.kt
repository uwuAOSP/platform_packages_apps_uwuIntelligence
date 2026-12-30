/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.ContentUris
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.UserManager
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.Settings
import java.time.Instant
import java.time.ZoneId

/** A rolling window of busy periods. Never request the title, location, people or notes. */
internal object AgendaReminders {
    private const val LEASE = "speaker_lease"
    private const val HANDLED_UNTIL = "meeting_until"

    fun refresh(store: ReminderStore, now: Long): Long? {
        val enabled = store.enabled(ReminderOption.CALENDAR) && store.canReadAgenda()
        val slots =
            if (enabled) runCatching { query(store.app, now, now + 48 * HOUR_MS) }.getOrNull()
            else null
        val current = slots?.let { BusySlot.ongoing(it, now) }
        val lease = if (store.enabled(ReminderOption.MEETING)) current else null
        if (lease != null || store.prefs.contains(HANDLED_UNTIL) || store.prefs.contains(LEASE))
            runCatching { adjust(store, lease, now) }
        if (!enabled) {
            store.dismiss(ReminderStore.AGENDA_ID)
            return null
        }
        if (slots == null) return now + 15 * MINUTE_MS
        val relevant = slots.filter { it.relevant(now) }
        store.retainEvents(relevant)
        val event = relevant.maxByOrNull { it.start }
        if (event == null) {
            store.dismiss(ReminderStore.AGENDA_ID)
        } else {
            val at =
                Instant.ofEpochMilli(event.start)
                    .atZone(ZoneId.systemDefault())
                    .toLocalTime()
                    .withSecond(0)
                    .withNano(0)
            val detail = store.app.getString(R.string.remind_starts, at.toString())
            store.event(
                AlertCard(
                    ReminderStore.AGENDA_ID,
                    CardKind.CALENDAR,
                    detail,
                    now,
                    minOf(event.end, now + 24 * HOUR_MS),
                ),
                event.start,
            )
        }
        return slots
            .flatMap { listOf(it.warnAt, it.start, it.end) }
            .filter { it > now }
            .minOrNull()
            ?.coerceAtMost(now + 24 * HOUR_MS) ?: (now + 24 * HOUR_MS)
    }

    fun query(context: Context, now: Long, until: Long): List<BusySlot> {
        val builder = Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, now)
        ContentUris.appendId(builder, until)
        val columns =
            arrayOf(
                Instances.BEGIN,
                Instances.END,
                Instances.ALL_DAY,
                Instances.SELF_ATTENDEE_STATUS,
                Instances.AVAILABILITY,
                Instances.STATUS,
                Instances.VISIBLE,
            )
        val slots = mutableListOf<BusySlot>()
        requireNotNull(
                context.contentResolver.query(builder.build(), columns, null, null, Instances.BEGIN)
            )
            .use { cursor ->
                while (cursor.moveToNext()) {
                    val start = cursor.getLong(0)
                    val end = cursor.getLong(1)
                    if (
                        cursor.getInt(2) != 0 ||
                            cursor.getInt(3) == Attendees.ATTENDEE_STATUS_DECLINED ||
                            cursor.getInt(4) != Events.AVAILABILITY_BUSY ||
                            cursor.getInt(5) == Events.STATUS_CANCELED ||
                            cursor.getInt(6) == 0 ||
                            end <= now ||
                            start >= until ||
                            end <= start ||
                            end - start > 24 * HOUR_MS
                    )
                        continue
                    slots.add(BusySlot(start, end))
                }
            }
        return slots
    }

    /**
     * Apply at most once per continuous meeting. Never change a headset or another user's stream.
     */
    private fun adjust(store: ReminderStore, slot: BusySlot?, now: Long) =
        synchronized(store) {
            val app = store.app
            val prefs = store.prefs
            val stream = AudioManager.STREAM_MUSIC
            val audio = app.getSystemService(AudioManager::class.java)!!
            val previous = VolumeLease.decode(prefs.getString(LEASE, null))
            val handled = prefs.getLong(HANDLED_UNTIL, 0L)
            val active =
                slot?.takeIf {
                    store.enabled(ReminderOption.MEETING) &&
                        store.enabled(ReminderOption.CALENDAR) &&
                        store.canReadAgenda()
                }
            val boot = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
            fun speaker(): Int {
                if (
                    !app.getSystemService(UserManager::class.java)!!.isUserForeground ||
                        audio.isVolumeFixed ||
                        audio.mode != AudioManager.MODE_NORMAL ||
                        audio.isStreamMute(stream)
                )
                    return -1
                val usage = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                return audio
                    .getAudioDevicesForAttributes(usage)
                    .singleOrNull()
                    ?.takeIf { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?.id ?: -1
            }
            val route = speaker()
            val volume = audio.getStreamVolume(stream)
            if (active == null) {
                prefs.edit().remove(LEASE).remove(HANDLED_UNTIL).apply()
                if (
                    route >= 0 &&
                        previous?.canRestore(now, volume, route, boot) == true &&
                        speaker() == route &&
                        audio.getStreamVolume(stream) == volume
                )
                    audio.setStreamVolume(stream, previous.from, 0)
                return@synchronized
            }
            if (handled >= active.start) {
                // Once a manual change is observed, forget the old volume, even if it changes back.
                val keep = previous?.takeIf { it.canRestore(now, volume, route, boot) }
                prefs
                    .edit()
                    .putString(LEASE, keep?.copy(until = active.end)?.encode())
                    .putLong(HANDLED_UNTIL, active.end)
                    .apply()
                return@synchronized
            }
            val cap = (audio.getStreamMaxVolume(stream) / 5).coerceAtLeast(1)
            val edit = prefs.edit().remove(LEASE).putLong(HANDLED_UNTIL, active.end)
            if (route < 0 || volume <= cap || boot < 0) {
                edit.apply()
                return@synchronized
            }
            val lease = VolumeLease(volume, cap, route, boot, active.end)
            if (!edit.putString(LEASE, lease.encode()).commit()) return@synchronized
            val confirmed =
                runCatching {
                        if (speaker() != route || audio.getStreamVolume(stream) != volume)
                            return@runCatching false
                        audio.setStreamVolume(stream, cap, 0)
                        speaker() == route && audio.getStreamVolume(stream) == cap
                    }
                    .getOrDefault(false)
            if (!confirmed) prefs.edit().remove(LEASE).apply()
        }
}
