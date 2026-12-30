/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

/** Text from message tools and device surfaces stays out of remote prompts, retries and history. */
internal object PrivateRequests {
    private val signal =
        Regex(
            """(?i)微信|短信|私信|聊天记录|收信箱|收件箱|通话记录|我的相册|我的照片|我的文件|联系人|密钥|令牌|助记词|发消息|发个消息|发条消息|发给|回复|收件人|通讯录|联系人|剪贴板|通知内容|验证码|密码|口令|日历|日程|我的会议|通知摘要|我的通知|屏幕内容|读取页面|搜索框(?:中|里)?输入|\b(?:wechat|sms|whatsapp|telegram|text message|message to|send to|reply to|read page|type in search|my calendar|private key|api key|access token|seed phrase|my contacts|my call history|my files|my photos|direct messages?|chat history|my events|my notifications|clipboard|passcode|password|otp)\b"""
        )
    private val personal =
        Regex(
            """(?i)[\w.+-]{1,90}@[\w.-]{1,160}\.[a-z]{2,24}(?![a-z])|(?<!\d)\+?(?:\d[ ()-]{0,3}){9,17}\d(?!\d)|银行卡|身份证号|我的住址|我的地址|邮箱地址|家庭地址|我的电话|我的手机号|通知汇总|我的短信|我的邮件|我的消息|\b(?:my (?:address|phone|email|messages?|inbox|meetings?)|credit card|verification code|one[- ]time password|security code)\b"""
        )
    private val sentTo =
        Regex(
            """(?:给|向|告诉|回复|发给)\s*([^，,：:\s]{1,48}?)\s*(?:发(?:送)?(?:一?条)?(?:微信|短信|消息)?|说|[，,：:])\s*[，,：: ]*(?:内容[是为])?\s*(.+)"""
        )
    private val english =
        Regex(
            """(?i)(?:send |draft |prepare )?(?:a )?(?:wechat|sms|text)(?: message)? (?:to )?([^,:]{1,48})\s*[:,]\s*(.+)"""
        )
    private val draftTo =
        Regex(
            """(?:给|向|发给|告诉|收件人[是为]?)\s*([^，,：: ]{1,40}?)(?:的?(?:发|写|准备|拟|生成|草拟|起草|一条|微信|短信|消息)|[，,：: ]|$)"""
        )
    private val blocked =
        Regex(
            """(?i)不要|别发|取消|举例|怎么|如果|发送验证码|指令示例|\b(?:cancel|example|if|unless|don['’]t|do not)\b"""
        )

    fun isPrivate(text: String) =
        signal.containsMatchIn(text) ||
            personal.containsMatchIn(text) ||
            ReminderDraft.applies(text) ||
            LocalBriefing.parse(text) != null

    fun publicHistory(turns: List<Pair<String, String>>) =
        turns.filterNot { (question, answer) -> isPrivate(question) || isPrivate(answer) }

    // A message, credential or contact must not become an outbound search as a side effect
    // of splitting a compound request. A local launch or local read carries no query string.
    fun localOnly(step: TaskStep): Boolean =
        when (step) {
            is TaskStep.Device -> {
                val spec = step.command.spec
                spec.capability != Capability.SEARCH &&
                    spec.screen?.kind != ScreenGoal.Kind.WEB &&
                    (spec.screen?.kind != ScreenGoal.Kind.FILL || !isPrivate(spec.screen.value)) &&
                    step.command.guestMusic == null &&
                    step.command.shopping == null
            }
            is TaskStep.WeatherCheck -> !isPrivate(step.forecast.city)
            is TaskStep.PrepareDraft -> true
            else -> false
        }

    fun route(text: String, previous: Forecast?, city: String): Reply? {
        if (!isPrivate(text)) return null
        val channel =
            when {
                text.contains("微信") || text.contains("wechat", true) -> "微信"
                text.contains("短信") ||
                    Regex("""(?i)\b(?:sms|text message)\b""").containsMatchIn(text) -> "短信"
                else -> null
            }
        fun clarify() = Reply.Chat(assistantText(R.string.private_clarify))
        if (channel == null || blocked.containsMatchIn(text)) return clarify()
        if (text.contains("短信") && text.contains("微信")) return clarify()
        if (text.contains("天气") && Regex("总结|摘要|概括|预报|草稿|整理").containsMatchIn(text)) {
            val first =
                text
                    .split(Regex("[，,。]|然后|接着|并且|再给|并给"))
                    .first()
                    .removePrefix("先")
                    .removePrefix("请先")
            val forecast = Weather.parse(first, previous, false) ?: return clarify()
            val who = draftTo.find(text)?.groupValues?.get(1) ?: return clarify()
            if (!validPerson(who)) return clarify()
            return Reply.Plan(
                TaskPlan(
                    listOf(
                        TaskStep.WeatherCheck(
                            if (forecast.city.isBlank()) forecast.copy(city = city) else forecast
                        ),
                        TaskStep.Summarize,
                        TaskStep.PrepareDraft(Draft(channel, who, "…"), true),
                    )
                )
            )
        }
        val match = english.matchEntire(text.trim()) ?: sentTo.find(text) ?: return clarify()
        val who = match.groupValues[1].trim()
        val body = match.groupValues[2].trim()
        if (!validPerson(who) || !Draft.validBody(body) || who.contains("微信") || who.contains("短信"))
            return clarify()
        return Reply.ComposeMessage(Draft(channel, who, body), reviewOnly = true)
    }

    private fun validPerson(value: String) =
        value.isNotBlank() &&
            value.length <= 64 &&
            value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
}
