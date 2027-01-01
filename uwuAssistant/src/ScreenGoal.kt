/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.math.MathContext

/** Bounded, local UI vocabulary. No arbitrary gestures, scripts or model-supplied selectors. */
internal data class ScreenGoal(val kind: Kind, val value: String = "", val expected: String = "") {
    enum class Kind(val title: Int, val access: Capability) {
        CALCULATE(R.string.screen_calculate, Capability.CALCULATE),
        TIMER_TAB(R.string.screen_tab, Capability.NAVIGATE),
        TAP(R.string.screen_tap, Capability.NAVIGATE),
        FIND(R.string.screen_find, Capability.NAVIGATE),
        FILL(R.string.screen_input, Capability.INPUT),
        DOWN(R.string.screen_scroll, Capability.NAVIGATE),
        UP(R.string.screen_up, Capability.NAVIGATE),
        BACK(R.string.screen_back, Capability.NAVIGATE),
        READ(R.string.screen_read, Capability.READ),
        WEB(R.string.screen_search_read, Capability.READ),
    }

    fun continuesIn(previous: String?, target: String?) =
        kind != Kind.WEB && previous != null && previous == target

    private fun command(name: String): Command {
        val label =
            when (kind) {
                Kind.CALCULATE -> commandLabel(kind.title, value, name)
                Kind.WEB -> commandLabel(kind.title, value)
                else -> commandLabel(kind.title, name, value)
            }
        // Free-form control labels and external web submissions require one-time review.
        val access =
            if (
                kind == Kind.WEB ||
                    (kind == Kind.TAP || kind == Kind.FIND) && !navigation.matches(value)
            )
                Capability.REVIEW
            else kind.access
        return Command(label, name, spec = ActionSpec(access, screen = this)) { context ->
            if (kind == Kind.WEB) {
                val uri =
                    android.net.Uri.parse("https://www.bing.com/search")
                        .buildUpon()
                        .appendQueryParameter("q", value)
                        .build()
                context.startTaskActivity(
                    android.content
                        .Intent(android.content.Intent.ACTION_VIEW, uri)
                        .setPackage(targetApp.packageName)
                )
            } else AppControl.launch(context, targetApp)
        }
    }

    companion object {
        private val arithmetic =
            Regex(
                """(?:打开|用|使用|在)?(?:谷歌)?(?:计算器|计算机)(?:里|中)?[，, ]*(?:算一下|算出|计算一下|计算|算)?\s*([0-9]{1,7}|[零〇一二两三四五六七八九十百]{1,4})\s*(加上|加|减去|减|乘以|乘|除以|除|[+\-×÷*/])\s*([0-9]{1,7}|[零〇一二两三四五六七八九十百]{1,4})(?:等于多少)?"""
            )
        private val englishArithmetic =
            Regex(
                """(?i)(?:open |use )?(?:the )?calculator[, ]+(?:to |and )?(?:calculate |compute )?([0-9]{1,7})\s*(plus|minus|times|divided by|[+\-×÷*/])\s*([0-9]{1,7})"""
            )
        private val timer =
            Regex(
                """(?i)(?:(?:打开|进入|切到|切换到)?(?:谷歌)?时钟(?:的|里|中)?(?:的)?(?:倒计时|计时器)(?:页面|页|界面)?|(?:open|show|switch to) (?:the )?(?:clock )?timer tab(?: in clock)?)"""
            )
        private val specific =
            Regex(
                """(?:在|打开|进入)(.{1,32}?)(?:里面|里|中|上|的|[，, ])?(找到并打开|找到并点击|查找并打开|滚动到并点击|点击|点按|选择|(?:在)?搜索框(?:里|中)?输入|向下滚动|向上滚动|下滑|上滑|返回上一页|读取可见结果|读取页面|读取结果)(.{0,80})"""
            )
        private val english =
            Regex(
                """(?i)in (.{1,32}?)[, ]+\s*(find and open|find and tap|tap|click|select|type in search|scroll down|scroll up|go back|read results|read page)\b\s*(.{0,80})"""
            )
        private val web =
            Regex(
                """(?i)(?:(?:用|在)?(?:chrome|浏览器)?(?:里|中)?(?:搜索|搜一下)(.{1,100}?)(?:并|并且|，)?(?:读取|读出|提取)(?:可见|搜索)?结果|search (?:the web )?for (.{1,100}) and read (?:the )?results)"""
            )
        private val navigation =
            Regex(
                """(?i)首页|推荐|发现|搜索|我的|视频|音乐|最近|计时器|秒表|世界时钟|闹钟|home|discover|search|videos|music|recent|timer|stopwatch|clock|alarms"""
            )
        val sensitive =
            Regex(
                """(?i)密码|口令|验证码|支付|付款|转账|下单|购买|结算|收银台|银行卡|指纹|人脸识别|登录|登陆|注册|授权|确认身份|安全验证|双重验证|解锁|pass(?:word|code)|\b(?:pin|otp|checkout|payment|pay|purchase|login|register|unlock|authorize|authenticate)\b|sign[ -]?in|log[ -]?in|verification code"""
            )
        val forbidden =
            Regex(
                """(?i)发[送布]|转发|提交|确认|确定|同意|继续|允许|启用|开启|禁用|删除|移除|清除|清空|卸载|安装|重置|退出|注销|取消订单|分享|拨打|呼叫|添加|订阅|保存|创建|关注|点赞|复制|粘贴|上传|下载|绑定|加入|邀请|兑换|发送|充值|置顶|置入|同意|权限|更新|隐私|\b(?:send|submit|post|forward|confirm|ok|yes|accept|consent|continue|agree|allow|enable|disable|delete|remove|clear|erase|uninstall|install|reset|share|call|dial|subscribe|buy|save|create|add|upload|download|paste|copy|join|like|follow|update|permissions?|privacy)\b"""
            )

        fun safeTarget(label: String) =
            label.isNotBlank() &&
                label.length <= 80 &&
                !sensitive.containsMatchIn(label) &&
                !forbidden.containsMatchIn(label) &&
                label.none {
                    it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
                }

        /** Resolve a missing app only within a single, fully parsed sequence. */
        fun follow(previous: Command?, part: String): Command? {
            val app = previous?.appName ?: return null
            if (previous.spec.screen == null && previous.spec.capability != Capability.LAUNCH)
                return null
            val input =
                if (part.firstOrNull()?.code?.let { it < 128 } == true) "in $app, $part"
                else "在${app}中$part"
            return local(input)?.takeIf { it.appName == app && it.spec.screen != null }
        }

        fun local(text: String): Command? {
            val raw = text.trim().trimEnd('。', '？', '?', '.')
            if (raw.length > 190) return null
            (arithmetic.matchEntire(raw) ?: englishArithmetic.matchEntire(raw))?.let {
                val (left, op, right) = it.destructured
                val a = (Actions.number(left) ?: return null).toBigDecimal()
                val b = (Actions.number(right) ?: return null).toBigDecimal()
                val (symbol, result) =
                    when (op.lowercase()) {
                        "加",
                        "加上",
                        "plus",
                        "+" -> "+" to (a + b)
                        "减",
                        "减去",
                        "minus",
                        "-" -> "-" to (a - b)
                        "乘",
                        "乘以",
                        "times",
                        "×",
                        "*" -> "×" to (a * b)
                        else -> {
                            if (b.signum() == 0) return null
                            "÷" to a.divide(b, MathContext.DECIMAL64)
                        }
                    }
                return ScreenGoal(
                        Kind.CALCULATE,
                        "$a$symbol$b",
                        result.stripTrailingZeros().toPlainString(),
                    )
                    .command(
                        if (raw.first().isLetter() && raw.first().code < 128) "Calculator"
                        else "计算器"
                    )
            }
            if (timer.matches(raw))
                return ScreenGoal(Kind.TIMER_TAB)
                    .command(if (raw.first().code < 128) "Clock" else "时钟")
            web.matchEntire(raw)?.let {
                val query = it.groupValues[1].ifBlank { it.groupValues[2] }.trim()
                if (
                    query.isBlank() ||
                        query.any(Char::isISOControl) ||
                        PrivateRequests.isPrivate(query)
                )
                    return null
                return ScreenGoal(Kind.WEB, query).command("Chrome")
            }
            val match = specific.matchEntire(raw) ?: english.matchEntire(raw) ?: return null
            val (app, verb, tail) = match.destructured
            val kind =
                when (verb.lowercase()) {
                    "找到并打开",
                    "找到并点击",
                    "查找并打开",
                    "滚动到并点击",
                    "find and open",
                    "find and tap" -> Kind.FIND
                    "点击",
                    "点按",
                    "选择",
                    "tap",
                    "click",
                    "select" -> Kind.TAP
                    "在搜索框输入",
                    "搜索框输入",
                    "在搜索框里输入",
                    "在搜索框中输入",
                    "搜索框里输入",
                    "搜索框中输入",
                    "type in search" -> Kind.FILL
                    "向下滚动",
                    "下滑",
                    "scroll down" -> Kind.DOWN
                    "向上滚动",
                    "上滑",
                    "scroll up" -> Kind.UP
                    "返回上一页",
                    "go back" -> Kind.BACK
                    else -> Kind.READ
                }
            val value = tail.trim().trim('“', '”', '「', '」', '"')
            if (
                !safeTarget(app) ||
                    if (kind in setOf(Kind.TAP, Kind.FILL, Kind.FIND)) !safeTarget(value)
                    else value.isNotEmpty()
            )
                return null
            return ScreenGoal(kind, value).command(app.trim())
        }
    }
}

/** Verify an exact HTTPS search origin and query before treating a browser view as a result. */
internal object SearchEvidence {
    private val origin = Regex("""(?i)^(?:https://)?(?:(?:www|cn)\.)?bing\.com(?=[/?#]|$)""")
    private val spacing = Regex("""\s+""")

    private val search = Regex("""(?i)search|搜索""")

    fun isSearchField(id: String, hint: String, role: String?) =
        id !in setOf("url_bar", "omnibox", "location_bar") &&
            !ScreenGoal.sensitive.containsMatchIn("$id $hint") &&
            (role.equals("searchBox", true) || search.containsMatchIn("$id $hint"))

    private fun same(a: String, b: String) =
        a.trim().replace(spacing, " ").equals(b.trim().replace(spacing, " "), true)

    fun matches(
        address: String,
        requested: String,
        fields: List<String>,
        headings: List<String>,
    ): Boolean {
        if (requested.isBlank() || !origin.containsMatchIn(address)) return false
        val query =
            address.substringBefore('#').substringAfter('?', "").split('&').filter {
                it.substringBefore('=') == "q"
            }
        if (query.isNotEmpty()) {
            if (query.size != 1) return false
            val text =
                runCatching {
                        java.net.URLDecoder.decode(query.single().substringAfter('=', ""), "UTF-8")
                    }
                    .getOrNull() ?: return false
            return same(text, requested)
        }
        if (fields.any { same(it, requested) }) return true
        return headings.any { same(it.substringBefore(" - ").substringBefore(" – "), requested) }
    }
}
