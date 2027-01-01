/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.assistant

import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import org.json.JSONObject

internal object Actions {
    private val destinations =
        mapOf(
            "camera" to (R.string.action_camera to MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            "video" to (R.string.action_video to MediaStore.INTENT_ACTION_VIDEO_CAMERA),
            "settings" to (R.string.action_settings to Settings.ACTION_SETTINGS),
            "display" to (R.string.action_display to Settings.ACTION_DISPLAY_SETTINGS),
            "sound" to (R.string.action_sound to Settings.ACTION_SOUND_SETTINGS),
            "battery" to (R.string.action_battery to Settings.ACTION_BATTERY_SAVER_SETTINGS),
            "apps" to (R.string.action_apps to Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
            "alarms" to (R.string.action_alarms to AlarmClock.ACTION_SHOW_ALARMS),
            "location" to (R.string.action_location to Settings.ACTION_LOCATION_SOURCE_SETTINGS),
            "network" to (R.string.action_network to Settings.ACTION_WIRELESS_SETTINGS),
            "accessibility" to
                (R.string.action_accessibility to Settings.ACTION_ACCESSIBILITY_SETTINGS),
        )
    private val aliases =
        mapOf(
            "相机" to "camera",
            "camera" to "camera",
            "录像" to "video",
            "设置" to "settings",
            "系统设置" to "settings",
            "settings" to "settings",
            "显示设置" to "display",
            "声音设置" to "sound",
            "电池设置" to "battery",
            "应用管理" to "apps",
            "闹钟" to "alarms",
            "闹钟列表" to "alarms",
            "定位设置" to "location",
            "网络设置" to "network",
            "无障碍设置" to "accessibility",
            "wifi设置" to "wifi",
            "无线网络设置" to "wifi",
            "蓝牙设置" to "bluetooth",
            "videocamera" to "video",
            "systemsettings" to "settings",
            "displaysettings" to "display",
            "soundsettings" to "sound",
            "batterysettings" to "battery",
            "appsettings" to "apps",
            "alarms" to "alarms",
            "locationsettings" to "location",
            "networksettings" to "network",
            "accessibilitysettings" to "accessibility",
            "wifisettings" to "wifi",
            "bluetoothsettings" to "bluetooth",
        )

    fun parse(j: JSONObject): Command? {
        val action = j.optString("action")
        destinations[action]?.let { (label, intent) ->
            val kind =
                if (
                    action in
                        setOf(
                            "settings",
                            "display",
                            "sound",
                            "battery",
                            "apps",
                            "alarms",
                            "network",
                        )
                )
                    Capability.SETTINGS
                else Capability.REVIEW
            return Command(commandLabel(label), spec = ActionSpec(kind, intent, action)) {
                open(it, Intent(intent))
            }
        }
        return when (action) {
            "torch_on",
            "torch_off" -> {
                val on = action == "torch_on"
                Command(
                    commandLabel(if (on) R.string.action_torch_on else R.string.action_torch_off),
                    staysInPanel = true,
                    spec = ActionSpec(Capability.LIGHT, argument = on.toString()),
                ) {
                    val manager = it.getSystemService(CameraManager::class.java)!!
                    val id =
                        manager.cameraIdList.first { id ->
                            val info = manager.getCameraCharacteristics(id)
                            info[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true &&
                                info[CameraCharacteristics.LENS_FACING] ==
                                    CameraCharacteristics.LENS_FACING_BACK
                        }
                    manager.setTorchMode(id, on)
                }
            }
            "search" -> {
                val query = (j.opt("query") as? String)?.trim() ?: return null
                if (query.length !in 1..180 || query.any { it.isISOControl() }) return null
                Command(
                    commandLabel(R.string.action_search, query),
                    spec = ActionSpec(Capability.SEARCH, Intent.ACTION_VIEW, query),
                ) {
                    val uri =
                        android.net.Uri.parse("https://www.bing.com/search")
                            .buildUpon()
                            .appendQueryParameter("q", query)
                            .build()
                    open(it, Intent(Intent.ACTION_VIEW, uri))
                }
            }
            "photo",
            "selfie" ->
                Command(
                    commandLabel(
                        if (action == "selfie") R.string.action_selfie else R.string.action_photo
                    )
                ) {
                    it.startActivity(
                        Intent(it, PhotoActivity::class.java).putExtra("front", action == "selfie")
                    )
                }
            "alarm" -> {
                val hour = j.opt("hour") as? Int ?: return null
                val minute = j.opt("minute") as? Int ?: return null
                if (hour !in 0..23 || minute !in 0..59) return null
                Command(
                    commandLabel(R.string.action_alarm, hour, minute),
                    spec =
                        ActionSpec(Capability.ALARM, AlarmClock.ACTION_SET_ALARM, "$hour:$minute"),
                ) {
                    open(
                        it,
                        Intent(AlarmClock.ACTION_SET_ALARM)
                            .putExtra(AlarmClock.EXTRA_HOUR, hour)
                            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
                    )
                }
            }
            "home" -> AppControl.home()
            "app_info",
            "app_notifications",
            "app_search",
            "launch" -> {
                val name = (j.opt("name") as? String)?.trim() ?: return null
                if (name.length !in 1..48 || name.any { it.isISOControl() }) return null
                when (action) {
                    "app_search" -> {
                        val query = (j.opt("query") as? String)?.trim() ?: return null
                        if (query.length !in 1..120 || query.any { it.isISOControl() }) return null
                        AppControl.search(name, query)
                    }
                    "launch" ->
                        Command(
                            commandLabel(R.string.action_app, name),
                            name,
                            spec = ActionSpec(Capability.LAUNCH),
                        ) {
                            AppControl.launch(it, targetApp)
                        }
                    else -> AppControl.details(name, action == "app_notifications")
                }
            }
            "music_play" ->
                MusicControl.search(
                    (j.opt("name") as? String)?.trim() ?: return null,
                    (j.opt("query") as? String)?.trim() ?: return null,
                    true,
                    if (j.has("artist")) (j.opt("artist") as? String)?.trim() ?: return null else "",
                )
            "media" -> {
                if (j.has("name"))
                    return MusicControl.transport(
                        (j.opt("name") as? String)?.trim() ?: return null,
                        j.optString("key"),
                    )
                val key =
                    when (j.optString("key")) {
                        "play" -> 126
                        "pause" -> 127
                        "next" -> 87
                        "previous" -> 88
                        else -> return null
                    }
                Command(
                    commandLabel(
                        when (key) {
                            126 -> R.string.action_play
                            127 -> R.string.action_pause
                            87 -> R.string.action_next
                            else -> R.string.action_previous
                        }
                    ),
                    staysInPanel = true,
                    spec = ActionSpec(Capability.MEDIA, argument = j.optString("key")),
                ) {
                    val audio = it.getSystemService(android.media.AudioManager::class.java)!!
                    for (event in 0..1) audio.dispatchMediaKeyEvent(
                        android.view.KeyEvent(event, key)
                    )
                }
            }
            else -> null
        }
    }

    fun number(word: String): Int? {
        if (word == "一百") return 100
        word.toIntOrNull()?.let {
            return it
        }
        val digits =
            word
                .replace('两', '二')
                .replace('〇', '零')
                .map {
                    if (it == '十') '十'
                    else
                        "零一二三四五六七八九".indexOf(it).let { d ->
                            if (d < 0) return null
                            d.digitToChar()
                        }
                }
                .joinToString("")
        if ('十' !in digits) return digits.toIntOrNull()
        if (!Regex("[1-9]?十[1-9]?").matches(digits)) return null
        return (digits.substringBefore('十').toIntOrNull() ?: 1) * 10 +
            (digits.substringAfter('十').toIntOrNull() ?: 0)
    }

    fun local(text: String): Command? {
        val politeQuestion = Regex("^(?:能不能|能否|可不可以|可以|你能)").containsMatchIn(text.trim())
        val cleaned =
            text
                .trim()
                .trimEnd('。', '！', '!', '.', '？', '?', '，', ',')
                .replaceFirst(Regex("(?i)^please +"), "")
                .replaceFirst(
                    Regex("^(?:能不能|能否|可不可以|可以|你能|请你|请|麻烦你|麻烦|帮我|给我|替我|我想要|我想)+[，, ]*"),
                    "",
                )
                .replaceFirst(Regex("[，, ]*(?:好不好|好不好啊|好吗|可以吗|行吗|行不行|谢谢你|谢谢|吧|呀|一下吧)$"), "")
                .trim()
        val phrase = if (politeQuestion) cleaned.removeSuffix("吗") else cleaned
        val request =
            Regex("^(?:把|将)(.{1,40}?)(?:给我)?(?:打开一下|打开|启动)$").matchEntire(phrase)?.let {
                "打开" + it.groupValues[1]
            } ?: phrase
        ScreenGoal.local(request)?.let {
            return it
        }
        AppControl.local(request)?.let {
            return it
        }
        val q = request.lowercase().replace(" ", "")
        val j = JSONObject()
        fun action(key: String) = Command.parse(j.put("action", key).toString())
        when (q) {
            "打开手电筒",
            "开启手电筒",
            "开手电",
            "打开闪光灯",
            "turnontheflashlight",
            "turnonflashlight" -> return action("torch_on")
            "关闭手电筒",
            "关掉手电筒",
            "关手电",
            "关闭闪光灯",
            "turnofftheflashlight",
            "turnoffflashlight" -> return action("torch_off")
            "拍照",
            "拍个照",
            "拍张照",
            "拍一张照",
            "拍张照片",
            "拍一张照片",
            "照相",
            "takeaphoto",
            "takeapicture" -> return action("photo")
            "自拍",
            "拍张自拍",
            "拍个自拍",
            "takeaselfie" -> return action("selfie")
            "下一首",
            "nexttrack",
            "nextsong" -> j.put("key", "next")
            "上一首",
            "previoustrack",
            "previoussong" -> j.put("key", "previous")
            "暂停播放",
            "pauseplayback",
            "pausemusic" -> j.put("key", "pause")
            "继续播放",
            "resumeplayback",
            "resumemusic" -> j.put("key", "play")
        }
        if (j.has("key")) return action("media")
        Regex("(?i)(?:set|start) (?:a )?timer for ([0-9]{1,5}) (seconds?|minutes?|hours?)")
            .matchEntire(request)
            ?.let {
                val unit =
                    when (it.groupValues[2].first().lowercaseChar()) {
                        's' -> 1
                        'm' -> 60
                        else -> 3600
                    }
                j.put("value", it.groupValues[1].toInt() * unit)
                return action("timer")
            }
        Regex("(?i)set (?:the )?(?:media )?volume to ([0-9]{1,3})(?:%| percent)?")
            .matchEntire(request)
            ?.let {
                j.put("value", it.groupValues[1].toInt())
                return action("volume")
            }
        Regex("(?i)set (?:an )?alarm for ([0-9]{1,2}):([0-9]{2})(?: ?(am|pm))?")
            .matchEntire(request)
            ?.let {
                val (h, m, period) = it.destructured
                var hour = h.toInt()
                if (period.isNotEmpty()) {
                    if (hour !in 1..12) return null
                    hour = hour % 12 + if (period.equals("pm", true)) 12 else 0
                }
                j.put("hour", hour).put("minute", m.toInt())
                return action("alarm")
            }
        val num = "[0-9零〇一二两三四五六七八九十]{1,5}"
        val prefix = "(?:设置一个|设置|设个|设一个|开始|定个|定一个|来个)?"
        val time = "($num)(秒钟?|分钟?|小时)"
        (Regex("${prefix}(?:倒计时|计时)$time").matchEntire(q)
                ?: Regex("$prefix$time(?:的)?(?:倒计时|计时器|计时)").matchEntire(q))
            ?.let {
                val count = number(it.groupValues[1]) ?: return null
                val unit =
                    when (it.groupValues[2].first()) {
                        '秒' -> 1
                        '分' -> 60
                        else -> 3600
                    }
                j.put("value", count * unit)
                return action("timer")
            }
        Regex("(?:把)?(?:媒体)?音量(?:调到|调至|设置为|调成)?(?:百分之)?($num)[%％]?").matchEntire(q)?.let {
            j.put("value", number(it.groupValues[1]) ?: return null)
            return action("volume")
        }
        Regex("${prefix}(早上|上午|下午|晚上|凌晨|中午)?($num)(?:[:：]([0-9]{2})|点(?:(半)|($num)分?)?)(?:的)?闹钟")
            .matchEntire(q)
            ?.let {
                val (period, h, digital, half, spoken) = it.destructured
                var hour = number(h) ?: return null
                if (period.isNotEmpty()) {
                    if (hour !in 1..12) return null
                    if (hour == 12 && period in listOf("上午", "凌晨", "晚上")) hour = 0
                    else if (period in listOf("下午", "晚上", "中午") && hour < 12) hour += 12
                }
                val minute =
                    when {
                        half.isNotEmpty() -> 30
                        digital.isNotEmpty() -> digital.toInt()
                        spoken.isNotEmpty() -> number(spoken) ?: return null
                        else -> 0
                    }
                j.put("hour", hour).put("minute", minute)
                return action("alarm")
            }
        if (q.startsWith("查一下") && Weather.parse(request, null, false) != null) return null
        Regex("(?i)(?:搜索一下|搜索|查一下|搜一下|搜一搜|search (?:the web )?for )(.{1,180})")
            .matchEntire(request)
            ?.let {
                j.put("query", it.groupValues[1])
                return action("search")
            }
        Regex("(?i)(?:打开一下|打开|启动|进入|运行|调出|切换到|切到|open +|launch +)(.{1,48})")
            .matchEntire(request)
            ?.let {
                val raw =
                    it.groupValues[1]
                        .trim()
                        .replaceFirst(Regex("(?:这个应用|这个软件|这个app|应用程序|这个APP)$"), "")
                        .trim()
                val name = raw.lowercase().replace(" ", "").replace("wi-fi", "wifi")
                aliases[name]?.let {
                    return action(it)
                }
                if (
                    name.isBlank() ||
                        name.contains(
                            Regex(
                                "然后|之后|下单|购买|付款|并|搜索|查找|发给|，|。|[,？?]|再帮|播放|给我|蓝牙|wifi|手电筒|飞行模式|热点|怎么|为什么|教程|能不能|会不会|了吗|可以吗|行不行"
                            )
                        )
                )
                    return null
                j.put("name", raw)
                return action("launch")
            }
        return null
    }
}
