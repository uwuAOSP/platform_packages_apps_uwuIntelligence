/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.Intent
import android.net.Uri
import java.net.URI
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal data class Track(
    val id: Long,
    val title: String,
    val artists: List<String>,
    val album: String,
) {
    init {
        require(id > 0 && title.isNotBlank() && artists.isNotEmpty())
    }

    val caption
        get() = artists.joinToString(" / ") + if (album.isEmpty()) "" else " · $album"

    val url
        get() = "https://music.163.com/m/song?id=$id"

    fun open() =
        Command(commandLabel(R.string.guest_music_open, title, artists.joinToString(" / "))) {
            it.startTaskActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            )
        }
}

internal data class GuestMusic(val query: String, val artist: String, val play: Boolean) {
    val keywords = if (artist.isEmpty()) query else "$artist $query"

    init {
        require(
            query.isNotBlank() &&
                keywords.length <= 120 &&
                artist.length <= 64 &&
                keywords.none { it.isISOControl() }
        )
    }

    val endpoint
        get() =
            "https://music.163.com/api/search/get/web?type=1&limit=15&offset=0&s=" +
                URLEncoder.encode(keywords, "UTF-8")

    fun lookup(call: RequestCall): List<Track> {
        val connection = URI(endpoint).toURL().openConnection() as HttpsURLConnection
        try {
            call.attach(connection)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 9000
            connection.setRequestProperty("Referer", "https://music.163.com/")
            connection.setRequestProperty("User-Agent", "uwuAssistant/1.0")
            if (connection.responseCode != 200)
                throw AppError(assistantText(R.string.guest_music_unavailable))
            val data =
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val chunk = CharArray(4096)
                    buildString {
                        while (true) {
                            call.checkActive()
                            val n = reader.read(chunk)
                            if (n < 0) break
                            require(length + n <= 262144)
                            append(chunk, 0, n)
                        }
                    }
                }
            return parse(data)
        } finally {
            connection.disconnect()
        }
    }

    fun exact(track: Track) =
        track.title.equals(query, true) &&
            (artist.isEmpty() || track.artists.any { it.equals(artist, true) })

    fun parse(raw: String): List<Track> {
        val root = JSONObject(raw)
        require(root.opt("code") == 200)
        val result = root.getJSONObject("result")
        val songs =
            result.optJSONArray("songs")
                ?: if (result.opt("songCount") == 0) return emptyList()
                else throw IllegalArgumentException("songs")
        fun name(obj: JSONObject?): String =
            (obj?.opt("name") as? String)
                ?.trim()
                ?.takeIf {
                    it.length in 1..160 &&
                        it.none { c ->
                            c.isISOControl() || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069'
                        }
                }
                .orEmpty()
        return (0 until minOf(30, songs.length()))
            .mapNotNull { i ->
                val song = songs.optJSONObject(i) ?: return@mapNotNull null
                val id =
                    when (val rawId = song.opt("id")) {
                        is Int -> rawId.toLong()
                        is Long -> rawId
                        else -> return@mapNotNull null
                    }
                val title = name(song)
                val performers = song.optJSONArray("artists") ?: return@mapNotNull null
                val artists =
                    (0 until minOf(8, performers.length()))
                        .map { name(performers.optJSONObject(it)) }
                        .filter { it.isNotBlank() }
                if (id <= 0 || title.isEmpty() || artists.isEmpty()) return@mapNotNull null
                Track(id, title, artists, name(song.optJSONObject("album")))
            }
            .distinctBy { it.id }
            .sortedByDescending { exact(it) }
            .take(5)
    }
}
