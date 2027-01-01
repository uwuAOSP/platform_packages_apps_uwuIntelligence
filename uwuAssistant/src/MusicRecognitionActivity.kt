/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

class MusicRecognitionActivity : ComponentActivity() {
    private var foreground by mutableStateOf(false)
    private var current: Job? = null
    private var recording by mutableStateOf<ByteArray?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { ToolTheme { MusicPanel() } }
    }

    override fun onResume() {
        super.onResume()
        if (!unlocked()) finish() else foreground = true
    }

    private fun discard() {
        recording?.fill(0)
        recording = null
    }

    override fun onPause() {
        foreground = false
        current?.cancel()
        discard()
        super.onPause()
    }

    @Composable
    private fun MusicPanel() {
        val provider = remember { Provider(this) }
        var playing by remember { mutableStateOf<Song?>(null) }
        var heard by remember { mutableStateOf<Song?>(null) }
        var configured by remember { mutableStateOf(provider.musicConfigured) }
        var editing by remember { mutableStateOf(false) }
        var token by remember { mutableStateOf("") }
        var progress by remember { mutableFloatStateOf(0f) }
        var busy by remember { mutableIntStateOf(0) }
        var notice by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        val microphone =
            rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                notice = if (it) R.string.song_permission_ready else R.string.song_permission
            }
        LaunchedEffect(foreground) {
            if (!foreground) return@LaunchedEffect
            while (isActive && unlocked()) {
                playing =
                    withContext(Dispatchers.IO) {
                        MusicLookup.playing(this@MusicRecognitionActivity)
                    }
                delay(2000)
            }
        }

        fun runTask(label: Int, error: Int, block: suspend () -> Unit) {
            if (busy != 0 || !foreground || !hasWindowFocus() || !unlocked()) return
            notice = 0
            busy = label
            current =
                scope.launch {
                    try {
                        block()
                    } catch (_: TimeoutCancellationException) {
                        notice = error
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        notice = error
                    } finally {
                        busy = 0
                    }
                }
        }

        Column(
            Modifier.fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                stringResource(R.string.tool_music),
                style = MaterialTheme.typography.headlineMedium,
            )
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.song_local),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    val song = playing
                    if (song == null) Text(stringResource(R.string.song_none))
                    else SongDetails(song)
                }
            }
            Text(stringResource(R.string.song_nearby), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.song_privacy, MusicLookup.SECONDS))
            val clip = recording
            if (busy != 0) {
                Text(stringResource(busy))
                if (busy == R.string.song_recording)
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton({ current?.cancel() }) {
                    Text(stringResource(R.string.assistant_cancel))
                }
            } else if (clip != null) {
                Text(stringResource(R.string.song_confirm, MusicLookup.SECONDS))
                Button({
                    runTask(R.string.song_sending, R.string.song_failed) {
                        try {
                            heard = RequestCall.run { provider.identifyMusic(clip, it) }
                            if (heard == null) notice = R.string.song_no_match
                        } finally {
                            discard()
                        }
                    }
                }) {
                    Text(stringResource(R.string.song_send))
                }
                TextButton({ discard() }) { Text(stringResource(R.string.song_discard)) }
            } else if (editing) {
                OutlinedTextField(
                    token,
                    { token = it.take(512) },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.song_token)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                )
                Button(
                    {
                        val value = token.trim()
                        runTask(R.string.song_saving, R.string.song_save_error) {
                            withContext(Dispatchers.IO) { provider.saveMusicToken(value) }
                            configured = true
                            editing = false
                            token = ""
                        }
                    },
                    enabled = token.isNotBlank(),
                ) {
                    Text(stringResource(R.string.song_save))
                }
                TextButton({
                    editing = false
                    token = ""
                }) {
                    Text(stringResource(R.string.assistant_cancel))
                }
            } else {
                heard?.let { SongDetails(it) }
                if (configured) {
                    Button({
                        if (
                            checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                                PackageManager.PERMISSION_GRANTED
                        ) {
                            microphone.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            heard = null
                            progress = 0f
                            runTask(R.string.song_recording, R.string.song_mic_error) {
                                recording = MusicLookup.record { progress = it }
                            }
                        }
                    }) {
                        Text(stringResource(R.string.song_record, MusicLookup.SECONDS))
                    }
                    TextButton({
                        provider.clearMusicToken()
                        configured = false
                        notice = R.string.assistant_key_removed
                    }) {
                        Text(stringResource(R.string.song_remove))
                    }
                } else {
                    Text(stringResource(R.string.song_setup_info))
                    OutlinedButton({
                        editing = true
                        notice = 0
                    }) {
                        Text(stringResource(R.string.song_setup))
                    }
                }
            }
            if (notice != 0) Text(stringResource(notice), color = MaterialTheme.colorScheme.primary)
            TextButton({ finish() }) { Text(stringResource(R.string.tool_close)) }
        }
    }

    @Composable
    private fun SongDetails(song: Song) {
        SelectionContainer {
            Column {
                Text(song.title, style = MaterialTheme.typography.titleLarge)
                if (song.artist.isNotBlank()) Text(song.artist)
            }
        }
    }
}
