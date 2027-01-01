/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.ComponentName
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaMetadata
import android.media.MediaRecorder
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class Song(val title: String, val artist: String) {
    companion object {
        fun from(title: String?, artist: String?): Song? {
            val name = title?.trim()?.take(250)?.takeIf { it.isNotBlank() } ?: return null
            return Song(name, artist.orEmpty().trim().take(250))
        }
    }
}

internal object MusicLookup {
    const val SECONDS = 8
    private const val RATE = 16000
    private const val PCM_BYTES = RATE * 2 * SECONDS
    private const val HEADER = 44

    // Active sessions can include paused players and stale lock screen metadata.
    fun playing(context: Context): Song? {
        val sessions = context.getSystemService(MediaSessionManager::class.java) ?: return null
        val listener = ComponentName(context, WeChatReplies::class.java)
        val active =
            try {
                sessions.getActiveSessions(listener)
            } catch (_: SecurityException) {
                return null
            }
        return active.firstNotNullOfOrNull { player ->
            if (player.playbackState?.state != PlaybackState.STATE_PLAYING)
                return@firstNotNullOfOrNull null
            val meta = player.metadata ?: return@firstNotNullOfOrNull null
            fun read(key: String) = meta.getString(key)?.takeIf(String::isNotBlank)
            Song.from(
                read(MediaMetadata.METADATA_KEY_TITLE)
                    ?: read(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
                read(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: read(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                    ?: read(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
            )
        }
    }

    // One fixed-size, in-memory, mono PCM WAV. No temporary audio files or background recording.
    internal fun wave(): ByteArray =
        ByteBuffer.allocate(HEADER + PCM_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray())
            .putInt(PCM_BYTES + 36)
            .put("WAVEfmt ".toByteArray())
            .putInt(16)
            .putShort(1)
            .putShort(1)
            .putInt(RATE)
            .putInt(RATE * 2)
            .putShort(2)
            .putShort(16)
            .put("data".toByteArray())
            .putInt(PCM_BYTES)
            .array()

    suspend fun record(progress: (Float) -> Unit): ByteArray =
        withContext(Dispatchers.IO) {
            val channel = AudioFormat.CHANNEL_IN_MONO
            val format = AudioFormat.ENCODING_PCM_16BIT
            val size = AudioRecord.getMinBufferSize(RATE, channel, format)
            check(size > 0)
            val recorder =
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    RATE,
                    channel,
                    format,
                    maxOf(size * 2, RATE),
                )
            val bytes = wave()
            var complete = false
            try {
                ensureActive()
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                var pos = HEADER
                withTimeout((SECONDS + 3) * 1000L) {
                    while (pos < bytes.size) {
                        ensureActive()
                        val n =
                            recorder.read(
                                bytes,
                                pos,
                                minOf(2048, bytes.size - pos),
                                AudioRecord.READ_NON_BLOCKING,
                            )
                        check(n >= 0)
                        if (n == 0) {
                            delay(20)
                            continue
                        }
                        pos += n
                        withContext(Dispatchers.Main) {
                            progress((pos - HEADER).toFloat() / PCM_BYTES)
                        }
                    }
                }
                check(bytes.indices.any { it >= HEADER && bytes[it] != 0.toByte() })
                complete = true
                bytes
            } finally {
                if (!complete) bytes.fill(0)
                recorder.release()
            }
        }

    fun parse(response: JSONObject): Song? {
        check(response.getString("status") == "success" && response.has("result"))
        if (response.isNull("result")) return null
        val song = response.getJSONObject("result")
        return checkNotNull(Song.from(song.opt("title") as? String, song.opt("artist") as? String))
    }

    fun identify(origin: String, token: String, clip: ByteArray, call: RequestCall): Song? {
        require(clip.size == HEADER + PCM_BYTES)
        val boundary = UUID.randomUUID().toString()
        val prefix =
            ("--$boundary\r\nContent-Disposition: form-data; name=\"api_token\"\r\n\r\n" +
                    "$token\r\n--$boundary\r\n" +
                    "Content-Disposition: form-data; name=\"file\"; filename=\"sample.wav\"\r\n" +
                    "Content-Type: audio/wav\r\n\r\n")
                .toByteArray()
        val suffix = "\r\n--$boundary--\r\n".toByteArray()
        val connection = URI(origin).toURL().openConnection() as HttpsURLConnection
        try {
            call.attach(connection)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 18000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(prefix.size + clip.size + suffix.size)
            connection.outputStream.use {
                call.checkActive()
                it.write(prefix)
                it.write(clip)
                it.write(suffix)
            }
            if (connection.responseCode !in 200..299) throw ProviderError(connection.responseCode)
            val response = connection.inputStream.use { it.readNBytes(65537) }
            require(response.size <= 65536)
            return parse(JSONObject(String(response, Charsets.UTF_8)))
        } finally {
            connection.disconnect()
        }
    }
}
