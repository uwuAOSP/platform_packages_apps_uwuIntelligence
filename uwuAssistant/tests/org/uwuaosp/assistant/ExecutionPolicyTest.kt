/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.util.Locale

object ExecutionPolicyTest {
    @JvmStatic
    fun main(args: Array<String>) {
        TestStrings.use(Locale.ENGLISH)
        var checks = 0
        fun verify(ok: Boolean) {
            check(ok) { "Execution policy case $checks" }
            checks++
        }
        for (access in Capability.entries) {
            val granted = ActionGrant(access, "android", 11, 1000)
            verify((ActionGrant.parse(granted.key) == granted) == access.reusable)
            verify(granted.key != granted.copy(installed = 22).key)
            verify(granted.key != granted.copy(uid = 101000).key)
        }
        verify(ActionGrant.parse("true") == null)
        verify(ActionGrant.parse("MEDIA|android|1|1|extra") == null)
        fun local(q: String) =
            AssistantRouter.route(
                q,
                null,
                false,
                "",
                { error("Private/local request reached provider") },
                { throw it },
            )
        val comparison = (local("比较一下明天杭州和上海的天气") as Reply.Plan).task
        verify(comparison.localComparison && comparison.localSummary)
        verify(comparison.steps.first() == TaskStep.WeatherCheck(Forecast("杭州", 1)))
        verify(comparison.steps[1] == TaskStep.WeatherCheck(Forecast("上海", 1)))
        val checked =
            TaskProgress(comparison)
                .start()
                .advance(StepResult("not proof of rain 83%", 10, dailyHigh = 14.2))
                .advance(StepResult("not proof of rain 1%", 30, dailyHigh = 12.0))
        val overview = WeatherComparison.summary(checked)
        verify("14.2" in overview && "12.0" in overview && "83%" !in overview)
        verify("30%" in overview && "10%" in overview)
        val completed = checked.advance(StepResult(overview))
        verify(!checked.onlyWeather && completed.onlyWeather && completed.conclusion == overview)
        val next = WeatherComparison.from(completed, "两地天气")?.forDate("那后天呢？", false)
        verify(
            next?.localComparison == true &&
                next.steps.first() == TaskStep.WeatherCheck(Forecast("杭州", 2))
        )
        val english =
            (local("Compare tomorrow's weather in New York and London") as Reply.Plan).task
        verify(english.steps.first() == TaskStep.WeatherCheck(Forecast("New York", 1)))
        verify(
            WeatherComparison.local("Weather for Munich and Paris tomorrow")?.localComparison ==
                true
        )
        verify(
            WeatherComparison.local("北京和昆明天气")?.steps?.get(1) ==
                TaskStep.WeatherCheck(Forecast("昆明", 0))
        )
        verify(WeatherComparison.local("比较北京和上海天气然后打开设置") == null)
        verify(WeatherComparison.local("北京和上海今天上午天气") == null)
        verify(WeatherComparison.local("北京和北京天气") == null)
        verify(WeatherComparison.local("我和上海天气") == null)
        verify(WeatherComparison.local("北京和我的地址天气") == null)
        verify(WeatherComparison.local("weather in London and Paris then open clock") == null)
        verify(
            WeatherComparison.draft(listOf("Hangzhou\n12°C\nOpen-Meteo · 07:08")) ==
                "Hangzhou\n12°C"
        )
        verify(WeatherComparison.draft(List(3) { "abc ".repeat(1000) }).length < 2000)
        verify(!AssistantRouter.validCity("我的住址"))
        verify(!AssistantRouter.validCity("密码"))
        verify(local("查下我的邮箱user@example.org是否可用") is Reply.Chat)
        verify(local("帮我给 +1 (212) 555-0198 发消息") is Reply.Chat)
        verify(local("How many WhatsApp messages arrived?") is Reply.Chat)
        verify(
            PrivateRequests.publicHistory(
                listOf(
                    "weather" to "sunny",
                    "In my contacts" to "no",
                    "result" to "user@example.org",
                )
            ) == listOf("weather" to "sunny")
        )
        TestStrings.use(Locale.CHINA)
        val equal =
            TaskProgress(comparison)
                .start()
                .advance(StepResult("ok", 0, dailyHigh = 12.0))
                .advance(StepResult("ok", 0, dailyHigh = 12.0))
        verify(WeatherComparison.summary(equal).contains("均为 0%"))
        val partial = equal.copy(results = listOf(StepResult("a", null), StepResult("b", 0)))
        verify(
            WeatherComparison.summary(partial).contains("缺少") &&
                "0%" !in WeatherComparison.summary(partial)
        )
        TestStrings.use(Locale.ENGLISH)
        val draft = local("微信告诉小王，我马上到") as Reply.ComposeMessage
        verify(draft.reviewOnly && draft.draft.recipient == "小王" && draft.draft.body == "我马上到")
        verify(local("给小王发短信：晚点到") is Reply.ComposeMessage)
        verify(local("我的验证码是多少") is Reply.Chat)
        verify(local("先打开设置，然后搜索我的密码") is Reply.Chat)
        verify(local("在浏览器搜索我的地址并读取结果") is Reply.Chat)
        verify(local("搜索 13800138000") is Reply.Chat)
        verify(local("my calendar for tomorrow") is Reply.Chat)
        verify(local("help me organize my notifications") is Reply.Chat)
        verify(local("打开微信") is Reply.Control)
        verify(local("查明天杭州天气，然后概括并给小明准备一条短信草稿") is Reply.Plan)
        val plan = (local("先打开设置，然后打开显示设置") as Reply.Plan).task
        val first = TaskProgress(plan).start()
        for (outcome in Outcome.entries) {
            val next = first.advance(ActionReceipt(outcome, "receipt").result())
            verify(next.index == 1 && next.receipt().contains("receipt"))
            verify((next.phase == TaskPhase.RUNNING) == (outcome == Outcome.VERIFIED))
            if (next.phase == TaskPhase.PAUSED) verify(next.start().index == 1)
        }
        val conditional = local("先查杭州天气，降水概率达到30%就把媒体音量调到20%，再打开显示设置") as Reply.Plan
        verify(conditional.task.steps.size == 3)
        verify((conditional.task.steps[1] as TaskStep.Device).ifRainAtLeast == 30)
        verify(conditional.task.steps.last() is TaskStep.Device)
        val chain = (local("在Chrome向下滚动，然后向上滚动，再点击阅读章节，然后读取页面") as Reply.Plan).task
        verify(
            chain.steps.size == 4 &&
                chain.steps.all { (it as TaskStep.Device).command.appName == "Chrome" }
        )
        verify(
            (chain.steps.last() as TaskStep.Device).command.spec.screen?.kind ==
                ScreenGoal.Kind.READ
        )
        val chainEn = (local("in Chrome scroll down, then go back") as Reply.Plan).task
        verify(
            (chainEn.steps.last() as TaskStep.Device).command.spec.screen?.kind ==
                ScreenGoal.Kind.BACK
        )
        val find = (local("在阅读器里找到并打开目录，然后读取页面") as Reply.Plan).task
        val target = (find.steps.first() as TaskStep.Device).command
        val locate = checkNotNull(target.spec.screen)
        verify(target.appName == "阅读器" && locate.kind == ScreenGoal.Kind.FIND)
        verify(locate.value == "目录" && target.spec.capability == Capability.REVIEW)
        verify(locate.continuesIn("reader", "reader"))
        verify(!locate.continuesIn(null, null) && !locate.continuesIn("reader", "other"))
        verify(!ScreenGoal(ScreenGoal.Kind.WEB).continuesIn("browser", "browser"))
        val read = (find.steps.last() as TaskStep.Device).command
        verify(read.appName == target.appName && read.spec.screen?.kind == ScreenGoal.Kind.READ)
        val navigate = (local("In Clock find and open Stopwatch") as Reply.Control).command
        verify(navigate.spec.capability == Capability.NAVIGATE)
        verify(navigate.spec.screen == ScreenGoal(ScreenGoal.Kind.FIND, "Stopwatch"))
        verify(ScreenGoal.follow(target, "找到并点击付款") == null)
        verify(ScreenGoal.follow(target, "find and tap Send") == null)
        verify(ScreenGoal.follow(target, "找到并打开删除") == null)
        verify(ScreenGoal.follow(target, "find and open") == null)
        val search = local("在Chrome的搜索框里输入纸飞机") as Reply.Control
        verify(search.command.appName == "Chrome" && search.command.spec.screen?.value == "纸飞机")
        verify(ScreenGoal.follow(null, "点击阅读章节") == null)
        verify(ScreenGoal.follow(search.command, "不要点击阅读章节") == null)
        verify(ScreenGoal.follow(search.command, "点击付款") == null)
        verify(ScreenGoal.follow(search.command, "点击发送") == null)
        verify(SearchEvidence.isSearchField("", "", "searchBox"))
        verify(SearchEvidence.isSearchField("search_input", "", null))
        verify(SearchEvidence.isSearchField("", "搜索", "textBox"))
        verify(!SearchEvidence.isSearchField("url_bar", "搜索", "searchBox"))
        verify(!SearchEvidence.isSearchField("omnibox", "search", null))
        verify(!SearchEvidence.isSearchField("code", "验证码搜索", "searchBox"))
        verify(!SearchEvidence.isSearchField("comment", "留言", "textBox"))
        fun matches(address: String, vararg titles: String) =
            SearchEvidence.matches(address, "Android 开源", emptyList(), titles.toList())
        verify(matches("https://www.bing.com/search?q=Android+%E5%BC%80%E6%BA%90"))
        verify(matches("cn.bing.com", "Android 开源 - 搜索"))
        verify(!matches("bing.com/search?q=other", "Android 开源"))
        verify(!matches("https://bing.com/search?q=other&q=Android+开源"))
        verify(!matches("http://bing.com/search?q=Android+开源"))
        verify(!matches("bing.com.example.com", "Android 开源"))
        verify(!matches("bing.com", "Other results"))
        verify(!matches("bing.com/search?q=%xx"))
        println("$checks execution policy checks passed")
    }
}
