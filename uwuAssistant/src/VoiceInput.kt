/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*

/**
 * Android may post a last recognizer callback after cancel. Retire its owner before releasing it so
 * it can never complete a later turn or act on a background panel.
 */
internal class RecognitionSession<T : Any>(private val release: (T) -> Unit) {
    private var current: T? = null

    fun begin(source: T) {
        stop()
        current = source
    }

    fun owns(source: T) = source === current

    fun finish(source: T): Boolean {
        if (!owns(source)) return false
        stop()
        return true
    }

    fun stop() {
        val source = current ?: return
        current = null
        release(source)
    }
}

@Composable
internal fun VoiceInput(
    enabled: Boolean,
    autoStart: Boolean,
    followUp: Boolean,
    consume: () -> Unit,
    keyboard: () -> Unit,
    settings: () -> Unit,
    onListening: (Boolean) -> Unit,
    before: () -> Unit,
    result: (String, Boolean, Boolean) -> Unit,
    error: (String) -> Unit,
    playback: String? = null,
    settingsEnabled: Boolean = true,
) {
    val context = LocalContext.current
    var listening by remember { mutableStateOf(false) }
    var continuing by remember { mutableStateOf(false) }
    var monitoring by remember { mutableStateOf(false) }
    var echoReady by remember { mutableStateOf(false) }
    val beforeNow by rememberUpdatedState(before)
    val activePlayback by rememberUpdatedState(playback)
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var session by remember { mutableStateOf<Job?>(null) }
    var partial by remember { mutableStateOf("") }
    var level by remember { mutableFloatStateOf(0f) }
    val lifecycle = (context as androidx.activity.ComponentActivity).lifecycle
    val canListen by rememberUpdatedState(enabled)
    val locale = LocalConfiguration.current.locales[0]
    val chinese = locale.language == "zh"
    val onResult by rememberUpdatedState(result)
    val onError by rememberUpdatedState(error)
    val platform = remember { RecognitionSession<SpeechRecognizer> { it.destroy() } }
    fun ready() = canListen && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun startPlatformTurn(nextTurn: Boolean) {
        val recognizer =
            runCatching {
                    if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                    else null
                }
                .getOrNull()
        if (recognizer == null) {
            onError(context.getString(R.string.speech_offline_only))
            return
        }
        platform.begin(recognizer)
        listening = true
        fun listeningNow() = platform.owns(recognizer) && listening && ready()
        fun finishTurn(): Boolean {
            if (!platform.finish(recognizer)) return false
            listening = false
            return ready()
        }
        try {
            recognizer.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}

                    override fun onBeginningOfSpeech() {}

                    override fun onRmsChanged(rmsdB: Float) {
                        if (!listeningNow()) return
                        level = (rmsdB / 10).coerceIn(0f, 1f)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {}

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (!listeningNow()) return
                        partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.takeIf { it.isNotBlank() }
                            ?.let { partial = it }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onError(code: Int) {
                        if (!finishTurn()) return
                        if (nextTurn && (code == 6 || code == 7)) return
                        onError(
                            when (code) {
                                6,
                                7 -> context.getString(R.string.feature_voice_unclear)
                                12,
                                13 -> context.getString(R.string.feature_voice_no_language)
                                9 -> context.getString(R.string.feature_voice_mic_access)
                                else ->
                                    context.getString(
                                        R.string.feature_voice_recognition_error,
                                        code,
                                    )
                            }
                        )
                    }

                    override fun onResults(results: Bundle?) {
                        if (!finishTurn()) return
                        val text =
                            results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                        if (!text.isNullOrBlank()) onResult(text, nextTurn, false)
                        else if (!nextTurn)
                            onError(context.getString(R.string.feature_voice_repeat))
                    }
                }
            )
            recognizer.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            )
        } catch (_: Exception) {
            if (finishTurn()) onError(context.getString(R.string.feature_voice_service_unavailable))
        }
    }
    fun stop() {
        monitoring = false
        echoReady = false
        listening = false
        loading = false
        session?.cancel()
        platform.stop()
    }
    DisposableEffect(context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) stop()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
            onListening(false)
        }
    }
    fun start(nextTurn: Boolean = false) {
        if (!ready() || listening) return
        if (monitoring) stop()
        beforeNow()
        continuing = nextTurn
        partial = ""
        level = 0f
        if (chinese) {
            listening = true
            loading = true
            session =
                scope.launch {
                    try {
                        val words =
                            LocalSpeech.listen(context.applicationContext) { rms, words ->
                                loading = false
                                level = rms
                                if (words.isNotEmpty()) partial = words
                            }
                        if (!isActive || !ready()) return@launch
                        if (words.isNotBlank()) onResult(words, nextTurn, false)
                        else if (!nextTurn)
                            onError(context.getString(R.string.feature_voice_repeat))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: LinkageError) {
                        if (isActive && ready())
                            onError(context.getString(R.string.feature_voice_load_failed))
                    } catch (e: Exception) {
                        if (isActive && ready())
                            onError(context.getString(R.string.feature_voice_recognition_failed))
                    } finally {
                        if (isActive) {
                            listening = false
                            loading = false
                        }
                    }
                }
            return
        }
        startPlatformTurn(nextTurn)
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it)
                scope.launch {
                    while (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) delay(32)
                    start()
                }
            else onError(context.getString(R.string.feature_voice_mic_required))
        }
    fun toggle() {
        if (listening) stop()
        else if (
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
            start()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    LaunchedEffect(chinese, enabled) {
        if (
            enabled &&
                chinese &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
        )
            LocalSpeech.prepare(context.applicationContext)
    }
    LaunchedEffect(playback, enabled) {
        if (monitoring) stop()
        val spoken = playback ?: return@LaunchedEffect
        if (
            !enabled ||
                !chinese ||
                listening ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED ||
                !runCatching { android.media.audiofx.AcousticEchoCanceler.isAvailable() }
                    .getOrDefault(false)
        )
            return@LaunchedEffect
        monitoring = true
        echoReady = false
        session =
            scope.launch {
                var accepted = false
                var previous = ""
                var voiced = 0
                try {
                    val text =
                        LocalSpeech.listen(context.applicationContext, echoGuard = true) {
                            rms,
                            words ->
                            if (!accepted) {
                                echoReady = true
                                if (rms > 0.035f) voiced++
                                if (
                                    voiced >= 2 &&
                                        activePlayback == spoken &&
                                        words.startsWith(previous) &&
                                        SpokenText.interruption(previous, spoken) &&
                                        SpokenText.interruption(words, spoken)
                                ) {
                                    accepted = true
                                    monitoring = false
                                    echoReady = false
                                    continuing = true
                                    listening = true
                                    beforeNow()
                                }
                                previous = words
                            }
                            if (accepted) {
                                partial = words
                                level = rms
                            }
                        }
                    if (
                        accepted &&
                            canListen &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                            SpokenText.interruption(text, spoken)
                    )
                        onResult(text, true, true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // If hardware echo cancellation cannot be enabled, the tap control stays
                    // available.
                } catch (_: LinkageError) {} finally {
                    if (isActive) {
                        monitoring = false
                        echoReady = false
                        if (accepted) listening = false
                    }
                }
            }
    }
    LaunchedEffect(listening, continuing) {
        onListening(listening && !continuing)
        if (listening && continuing) {
            delay(6000)
            // A recognizer may deliver partial text and never send a terminal callback.
            if (partial.isNotBlank()) delay(14000)
            if (listening && continuing) stop()
        }
    }
    LaunchedEffect(followUp) {
        if (followUp) {
            if (
                enabled &&
                    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
            )
                start(nextTurn = true)
            consume()
        }
    }
    LaunchedEffect(enabled) { if (!enabled) stop() }
    LaunchedEffect(Unit) {
        if (autoStart && enabled) {
            consume()
            while (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) delay(32)
            if (canListen) toggle()
        }
    }
    VoiceDock(
        listening,
        loading,
        level,
        partial,
        enabled,
        {
            stop()
            keyboard()
        },
        { toggle() },
        {
            stop()
            settings()
        },
        settingsEnabled = settingsEnabled,
        playback = playback != null,
        echoReady = echoReady,
    )
}

@Composable
internal fun VoiceDock(
    listening: Boolean,
    loading: Boolean,
    level: Float,
    partial: String,
    enabled: Boolean,
    keyboard: () -> Unit,
    mic: () -> Unit,
    settings: () -> Unit,
    settingsEnabled: Boolean = true,
    playback: Boolean = false,
    echoReady: Boolean = false,
) {
    val keyboardLabel = stringResource(R.string.feature_keyboard)
    val micLabel =
        stringResource(
            if (listening) R.string.feature_stop_listening else R.string.feature_voice_input
        )
    val settingsLabel = stringResource(R.string.feature_settings)
    val ink = Color.White
    val spectrum =
        listOf(Color(0xff72dcff), Color(0xffa893ff), Color(0xffff82d3), Color(0xffffb485))
    val power by animateFloatAsState(if (listening) level else 0f, tween(135), label = "voice")
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (listening && partial.isNotEmpty()) {
            Text(
                partial,
                color = ink,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(16.dp),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                keyboard,
                enabled = enabled,
                modifier = Modifier.semantics { contentDescription = keyboardLabel },
            ) {
                Canvas(Modifier.size(24.dp, 17.dp)) {
                    drawRoundRect(
                        ink,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()),
                    )
                    for (j in 0..1) for (i in 0..4) drawCircle(
                        ink,
                        .88.dp.toPx(),
                        Offset(size.width * (i + 1) / 6, size.height * (j + 1) / 4),
                    )
                    drawLine(
                        ink,
                        Offset(size.width * .31f, size.height * .76f),
                        Offset(size.width * .69f, size.height * .76f),
                        1.6.dp.toPx(),
                        StrokeCap.Round,
                    )
                }
            }
            TextButton(
                mic,
                enabled = enabled,
                modifier = Modifier.semantics { contentDescription = micLabel },
            ) {
                Canvas(Modifier.size(30.dp, 24.dp)) {
                    val brush = Brush.horizontalGradient(spectrum)
                    for (i in 0..6) {
                        val x = size.width * (i + .5f) / 7
                        val h =
                            size.height *
                                (.08f +
                                    (.18f + power * .23f) *
                                        listOf(.25f, .66f, 1f, .5f, .87f, .57f, .18f)[i])
                        drawLine(
                            brush,
                            Offset(x, center.y - h),
                            Offset(x, center.y + h),
                            2.45.dp.toPx(),
                            StrokeCap.Round,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(
                        when {
                            loading -> R.string.feature_voice_preparing
                            listening -> R.string.feature_voice_listening
                            echoReady -> R.string.speech_barge_live
                            playback -> R.string.speech_barge_tap
                            else -> R.string.feature_voice_prompt
                        }
                    ),
                    color = ink,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (!settingsEnabled) Spacer(Modifier.size(48.dp))
            else
                IconButton(
                    settings,
                    enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = settingsLabel },
                ) {
                    Canvas(Modifier.size(24.dp)) {
                        for (i in -1..1) drawCircle(
                            ink,
                            1.8.dp.toPx(),
                            Offset(center.x + i * 7.dp.toPx(), center.y),
                        )
                    }
                }
        }
    }
}
