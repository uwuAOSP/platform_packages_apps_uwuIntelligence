/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.nio.ByteBuffer
import kotlin.math.*

internal class ScreenPixels(
    input: ByteBuffer,
    private val width: Int,
    private val height: Int,
    private val stride: Int,
) {
    private val source = input.slice()
    private val row = width * 4

    init {
        require(width > 0 && height > 0 && stride >= width * 4L)
        // The last row may end immediately after its visible pixels.
        require(source.remaining() >= (height - 1L) * stride + row)
    }

    // The compositor can send black buffers before the mirrored layers are attached.
    // Ignore edge bars and row padding. A few visible pixels are enough for dark UIs.
    fun hasContent(): Boolean {
        val marginX = width / 20
        val marginY = height / 16
        val dx = max(1, width / 144)
        val dy = max(1, height / 192)
        var visible = 0
        for (y in marginY until height - marginY step dy) {
            for (x in marginX until width - marginX step dx) {
                val i = y * stride + x * 4
                if (source[i + 3].toInt() == 0) continue
                val color = source[i].toInt() or source[i + 1].toInt() or source[i + 2].toInt()
                if (color and 0xf8 != 0 && ++visible >= 4) return true
            }
        }
        return false
    }

    fun packed(): ByteBuffer {
        val pixels = source.duplicate()
        if (stride == row) return pixels
        val result = ByteBuffer.allocateDirect(row * height)
        repeat(height) { y ->
            pixels.limit(y * stride + row)
            pixels.position(y * stride)
            result.put(pixels)
        }
        result.flip()
        return result
    }
}

internal data class PixelPoint(val x: Float, val y: Float)

internal data class PixelBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width
        get() = right - left

    val height
        get() = bottom - top
}

// Points are always stored in source-image coordinates. The preview can change size
// independently, including when the result sheet or a keyboard becomes visible.
internal class ImageFit(val width: Int, val height: Int, viewWidth: Int, viewHeight: Int) {
    private val scale = min(viewWidth.toFloat() / width, viewHeight.toFloat() / height)
    private val left = (viewWidth - width * scale) / 2
    private val top = (viewHeight - height * scale) / 2

    fun source(x: Float, y: Float) =
        PixelPoint(
            ((x - left) / scale).coerceIn(0f, width.toFloat()),
            ((y - top) / scale).coerceIn(0f, height.toFloat()),
        )

    fun display(point: PixelPoint) = PixelPoint(left + point.x * scale, top + point.y * scale)
}

internal data class Lasso(val points: List<PixelPoint>, val bounds: PixelBox) {
    companion object {
        fun from(points: List<PixelPoint>, width: Int, height: Int): Lasso? {
            if (points.size !in 3..4096) return null
            var previous = points.last()
            var area = 0.0
            var left = width
            var top = height
            var right = 0
            var bottom = 0
            for (p in points) {
                if (p.x !in 0f..width.toFloat() || p.y !in 0f..height.toFloat()) return null
                area += previous.x.toDouble() * p.y - previous.y.toDouble() * p.x
                left = min(left, p.x.toInt())
                top = min(top, p.y.toInt())
                right = max(right, ceil(p.x).toInt())
                bottom = max(bottom, ceil(p.y).toInt())
                previous = p
            }
            if (right - left < 12 || bottom - top < 12 || abs(area) < 200) return null
            return Lasso(points.toList(), PixelBox(left, top, right, bottom))
        }
    }
}

internal object TextRegions {
    // PP-OCR produces a probability map of the interiors of text lines. Group connected
    // pixels, undo the detector's inset and map the padded boxes to the original image.
    fun detect(scores: FloatArray, w: Int, h: Int, width: Int, height: Int): List<PixelBox> {
        require(w in 1..1024 && h in 1..1024 && scores.size == w * h)
        val seen = BooleanArray(scores.size)
        val queue = IntArray(scores.size)
        val boxes = ArrayList<PixelBox>()
        for (i in scores.indices) {
            if (scores[i] < .30f || seen[i]) continue
            var left = w
            var right = 0
            var top = h
            var bottom = 0
            var sum = 0f
            var start = 0
            var size = 1
            queue[0] = i
            seen[i] = true
            while (start < size) {
                val index = queue[start++]
                val x = index % w
                val y = index / w
                left = min(left, x)
                right = max(right, x + 1)
                top = min(top, y)
                bottom = max(bottom, y + 1)
                sum += scores[index]
                for (ny in max(0, y - 1)..min(h - 1, y + 1)) {
                    for (nx in max(0, x - 1)..min(w - 1, x + 1)) {
                        val next = ny * w + nx
                        if (seen[next] || scores[next] < .30f) continue
                        seen[next] = true
                        queue[size++] = next
                    }
                }
            }
            val dx = right - left
            val dy = bottom - top
            if (dx < 3 || dy < 3 || size < 18 || sum / size < .55f) continue
            val border = max(2, (.78f * dx * dy / (dx + dy)).roundToInt())
            val box =
                PixelBox(
                    max(0, left - border) * width / w,
                    max(0, top - border) * height / h,
                    min(w, right + border) * width / w,
                    min(h, bottom + border) * height / h,
                )
            if (box.width >= 4 && box.height >= 4) boxes.add(box)
            if (boxes.size == 128) break
        }
        // Order by row, then by horizontal position within each row.
        val sorted = boxes.sortedBy { it.top }
        val ordered = ArrayList<PixelBox>()
        var first = 0
        while (first < sorted.size) {
            val row = sorted[first]
            var end = first + 1
            while (end < sorted.size && sorted[end].top < row.top + row.height / 2) end++
            ordered.addAll(sorted.subList(first, end).sortedBy { it.left })
            first = end
        }
        return ordered
    }
}
