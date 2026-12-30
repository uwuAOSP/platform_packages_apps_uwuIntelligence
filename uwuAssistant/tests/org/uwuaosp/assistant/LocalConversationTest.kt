/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

object LocalConversationTest {
    @JvmStatic
    fun main(args: Array<String>) {
        TestStrings.use(Locale.CHINA)
        var count = 0
        fun checkThat(test: Boolean) {
            check(test) { "Conversation policy case $count" }
            count++
        }
        val released = mutableListOf<Any>()
        val platform = RecognitionSession<Any> { released.add(it) }
        val first = Any()
        val next = Any()
        platform.begin(first)
        platform.stop()
        platform.begin(next)
        checkThat(!platform.finish(first))
        checkThat(!platform.owns(first) && platform.owns(next))
        checkThat(platform.finish(next))
        checkThat(!platform.finish(next))
        platform.stop()
        checkThat(released == listOf(first, next))
        platform.begin(first)
        platform.begin(next)
        checkThat(!platform.owns(first) && platform.owns(next))
        platform.stop()
        checkThat(released == listOf(first, next, first, next))
        checkThat(SpokenText.stopsPlayback("停止播报！"))
        checkThat(SpokenText.stopsPlayback("Stop reading."))
        checkThat(!SpokenText.stopsPlayback("停止播报然后打开设置"))
        for (prompt in
            listOf("今天星期几", "现在几点？", "What time is it?", "What's the date?", "你能做什么", "help")) {
            val reply =
                AssistantRouter.route(
                    prompt,
                    null,
                    true,
                    "上海",
                    { error("sent a built-in query to provider") },
                    { throw it },
                )
            checkThat(reply is Reply.Chat && reply.text.isNotBlank())
        }
        val expression = Actions.local("打开计算器算二十七加十五")?.spec?.screen
        checkThat(expression?.value == "27+15" && expression.expected == "42")
        checkThat(Actions.local("用计算器算十八乘三")?.spec?.screen?.expected == "54")
        val city = MemoryRequest.Set(Preference.CITY, "杭州")
        checkThat(MemoryRequest.parse("记住我的默认城市是杭州") == city)
        checkThat(MemoryRequest.parse("记住我的常用应用是计算器") == MemoryRequest.Set(Preference.APP, "计算器"))
        checkThat(
            MemoryRequest.parse("记住我的常用音量是40%") == MemoryRequest.Set(Preference.VOLUME, "40%")
        )
        checkThat(MemoryRequest.parse("记住我的密码是12345") == MemoryRequest.Unsupported)
        checkThat(MemoryRequest.parse("今天杭州天气怎么样") == null)
        checkThat(MemoryRequest.parse("忘记我的常用音量") == MemoryRequest.Forget(Preference.VOLUME))
        checkThat(MemoryRequest.parse("打开我的常用应用") == MemoryRequest.Use(Preference.APP))
        checkThat(MemoryRequest.parse("清除所有偏好") == MemoryRequest.Clear)
        checkThat(MemoryRequest.parse("你记住了什么") == MemoryRequest.ListSaved)
        checkThat(
            MemoryRequest.parse("Remember my default city is London") ==
                MemoryRequest.Set(Preference.CITY, "London")
        )
        checkThat(
            MemoryRequest.parse("Use short spoken answers") ==
                MemoryRequest.Set(Preference.STYLE, "brief")
        )
        checkThat(
            MemoryRequest.parse("forget my favorite app") == MemoryRequest.Forget(Preference.APP)
        )
        checkThat(SpokenText.forSynthesis("已暂停  ", true) == "已暂停。")
        checkThat(SpokenText.forSynthesis("好的！", true) == "好的！")
        checkThat(SpokenText.forSynthesis("今天，", true) == "今天，")
        checkThat(SpokenText.forSynthesis("Done", false) == "Done.")
        checkThat(SpokenText.forSynthesis("Next?", false) == "Next?")
        checkThat(SpokenText.forSynthesis("", false).isEmpty())
        val forecast = "杭州最高温更高，为十一点四摄氏度，上海为十点八摄氏度。"
        val parts = SpokenText.playbackChunks(listOf(forecast), true)
        checkThat(parts.first() == "杭州最高温更高，为十一点四摄氏度，")
        checkThat(parts.joinToString("") == forecast)
        val time = "The next train leaves at 12:30 with 12,345 passengers."
        val english = SpokenText.playbackChunks(listOf(time), false)
        checkThat(english.size > 1 && english.joinToString(" ") == time)
        checkThat(english.any { "12:30" in it } && english.any { "12,345" in it })
        val noPause = "这是一段没有自然停顿且包含数字1234和表情🎤的内容"
        checkThat(SpokenText.playbackChunks(listOf(noPause), true) == listOf(noPause))
        checkThat(SpokenText.playbackChunks(listOf("短句。", "两段。"), true) == listOf("短句。", "两段。"))
        runBlocking {
            withTimeout(5000L) {
                val started = CompletableDeferred<Unit>()
                val calls = AtomicInteger()
                val segments = listOf("1", "2", "3")
                synthesizeAhead(
                    segments,
                    {
                        if (calls.incrementAndGet() == 2) started.complete(Unit)
                        floatArrayOf(it.toFloat())
                    },
                ) { frames ->
                    checkThat(frames.receive().single() == 1f)
                    started.await()
                    checkThat(calls.get() == 2)
                    checkThat(frames.receive().single() == 2f)
                    checkThat(frames.receive().single() == 3f)
                    checkThat(frames.receiveCatching().isClosed)
                }
                val countBeforeStop = AtomicInteger()
                synthesizeAhead(
                    segments,
                    {
                        countBeforeStop.incrementAndGet()
                        floatArrayOf(it.toFloat())
                    },
                ) { frames ->
                    checkThat(frames.receive().single() == 1f)
                }
                checkThat(countBeforeStop.get() in 1..2)
                val failure =
                    runCatching {
                            synthesizeAhead(segments, { error("generation failed") }) { frames ->
                                for (pcm in frames) error("unexpected frame")
                            }
                        }
                        .exceptionOrNull()
                checkThat(failure?.message == "generation failed")
            }
        }
        checkThat(!SpokenText.interruption("今日晴", "杭州今日晴，建议出门"))
        checkThat(!SpokenText.interruption("晴", "杭州今日晴，建议出门"))
        checkThat(!SpokenText.interruption("今天天汽很好", "今天天气很好，适合外出。"))
        checkThat(!SpokenText.interruption("Today", "Here is the forecast for today"))
        checkThat(SpokenText.interruption("停止播报", "杭州今日晴，建议出门"))
        checkThat(SpokenText.interruption("后天呢", "杭州今日晴，建议出门"))
        checkThat(SpokenText.interruption("换成北京", "杭州明天有雨"))
        println("$count local memory and interruption checks passed")
    }
}
