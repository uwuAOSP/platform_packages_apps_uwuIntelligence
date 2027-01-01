/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import org.json.JSONObject

/** Plans contain parsed tools only. Untrusted model text never becomes executable code. */
internal sealed interface TaskStep {
    val label: String

    data class WeatherCheck(val forecast: Forecast) : TaskStep {
        override val label: String
            get() {
                val day =
                    when {
                        forecast.weekly -> assistantText(R.string.weather_week)
                        forecast.day == 0 -> assistantText(R.string.weather_today)
                        forecast.day == 1 -> assistantText(R.string.weather_tomorrow)
                        else -> assistantText(R.string.plan_days_ahead, forecast.day)
                    }
                val time =
                    if (forecast.hour == null) day
                    else
                        assistantText(
                            R.string.plan_hours,
                            day,
                            forecast.hour,
                            requireNotNull(forecast.endHour),
                        )
                return if (forecast.city.isBlank())
                    assistantText(R.string.plan_weather_missing, time)
                else assistantText(R.string.plan_weather, forecast.city, time)
            }
    }

    data class Prices(val search: Shopping) : TaskStep {
        override val label
            get() = assistantText(R.string.shopping_compare, search.query)
    }

    data class Device(
        val command: Command,
        val ifRainAtLeast: Int? = null,
        val needsThreshold: Boolean = false,
        val followsRain: Boolean = false,
    ) : TaskStep {
        val conditional
            get() = needsThreshold || ifRainAtLeast != null

        override val label
            get() =
                when {
                    followsRain -> assistantText(R.string.plan_if_same_rain, command.label)
                    needsThreshold -> assistantText(R.string.plan_rain_missing, command.label)
                    ifRainAtLeast == null -> command.label
                    else -> assistantText(R.string.plan_if_rain, ifRainAtLeast, command.label)
                }
    }

    data object Summarize : TaskStep {
        override val label
            get() = assistantText(R.string.plan_analyze)
    }

    // A draft is a hand-off to the existing editor, never a send operation.
    data class PrepareDraft(val draft: Draft, val fromSummary: Boolean) : TaskStep {
        override val label
            get() =
                assistantText(
                    R.string.plan_draft,
                    assistantText(if (draft.wechat) R.string.task_wechat else R.string.task_sms),
                    draft.recipient,
                    if (fromSummary) assistantText(R.string.plan_use_summary) else draft.body,
                )
    }
}

internal class TaskPlan
private constructor(
    val steps: List<TaskStep>,
    val comparisonGoal: String?,
    singleAllowed: Boolean,
    val localComparison: Boolean = false,
) {
    @JvmOverloads
    constructor(
        steps: List<TaskStep>,
        comparisonGoal: String? = null,
    ) : this(steps, comparisonGoal, false)

    val localSummary
        get() = localComparison || steps.last() is TaskStep.PrepareDraft

    fun withSteps(revised: List<TaskStep>) =
        TaskPlan(revised, comparisonGoal, true, localComparison)

    init {
        require(steps.size in 2..5 || singleAllowed && steps.size == 1)
        steps.forEachIndexed { index, step ->
            when (step) {
                is TaskStep.Device ->
                    if (step.followsRain) {
                        val prior = steps.getOrNull(index - 1) as? TaskStep.Device
                        require(
                            !step.conditional &&
                                prior != null &&
                                (prior.conditional || prior.followsRain)
                        )
                    } else if (step.conditional) {
                        val prior = steps.getOrNull(index - 1) as? TaskStep.WeatherCheck
                        require(!step.needsThreshold || step.ifRainAtLeast == null)
                        require(
                            (step.needsThreshold || (step.ifRainAtLeast ?: -1) in 0..100) &&
                                prior != null &&
                                !prior.forecast.weekly &&
                                prior.forecast.hour == null
                        )
                    }
                TaskStep.Summarize -> {
                    require(
                        steps.take(index).any {
                            it is TaskStep.WeatherCheck || it is TaskStep.Prices
                        }
                    )
                    require(
                        index == steps.lastIndex ||
                            (index == steps.lastIndex - 1 &&
                                (steps.last() as? TaskStep.PrepareDraft)?.fromSummary == true)
                    )
                }
                is TaskStep.PrepareDraft -> {
                    require(index == steps.lastIndex)
                    if (step.fromSummary) require(steps.getOrNull(index - 1) == TaskStep.Summarize)
                }
                else -> Unit
            }
        }
    }

    companion object {
        fun comparison(cities: List<String>, day: Int): TaskPlan {
            require(cities.size == 2 && cities.all(AssistantRouter::validCity))
            return TaskPlan(
                cities.map { TaskStep.WeatherCheck(Forecast(it, day)) } + TaskStep.Summarize,
                null,
                false,
                localComparison = true,
            )
        }

        fun single(command: Command) = TaskPlan(listOf(TaskStep.Device(command)), null, true)

        fun summaryText(raw: String, forDraft: Boolean): String {
            val json = AssistantRouter.envelope(raw)
            require(json.length() == 2 && json.opt("action") == "chat")
            val text = requireNotNull(json.opt("text") as? String).trim()
            require(ChatStream.isChatText(text) && text.length <= 4000)
            if (forDraft) require(Draft.validBody(text))
            return text
        }

        private val separator =
            Regex(
                """(?:[，,。；;]\s*)?(?:然后(?:再)?|接着|随后|最后(?!的|一|几)|再(?=帮我|给我|把|将|查|看|设置|设个|打开|关闭|启动|调|播放|搜索|拍|开始|切到|切换到|进入|用|找到并|滚动到并|点击|点按|在搜索框|读取|向下滚动|向上滚动|返回上一页)|\b(?:and\s+then|then|finally)\b)\s*[，,]?\s*""",
                RegexOption.IGNORE_CASE,
            )
        private val conditionalOrExample =
            Regex(
                """如果|假如|要是|除非|只要|若是|下雨的话|下雨就|不要|别再|取消|举例|示例|怎么(?!样)|教我|\b(if|unless|example|instead|don['’]t|not|cancel|how to)\b""",
                RegexOption.IGNORE_CASE,
            )

        private val rainCondition =
            Regex(
                """^(.+?)[，,。；;]?\s*(?:(?:如果|若|当)?(?:降雨|降水|下雨)概率(?:达到|不低于|至少|大于等于|>=|≥)|(?:and\s+)?if (?:the )?(?:chance of rain|precipitation probability) is at least )\s*(?:([0-9]{1,3})\s*(?:[%％]|percent\b)|百分之([0-9零〇一二两三四五六七八九十百]{1,3}))\s*[，,]?\s*(?:就|则)?\s*(.+)$""",
                RegexOption.IGNORE_CASE,
            )
        private val rainWithoutNumber =
            Regex(
                """^(.+?)[，,。；;]?\s*(?:(?:如果|要是|若)(?:会下雨|下雨|有雨)(?:的话)?|(?:and\s+)?if it rains\b)\s*[，,]?\s*(?:就|则|then\s+)?\s*(.+)$""",
                RegexOption.IGNORE_CASE,
            )
        private val directRain =
            Regex("""^(?:如果|要是|若)([一-龥]{0,14}?)(?:会)?下雨(?:的话)?[，, ]*(?:就|则)(.+)$""")

        private val rainComparison =
            Regex(
                """(?:下雨|降水|降雨)概率.{0,8}(?:达到|低于|超过|大于|至少|小于|[><≥≤])|(?:chance of rain|precipitation probability).{0,12}(?:least|above|over|below|under|[><≥≤])""",
                RegexOption.IGNORE_CASE,
            )

        // Only the local parser can bind a numeric condition to the requested action.
        // In particular a model must not turn an unsupported condition into an unconditional tool.
        fun guard(question: String, proposed: Reply, compound: Boolean): Reply {
            if (proposed is Reply.Chat) return proposed
            if (proposed is Reply.WeatherRequest && !compound) return proposed
            val plan = (proposed as? Reply.Plan)?.task
            val hasCondition =
                plan?.steps?.any { it is TaskStep.Device && it.ifRainAtLeast != null } == true
            if (
                hasCondition ||
                    rainComparison.containsMatchIn(question) ||
                    conditionalOrExample.containsMatchIn(question) ||
                    (compound && plan == null)
            ) {
                // A quoted message can contain "if" or "then". Keep its exact text in
                // the editor, but never treat this ambiguous phrasing as an auto-send.
                if (proposed is Reply.ComposeMessage && proposed.draft.explicitSend(question))
                    return proposed.copy(reviewOnly = true)
                return Reply.Chat(assistantText(R.string.plan_clarify))
            }
            return proposed
        }

        // Never execute just the recognizable prefix of an incomplete compound command.
        fun local(text: String, previous: Forecast?, defaultCity: String): Reply? {
            fun clarify() = Reply.Chat(assistantText(R.string.plan_clarify))
            val cleaned =
                text.trim().replaceFirst(Regex("(?i)^(?:(?:请|请你|帮我|麻烦你)?先|first[:, ]+)"), "")
            fun forecastAction(first: String, then: String, threshold: Int?): Reply {
                if (
                    (threshold != null && threshold !in 0..100) ||
                        conditionalOrExample.containsMatchIn(first) ||
                        conditionalOrExample.containsMatchIn(then) ||
                        separator.containsMatchIn(first) ||
                        separator.containsMatchIn(then)
                )
                    return clarify()
                val forecast = Weather.parse(first, previous, false) ?: return clarify()
                if (forecast.weekly || forecast.hour != null) return clarify()
                val command = Actions.local(then) ?: return clarify()
                return Reply.Plan(
                    TaskPlan(
                        listOf(
                            TaskStep.WeatherCheck(
                                if (forecast.city.isBlank()) forecast.copy(city = defaultCity)
                                else forecast
                            ),
                            TaskStep.Device(command, threshold, needsThreshold = threshold == null),
                        )
                    )
                )
            }
            // A conditional sequence has a single guard. Never execute the suffix when it fails.
            fun guarded(first: String, then: String, threshold: Int?): Reply {
                val follow = then.split(separator).map { it.trim().trimEnd('，', ',') }
                if (threshold == null && follow.size != 1) return clarify()
                if (
                    follow.size !in 1..4 ||
                        follow.any { it.isEmpty() || conditionalOrExample.containsMatchIn(it) }
                )
                    return clarify()
                val main = forecastAction(first, follow.first(), threshold)
                if (follow.size == 1 || main !is Reply.Plan) return main
                val rest =
                    follow.drop(1).map { part ->
                        TaskStep.Device(Actions.local(part) ?: return clarify(), followsRain = true)
                    }
                return Reply.Plan(TaskPlan(main.task.steps + rest))
            }
            rainCondition.matchEntire(cleaned)?.let {
                val (first, digits, spoken, then) = it.destructured
                val threshold = Actions.number(digits.ifEmpty { spoken }) ?: return clarify()
                return guarded(first, then, threshold)
            }
            // "If it rains" is not an objective threshold. Ask for one in the review.
            rainWithoutNumber.matchEntire(cleaned)?.let {
                val (first, then) = it.destructured
                return guarded(first, then, null)
            }
            directRain.matchEntire(cleaned)?.let {
                val (where, then) = it.destructured
                return guarded(where + "天气", then, null)
            }
            if (!separator.containsMatchIn(cleaned)) return null
            val parts = cleaned.split(separator).map(String::trim)
            if (
                parts.size !in 2..5 ||
                    parts.any(String::isEmpty) ||
                    conditionalOrExample.containsMatchIn(text) ||
                    rainComparison.containsMatchIn(text)
            )
                return clarify()
            val steps = mutableListOf<TaskStep>()
            var last = previous
            for (part in parts) {
                val command =
                    Actions.local(part)
                        ?: ScreenGoal.follow(
                            (steps.lastOrNull() as? TaskStep.Device)?.command,
                            part,
                        )
                if (command != null) {
                    steps.add(TaskStep.Device(command))
                    continue
                }
                val forecast = Weather.parse(part, last, false) ?: return clarify()
                last = if (forecast.city.isEmpty()) forecast.copy(city = defaultCity) else forecast
                steps.add(TaskStep.WeatherCheck(last))
            }
            return Reply.Plan(TaskPlan(steps))
        }

        private val noArguments =
            setOf(
                "torch_on",
                "torch_off",
                "camera",
                "video",
                "photo",
                "selfie",
                "settings",
                "display",
                "sound",
                "battery",
                "apps",
                "alarms",
                "location",
                "network",
                "accessibility",
                "wifi",
                "bluetooth",
                "home",
            )

        private fun JSONObject.only(vararg allowed: String) {
            require(keys().asSequence().all { it == "action" || it in allowed })
        }

        fun decode(json: JSONObject, previous: Forecast?, defaultCity: String): TaskPlan {
            json.only("steps")
            val raw = requireNotNull(json.optJSONArray("steps"))
            require(raw.length() in 2..5)
            var last = previous
            val steps =
                List(raw.length()) { index ->
                    val item = requireNotNull(raw.optJSONObject(index))
                    val kind = requireNotNull(item.opt("action") as? String)
                    when (kind) {
                        "weather" -> {
                            item.only(
                                "city",
                                "day",
                                "weekly",
                                "hour",
                                "endHour",
                                "overnight",
                                "advice",
                            )
                            require(
                                item.opt("city") is String &&
                                    item.opt("day") is Int &&
                                    item.opt("weekly") is Boolean
                            )
                            for (key in listOf("overnight", "advice")) if (item.has(key))
                                require(item.opt(key) is Boolean)
                            require(item.opt("advice") != true)
                            val request =
                                AssistantRouter.decode(item.toString(), last, defaultCity)
                                    as Reply.WeatherRequest
                            last = request.forecast
                            TaskStep.WeatherCheck(request.forecast)
                        }
                        "compare_prices" -> {
                            item.only("query")
                            TaskStep.Prices(
                                Shopping(requireNotNull(item.opt("query") as? String).trim())
                            )
                        }
                        "summarize" -> {
                            item.only()
                            TaskStep.Summarize
                        }
                        "message" -> {
                            item.only("name", "recipient", "body", "fromSummary")
                            val generated = item.has("fromSummary")
                            if (generated)
                                require(item.opt("fromSummary") == true && !item.has("body"))
                            val fields =
                                if (generated) JSONObject(item.toString()).put("body", "…")
                                else item
                            val parsed =
                                requireNotNull(Draft.parse(fields) as? Reply.ComposeMessage)
                            TaskStep.PrepareDraft(parsed.draft, generated)
                        }
                        else -> {
                            val keys =
                                when (kind) {
                                    in noArguments -> emptyArray()
                                    "volume",
                                    "timer" -> arrayOf("value")
                                    "alarm" -> arrayOf("hour", "minute")
                                    "launch",
                                    "app_info",
                                    "app_notifications" -> arrayOf("name")
                                    "search" -> arrayOf("query")
                                    "app_search" -> arrayOf("name", "query")
                                    "music_play" -> arrayOf("name", "query", "artist")
                                    "media" -> arrayOf("name", "key")
                                    else -> throw IllegalArgumentException("Unsupported plan step")
                                }
                            item.only(*keys, "ifRainAtLeast")
                            val threshold =
                                if (item.has("ifRainAtLeast"))
                                    requireNotNull(item.opt("ifRainAtLeast") as? Int)
                                else null
                            TaskStep.Device(
                                requireNotNull(Command.parse(item.toString())),
                                threshold,
                            )
                        }
                    }
                }
            return TaskPlan(steps)
        }
    }
}
