/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.util.Objects;

public class ActionsTest {
    private static int count;
    private static void expect(String input, String label) {
        Command command = Actions.INSTANCE.local(input);
        String actual = command == null ? null : command.getLabel();
        if (!Objects.equals(actual, label)) throw new AssertionError(input + " -> " + actual);
        count++;
    }

    public static void main(String[] args) {
        TestStrings.use(java.util.Locale.CHINA);
        expect("请帮我拍个照！", "后置拍照 · 3 秒倒计时");
        expect("自拍", "前置自拍 · 3 秒倒计时");
        expect("打开闹钟", "打开闹钟列表");
        expect("查一下杭州天气", null);
        expect("帮我查一下上海明天会不会下雨", null);
        expect("搜索杭州天气", "使用浏览器搜索「杭州天气」");
        expect("倒计时五分钟", "启动 300 秒倒计时");
        expect("设个十五分钟的倒计时", "启动 900 秒倒计时");
        expect("倒计时两小时", "启动 7200 秒倒计时");
        expect("开始计时24小时", "启动 86400 秒倒计时");
        expect("设置一个晚上七点半的闹钟", "设置下一次 19:30 的闹钟");
        expect("早上六点四十五分的闹钟", "设置下一次 06:45 的闹钟");
        expect("设个07:09的闹钟", "设置下一次 07:09 的闹钟");
        expect("麻烦你帮我把媒体音量调到百分之三十五", "将媒体音量调至 35%");
        expect("打开Wi-Fi设置", "打开 Wi-Fi 设置");
        expect("打开蓝牙设置", "打开蓝牙设置");
        expect("打开手电筒", "打开手电筒");
        expect("关掉手电筒", "关闭手电筒");
        expect("搜索一下Pixel 10", "使用浏览器搜索「Pixel 10」");
        for (String input : new String[]{"倒计时零秒", "计时二十五小时", "音量101", "设置24:01的闹钟",
                "设个12:61闹钟", "不要拍照",
                "每天早上七点闹钟", "明天下午三点的闹钟", "打开手电筒并拍照", "打开飞行模式"}) {
            expect(input, null);
        }
        TestStrings.use(java.util.Locale.ENGLISH);
        expect("take a photo", "Take a photo in 3 seconds");
        expect("turn off the flashlight", "Turn off flashlight");
        expect("open Wi-Fi settings", "Open Wi-Fi settings");
        expect("open Bluetooth settings", "Open Bluetooth settings");
        expect("please set a timer for 1 second", "Start a timer for one second");
        expect("start a timer for 5 minutes", "Start a timer for 300 seconds");
        expect("set an alarm for 12:30 AM", "Set an alarm for the next 00:30");
        expect("set an alarm for 7:35 pm", "Set an alarm for the next 19:35");
        expect("set an alarm for 19:00 pm", null);
        expect("set media volume to 15%", "Set media volume to 15%");
        expect("set volume to 101 percent", null);
        expect("do not set a timer for 10 minutes", null);
        System.out.println(count + " local action checks passed");
    }
}
