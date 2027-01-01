/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.assistant

import org.json.JSONObject

internal enum class GameMode(val titleRes: Int, val strategyRes: Int, vararg val packages: String) {
    WAR(
        R.string.feature_game_war,
        R.string.prompt_war,
        "com.miHoYo.hkrpg",
        "com.HoYoverse.hkrpgoversea",
    ),
    DOMAIN(
        R.string.feature_game_domain,
        R.string.prompt_domain,
        "com.miHoYo.Yuanshen",
        "com.miHoYo.GenshinImpact",
    ),
    HOLLOW(
        R.string.feature_game_hollow,
        R.string.prompt_hollow,
        "com.miHoYo.Nap",
        "com.HoYoverse.Nap",
    );

    fun decode(reply: String): Move? =
        runCatching {
                val raw = reply.trim().removeSurrounding("```json", "```").trim()
                require(raw.startsWith("{") && raw.endsWith("}"))
                val j = JSONObject(raw)
                require(j.opt("mode") == name && j.opt("solo") == true && j.opt("safe") == true)
                fun coord(k: String) = (j.get(k) as Int).also { require(it in 10..990) }
                when (j.getString("action")) {
                    "wait" -> Move("wait")
                    "tap" -> Move("tap", coord("x"), coord("y"))
                    "drag" -> Move("drag", coord("x"), coord("y"), coord("toX"), coord("toY"))
                    else -> null
                }
            }
            .getOrNull()
}

internal data class Move(
    val type: String,
    val x: Int = 0,
    val y: Int = 0,
    val toX: Int = 0,
    val toY: Int = 0,
)

internal class GameGuard {
    companion object {
        private val sensitiveText =
            Regex(
                "登录|注册|隐私|用户协议|实名认证|验证码|密码|下载资源|资源下载|支付|充值|购买通行证|跃迁|祈愿|抽卡|联机|匹配中|多人|对战|pvp|sign[ -]?in|password|checkout",
                RegexOption.IGNORE_CASE,
            )

        fun sensitive(value: CharSequence?) = value != null && sensitiveText.containsMatchIn(value)
    }

    private val recent = ArrayDeque<Move>()
    private var waiting = 0

    fun block(move: Move): Boolean {
        if (move.type == "wait") return ++waiting > 12
        waiting = 0
        if (recent.size == 8) recent.removeFirst()
        recent.addLast(move)
        fun close(a: Move, b: Move) =
            a.type == b.type &&
                kotlin.math.abs(a.x - b.x) <= 12 &&
                kotlin.math.abs(a.y - b.y) <= 12 &&
                kotlin.math.abs(a.toX - b.toX) <= 12 &&
                kotlin.math.abs(a.toY - b.toY) <= 12
        // Repeated taps with small coordinate jitter or four trips around the same pair.
        return (recent.size >= 4 && recent.takeLast(4).all { close(it, move) }) ||
            (recent.size == 8 && (2..7).all { close(recent[it], recent[it % 2]) })
    }
}
