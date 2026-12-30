/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

/** Keep recent turns together, with a predictable upper bound on model context. */
internal object ConversationHistory {
    private const val MAX_CHARS = 12000
    private const val MAX_ANSWER = 4000

    private fun excerpt(text: String): String {
        if (text.length <= MAX_ANSWER) return text
        val boundary =
            if (text[MAX_ANSWER - 2].isHighSurrogate()) MAX_ANSWER - 2 else MAX_ANSWER - 1
        return text.take(boundary) + "…"
    }

    fun recent(history: List<Pair<String, String>>): List<Pair<String, String>> {
        var budget = MAX_CHARS
        val turns = mutableListOf<Pair<String, String>>()
        for ((question, answer) in history.takeLast(6).asReversed()) {
            val text = excerpt(answer)
            val cost = question.length + text.length
            if (cost > budget) break
            turns.add(question to text)
            budget -= cost
        }
        return turns.asReversed()
    }
}

internal data class ConversationSnapshot
@JvmOverloads
constructor(
    val turns: List<Pair<String, String>>,
    val weather: Forecast?,
    val weatherQuestion: String,
    val needsAdvice: Boolean,
    val waiting: Boolean,
    val savedAt: Long,
    val comparison: WeatherComparison? = null,
    val reports: List<String> = emptyList(),
) {
    fun validAt(now: Long) = turns.isNotEmpty() && now - savedAt in 0L until LIFETIME_MS

    companion object {
        const val LIFETIME_MS = 300_000L
    }
}
