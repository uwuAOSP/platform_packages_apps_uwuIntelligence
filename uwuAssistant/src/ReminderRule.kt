/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.time.*
import java.util.UUID
import org.json.JSONObject

// Android may give an inexact daily alarm a delivery window as long as an hour.
internal const val DELIVERY_GRACE = 2 * HOUR_MS

internal enum class RuleType(val title: Int) {
    TIME(R.string.remind_time),
    RAIN(R.string.remind_rain),
    HEAT(R.string.remind_heat),
    CHANGE(R.string.remind_change),
}

internal enum class CardKind(val title: Int, val priority: Int) {
    TASK(R.string.remind_task, 90),
    CALENDAR(R.string.remind_agenda, 80),
    TIME(R.string.remind_time, 70),
    RAIN(R.string.remind_rain, 60),
    HEAT(R.string.remind_heat, 60),
    CHANGE(R.string.remind_change, 60),
    INBOX(R.string.remind_inbox, 40),
    UNAVAILABLE(R.string.remind_unavailable, 30),
}

internal data class ReminderRule(
    val id: String,
    val type: RuleType,
    val message: String,
    val city: String,
    val threshold: Int,
    val minute: Int,
    val daily: Boolean,
    val date: LocalDate,
) {
    init {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        require(minute in 0 until 1440)
        require(message.length <= 100 && message.none { it.isISOControl() })
        if (type == RuleType.TIME) require(message.isNotBlank() && city.isEmpty())
        else require(AssistantRouter.validCity(city) && !PrivateRequests.isPrivate(city))
        when (type) {
            RuleType.RAIN -> require(threshold in 0..100)
            RuleType.HEAT -> require(threshold in 1..60)
            RuleType.CHANGE -> require(threshold in 1..30)
            RuleType.TIME -> require(threshold == 0)
        }
    }

    val key
        get() = "rule_$id"

    val time: LocalTime
        get() = LocalTime.of(minute / 60, minute % 60)

    fun due(zone: ZoneId) = date.atTime(time).atZone(zone).toInstant().toEpochMilli()

    fun readyAt(now: ZonedDateTime): Boolean {
        val elapsed = now.toInstant().toEpochMilli() - due(now.zone)
        if (elapsed !in 0L until DELIVERY_GRACE) return false
        // A delayed late-night forecast must never trigger using the following day's data.
        return type == RuleType.TIME || now.toLocalDate().isEqual(date)
    }

    fun advance(now: ZonedDateTime): ReminderRule? {
        if (!daily) return null
        val dateAfterRun = date.plusDays(1)
        val nextPossible =
            if (now.toLocalTime().isBefore(time)) now.toLocalDate()
            else now.toLocalDate().plusDays(1)
        return copy(date = maxOf(dateAfterRun, nextPossible))
    }

    fun matches(rain: Int?, high: Double?, tomorrowHigh: Double?): Boolean? =
        when (type) {
            RuleType.TIME -> true
            RuleType.RAIN -> rain?.takeIf { it in 0..100 }?.let { it >= threshold }
            RuleType.HEAT -> high?.takeIf(Double::isFinite)?.let { it >= threshold }
            RuleType.CHANGE ->
                if (
                    high == null ||
                        tomorrowHigh == null ||
                        !high.isFinite() ||
                        !tomorrowHigh.isFinite()
                )
                    null
                else kotlin.math.abs(tomorrowHigh - high) >= threshold
        }

    fun encode() =
        JSONObject()
            .put("id", id)
            .put("type", type.name)
            .put("message", message)
            .put("city", city)
            .put("threshold", threshold)
            .put("minute", minute)
            .put("daily", daily)
            .put("date", date.toString())
            .toString()

    companion object {
        fun decode(raw: String): ReminderRule? =
            runCatching {
                    val obj = JSONObject(raw)
                    ReminderRule(
                        obj.getString("id"),
                        RuleType.valueOf(obj.getString("type")),
                        obj.getString("message"),
                        obj.getString("city"),
                        obj.getInt("threshold"),
                        obj.getInt("minute"),
                        obj.getBoolean("daily"),
                        LocalDate.parse(obj.getString("date")),
                    )
                }
                .getOrNull()

        fun create(
            type: RuleType,
            message: String,
            city: String,
            limit: Int,
            time: LocalTime,
            daily: Boolean,
            now: ZonedDateTime,
            tomorrow: Boolean = false,
            date: LocalDate? = null,
        ): ReminderRule {
            require(date == null || (!tomorrow && date.atTime(time).atZone(now.zone).isAfter(now)))
            val day =
                date
                    ?: if (
                        tomorrow || !now.toLocalDate().atTime(time).atZone(now.zone).isAfter(now)
                    )
                        now.toLocalDate().plusDays(1)
                    else now.toLocalDate()
            return ReminderRule(
                UUID.randomUUID().toString(),
                type,
                message.trim(),
                if (type == RuleType.TIME) "" else city.trim(),
                if (type == RuleType.TIME) 0 else limit,
                time.hour * 60 + time.minute,
                daily,
                day,
            )
        }
    }
}

/** A suggestion only. Creating a rule always takes a separate, explicit Save action. */
internal data class ReminderDraft(
    val type: RuleType = RuleType.TIME,
    val message: String = "",
    val time: LocalTime = LocalTime.of(8, 0),
    val daily: Boolean = false,
    val tomorrow: Boolean = false,
    val city: String = "",
    val threshold: Int? = null,
    val needsTime: Boolean = false,
    val date: LocalDate? = null,
    val needsDate: Boolean = false,
) {
    companion object {
        private val time =
            Regex(
                """(?i)(早上|上午|下午|晚上|今晚|明晚|凌晨|中午)?([零〇一二两三四五六七八九十0-9]{1,3})(?:点(?:([半])|([零〇一二两三四五六七八九十0-9]{1,3})分?)?|[:：]([0-9]{1,2})|(?=\s*[ap]m\b))\s*([ap]m)?"""
            )
        private val relative =
            Regex(
                """(?i)([零〇一二两三四五六七八九十0-9]{1,4})(分钟|小时)后|\bin\s+([0-9]{1,4})\s*(minutes?|hours?)\b"""
            )
        private val calendar =
            Regex(
                """(?i)大后天|后天|今天|今日|明天|明日|明早|今晚|明晚|(?:本|下|这)?(?:周|星期)[一二三四五六日天]|(?:(\d{4})年)?(\d{1,2})月(\d{1,2})[日号]|(?<!\d)\d{4}-\d{1,2}-\d{1,2}(?!\d)|\b(?:(?:the )?day after tomorrow|today|tonight|tomorrow|(?:next |this )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))\b"""
            )
        private val unsupportedDate =
            Regex(
                """(?i)每周|每星期|工作日|周末|昨天|下月|下个月|下周(?![一二三四五六日天])|(?<![月\-0-9])[0-9]{1,2}[日号]|\b(?:every (?!day)|weekdays?|weekends?|month|weeks?|weekly|yesterday)\b"""
            )

        private fun targetDay(match: MatchResult, now: ZonedDateTime, time: LocalTime): LocalDate {
            val today = now.toLocalDate()
            val text = match.value.lowercase()
            return when (text) {
                "今天",
                "今日",
                "今晚",
                "today",
                "tonight" -> today
                "明天",
                "明日",
                "明晚",
                "明早",
                "tomorrow" -> today.plusDays(1)
                "大后天" -> today.plusDays(3)
                "后天",
                "day after tomorrow",
                "the day after tomorrow" -> today.plusDays(2)
                else -> {
                    if ('-' in text) {
                        val (year, month, day) = text.split('-').map(String::toInt)
                        return LocalDate.of(year, month, day)
                    }
                    if ('月' in text) {
                        val year = match.groupValues[1].toIntOrNull()
                        val month = match.groupValues[2].toInt()
                        val day = match.groupValues[3].toInt()
                        val y =
                            year
                                ?: if (
                                    month < today.monthValue ||
                                        month == today.monthValue && day < today.dayOfMonth
                                )
                                    today.year + 1
                                else today.year
                        return LocalDate.of(y, month, day)
                    }
                    val index = "一二三四五六日".indexOf(text.last().let { if (it == '天') '日' else it })
                    val day =
                        if (index >= 0) index + 1
                        else DayOfWeek.valueOf(text.substringAfterLast(' ').uppercase()).value
                    val candidate = today.plusDays((day - today.dayOfWeek.value).toLong())
                    when {
                        text.startsWith("下") || text.startsWith("next ") -> candidate.plusWeeks(1)
                        text.startsWith("本") || text.startsWith("这") || text.startsWith("this ") ->
                            candidate
                        !candidate.atTime(time).atZone(now.zone).isAfter(now) ->
                            candidate.plusWeeks(1)
                        else -> candidate
                    }
                }
            }
        }

        private val weatherCity =
            Regex(
                """(?:^|如果|要是|当|若|查询|[，,])(?:今天|明天|今日|每日|每天|明早|明晚)?(?:如果|要是|当|若|查询)?([\p{IsHan}]{2,10}?)(?:的)?(?:降水|下雨|降雨|有雨|高温|温差|气温|最高温)"""
            )
        private val englishCity =
            Regex(
                """(?i)\b(?:rain(?:s|y|fall|ing)?|precipitation|weather|forecast|heat|temperature|high|temperature change)\s+(?:in|for)\s+([a-z][a-z .'-]{1,35}?)(?=$|[,?!]|\s+(?:is|will|has|at|to|reaches|above|below|today|tomorrow|every|daily|this|remind|if|then|on|rain|weather|temperature)\b)"""
            )
        private val trigger =
            Regex(
                """(?i)提醒我|设置提醒|创建提醒|定时提醒|天气提醒|降雨提醒|高温提醒|日历提醒|提醒列表|我的提醒|主动服务|\b(?:remind me|set a reminder|my reminders|weather alerts)\b"""
            )

        fun applies(raw: String): Boolean {
            val begin = trigger.find(raw)?.range?.first ?: return false
            // A quoted reminder inside a draft still belongs to the message editor.
            return !Regex("""(?i)微信|短信|回复|发给|发消息|\b(?:reply|sms|wechat|send a message)\b""")
                .containsMatchIn(raw.take(begin))
        }

        fun parse(raw: String, city: String, now: ZonedDateTime): ReminderDraft? {
            val text = raw.trim().trimEnd('。', '.')
            if (
                !applies(text) ||
                    Regex(
                            """(?i)取消|关闭|停用|列表|我的提醒|主动服务|日历提醒|不要|\b(?:never|cancel|disable|my reminders|don['’]t)\b"""
                        )
                        .containsMatchIn(text)
            )
                return null
            val parsed = time.find(text)
            val interval = relative.find(text)
            val ambiguous =
                parsed?.next() != null ||
                    interval?.next() != null ||
                    (interval != null && parsed != null)
            val hour = parsed?.let { Actions.number(it.groupValues[2]) }
            val minute =
                parsed?.let {
                    if (it.groupValues[3].isNotBlank()) 30
                    else
                        Actions.number(
                            it.groupValues[4].ifEmpty { it.groupValues[5] }.ifEmpty { "0" }
                        )
                }
            val period =
                parsed
                    ?.let { it.groupValues[1].ifEmpty { it.groupValues[6].lowercase() } }
                    .orEmpty()
            val actual =
                when {
                    hour == null || hour !in 0..23 || minute == null || minute !in 0..59 -> null
                    period.isNotBlank() && hour !in 1..12 -> null
                    hour == 12 && period in setOf("晚上", "今晚", "明晚") -> 0
                    period in setOf("下午", "晚上", "今晚", "明晚", "pm") -> hour % 12 + 12
                    period == "中午" && hour in 1..11 -> hour + 12
                    hour == 12 && period in setOf("凌晨", "上午", "am") -> 0
                    else -> hour
                }
            val delta =
                interval?.let { match ->
                    val value =
                        Actions.number(match.groupValues[1].ifEmpty { match.groupValues[3] })
                    val hours =
                        match.groupValues[2] == "小时" ||
                            match.groupValues[4].startsWith("hour", true)
                    value?.times(if (hours) 60 else 1)?.takeIf { it in 1..1439 }
                }
            val next =
                now.toLocalTime().plusMinutes(delta?.toLong() ?: 10).withSecond(0).withNano(0)
            val at = if (actual != null && minute != null) LocalTime.of(actual, minute) else next
            val daily = Regex("""(?i)每天|每日|every day|daily""").containsMatchIn(text)
            val day = calendar.find(text)
            val chosen = day?.let { runCatching { targetDay(it, now, at) }.getOrNull() }
            val invalidDate =
                unsupportedDate.containsMatchIn(text) ||
                    day != null &&
                        (day.next() != null ||
                            interval != null ||
                            chosen == null ||
                            chosen.isBefore(now.toLocalDate()) ||
                            chosen.year > 9999)
            val tomorrow =
                !invalidDate && day?.value?.lowercase() in setOf("明天", "明日", "明早", "明晚", "tomorrow")
            val date = if (tomorrow || invalidDate) null else chosen
            val type =
                when {
                    Regex("""(?i)温差|降温|气温变化|temperature change""").containsMatchIn(text) ->
                        RuleType.CHANGE
                    Regex(
                            """(?i)高温|炎热|最高温|气温.{0,5}(?:达到|超过|高于)|\b(?:heat alert|high temperature|temperature reaches)\b"""
                        )
                        .containsMatchIn(text) -> RuleType.HEAT
                    Regex("""(?i)下雨|降雨|降水|有雨|\brain(?:s|y|fall|ing)?\b""").containsMatchIn(text) ->
                        RuleType.RAIN
                    else -> RuleType.TIME
                }
            val threshold =
                Regex(
                        """(?i)(?:百分之\s*([零〇一二两三四五六七八九十百0-9]{1,6})|([零〇一二两三四五六七八九十百0-9]{1,6})\s*(?:%|％|度|℃|°C|percent|degrees))"""
                    )
                    .find(text)
                    ?.let { match ->
                        Actions.number(match.groupValues[1].ifBlank { match.groupValues[2] })
                    }
            val condition =
                text.replace(calendar, "").replace(time, "").replace(relative, "").trim()
            val requestedCity =
                if (type == RuleType.TIME) null
                else {
                    val zh =
                        weatherCity
                            .find(condition)
                            ?.groupValues
                            ?.get(1)
                            ?.removeSuffix("市")
                            ?.takeUnless {
                                Regex("(?i)如果|要是|查询|提醒我|每天|明天|现在|今天|若|当地|本地|这里|有|出现|早上|晚上|当日|每日")
                                    .containsMatchIn(it)
                            }
                    val en = englishCity.find(condition)?.groupValues?.get(1)?.trim()
                    (zh ?: en)?.takeIf(AssistantRouter::validCity)
                }
            val note =
                text
                    .substringAfter("提醒我", "")
                    .removePrefix("今天")
                    .removePrefix("明天")
                    .removePrefix("每天")
                    .ifBlank {
                        Regex("""(?i)\bto\s+(.+)""").find(text)?.groupValues?.get(1).orEmpty()
                    }
                    .replace(time, "")
                    .replace(relative, "")
                    .replace(calendar, "")
                    .replace(Regex("""(?i)\s+(?:at|every day|tomorrow|daily)\s*$"""), "")
                    .trim()
                    .trim('，', ',', '：', ':')
                    .take(100)
            return ReminderDraft(
                type,
                note,
                at,
                daily,
                tomorrow,
                requestedCity ?: city,
                threshold,
                ambiguous || actual == null && delta == null,
                date = date,
                needsDate = invalidDate,
            )
        }
    }
}
