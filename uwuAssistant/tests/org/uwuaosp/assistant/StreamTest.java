/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import kotlin.Unit;
import org.json.JSONObject;

public class StreamTest {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Stream case " + checks);
        checks++;
    }
    private static String event(String text) {
        return "data: {\"choices\":[{\"delta\":{\"content\":" + JSONObject.quote(text) + "}}]}\n\n";
    }
    // Kotlin callbacks have no checked exception declaration.
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> String timeout() throws E {
        throw (E) new SocketTimeoutException();
    }

    private static void retryChecks(ChatStream stream) {
        int[] attempts = {0};
        int[] retries = {0};
        String value = stream.retryTimeout(text -> Unit.INSTANCE,
                () -> { retries[0]++; return Unit.INSTANCE; },
                emit -> ++attempts[0] == 1 ? timeout() : "回复");
        check("回复".equals(value) && attempts[0] == 2 && retries[0] == 1);
        for (String mode : new String[]{"timeout", "partial", "cancel"}) {
            attempts[0] = retries[0] = 0;
            try {
                stream.retryTimeout(text -> Unit.INSTANCE,
                        () -> { retries[0]++; return Unit.INSTANCE; },
                        emit -> {
                            attempts[0]++;
                            if (mode.equals("partial")) emit.invoke("已显示正文");
                            if (mode.equals("cancel")) throw new CancellationException();
                            return timeout();
                        });
                throw new AssertionError("ignored failure");
            } catch (Exception e) {
                check(mode.equals("cancel") ? e instanceof CancellationException
                        : e instanceof SocketTimeoutException);
                check(attempts[0] == (mode.equals("timeout") ? 2 : 1));
                check(retries[0] == attempts[0] - 1);
            }
        }
    }
    public static void main(String[] args) {
        ChatStream stream = ChatStream.INSTANCE;
        retryChecks(stream);
        String head = "{\"action\":\"chat\",\"text\":\"";
        check(stream.preview(head) == null);
        check("你好".equals(stream.preview(head + "你好\\")));
        check("你好".equals(stream.preview(head + "你好\\u12")));
        check("月\n亮".equals(stream.preview(head + "月\\n亮\"}")));
        check("月\"亮".equals(stream.preview(head + "月\\\"亮")));
        check("测试".equals(stream.preview(head + "测试\\ud83d")));
        check("测试😸".equals(stream.preview(head + "测试\\ud83d\\ude38")));
        String cmd = "{\"action\":\"launch\",\"name\":\"计算器\"}";
        check(stream.preview(cmd) == null);
        check(stream.preview(head + "已请求：打开计算器") == null);
        check(stream.preview(head + " Requested: open camera") == null);
        String other = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hidden\"}}]}\n\n";
        ArrayList<String> seen = new ArrayList<>();
        String answer = stream.read(new BufferedReader(new StringReader(other + event(head + "好的")
                + event("！\"}") + "data: [DONE]\n")), text -> { seen.add(text); return Unit.INSTANCE; });
        check(answer.equals(head + "好的！\"}"));
        check(seen.contains("好的") && !seen.toString().contains("hidden"));
        String command = stream.read(new BufferedReader(new StringReader(event(cmd) + "data: [DONE]\n")),
                text -> { throw new AssertionError("previewed action"); });
        check(command.equals(cmd));
        for (String reason : new String[] {"length", "content_filter", "tool_calls", "error"}) {
            String truncated = event(cmd)
                    + "data: {\"choices\":[{\"finish_reason\":\"" + reason + "\"}]}\n\n"
                    + "data: [DONE]\n";
            try {
                stream.read(new BufferedReader(new StringReader(truncated)), text -> Unit.INSTANCE);
                throw new AssertionError("accepted " + reason);
            } catch (Exception e) { check(e instanceof IOException); }
        }
        try {
            stream.read(new BufferedReader(new StringReader(event(cmd))), text -> Unit.INSTANCE);
            throw new AssertionError("accepted unterminated action");
        } catch (Exception e) { check(e instanceof IOException); }
        System.out.println(checks + " stream checks passed");
    }
}
