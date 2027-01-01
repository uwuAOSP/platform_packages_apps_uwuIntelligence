/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant;

import java.util.ArrayList;
import java.util.List;
import kotlin.Pair;

public class ConversationHistoryTest {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Conversation case " + checks);
        checks++;
    }

    public static void main(String[] args) {
        var history = ConversationHistory.INSTANCE;
        var turns = new ArrayList<Pair<String, String>>();
        check(history.recent(turns).isEmpty());
        for (int i = 0; i < 10; i++) turns.add(new Pair<>("q" + i, "a" + i));
        var recent = history.recent(turns);
        check(recent.size() == 6);
        check(recent.get(0).getFirst().equals("q4"));
        check(recent.get(5).getSecond().equals("a9"));
        turns.clear();
        check(recent.size() == 6);
        var snapshot = new ConversationSnapshot(recent, null, "", false, false, 1_000L);
        check(!snapshot.validAt(999L));
        check(snapshot.validAt(1_000L));
        check(snapshot.validAt(300_999L));
        check(!snapshot.validAt(301_000L));
        check(!new ConversationSnapshot(List.of(), null, "", false, false, 0L).validAt(0L));
        String longAnswer = "a".repeat(3998) + "🌈! more";
        for (int i = 0; i < 6; i++) turns.add(new Pair<>("q".repeat(2001), longAnswer));
        var clipped = history.recent(turns);
        check(clipped.size() == 2);
        check(clipped.get(0).getSecond().equals("a".repeat(3998) + "…"));
        check(turns.get(5).getSecond().equals(longAnswer));
        check(history.recent(List.of(new Pair<>("q".repeat(12001), "answer"))).isEmpty());
        System.out.println(checks + " conversation retention checks passed");
    }
}
