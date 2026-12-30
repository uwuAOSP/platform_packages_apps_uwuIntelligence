/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal enum class Preference(val key: String, val title: Int) {
    CITY("weather_city", R.string.memory_city),
    APP("favorite_app", R.string.memory_app),
    VOLUME("preferred_volume", R.string.memory_volume),
    STYLE("speech_style", R.string.memory_style),
}

internal sealed interface MemoryRequest {
    data class Set(val field: Preference, val value: String) : MemoryRequest

    data class Forget(val field: Preference) : MemoryRequest

    data class Use(val field: Preference) : MemoryRequest

    data object ListSaved : MemoryRequest

    data object Clear : MemoryRequest

    data object Unsupported : MemoryRequest

    companion object {
        private val entry =
            Regex(
                """(?i)^(?:请|帮我)?(?:记住|记一下|保存)(?:我(?:的)?)?(?:以后)?\s*(默认城市|常用城市|常用应用|常用软件|常用音量|常用媒体音量|播报方式|播报风格)\s*(?:是|为|设为|用|[:：])?\s*(.*)$"""
            )
        private val english =
            Regex(
                """(?i)^remember (?:my )?(default city|favorite app|usual (?:media )?volume|speaking style) (?:is |as )?(.+)$"""
            )
        private val forget =
            Regex(
                """(?i)^(?:请)?(?:忘记|清除|forget )(?:我的|my )?(默认城市|常用城市|常用应用|常用软件|常用音量|常用媒体音量|播报方式|播报风格|default city|favorite app|usual (?:media )?volume|speaking style)$"""
            )

        private fun field(label: String) =
            when (label.lowercase()) {
                "默认城市",
                "常用城市",
                "default city" -> Preference.CITY
                "常用应用",
                "常用软件",
                "favorite app" -> Preference.APP
                "播报方式",
                "播报风格",
                "speaking style" -> Preference.STYLE
                else -> Preference.VOLUME
            }

        fun parse(input: String): MemoryRequest? {
            val text = input.trim().trimEnd('。', '.', '!', '！', '？', '?')
            when (text.lowercase()) {
                "你记住了什么",
                "你记得什么",
                "查看偏好",
                "我的偏好",
                "show my preferences",
                "what do you remember" -> return ListSaved
                "忘记所有偏好",
                "忘记全部偏好",
                "清除所有偏好",
                "forget all preferences" -> return Clear
                "打开常用应用",
                "打开我的常用应用",
                "open my favorite app" -> return Use(Preference.APP)
                "恢复常用音量",
                "调到常用音量",
                "使用常用音量",
                "set my usual volume" -> return Use(Preference.VOLUME)
                "以后简短播报",
                "简短播报",
                "use short spoken answers" -> return Set(Preference.STYLE, "brief")
                "以后完整播报",
                "完整播报",
                "use full spoken answers" -> return Set(Preference.STYLE, "full")
            }
            (entry.matchEntire(text) ?: english.matchEntire(text))?.let {
                return Set(field(it.groupValues[1]), it.groupValues[2].trim())
            }
            forget.matchEntire(text)?.let {
                return Forget(field(it.groupValues[1]))
            }
            if (Regex("""(?i)^(?:请|帮我)?(?:记住|忘记|记一下|remember |forget )""").containsMatchIn(text))
                return Unsupported
            return null
        }
    }
}

/** Only explicit, typed choices are persisted. No prompts, drafts or accessibility text. */
internal class LocalPreferences(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("assistant_options", Context.MODE_PRIVATE)

    fun raw(field: Preference): String = prefs.getString(field.key, "").orEmpty()

    fun display(field: Preference): String {
        val value = raw(field)
        return when {
            value.isEmpty() -> app.getString(R.string.memory_unset)
            field == Preference.STYLE ->
                app.getString(if (value == "brief") R.string.memory_short else R.string.memory_full)
            field == Preference.VOLUME -> app.getString(R.string.plan_percent, value.toInt())
            else -> value
        }
    }

    fun clear(field: Preference? = null) {
        val edit = prefs.edit()
        for (key in Preference.entries) if (field == null || key == field) edit.remove(key.key)
        if (field == null || field == Preference.APP) edit.remove("favorite_component")
        edit.apply()
    }

    suspend fun apply(request: MemoryRequest, active: () -> Boolean): Reply {
        fun chat(id: Int, vararg args: Any) = Reply.Chat(app.getString(id, *args))
        if (!active()) throw CancellationException()
        when (request) {
            MemoryRequest.Clear -> return chat(R.string.memory_clear_hint)
            MemoryRequest.Unsupported -> return chat(R.string.memory_unknown)
            MemoryRequest.ListSaved ->
                return Reply.Chat(
                    Preference.entries.joinToString("\n") {
                        app.getString(R.string.memory_row, app.getString(it.title), display(it))
                    }
                )
            is MemoryRequest.Forget -> {
                clear(request.field)
                return chat(R.string.memory_forgot, app.getString(request.field.title))
            }
            is MemoryRequest.Use -> {
                val value = raw(request.field)
                if (value.isEmpty())
                    return chat(R.string.memory_missing, app.getString(request.field.title))
                val command =
                    when (request.field) {
                        Preference.VOLUME -> Actions.local("set volume to $value%")
                        Preference.APP -> {
                            val cmd =
                                Actions.local("open $value") ?: return chat(R.string.memory_bad)
                            if (cmd.spec.capability != Capability.LAUNCH)
                                return chat(R.string.memory_bad)
                            withContext(Dispatchers.IO) { cmd.resolveApp(app) }
                            if (
                                cmd.targetApp.flattenToString() !=
                                    prefs.getString("favorite_component", null)
                            )
                                return chat(R.string.access_changed)
                            cmd
                        }
                        else -> null
                    } ?: return chat(R.string.memory_bad)
                return Reply.Control(command)
            }
            is MemoryRequest.Set -> {
                val field = request.field
                val value = request.value.trim()
                val edit = prefs.edit()
                val normalized =
                    when (field) {
                        Preference.CITY ->
                            value.takeIf {
                                AssistantRouter.validCity(it) &&
                                    !PrivateRequests.isPrivate(it) &&
                                    !it.contains(Regex("然后|接着|操作|打开|发送|提醒|调整|密码"))
                            }
                        Preference.APP -> {
                            if (!ScreenGoal.safeTarget(value) || value.length > 40)
                                return chat(R.string.memory_bad)
                            val command = Actions.local("open $value")
                            if (command?.spec?.capability != Capability.LAUNCH)
                                return chat(R.string.memory_bad)
                            val component =
                                withContext(Dispatchers.IO) { AppControl.resolve(app, value) }
                            edit.putString("favorite_component", component.flattenToString())
                            value
                        }
                        Preference.VOLUME ->
                            Actions.number(value.removePrefix("百分之").trimEnd('％', '%'))
                                ?.takeIf { it in 0..100 }
                                ?.toString()
                        Preference.STYLE ->
                            when (value.lowercase()) {
                                "简短",
                                "简洁",
                                "精简",
                                "精简播报",
                                "brief",
                                "short" -> "brief"
                                "详细",
                                "完整",
                                "完整播报",
                                "full" -> "full"
                                else -> null
                            }
                    } ?: return chat(R.string.memory_bad)
                if (!active()) throw CancellationException()
                edit.putString(field.key, normalized).apply()
                return chat(R.string.memory_saved, app.getString(field.title), display(field))
            }
        }
    }
}

@Composable
internal fun MemorySettings(close: () -> Unit, changed: () -> Unit) {
    val context = LocalContext.current as AssistantActivity
    val memory = remember { LocalPreferences(context) }
    var edit by remember { mutableStateOf<Preference?>(null) }
    var value by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var version by remember { mutableIntStateOf(0) }
    var reset by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }

    BackHandler { if (edit != null) edit = null else close() }
    fun refresh() {
        version++
        changed()
    }
    fun save(field: Preference, input: String) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                val result =
                    memory.apply(MemoryRequest.Set(field, input)) {
                        isActive &&
                            context.hasWindowFocus() &&
                            !context
                                .getSystemService(android.app.KeyguardManager::class.java)!!
                                .isDeviceLocked
                    } as Reply.Chat
                message = result.text
                if (message != context.getString(R.string.memory_bad)) {
                    edit = null
                    refresh()
                }
            } catch (e: AppError) {
                message = e.reason
            } finally {
                saving = false
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.memory_title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
            )
            TextButton(close) { Text(stringResource(R.string.memory_close)) }
        }
        Text(stringResource(R.string.memory_intro), style = MaterialTheme.typography.bodyMedium)
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        for (field in Preference.entries) {
            val saved = remember(version, field) { memory.raw(field) }
            val description = remember(version, field) { memory.display(field) }
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(field.title), style = MaterialTheme.typography.titleSmall)
                    if (edit == field) {
                        if (field == Preference.STYLE) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    value == "brief",
                                    { value = "brief" },
                                    { Text(stringResource(R.string.memory_short)) },
                                )
                                FilterChip(
                                    value == "full",
                                    { value = "full" },
                                    { Text(stringResource(R.string.memory_full)) },
                                )
                            }
                        } else
                            OutlinedTextField(
                                value,
                                { value = it.take(48) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text(stringResource(field.title)) },
                            )
                        Row {
                            TextButton({ edit = null }) {
                                Text(stringResource(R.string.assistant_cancel))
                            }
                            Button(
                                { save(field, value) },
                                enabled = !saving && value.isNotBlank(),
                            ) {
                                Text(stringResource(R.string.memory_save))
                            }
                        }
                    } else {
                        Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row {
                            TextButton(
                                {
                                    edit = field
                                    value = saved
                                    message = ""
                                },
                                enabled = !saving,
                            ) {
                                Text(stringResource(R.string.memory_edit))
                            }
                            if (saved.isNotEmpty())
                                TextButton(
                                    {
                                        memory.clear(field)
                                        message =
                                            context.getString(
                                                R.string.memory_forgot,
                                                context.getString(field.title),
                                            )
                                        refresh()
                                    },
                                    enabled = !saving,
                                ) {
                                    Text(stringResource(R.string.memory_forget))
                                }
                        }
                    }
                }
            }
        }
        OutlinedButton({ reset = true }, enabled = !saving) {
            Text(stringResource(R.string.memory_clear))
        }
    }
    if (reset)
        AlertDialog(
            onDismissRequest = { reset = false },
            title = { Text(stringResource(R.string.memory_clear)) },
            text = { Text(stringResource(R.string.memory_reset)) },
            confirmButton = {
                TextButton({
                    memory.clear()
                    edit = null
                    message = ""
                    reset = false
                    refresh()
                }) {
                    Text(stringResource(R.string.assistant_confirm))
                }
            },
            dismissButton = {
                TextButton({ reset = false }) { Text(stringResource(R.string.assistant_cancel)) }
            },
        )
}
