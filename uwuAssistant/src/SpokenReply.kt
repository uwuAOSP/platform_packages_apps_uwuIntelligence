/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.media.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object SpokenText {
    // Only consume whole utterances during the optional follow-up window.
    fun endsConversation(text: String): Boolean =
        when (text.trim().trimEnd('。', '！', '!', '.', ',', '，').lowercase()) {
            "不用了",
            "不需要了",
            "没事了",
            "好了",
            "停止",
            "取消",
            "结束",
            "再见",
            "就这样",
            "cancel",
            "stop",
            "never mind",
            "nevermind",
            "that's all",
            "that’s all",
            "no thanks",
            "goodbye" -> true
            else -> false
        }

    fun stopsPlayback(text: String) =
        text.trim().trimEnd('。', '！', '!', '.', ',', '，').lowercase() in
            setOf(
                "别说了",
                "停一下",
                "打住",
                "停下",
                "等一下",
                "暂停播报",
                "停止播报",
                "停止朗读",
                "别读了",
                "stop speaking",
                "stop reading",
            )

    fun interruption(candidate: String, playback: String): Boolean {
        fun clean(value: String) = value.lowercase().filter { it.isLetterOrDigit() }
        val input = clean(candidate)
        val voice = clean(playback)
        if (input.length < 2 || voice.isBlank() || input in voice || voice in input) return false
        // Suppress partial recognition of the assistant, even with a misheard syllable.
        if (input.length >= 4 && input.windowed(2).count { it in voice } * 2 >= input.length - 1)
            return false
        return true
    }

    // Short answers and headings often contain no punctuation. Preserve pauses at
    // chunk boundaries and give the synthesizer a sentence end for the final syllable.
    fun forSynthesis(line: String, chinese: Boolean): String {
        val text = line.trimEnd()
        if (text.isEmpty() || text.last() in "。！？：；，、….,!?:;") return text
        return text + if (chinese) "。" else "."
    }

    // Apply these extra pauses only after selecting the full or brief answer. Prefer
    // an existing clause boundary rather than splitting numbers or words mid-syllable.
    fun playbackChunks(lines: List<String>, chinese: Boolean): List<String> = buildList {
        for (line in lines) {
            var rest = line
            val minLength = if (chinese) 7 else 15
            val maxLength = if (chinese) 17 else 34
            val tail = if (chinese) 5 else 10
            while (rest.length > maxLength + tail / 2) {
                val range = minOf(maxLength, rest.length - tail) downTo minLength
                fun boundary(end: Int): Boolean {
                    val a = rest[end - 1]
                    val b = rest[end]
                    return a in "，、：；,:;" &&
                        !(rest[end - 2].isDigit() && b.isDigit()) &&
                        rest.substring(end).count { it.isLetterOrDigit() } >= tail - 2
                }
                val split =
                    range.firstOrNull(::boundary)
                        ?: if (!chinese) range.firstOrNull { rest[it - 1].isWhitespace() } else null
                if (split == null) break
                add(rest.take(split).trimEnd())
                rest = rest.drop(split).trimStart()
            }
            add(rest)
        }
    }

    @JvmOverloads
    fun chunks(text: String, chinese: Boolean = true): List<String> {
        val clean =
            text
                .take(4000)
                .replace(Regex("```[\\s\\S]*?(```|$)|https?://\\S+|Open-Meteo[^\\n]*"), " ")
                .replace(Regex("[*_#`~|·]+"), " ")
        val spoken =
            if (chinese) {
                clean
                    .replace(Regex("(\\d{1,2}):(\\d{2})"), "$1点$2分")
                    .replace(Regex("(-?\\d+(?:\\.\\d+)?)%"), "百分之$1")
                    .replace("°C", "摄氏度")
                    .replace("～", "到")
                    .replace("km/h", "千米每小时")
                    .replace(Regex("(?<!\\d)(\\d{2})-(\\d{2})(?!\\d)"), "$1月$2日")
                    .replace(Regex("(?<!\\d)-(?=\\d)"), "零下")
                    .replace(Regex("(?<=\\d)\\.(?=\\d)"), "点")
            } else clean
        return spoken
            .split(Regex("(?<=[。！？!?；])|\\n+"))
            .flatMap { line ->
                buildList {
                    var remaining = line.trim()
                    while (remaining.length > 48) {
                        val split = remaining.take(48).indexOfLast { it in "，、：, " }
                        val end =
                            if (split >= 14) split + 1
                            else if (remaining[47].isHighSurrogate()) 47 else 48
                        add(remaining.take(end))
                        remaining = remaining.drop(end).trimStart()
                    }
                    add(remaining)
                }
            }
            .filter { line -> line.any { it.isLetterOrDigit() } }
    }
}

// The synthesizer is single-threaded. While the track plays one chunk, prepare
// exactly one more. A rendezvous limits memory even if playback stalls. The
// consumer can flush and release its track before a cancelled native call returns.
internal suspend fun synthesizeAhead(
    lines: List<String>,
    synthesize: (String) -> FloatArray,
    play: suspend (ReceiveChannel<FloatArray>) -> Unit,
) = coroutineScope {
    val frames = Channel<FloatArray>(Channel.RENDEZVOUS)
    val producer =
        launch(Dispatchers.Default) {
            try {
                for (line in lines) {
                    ensureActive()
                    val samples = synthesize(line)
                    ensureActive()
                    frames.send(samples)
                }
            } finally {
                frames.close()
            }
        }
    try {
        play(frames)
    } finally {
        producer.cancel()
        frames.cancel()
    }
}

internal class SpokenReply(private val activity: Activity) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    @Volatile private var model: OfflineTts? = null
    private var job: Job? = null
    private val audio = activity.getSystemService(AudioManager::class.java)!!
    private val attrs =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    var speakingText by mutableStateOf("")
        private set

    var speaking by mutableStateOf(false)
        private set

    var error by mutableStateOf("")
        private set

    fun stop() {
        job?.cancel()
        job = null
        speaking = false
        error = ""
    }

    fun prepare() {
        if (model != null || speaking) return
        scope.launch(Dispatchers.Default) {
            mutex.withLock {
                try {
                    engine()
                } catch (_: Exception) {
                    // The next speak call owns user-visible recovery.
                } catch (_: LinkageError) {}
            }
        }
    }

    fun release() {
        scope.cancel()
        CoroutineScope(Dispatchers.IO).launch {
            mutex.withLock {
                model?.release()
                model = null
            }
        }
    }

    private fun engine(): OfflineTts {
        model?.let {
            return it
        }
        val vits =
            OfflineTtsVitsModelConfig().apply {
                model = "melo/model.onnx"
                tokens = "melo/tokens.txt"
                lexicon = "melo/lexicon.txt"
            }
        val config =
            OfflineTtsConfig().apply {
                model =
                    OfflineTtsModelConfig().also {
                        it.vits = vits
                        it.numThreads = 2
                    }
                ruleFsts = "melo/new_heteronym.fst,melo/date.fst,melo/phone.fst,melo/number.fst"
            }
        return OfflineTts(activity.assets, config).also { model = it }
    }

    fun speak(text: String, lockScreenReply: Boolean = false, onFinished: (() -> Unit)? = null) {
        stop()
        if (
            !(activity as LifecycleOwner)
                .lifecycle
                .currentState
                .isAtLeast(Lifecycle.State.RESUMED) ||
                (!lockScreenReply &&
                    activity.getSystemService(KeyguardManager::class.java)!!.let {
                        it.isKeyguardLocked || it.isDeviceLocked
                    })
        )
            return
        val chinese = activity.resources.configuration.locales[0].language == "zh"
        val lines = SpokenText.chunks(text, chinese)
        if (lines.isEmpty()) return
        val spoken =
            if (LocalPreferences(activity).raw(Preference.STYLE) == "brief") lines.take(2)
            else lines
        val segments = SpokenText.playbackChunks(spoken, chinese)
        speakingText = spoken.joinToString(" ")
        speaking = true
        job =
            scope.launch {
                val current = coroutineContext.job
                val focus =
                    AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener { if (it < 0 && job === current) stop() }
                        .build()
                try {
                    withContext(Dispatchers.IO) {
                        mutex.withLock {
                            val tts = engine()
                            ensureActive()
                            val rate = tts.sampleRate()
                            require(rate in 8000..96000)
                            synthesizeAhead(
                                segments,
                                { line ->
                                    tts.generate(SpokenText.forSynthesis(line, chinese), 0, 1f)
                                        .samples
                                },
                            ) { frames ->
                                playAudio(frames, rate, focus)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LinkageError) {
                    if (isActive) error = activity.getString(R.string.feature_tts_unavailable)
                } catch (e: Exception) {
                    if (isActive) error = activity.getString(R.string.feature_tts_failed)
                } finally {
                    if (isActive) speaking = false
                }
                if (isActive && error.isEmpty() && job === current) onFinished?.invoke()
            }
    }

    private suspend fun playAudio(
        frames: ReceiveChannel<FloatArray>,
        rate: Int,
        focus: AudioFocusRequest,
    ) {
        val track =
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build()
                )
                .setBufferSizeInBytes(
                    maxOf(
                        rate * 2,
                        AudioTrack.getMinBufferSize(
                            rate,
                            AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_FLOAT,
                        ),
                    )
                )
                .build()
        var focusHeld = false
        try {
            var written = 0
            for (pcm in frames) {
                currentCoroutineContext().ensureActive()
                if (pcm.isEmpty()) continue
                if (!focusHeld) {
                    check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                    focusHeld = true
                    currentCoroutineContext().ensureActive()
                    track.play()
                }
                var offset = 0
                while (offset < pcm.size) {
                    currentCoroutineContext().ensureActive()
                    val n =
                        track.write(
                            pcm,
                            offset,
                            minOf(1024, pcm.size - offset),
                            AudioTrack.WRITE_BLOCKING,
                        )
                    check(n > 0)
                    offset += n
                    written += n
                }
            }
            check(written > 0)
            withTimeoutOrNull(2200) { while (track.playbackHeadPosition < written) delay(24) }
        } finally {
            runCatching {
                track.pause()
                track.flush()
            }
            try {
                track.release()
            } finally {
                if (focusHeld) audio.abandonAudioFocusRequest(focus)
            }
        }
    }
}
