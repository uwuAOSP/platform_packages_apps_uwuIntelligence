/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal data class Forecast
@JvmOverloads
constructor(
    val city: String,
    val day: Int,
    val weekly: Boolean = false,
    val hour: Int? = null,
    val endHour: Int? = hour,
    val overnight: Boolean = false,
) {
    init {
        require(day in 0..6)
        if (hour == null) require(endHour == null && !overnight)
        else {
            require(!weekly && hour in 0..23 && endHour != null && endHour in 0..23)
            if (overnight) require(day < 6 && endHour < hour) else require(endHour >= hour)
        }
    }
}

internal object Weather {
    private val topic =
        Regex(
            "天气预报|天气|气温|温度|降雨概率|降水概率|会不会下[雨雪]|会下[雨雪]吗|下不下[雨雪]|下[雨雪]吗|有雨吗|(?:要不要|需不需要|需要|要|用不用|用)?带伞吗?|冷不冷|热不热|会冷吗|会热吗|冷吗|热吗|几度|多少度|weather|forecast",
            RegexOption.IGNORE_CASE,
        )
    private val dates =
        Regex("大后天|今天|今日|现在|当前|明天|明日|后天|今晚|一周|七天|7天|未来|today|tomorrow", RegexOption.IGNORE_CASE)
    private val cityName = Regex("[\\p{L} .'-]{1,36}")
    private val prefix =
        Regex(
            "^(?:请问一下|请问|请|麻烦你|麻烦|能不能|可以|帮我|给我|看一下|看下|看看|查一下|查下|查询一下|查询|查查|查|告诉我|那么|那|我想知道|我想问一下|我想问|what's the |how is the |what is the )+"
        )
    private val unrelated =
        Regex(
            "你好|算了|取消|不用了|聊天|谢谢|继续|讲个|说说|几点|几号|星期|你|我|什么|怎么做|为什么|然后|再见|例子|简单一点|笑话|故事|推荐|心情|喜欢|帮忙|^(hi|hello|thanks)$"
        )
    private val nonForecast =
        Regex(
            "为什么|原理|怎么形成|如何形成|怎么写|作文|翻译|解释|讲个|笑话|故事|心情|手机温度|电池温度|体温|水温|空调|烤箱|发烧|温度计|天气软件|天气应用|天气预报员|气温变化的原因"
        )
    private val relativePlace =
        setOf(
            "这里",
            "我这边",
            "这边",
            "我这里",
            "本地",
            "当地",
            "附近",
            "我这",
            "我所在城市",
            "我所在的城市",
            "我所在地区",
            "我所在的位置",
            "当前位置",
            "这儿",
            "我这儿",
            "外面",
            "室外",
            "现在",
            "本市",
            "here",
            "near me",
            "my location",
            "所在城市",
            "这",
        )
    private val dateOnly =
        Regex("(?:那|那么)?(?:今天|明天|后天|大后天|一周|未来一周|未来七天|未来7天|today|tomorrow)(?:呢|怎么样|如何)?")
    private val candidate = Regex("[一-龥]{2,8}|[a-zA-Z .'-]{2,36}")

    fun parse(text: String, last: Forecast?, waiting: Boolean): Forecast? {
        val q =
            text
                .trim()
                .trimEnd('？', '?', '。', '！', '!')
                .lowercase()
                .replace(Regex("(?<=[一-龥])\\s+(?=[一-龥])"), "")
        if (
            q.isEmpty() ||
                nonForecast.containsMatchIn(q) ||
                Regex(
                        """\b(?:and|if|then|unless|timer|alarm|set|open|please send)\b|倒计时|闹钟|并且|再打开|再设置|之后|然后|并发|比较|对比|总结|概括"""
                    )
                    .containsMatchIn(q) ||
                q.contains(Regex("^(?:请|请问|帮我|给我|麻烦你)*(?:打开|启动|搜索|搜一下|运行|进入|用浏览器|在浏览器)"))
        )
            return null
        val explicit = topic.containsMatchIn(q)
        val follow = last != null && (dateOnly.matches(q) || q.endsWith("呢") && q.length <= 9)
        if (!explicit && !follow && !waiting) return null
        if (!explicit && unrelated.containsMatchIn(q)) return null
        // Strip the topic first so the end of 昆明 and the start of 天气 never form 明天.
        val body = q.replaceFirst(prefix, "").replace(topic, " ")
        val hasDate = dates.containsMatchIn(body)
        val week =
            body.contains(Regex("一周|七天|7天")) || (!hasDate && !explicit && last?.weekly == true)
        val day =
            when {
                "大后天" in body -> 3
                "后天" in body -> 2
                "明天" in body || "明日" in body || "tomorrow" in body -> 1
                !hasDate && (waiting || follow || explicit && !q.contains("天气")) -> last?.day ?: 0
                else -> 0
            }
        val city =
            body
                .replace(dates, "")
                .replace(
                    Regex(
                        "出门|出行|怎么样|如何|是多少|多少|好不好|怎么[样]?|怎样|好么|好吗|的|呢|呀|啊|吗|吧|一下|预报|情况|帮我看看|帮我查查|[，,]"
                    ),
                    "",
                )
                .trim()
                .removePrefix("like ")
                .removePrefix("in ")
                .removePrefix("for ")
                .removeSuffix("市")
                .trim()
        val local = city in relativePlace
        if (
            city.isNotEmpty() &&
                !local &&
                (!cityName.matches(city) ||
                    !candidate.matches(city) ||
                    unrelated.containsMatchIn(city))
        )
            return null
        if (!explicit && !hasDate && city.isEmpty()) return null
        val name = if (local || city.isEmpty()) last?.city.orEmpty() else city
        return Forecast(name, day, week)
    }

    private fun fetch(call: RequestCall, url: String): JSONObject {
        val conn = URI(url).toURL().openConnection() as HttpsURLConnection
        try {
            call.attach(conn)
            conn.connectTimeout = 5800
            conn.readTimeout = 7500
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "uwuAssistant/1.0")
            check(conn.responseCode == 200)
            return conn.inputStream.bufferedReader().use { input ->
                val out = StringBuilder()
                val buf = CharArray(2048)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    require(out.length + n <= 131072)
                    out.append(buf, 0, n)
                }
                JSONObject(out.toString())
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun condition(code: Int) =
        assistantText(
            when (code) {
                0 -> R.string.weather_clear
                1 -> R.string.weather_mainly_clear
                2 -> R.string.weather_cloudy
                3 -> R.string.weather_overcast
                45,
                48 -> R.string.weather_fog
                51,
                53,
                55 -> R.string.weather_drizzle
                56,
                57,
                66,
                67 -> R.string.weather_freezing_rain
                61 -> R.string.weather_light_rain
                63 -> R.string.weather_rain
                65 -> R.string.weather_heavy_rain
                71,
                73,
                75,
                77 -> R.string.weather_snow
                80,
                81,
                82 -> R.string.weather_showers
                85,
                86 -> R.string.weather_snow_showers
                95,
                96,
                99 -> R.string.weather_thunderstorm
                else -> R.string.weather_unknown
            }
        )

    private data class Report(
        val name: String,
        val language: String,
        val label: String,
        val data: JSONObject,
        val fetched: Long,
    ) {
        fun current() =
            LocalDate.now(ZoneId.of(data.getString("timezone"))).toString() ==
                data.getJSONObject("daily").getJSONArray("time").getString(0)
    }

    @Volatile private var recent: Report? = null

    private fun load(request: Forecast, call: RequestCall): Report {
        if (!AssistantRouter.validCity(request.city)) throw UnknownCity()
        val language = if (Locale.getDefault().language == "zh") "zh" else "en"
        recent
            ?.takeIf {
                it.name == request.city &&
                    it.language == language &&
                    android.os.SystemClock.elapsedRealtime() - it.fetched in 0L until 600_000L &&
                    it.current()
            }
            ?.let {
                return it
            }
        val name = URLEncoder.encode(request.city, "UTF-8")
        val places =
            fetch(
                call,
                "https://geocoding-api.open-meteo.com/v1/search?name=$name&count=5&language=$language&format=json",
            )
        val place = places.optJSONArray("results")?.optJSONObject(0) ?: throw UnknownCity()
        val lat = place.getDouble("latitude")
        val lon = place.getDouble("longitude")
        val data =
            fetch(
                call,
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code,apparent_temperature&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&hourly=temperature_2m,apparent_temperature,precipitation_probability,weather_code,wind_speed_10m&timezone=auto&forecast_days=7",
            )
        val city = place.getString("name")
        val region =
            place.optString("admin1").takeUnless {
                it.isBlank() || it.removeSuffix("市") == city.removeSuffix("市")
            }
        val label = listOfNotNull(region, city).joinToString(" · ")
        val report =
            Report(request.city, language, label, data, android.os.SystemClock.elapsedRealtime())
        check(report.current())
        recent = report
        return report
    }

    class UnknownCity : Exception()

    // Match local timestamps rather than indexing day*24 across daylight-saving boundaries.
    fun hourly(data: JSONObject, request: Forecast): String {
        val dates = data.getJSONObject("daily").getJSONArray("time")
        val date = dates.getString(request.day)
        val tomorrow = if (request.overnight) dates.getString(request.day + 1) else null
        val hourly = data.getJSONObject("hourly")
        val times = hourly.getJSONArray("time")
        val start = requireNotNull(request.hour)
        val end = requireNotNull(request.endHour)
        val rows = mutableListOf<String>()
        for (i in 0 until times.length()) {
            val timestamp = times.getString(i)
            val hour = timestamp.substring(11, 13).toInt()
            val included =
                when (timestamp.take(10)) {
                    date -> hour >= start && (request.overnight || hour <= end)
                    tomorrow -> hour <= end
                    else -> false
                }
            if (!included) continue
            val temp = hourly.getJSONArray("temperature_2m").optDouble(i)
            if (!temp.isFinite()) continue
            val feels = hourly.getJSONArray("apparent_temperature").optDouble(i)
            val wind = hourly.getJSONArray("wind_speed_10m").optDouble(i)
            val chance = hourly.getJSONArray("precipitation_probability").optInt(i, -1)
            val code = hourly.getJSONArray("weather_code").optInt(i, -1)
            rows.add(
                buildString {
                    if (request.overnight) append(timestamp.substring(5, 10)).append(" ")
                    append(timestamp.takeLast(5))
                        .append("  ")
                        .append(condition(code))
                        .append("  ${temp}°C")
                    if (chance in 0..100)
                        append("  ").append(assistantText(R.string.weather_chance, chance))
                    if (start == end) {
                        if (feels.isFinite())
                            append("\n").append(assistantText(R.string.weather_feels, feels))
                        if (wind.isFinite())
                            append("  ").append(assistantText(R.string.weather_wind, wind))
                    }
                }
            )
        }
        return rows.joinToString("\n").ifEmpty { assistantText(R.string.weather_no_hourly) }
    }

    data class Observation
    @JvmOverloads
    constructor(
        val text: String,
        val dailyChance: Int?,
        val high: Double? = null,
        val tomorrowHigh: Double? = null,
    )

    // optInt coerces strings and truncates fractions. Only a measured whole percent
    // may decide whether to run a phone action.
    fun dailyChance(daily: JSONObject, day: Int): Int? {
        val value =
            daily.optJSONArray("precipitation_probability_max")?.opt(day) as? Number ?: return null
        val percent = value.toDouble()
        return percent.toInt().takeIf { it in 0..100 && it.toDouble() == percent }
    }

    fun query(request: Forecast, call: RequestCall): String = observe(request, call).text

    fun observe(request: Forecast, call: RequestCall): Observation {
        val report = load(request, call)
        val daily = report.data.getJSONObject("daily")
        val current = report.data.getJSONObject("current")
        val text = buildString {
            append(report.label)
                .append("  ·  ")
                .append(
                    when {
                        request.weekly -> assistantText(R.string.weather_week)
                        request.day == 0 -> assistantText(R.string.weather_today)
                        request.day == 1 -> assistantText(R.string.weather_tomorrow)
                        request.day == 2 -> assistantText(R.string.weather_two_days)
                        request.day == 3 -> assistantText(R.string.weather_three_days)
                        else -> daily.getJSONArray("time").getString(request.day)
                    }
                )
            if (request.hour != null) {
                append("  ·  ")
                    .append(daily.getJSONArray("time").getString(request.day).takeLast(5))
                append("\n").append(hourly(report.data, request))
                append("\n").append(assistantText(R.string.weather_local_time))
                return@buildString
            }
            if (request.day == 0 && !request.weekly) {
                append("\n")
                    .append(
                        assistantText(
                            R.string.weather_now,
                            condition(current.getInt("weather_code")),
                            current.getDouble("temperature_2m"),
                            current.getDouble("apparent_temperature"),
                        )
                    )
            }
            for (i in if (request.weekly) 0..6 else request.day..request.day) {
                val low = daily.getJSONArray("temperature_2m_min").getDouble(i)
                val high = daily.getJSONArray("temperature_2m_max").getDouble(i)
                val chance = dailyChance(daily, i) ?: -1
                val code = daily.getJSONArray("weather_code").getInt(i)
                append(
                    "\n${daily.getJSONArray("time").getString(i).takeLast(5)}  ${condition(code)}  ${assistantText(R.string.weather_range, low, high)}"
                )
                if (chance in 0..100)
                    append("  ").append(assistantText(R.string.weather_chance, chance))
                if (!request.weekly) {
                    if (chance >= 40 || code >= 51)
                        append("\n").append(assistantText(R.string.weather_umbrella))
                    else if (chance in 0..39)
                        append("\n").append(assistantText(R.string.weather_low_rain))
                }
            }
            append("\n")
                .append(
                    assistantText(R.string.weather_source, current.getString("time").takeLast(5))
                )
        }
        // A daily maximum is not evidence for an individual hour or an entire week.
        val chance =
            if (request.weekly || request.hour != null) null else dailyChance(daily, request.day)
        fun high(day: Int): Double? =
            (daily.optJSONArray("temperature_2m_max")?.opt(day) as? Number)
                ?.toDouble()
                ?.takeIf(Double::isFinite)
        return if (request.weekly || request.hour != null) Observation(text, chance)
        else Observation(text, chance, high(request.day), high(request.day + 1))
    }
}
