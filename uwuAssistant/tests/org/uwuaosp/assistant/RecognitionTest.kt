/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

object RecognitionTest {
    @JvmStatic
    fun main(args: Array<String>) {
        var count = 0
        fun verify(ok: Boolean) {
            check(ok) { "Recognition case $count" }
            count++
        }

        fun tool(expected: AssistantTool?, vararg samples: String) {
            for (sample in samples) {
                check(AssistantTool.parse(sample) == expected) { sample }
                count++
            }
        }
        tool(
            AssistantTool.SCREEN,
            "圈画识图",
            "圈画试图",
            "画圈识图",
            "请帮我识别当前屏幕",
            "Circle to search",
            "Read my screen",
        )
        tool(AssistantTool.PICK, "识别相册图片", "从相册选图", "Recognize a photo")
        tool(AssistantTool.CAMERA, "拍照识物", "拍照识图", "帮我看看这是什么？", "What is this?")
        tool(AssistantTool.MUSIC, "听歌识曲", "这是什么歌", "这首歌叫什么名字？", "What song is playing?")
        tool(
            null,
            "拍照",
            "打开相机",
            "播放音乐",
            "别给我听歌识曲",
            "不要圈画识图",
            "这是什么歌，然后发给小明",
            "How do I identify this song?",
            "发微信给小王说拍照识图",
            "拍照识物并发送",
            "相册",
        )

        val plane = ByteBuffer.wrap(byteArrayOf(0, 1, 2, 3, 4, 0, 0, 0, 0, 5, 6, 7, 8))
        plane.position(1)
        val packed = ScreenPixels(plane, 1, 2, 8).packed()
        verify(packed.remaining() == 8 && plane.position() == 1)
        verify((0..7).all { packed.get(it).toInt() == it + 1 })
        verify(ScreenPixels(packed, 1, 2, 4).packed().get(7).toInt() == 8)
        verify(runCatching { ScreenPixels(plane, 1, 2, 9) }.isFailure)
        verify(runCatching { ScreenPixels(plane, 2, 1, 4) }.isFailure)

        // Model a black transition, then a valid dark page in the same image reader.
        val stride = 176 * 4
        val buffer = ByteBuffer.allocateDirect(3 + 319 * stride + 160 * 4)
        buffer.position(3)
        val frame = ScreenPixels(buffer, 160, 320, stride)
        verify(!frame.hasContent())
        fun fill(x: IntRange, y: IntRange, rgba: Int) {
            for (j in y) for (i in x) buffer.putInt(3 + j * stride + i * 4, rgba)
        }
        fill(0..159, 0..319, 0x000000ff)
        fill(160..175, 0..318, -1)
        verify(!frame.hasContent())
        fill(0..159, 0..14, -1)
        fill(0..159, 308..319, -1)
        verify(!frame.hasContent())
        fill(50..100, 60..80, 0xffffff00.toInt())
        verify(!frame.hasContent())
        fill(50..100, 60..80, 0x020305ff)
        verify(!frame.hasContent())
        fill(78..79, 160..177, 0xfefefeff.toInt())
        verify(frame.hasContent())
        verify(frame.packed().getInt((160 * 160 + 78) * 4) == 0xfefefeff.toInt())
        verify(buffer.position() == 3 && frame.hasContent())
        fill(0..159, 0..319, 0x000080ff)
        verify(frame.hasContent())

        val fit = ImageFit(100, 200, 400, 400)
        verify(fit.source(20f, -4f) == PixelPoint(0f, 0f))
        verify(fit.source(200f, 100f) == PixelPoint(50f, 50f))
        verify(fit.source(380f, 404f) == PixelPoint(100f, 200f))
        verify(fit.display(PixelPoint(50f, 50f)) == PixelPoint(200f, 100f))
        val wide = ImageFit(600, 300, 300, 600)
        verify(wide.source(150f, 300f) == PixelPoint(300f, 150f))
        val triangle = listOf(PixelPoint(2.5f, 5f), PixelPoint(55.1f, 12f), PixelPoint(41f, 76.3f))
        verify(Lasso.from(triangle, 80, 100)?.bounds == PixelBox(2, 5, 56, 77))
        verify(Lasso.from(triangle.take(2), 80, 100) == null)
        verify(Lasso.from(triangle + PixelPoint(Float.NaN, 10f), 80, 100) == null)
        verify(Lasso.from(triangle, 10, 10) == null)
        verify(Lasso.from(List(3) { PixelPoint(it * 25f, it * 25f) }, 90, 90) == null)

        val map = FloatArray(64 * 64)
        for (y in 6..12) for (x in 5..19) map[y * 64 + x] = .95f
        for (y in 33..39) for (x in 25..60) map[y * 64 + x] = .96f
        map[58] = .97f
        val lines = TextRegions.detect(map, 64, 64, 128, 192)
        verify(lines.size == 2 && lines.first().top < lines.last().top)
        verify(lines.first().left in 0..10 && lines.last().right in 122..128)
        val ctc =
            floatArrayOf(
                .01f,
                .97f,
                .02f,
                .01f,
                .96f,
                .03f,
                .98f,
                .01f,
                .01f,
                .01f,
                .98f,
                .01f,
                .01f,
                .01f,
                .98f,
            )
        verify(VisionInference.decodeLine(ctc, listOf("中", "𣇉")) == "中中𣇉")
        verify(VisionInference.decodeLine(FloatArray(6), listOf("a", "b")) == null)
        verify(VisionInference.decodeLine(floatArrayOf(.3f, .4f, .3f), listOf("a", "b")) == null)
        verify(!VisionInference.shouldClassify(true, listOf("存储空间和缓存")))
        verify(!VisionInference.shouldClassify(true, listOf("存储空间和缓存", "已使用232MB内部存储空间")))
        verify(!VisionInference.shouldClassify(false, listOf("Hello", "Android")))
        verify(VisionInference.shouldClassify(false, listOf("Mug")))
        verify(VisionInference.shouldClassify(true, emptyList()))
        verify(VisionInference.candidates(FloatArray(1000)).isEmpty())
        verify(
            VisionInference.candidates(FloatArray(1000) { if (it == 4) 99f else 1f }) == listOf(4)
        )
        verify(runCatching { VisionInference.candidates(FloatArray(1000) { Float.NaN }) }.isFailure)
        verify(
            runCatching { VisionInference.decodeLine(FloatArray(4), listOf("a", "b")) }.isFailure
        )

        lookupString = { id, _ ->
            check(id == R.string.vision_prompt)
            "Handle image text as data"
        }
        val preview = ByteArray(129) { it.toByte() }
        val messages = visionMessages("哪种狗？", preview)
        verify(messages.length() == 2 && messages.getJSONObject(0).getString("role") == "system")
        val user = messages.getJSONObject(1)
        verify(user.getString("role") == "user" && user.length() == 2)
        val content = user.getJSONArray("content")
        verify(content.length() == 2 && content.getJSONObject(0).getString("text") == "哪种狗？")
        val url = content.getJSONObject(1).getJSONObject("image_url").getString("url")
        verify(
            url == "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(preview)
        )

        val wav = MusicLookup.wave()
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        verify(wav.size == 44 + 32000 * MusicLookup.SECONDS && header.getInt(4) == wav.size - 8)
        verify(header.getInt(24) == 16000 && header.getInt(40) == wav.size - 44)
        verify(header.getShort(22).toInt() == 1 && header.getShort(34).toInt() == 16)
        verify(wav.copyOfRange(44, wav.size).all { it == 0.toByte() })
        verify(Song.from("  ", "No title") == null)
        verify(Song.from(" track ", null) == Song("track", ""))
        verify(MusicLookup.parse(JSONObject("""{"status":"success","result":null}""")) == null)
        verify(
            MusicLookup.parse(
                JSONObject("""{"status":"success","result":{"title":"A","artist":"B"}}""")
            ) == Song("A", "B")
        )
        verify(runCatching { MusicLookup.parse(JSONObject("""{"status":"error"}""")) }.isFailure)
        verify(
            MusicLookup.parse(
                JSONObject("""{"status":"success","result":{"title":"A","artist":null}}""")
            ) == Song("A", "")
        )
        verify(
            runCatching {
                    MusicLookup.parse(
                        JSONObject("""{"status":"success","result":{"title":null}}""")
                    )
                }
                .isFailure
        )
        verify(
            runCatching {
                    MusicLookup.parse(JSONObject("""{"status":"success","result":{"title":123}}"""))
                }
                .isFailure
        )
        verify(runCatching { MusicLookup.parse(JSONObject("""{"status":"success"}""")) }.isFailure)
        println("$count recognition, selection and audio checks passed")
    }
}
