/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.io.BufferedReader
import java.io.IOException
import java.net.SocketTimeoutException
import org.json.JSONObject

internal object ChatStream {
    private val chat = Regex("""^\s*\{\s*"action"\s*:\s*"chat"\s*,\s*"text"\s*:\s*""")

    // The assistant generates action receipts itself. Never accept one as model chat.
    fun isChatText(text: String): Boolean {
        val value = text.trimStart()
        return value.isNotEmpty() &&
            !value.startsWith("已请求") &&
            !value.startsWith("已发送操作请求") &&
            !value.startsWith("Requested:", ignoreCase = true)
    }

    // Retry inference only. A tool is never executed from within this block.
    fun retryTimeout(
        emit: (String) -> Unit,
        retrying: () -> Unit,
        attempt: ((String) -> Unit) -> String,
    ): String {
        var visible = false
        return try {
            attempt {
                visible = true
                emit(it)
            }
        } catch (e: SocketTimeoutException) {
            if (visible) throw e
            retrying()
            attempt(emit)
        }
    }

    // Only preview the string value of an identified chat response. A command is
    // never interpreted from partial fragments, even if the stream terminates early.
    fun preview(raw: String): String? {
        val start = chat.find(raw)?.range?.last?.plus(1) ?: return null
        if (raw.getOrNull(start) != '"') return null
        var i = start + 1
        while (i < raw.length) {
            val c = raw[i]
            if (c == '"') break
            if (c == '\\') {
                val size = if (raw.getOrNull(i + 1) == 'u') 6 else 2
                if (i + size > raw.length) break
                i += size
            } else i++
        }
        return runCatching {
                val value =
                    JSONObject("{\"text\":" + raw.substring(start, i) + "\"}").getString("text")
                value.dropLastWhile { it.isHighSurrogate() }.takeIf(::isChatText)
            }
            .getOrNull()
    }

    fun checkCompletion(choice: JSONObject) {
        if (!choice.isNull("finish_reason") && choice.opt("finish_reason") != "stop")
            throw IOException("Incomplete model response")
    }

    fun read(reader: BufferedReader, emit: (String) -> Unit): String {
        val text = StringBuilder()
        var bytesRead = 0
        var done = false
        var next = 0L
        while (true) {
            val line = reader.readLine() ?: break
            bytesRead += line.length + 1
            require(bytesRead <= 4_194_304)
            if (!line.startsWith("data:")) continue
            val event = line.substring(5).trim()
            if (event == "[DONE]") {
                done = true
                break
            }
            if (event.isEmpty()) continue
            val chunk = JSONObject(event)
            if (chunk.has("error")) throw IOException("Model stream failed")
            val choice = chunk.optJSONArray("choices")?.optJSONObject(0) ?: continue
            checkCompletion(choice)
            if (choice.optString("finish_reason") == "stop") done = true
            val fragment = choice.optJSONObject("delta")?.opt("content") as? String ?: continue
            text.append(fragment)
            require(text.length <= 131072)
            val now = System.nanoTime()
            if (now >= next) {
                preview(text.toString())?.let(emit)
                next = now + 70_000_000L
            }
        }
        if (!done || text.isBlank()) throw IOException("Incomplete model stream")
        return text.toString().trim()
    }
}
