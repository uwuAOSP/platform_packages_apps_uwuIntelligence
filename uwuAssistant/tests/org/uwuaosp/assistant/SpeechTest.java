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
        VoiceCommands speech = VoiceCommands.INSTANCE;
        check(speech.endsConversation("不用了。"));
        check(speech.endsConversation("  停止！  "));
        check(speech.endsConversation("That's all."));
        check(speech.endsConversation("CANCEL"));
        check(!speech.endsConversation("停止播放音乐"));
        check(!speech.endsConversation("Stop the timer"));
        check(!speech.endsConversation("再见用英语怎么说"));
        check(!speech.endsConversation("Stop music"));
        check(!speech.endsConversation("取消第一个任务"));
        check(!speech.endsConversation("识别这首歌"));
        System.out.println(checks + " follow-up voice checks passed");
    }
}
