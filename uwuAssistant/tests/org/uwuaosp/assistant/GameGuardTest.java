/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

public class GameGuardTest {
    static int count;

    static void check(boolean condition) {
        if (!condition) throw new AssertionError("Game guard case " + count);
        count++;
    }

    public static void main(String[] args) {
        for (String word : new String[]{"密码", "开始匹配中", "充值中心", "手机号登录", "联机", "下载资源",
                "资源下载中", "PVP", "验证码", "支付", "sign in", "Checkout", "抽卡", "用户协议"}) {
            check(GameGuard.Companion.sensitive(word));
        }
        for (String word : new String[]{null, "", "货币战争", "对局中", "战斗中"}) {
            check(!GameGuard.Companion.sensitive(word));
        }
        GameGuard guard = new GameGuard();
        for (int i = 0; i < 13; i++) {
            check(guard.block(new Move("wait", 0, 0, 0, 0)) == (i == 12));
        }
        for (int i = 0; i < 4; i++) {
            check(guard.block(new Move("tap", 300 + i, 400 - i, 0, 0)) == (i == 3));
        }
        guard = new GameGuard();
        for (int i = 0; i < 8; i++) {
            check(guard.block(new Move("tap", 200, i % 2 == 0 ? 400 : 800, 0, 0)) == (i == 7));
        }
        guard = new GameGuard();
        for (int i = 0; i < 15; i++) {
            check(!guard.block(new Move("drag", 200, 200, 250 + i * 30, 500)));
        }
        for (GameMode mode : GameMode.values()) {
            check(RouterTest.decode("{\"action\":\"game_assist\",\"mode\":\"" + mode.name() + "\"}")
                    .equals(new Reply.GameRequest(mode)));
        }
        for (String attrs : new String[]{"\"mode\":\"PVP\"", "\"mode\":\"WAR\",\"x\":3",
                "\"mode\":false", "\"mode\":\"war\"", "\"mode\":\"WAR\",\"auto\":true"}) {
            try {
                RouterTest.decode("{\"action\":\"game_assist\"," + attrs + "}");
                throw new AssertionError("Unexpected game request " + attrs);
            } catch (IllegalArgumentException expected) { count++; }
        }
        System.out.println(count + " game guard and routing checks passed");
    }
}
