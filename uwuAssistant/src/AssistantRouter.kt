/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.json.JSONObject
import org.json.JSONTokener

internal sealed interface Reply {
    data class Chat(val text: String) : Reply

    data class GameRequest(val mode: GameMode) : Reply

    data class OfferPick(val index: Int) : Reply

    data class MusicPick(val index: Int) : Reply

    data class ComposeMessage
    @JvmOverloads
    constructor(val draft: Draft, val reviewOnly: Boolean = false) : Reply

    data class Control(val command: Command) : Reply

    data class Plan(val task: TaskPlan) : Reply

    data class WeatherRequest
    @JvmOverloads
    constructor(
        val forecast: Forecast,
        val advice: Boolean = false,
        val sameQuestion: Boolean = false,
    ) : Reply
}

internal object AssistantRouter {
    private val placeName = Regex("[\\p{L}][\\p{L} .'-]{0,35}")

    private val localPlaces =
        setOf(
            "本地",
            "这里",
            "当地",
            "附近",
            "当前位置",
            "我的位置",
            "我这里",
            "所在城市",
            "local",
            "here",
            "near me",
            "my location",
        )

    fun validCity(city: String) =
        placeName.matches(city) &&
            city.lowercase() !in localPlaces &&
            !PrivateRequests.isPrivate(city)

    // JSONObject(String) accepts a valid prefix and silently discards trailing objects.
    // A response describes exactly one decision, even when wrapped in a Markdown fence.
    fun envelope(text: String): JSONObject {
        val raw =
            text.trim().removeSurrounding("```json", "```").removeSurrounding("```", "```").trim()
        require(raw.length <= 131072 && raw.startsWith("{") && raw.endsWith("}"))
        val reader = JSONTokener(raw)
        val result = requireNotNull(reader.nextValue() as? JSONObject)
        require(!reader.more() && result.opt("action") is String)
        return result
    }

    fun decode(text: String, previous: Forecast?, defaultCity: String): Reply {
        val json = envelope(text)
        if (json.optString("action") == "plan") {
            return Reply.Plan(TaskPlan.decode(json, previous, defaultCity))
        }
        // Never let a single command discard conditions or additional requested steps.
        require(!json.has("ifRainAtLeast") && !json.has("steps") && !json.has("fromSummary"))
        if (json.optString("action") == "game_assist") {
            require(json.length() == 2)
            return Reply.GameRequest(GameMode.valueOf(requireNotNull(json.opt("mode") as? String)))
        }
        if (json.optString("action") == "compare_prices") {
            val query = (json.get("query") as String).trim()
            val search = Shopping(query)
            return Reply.Control(
                Command(commandLabel(R.string.shopping_compare, query), shopping = search) {
                    throw AppError(assistantText(R.string.shopping_panel))
                }
            )
        }
        if (json.optString("action") == "offer_pick") {
            val index = requireNotNull(json.opt("index") as? Int)
            require(index in 1..5)
            return Reply.OfferPick(index)
        }
        if (json.optString("action") == "music_pick") {
            val index = requireNotNull(json.opt("index") as? Int)
            require(index in 1..5)
            return Reply.MusicPick(index)
        }
        if (json.optString("action") == "message") return Draft.parse(json)
        if (json.optString("action") == "chat") {
            val message = (json.opt("text") as? String)?.trim().orEmpty()
            require(ChatStream.isChatText(message))
            return Reply.Chat(message)
        }
        if (json.optString("action") == "weather_city") {
            val city = (json.get("city") as String).trim()
            require(city.isEmpty() || placeName.matches(city))
            return Reply.WeatherRequest(
                requireNotNull(previous)
                    .copy(city = if (city.lowercase() in localPlaces) defaultCity else city),
                sameQuestion = true,
            )
        }
        if (json.optString("action") == "weather") {
            val city = (json.get("city") as String).trim()
            val day = json.get("day") as Int
            val week = json.get("weekly") as Boolean
            require(day in 0..6 && (city.isEmpty() || placeName.matches(city)))
            val target =
                when {
                    city.lowercase() in localPlaces -> defaultCity
                    city.isEmpty() -> previous?.city?.takeIf { it.isNotEmpty() } ?: defaultCity
                    else -> city
                }
            fun hour(key: String): Int? {
                if (json.isNull(key)) return null
                return requireNotNull(json.opt(key) as? Int)
            }
            val start = hour("hour")
            return Reply.WeatherRequest(
                Forecast(
                    target,
                    day,
                    week,
                    start,
                    hour("endHour") ?: start,
                    if (json.has("overnight")) json.get("overnight") as Boolean else false,
                ),
                json.optBoolean("advice", false),
            )
        }
        return Reply.Control(requireNotNull(Command.parse(json.toString())))
    }

    fun route(
        question: String,
        previous: Forecast?,
        waiting: Boolean,
        defaultCity: String,
        model: (() -> String)?,
        onFailure: (Exception) -> Unit,
    ): Reply {
        // Never ask a provider to guess the device clock or the capabilities of this build.
        val simple = question.trim().trimEnd('？', '?', '。', '！', '!', '.').lowercase()
        val builtIn =
            when (simple) {
                "现在几点",
                "现在几点了",
                "现在时间",
                "几点了",
                "what time is it",
                "what time is it now" ->
                    LocalDateTime.now().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

                "今天几号",
                "今天星期几",
                "今天是几号",
                "what day is it",
                "what is the date",
                "what's the date" ->
                    LocalDateTime.now().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
                "你能做什么",
                "你能干什么",
                "功能介绍",
                "what can you do",
                "help" -> assistantText(R.string.reply_help)
                else -> null
            }
        if (builtIn != null) return Reply.Chat(builtIn)
        val city = if (waiting) "" else defaultCity
        WeatherComparison.local(question)?.let {
            return Reply.Plan(it)
        }
        val compound = TaskPlan.local(question, previous, city)
        // A fully parsed sequence is ready for review. Preserve its order and threshold
        // without a network round-trip or a second interpretation by the provider.
        val confidential = PrivateRequests.isPrivate(question)
        if (
            compound is Reply.Plan &&
                (!confidential || compound.task.steps.all(PrivateRequests::localOnly))
        )
            return compound
        if (compound == null) {
            Actions.local(question)?.let { command ->
                if (!confidential || PrivateRequests.localOnly(TaskStep.Device(command)))
                    return TaskPlan.guard(question, Reply.Control(command), false)
            }
        }
        PrivateRequests.route(question, previous, city)?.let {
            return it
        }
        if (
            compound == null &&
                !Regex(
                        "换个城市|换城市|更改城市|change city|建议|适合|对比|比较|怎么穿|穿什么|需要带|advice|compare|should",
                        RegexOption.IGNORE_CASE,
                    )
                    .containsMatchIn(question)
        ) {
            Weather.parse(question, previous, waiting)?.let {
                return Reply.WeatherRequest(
                    if (it.city.isEmpty() && !waiting) it.copy(city = defaultCity) else it
                )
            }
        }
        var failure: Exception? = null
        if (model != null) {
            try {
                val answer = decode(model(), previous, city)
                return TaskPlan.guard(question, answer, compound != null)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
                onFailure(e)
            }
        }
        // If no model response is available, require a complete local interpretation.
        if (compound != null) return compound
        Actions.local(question)?.let {
            return TaskPlan.guard(question, Reply.Control(it), false)
        }
        Weather.parse(question, previous, waiting)?.let {
            return Reply.WeatherRequest(
                if (it.city.isEmpty() && !waiting) it.copy(city = defaultCity) else it
            )
        }
        val local =
            when (simple) {
                "你好",
                "你好呀",
                "嗨",
                "hello",
                "hi" -> assistantText(R.string.reply_greeting)
                "谢谢",
                "谢谢你",
                "thanks",
                "thank you" -> assistantText(R.string.reply_thanks)
                else -> throw failure ?: MissingProvider()
            }
        return Reply.Chat(local)
    }

    class MissingProvider : Exception()
}
