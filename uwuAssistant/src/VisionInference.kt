/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class VisionImage(
    val width: Int,
    val height: Int,
    val pixels: (PixelBox, Int, Int) -> IntArray,
) {
    val whole = PixelBox(0, 0, width, height)
}

internal data class VisionResult(
    val objects: List<Int>,
    val text: String,
    val truncated: Boolean,
    val failed: Boolean,
)

// Bound peak memory even if two activities overlap. Each session is released before
// constructing the next. In particular the text detector and recognizer never coexist.
internal object VisionInference {
    private const val MAX_LINES = 24
    private val lock = Mutex()
    private val env by lazy { OrtEnvironment.getEnvironment() }

    // A classifier trained on object photos has no useful class for a row of UI text.
    // Skip loading it for text selections and multi-line documents.
    internal fun shouldClassify(screen: Boolean, lines: List<String>) =
        lines.isEmpty() || (!screen && lines.size == 1 && lines.single().length < 16)

    suspend fun recognize(
        image: VisionImage,
        screen: Boolean = false,
        load: (String) -> ByteBuffer,
    ): VisionResult =
        withContext(Dispatchers.Default) {
            lock.withLock {
                var failed = false
                suspend fun <T> attempt(fallback: T, work: suspend () -> T): T =
                    try {
                        ensureActive()
                        work()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        failed = true
                        fallback
                    } catch (_: LinkageError) {
                        failed = true
                        fallback
                    }

                val boxes =
                    attempt(emptyList<PixelBox>()) {
                        session(load("text-det.onnx")).use { detect(image, it) }
                    }
                val lines = ArrayList<String>()
                if (boxes.isNotEmpty()) {
                    attempt(Unit) {
                        session(load("text-rec.onnx")).use { reader ->
                            // The model vocabulary contains a supplementary CJK character.
                            // Loading it through JNI's modified UTF-8 metadata loses an entry.
                            val dictionary =
                                Charsets.UTF_8.decode(load("text-alphabet.txt"))
                                    .toString()
                                    .lineSequence()
                                    .drop(2)
                                    .filter { it.isNotEmpty() }
                                    .toList() + " "
                            check(dictionary.size == 6624)
                            for (box in boxes.take(MAX_LINES)) {
                                ensureActive()
                                val width =
                                    (box.width * 48f / box.height).roundToInt().coerceIn(8, 960)
                                val padded = max(320, (width + 7) / 8 * 8)
                                val data = input(image.pixels(box, width, 48), width, 48, padded)
                                val output = predict(reader, data, padded, 48)
                                decodeLine(output, dictionary)?.let(lines::add)
                            }
                        }
                    }
                }
                val objects =
                    if (shouldClassify(screen, lines)) {
                        attempt(emptyList<Int>()) {
                            session(load("mobilenetv2.onnx")).use { classify(image, it) }
                        }
                    } else emptyList()
                VisionResult(objects, lines.joinToString("\n"), boxes.size > MAX_LINES, failed)
            }
        }

    private fun session(model: ByteBuffer): OrtSession =
        OrtSession.SessionOptions().use { options ->
            options.setInterOpNumThreads(1)
            options.setIntraOpNumThreads(2)
            env.createSession(model, options)
        }

    private fun predict(session: OrtSession, data: FloatArray, w: Int, h: Int): FloatArray {
        val shape = longArrayOf(1, 3, h.toLong(), w.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { input ->
            session.run(mapOf(session.inputNames.single() to input)).use { result ->
                val buffer = (result[0] as OnnxTensor).floatBuffer
                return FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
    }

    private fun classify(image: VisionImage, session: OrtSession): List<Int> {
        val size = 224
        val pixels = image.pixels(image.whole, size, size)
        val plane = size * size
        val data = FloatArray(plane * 3)
        for (i in pixels.indices) {
            val rgb = pixels[i]
            data[i] = (((rgb shr 16) and 255) / 255f - .485f) / .229f
            data[i + plane] = (((rgb shr 8) and 255) / 255f - .456f) / .224f
            data[i + 2 * plane] = ((rgb and 255) / 255f - .406f) / .225f
        }
        return candidates(predict(session, data, size, size))
    }

    internal fun candidates(logits: FloatArray): List<Int> {
        require(logits.size == 1000 && logits.all(Float::isFinite))
        val peak = logits.max()
        val sum = logits.sumOf { exp((it - peak).toDouble()) }
        if (1 / sum < .16) return emptyList()
        return logits.indices
            .sortedByDescending { logits[it] }
            .take(3)
            .filter { exp((logits[it] - peak).toDouble()) / sum >= .08 }
    }

    private fun detect(image: VisionImage, session: OrtSession): List<PixelBox> {
        val scale = min(2f, 960f / max(image.width, image.height))
        fun side(n: Int) = max(1, (n * scale / 32).roundToInt()) * 32
        val w = side(image.width)
        val h = side(image.height)
        val data = input(image.pixels(image.whole, w, h), w, h)
        val output = predict(session, data, w, h)
        return TextRegions.detect(output, w, h, image.width, image.height)
    }

    // Both PP-OCRv4 networks consume BGR channels in [-1, 1]. The recognizer pads
    // narrow lines on the right with zeros after normalization.
    private fun input(pixels: IntArray, w: Int, h: Int, stride: Int = w): FloatArray {
        val plane = stride * h
        val data = FloatArray(plane * 3)
        for (i in pixels.indices) {
            val p = pixels[i]
            val j = if (stride == w) i else i / w * stride + i % w
            data[j] = (p and 255) / 127.5f - 1f
            data[j + plane] = ((p shr 8) and 255) / 127.5f - 1f
            data[j + 2 * plane] = ((p shr 16) and 255) / 127.5f - 1f
        }
        return data
    }

    internal fun decodeLine(output: FloatArray, alphabet: List<String>): String? {
        val size = alphabet.size + 1
        require(output.size % size == 0)
        val line = StringBuilder()
        var previous = 0
        var score = 0f
        var count = 0
        for (base in output.indices step size) {
            var best = 0
            for (c in 1 until size) {
                if (output[base + c] > output[base + best]) best = c
            }
            if (best != 0 && best != previous) {
                line.append(alphabet[best - 1])
                score += output[base + best]
                count++
            }
            previous = best
        }
        if (count == 0 || score / count < (if (count == 1) .86f else .65f)) return null
        return line.toString().trim().takeIf(String::isNotEmpty)
    }
}
