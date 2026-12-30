/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.util.Locale;
import kotlin.Unit;

public class TaskPlanTest {
    private static int checks;
    private static final String WEATHER =
            "{\"action\":\"weather\",\"city\":\"Hangzhou\",\"day\":1,\"weekly\":false}";
    private static final String VOLUME = "{\"action\":\"volume\",\"value\":30}";
    private static final String TIMER = "{\"action\":\"timer\",\"value\":60}";
    private static final String RAIN = "{\"action\":\"timer\",\"value\":60,\"ifRainAtLeast\":60}";
    private static final String SUMMARY = "{\"action\":\"summarize\"}";

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Plan case " + checks);
        checks++;
    }

    private static void reject(Runnable f) {
        try {
            f.run();
            throw new AssertionError("Accepted invalid plan at " + checks);
        } catch (IllegalArgumentException | IllegalStateException expected) {
            checks++;
        }
    }

    private static TaskPlan plan(String... entries) {
        String raw = "{\"action\":\"plan\",\"steps\":[" + String.join(",", entries) + "]}";
        return ((Reply.Plan) AssistantRouter.INSTANCE.decode(raw, null, "")).getTask();
    }

    private static Reply local(String question) {
        return AssistantRouter.INSTANCE.route(question, null, false, "", null, e -> Unit.INSTANCE);
    }

    private static Reply model(String question, String... entries) {
        String raw = "{\"action\":\"plan\",\"steps\":[" + String.join(",", entries) + "]}";
        return AssistantRouter.INSTANCE.route(question, null, false, "", () -> raw, e -> {
            throw new AssertionError(e);
        });
    }

    private static StepResult fact(String text, Integer chance) {
        return new StepResult(text, chance, null, false);
    }

    public static void main(String[] args) throws org.json.JSONException {
        TestStrings.use(Locale.CHINA);
        var offline = (Reply.Plan) local("先把媒体音量调到百分之三十，然后打开手电筒，最后倒计时五分钟");
        check(offline.getTask().getSteps().size() == 3);
        check(offline.getTask().getSteps().get(0).getLabel().contains("30%"));
        check(offline.getTask().getSteps().get(2).getLabel().contains("300"));
        check(local("打开手电筒，然后忘记这一步") instanceof Reply.Chat);
        check(local("不要打开手电筒，然后把音量调到50%") instanceof Reply.Chat);
        check(local("先查明天杭州天气，降水概率达到60%就设个7点的闹钟") instanceof Reply.Plan);
        var spoken = (Reply.Plan) local("查明天杭州天气，如果下雨概率达到百分之六十就把音量调到百分之三十");
        check(((TaskStep.Device) spoken.getTask().getSteps().get(1)).getIfRainAtLeast() == 60);
        check(((TaskStep.WeatherCheck) spoken.getTask().getSteps().get(0)).getForecast().getCity().equals("杭州"));
        var unchanged = (Reply.Plan) model("先查明天杭州天气，降水概率达到70%就设个7点的闹钟", WEATHER, VOLUME);
        check(((TaskStep.Device) unchanged.getTask().getSteps().get(1)).getIfRainAtLeast() == 70);
        var vague = (Reply.Plan) model("如果明天下雨就打开手电筒", WEATHER, TIMER);
        var clarify = new TaskProgress(vague.getTask());
        check(!clarify.getReady() && clarify.getMissingCity() != null && clarify.getMissingThreshold() != null);
        reject(clarify::start);
        var located = clarify.withCity("杭州");
        reject(located::start);
        reject(() -> located.withThreshold(-1));
        reject(() -> located.withThreshold(101));
        var specified = located.withThreshold(50);
        check(specified.getReady() && specified.getMissingThreshold() == null);
        check(specified.start().advance(fact("actual", 49)).skipReason() != null);
        check(specified.start().advance(fact("actual", 50)).skipReason() == null);
        check(specified.getPlan().getSteps().get(1).getLabel().contains("打开手电筒"));
        reject(() -> specified.withThreshold(40));
        var revise = specified.editParameter(0);
        check(revise.getMissingCity() != null && revise.getMissingThreshold() == null);
        check(revise.withCity("上海").getNext().getLabel().contains("上海"));
        reject(revise::start);
        var change = specified.editParameter(1);
        check(change.getMissingThreshold() != null && change.getMissingCity() == null);
        check(change.withThreshold(70).start().advance(fact("actual", 60)).skipReason() != null);
        reject(() -> specified.start().editParameter(0));
        reject(() -> new TaskProgress(plan(WEATHER, TIMER)).editParameter(1));
        check(local("先查明天杭州天气，如果下雨就打开显示设置") instanceof Reply.Plan);
        check(local("先查明天杭州天气怎么样，然后打开显示设置") instanceof Reply.Plan);
        check(local("先查杭州天气，如果下雨就打开设置然后打开声音设置") instanceof Reply.Chat);
        check(model("先查明天杭州天气，降水概率低于60%就设个7点的闹钟", WEATHER, RAIN) instanceof Reply.Chat);
        check(model("举例说明怎么打开设置", VOLUME, TIMER) instanceof Reply.Chat);
        check(model("请帮我查两个城市的天气，分析一下", WEATHER, WEATHER, SUMMARY) instanceof Reply.Plan);
        check(local("搜索最后的晚餐") instanceof Reply.Control);
        check(local("查明天杭州天气，降水概率达到101%就设个7点的闹钟") instanceof Reply.Chat);
        var limited = AssistantRouter.INSTANCE.route("先打开手电筒，然后倒计时五分钟",
                null, false, "", () -> TIMER, e -> Unit.INSTANCE);
        check(limited instanceof Reply.Plan);
        var oldLocale = (Reply.Plan) local("先打开设置，然后打开显示设置");
        var switching = new TaskProgress(oldLocale.getTask()).start().advance(
                new StepResult("已请求：打开系统设置", null, null, false, true));
        check(switching.getNext().getLabel().equals("打开显示设置"));
        check(switching.getHandedOff());
        check(switching.receipt().contains("已请求：打开系统设置"));
        TestStrings.use(Locale.ENGLISH);
        check(switching.getNext().getLabel().equals("Open display settings"));
        check(switching.receipt().contains("Requested: Open system settings"));
        check(!switching.receipt().contains("已请求"));
        check(local("First set volume to 30%, then start a timer for 5 minutes") instanceof Reply.Plan);
        var englishRain = (Reply.Plan) local("Weather in London tomorrow, if it rains, open settings");
        check(new TaskProgress(englishRain.getTask()).getMissingThreshold() != null);
        check(local("weather in London tomorrow, if the chance of rain is at least 60%, set an alarm for 7:30 am")
                instanceof Reply.Plan);
        check(local("Set volume to 30%, then delete a file") instanceof Reply.Chat);
        check(model("Check the weather and set a timer", WEATHER, RAIN) instanceof Reply.Chat);
        check(model("If it rains, start a timer", WEATHER, TIMER) instanceof Reply.Chat);
        check(model("Don't turn on the flashlight, then start a timer", TIMER, VOLUME) instanceof Reply.Chat);
        check(AssistantRouter.INSTANCE.route("If it rains, start a timer", null, false, "",
                () -> TIMER, e -> Unit.INSTANCE) instanceof Reply.Chat);
        check(local("weather in London tomorrow, if the chance of rain is at least 60 percent, set an alarm for 7:30 am")
                instanceof Reply.Plan);
        var steps = plan(WEATHER, RAIN).getSteps();
        check(steps.get(0).getLabel().contains("Hangzhou"));
        check(steps.get(1).getLabel().contains("60%"));
        check(plan(WEATHER, WEATHER, SUMMARY).getSteps().size() == 3);
        var comparison = new TaskProgress(plan(WEATHER, WEATHER.replace("Hangzhou", "Shanghai"), SUMMARY))
                .start().advance(fact("Hangzhou forecast", 35)).advance(fact("Shanghai forecast", 10));
        check(comparison.getConclusion() == null && !comparison.getOnlyWeather());
        check(WeatherComparison.Companion.from(comparison, "running") == null);
        var compared = comparison.advance(fact("Compare the two reports", null));
        check(compared.getOnlyWeather());
        check(compared.getConclusion().equals("Compare the two reports"));
        check(compared.observations().equals(java.util.List.of("Hangzhou forecast", "Shanghai forecast")));
        var context = WeatherComparison.Companion.from(compared, "running");
        check(context.getCities().equals(java.util.List.of("Hangzhou", "Shanghai")));
        check(context.forDate("那后天呢？", false) == null);
        check(context.forDate("那后天呢？", true).getComparisonGoal().equals("running"));
        var later = context.forDate("What about the day after tomorrow?", true);
        check(later.getSteps().size() == 3);
        check(((TaskStep.WeatherCheck) later.getSteps().get(0)).getForecast().getDay() == 2);
        check(((TaskStep.WeatherCheck) later.getSteps().get(1)).getForecast().getCity().equals("Shanghai"));
        check(new TaskProgress(later).editParameter(0).withCity("London").getPlan().getComparisonGoal().equals("running"));
        check(context.forDate("后天打开设置", true) == null);
        check(context.forDate("tomorrow, then set an alarm", true) == null);
        var twoOnly = new TaskProgress(plan(WEATHER, WEATHER.replace("Hangzhou", "Shanghai"))).start()
                .advance(fact("first", 30)).advance(fact("second", 50));
        var repeated = WeatherComparison.Companion.from(twoOnly, "forecast").forDate("那明天呢", false);
        check(repeated.getSteps().size() == 2 && repeated.getComparisonGoal() == null);
        check(new TaskProgress(repeated).getPhase() == TaskPhase.REVIEW);
        check(WeatherComparison.Companion.from(new TaskProgress(plan(WEATHER, WEATHER)).start()
                .advance(fact("first", 10)).advance(fact("same city", 10)), "forecast") == null);
        check(WeatherComparison.Companion.from(new TaskProgress(plan(WEATHER, WEATHER.replace("Hangzhou", "Paris")
                .replace("\"day\":1", "\"day\":2"))).start().advance(fact("a", 10)).advance(fact("b", 20)),
                "forecast") == null);
        String draft = "{\"action\":\"message\",\"name\":\"SMS\",\"recipient\":\"Alex\",\"fromSummary\":true}";
        check(plan(WEATHER, SUMMARY, draft).getSteps().get(2) instanceof TaskStep.PrepareDraft);
        check(TaskPlan.Companion.summaryText("{\"action\":\"chat\",\"text\":\"Bring a jacket.\"}", true)
                .equals("Bring a jacket."));
        reject(() -> plan(WEATHER, draft));
        reject(() -> plan(WEATHER, SUMMARY, draft.replace("true", "true,\"body\":\"text\"")));
        reject(() -> plan(WEATHER.replace("false", "false,\"advice\":true"), TIMER));
        reject(() -> TaskPlan.Companion.summaryText("{\"action\":\"chat\",\"text\":\"" + "a".repeat(4001) + "\"}", true));
        reject(() -> plan(WEATHER));
        reject(() -> plan(VOLUME, TIMER, TIMER, TIMER, TIMER, TIMER));
        reject(() -> plan(WEATHER, "{\"action\":\"plan\",\"steps\":[]}"));
        reject(() -> plan(VOLUME, "{\"action\":\"custom_intent\"}"));
        reject(() -> plan(VOLUME, "{\"action\":\"game_assist\",\"mode\":\"WAR\"}"));
        reject(() -> plan(VOLUME, "{\"action\":\"volume\",\"value\":101}"));
        reject(() -> plan(VOLUME, "{\"action\":\"torch_on\",\"extra\":true}"));
        reject(() -> plan(WEATHER, RAIN.replace("60}", "101}")));
        reject(() -> plan(WEATHER, RAIN.replace("60}", "\"60\"}")));
        reject(() -> plan(WEATHER.replace("false", "true"), RAIN));
        reject(() -> plan(WEATHER.replace("false", "false,\"hour\":8"), RAIN));
        reject(() -> plan(VOLUME, RAIN));
        reject(() -> plan(WEATHER, VOLUME, RAIN));
        reject(() -> plan(VOLUME, SUMMARY));
        reject(() -> plan(WEATHER, SUMMARY, VOLUME));
        reject(() -> plan(WEATHER, "{\"action\":\"message\",\"fromSummary\":true}"));
        var empty = new TaskProgress(plan(WEATHER.replace("Hangzhou", ""), TIMER));
        check(empty.getMissingCity() != null);
        reject(empty::start);
        reject(() -> empty.withCity("https://bad"));
        var ready = empty.withCity("New York");
        check(ready.getMissingCity() == null && ready.getNext().getLabel().contains("New York"));
        var retry = ready.start().failed("unknown", true);
        check(retry.getPhase() == TaskPhase.FAILED && retry.getMissingCity() != null);
        check(retry.withCity("Paris").start().getIndex() == 0);
        var start = new TaskProgress(plan(WEATHER, RAIN)).start();
        reject(start::start);
        var dry = start.advance(fact("not 100%", 59));
        check(dry.skipReason().contains("59%"));
        reject(() -> dry.advance(fact("should not run", null)));
        var skipped = dry.advance(new StepResult(dry.skipReason(), null, null, true));
        check(skipped.getPhase() == TaskPhase.FINISHED && skipped.receipt().contains("Skipped"));
        reject(skipped::start);
        check(start.advance(fact("100%", null)).skipReason() != null);
        check(start.advance(fact("0%", 60)).skipReason() == null);
        check(start.advance(fact("0%", 61)).skipReason() == null);
        var recheck = new TaskProgress(plan(VOLUME, WEATHER, RAIN)).start()
                .advance(fact("first action", null)).advance(fact("old forecast", 100)).pause();
        check(recheck.getRecheckForecast());
        check(recheck.start().getIndex() == 1);
        var refreshed = recheck.start().advance(fact("new forecast", 9));
        check(refreshed.skipReason().contains("9%"));
        check(!refreshed.receipt().contains("old forecast"));
        check(refreshed.receipt().contains("first action"));
        check(refreshed.failed("failed", false).start().getIndex() == 1);
        var daily = new org.json.JSONObject().put("precipitation_probability_max",
                new org.json.JSONArray("[0,60.0,100,101,-1,null,60.5,\"80\",true]"));
        check(Weather.INSTANCE.dailyChance(daily, 0) == 0);
        check(Weather.INSTANCE.dailyChance(daily, 1) == 60);
        check(Weather.INSTANCE.dailyChance(daily, 2) == 100);
        for (int i = 3; i < 10; i++) check(Weather.INSTANCE.dailyChance(daily, i) == null);
        check(Weather.INSTANCE.dailyChance(new org.json.JSONObject(), 0) == null);
        var volume = new TaskProgress(plan(VOLUME, TIMER, WEATHER, SUMMARY)).start()
                .advance(fact("volume readback", null));
        check(volume.getIndex() == 1 && volume.getPhase() == TaskPhase.RUNNING);
        var paused = volume.pause();
        reject(() -> paused.advance(fact("stale", null)));
        var handoff = paused.start().advance(fact("timer requested", null));
        check(handoff.getPhase() == TaskPhase.PAUSED && handoff.getIndex() == 2);
        var failed = handoff.start().failed("offline", false);
        check(failed.getIndex() == 2 && failed.getResults().size() == 2);
        var summary = failed.start().advance(fact("weather data", 71));
        check(summary.observations().equals(java.util.List.of("weather data")));
        var done = summary.advance(fact("advice", null));
        check(done.getPhase() == TaskPhase.FINISHED && done.getIndex() == 4);
        check(done.getConclusion() == null && !done.getOnlyWeather());
        check(WeatherComparison.Companion.from(done, "forecast") == null);
        check(done.receipt().indexOf("timer requested") == done.receipt().lastIndexOf("timer requested"));
        check(TaskPlan.Companion.summaryText("{\"action\":\"chat\",\"text\":\"Pack an umbrella.\"}", false)
                .equals("Pack an umbrella."));
        reject(() -> TaskPlan.Companion.summaryText(TIMER, false));
        reject(() -> AssistantRouter.INSTANCE.decode(TIMER + VOLUME, null, ""));
        reject(() -> AssistantRouter.INSTANCE.decode(RAIN, null, ""));
        reject(() -> AssistantRouter.INSTANCE.decode(TIMER.replace("60}", "60,\"steps\":[]}"), null, ""));
        reject(() -> AssistantRouter.INSTANCE.decode(TIMER + " ignored " + VOLUME, null, ""));
        reject(() -> TaskPlan.Companion.summaryText("{\"action\":\"chat\",\"text\":\"ok\"}" + TIMER, false));
        check(AssistantRouter.INSTANCE.decode("```json\n" + TIMER + "\n```", null, "") instanceof Reply.Control);
        reject(() -> TaskPlan.Companion.summaryText("{\"action\":\"chat\",\"text\":\"Requested: timer\"}", false));
        reject(() -> TaskPlan.Companion.summaryText("{\"action\":\"chat\",\"text\":\"ok\",\"steps\":[]}", false));
        System.out.println(checks + " task planning and recovery checks passed");
    }
}
