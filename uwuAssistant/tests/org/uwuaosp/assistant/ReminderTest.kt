/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.time.*
import java.util.Locale

object ReminderTest {
    @JvmStatic
    fun main(args: Array<String>) {
        TestStrings.use(Locale.CHINA)
        var cases = 0
        fun verify(condition: Boolean) {
            check(condition) { "Reminder policy case $cases" }
            cases++
        }
        val now = ZonedDateTime.parse("2026-10-25T07:45:20+08:00[Asia/Shanghai]")
        fun draft(text: String) = ReminderDraft.parse(text, "杭州", now)
        val daily = requireNotNull(draft("每天早上八点半提醒我喝水"))
        verify(daily.type == RuleType.TIME && daily.time.toString() == "08:30")
        verify(daily.message == "喝水" && daily.daily && !daily.tomorrow)
        verify(draft("明天下午三点提醒我出门")?.time.toString() == "15:00")
        verify(draft("提醒我喝水")?.needsTime == true)
        verify(draft("提醒我明天早上八点喝水")?.message == "喝水")
        verify(draft("今晚九点提醒我拉伸")?.time.toString() == "21:00")
        verify(draft("晚上十二点提醒我休息")?.time.toString() == "00:00")
        verify(draft("Remind me at 9 pm to stretch")?.time.toString() == "21:00")
        verify(draft("99:99提醒我喝水")?.needsTime == true)
        verify(draft("每天八点和九点提醒我喝水")?.needsTime == true)
        verify(draft("每周三下午两点提醒我开会")?.needsDate == true)
        verify(draft("后天八点提醒我出门")?.date?.isEqual(now.toLocalDate().plusDays(2)) == true)
        verify(draft("下周三下午三点提醒我带水")?.date?.toString() == "2026-10-28")
        verify(draft("周日八点提醒我出门")?.date?.toString() == "2026-10-25")
        verify(draft("周日七点提醒我出门")?.date?.toString() == "2026-11-01")
        verify(draft("12月15日早上九点提醒我出门")?.date?.toString() == "2026-12-15")
        verify(draft("1月1日早上九点提醒我出门")?.date?.toString() == "2027-01-01")
        verify(draft("2026年2月29日早上九点提醒我出门")?.needsDate == true)
        verify(draft("2026-10-01 09:00提醒我出门")?.needsDate == true)
        verify(draft("2026-11-01 09:00提醒我出门")?.date?.toString() == "2026-11-01")
        verify(draft("明天或后天八点提醒我出门")?.needsDate == true)
        verify(
            draft("Remind me the day after tomorrow at 9 am to leave")?.date?.toString() ==
                "2026-10-27"
        )
        verify(draft("Remind me at 8 am to buy train tickets")?.type == RuleType.TIME)
        verify(draft("Remind me on Friday at 9 am to call")?.date?.toString() == "2026-10-30")
        verify(draft("Remind me at 8 am to catch the train for Paris")?.type == RuleType.TIME)
        verify(draft("Remind me at 7 am if it rains in New York")?.city == "New York")
        verify(
            draft("If it rains in Paris tomorrow at 9 am, remind me to bring an umbrella")?.city ==
                "Paris"
        )
        verify(draft("明早八点如果南京降水概率达到百分之六十就提醒我带伞")?.threshold == 60)
        verify(draft("每天8:00上海最高温达到三十五度提醒我带水")?.city == "上海")
        verify(draft("每天8:00上海最高温达到三十五度提醒我带水")?.threshold == 35)
        verify(draft("如果下雨就提醒我带伞")?.city == "杭州")
        verify(draft("取消每天八点提醒我喝水") == null)
        verify(draft("日历提醒") == null)
        verify(draft("我的提醒") == null)
        verify(draft("杭州天气") == null)
        verify(draft("如果南京下雨就提醒我带伞")?.city == "南京")
        verify(draft("5分钟后提醒我喝水")?.time.toString() == "07:50")
        verify(draft("两小时后提醒我休息")?.time.toString() == "09:45")
        verify(draft("Remind me in 15 minutes to leave")?.message == "leave")
        verify(draft("Remind me at 7:30 pm to leave")?.time.toString() == "19:30")
        verify(draft("每天8:00高温提醒，达到35度提醒我")?.threshold == 35)
        verify(draft("明天8:00提醒我温差")?.type == RuleType.CHANGE)
        verify(PrivateRequests.isPrivate("提醒我给小王打电话"))
        verify(!ReminderDraft.applies("微信告诉小王，明天提醒我带伞"))
        verify(ReminderDraft.applies("明天八点提醒我发微信"))
        verify(LocalBriefing.parse("我明天有哪些安排") == LocalBriefing.TOMORROW)
        verify(LocalBriefing.parse("今天还有几场会议") == LocalBriefing.TODAY)
        verify(LocalBriefing.parse("明天的天气") == null)
        verify(LocalBriefing.parse("通知摘要") == LocalBriefing.INBOX)
        verify(LocalBriefing.parse("打开日历") == null)
        verify(LocalBriefing.parse("添加日程") == null)
        verify(LocalBriefing.parse("Show my calendar for tomorrow") == LocalBriefing.TOMORROW)
        verify(LocalBriefing.parse("My notifications") == LocalBriefing.INBOX)
        verify(PrivateRequests.isPrivate("今天日程"))
        val single =
            ReminderRule.create(RuleType.TIME, "水", "上海", 1, LocalTime.of(7, 30), false, now)
        verify(single.city.isEmpty() && single.threshold == 0)
        verify(single.date.isEqual(now.toLocalDate().plusDays(1)))
        verify(single.advance(now.plusDays(1)) == null)
        val dated = requireNotNull(draft("2026-11-01 09:00提醒我出门"))
        fun schedule(base: ZonedDateTime) =
            ReminderRule.create(
                dated.type,
                dated.message,
                "",
                0,
                dated.time,
                dated.daily,
                base,
                dated.tomorrow,
                dated.date,
            )
        verify(schedule(now).date.toString() == "2026-11-01")
        verify(runCatching { schedule(now.plusDays(8)) }.isFailure)
        verify(runCatching { schedule(now.plusDays(7).withHour(9)) }.isFailure)
        verify(ReminderRule.decode(single.encode()) == single)
        verify(ReminderRule.decode("{}") == null)
        verify(runCatching { single.copy(message = "") }.isFailure)
        verify(runCatching { single.copy(minute = 1440) }.isFailure)
        verify(runCatching { single.copy(id = "unsafe") }.isFailure)
        val rain = ReminderRule.create(RuleType.RAIN, "带伞", "北京", 60, LocalTime.of(9, 0), true, now)
        verify(rain.matches(null, 20.0, 35.0) == null)
        verify(rain.matches(101, null, null) == null)
        verify(rain.matches(59, null, null) == false)
        verify(rain.matches(60, null, null) == true)
        verify(rain.date.isEqual(now.toLocalDate()))
        verify(rain.advance(now.plusHours(2))?.date?.isEqual(now.toLocalDate().plusDays(1)) == true)
        verify(rain.advance(now.plusDays(5))?.date?.isEqual(now.toLocalDate().plusDays(5)) == true)
        verify(
            rain
                .advance(now.plusDays(5).plusHours(2))
                ?.date
                ?.isEqual(now.toLocalDate().plusDays(6)) == true
        )
        verify(runCatching { rain.copy(threshold = 101) }.isFailure)
        verify(runCatching { rain.copy(city = "我的位置") }.isFailure)
        verify(runCatching { rain.copy(city = "密码") }.isFailure)
        verify(runCatching { rain.copy(city = "杭州&body=123") }.isFailure)
        val heat = rain.copy(type = RuleType.HEAT, threshold = 35)
        verify(heat.matches(null, 34.9, null) == false)
        verify(heat.matches(null, 35.0, null) == true)
        verify(heat.matches(null, Double.NaN, null) == null)
        val change = rain.copy(type = RuleType.CHANGE, threshold = 6)
        verify(change.matches(null, 15.0, 9.0) == true)
        verify(change.matches(null, 15.0, 21.0) == true)
        verify(change.matches(null, 15.0, 20.9) == false)
        verify(change.matches(null, null, 20.9) == null)
        val planned = now.withHour(9).withMinute(0).withSecond(0)
        verify(!rain.readyAt(planned.minusSeconds(1)))
        verify(rain.readyAt(planned))
        verify(rain.readyAt(planned.plusHours(1).plusSeconds(10)))
        verify(!rain.readyAt(planned.plusHours(2)))
        val midnight = planned.plusDays(1).withHour(0)
        verify(!rain.copy(minute = 1435).readyAt(midnight))
        verify(single.copy(minute = 1435, date = rain.date).readyAt(midnight))
        val berlin = ZoneId.of("Europe/Berlin")
        val spring = rain.copy(date = LocalDate.of(2026, 3, 29), minute = 150)
        verify(Instant.ofEpochMilli(spring.due(berlin)).atZone(berlin).hour == 3)
        verify(rain.due(berlin) != rain.due(now.zone))
        val time = now.toInstant().toEpochMilli()
        val alert = AlertCard("current", CardKind.TIME, "水", time, time + 100)
        verify(alert.active(time))
        verify(!alert.active(time - 1))
        verify(!alert.active(time + 100))
        verify(AlertCard.decode(alert.encode()) == alert)
        verify(AlertCard.decode("invalid") == null)
        val higher = alert.copy(id = "task", kind = CardKind.TASK)
        verify(AlertCard.visible(listOf(alert, higher, alert), time) == listOf(higher, alert))
        verify(AlertCard.visible((0..20).map { alert.copy(id = "card_$it") }, time).size == 8)
        val morning = BusySlot(100, 200)
        verify(BusySlot.ongoing(listOf(morning, BusySlot(201, 300)), 150) == morning)
        verify(BusySlot.ongoing(listOf(BusySlot(200, 300), morning), 150) == BusySlot(100, 300))
        verify(
            BusySlot.ongoing(listOf(BusySlot(170, 300), morning, BusySlot(255, 400)), 150) ==
                BusySlot(100, 400)
        )
        verify(BusySlot.ongoing(listOf(morning), 200) == null)
        verify(!morning.relevant(morning.warnAt - 1))
        verify(morning.relevant(morning.warnAt))
        val lease = VolumeLease(12, 5, 4, 8, time)
        verify(lease.canRestore(time, 5, 4, 8))
        verify(!lease.canRestore(time, 4, 4, 8))
        verify(!lease.canRestore(time, 5, 7, 8))
        verify(!lease.canRestore(time, 5, 4, 9))
        verify(!lease.canRestore(time + 2 * HOUR_MS, 5, 4, 8))
        verify(VolumeLease.decode(lease.encode()) == lease)
        verify(VolumeLease.decode(null) == null)
        verify(
            InboxCount.count(
                sequenceOf("msg", "msg", "email", "reminder", "call", null, "alarm")
            ) == InboxCount(2, 1, 1)
        )
        println("$cases reminder, privacy and meeting checks passed")
    }
}
