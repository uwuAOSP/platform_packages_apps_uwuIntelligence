/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object LocalSpeech {
    private const val RATE = 16000
    private val microphone = Mutex()
    private val lock = Mutex()
    private var cached: OnlineRecognizer? = null
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var eviction: Job? = null

    private fun scheduleRelease() {
        eviction?.cancel()
        eviction =
            cleanup.launch {
                delay(60_000)
                lock.withLock {
                    cached?.release()
                    cached = null
                }
            }
    }

    private suspend fun prime(context: Context) {
        val app = context.applicationContext
        // Native model construction cannot be interrupted. Cancellation must still release
        // an active microphone immediately, even if a simultaneous warmup holds the model lock.
        cleanup
            .async {
                lock.withLock {
                    engine(app)
                    scheduleRelease()
                }
            }
            .await()
    }

    suspend fun prepare(context: Context) {
        try {
            prime(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A real recording reports any load failure through the voice dock.
        } catch (_: LinkageError) {}
    }

    private fun engine(context: Context): OnlineRecognizer {
        cached?.let {
            return it
        }
        val config =
            OnlineRecognizerConfig().apply {
                modelConfig =
                    OnlineModelConfig().apply {
                        transducer =
                            OnlineTransducerModelConfig().apply {
                                encoder = "zipformer/encoder.int8.onnx"
                                decoder = "zipformer/decoder.onnx"
                                joiner = "zipformer/joiner.int8.onnx"
                            }
                        tokens = "zipformer/tokens.txt"
                        numThreads = 3
                        modelingUnit = "cjkchar"
                    }
                decodingMethod = "modified_beam_search"
                maxActivePaths = 4
                hotwordsScore = 1.5f
                enableEndpoint = true
                endpointConfig =
                    EndpointConfig(
                        EndpointRule(false, 7f, 0f),
                        EndpointRule(true, .85f, 0f),
                        EndpointRule(false, 0f, 20f),
                    )
            }
        return OnlineRecognizer(context.assets, config).also { cached = it }
    }

    suspend fun listen(
        context: Context,
        echoGuard: Boolean = false,
        update: (Float, String) -> Unit,
    ): String =
        withContext(Dispatchers.IO) {
            microphone.withLock {
                val channel = AudioFormat.CHANNEL_IN_MONO
                val format = AudioFormat.ENCODING_PCM_16BIT
                val size = AudioRecord.getMinBufferSize(RATE, channel, format)
                check(size > 0)
                // Buffer the beginning of the utterance while ONNX initializes on cold start.
                val recorder =
                    AudioRecord(
                        if (echoGuard) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                        else MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        RATE,
                        channel,
                        format,
                        maxOf(size * 2, RATE * 2 * 10),
                    )
                var echo: android.media.audiofx.AcousticEchoCanceler? = null
                try {
                    ensureActive()
                    if (echoGuard) {
                        echo =
                            android.media.audiofx.AcousticEchoCanceler.create(
                                recorder.audioSessionId
                            ) ?: return@withLock ""
                        echo.enabled = true
                        if (!echo.enabled) return@withLock ""
                    }
                    recorder.startRecording()
                    check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    withContext(Dispatchers.Main) { update(0f, "") }
                    prime(context)
                    ensureActive()
                    lock.withLock decode@{
                        eviction?.cancel()
                        val recognizer = checkNotNull(cached)
                        val stream =
                            recognizer.createStream(
                                "时钟/切到/计算器/加上/减去/除以/计时器/显示设置/声音设置/媒体音量/音量/百分之/本机偏好/默认城市/常用应用/记住/忘记/日程/会议/提醒我/天气/降水概率/降雨/气温/改成/改为/取消/暂停/修改/第一步/第二步/第三步/第四步/第五步/继续执行/消息/短信/搜索/闹钟/倒计时/蓝牙/手电/今天/明天/后天/换成/打开/启动/关闭/设置/当前/通知/继续/停止/调到/早上/上午/下午/晚上/换个城市/把媒体音量/修改时间/微信/网易云音乐/文件传输助手"
                            )
                        try {
                            val samples = ShortArray(1280)
                            val data = FloatArray(samples.size)
                            var total = 0
                            var voiced = 0
                            while (total < RATE * 20) {
                                ensureActive()
                                val n = recorder.read(samples, 0, samples.size)
                                check(n > 0)
                                total += n
                                var power = 0.0
                                for (i in 0 until n) {
                                    data[i] = samples[i] / 32768f
                                    power += data[i] * data[i]
                                }
                                stream.acceptWaveform(
                                    if (n == data.size) data else data.copyOf(n),
                                    RATE,
                                )
                                while (recognizer.isReady(stream)) {
                                    ensureActive()
                                    recognizer.decode(stream)
                                }
                                val partial = recognizer.getResult(stream).text.trim()
                                val level =
                                    (kotlin.math.sqrt(power / n) * 10).toFloat().coerceIn(0f, 1f)
                                if (level > .012f) voiced += n
                                val active = voiced >= RATE / 10
                                withContext(Dispatchers.Main) {
                                    update(level, if (active) partial else "")
                                }
                                if (recognizer.isEndpoint(stream))
                                    return@decode if (active) partial else ""
                            }
                            stream.acceptWaveform(FloatArray(RATE / 2), RATE)
                            stream.inputFinished()
                            while (recognizer.isReady(stream)) {
                                ensureActive()
                                recognizer.decode(stream)
                            }
                            if (voiced >= RATE / 10) recognizer.getResult(stream).text.trim()
                            else ""
                        } finally {
                            stream.release()
                            scheduleRelease()
                        }
                    }
                } finally {
                    echo?.release()
                    recorder.release()
                }
            }
        }
}
