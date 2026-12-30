/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

public class SpeechTest {
    private static int checks;

    private static void check(boolean value) {
        if (!value) throw new AssertionError("Speech case " + checks);
        checks++;
    }

    public static void main(String[] args) {
        SpokenText speech = SpokenText.INSTANCE;
        check(speech.endsConversation("不用了。"));
        check(speech.endsConversation("  停止！  "));
        check(speech.endsConversation("That's all."));
        check(speech.endsConversation("CANCEL"));
        check(!speech.endsConversation("停止播放音乐"));
        check(!speech.endsConversation("Stop the timer"));
        check(!speech.endsConversation("再见用英语怎么说"));
        String weather = String.join("", speech.chunks(
                "12-29 08:30  阴 -2.5°C 降水 15%\nOpen-Meteo · 当地时间"));
        check(weather.contains("12月29日"));
        check(weather.contains("08点30分"));
        check(weather.contains("零下2点5摄氏度"));
        check(weather.contains("百分之15"));
        check(!weather.contains("Open-Meteo"));
        check(speech.chunks("https://example.org/sample").isEmpty());
        check(speech.chunks("```java\nsecret\n```").isEmpty());
        check(speech.chunks("你好。再见！").size() == 2);
        check(speech.chunks("长".repeat(200)).stream().allMatch(s -> s.length() <= 48));
        String english = String.join("", speech.chunks("08:30, -2.5°C, 15%", false));
        check(english.equals("08:30, -2.5°C, 15%"));
        System.out.println(checks + " speech checks passed");
    }
}
