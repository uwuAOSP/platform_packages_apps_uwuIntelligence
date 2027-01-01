/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.util.HashSet;
import java.util.Set;

public class GamePolicyTest {
    public static void main(String[] args) {
        Set<String> packages = new HashSet<>();
        int count = 0;
        for (GameMode mode : GameMode.values()) {
            for (String pkg : mode.getPackages()) {
                if (!packages.add(pkg)) throw new AssertionError(pkg);
            }
            String tap = "{\"mode\":\"" + mode.name()
                    + "\",\"solo\":true,\"safe\":true,\"action\":\"tap\",\"x\":100,\"y\":500}";
            String drag = tap.replace("tap", "drag");
            for (String good : new String[]{tap, tap.replace("tap", "wait"),
                    drag.replace("}", ",\"toX\":250,\"toY\":900}")}) {
                if (mode.decode(good) == null) throw new AssertionError(good);
                count++;
            }
            for (String bad : new String[]{drag, "{}", "not JSON", tap.replace("100", "0"),
                    tap.replace("500", "991"), tap.replace("100", "10.1"),
                    tap.replace("tap", "stop"), tap.replace("tap", "launch"),
                    tap.replace("solo\":true", "solo\":false"),
                    tap.replace("safe\":true", "safe\":false"),
                    tap.replace(mode.name(), "PVP"),
                    tap.replace(mode.name(), mode == GameMode.WAR ? "DOMAIN" : "WAR")}) {
                if (mode.decode(bad) != null) throw new AssertionError(bad);
                count++;
            }
        }
        if (!packages.equals(Set.of("com.miHoYo.hkrpg", "com.HoYoverse.hkrpgoversea",
                "com.miHoYo.Yuanshen", "com.miHoYo.GenshinImpact", "com.miHoYo.Nap",
                "com.HoYoverse.Nap"))) throw new AssertionError(packages);
        System.out.println(count + " move checks and exact package allowlist passed");
    }
}
