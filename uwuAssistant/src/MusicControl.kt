/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.provider.MediaStore

internal object MusicControl {
    const val NETEASE = "com.netease.cloudmusic"
    private const val NAME = "网易云音乐"

    private val aliases = setOf("网易云", NAME, "netease cloud music", "cloudmusic")

    fun supports(name: String) = name.lowercase() in aliases

    private fun controller(context: Context, optional: Boolean = false): MediaController? {
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
        // Updated system APKs may not inherit a new privileged permission until an OTA.
        val listener = ComponentName(context, WeChatReplies::class.java)
        return try {
            manager.getActiveSessions(listener).firstOrNull { it.packageName == NETEASE }
        } catch (_: SecurityException) {
            if (optional) null
            else throw AppError(context.getString(R.string.task_music_permission))
        }
    }

    fun isPlaying(context: Context, flow: AppFlow): Boolean {
        val session = controller(context, optional = true) ?: return false
        val metadata = session.metadata ?: return false
        return session.playbackState?.state == PlaybackState.STATE_PLAYING &&
            flow.matchesTrack(
                metadata.getString(android.media.MediaMetadata.METADATA_KEY_TITLE),
                metadata.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST),
            )
    }

    fun transport(name: String, key: String): Command? {
        if (!supports(name)) return null
        val (label, required) =
            when (key) {
                "play" -> R.string.task_music_play to PlaybackState.ACTION_PLAY
                "pause" -> R.string.task_music_pause to PlaybackState.ACTION_PAUSE
                "next" -> R.string.task_music_next to PlaybackState.ACTION_SKIP_TO_NEXT
                "previous" -> R.string.task_music_previous to PlaybackState.ACTION_SKIP_TO_PREVIOUS
                else -> return null
            }
        return Command(
            { assistantText(R.string.task_music_command, assistantText(label)) },
            NAME,
            staysInPanel = true,
            spec = ActionSpec(Capability.MEDIA, argument = key),
        ) { context ->
            val session =
                controller(context)
                    ?: throw AppError(context.getString(R.string.task_music_session))
            val actions = session.playbackState?.actions ?: 0L
            val toggle = key == "play" || key == "pause"
            if (
                actions and required == 0L &&
                    !(toggle && actions and PlaybackState.ACTION_PLAY_PAUSE != 0L)
            )
                throw AppError(
                    context.getString(R.string.task_music_unsupported, assistantText(label))
                )
            with(session.transportControls) {
                when (key) {
                    "play" -> play()
                    "pause" -> pause()
                    "next" -> skipToNext()
                    "previous" -> skipToPrevious()
                }
            }
        }
    }

    fun search(name: String, query: String, play: Boolean, artist: String = ""): Command? {
        val keywords = if (artist.isEmpty()) query else "$artist $query"
        if (
            !supports(name) ||
                query.isBlank() ||
                keywords.length > 120 ||
                artist.length > 64 ||
                artist.any { it.isISOControl() } ||
                (artist.isNotEmpty() && (!play || artist.isBlank())) ||
                query.any { it.isISOControl() }
        )
            return null
        val label =
            if (play) commandLabel(R.string.task_music_play_query, keywords)
            else commandLabel(R.string.task_music_search, query)
        return Command(
            label,
            NAME,
            GuestMusic(query, artist, play),
            spec =
                ActionSpec(if (play) Capability.MEDIA else Capability.SEARCH, argument = keywords),
        ) { context ->
            fun start(intent: Intent): Boolean {
                intent.setPackage(NETEASE)
                if (intent.resolveActivity(context.packageManager) == null) return false
                context.startTaskActivity(intent)
                return true
            }
            val service = AppTaskService.current
            if (service != null) {
                service.begin(if (play) AppTask.PLAY else AppTask.SEARCH, query, artist) {
                    AppControl.launch(context, targetApp)
                }
                return@Command
            }
            if (play) {
                val session = controller(context, optional = true)
                if (
                    session != null &&
                        (session.playbackState?.actions ?: 0L) and
                            PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L
                ) {
                    session.transportControls.playFromSearch(keywords, null)
                    return@Command
                }
                if (
                    start(
                        Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                            .putExtra(SearchManager.QUERY, keywords)
                    )
                )
                    return@Command
            }
            if (start(Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, keywords)))
                return@Command
            val uri =
                Uri.Builder()
                    .scheme("orpheus")
                    .authority("search")
                    .appendQueryParameter("keyword", keywords)
                    .build()
            if (!start(Intent(Intent.ACTION_VIEW, uri)))
                throw AppError(context.getString(R.string.task_music_search_missing, keywords))
        }
    }
}
