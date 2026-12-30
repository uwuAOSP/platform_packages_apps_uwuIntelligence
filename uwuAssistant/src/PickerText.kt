/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.*

internal data class PickerBox(val x: Int, val y: Int, val w: Int, val h: Int) {
    val cx
        get() = x + w / 2

    val cy
        get() = y + h / 2
}

// Compare ink, independent of theme. Only compare a whole word, never a substring.
internal class Ink(private val pixels: IntArray, val width: Int, val height: Int) {
    private fun light(x: Int, y: Int): Int {
        val rgb = pixels[y * width + x]
        return ((rgb shr 16 and 255) * 3 + (rgb shr 8 and 255) * 6 + (rgb and 255)) / 10
    }

    private fun runs(start: Int, end: Int, gap: Int, test: (Int) -> Boolean): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var first = -1
        var last = -1
        for (i in start until end) {
            if (!test(i)) continue
            if (first >= 0 && i - last > gap + 1) {
                ranges.add(first..last)
                first = -1
            }
            if (first < 0) first = i
            last = i
        }
        if (first >= 0) ranges.add(first..last)
        return ranges
    }

    fun words(left: Int, top: Int, right: Int, bottom: Int, dp: Float): List<PickerBox> {
        val lines =
            runs(top, bottom, max(1, dp.roundToInt())) { y ->
                var changes = 0
                for (x in left + 2 until right) {
                    if (abs(light(x, y) - light(x - 2, y)) >= 30 && ++changes >= 5) break
                }
                changes >= 5
            }
        val boxes = mutableListOf<PickerBox>()
        for (line in lines) {
            if (line.count() !in (7 * dp).toInt()..(28 * dp).toInt()) continue
            val mid = (line.first + line.last) / 2
            val bg = (line.first..line.last).map { light(left, it) }.sorted()[line.count() / 2]
            fun ink(x: Int, y: Int) = abs(light(x, y) - bg) > 32
            for (word in
                runs(left, right, (dp * 4).roundToInt()) { x -> line.any { ink(x, it) } }) {
                if (word.count() < dp * 5) continue
                val a = max(top, line.first - dp.toInt() * 2)
                val b = min(bottom - 1, line.last + dp.toInt() * 2)
                val first = (a..b).firstOrNull { y -> word.any { ink(it, y) } } ?: continue
                val last = (b downTo first).first { y -> word.any { ink(it, y) } }
                if (first <= mid && last >= mid)
                    boxes += PickerBox(word.first, first, word.count(), last - first + 1)
            }
        }
        return boxes
    }

    fun similarity(box: PickerBox, template: Ink, ref: PickerBox, parts: Int = 1): Double {
        if (abs(box.w * ref.h.toDouble() / (box.h * ref.w) - 1) > .13) return 0.0
        if (
            box.x < 1 ||
                box.y < 1 ||
                box.x + box.w >= width ||
                box.y + box.h >= height ||
                parts !in 1..box.w
        )
            return 0.0
        val bg = light(box.x - 1, box.cy)
        var best = 0.0
        for (dx in -1..1) for (dy in -1..1) {
            var worst = 1.0
            for (part in 0 until parts) {
                var cross = 0.0
                var a2 = 0.0
                var b2 = 0.0
                for (j in 0 until box.h step 2) {
                    val y = ref.y + ((j + .5) * ref.h / box.h).toInt()
                    for (i in (part * box.w / parts) until ((part + 1) * box.w / parts) step 2) {
                        val x = ref.x + ((i + .5) * ref.w / box.w).toInt()
                        val a = abs(light(box.x + i + dx, box.y + j + dy) - bg)
                        val b = template.light(x, y)
                        cross += a * b
                        a2 += a * a
                        b2 += b * b
                    }
                }
                worst = min(worst, if (a2 * b2 > 0) cross / sqrt(a2 * b2) else 0.0)
            }
            best = max(best, worst)
        }
        return best
    }
}

internal class PickerText(bitmap: Bitmap, private val dp: Float) {
    private val width = bitmap.width
    private val height = bitmap.height

    private fun read(b: Bitmap) =
        Ink(
            IntArray(b.width * b.height).also {
                b.getPixels(it, 0, b.width, 0, 0, b.width, b.height)
            },
            b.width,
            b.height,
        )

    private val frame = read(bitmap)

    private fun score(box: PickerBox, text: String, parts: Int = 1): Double {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1 }
        var best = 0.0
        for (bold in listOf(false, true)) {
            paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            paint.textSize = 40f
            val size = (40 * box.w / paint.measureText(text)).roundToInt()
            if (size !in (9 * dp).toInt()..(26 * dp).toInt()) continue
            for (px in size - 1..size + 2) {
                paint.textSize = px.toFloat()
                val image =
                    Bitmap.createBitmap(
                        ceil(paint.measureText(text)).toInt() + 20,
                        px * 2,
                        Bitmap.Config.ARGB_8888,
                    )
                val template =
                    try {
                        Canvas(image).drawText(text, 10f, px * 1.4f, paint)
                        read(image)
                    } finally {
                        image.recycle()
                    }
                val ref =
                    template.words(1, 1, template.width - 1, template.height - 1, dp).singleOrNull()
                        ?: continue
                best = max(best, frame.similarity(box, template, ref, parts))
            }
        }
        return best
    }

    fun search(): PickerBox? {
        val boxes =
            frame.words(
                width / 4,
                (32 * dp).toInt(),
                width * 3 / 4,
                min(height - 1, (157 * dp).toInt()),
                dp,
            )
        val title =
            boxes.singleOrNull {
                abs(it.cx - width / 2) < dp * 8 && it.w in (65 * dp).toInt()..(155 * dp).toInt()
            }
        val hint =
            boxes.singleOrNull {
                it.cx in width / 2..(width / 2 + dp * 28).toInt() &&
                    it.w in (21 * dp).toInt()..(47 * dp).toInt()
            }
        val a = title?.let { score(it, "选择一个聊天") } ?: 0.0
        val b = hint?.let { score(it, "搜索") } ?: 0.0
        return hint?.takeIf {
            title != null && (it.cy - title.cy) / dp in 30f..80f && a > .89 && b > .89
        }
    }

    fun result(query: String, bottom: Int): PickerBox? {
        val end = min(height - 1, bottom)
        if (end < 320 * dp) return null
        val boxes =
            frame.words((62 * dp).toInt(), (98 * dp).toInt(), width - (10 * dp).toInt(), end, dp)
        val match =
            boxes.singleOrNull()?.takeIf {
                it.x / dp in 65f..95f &&
                    it.cy / dp in 119f..285f &&
                    it.h / dp in 12f..23f &&
                    it.x + it.w < width - 12 * dp
            }
        val confidence = match?.let { score(it, query) } ?: 0.0
        if (match == null || confidence < .925) return null
        val letters = score(match, query, query.length)
        if (letters < .90) return null
        val labels =
            frame.words(
                (6 * dp).toInt(),
                (90 * dp).toInt(),
                width / 2,
                match.y - (6 * dp).toInt(),
                dp,
            )
        val label = labels.singleOrNull()?.takeIf { it.x / dp in 8f..28f && it.w / dp in 28f..65f }
        val header = label?.let { score(it, "联系人") } ?: 0.0
        return match.takeIf { header > .86 }
    }
}
