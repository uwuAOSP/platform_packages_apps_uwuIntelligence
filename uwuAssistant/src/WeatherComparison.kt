/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

/** Only the cities and comparison goal are carried into a date-only follow-up. */
internal class WeatherComparison
private constructor(val cities: List<String>, val goal: String?, private val local: Boolean) {
    // Rebuild fresh forecast steps for review. No action, draft, result, or approval is reused.
    fun forDate(question: String, online: Boolean): TaskPlan? {
        val date =
            question
                .trim()
                .trimEnd('?', '？', '。', '.', '!', '！')
                .lowercase()
                .removePrefix("那么")
                .removePrefix("那")
                .removeSuffix("呢")
                .removePrefix("改成")
                .removePrefix("换成")
                .removePrefix("what about ")
                .removePrefix("how about ")
                .trim()
        val day =
            when (date) {
                "今天",
                "今日",
                "today" -> 0
                "明天",
                "明日",
                "tomorrow" -> 1
                "后天",
                "the day after tomorrow" -> 2
                "大后天" -> 3
                else -> return null
            }
        if (local) return TaskPlan.comparison(cities, day)
        if (goal != null && !online) return null
        val checks = cities.map { TaskStep.WeatherCheck(Forecast(it, day)) }
        return TaskPlan(if (goal == null) checks else checks + TaskStep.Summarize, goal)
    }

    companion object {
        private val pairZh =
            Regex(
                """(?:请|帮我|请帮我)?(?:比较一下|对比一下|比较|对比|查一下|看看|查询|查)?(今天|明天|后天|大后天|今日|明日)?([\p{IsHan}]{2,8}?)(?:和|与|跟|、)([\p{IsHan}]{2,8}?)(今天|明天|后天|大后天|今日|明日)?的?(?:天气(?:怎么样|如何|对比|比较|有什么区别|有什么不同)?|气温|降水概率|降雨概率|哪(?:里|个|个城市|边|儿)更(?:热|冷|暖和|容易下雨))"""
            )
        private val pairEn =
            Regex(
                """(?i)(?:please )?(?:compare |show |what['’]s |what is )?(?:the )?(today|tomorrow|the day after tomorrow)?(?:['’]s)? ?(?:weather|forecast|temperatures?) (?:in |for |between )?([a-z][a-z .'-]{1,35}?) (?:and|vs\.?) ([a-z][a-z .'-]{1,35}?)(?: (today|tomorrow|the day after tomorrow))?"""
            )
        private val ambiguous =
            Regex(
                """(?i)下周|下月|昨天|今天|明天|后天|今晚|早上|上午|下午|晚上|周[一二三四五六日]|哪里|怎么|除了|如果|不要|比较|对比|天气|查询|设[置个]|取消|打开|再查|然后|提醒|分别|的|我|你|\b(?:my|here|today|tomorrow|week|tonight|and|then|or|if|at|to|in|next|last|morning|afternoon|evening|yesterday|please|open|send|set)\b"""
            )

        /** Only a complete two-city daily request can use the local comparison. */
        fun local(raw: String): TaskPlan? {
            if (raw.length > 128) return null
            val q = raw.trim().trimEnd('?', '？', '。', '.', '!', '！')
            val m = pairZh.matchEntire(q.replace(" ", "")) ?: pairEn.matchEntire(q) ?: return null
            val (first, a, b, last) = m.destructured
            if (PrivateRequests.isPrivate(raw) || first.isNotEmpty() && last.isNotEmpty())
                return null
            val cities = listOf(a, b).map { it.trim().removeSuffix("市") }
            if (
                cities[0].equals(cities[1], true) ||
                    cities.any {
                        it.length < 2 ||
                            ambiguous.containsMatchIn(it) ||
                            !AssistantRouter.validCity(it)
                    }
            )
                return null
            val day =
                when ((first + last).lowercase()) {
                    "今天",
                    "今日",
                    "today",
                    "" -> 0
                    "明天",
                    "明日",
                    "tomorrow" -> 1
                    "后天",
                    "the day after tomorrow" -> 2
                    "大后天" -> 3
                    else -> return null
                }
            return TaskPlan.comparison(cities, day)
        }

        /** Never infer a number from rendered prose or an unrelated tool result. */
        fun summary(progress: TaskProgress): String {
            val checks = progress.plan.steps.filterIsInstance<TaskStep.WeatherCheck>()
            val results = progress.results
            if (
                checks.size != 2 ||
                    results.size != 2 ||
                    checks.any { it.forecast.weekly || it.forecast.hour != null } ||
                    checks.first().forecast.day != checks.last().forecast.day
            ) {
                return draft(progress.observations())
            }
            val (a, b) = checks.map { it.forecast.city }
            val (first, second) = results
            val h1 = first.dailyHigh?.takeIf(Double::isFinite)
            val h2 = second.dailyHigh?.takeIf(Double::isFinite)
            val p1 = first.rainChance?.takeIf { it in 0..100 }
            val p2 = second.rainChance?.takeIf { it in 0..100 }
            val day =
                when (val n = checks.first().forecast.day) {
                    0 -> assistantText(R.string.weather_today)
                    1 -> assistantText(R.string.weather_tomorrow)
                    2 -> assistantText(R.string.weather_two_days)
                    3 -> assistantText(R.string.weather_three_days)
                    else -> assistantText(R.string.plan_days_ahead, n)
                }
            return buildList {
                    add(assistantText(R.string.weather_compare_heading, day, a, b))
                    if (h1 != null && h2 != null)
                        add(
                            when {
                                h1 == h2 -> assistantText(R.string.weather_compare_tie_high, h1)
                                h1 > h2 ->
                                    assistantText(R.string.weather_compare_high, a, h1, h2, b)
                                else -> assistantText(R.string.weather_compare_high, b, h2, h1, a)
                            }
                        )
                    if (p1 != null && p2 != null)
                        add(
                            when {
                                p1 == p2 -> assistantText(R.string.weather_compare_tie_rain, p1)
                                p1 > p2 ->
                                    assistantText(R.string.weather_compare_rain, a, p1, p2, b)
                                else -> assistantText(R.string.weather_compare_rain, b, p2, p1, a)
                            }
                        )
                    if (h1 == null || h2 == null || p1 == null || p2 == null)
                        add(assistantText(R.string.weather_compare_missing))
                }
                .joinToString("\n")
        }

        fun draft(observations: List<String>): String {
            require(observations.isNotEmpty())
            val limit = 1900 / observations.size
            return observations
                .joinToString("\n") { report ->
                    val body = report.substringBefore("\nOpen-Meteo").trim()
                    if (body.length <= limit) body
                    else {
                        val cut =
                            body.lastIndexOf('\n', limit).takeIf { it >= limit / 2 }
                                ?: if (body[limit - 1].isHighSurrogate()) limit - 1 else limit
                        body.take(cut) + "…"
                    }
                }
                .also { require(Draft.validBody(it)) }
        }

        fun from(progress: TaskProgress, question: String): WeatherComparison? {
            if (!progress.onlyWeather) return null
            val forecasts =
                progress.plan.steps.filterIsInstance<TaskStep.WeatherCheck>().map { it.forecast }
            if (
                forecasts.size < 2 ||
                    forecasts.any {
                        it.weekly ||
                            it.hour != null ||
                            it.city.isBlank() ||
                            it.day != forecasts.first().day
                    }
            )
                return null
            val cities = forecasts.map { it.city }.distinct()
            if (cities.size != forecasts.size) return null
            return WeatherComparison(
                cities,
                if (progress.conclusion == null || progress.plan.localComparison) null
                else progress.plan.comparisonGoal ?: question,
                progress.plan.localComparison,
            )
        }
    }
}
