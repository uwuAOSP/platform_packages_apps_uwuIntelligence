/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

internal class AppError(val reason: String) : Exception()

internal object AppControl {
    private val known =
        mapOf(
                "谷歌地图|谷歌地图导航|googlemaps|maps" to "com.google.android.apps.maps",
                "电话|拨号|拨号盘|拨号器|phone|dialer" to "com.google.android.dialer",
                "联系人|通讯录|contacts" to "com.google.android.contacts",
                "短信|信息|消息|sms|messages" to "com.google.android.apps.messaging",
                "谷歌商店|应用商店|play商店|googleplay|playstore|googleplaystore" to "com.android.vending",
                "谷歌邮箱|邮箱|gmail" to "com.google.android.gm",
                "油管|youtube" to "com.google.android.youtube",
                "录音机|录音" to "com.google.android.apps.recorder",
                "计算器|计算机|calculator" to "com.google.android.calculator",
                "相册|图库|照片|谷歌相册|photos|googlephotos" to "com.google.android.apps.photos",
                "浏览器|谷歌浏览器|chrome|googlechrome|browser" to "com.android.chrome",
                "日历|calendar|谷歌日历" to "com.google.android.calendar",
                "时钟|clock" to "com.google.android.deskclock",
                "文件|文件管理|文件管理器|files" to "com.google.android.documentsui",
                "音乐|音乐播放器" to "com.android.music",
                "天气|天气预报" to "com.google.android.apps.weather",
                "哔哩哔哩|b站|bilibili" to "tv.danmaku.bili",
                "微信|wechat" to WECHAT,
                "星穹铁道|崩铁|崩坏星穹铁道" to "com.miHoYo.hkrpg",
                "支付宝|alipay" to "com.eg.android.AlipayGphone",
                "抖音" to "com.ss.android.ugc.aweme",
                "网易云|网易云音乐|neteasecloudmusic|cloudmusic" to MusicControl.NETEASE,
                "淘宝|taobao" to "com.taobao.taobao",
                "京东|jd|jd.com" to "com.jingdong.app.mall",
                "百度地图|baidumaps" to "com.baidu.BaiduMap",
                "高德|高德地图|amap" to "com.autonavi.minimap",
            )
            .flatMap { (keys, pkg) -> keys.split('|').map { it to pkg } }
            .toMap()

    private val separators = Regex("[\\s·:：-]")

    private fun normalize(text: String) = text.lowercase().replace(separators, "")

    fun resolve(context: Context, name: String): ComponentName {
        val pm = context.packageManager
        val key = normalize(name)
        val pkg = known[key]
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        if (pkg != null) {
            val match =
                pm.queryIntentActivities(Intent(launcher).setPackage(pkg), 0)
                    .firstOrNull {
                        it.activityInfo.exported &&
                            it.activityInfo.packageName == pkg &&
                            pkg != context.packageName
                    }
                    ?.activityInfo
            if (match != null) return ComponentName(pkg, match.name)
            // Never resolve messaging or music commands to a lookalike app by its display name.
            if (pkg == WECHAT || pkg == MusicControl.NETEASE)
                throw AppError(context.getString(R.string.task_app_missing, name))
        }

        val matches =
            pm.queryIntentActivities(launcher, 0)
                .asSequence()
                .filter {
                    it.activityInfo.exported &&
                        it.activityInfo.packageName != context.packageName &&
                        normalize(it.loadLabel(pm).toString()) == key
                }
                .distinctBy { it.activityInfo.packageName }
                .take(2)
                .toList()
        if (matches.size > 1) throw AppError(context.getString(R.string.task_app_ambiguous))
        val app =
            matches.firstOrNull()?.activityInfo
                ?: throw AppError(context.getString(R.string.task_app_missing, name))
        return ComponentName(app.packageName, app.name)
    }

    fun launch(context: Context, component: ComponentName) {
        context.startTaskActivity(
            Intent.makeMainActivity(component)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
        )
    }

    fun local(text: String): Command? {
        val q = text.trim().trimEnd('。', '！', '!').replaceFirst(Regex("^(请|帮我|麻烦你|给我)+"), "")
        if (
            q.lowercase() in
                listOf("回到桌面", "返回桌面", "回桌面", "回到主页", "显示桌面", "go home", "go to home screen")
        )
            return home()
        Regex("(?i)(?:open|show) (app info|notification settings) for (.{1,35})")
            .matchEntire(q)
            ?.let {
                val (kind, name) = it.destructured
                return details(name, kind.equals("notification settings", ignoreCase = true))
            }
        Regex("(?:打开一下|打开|查看一下|查看|管理|进入)(.{1,35}?)(?:的)?(应用信息|应用详情|通知设置|权限设置|应用设置)")
            .matchEntire(q)
            ?.let {
                val (name, kind) = it.destructured
                val notices = kind == "通知设置"
                return details(name, notices)
            }
        Regex(
                "(?:在|用|打开)(哔哩哔哩|B站|淘宝|京东|浏览器|Chrome|高德地图|百度地图|谷歌地图|地图)(?:里|中|上)?(?:搜索一下|搜索|搜一下|搜)(.{1,120})",
                RegexOption.IGNORE_CASE,
            )
            .matchEntire(q)
            ?.let {
                val (name, query) = it.destructured
                return search(name, query)
            }
        return null
    }

    fun home(): Command {
        return Command(commandLabel(R.string.task_home)) {
            it.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun details(name: String, notices: Boolean): Command {
        val label =
            commandLabel(
                if (notices) R.string.task_app_notifications else R.string.task_app_info,
                name,
            )
        return Command(label, name) { context ->
            val pkg = targetApp.packageName
            val intent =
                if (notices)
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                else
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", pkg, null),
                    )
            context.startTaskActivity(intent)
        }
    }

    fun search(name: String, query: String): Command? {
        if (MusicControl.supports(name)) return MusicControl.search(name, query, false)
        if (query.contains(Regex("下单|付款|支付|购买|然后|并且|发给"))) return null
        val target =
            when (normalize(name)) {
                "b站",
                "bilibili",
                "哔哩哔哩" -> "https://search.bilibili.com/all?keyword="
                "taobao",
                "淘宝" -> "https://s.taobao.com/search?q="
                "jd",
                "jd.com",
                "京东" -> "https://so.m.jd.com/ware/search.action?keyword="
                "googlemaps",
                "地图",
                "谷歌地图" -> "https://www.google.com/maps/search/?api=1&query="
                "baidumaps",
                "百度地图" -> "https://map.baidu.com/search/"
                "amap",
                "高德地图" -> "https://uri.amap.com/search?keyword="
                "browser",
                "浏览器",
                "chrome" -> "https://www.bing.com/search?q="
                else -> return null
            }
        return Command(
            commandLabel(R.string.task_app_search, name, query),
            name,
            spec = ActionSpec(Capability.SEARCH, argument = query),
        ) { context ->
            val pkg = targetApp.packageName
            val intent =
                Intent(Intent.ACTION_VIEW, Uri.parse(target + Uri.encode(query))).setPackage(pkg)
            if (intent.resolveActivity(context.packageManager) == null)
                throw AppError(context.getString(R.string.task_app_search_unsupported, name))
            context.startTaskActivity(intent)
        }
    }
}
