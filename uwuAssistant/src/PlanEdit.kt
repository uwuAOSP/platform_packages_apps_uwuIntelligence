/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

/** Corrections operate only on the still-unexecuted suffix. The prior receipts never change. */
internal sealed interface PlanEdit {
    data object Pause : PlanEdit

    data object End : PlanEdit

    data object Resume : PlanEdit

    data class Change(val progress: TaskProgress) : PlanEdit

    data class Hint(val id: Int) : PlanEdit

    companion object {
        private val step = Regex("""(?i)(?:第\s*([一二三四五两1-5])\s*步|step\s*([1-5]))""")
        private val remove =
            Regex(
                """(?i)(?:取消|跳过|删掉|去掉|删除|skip|drop|remove|cancel)\s*(?:第[一二三四五两1-5]步|step\s*[1-5])"""
            )
        private val edit =
            Regex(
                """(?i)^(?:请|帮我)?(?:把|将)?(?:改为|改成|换到|换为|换成|换个|调到|设为|改到|调整为|change(?: it)? to |make it |use |instead )\s*"""
            )
        private val integer = Regex("""(?:百分之)?([零〇一二两三四五六七八九十百0-9]{1,3})\s*(?:%|％|percent)?""")
        private val time =
            Regex(
                """(?:早上|上午|中午|下午|晚上|凌晨)?[零〇一二两三四五六七八九十0-9]{1,3}(?:点(?:半|[零〇一二两三四五六七八九十0-9]{1,3}分?)?|[:：]\d{2})(?: ?[ap]m)?""",
                RegexOption.IGNORE_CASE,
            )
        private val duration =
            Regex(
                """[零〇一二两三四五六七八九十0-9]+ *(?:秒钟?|分钟?|小时|seconds?|minutes?|hours?)""",
                RegexOption.IGNORE_CASE,
            )
        private val day =
            mapOf(
                "今天" to 0,
                "明天" to 1,
                "后天" to 2,
                "大后天" to 3,
                "today" to 0,
                "tomorrow" to 1,
                "the day after tomorrow" to 2,
            )

        fun parse(input: String, state: TaskProgress): PlanEdit {
            val text = input.trim().trimEnd('。', '!', '！', '.', ',', '，', '?', '？').lowercase()
            when (text) {
                "暂停",
                "先停一下",
                "暂停一下",
                "等一下",
                "等下",
                "等一等",
                "pause",
                "hold on" -> return Pause
                "取消",
                "取消任务",
                "结束任务",
                "算了",
                "不用了",
                "停止",
                "停止执行",
                "cancel",
                "cancel task",
                "stop",
                "never mind" -> return End
                "继续",
                "继续执行",
                "继续刚才的",
                "继续刚才的任务",
                "重试",
                "开始",
                "执行",
                "resume",
                "continue",
                "retry",
                "start" -> return Resume
            }
            fun hint(id: Int = R.string.change_help) = Hint(id)
            if (text.isBlank() || state.next == null) return hint()
            val steps = state.plan.steps
            val ref = step.find(text)
            if (step.findAll(text).count() > 1) return hint()
            val index =
                ref?.let { Actions.number(it.groupValues[1].ifBlank { it.groupValues[2] })!! - 1 }
            if (index != null && index !in state.index..steps.lastIndex)
                return hint(R.string.change_locked)
            val revised = steps.toMutableList()
            fun result(): PlanEdit =
                try {
                    Change(
                        state.copy(
                            plan = state.plan.withSteps(revised),
                            issue = null,
                            phase = if (state.index == 0) TaskPhase.REVIEW else TaskPhase.PAUSED,
                        )
                    )
                } catch (_: IllegalArgumentException) {
                    hint(R.string.change_dependency)
                }
            if (index != null && remove.matches(text)) {
                if (steps.size - state.index == 1) return End
                val removed = revised.removeAt(index)
                if (removed is TaskStep.Device && removed.conditional) {
                    val next = revised.getOrNull(index) as? TaskStep.Device
                    if (next?.followsRain == true) {
                        revised[index] =
                            next.copy(
                                ifRainAtLeast = removed.ifRainAtLeast,
                                needsThreshold = removed.needsThreshold,
                                followsRain = false,
                            )
                    }
                }
                return result()
            }
            val withoutIndex =
                step
                    .replace(text, "")
                    .trim()
                    .removePrefix("把")
                    .removePrefix("将")
                    .removePrefix("的")
                    .trim()
            val field =
                Regex(
                        """^(?:change |set )?(?:the )?(降雨概率|降水概率|概率|阈值|媒体音量|音量|volume|media volume|rain chance|threshold)\s*(?:to )?"""
                    )
                    .find(withoutIndex)
            val volume = field?.groupValues?.get(1) in setOf("媒体音量", "音量", "volume", "media volume")
            val threshold = field != null && !volume
            val body = if (field == null) withoutIndex else withoutIndex.removePrefix(field.value)
            val explicit = edit.containsMatchIn(body) || field != null
            val value = edit.replaceFirst(body, "").trim()
            if (
                !explicit &&
                    index == null &&
                    state.missingCity == null &&
                    state.missingThreshold == null
            )
                return hint()
            val percent = integer.matchEntire(value)?.let { Actions.number(it.groupValues[1]) }
            if (field != null && percent == null) return hint()
            val clock = time.matches(value)
            val countdown = duration.matches(value)
            val date = day[value]
            val matches =
                (state.index..steps.lastIndex).filter { i ->
                    (index == null || i == index) &&
                        when (val item = steps[i]) {
                            is TaskStep.WeatherCheck ->
                                !clock &&
                                    !countdown &&
                                    percent == null &&
                                    (date != null ||
                                        state.missingCity == null ||
                                        state.missingCity === item)
                            is TaskStep.Device ->
                                when {
                                    clock -> item.command.spec.capability == Capability.ALARM
                                    countdown -> item.command.spec.capability == Capability.TIMER
                                    percent != null ->
                                        (!volume && item.conditional) ||
                                            (!threshold && item.command.volumePercent != null)
                                    else -> index != null && explicit
                                }
                            else -> false
                        }
                }
            if (matches.size != 1)
                return hint(if (matches.size > 1) R.string.change_choose else R.string.change_help)
            val i = matches.single()
            when (val item = steps[i]) {
                is TaskStep.WeatherCheck -> {
                    if (
                        date == null &&
                            (!AssistantRouter.validCity(value) ||
                                PrivateRequests.isPrivate(value) ||
                                Regex(
                                        "取消|继续|[点分秒]|天气|打开|发给|提醒|暂停|停止|闹钟|调整|设置|播放|删除|搜索|查一下|然后|修改|不要|说说|为什么|什么|你好|a timer|cancel|continue|stop"
                                    )
                                    .containsMatchIn(value))
                    )
                        return hint()
                    val updated =
                        runCatching {
                                if (date != null) item.forecast.copy(day = date)
                                else
                                    item.forecast.copy(
                                        city =
                                            edit
                                                .replaceFirst(
                                                    input
                                                        .trim()
                                                        .replace(step, "")
                                                        .trim()
                                                        .removePrefix("把")
                                                        .removePrefix("将"),
                                                    "",
                                                )
                                                .trim()
                                                .trimEnd('。', '.', '！', '!')
                                    )
                            }
                            .getOrNull() ?: return hint()
                    revised[i] = TaskStep.WeatherCheck(updated)
                }
                is TaskStep.Device -> {
                    if (
                        percent != null &&
                            item.conditional &&
                            item.command.volumePercent != null &&
                            field == null &&
                            !item.needsThreshold
                    )
                        return hint(R.string.plan_which_percent)
                    if (percent != null && item.conditional && !volume) {
                        if (percent !in 0..100) return hint()
                        revised[i] = item.copy(ifRainAtLeast = percent, needsThreshold = false)
                    } else {
                        val replacement =
                            when {
                                clock && Regex("(?i)[ap]m").containsMatchIn(value) ->
                                    Actions.local("set an alarm for $value")
                                clock -> Actions.local("设置${value}的闹钟")
                                countdown && value.last().code < 128 ->
                                    Actions.local("set a timer for $value")
                                countdown -> Actions.local("设置${value}的倒计时")
                                percent != null -> Actions.local("音量调到$percent%")
                                else -> Actions.local(value)
                            } ?: return hint()
                        revised[i] = item.copy(command = replacement)
                    }
                }
                else -> return hint()
            }
            return result()
        }
    }
}
