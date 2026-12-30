/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.assistant

import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.*

class AssistantActivity : ComponentActivity() {
    private val coordinator by lazy { ViewModelProvider(this)[TaskCoordinator::class.java] }
    private var checkpoint: TaskCoordinator.Checkpoint? = null
    private val speaker by lazy { SpokenReply(this) }
    private var autoSpeak by mutableStateOf(true)
    private var voiceFirst by mutableStateOf(true)
    private var listenOnOpen by mutableStateOf(false)
    private var closing by mutableStateOf(false)

    private val guard by lazy { getSystemService(KeyguardManager::class.java)!! }
    private var restricted by mutableStateOf(false)
    private var autoConfirm by mutableStateOf(true)
    private var generation = 0

    private fun locked() = guard.isKeyguardLocked || guard.isDeviceLocked

    private fun beginInvocation(source: Intent, caller: String?, fresh: Boolean) {
        val systemAssist =
            source.action == Intent.ACTION_ASSIST &&
                caller in setOf("android", "com.android.systemui")
        val wasRestricted = restricted
        restricted = locked()
        if (restricted || wasRestricted) {
            coordinator.clearCheckpoint()
            checkpoint = null
            conversationId++
            // Do not resurface the previous frame while Compose replaces a private conversation.
            window.decorView.visibility = android.view.View.INVISIBLE
            window.decorView.postOnAnimation {
                window.decorView.visibility = android.view.View.VISIBLE
            }
        }
        setShowWhenLocked(systemAssist && restricted)
        setTurnScreenOn(systemAssist && restricted)
        if (restricted || fresh) reminderPanel.close()
        if (!restricted && fresh && source.action == SHOW_REMINDERS)
            reminderPanel.open(direct = true)
        listenOnOpen = fresh && systemAssist && voiceFirst && !reminderPanel.visible
        generation++
    }

    private fun canExecute(ticket: Int) =
        ticket == generation &&
            !restricted &&
            !locked() &&
            !closing &&
            hasWindowFocus() &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    private fun unlock(after: () -> Unit) {
        if (!locked()) {
            restricted = false
            setShowWhenLocked(false)
            setTurnScreenOn(false)
            after()
            return
        }
        guard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    if (!isFinishing && !isDestroyed && !closing && !locked()) unlock(after)
                }
            },
        )
    }

    private var held by mutableStateOf(false)

    private var invocation by mutableIntStateOf(0)
    private var conversationId by mutableIntStateOf(0)
    private val options by lazy { getSharedPreferences("assistant_options", MODE_PRIVATE) }
    private var defaultCity by mutableStateOf("")
    private var sendSpeech by mutableStateOf(false)
    private var voiceFollowUp by mutableStateOf(false)
    private var interruptVoice by mutableStateOf(false)
    private val continuousVoice
        get() = voiceFollowUp && autoSpeak && sendSpeech

    private var showMemory by mutableStateOf(false)
    private val reminderPanel by lazy { ViewModelProvider(this)[ReminderPanel::class.java] }
    private val preferences by lazy { LocalPreferences(this) }
    private var rememberRecent by mutableStateOf(false)

    private fun rememberCity(city: String) {
        defaultCity = city
        options.edit().putString("weather_city", city).apply()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        speaker.stop()
        showMemory = false
        coordinator.pause()
        closing = false
        beginInvocation(intent, currentCaller.`package`, true)
        invocation++
    }

    override fun onResume() {
        super.onResume()
        held = getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }

    override fun onPause() {
        generation++
        coordinator.onBackground()
        speaker.stop()
        super.onPause()
    }

    override fun onStop() {
        if (
            restricted &&
                !isChangingConfigurations &&
                !isFinishing &&
                !getSystemService(android.os.PowerManager::class.java)!!.isInteractive
        ) {
            setShowWhenLocked(false)
            finish()
        }
        speaker.stop()
        super.onStop()
    }

    override fun onDestroy() {
        if (isChangingConfigurations) coordinator.pause() else coordinator.clearCheckpoint()
        speaker.release()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        defaultCity = options.getString("weather_city", "").orEmpty()
        sendSpeech = options.getBoolean("send_speech", true)
        voiceFollowUp = options.getBoolean("voice_follow_up", false)
        interruptVoice = options.getBoolean("interrupt_voice", false)
        rememberRecent = options.getBoolean("remember_recent", false)
        voiceFirst = options.getBoolean("voice_first", true)
        autoSpeak = options.getBoolean("auto_speak", true)
        autoConfirm = options.getBoolean("auto_confirm", true)
        beginInvocation(intent, launchedFromPackage, savedInstanceState == null)
        checkpoint = coordinator.checkpoint()?.takeIf { savedInstanceState != null && !restricted }
        enableEdgeToEdge()
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        val provider = Provider(this)
        setContent {
            val colors =
                if (isSystemInDarkTheme()) dynamicDarkColorScheme(this)
                else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = colors) {
                var settings by
                    remember(invocation) { mutableStateOf(reminderPanel.visible && !restricted) }
                val clock = wakeClock(invocation)
                val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                val density = LocalDensity.current
                val panelInsets = WindowInsets.safeDrawing.union(WindowInsets.ime)
                var closingBottomInset by remember(invocation) { mutableIntStateOf(0) }
                fun dismiss() {
                    if (closing) return
                    coordinator.clearCheckpoint()
                    checkpoint = null
                    // A bottom-aligned result must not follow the IME down during its fade.
                    closingBottomInset = panelInsets.getBottom(density)
                    closing = true
                    speaker.stop()
                    keyboard?.hide()
                }
                val exit = assistantExit(invocation, settings, closing, { dismiss() }, { finish() })
                BackHandler(settings) {
                    speaker.stop()
                    settings = false
                }
                Box(
                    Modifier.fillMaxSize()
                        .drawBehind {
                            drawRect(
                                Color.Black,
                                alpha =
                                    .16f * (clock.value / .6f).coerceIn(0f, 1f) * (1f - exit.value),
                            )
                        }
                        .wakeLight(clock) { exit.value }
                        .then(
                            if (settings) Modifier
                            else Modifier.swipeDismiss(exit, closing) { dismiss() }
                        )
                ) {
                    Box(
                        Modifier.fillMaxSize().clickable(
                            interactionSource = null,
                            indication = null,
                            onClickLabel = getString(R.string.assistant_dismiss),
                        ) {
                            dismiss()
                        }
                    )
                    Surface(
                        Modifier.align(Alignment.BottomCenter)
                            .windowInsetsPadding(
                                if (closing) {
                                    panelInsets
                                        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                                        .union(WindowInsets(bottom = closingBottomInset))
                                } else panelInsets
                            )
                            .padding(12.dp)
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                            .assistantFade(clock, exit),
                        shape = RoundedCornerShape(32.dp),
                        color = if (settings) colors.surfaceContainerHigh else Color.Transparent,
                        contentColor = colors.onSurface,
                    ) {
                        key(conversationId) {
                            Conversation(provider, settings && !restricted, { dismiss() }) { show ->
                                if (show && (restricted || locked())) unlock { settings = true }
                                else settings = show
                            }
                        }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Preferences(provider: Provider, done: () -> Unit) {
        if (reminderPanel.visible) {
            ReminderSettings(reminderPanel, done)
            return
        }
        if (showMemory) {
            MemorySettings({ showMemory = false }) {
                defaultCity = preferences.raw(Preference.CITY)
            }
            return
        }
        var url by remember { mutableStateOf(provider.url) }
        var model by remember { mutableStateOf(provider.model) }
        var token by remember { mutableStateOf("") }
        var saved by remember { mutableStateOf(provider.configured) }
        var notice by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                getString(R.string.assistant_settings_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ showMemory = true }, enabled = !saving) {
                    Text(getString(R.string.memory_title))
                }
                OutlinedButton({ reminderPanel.open() }, enabled = !saving) {
                    Text(getString(R.string.remind_title))
                }
            }
            Text(
                getString(R.string.assistant_provider_info),
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                url,
                { url = it },
                Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(getString(R.string.assistant_api_url)) },
                enabled = !saving,
            )
            OutlinedTextField(
                model,
                { model = it },
                Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(getString(R.string.assistant_model_id)) },
                enabled = !saving,
            )
            OutlinedTextField(
                token,
                { token = it },
                Modifier.fillMaxWidth(),
                singleLine = true,
                label = {
                    Text(
                        if (saved && url.trim().trimEnd('/') == provider.url)
                            getString(R.string.assistant_keep_key)
                        else getString(R.string.assistant_api_key)
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                enabled = !saving,
            )
            FlowRow {
                TextButton(
                    {
                        url = GO
                        model = MODEL
                        token = ""
                    },
                    enabled = !saving,
                ) {
                    Text(getString(R.string.assistant_reset_provider))
                }
                if (saved)
                    TextButton(
                        {
                            provider.clear()
                            RecentConversation.clear()
                            conversationId++
                            token = ""
                            saved = false
                            notice = getString(R.string.assistant_key_removed)
                        },
                        enabled = !saving,
                    ) {
                        Text(getString(R.string.assistant_remove_key))
                    }
            }
            HorizontalDivider()
            Text(
                getString(R.string.assistant_weather_voice),
                style = MaterialTheme.typography.titleMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(getString(R.string.plan_remember), Modifier.weight(1f))
                Switch(
                    rememberRecent,
                    {
                        rememberRecent = it
                        if (!it) RecentConversation.clear()
                        options.edit().putBoolean("remember_recent", it).apply()
                    },
                )
            }
            Text(getString(R.string.plan_memory_info), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(getString(R.string.assistant_voice_first), Modifier.weight(1f))
                Switch(
                    voiceFirst,
                    {
                        voiceFirst = it
                        options.edit().putBoolean("voice_first", it).apply()
                    },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(getString(R.string.assistant_auto_speak), Modifier.weight(1f))
                Switch(
                    autoSpeak,
                    {
                        autoSpeak = it
                        speaker.stop()
                        options.edit().putBoolean("auto_speak", it).apply()
                    },
                )
            }
            TextButton({
                if (speaker.speaking) speaker.stop()
                else speaker.speak(getString(R.string.assistant_voice_sample))
            }) {
                Text(
                    if (speaker.speaking) getString(R.string.assistant_stop_sample)
                    else getString(R.string.assistant_play_sample)
                )
            }
            if (speaker.error.isNotEmpty()) Text(speaker.error)
            if (defaultCity.isEmpty()) Text(getString(R.string.assistant_city_hint))
            else
                TextButton({ rememberCity("") }) {
                    Text(getString(R.string.assistant_clear_city, defaultCity))
                }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(getString(R.string.assistant_auto_send), Modifier.weight(1f))
                Switch(
                    sendSpeech,
                    {
                        sendSpeech = it
                        options.edit().putBoolean("send_speech", it).apply()
                    },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(getString(R.string.plan_follow_up), Modifier.weight(1f))
                Switch(
                    voiceFollowUp,
                    {
                        voiceFollowUp = it
                        options.edit().putBoolean("voice_follow_up", it).apply()
                    },
                    enabled = autoSpeak && sendSpeech,
                )
            }
            Text(
                getString(R.string.plan_follow_up_info),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(getString(R.string.speech_barge), Modifier.weight(1f))
                Switch(
                    interruptVoice,
                    {
                        interruptVoice = it
                        options.edit().putBoolean("interrupt_voice", it).apply()
                    },
                    enabled = continuousVoice,
                )
            }
            Text(getString(R.string.speech_barge_info), style = MaterialTheme.typography.bodySmall)
            Text(
                getString(R.string.assistant_voice_info),
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider()
            Text(
                getString(R.string.assistant_app_actions),
                style = MaterialTheme.typography.titleMedium,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(getString(R.string.assistant_auto_confirm), Modifier.weight(1f))
                Switch(
                    autoConfirm,
                    {
                        autoConfirm = it
                        options.edit().putBoolean("auto_confirm", it).apply()
                    },
                )
            }
            Text(
                getString(R.string.assistant_auto_confirm_info),
                style = MaterialTheme.typography.bodySmall,
            )
            AccessSettings()
            Text(
                getString(R.string.assistant_app_actions_info),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton({
                val service =
                    android.content.ComponentName(
                        this@AssistantActivity,
                        AppTaskService::class.java,
                    )
                runCatching {
                        startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS)
                                .putExtra(Intent.EXTRA_COMPONENT_NAME, service.flattenToString())
                        )
                    }
                    .onFailure { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }) {
                Text(
                    if (AppTaskService.current == null) getString(R.string.assistant_enable_actions)
                    else getString(R.string.assistant_manage_actions)
                )
            }
            Text(
                getString(R.string.assistant_notification_info),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton({
                val component =
                    android.content.ComponentName(this@AssistantActivity, WeChatReplies::class.java)
                runCatching {
                        startActivity(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                                .putExtra(
                                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                    component.flattenToString(),
                                )
                        )
                    }
                    .onFailure { notice = getString(R.string.assistant_notification_help) }
            }) {
                Text(getString(R.string.assistant_manage_notifications))
            }
            HorizontalDivider()
            Text(
                getString(R.string.assistant_activation),
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedButton({
                startActivity(Intent(this@AssistantActivity, WakePreviewActivity::class.java))
            }) {
                Text(getString(R.string.assistant_preview_light))
            }
            if (!held)
                OutlinedButton({
                    runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                        .onFailure { notice = getString(R.string.assistant_default_help) }
                }) {
                    Text(getString(R.string.assistant_set_default))
                }
            else Text(getString(R.string.assistant_already_default))
            Text(
                getString(R.string.assistant_power_help),
                style = MaterialTheme.typography.bodyMedium,
            )
            FilledTonalButton(
                {
                    notice =
                        if (
                            runCatching {
                                    Settings.Global.putInt(
                                        contentResolver,
                                        Settings.Global.KEY_CHORD_POWER_VOLUME_UP,
                                        2,
                                    ) &&
                                        Settings.Global.putInt(
                                            contentResolver,
                                            Settings.Global.POWER_BUTTON_LONG_PRESS,
                                            5,
                                        )
                                }
                                .getOrDefault(false)
                        )
                            getString(R.string.assistant_power_enabled)
                        else getString(R.string.assistant_power_gestures)
                },
                enabled = held,
            ) {
                Text(getString(R.string.assistant_enable_power))
            }
            if (provider.configured) GameControls(provider)
            if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.primary)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton({ done() }, enabled = !saving) {
                    Text(getString(R.string.assistant_cancel))
                }
                Button(
                    {
                        saving = true
                        val base = url.trim().trimEnd('/')
                        val name = model.trim()
                        val secret = token.trim()
                        scope.launch {
                            val changed =
                                base != provider.url ||
                                    name != provider.model ||
                                    secret.isNotEmpty()
                            val ok =
                                !changed ||
                                    withContext(Dispatchers.IO) {
                                        runCatching { provider.save(base, name, secret) }.isSuccess
                                    }
                            if (ok && changed) {
                                RecentConversation.clear()
                                conversationId++
                            }
                            saving = false
                            if (ok) done() else notice = getString(R.string.assistant_save_error)
                        }
                    },
                    enabled = !saving,
                ) {
                    Text(getString(R.string.assistant_save))
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Conversation(
        provider: Provider,
        inSettings: Boolean,
        dismiss: () -> Unit,
        settings: (Boolean) -> Unit,
    ) {
        var input by remember { mutableStateOf("") }
        var typing by remember(invocation) { mutableStateOf(!voiceFirst || input.isNotEmpty()) }
        var listening by remember(invocation) { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        var focusKeyboard by remember { mutableStateOf(false) }
        var answer by remember { mutableStateOf("") }
        var reports by remember { mutableStateOf(emptyList<String>()) }
        var comparison by remember { mutableStateOf<WeatherComparison?>(null) }
        var question by remember { mutableStateOf(checkpoint?.question.orEmpty()) }
        var retryAvailable by remember { mutableStateOf(false) }
        var reviewNext by remember { mutableStateOf(false) }
        var localPlan by remember { mutableStateOf(false) }
        var requestedByVoice by remember { mutableStateOf(false) }
        var memoryResult by remember { mutableStateOf(false) }
        var voiceError by remember(invocation) { mutableStateOf("") }
        var listenAgain by remember(invocation) { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var pending by remember {
            mutableStateOf<Reply?>(checkpoint?.let { Reply.Plan(it.progress.plan) })
        }
        val session = remember { checkpoint?.session ?: java.util.UUID.randomUUID().toString() }
        val history = remember { mutableStateListOf<Pair<String, String>>() }
        val publicTurns = remember { mutableListOf<Pair<String, String>>() }
        val resumable = remember(rememberRecent) { mutableListOf<Pair<String, String>>() }
        var weather by remember { mutableStateOf<Forecast?>(null) }
        var weatherQuestion by remember { mutableStateOf("") }
        var needsAdvice by remember { mutableStateOf(false) }
        var waiting by remember { mutableStateOf(false) }
        var showHistory by remember { mutableStateOf(false) }
        var job by remember { mutableStateOf<Job?>(null) }
        val scope = rememberCoroutineScope()
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        var cityResult by remember { mutableStateOf("") }
        var offers by remember { mutableStateOf(emptyList<Offer>()) }
        var offersAt by remember { mutableLongStateOf(0L) }
        fun freshOffers() = android.os.SystemClock.elapsedRealtime() - offersAt in 0L..300000L
        var tracks by remember { mutableStateOf(emptyList<Track>()) }
        var guest by remember { mutableStateOf<GuestMusic?>(null) }
        var tracking by remember { mutableStateOf<Deferred<ActionReceipt>?>(null) }
        fun recordOperation(initial: String, before: Deferred<ActionReceipt>?) {
            val entry = question to initial
            history.add(entry)
            if (history.size > 6) history.removeAt(0)
            val result = AppTaskService.current?.completion ?: return
            if (result === before) return
            tracking = result
            scope.launch {
                val actual = result.await().text
                val index = history.indexOfFirst { it === entry }
                if (index >= 0) history[index] = entry.first to actual
                if (!closing && tracking === result) {
                    tracking = null
                    answer = actual
                }
            }
        }
        LaunchedEffect(closing) {
            // Cancel in-flight requests immediately. Keep the current result layout
            // during the fade, including when the network closes before the window.
            if (closing) job?.cancel() else if (job?.isCompleted == true) busy = false
        }
        LaunchedEffect(invocation) {
            requestedByVoice = false
            if (pending is Reply.Plan || busy) listenOnOpen = false
            if (pending != null && pending !is Reply.Plan) {
                pending = null
                answer = getString(R.string.assistant_previous_cancelled)
            }
        }
        if (inSettings) {
            Preferences(provider) {
                speaker.stop()
                settings(false)
            }
            return
        }
        var stage by remember { mutableStateOf("") }
        var fallback by remember { mutableStateOf("") }
        fun record(q: String, a: String) {
            history.add(q to a)
            if (history.size > 6) history.removeAt(0)
        }
        fun recordConversation(q: String, a: String) {
            record(q, a)
            if (
                restricted ||
                    locked() ||
                    closing ||
                    PrivateRequests.isPrivate(q) ||
                    PrivateRequests.isPrivate(a)
            )
                return
            publicTurns.add(q to a)
            if (publicTurns.size > 6) publicTurns.removeAt(0)
            if (!rememberRecent) return
            resumable.add(q to a)
            if (resumable.size > 6) resumable.removeAt(0)
            RecentConversation.save(
                ConversationSnapshot(
                    ConversationHistory.recent(resumable),
                    weather,
                    if (weather != null) weatherQuestion else "",
                    weather != null && needsAdvice,
                    waiting,
                    android.os.SystemClock.elapsedRealtime(),
                    comparison,
                    reports,
                )
            )
        }
        fun searchGuest(search: GuestMusic) {
            busy = true
            stage = getString(R.string.assistant_searching_music)
            answer = ""
            val original = question
            job =
                scope.launch {
                    try {
                        val results = RequestCall.run { search.lookup(it) }
                        ensureActive()
                        if (closing) return@launch
                        tracks = results
                        val exact = results.count { search.exact(it) }
                        answer =
                            when {
                                results.isEmpty() -> getString(R.string.assistant_no_tracks)
                                search.play && exact == 0 ->
                                    getString(R.string.assistant_track_no_exact)
                                search.play && exact == 1 ->
                                    getString(R.string.assistant_track_exact)
                                search.play -> getString(R.string.assistant_track_multiple)
                                else -> getString(R.string.assistant_track_results, results.size)
                            }
                        record(
                            original,
                            if (results.isEmpty()) answer
                            else getString(R.string.assistant_track_history, results.size, answer),
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        answer =
                            (e as? AppError)?.reason ?: getString(R.string.assistant_track_error)
                        record(original, answer)
                    } finally {
                        if (!closing) busy = false
                    }
                }
        }
        fun executeControl(proposal: Reply.Control, ticket: Int) {
            if (pending !== proposal || !canExecute(ticket)) return
            val command = proposal.command
            pending = null
            val shopping = command.shopping
            if (shopping != null) {
                busy = true
                stage = getString(R.string.assistant_checking_prices)
                answer = ""
                val original = question
                job =
                    scope.launch {
                        try {
                            val matches = RequestCall.run { shopping.lookup(it) }
                            ensureActive()
                            if (closing) return@launch
                            if (!canExecute(ticket)) {
                                answer = getString(R.string.assistant_price_stopped)
                                return@launch
                            }
                            offers = matches.take(5)
                            offersAt = android.os.SystemClock.elapsedRealtime()
                            answer = shopping.summary(matches)
                            record(
                                original,
                                if (offers.isEmpty()) {
                                    answer
                                } else {
                                    getString(R.string.assistant_price_history, offers.size, answer)
                                },
                            )
                            if (autoSpeak) speaker.speak(answer, false)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            answer =
                                (e as? AppError)?.reason
                                    ?: getString(R.string.assistant_price_error)
                            record(original, answer)
                        } finally {
                            if (!closing) busy = false
                        }
                    }
                return
            }
            val search = guest
            if (search != null) {
                guest = null
                searchGuest(search)
                return
            }
            // A selected offer or track is a reviewed one-shot command.
            pending = Reply.Plan(TaskPlan.single(command))
            localPlan = false
        }
        // Recheck the originating turn and window when playback actually finishes.
        // A weather comparison finishes in TaskCard, after the original request has returned.
        fun canFollow(ticket: Int) =
            continuousVoice &&
                requestedByVoice &&
                !typing &&
                !busy &&
                input.isBlank() &&
                canExecute(ticket)

        fun listenAfterSpeech(ticket: Int, expected: Reply? = null) {
            if (pending === expected && canFollow(ticket)) listenAgain = true
        }

        var autoTicket by remember { mutableIntStateOf(-1) }
        fun editQuestion() {
            speaker.stop()
            coordinator.clearCheckpoint()
            checkpoint = null
            pending = null
            autoTicket = -1
            reviewNext = true
            input = question
            typing = true
            focusKeyboard = true
        }
        fun request(
            q: String,
            chooseCity: Boolean = false,
            fromVoice: Boolean = false,
            interrupted: Boolean = false,
        ) {
            if (closing || busy || q.isBlank()) return
            val needsReview = reviewNext || interrupted
            reviewNext = false
            speaker.stop()
            // A local answer may arrive within this frame. End the editor session first so
            // changing its IME action for task edits cannot reopen it over the approval buttons.
            focusKeyboard = false
            focusManager.clearFocus(force = true)
            keyboard?.hide()
            retryAvailable = false
            listenAgain = false
            voiceError = ""
            tracking = null
            requestedByVoice = fromVoice
            val plan = pending as? Reply.Plan
            if (plan != null && !restricted) {
                if (!canExecute(generation)) return
                val before = coordinator.progressFor(plan.task) ?: return
                val change = PlanEdit.parse(q, before)
                input = ""
                fallback = ""
                when (change) {
                    PlanEdit.End -> {
                        coordinator.pause()
                        val receipt = coordinator.progress.receipt()
                        coordinator.clearCheckpoint()
                        checkpoint = null
                        pending = null
                        answer =
                            if (receipt.isBlank()) getString(R.string.change_stopped)
                            else getString(R.string.plan_ended, receipt)
                        record(question, answer)
                    }
                    PlanEdit.Pause -> coordinator.pause()
                    PlanEdit.Resume -> {
                        val ticket = generation
                        if (
                            !needsReview &&
                                coordinator.mayResume(this@AssistantActivity, autoConfirm)
                        )
                            coordinator.run(
                                this@AssistantActivity,
                                provider,
                                { pending === plan && canExecute(ticket) },
                            )
                        else fallback = getString(R.string.change_review)
                    }
                    is PlanEdit.Change -> {
                        coordinator.pause()
                        val actual = coordinator.progress
                        if (actual.index == before.index && actual.results == before.results) {
                            coordinator.revise(change.progress)
                            fallback = getString(R.string.change_applied)
                        } else fallback = getString(R.string.change_locked)
                    }
                    is PlanEdit.Hint -> fallback = getString(change.id)
                }
                if (fromVoice && fallback.isNotBlank() && autoSpeak) {
                    val ticket = generation
                    speaker.speak(fallback) { listenAfterSpeech(ticket, plan) }
                }
                return
            }
            val message = pending as? Reply.ComposeMessage
            if (message != null && !restricted) {
                if (!canExecute(generation)) return
                input = ""
                val updated =
                    Regex(
                            """(?i)^(?:正文改为|正文改成|改成|改为|change(?: it)? to |replace with )(.{1,2000})$"""
                        )
                        .matchEntire(q.trim())
                        ?.groupValues
                        ?.get(1)
                        ?.trim()
                if (
                    q.trim().trimEnd('。', '！', '!').lowercase() in
                        setOf("取消", "算了", "不要发", "取消发送", "cancel", "stop")
                ) {
                    pending = null
                    fallback = ""
                    answer = getString(R.string.task_message_cancelled)
                    record(question, answer)
                } else if (updated != null && Draft.validBody(updated)) {
                    pending =
                        Reply.ComposeMessage(message.draft.copy(body = updated), reviewOnly = true)
                    fallback = getString(R.string.speech_draft_stop)
                } else fallback = getString(R.string.speech_draft_stop)
                return
            }
            val briefing = LocalBriefing.parse(q)
            if (!chooseCity && (briefing != null || ReminderDraft.applies(q))) {
                input = ""
                if (!canExecute(generation)) {
                    answer = getString(R.string.assistant_unlock_first)
                    return
                }
                val draft = ReminderDraft.parse(q, defaultCity, java.time.ZonedDateTime.now())
                reminderPanel.open(draft, direct = true, request = briefing)
                settings(true)
                return
            }
            val previousOffers = offers
            offers = emptyList()
            val previousTracks = tracks
            tracks = emptyList()
            guest = null
            question = q
            input = ""
            answer = ""
            reports = emptyList()
            fallback = ""
            showHistory = false
            cityResult = ""
            pending = null
            memoryResult = false
            val memory = MemoryRequest.parse(q)
            val previous = publicTurns.toList()
            val last = weather
            val selecting = waiting
            val city = if (restricted) "" else defaultCity
            val online = provider.configured
            val nextComparison =
                if (!restricted && !chooseCity) comparison?.forDate(q, online) else null
            val ticket = generation
            autoTicket = if (!needsReview && autoConfirm && !restricted && !locked()) ticket else -1
            busy = true
            stage =
                if (online) getString(R.string.assistant_understanding)
                else getString(R.string.assistant_processing)
            job =
                scope.launch {
                    var fetching = false
                    var canFollowUp = false
                    val activeRequest = coroutineContext.job
                    try {
                        var failed = false
                        var usedModel = false
                        val reply =
                            if (memory != null) {
                                if (!canExecute(ticket)) {
                                    answer = getString(R.string.assistant_unlock_first)
                                    return@launch
                                }
                                memoryResult = true
                                preferences
                                    .apply(memory) { canExecute(ticket) && activeRequest.isActive }
                                    .also { defaultCity = preferences.raw(Preference.CITY) }
                            } else if (nextComparison != null) Reply.Plan(nextComparison)
                            else if (chooseCity && last != null)
                                Reply.WeatherRequest(last.copy(city = ""), sameQuestion = true)
                            else
                                RequestCall.run { call ->
                                    AssistantRouter.route(
                                        q,
                                        last,
                                        selecting,
                                        city,
                                        if (online)
                                            ({
                                                usedModel = true
                                                provider.ask(
                                                    session,
                                                    previous,
                                                    q,
                                                    last,
                                                    selecting,
                                                    call,
                                                    retrying = {
                                                        scope.launch {
                                                            if (
                                                                !closing &&
                                                                    activeRequest.isActive &&
                                                                    job === activeRequest
                                                            )
                                                                stage =
                                                                    getString(
                                                                        R.string.assistant_retrying
                                                                    )
                                                        }
                                                    },
                                                ) { partial ->
                                                    scope.launch {
                                                        if (
                                                            !closing &&
                                                                activeRequest.isActive &&
                                                                job === activeRequest
                                                        ) {
                                                            stage =
                                                                getString(
                                                                    R.string.assistant_answering
                                                                )
                                                            answer = partial
                                                        }
                                                    }
                                                }
                                            })
                                        else null,
                                        { failed = true },
                                    )
                                }
                        if (closing) return@launch
                        if (ticket != generation) {
                            answer = getString(R.string.assistant_request_stopped)
                            return@launch
                        }
                        if (
                            (restricted || locked()) &&
                                reply !is Reply.Chat &&
                                reply !is Reply.WeatherRequest
                        ) {
                            pending = reply
                            answer = getString(R.string.assistant_unlock_command)
                            return@launch
                        }
                        if (failed) {
                            fallback = getString(R.string.assistant_local_fallback)
                            autoTicket = -1
                        }
                        localPlan = !usedModel && !failed
                        waiting = false
                        weather = null
                        comparison = null
                        when (reply) {
                            is Reply.Plan -> pending = reply
                            is Reply.GameRequest -> pending = reply
                            is Reply.OfferPick -> {
                                val offer = previousOffers.getOrNull(reply.index - 1)
                                if (offer == null || !freshOffers()) {
                                    answer = getString(R.string.assistant_product_invalid)
                                    record(q, answer)
                                } else pending = Reply.Control(offer.open())
                            }
                            is Reply.MusicPick -> {
                                val track = previousTracks.getOrNull(reply.index - 1)
                                if (track == null) {
                                    answer = getString(R.string.assistant_track_invalid)
                                    record(q, answer)
                                } else pending = Reply.Control(track.open())
                            }
                            is Reply.Control -> {
                                if (reply.command.appName != null) {
                                    stage = getString(R.string.assistant_checking_app)
                                    try {
                                        withContext(Dispatchers.IO) {
                                            reply.command.resolveApp(applicationContext)
                                        }
                                    } catch (e: AppError) {
                                        guest = reply.command.guestMusic ?: throw e
                                    }
                                }
                                pending =
                                    if (reply.command.shopping == null && guest == null)
                                        Reply.Plan(TaskPlan.single(reply.command))
                                    else reply
                            }
                            is Reply.ComposeMessage -> {
                                if (reply.reviewOnly) autoTicket = -1
                                pending = reply
                            }
                            is Reply.Chat -> {
                                canFollowUp = true
                                answer = reply.text
                                if (memory == null && !PrivateRequests.isPrivate(q))
                                    recordConversation(q, answer)
                            }
                            is Reply.WeatherRequest -> {
                                val forecast = reply.forecast
                                weather = forecast
                                if (!reply.sameQuestion) {
                                    weatherQuestion = q
                                    needsAdvice = reply.advice
                                }
                                if (forecast.city.isEmpty()) {
                                    canFollowUp = true
                                    waiting = true
                                    answer = getString(R.string.assistant_choose_city)
                                    recordConversation(q, answer)
                                    return@launch
                                }
                                fetching = true
                                stage =
                                    getString(R.string.assistant_checking_weather, forecast.city)
                                val report = RequestCall.run { Weather.query(forecast, it) }
                                val advice =
                                    if (needsAdvice && online) {
                                        answer = report
                                        stage = getString(R.string.assistant_weather_advice)
                                        try {
                                            RequestCall.run {
                                                provider.weatherAdvice(
                                                    session,
                                                    weatherQuestion,
                                                    report,
                                                    it,
                                                )
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            null
                                        }
                                    } else null
                                answer =
                                    if (advice.isNullOrBlank()) report else "$advice\n\n$report"
                                cityResult = forecast.city
                                canFollowUp = true
                                recordConversation(q, answer)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AppError) {
                        answer = e.reason
                        record(q, answer)
                    } catch (e: Weather.UnknownCity) {
                        waiting = true
                        answer = getString(R.string.assistant_unknown_city, weather?.city)
                        weather = weather?.copy(city = "")
                        record(q, answer)
                    } catch (e: Exception) {
                        retryAvailable = e !is AssistantRouter.MissingProvider
                        answer =
                            when {
                                fetching -> getString(R.string.assistant_weather_error)
                                e is AssistantRouter.MissingProvider ->
                                    getString(R.string.assistant_missing_key)
                                e is java.net.SocketTimeoutException ->
                                    if (answer.isBlank())
                                        getString(R.string.assistant_model_timeout)
                                    else getString(R.string.assistant_partial_timeout, answer)
                                e is ProviderError ->
                                    getString(R.string.assistant_provider_error, e.status)
                                e is IllegalArgumentException || e is org.json.JSONException ->
                                    getString(R.string.assistant_invalid_action)
                                else -> getString(R.string.assistant_request_error)
                            }
                        if (input.isBlank()) input = q
                    } finally {
                        if (!closing) busy = false
                        if (
                            isActive &&
                                autoSpeak &&
                                !closing &&
                                pending == null &&
                                answer.isNotBlank()
                        ) {
                            if (!memoryResult && !PrivateRequests.isPrivate(q))
                                speaker.speak(
                                    if (cityResult.isNotEmpty()) answer.substringBefore("\n\n")
                                    else answer,
                                    restricted,
                                ) {
                                    if (fromVoice && canFollowUp) listenAfterSpeech(ticket)
                                }
                        }
                    }
                }
        }
        val editingTask = !restricted && (pending is Reply.Plan || pending is Reply.ComposeMessage)
        val acceptsInput = !busy && (pending == null || editingTask)
        val currentPlan = (pending as? Reply.Plan)?.let { coordinator.progressFor(it.task) }
        LaunchedEffect(pending, busy, coordinator.preparing, currentPlan?.phase) {
            if (
                editingTask &&
                    canFollow(generation) &&
                    !coordinator.preparing &&
                    !coordinator.autostart &&
                    !coordinator.running &&
                    (pending !is Reply.Plan || currentPlan?.phase == TaskPhase.REVIEW) &&
                    !speaker.speaking
            )
                listenAgain = true
        }
        val nothing = question.isEmpty() && answer.isEmpty() && voiceError.isEmpty()
        // When a result is visible, let Back close the panel before the keyboard can
        // reflow it. Keep ordinary IME Back behavior while editing text or a draft.
        if (!nothing && input.isEmpty() && pending == null && WindowInsets.isImeVisible) {
            val close by rememberUpdatedState(dismiss)
            DisposableEffect(onBackInvokedDispatcher) {
                val callback = OnBackInvokedCallback { close() }
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    callback,
                )
                onDispose { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
            }
        }
        val overlay = RoundedCornerShape(30.dp)
        Column(Modifier.padding(5.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (
                !restricted && nothing && input.isEmpty() && !busy && !listening && pending == null
            ) {
                ReminderPreview {
                    if (canExecute(generation)) {
                        reminderPanel.open(direct = true)
                        settings(true)
                    }
                }
            }
            if (
                rememberRecent &&
                    !restricted &&
                    nothing &&
                    input.isEmpty() &&
                    !listening &&
                    !busy &&
                    pending == null &&
                    RecentConversation.available()
            ) {
                Surface(shape = overlay, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton({
                            if (!canExecute(generation)) return@TextButton
                            val recent = RecentConversation.restore() ?: return@TextButton
                            history.clear()
                            history.addAll(recent.turns)
                            resumable.clear()
                            resumable.addAll(recent.turns)
                            publicTurns.clear()
                            publicTurns.addAll(
                                recent.turns.filterNot { PrivateRequests.isPrivate(it.first) }
                            )
                            question = recent.turns.last().first
                            answer = recent.turns.last().second
                            weather = recent.weather
                            weatherQuestion = recent.weatherQuestion
                            needsAdvice = recent.needsAdvice
                            waiting = recent.waiting
                            comparison = recent.comparison
                            reports = recent.reports
                            // Restoring a conversation never authorizes a phone action.
                            reviewNext = true
                        }) {
                            Text(getString(R.string.plan_restore))
                        }
                        TextButton({ RecentConversation.clear() }) {
                            Text(getString(R.string.plan_forget))
                        }
                    }
                }
            }
            if ((!nothing || typing || busy || pending != null) && (!listening || editingTask)) {
                Column(
                    Modifier.weight(1f, fill = false)
                        .fillMaxWidth()
                        .clip(overlay)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (restricted) getString(R.string.assistant_locked_chat)
                                else getString(R.string.assistant_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            FlowRow(horizontalArrangement = Arrangement.End) {
                                if (!busy && question.isNotEmpty() && !editingTask)
                                    TextButton({
                                        speaker.stop()
                                        RecentConversation.clear()
                                        conversationId++
                                    }) {
                                        Text(getString(R.string.assistant_new_chat))
                                    }
                                TextButton(
                                    {
                                        speaker.stop()
                                        settings(true)
                                    },
                                    enabled = !busy && !editingTask,
                                ) {
                                    Text(getString(R.string.assistant_settings))
                                }
                                TextButton(dismiss) { Text(getString(R.string.assistant_close)) }
                            }
                        }
                        if (!busy && pending == null && history.size > 1) {
                            TextButton({ showHistory = !showHistory }) {
                                Text(
                                    if (showHistory) getString(R.string.assistant_hide_history)
                                    else getString(R.string.assistant_show_history)
                                )
                            }
                            if (showHistory)
                                SelectionContainer {
                                    Column(
                                        Modifier.heightIn(max = 160.dp)
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        history
                                            .dropLast(
                                                if (history.lastOrNull()?.first == question) 1
                                                else 0
                                            )
                                            .forEach { (q, a) ->
                                                Text(q, color = MaterialTheme.colorScheme.primary)
                                                Text(a, Modifier.padding(bottom = 10.dp))
                                            }
                                    }
                                }
                        }
                        if (waiting && !busy)
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                resources
                                    .getStringArray(R.array.assistant_suggested_cities)
                                    .forEach { city ->
                                        SuggestionChip({ request(city) }, { Text(city) })
                                    }
                            }
                        else if (weather != null && !busy && pending == null)
                            TextButton({
                                request(
                                    getString(R.string.assistant_change_city),
                                    chooseCity = true,
                                )
                            }) {
                                Text(getString(R.string.assistant_change_city))
                            }
                        if (fallback.isNotEmpty())
                            Text(fallback, style = MaterialTheme.typography.bodySmall)
                        if (voiceError.isNotEmpty())
                            Text(voiceError, color = MaterialTheme.colorScheme.error)
                        if (question.isNotEmpty())
                            Text(
                                question,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        if (busy) {
                            Text(stage, style = MaterialTheme.typography.bodyMedium)
                            if (answer.isNotEmpty()) {
                                val scroll = rememberScrollState()
                                LaunchedEffect(answer) { scroll.scrollTo(scroll.maxValue) }
                                Text(answer, Modifier.heightIn(max = 180.dp).verticalScroll(scroll))
                            }
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            TextButton({
                                job?.cancel()
                                retryAvailable = true
                                answer =
                                    if (answer.isBlank()) getString(R.string.assistant_stopped)
                                    else getString(R.string.assistant_partial_stopped, answer)
                                if (input.isBlank()) input = question
                            }) {
                                Text(getString(R.string.assistant_stop))
                            }
                        } else if (restricted && pending != null) {
                            Text(getString(R.string.assistant_unlock_first))
                            FlowRow {
                                TextButton({
                                    pending = null
                                    answer = getString(R.string.assistant_cancelled)
                                }) {
                                    Text(getString(R.string.assistant_cancel))
                                }
                                Button({
                                    val original = question
                                    unlock {
                                        pending = null
                                        request(original)
                                    }
                                }) {
                                    Text(getString(R.string.assistant_unlock))
                                }
                            }
                        } else if (pending is Reply.Plan) {
                            val proposal = pending as Reply.Plan
                            TaskCard(
                                task = proposal.task,
                                coordinator = coordinator,
                                provider = provider,
                                session = session,
                                question = question,
                                automatic = autoConfirm,
                                allowAuto = canExecute(autoTicket),
                                locallyParsed = localPlan,
                                closing = closing,
                                generation = { generation },
                                active = { pending === proposal && canExecute(it) },
                                edit = { if (pending === proposal) editQuestion() },
                            ) { progress ->
                                if (pending !== proposal || closing) return@TaskCard
                                coordinator.clearCheckpoint()
                                checkpoint = null
                                keyboard?.hide()
                                val done = progress.phase == TaskPhase.FINISHED
                                val draft = progress.results.lastOrNull()?.draft
                                autoTicket = -1
                                pending = draft?.let { Reply.ComposeMessage(it) }
                                val receipt = progress.receipt()
                                val conclusion = progress.conclusion
                                if (conclusion != null) reports = progress.observations()
                                answer =
                                    when {
                                        conclusion != null -> conclusion
                                        done -> receipt
                                        receipt.isBlank() -> getString(R.string.assistant_cancelled)
                                        else -> getString(R.string.plan_ended, receipt)
                                    }
                                val forecasts =
                                    progress.plan.steps
                                        .take(progress.index)
                                        .filterIsInstance<TaskStep.WeatherCheck>()
                                        .map { it.forecast }
                                comparison = WeatherComparison.from(progress, question)
                                if (forecasts.map { it.city }.distinct().size == 1) {
                                    weather = forecasts.last()
                                    cityResult = forecasts.last().city
                                    weatherQuestion = question
                                    needsAdvice = false
                                }
                                if (progress.onlyWeather) recordConversation(question, answer)
                                else record(question, answer)
                                if (
                                    done &&
                                        draft == null &&
                                        autoSpeak &&
                                        canExecute(generation) &&
                                        progress.onlyWeather
                                ) {
                                    val summary = progress.results.last().text
                                    val ticket = generation
                                    speaker.speak(conclusion ?: summary.substringBefore("\n")) {
                                        listenAfterSpeech(ticket)
                                    }
                                }
                            }
                        } else if (pending is Reply.GameRequest) {
                            val request = pending as Reply.GameRequest
                            val ticket = remember(request) { generation }
                            GameConsent(
                                provider,
                                request.mode,
                                {
                                    ticket == generation &&
                                        !restricted &&
                                        !locked() &&
                                        !closing &&
                                        pending === request
                                },
                            ) {
                                pending = null
                                answer = getString(R.string.assistant_game_cancelled)
                            }
                        } else if (pending is Reply.ComposeMessage) {
                            val proposal = pending as Reply.ComposeMessage
                            val before = remember(proposal) { AppTaskService.current?.completion }
                            MessageCard(
                                proposal.draft,
                                { canExecute(generation) && pending === proposal },
                            ) { result ->
                                pending = null
                                keyboard?.hide()
                                answer = result
                                recordOperation(result, before)
                            }
                        } else if (pending is Reply.Control) {
                            val command = (pending as Reply.Control).command
                            val search = guest
                            Text(
                                if (search == null) command.label
                                else getString(R.string.assistant_guest_query, search.keywords),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (search != null)
                                Text(
                                    getString(R.string.assistant_guest_info),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            FlowRow {
                                TextButton({
                                    pending = null
                                    answer = getString(R.string.assistant_cancelled)
                                    record(
                                        question,
                                        getString(
                                            R.string.assistant_action_cancelled,
                                            command.label,
                                        ),
                                    )
                                }) {
                                    Text(getString(R.string.assistant_cancel))
                                }
                                Button({
                                    executeControl(
                                        pending as? Reply.Control ?: return@Button,
                                        generation,
                                    )
                                }) {
                                    Text(
                                        if (search == null) getString(R.string.assistant_confirm)
                                        else getString(R.string.assistant_guest_search)
                                    )
                                }
                                TextButton({ editQuestion() }) {
                                    Text(getString(R.string.plan_edit))
                                }
                            }
                        } else if (answer.isNotEmpty()) {
                            key(answer) {
                                SelectionContainer {
                                    Text(
                                        answer,
                                        Modifier.heightIn(max = 260.dp)
                                            .verticalScroll(rememberScrollState()),
                                    )
                                }
                            }
                            if (memoryResult && !restricted) {
                                TextButton({
                                    speaker.stop()
                                    showMemory = true
                                    settings(true)
                                }) {
                                    Text(getString(R.string.memory_manage))
                                }
                            }
                            QuerySources(reports)
                            if (offers.isNotEmpty()) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .heightIn(max = 290.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    offers.forEachIndexed { index, offer ->
                                        ListItem(
                                            headlineContent = {
                                                Text(
                                                    getString(
                                                        R.string.assistant_numbered_title,
                                                        index + 1,
                                                        offer.title,
                                                    ),
                                                    maxLines = 2,
                                                )
                                            },
                                            supportingContent = {
                                                Text(
                                                    getString(
                                                        R.string.assistant_offer_details,
                                                        offer.price,
                                                    ),
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            },
                                            modifier =
                                                Modifier.clickable {
                                                    if (
                                                        closing ||
                                                            busy ||
                                                            pending != null ||
                                                            locked() ||
                                                            offers.getOrNull(index) !== offer
                                                    )
                                                        return@clickable
                                                    speaker.stop()
                                                    keyboard?.hide()
                                                    offers = emptyList()
                                                    if (!freshOffers()) {
                                                        answer =
                                                            getString(
                                                                R.string.assistant_offers_expired
                                                            )
                                                        return@clickable
                                                    }
                                                    autoTicket = if (autoConfirm) generation else -1
                                                    pending = Reply.Control(offer.open())
                                                    question =
                                                        getString(
                                                            R.string.assistant_open_offer,
                                                            index + 1,
                                                        )
                                                    answer = ""
                                                },
                                        )
                                    }
                                }
                            }
                            if (tracks.isNotEmpty()) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .heightIn(max = 284.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    tracks.forEachIndexed { index, track ->
                                        ListItem(
                                            headlineContent = {
                                                Text(
                                                    getString(
                                                        R.string.assistant_numbered_title,
                                                        index + 1,
                                                        track.title,
                                                    ),
                                                    maxLines = 2,
                                                )
                                            },
                                            supportingContent = {
                                                Text(track.caption, maxLines = 2)
                                            },
                                            modifier =
                                                Modifier.clickable {
                                                    if (
                                                        closing ||
                                                            busy ||
                                                            pending != null ||
                                                            tracks.getOrNull(index) !== track
                                                    )
                                                        return@clickable
                                                    speaker.stop()
                                                    keyboard?.hide()
                                                    guest = null
                                                    autoTicket = if (autoConfirm) generation else -1
                                                    pending = Reply.Control(track.open())
                                                    question =
                                                        getString(
                                                            R.string.assistant_open_track,
                                                            index + 1,
                                                        )
                                                    tracks = emptyList()
                                                    answer = ""
                                                },
                                        )
                                    }
                                }
                            }
                            if (!restricted && cityResult.isNotEmpty()) {
                                if (cityResult == defaultCity)
                                    TextButton({ rememberCity("") }) {
                                        Text(
                                            getString(R.string.assistant_remove_default, cityResult)
                                        )
                                    }
                                else
                                    TextButton({ rememberCity(cityResult) }) {
                                        Text(getString(R.string.assistant_set_city, cityResult))
                                    }
                            }
                            FlowRow {
                                if (retryAvailable && question.isNotEmpty())
                                    TextButton({
                                        reviewNext = true
                                        request(question)
                                    }) {
                                        Text(getString(R.string.plan_retry))
                                    }
                                if (question.isNotEmpty())
                                    TextButton({ editQuestion() }) {
                                        Text(getString(R.string.plan_edit))
                                    }
                                if (!restricted)
                                    TextButton({
                                        if (canExecute(generation)) {
                                            val clip =
                                                android.content.ClipData.newPlainText(
                                                    getString(R.string.assistant_title),
                                                    answer,
                                                )
                                            clip.description.extras =
                                                android.os.PersistableBundle().apply {
                                                    putBoolean(
                                                        android.content.ClipDescription
                                                            .EXTRA_IS_SENSITIVE,
                                                        true,
                                                    )
                                                }
                                            getSystemService(
                                                    android.content.ClipboardManager::class.java
                                                )!!
                                                .setPrimaryClip(clip)
                                        }
                                    }) {
                                        Text(getString(R.string.plan_copy))
                                    }
                                TextButton({
                                    if (speaker.speaking) speaker.stop()
                                    else speaker.speak(answer, restricted)
                                }) {
                                    Text(
                                        if (speaker.speaking)
                                            getString(R.string.assistant_stop_reading)
                                        else getString(R.string.assistant_read_aloud)
                                    )
                                }
                            }
                            if (speaker.error.isNotEmpty()) Text(speaker.error)
                        }
                    }
                    if (typing && acceptsInput) {
                        LaunchedEffect(focusKeyboard) {
                            if (focusKeyboard) {
                                focus.requestFocus()
                                keyboard?.show()
                                focusKeyboard = false
                            }
                        }
                        val landscape =
                            androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
                                android.content.res.Configuration.ORIENTATION_LANDSCAPE
                        val field: @Composable (Modifier) -> Unit = { modifier ->
                            OutlinedTextField(
                                input,
                                { input = it.take(4000) },
                                modifier.focusRequester(focus),
                                colors =
                                    OutlinedTextFieldDefaults.colors(
                                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                        focusedPlaceholderColor =
                                            MaterialTheme.colorScheme.onSurfaceVariant,
                                        unfocusedPlaceholderColor =
                                            MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                singleLine = landscape,
                                maxLines = if (landscape) 1 else 4,
                                shape = RoundedCornerShape(22.dp),
                                placeholder = {
                                    Text(
                                        if (pending is Reply.Plan) getString(R.string.change_prompt)
                                        else if (pending is Reply.ComposeMessage)
                                            getString(R.string.speech_draft_edit)
                                        else if (waiting)
                                            getString(R.string.assistant_city_placeholder)
                                        else getString(R.string.assistant_question_placeholder)
                                    )
                                },
                                keyboardOptions =
                                    KeyboardOptions(
                                        imeAction =
                                            if (editingTask)
                                                androidx.compose.ui.text.input.ImeAction.Done
                                            else androidx.compose.ui.text.input.ImeAction.Send
                                    ),
                                keyboardActions =
                                    androidx.compose.foundation.text.KeyboardActions(
                                        onSend = { request(input.trim()) },
                                        onDone = { request(input.trim()) },
                                    ),
                            )
                        }
                        if (!landscape) field(Modifier.fillMaxWidth())
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement =
                                if (landscape) Arrangement.spacedBy(8.dp)
                                else Arrangement.SpaceBetween,
                        ) {
                            TextButton({
                                keyboard?.hide()
                                speaker.stop()
                                typing = false
                                listenOnOpen = true
                            }) {
                                Text(getString(R.string.assistant_voice_input))
                            }
                            if (landscape) field(Modifier.weight(1f))
                            Button({ request(input.trim()) }, enabled = input.isNotBlank()) {
                                Text(
                                    getString(
                                        if (editingTask) R.string.change_apply_edit
                                        else R.string.assistant_send
                                    )
                                )
                            }
                        }
                    }
                }
            }
            if (!typing && acceptsInput) {
                VoiceSurface {
                    key(invocation) {
                        VoiceInput(
                            !closing,
                            listenOnOpen,
                            listenAgain && canFollow(generation),
                            {
                                listenOnOpen = false
                                listenAgain = false
                            },
                            {
                                typing = true
                                focusKeyboard = true
                            },
                            {
                                speaker.stop()
                                if (!editingTask) settings(true)
                            },
                            { if (!closing) listening = it },
                            {
                                speaker.stop()
                                voiceError = ""
                                if (autoSpeak) speaker.prepare()
                                if (editingTask && coordinator.running) coordinator.pause()
                            },
                            { words, followUp, interrupted ->
                                if (closing) return@VoiceInput
                                if (followUp) {
                                    if (
                                        !canExecute(generation) ||
                                            !editingTask && SpokenText.endsConversation(words)
                                    )
                                        return@VoiceInput
                                    if (interrupted && SpokenText.stopsPlayback(words))
                                        return@VoiceInput
                                }
                                if (sendSpeech && input.isBlank())
                                    request(words, fromVoice = true, interrupted = interrupted)
                                else {
                                    if (interrupted) reviewNext = true
                                    input = (input + words).take(4000)
                                    typing = true
                                    answer = ""
                                }
                            },
                            { voiceError = it },
                            playback =
                                if (interruptVoice && speaker.speaking && canFollow(generation))
                                    speaker.speakingText
                                else null,
                            settingsEnabled = !editingTask,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun VoiceSurface(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(30.dp),
        color = Color(0xff1b1b26),
        contentColor = Color.White,
        border =
            BorderStroke(
                1.dp,
                Brush.linearGradient(
                    listOf(Color(0x66c8edff), Color(0x22ffffff), Color(0x55ffcce8))
                ),
            ),
    ) {
        content()
    }
}
