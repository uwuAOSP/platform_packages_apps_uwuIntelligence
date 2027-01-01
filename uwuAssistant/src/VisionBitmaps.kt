/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.roundToInt
import kotlinx.coroutines.*

internal object VisionBitmaps {
    const val MAX_SIDE = 1920

    fun decode(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            require(w > 0 && h > 0 && w.toLong() * h <= 200_000_000)
            val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(w, h))
            decoder.setTargetSize(
                maxOf(1, (w * scale).roundToInt()),
                maxOf(1, (h * scale).roundToInt()),
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(
                android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
            )
        }

    // Paint through the actual closed path onto an opaque canvas. Outside pixels and
    // source metadata cannot survive in the preview buffer, including in the corners.
    fun select(source: Bitmap, selection: Lasso): Bitmap {
        val box = selection.bounds
        val path =
            Path().apply {
                fillType = Path.FillType.EVEN_ODD
                selection.points.forEachIndexed { index, point ->
                    if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                }
                close()
            }
        val result = Bitmap.createBitmap(box.width, box.height, Bitmap.Config.ARGB_8888)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
        Canvas(result).apply {
            drawColor(Color.WHITE)
            translate(-box.left.toFloat(), -box.top.toFloat())
            drawPath(path, paint)
        }
        return result
    }

    private fun resize(source: Bitmap, box: PixelBox, width: Int, height: Int): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(
                source,
                Rect(box.left, box.top, box.right, box.bottom),
                Rect(0, 0, width, height),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
        }
        return out
    }

    fun preview(image: Bitmap): ByteArray {
        val scale = minOf(1f, 1280f / maxOf(image.width, image.height))
        val small =
            resize(
                image,
                PixelBox(0, 0, image.width, image.height),
                maxOf(1, (image.width * scale).roundToInt()),
                maxOf(1, (image.height * scale).roundToInt()),
            )
        return try {
            ByteArrayOutputStream().use { out ->
                check(small.compress(Bitmap.CompressFormat.JPEG, 88, out))
                out.toByteArray().also { require(it.size in 1..3_000_000) }
            }
        } finally {
            small.recycle()
        }
    }

    suspend fun recognize(context: Context, image: Bitmap, screen: Boolean = false): VisionResult {
        val input =
            VisionImage(image.width, image.height) { box, w, h ->
                val scaled = resize(image, box, w, h)
                try {
                    IntArray(w * h).also { scaled.getPixels(it, 0, w, 0, 0, w, h) }
                } finally {
                    scaled.recycle()
                }
            }
        return VisionInference.recognize(input, screen) { name ->
            if (name.endsWith(".txt"))
                return@recognize ByteBuffer.wrap(context.assets.open(name).use { it.readBytes() })
            context.assets.openFd(name).use { asset ->
                FileInputStream(asset.fileDescriptor).use { stream ->
                    stream.channel.map(
                        FileChannel.MapMode.READ_ONLY,
                        asset.startOffset,
                        asset.length,
                    )
                }
            }
        }
    }

    suspend fun labels(context: Context, ids: List<Int>): String =
        withContext(Dispatchers.IO) {
            if (ids.isEmpty()) return@withContext ""
            val zh = context.resources.configuration.locales[0].language == "zh"
            val labels =
                context.assets.open("objects.tsv").bufferedReader().useLines { lines ->
                    lines
                        .filterNot { it.startsWith("#") }
                        .map { if (zh) it.substringAfter('\t') else it.substringBefore('\t') }
                        .toList()
                }
            ids.mapNotNull { labels.getOrNull(it) }.distinct().joinToString(if (zh) "、" else ", ")
        }
}
