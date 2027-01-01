/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import kotlin.Unit;
import java.util.concurrent.CancellationException;

public class RouterTest {
    static int count;
    static void check(boolean ok) {
        if (!ok) throw new AssertionError("Routing case " + count);
        count++;
    }

    static Reply decode(String response) {
        return AssistantRouter.INSTANCE.decode(response, new Forecast("南京", 0, false), "上海");
    }

    public static void main(String[] args) {
        TestStrings.use(java.util.Locale.CHINA);
        AssistantRouter r = AssistantRouter.INSTANCE;
        for (String q : new String[]{"查一下杭州天气", "你好", "打开计算器", "把媒体音量调到50%"}) {
            int[] calls = {0};
            Reply reply = r.route(q, null, false, "", () -> {
                calls[0]++;
                return "{\"action\":\"chat\",\"text\":\"语义优先\"}";
            }, e -> { throw new AssertionError(e); });
            if (q.equals("你好")) check(reply.equals(new Reply.Chat("语义优先")) && calls[0] == 1);
            else check(calls[0] == 0 && (reply instanceof Reply.Control || reply instanceof Reply.WeatherRequest));
        }
        String weather = "{\"action\":\"weather\",\"city\":\"\",\"day\":2,\"weekly\":false,\"advice\":true}";
        check(decode(weather).equals(new Reply.WeatherRequest(new Forecast("南京", 2, false), true)));
        check(r.decode(weather, null, "上海").equals(new Reply.WeatherRequest(new Forecast("上海", 2, false), true)));
        check(r.route("换个城市", null, true, "上海", () -> weather, e -> Unit.INSTANCE)
                .equals(new Reply.WeatherRequest(new Forecast("", 2, false), true)));
        check(r.route("打开手电筒", null, false, "", () -> {throw new IllegalStateException("offline");}, e -> Unit.INSTANCE) instanceof Reply.Control);
        check(r.route("查一下杭州天气", null, false, "", null, e -> Unit.INSTANCE) instanceof Reply.WeatherRequest);
        for (String bad : new String[]{"已请求：打开计算器", "{\"action\":\"chat\",\"text\":\"已请求：打开计算器\"}",
                "{\"action\":\"chat\"}", "{\"context\":\"旧结果\"}", weather.replace(":2", ":7"), weather.replace(":2", ":-1"),
                "{\"action\":\"volume\",\"value\":110}", "{\"action\":\"unrecognized\"}",
                "{\"action\":\"chat\",\"text\":\"Requested: open camera\"}"}) {
            try { decode(bad); throw new AssertionError(bad); } catch (IllegalArgumentException expected) { count++; }
        }
        try {
            r.route("帮我分析一段资料", null, false, "", () -> {throw new CancellationException();}, e -> Unit.INSTANCE);
            throw new AssertionError("Cancelled request ran a command");
        } catch (CancellationException expected) { count++; }
        TestStrings.use(java.util.Locale.ENGLISH);
        check(r.route("hello", null, false, "", null, e -> Unit.INSTANCE)
                .equals(new Reply.Chat("Hi, I’m uwu Assistant. What can I help you with?")));
        check(r.route("thanks", null, false, "", null, e -> Unit.INSTANCE)
                .equals(new Reply.Chat("You’re welcome!")));
        System.out.println(count + " AI routing checks passed");
    }
}
