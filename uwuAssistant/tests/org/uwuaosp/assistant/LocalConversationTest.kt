/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.util.Locale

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
            MemoryRequest.parse("forget my favorite app") == MemoryRequest.Forget(Preference.APP)
        )
        println("$count local memory and speech lifecycle checks passed")
    }
}
