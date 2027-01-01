/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.util.Objects;

public class WeatherTest {
    private static int count;
    private static void expect(String q, Forecast last, boolean waiting, Forecast expected) {
        Forecast actual = Weather.INSTANCE.parse(q, last, waiting);
        if (!Objects.equals(expected, actual)) throw new AssertionError(q + " -> " + actual);
        count++;
    }

    public static void main(String[] args) {
        Forecast empty = new Forecast("", 0, false);
        Forecast today = new Forecast("上海", 0, false);
        Forecast tomorrow = new Forecast("上海", 1, false);
        expect("今天天气怎么样？", null, false, empty);
        expect("上海", empty, true, today);
        expect("请帮我查一下上海市的天气", null, false, today);
        expect("明天呢", today, false, tomorrow);
        expect("上海明天会下雨吗", null, false, tomorrow);
        expect("北京呢", tomorrow, false, new Forecast("北京", 1, false));
        expect("未来七天", today, false, new Forecast("上海", 0, true));
        expect("后天呢", today, false, new Forecast("上海", 2, false));
        expect("昆明天气", null, false, new Forecast("昆明", 0, false));
        expect("昆明明天天气", null, false, new Forecast("昆明", 1, false));
        expect("明天天气", null, false, new Forecast("", 1, false));
        expect("weather in London", null, false, new Forecast("london", 0, false));
        expect("What's the weather like in Paris tomorrow?", null, false, new Forecast("paris", 1, false));
        expect("weather near me", null, false, new Forecast("", 0, false));
        expect("today?", tomorrow, false, today);
        expect("打开天气", null, false, null);
        expect("聊聊天", null, false, null);
        expect("谢谢", empty, true, null);
        expect("现在几点", empty, true, null);
        expect("聊聊天", empty, true, null);
        expect("继续说说", empty, true, null);
        expect("你能做什么呢", today, false, null);
        expect("hello", empty, true, null);
        expect("明天上海天气怎么样", null, false, tomorrow);
        expect("查一下杭州天气", null, false, new Forecast("杭州", 0, false));
        expect("杭州明天出门需要带伞吗", null, false, new Forecast("杭州", 1, false));
        expect("那后天呢", today, false, new Forecast("上海", 2, false));
        expect("大后天天气怎么样", today, false, new Forecast("上海", 3, false));
        expect("明天出门用不用带伞？", today, false, tomorrow);
        expect("现在外面多少度", today, false, today);
        expect("上海明天下雪吗", null, false, tomorrow);
        expect("那明天会冷吗", today, false, tomorrow);
        expect("会不会下雨", tomorrow, false, tomorrow);
        expect("我这里今天天气怎么样", null, false, empty);
        expect("帮我查下本地天气", null, false, empty);
        expect("我想知道上海的天气情况", null, false, today);
        expect("温度计的原理", null, false, null);
        expect("手机温度是多少", null, false, null);
        expect("给我讲个天气的笑话", today, false, null);
        expect("请帮我打开天气", null, false, null);
        expect("搜索杭州天气", null, false, null);
        expect("讲个故事", empty, true, null);
        expect("未来一周", today, false, new Forecast("上海", 0, true));
        expect("北京呢", new Forecast("上海", 0, true), false, new Forecast("北京", 0, true));
        expect("你呢", today, false, null);
        System.out.println(count + " weather checks passed");
    }
}
