/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.*

/**
 * Capture definitive evidence only. Successful Intent dispatch by itself proves no device change.
 */
internal suspend fun Command.perform(
    context: Context,
    previous: String?,
    allowed: () -> Boolean,
    dispatched: () -> Unit,
): ActionReceipt {
    val service = AppTaskService.current
    val kind = spec.capability
    val arg = spec.argument
    fun confirmed() =
        ActionReceipt(Outcome.VERIFIED, context.getString(R.string.exec_confirmed, label))
    fun requested() =
        ActionReceipt(Outcome.REQUESTED, context.getString(R.string.exec_unverified, label))
    fun launch() {
        if (!allowed()) throw AppError(context.getString(R.string.access_changed))
        // A verified previous step can leave us inside a detail page. Re-sending
        // the launcher intent here can reset that task and lose the selected page.
        if (spec.screen?.continuesIn(previous, packageName) == true) {
            if (service?.isForeground(checkNotNull(previous)) != true)
                throw AppError(context.getString(R.string.task_left_app))
            dispatched()
            return
        }
        dispatched()
        dispatch(context)
    }
    if (
        spec.screen != null ||
            packageName != null &&
                guestMusic == null &&
                kind in setOf(Capability.LAUNCH, Capability.SETTINGS, Capability.SEARCH)
    ) {
        if (service != null) return service.observe(this, previous, allowed, ::launch)
        if (spec.screen != null) throw AppError(context.getString(R.string.task_enable_actions))
    }
    if (kind == Capability.LIGHT) {
        val manager = context.getSystemService(CameraManager::class.java)!!
        val id =
            manager.cameraIdList.first { id ->
                val c = manager.getCameraCharacteristics(id)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    c.get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_BACK
            }
        val changed = CompletableDeferred<Boolean>()
        val listener =
            object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    if (id == cameraId && enabled.toString() == arg) changed.complete(true)
                }
            }
        manager.registerTorchCallback(listener, Handler(Looper.getMainLooper()))
        try {
            launch()
            return if (withTimeoutOrNull(1600) { changed.await() } == true) confirmed()
            else requested()
        } finally {
            manager.unregisterTorchCallback(listener)
        }
    }
    val alarms =
        if (kind == Capability.ALARM) context.getSystemService(AlarmManager::class.java) else null
    val previousAlarm = alarms?.nextAlarmClock?.triggerTime
    val media =
        if (kind == Capability.MEDIA && guestMusic == null)
            runCatching {
                    context
                        .getSystemService(MediaSessionManager::class.java)!!
                        .getActiveSessions(ComponentName(context, WeChatReplies::class.java))
                        .firstOrNull { packageName == null || packageName == it.packageName }
                }
                .getOrNull()
        else null
    val owner = packageName.orEmpty()
    val timers =
        if (kind == Capability.TIMER && owner.isNotEmpty()) WeChatReplies.timers(owner) else null
    val startedAt = System.currentTimeMillis()
    val before = service?.completion
    val titleKey = android.media.MediaMetadata.METADATA_KEY_TITLE
    val previousSong = media?.metadata?.getString(titleKey)
    val callback = CompletableDeferred<Boolean>()
    fun checkMedia() {
        val session = media ?: return
        val ok =
            when (arg) {
                "play" -> session.playbackState?.state == PlaybackState.STATE_PLAYING
                "pause" -> session.playbackState?.state == PlaybackState.STATE_PAUSED
                "next",
                "previous" ->
                    previousSong != null &&
                        session.metadata?.getString(titleKey)?.let { it != previousSong } == true
                else -> false
            }
        if (ok) callback.complete(true)
    }
    val listener =
        object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) = checkMedia()

            override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = checkMedia()
        }
    media?.registerCallback(listener, Handler(Looper.getMainLooper()))
    try {
        launch()
        val after = service?.completion
        if (after != null && after !== before) {
            try {
                return after.await()
            } finally {
                if (service.completion === after && !after.isCompleted) service.stop()
            }
        }
        if (volumePercent != null) {
            val audio = context.getSystemService(AudioManager::class.java)!!
            val stream = AudioManager.STREAM_MUSIC
            val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
            val actual = audio.getStreamVolume(stream)
            val percent = (actual * 100 + max / 2) / max
            val outcome =
                if (actual == (max * volumePercent + 50) / 100) Outcome.VERIFIED
                else Outcome.HANDOFF
            return ActionReceipt(
                outcome,
                context.getString(R.string.task_actual_volume, percent),
                volume = percent,
            )
        }
        if (timers != null && arg != null) {
            val deadline = startedAt + arg.toLong() * 1000
            repeat(9) {
                delay(180)
                val active = WeChatReplies.timers(owner) ?: return requested()
                if (
                    active.any { (key, end) ->
                        key !in timers && kotlin.math.abs(end - deadline) < 2500
                    }
                )
                    return confirmed()
            }
        }
        if (alarms != null) {
            repeat(10) {
                delay(150)
                val alarm = alarms.nextAlarmClock ?: return@repeat
                val time = Instant.ofEpochMilli(alarm.triggerTime).atZone(ZoneId.systemDefault())
                if (
                    previousAlarm != alarm.triggerTime &&
                        alarm.showIntent?.creatorPackage == packageName &&
                        "${time.hour}:${time.minute}" == arg
                )
                    return confirmed()
            }
        }
        if (media != null) {
            checkMedia()
            if (withTimeoutOrNull(2000) { callback.await() } == true) return confirmed()
        }
        return requested()
    } finally {
        media?.unregisterCallback(listener)
    }
}
