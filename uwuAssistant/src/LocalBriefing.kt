/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.*

internal enum class LocalBriefing(val title: Int) {
    TODAY(R.string.brief_today),
    TOMORROW(R.string.brief_tomorrow),
    INBOX(R.string.remind_inbox);

    companion object {
        private val calendar =
            Regex(
                """(?i)(?:今天|明天|今日|明日|我(?:的)?|查看|查询|接下来|下个|下一场|有什么|有哪些|几点|还有|安排了什么).{0,18}(?:日程|会议|安排|日历)|^(?:我的)?(?:日程|日历|会议)(?:安排|列表|有哪些|还有什么)?$|\b(?:my|today[’']?s?|tomorrow[’']?s?|next)\b.{0,20}\b(?:meetings?|calendar|events?|schedule|agenda)\b"""
            )
        private val inbox =
            Regex(
                """(?i)通知摘要|通知汇总|通知概览|通知有多少|有(?:什么|哪些|多少|没有新)通知|查看通知|总结通知|\b(?:my notifications|notification (?:brief|summary)|new notifications)\b"""
            )
        private val unsupported =
            Regex(
                """(?i)后天|下周|星期|周[一二三四五六日]|昨天|下个月|创建|添加|取消|修改|删除|更改|打开|安排一个|给我安排|设置|[0-9]+月|[0-9]+日|\b(?:last|week|month|yesterday|delete|schedule a|create|cancel|open)\b"""
            )

        fun parse(input: String): LocalBriefing? {
            val text = input.trim().trimEnd('?', '？', '。', '.')
            if (
                text.length > 90 ||
                    unsupported.containsMatchIn(text) ||
                    Regex("""(?i)微信|短信|发给|回复|提醒我|\b(?:sms|wechat|reply|remind)\b""")
                        .containsMatchIn(text)
            )
                return null
            if (inbox.containsMatchIn(text)) return INBOX
            if (!calendar.containsMatchIn(text)) return null
            return if (Regex("(?i)明天|明日|tomorrow").containsMatchIn(text)) TOMORROW else TODAY
        }
    }

    fun agenda(context: Context): String {
        val now = ZonedDateTime.now()
        val day = now.toLocalDate().plusDays(if (this == TOMORROW) 1 else 0)
        val from =
            if (this == TODAY) now.toInstant().toEpochMilli()
            else day.atStartOfDay(now.zone).toInstant().toEpochMilli()
        val to = day.plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        val slots = AgendaReminders.query(context, from, to).distinct().sortedBy { it.start }
        fun time(ms: Long) =
            Instant.ofEpochMilli(ms)
                .atZone(now.zone)
                .toLocalTime()
                .withSecond(0)
                .withNano(0)
                .toString()
        if (slots.isEmpty()) return context.getString(R.string.brief_empty)
        val list =
            slots.take(8).joinToString("\n") {
                val start =
                    if (it.start < from) context.getString(R.string.brief_ongoing)
                    else time(it.start)
                val end =
                    if (it.end >= to) context.getString(R.string.brief_next_day) else time(it.end)
                context.getString(R.string.brief_range, start, end)
            }
        return if (slots.size > 8)
            list + "\n" + context.getString(R.string.brief_more, slots.size - 8)
        else list
    }
}

/** On-demand reads do not enable persistent reminders, and never enter the chat transcript. */
@Composable
internal fun BriefingCard(request: LocalBriefing) {
    val context = LocalContext.current as ComponentActivity
    val store = context.reminders
    var answer by remember { mutableStateOf("") }
    var resumed by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var canQuery by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            canQuery = it
            denied = !it
        }
    DisposableEffect(context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumed = true
                canQuery = store.canReadAgenda()
            }
            if (event == Lifecycle.Event.ON_PAUSE) {
                resumed = false
                answer = ""
            }
        }
        context.lifecycle.addObserver(observer)
        onDispose { context.lifecycle.removeObserver(observer) }
    }
    val revision by store.revision.collectAsState()
    val inbox = request == LocalBriefing.INBOX
    LaunchedEffect(request, resumed, canQuery, if (inbox) revision else 0L) {
        if (!resumed || context.getSystemService(KeyguardManager::class.java)!!.isDeviceLocked)
            return@LaunchedEffect
        if (inbox) {
            answer =
                if (!store.enabled(ReminderOption.DIGEST) || !store.canSeeNotifications())
                    context.getString(R.string.brief_grant_digest)
                else
                    store.cards().firstOrNull { it.kind == CardKind.INBOX }?.detail
                        ?: context.getString(R.string.brief_no_summary)
        } else if (canQuery) {
            answer =
                try {
                    withContext(Dispatchers.IO) { request.agenda(context.applicationContext) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    context.getString(R.string.brief_unavailable)
                }
        }
    }
    LaunchedEffect(resumed, request) {
        if (resumed && inbox && store.enabled(ReminderOption.DIGEST)) WeChatReplies.refreshCounts()
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(request.title), style = MaterialTheme.typography.titleMedium)
            if (!inbox && !canQuery) {
                Text(
                    stringResource(R.string.brief_grant_agenda),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (denied) Text(stringResource(R.string.remind_no_permission))
                TextButton({ permission.launch(Manifest.permission.READ_CALENDAR) }) {
                    Text(stringResource(R.string.brief_check))
                }
            } else if (answer.isNotBlank()) Text(answer)
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}
