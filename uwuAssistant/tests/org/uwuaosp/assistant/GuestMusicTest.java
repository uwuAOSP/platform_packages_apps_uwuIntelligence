/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.util.List;

public class GuestMusicTest {
    private static int count;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Guest search " + count);
        count++;
    }
    private static void reject(Runnable parse) {
        try { parse.run(); throw new AssertionError("Invalid response accepted"); }
        catch (Exception expected) { count++; }
    }
    public static void main(String[] args) {
        GuestMusic request = new GuestMusic("雨声", "甲", true);
        check(request.getKeywords().equals("甲 雨声"));
        check(new GuestMusic("a &b=#", "", false).getEndpoint().endsWith("&s=a+%26b%3D%23"));
        reject(() -> new GuestMusic("", "", false));
        reject(() -> new GuestMusic("a\nb", "", false));
        reject(() -> new GuestMusic("x".repeat(121), "", true));
        String result = """
                {"code":200,"result":{"songs":[
                    {"id":1,"name":"雨声","artists":[{"name":"乙"}]},
                    {"id":2,"name":"雨声","artists":[{"name":"甲"}],"album":{"name":"自然"},"url":"https://evil.invalid/"},
                    {"id":2,"name":"重复","artists":[{"name":"甲"}]},
                    {"id":-1,"name":"拒绝","artists":[{"name":"甲"}]},
                    {"id":"https://evil.invalid","name":"拒绝","artists":[{"name":"甲"}]},
                    {"id":5.5,"name":"拒绝","artists":[{"name":"甲"}]},
                    {"id":6,"name":"拒绝","artists":[]},
                    {"id":7,"name":"拒绝\\u202e","artists":[{"name":"甲"}]},
                    {"id":4500000000,"name":"风声","artists":[{"name":"甲"},{"name":"乙"}]}
                ]}}
                """;
        List<Track> songs = request.parse(result);
        check(songs.size() == 3);
        check(songs.get(0).getId() == 2 && request.exact(songs.get(0)));
        check(songs.get(0).getCaption().equals("甲 · 自然"));
        check(songs.get(0).getUrl().equals("https://music.163.com/m/song?id=2"));
        check(!request.exact(songs.get(1)));
        check(songs.get(2).getId() == 4500000000L && songs.get(2).getCaption().equals("甲 / 乙"));
        check(request.parse("{\"code\":200,\"result\":{\"songCount\":0}}").isEmpty());
        reject(() -> request.parse("{\"code\":401}"));
        reject(() -> request.parse("{\"code\":200,\"result\":{}}"));
        reject(() -> request.parse("not json"));
        var router = AssistantRouter.INSTANCE;
        for (int i = 1; i <= 5; i++) {
            check(router.decode("{\"action\":\"music_pick\",\"index\":" + i + "}", null, "")
                    .equals(new Reply.MusicPick(i)));
        }
        for (String index : new String[]{"0","-1","6","1.5","null","\"2\""}) {
            reject(() -> router.decode("{\"action\":\"music_pick\",\"index\":" + index + "}", null, ""));
        }
        System.out.println(count + " guest catalog checks passed");
    }
}
