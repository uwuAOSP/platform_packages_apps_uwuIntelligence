/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.*
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/**
 * Configuration changes keep the draft in memory. No private text is put in a saved-state bundle.
 */
internal class ReminderPanel : ViewModel() {
    var visible by mutableStateOf(false)
    var direct by mutableStateOf(false)
    var editor by mutableStateOf<RuleEditor?>(null)
    var request by mutableStateOf<LocalBriefing?>(null)

    fun open(
        draft: ReminderDraft? = null,
        direct: Boolean = false,
        request: LocalBriefing? = null,
    ) {
        this.direct = direct
        this.request = request
        editor = draft?.let { RuleEditor(it) }
        visible = true
    }

    fun close() {
        visible = false
        request = null
        editor = null
    }
}

internal class RuleEditor(draft: ReminderDraft, val previous: ReminderRule? = null) {
    var type by mutableStateOf(draft.type)
    var note by mutableStateOf(draft.message)
    var time by mutableStateOf(if (draft.needsTime) "" else draft.time.toString())
    var daily by mutableStateOf(draft.daily)
    var tomorrow by mutableStateOf(draft.tomorrow)
    var date by mutableStateOf(draft.date)
    var needsDate by mutableStateOf(draft.needsDate)
    var city by mutableStateOf(draft.city)
    var limit by mutableStateOf(draft.threshold?.toString() ?: recommended(type))

    fun recommended(kind: RuleType) =
        when (kind) {
            RuleType.TIME -> ""
            RuleType.RAIN -> "60"
            RuleType.HEAT -> "35"
            RuleType.CHANGE -> "8"
        }

    fun make(now: ZonedDateTime): ReminderRule? =
        runCatching {
                val match =
                    requireNotNull(Regex("""([0-9]{1,2})[:：]([0-9]{2})""").matchEntire(time.trim()))
                require(!needsDate)
                val at = LocalTime.of(match.groupValues[1].toInt(), match.groupValues[2].toInt())
                ReminderRule.create(
                    type,
                    note,
                    city,
                    limit.toIntOrNull() ?: -1,
                    at,
                    daily,
                    now,
                    tomorrow,
                    date,
                )
            }
            .getOrNull()
}

@Composable
private fun activeCards(): List<AlertCard> {
    val store = LocalContext.current.reminders
    val revision by store.revision.collectAsState()
    var expired by remember { mutableIntStateOf(0) }
    val cards = remember(revision, expired) { store.cards() }
    val deadline = cards.minOfOrNull { it.expires }
    LaunchedEffect(deadline) {
        if (deadline != null) {
            delay((deadline - System.currentTimeMillis()).coerceAtLeast(1))
            expired++
        }
    }
    return cards
}

@Composable
internal fun ReminderPreview(open: () -> Unit) {
    val top = activeCards().firstOrNull() ?: return
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(top.kind.title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
            )
            TextButton(open) { Text(stringResource(R.string.remind_show)) }
        }
    }
}

@Composable
private fun ToggleRow(
    label: Int,
    checked: Boolean,
    hint: Int? = null,
    enabled: Boolean = true,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(checked, enabled, Role.Switch, onValueChange = change)
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
            if (hint != null)
                Text(
                    stringResource(hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        Switch(checked, null, enabled = enabled)
    }
}

@Composable
private fun Section(title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun ReminderSettings(panel: ReminderPanel, done: () -> Unit) {
    val context = LocalContext.current as ComponentActivity
    val store = context.reminders
    fun unlocked() = !context.getSystemService(KeyguardManager::class.java)!!.isDeviceLocked
    fun leave() {
        panel.close()
        if (panel.direct) done()
    }
    BackHandler { if (panel.editor != null) panel.editor = null else leave() }
    panel.editor?.let { form ->
        EditRule(form) { panel.editor = null }
        return
    }
    val version by store.revision.collectAsState()
    var resumed by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumed++
                ReminderEngine.refresh(context)
            }
        }
        context.lifecycle.addObserver(observer)
        onDispose { context.lifecycle.removeObserver(observer) }
    }
    val enabled =
        remember(version, resumed) { ReminderOption.entries.filter(store::enabled).toSet() }
    val rules = remember(version) { store.rules() }
    val cards =
        activeCards().filterNot {
            panel.request == LocalBriefing.INBOX && it.kind == CardKind.INBOX
        }
    var deleting by remember { mutableStateOf<ReminderRule?>(null) }
    var consent by remember { mutableStateOf<ReminderOption?>(null) }
    var denied by remember { mutableStateOf(false) }
    val calendar =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it && unlocked()) store.configure(ReminderOption.CALENDAR, true) else denied = true
        }
    val notifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it && unlocked() && store.canNotify()) store.configure(ReminderOption.ALERTS, true)
            else denied = true
        }
    val exact =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (unlocked() && store.exactAvailable()) store.configure(ReminderOption.EXACT, true)
            else denied = true
        }
    fun toggle(option: ReminderOption, value: Boolean) {
        if (!unlocked()) return
        denied = false
        when {
            !value -> store.configure(option, false)
            option == ReminderOption.EXACT && !store.exactAvailable() -> {
                val intent =
                    Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.fromParts("package", context.packageName, null),
                    )
                if (runCatching { exact.launch(intent) }.isFailure) denied = true
            }
            option == ReminderOption.ALERTS && !store.canNotify() ->
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            option == ReminderOption.CALENDAR && !store.canReadAgenda() ->
                calendar.launch(Manifest.permission.READ_CALENDAR)
            option == ReminderOption.DIGEST && !store.canSeeNotifications() -> consent = option
            option == ReminderOption.MEETING -> consent = option
            else -> store.configure(option, true)
        }
    }
    fun openSystem(intent: Intent) {
        if (runCatching { context.startActivity(intent) }.isFailure) denied = true
    }
    consent?.let { option ->
        val digest = option == ReminderOption.DIGEST
        AlertDialog(
            onDismissRequest = { consent = null },
            title = {
                Text(stringResource(if (digest) R.string.remind_inbox else R.string.remind_meeting))
            },
            text = {
                Text(
                    stringResource(
                        if (digest) R.string.remind_listener else R.string.remind_meeting_hint
                    )
                )
            },
            confirmButton = {
                TextButton({
                    consent = null
                    if (digest) {
                        val service = ComponentName(context, WeChatReplies::class.java)
                        openSystem(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                                .putExtra(
                                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                    service.flattenToString(),
                                )
                        )
                    } else if (
                        unlocked() &&
                            store.canReadAgenda() &&
                            store.enabled(ReminderOption.CALENDAR)
                    )
                        store.configure(ReminderOption.MEETING, true)
                }) {
                    Text(
                        stringResource(
                            if (digest) R.string.remind_open_settings
                            else R.string.assistant_confirm
                        )
                    )
                }
            },
            dismissButton = {
                TextButton({ consent = null }) { Text(stringResource(R.string.assistant_cancel)) }
            },
        )
    }
    deleting?.let { rule ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.remind_remove)) },
            text = { Text(rule.message.ifBlank { rule.city }) },
            confirmButton = {
                TextButton({
                    if (unlocked()) store.delete(rule)
                    deleting = null
                }) {
                    Text(stringResource(R.string.remind_delete))
                }
            },
            dismissButton = {
                TextButton({ deleting = null }) { Text(stringResource(R.string.assistant_cancel)) }
            },
        )
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.remind_title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
            )
            TextButton(::leave) { Text(stringResource(R.string.remind_done)) }
        }
        panel.request?.let { BriefingCard(it) }
        if (cards.isNotEmpty()) Section(R.string.remind_today)
        for (card in cards) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
                    Text(
                        stringResource(card.kind.title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(card.detail, style = MaterialTheme.typography.bodyMedium)
                    Row {
                        if (card.kind == CardKind.TASK)
                            TextButton({
                                panel.close()
                                done()
                            }) {
                                Text(stringResource(R.string.remind_go_task))
                            }
                        TextButton({ store.dismiss(card.id) }) {
                            Text(stringResource(R.string.remind_dismiss))
                        }
                    }
                }
            }
        }
        Button(
            {
                val time = LocalTime.now().plusMinutes(10).withSecond(0).withNano(0)
                panel.editor =
                    RuleEditor(
                        ReminderDraft(
                            time = time,
                            city = LocalPreferences(context).raw(Preference.CITY),
                        )
                    )
            },
            Modifier.fillMaxWidth(),
            enabled = rules.size < ReminderStore.MAX_RULES,
        ) {
            Text(stringResource(R.string.remind_new))
        }
        if (rules.isNotEmpty()) Section(R.string.remind_manage)
        for (rule in rules) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
                    Text(
                        if (rule.daily)
                            stringResource(R.string.remind_rule_daily, rule.time.toString())
                        else
                            stringResource(
                                R.string.remind_rule_once,
                                rule.date.toString(),
                                rule.time.toString(),
                            ),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (rule.type != RuleType.TIME) {
                        Text(stringResource(rule.type.title))
                        val unit = if (rule.type == RuleType.RAIN) "%" else "°C"
                        Text(
                            stringResource(
                                R.string.remind_rule_threshold,
                                rule.city,
                                "${rule.threshold}$unit",
                            )
                        )
                    }
                    if (rule.message.isNotEmpty()) Text(rule.message)
                    Row {
                        TextButton({
                            val today = LocalDate.now()
                            val tomorrow = rule.date.isEqual(today.plusDays(1))
                            panel.editor =
                                RuleEditor(
                                    ReminderDraft(
                                        rule.type,
                                        rule.message,
                                        rule.time,
                                        rule.daily,
                                        tomorrow,
                                        rule.city,
                                        rule.threshold,
                                        date = rule.date.takeUnless { tomorrow },
                                    ),
                                    rule,
                                )
                        }) {
                            Text(stringResource(R.string.remind_edit))
                        }
                        TextButton({ deleting = rule }) {
                            Text(stringResource(R.string.remind_delete))
                        }
                    }
                }
            }
        }
        Section(R.string.remind_sources)
        Text(stringResource(R.string.remind_private), style = MaterialTheme.typography.bodySmall)
        ToggleRow(R.string.remind_home, ReminderOption.HOME in enabled, R.string.remind_home_hint) {
            toggle(ReminderOption.HOME, it)
        }
        ToggleRow(
            R.string.remind_notifications,
            ReminderOption.ALERTS in enabled && store.canNotify(),
            R.string.remind_notifications_hint,
        ) {
            toggle(ReminderOption.ALERTS, it)
        }
        ToggleRow(
            R.string.remind_exact,
            ReminderOption.EXACT in enabled && store.exactAvailable(),
            R.string.remind_exact_hint,
        ) {
            toggle(ReminderOption.EXACT, it)
        }
        ToggleRow(
            R.string.remind_task,
            ReminderOption.TASKS in enabled,
            R.string.remind_tasks_hint,
        ) {
            toggle(ReminderOption.TASKS, it)
        }
        Section(R.string.remind_access)
        val agenda = ReminderOption.CALENDAR in enabled && store.canReadAgenda()
        ToggleRow(R.string.remind_agenda, agenda, R.string.remind_agenda_hint) {
            toggle(ReminderOption.CALENDAR, it)
        }
        if (agenda)
            ToggleRow(
                R.string.remind_meeting,
                ReminderOption.MEETING in enabled,
                R.string.remind_meeting_hint,
            ) {
                toggle(ReminderOption.MEETING, it)
            }
        ToggleRow(
            R.string.remind_inbox,
            ReminderOption.DIGEST in enabled && store.canSeeNotifications(),
            R.string.remind_inbox_hint,
        ) {
            toggle(ReminderOption.DIGEST, it)
        }
        if (denied) {
            Text(
                stringResource(R.string.remind_no_permission),
                color = MaterialTheme.colorScheme.error,
            )
            TextButton({
                openSystem(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    )
                )
            }) {
                Text(stringResource(R.string.remind_open_settings))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditRule(form: RuleEditor, done: () -> Unit) {
    val context = LocalContext.current
    val store = context.reminders
    var stale by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(ZonedDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS)
            now = ZonedDateTime.now()
        }
    }
    val rule = form.make(now)
    val weather = form.type != RuleType.TIME
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            stringResource(
                if (form.previous != null) R.string.remind_edit else R.string.remind_new
            ),
            style = MaterialTheme.typography.headlineSmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RuleType.entries.forEach { kind ->
                FilterChip(
                    form.type == kind,
                    {
                        if (kind != form.type) {
                            form.type = kind
                            form.limit = form.recommended(kind)
                        }
                    },
                    { Text(stringResource(kind.title)) },
                )
            }
        }
        OutlinedTextField(
            form.note,
            { form.note = it.take(100) },
            Modifier.fillMaxWidth(),
            label = {
                Text(
                    stringResource(if (weather) R.string.remind_optional else R.string.remind_note)
                )
            },
            singleLine = true,
        )
        if (weather) {
            OutlinedTextField(
                form.city,
                { form.city = it.take(36) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.remind_city)) },
                singleLine = true,
            )
            Text(
                stringResource(R.string.remind_no_location),
                style = MaterialTheme.typography.bodySmall,
            )
            val threshold =
                when (form.type) {
                    RuleType.RAIN -> R.string.remind_rain_label
                    RuleType.HEAT -> R.string.remind_high_label
                    else -> R.string.remind_change_label
                }
            OutlinedTextField(
                form.limit,
                { form.limit = it.take(3) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(threshold)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        OutlinedTextField(
            form.time,
            { form.time = it.take(5) },
            Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.remind_time_label)) },
        )
        ToggleRow(R.string.remind_daily, form.daily) { form.daily = it }
        RuleDate(form, now.toLocalDate())
        if (rule == null)
            Text(
                stringResource(
                    if (form.needsDate) R.string.remind_missing_date
                    else if (form.time.isBlank()) R.string.remind_missing_time
                    else if (
                        form.date != null &&
                            runCatching {
                                    !requireNotNull(form.date)
                                        .atTime(LocalTime.parse(form.time))
                                        .atZone(now.zone)
                                        .isAfter(now)
                                }
                                .getOrDefault(false)
                    )
                        R.string.remind_past_date
                    else R.string.remind_invalid
                ),
                color = MaterialTheme.colorScheme.error,
            )
        else
            Text(
                stringResource(
                    R.string.remind_schedule,
                    rule.date.toString(),
                    rule.time.toString(),
                ),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleMedium,
            )
        if (!store.enabled(ReminderOption.EXACT) || !store.exactAvailable())
            Text(stringResource(R.string.remind_late), style = MaterialTheme.typography.bodySmall)
        if (stale)
            Text(
                stringResource(R.string.remind_save_error, ReminderStore.MAX_RULES),
                color = MaterialTheme.colorScheme.error,
            )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                {
                    val current = form.make(ZonedDateTime.now())
                    if (
                        current == null ||
                            current.date != rule?.date ||
                            context
                                .getSystemService(KeyguardManager::class.java)!!
                                .isDeviceLocked ||
                            !store.save(current, form.previous)
                    ) {
                        stale = true
                        now = ZonedDateTime.now()
                    } else done()
                },
                enabled = rule != null,
            ) {
                Text(stringResource(R.string.remind_save))
            }
            TextButton(done) { Text(stringResource(R.string.assistant_cancel)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleDate(form: RuleEditor, today: LocalDate) {
    var open by remember(form) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (form.date == null && !form.needsDate) {
            Box(Modifier.weight(1f)) {
                ToggleRow(R.string.remind_tomorrow, form.tomorrow) { form.tomorrow = it }
            }
        } else {
            TextButton(
                {
                    form.date = null
                    form.needsDate = false
                    form.tomorrow = false
                },
                Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.remind_next_time))
            }
        }
        TextButton({ open = true }) {
            Text(form.date?.toString() ?: stringResource(R.string.remind_pick_date))
        }
    }
    if (!open) return
    // DatePicker represents calendar dates at UTC midnight, independent of the local time zone.
    val minimum = today.toEpochDay() * 86_400_000L
    val initial = form.date ?: if (form.tomorrow) today.plusDays(1) else today
    val picker =
        rememberDatePickerState(
            initialSelectedDateMillis = maxOf(initial, today).toEpochDay() * 86_400_000L,
            yearRange = today.year..maxOf(today.year + 100, initial.year),
            selectableDates =
                remember(minimum) {
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long) =
                            utcTimeMillis >= minimum
                    }
                },
        )
    val value = picker.selectedDateMillis
    DatePickerDialog(
        onDismissRequest = { open = false },
        confirmButton = {
            TextButton(
                {
                    if (value != null && value >= minimum) {
                        form.date = LocalDate.ofEpochDay(value / 86_400_000L)
                        form.tomorrow = false
                        form.needsDate = false
                        open = false
                    }
                },
                enabled = value != null && value >= minimum,
            ) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton({ open = false }) { Text(stringResource(R.string.assistant_cancel)) }
        },
    ) {
        DatePicker(state = picker)
    }
}
