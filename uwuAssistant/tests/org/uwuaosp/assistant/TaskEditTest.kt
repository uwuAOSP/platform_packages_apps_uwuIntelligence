/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.util.Locale

object TaskEditTest {
    @JvmStatic
    fun main(args: Array<String>) {
        TestStrings.use(Locale.CHINA)
        var count = 0
        fun verify(value: Boolean) {
            check(value) { "Task edit case $count" }
            count++
        }
        fun plan(text: String) = TaskProgress((TaskPlan.local(text, null, "") as Reply.Plan).task)
        fun revise(q: String, state: TaskProgress) =
            (PlanEdit.parse(q, state) as PlanEdit.Change).progress
        val review = plan("先查杭州天气，然后设个七点的闹钟")
        val changed = revise("改成八点", review)
        verify((changed.plan.steps[1] as TaskStep.Device).command.spec.argument == "8:0")
        verify(
            (revise("换成上海", changed).plan.steps[0] as TaskStep.WeatherCheck).forecast.city == "上海"
        )
        verify((revise("改成明天", changed).plan.steps[0] as TaskStep.WeatherCheck).forecast.day == 1)
        verify(revise("取消第二步", changed).plan.steps.size == 1)
        verify(PlanEdit.parse("取消", changed) == PlanEdit.End)
        verify(PlanEdit.parse("暂停", changed) == PlanEdit.Pause)
        verify(PlanEdit.parse("继续刚才的", changed) == PlanEdit.Resume)
        verify(PlanEdit.parse("改成二十五点", review) is PlanEdit.Hint)
        val paused = review.start().advance(StepResult("weather")).pause()
        verify(PlanEdit.parse("取消第一步", paused) is PlanEdit.Hint)
        val adjusted = revise("改成下午三点半", paused)
        verify(adjusted.index == 1 && adjusted.start().results == paused.results)
        verify((adjusted.next as TaskStep.Device).command.spec.argument == "15:30")
        val condition = plan("查杭州天气，降水概率达到20%就打开设置")
        verify(PlanEdit.parse("取消第一步", condition) is PlanEdit.Hint)
        verify((revise("改成百分之八十", condition).plan.steps[1] as TaskStep.Device).ifRainAtLeast == 80)
        verify(PlanEdit.parse("改成101%", condition) is PlanEdit.Hint)
        val chain = plan("先查杭州天气，降水概率达到60%就把媒体音量调到4%，再打开显示设置")
        val unconfirmed = chain.start().advance(StepResult("rain below threshold", 59))
        val skipped =
            unconfirmed.advance(StepResult(checkNotNull(unconfirmed.skipReason()), skipped = true))
        verify(skipped.skipReason() != null)
        verify(skipped.pause().start().skipReason() != null)
        verify(skipped.advance(StepResult("skip", skipped = true)).phase == TaskPhase.FINISHED)
        val match = chain.start().advance(StepResult("rain at threshold", 60))
        verify(match.skipReason() == null && match.advance(StepResult("4%")).skipReason() == null)
        verify(PlanEdit.parse("改成80%", chain) is PlanEdit.Hint)
        val volume = revise("把第二步的音量改为20%", chain).plan.steps[1] as TaskStep.Device
        verify(volume.ifRainAtLeast == 60 && volume.command.volumePercent == 20)
        val threshold = revise("降水概率改为80%", chain).plan.steps[1] as TaskStep.Device
        verify(threshold.ifRainAtLeast == 80 && threshold.command.volumePercent == 4)
        val promoted = revise("取消第二步", chain)
        verify((promoted.plan.steps[1] as TaskStep.Device).ifRainAtLeast == 60)
        verify(promoted.start().advance(StepResult("no data")).skipReason() != null)
        val ambiguous = plan("先查杭州天气，然后查北京天气")
        verify(PlanEdit.parse("换成上海", ambiguous) is PlanEdit.Hint)
        verify(
            (revise("第二步改成上海", ambiguous).plan.steps[1] as TaskStep.WeatherCheck).forecast.city ==
                "上海"
        )
        val english = plan("First set volume to 30%, then set an alarm for 6:00 am")
        verify(
            (revise("change it to 8:15 pm", english).plan.steps[1] as TaskStep.Device)
                .command
                .spec
                .argument == "20:15"
        )
        verify(
            (revise("change it to 40%", english).plan.steps[0] as TaskStep.Device)
                .command
                .volumePercent == 40
        )
        verify(revise("cancel step 2", english).plan.steps.size == 1)
        verify(PlanEdit.parse("stop", english) == PlanEdit.End)
        println("$count plan edit checks passed")
    }
}
