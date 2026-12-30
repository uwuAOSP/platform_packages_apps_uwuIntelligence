/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.Toast
import androidx.compose.runtime.*
import kotlinx.coroutines.*

class AppTaskService : AccessibilityService() {
    companion object {
        internal var current by mutableStateOf<AppTaskService?>(null)
            private set
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val wm
        get() = getSystemService(WindowManager::class.java)!!

    private var job: Job? = null

    private val changes =
        kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var verified = false
    internal var completion: CompletableDeferred<ActionReceipt>? = null
        private set

    private var badge: Button? = null
    private var expectedPackage: String? = null
    private var pickerWindow = -1
    private var pickerSince = 0L
    private var loginPage = false
    private var lastActivity: String? = null

    override fun onServiceConnected() {
        watch(null)
        current = this
    }

    override fun onInterrupt() {
        stop()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (current === this) current = null
        stop()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        stop()
        scope.cancel()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (expectedPackage == null || event.packageName?.toString() != expectedPackage) return
        changes.trySend(Unit)
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val name = event.className?.toString().orEmpty()
        if (name.startsWith("$expectedPackage.")) lastActivity = name
        if (
            expectedPackage == WECHAT &&
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            if (name == "com.tencent.mm.ui.transmit.SelectConversationUI") {
                if (pickerWindow != event.windowId) pickerSince = SystemClock.elapsedRealtime()
                pickerWindow = event.windowId
            } else if (name.startsWith("com.tencent.mm.")) pickerWindow = -1
        }
        if (name.contains("Login", true) || name.endsWith(".WelcomeActivity")) loginPage = true
    }

    private fun watch(pkg: String?) {
        expectedPackage = pkg
        loginPage = false
        lastActivity = null
        if (serviceInfo != null)
            runCatching {
                val info = serviceInfo
                info.packageNames = arrayOf(pkg ?: packageName)
                info.eventTypes =
                    if (pkg == null) 0
                    else
                        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                            AccessibilityEvent.TYPE_VIEW_SCROLLED or
                            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
                            AccessibilityEvent.TYPE_VIEW_SELECTED
                serviceInfo = info
            }
    }

    internal suspend fun waitForScreen() {
        withTimeoutOrNull(180L) { changes.receive() }
    }

    internal fun usable(pkg: String) =
        current === this && unlocked() && !loginPage && expectedPackage == pkg

    internal fun isForeground(pkg: String) =
        current === this && unlocked() && foreground()?.packageName?.toString() == pkg

    internal fun stop() {
        val message = getString(R.string.task_stopped)
        completion?.complete(ActionReceipt(Outcome.CANCELLED, message))
        job?.cancel()
        job = null
        watch(null)
        pickerWindow = -1
        badge?.let { runCatching { wm.removeViewImmediate(it) } }
        badge = null
    }

    private fun unlocked() =
        getSystemService(PowerManager::class.java)!!.isInteractive &&
            getSystemService(KeyguardManager::class.java)!!.let {
                !it.isDeviceLocked && !it.isKeyguardLocked
            }

    internal fun begin(task: AppTask, query: String, artist: String = "", launch: () -> Unit) {
        if (current !== this || !unlocked()) throw AppError(getString(R.string.task_enable_actions))
        val flow = AppFlow(task, query, artist)
        val control = overlay(task.pkg)
        try {
            launch()
        } catch (e: Exception) {
            stop()
            throw e
        }
        val status = CompletableDeferred<ActionReceipt>()
        verified = false
        completion = status
        job =
            scope.launch {
                try {
                    val message = runFlow(flow)
                    status.complete(
                        ActionReceipt(
                            if (verified) Outcome.VERIFIED else Outcome.HANDOFF,
                            message,
                            task.pkg,
                        )
                    )
                    Toast.makeText(this@AppTaskService, message, Toast.LENGTH_LONG).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val message = (e as? AppError)?.reason ?: getString(R.string.task_page_changed)
                    status.complete(ActionReceipt(Outcome.HANDOFF, message, task.pkg))
                    Toast.makeText(this@AppTaskService, message, Toast.LENGTH_SHORT).show()
                } finally {
                    if (badge === control) stop()
                }
            }
    }

    private fun overlay(pkg: String): Button {
        if (current !== this || !unlocked()) throw AppError(getString(R.string.task_enable_actions))
        stop()
        val control =
            Button(this).apply {
                text = getString(R.string.screen_stop)
                filterTouchesWhenObscured = true
                setOnClickListener { stop() }
            }
        val params =
            WindowManager.LayoutParams(
                    -2,
                    -2,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_SECURE,
                    PixelFormat.TRANSLUCENT,
                )
                .apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        wm.addView(control, params)
        badge = control
        watch(pkg)
        return control
    }

    internal suspend fun observe(
        command: Command,
        previous: String?,
        permitted: () -> Boolean,
        launch: () -> Unit,
    ): ActionReceipt {
        val pkg = requireNotNull(command.packageName)
        val control = overlay(pkg)
        val status = CompletableDeferred<ActionReceipt>()
        completion = status
        try {
            launch()
            job =
                scope.launch {
                    val result =
                        try {
                            val goal = command.spec.screen
                            if (goal != null)
                                ScreenNavigator(this@AppTaskService, pkg, previous, permitted)
                                    .perform(goal, command.label)
                            else observeLaunch(command, pkg, previous, permitted)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ActionReceipt(
                                Outcome.HANDOFF,
                                (e as? AppError)?.reason ?: getString(R.string.task_page_changed),
                                pkg,
                            )
                        }
                    status.complete(result)
                }
            return status.await()
        } finally {
            if (badge === control) stop()
        }
    }

    private suspend fun observeLaunch(
        command: Command,
        pkg: String,
        previous: String?,
        permitted: () -> Boolean,
    ): ActionReceipt {
        val end = SystemClock.uptimeMillis() + 4500
        val spec = command.spec
        val expected =
            when (spec.intentAction) {
                android.provider.Settings.ACTION_DISPLAY_SETTINGS ->
                    setOf("显示", "显示和触控", "display", "display & touch")
                android.provider.Settings.ACTION_SOUND_SETTINGS ->
                    setOf("声音和振动", "sound & vibration", "声音", "sound")
                android.provider.Settings.ACTION_BLUETOOTH_SETTINGS -> setOf("蓝牙", "bluetooth")
                android.provider.Settings.ACTION_WIFI_SETTINGS ->
                    setOf("wlan", "wi-fi", "互联网", "internet")
                else -> emptySet()
            }
        var seen = false
        do {
            currentCoroutineContext().ensureActive()
            if (!usable(pkg) || !permitted()) break
            val root = foreground()
            val current = root?.packageName?.toString()
            if (root != null && current == pkg) {
                seen = true
                if (root.isPassword) break
                val found =
                    when {
                        spec.capability == Capability.LAUNCH -> true
                        spec.capability == Capability.SEARCH -> {
                            val text = spec.argument.orEmpty()
                            text.isNotEmpty() &&
                                root.findAccessibilityNodeInfosByText(text).any {
                                    it.packageName?.toString() == pkg &&
                                        it.isVisibleToUser &&
                                        !it.isPassword
                                }
                        }
                        spec.capability == Capability.SETTINGS &&
                            command.handlerClass != null &&
                            command.handlerClass == lastActivity -> true
                        spec.intentAction == android.provider.Settings.ACTION_SETTINGS ->
                            root
                                .findAccessibilityNodeInfosByViewId(
                                    "com.android.settings:id/homepage_container"
                                )
                                .any { it.isVisibleToUser }
                        expected.isEmpty() -> false
                        else ->
                            expected.any { title ->
                                root.findAccessibilityNodeInfosByText(title).any {
                                    it.isVisibleToUser &&
                                        it.packageName?.toString() == pkg &&
                                        (it.text ?: it.contentDescription)
                                            ?.toString()
                                            ?.trim()
                                            .equals(title, true) &&
                                        (it.isHeading ||
                                            it.viewIdResourceName?.contains("toolbar") == true ||
                                            it.parent?.className?.toString()?.contains("Toolbar") ==
                                                true)
                                }
                            }
                    }
                if (found)
                    return ActionReceipt(
                        Outcome.VERIFIED,
                        getString(R.string.exec_confirmed, command.label),
                        pkg,
                    )
            } else if (current != null && (seen || current != packageName && current != previous))
                break
            waitForScreen()
        } while (SystemClock.uptimeMillis() < end)
        return ActionReceipt(
            if (seen) Outcome.REQUESTED else Outcome.HANDOFF,
            getString(if (seen) R.string.exec_unverified else R.string.exec_changed, command.label),
            pkg,
        )
    }

    internal fun foreground() =
        windows
            .singleOrNull {
                it.isActive &&
                    it.isFocused &&
                    it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.displayId == Display.DEFAULT_DISPLAY
            }
            ?.root

    private suspend fun runFlow(flow: AppFlow): String {
        val start = SystemClock.elapsedRealtime()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val items = mutableListOf<UiItem>()
        val rows = mutableMapOf<AccessibilityNodeInfo, Int>()
        var nextCheck = 280L
        while (true) {
            delay(nextCheck)
            nextCheck = 280L
            if (!unlocked()) return getString(R.string.task_locked)
            if (loginPage) return getString(R.string.task_login_required)
            val root = foreground()
            val pkg = root?.packageName?.toString().orEmpty()
            nodes.clear()
            items.clear()
            rows.clear()
            var sensitive = false
            var count = 0
            // Carry the nearest eligible row down the tree instead of fetching up to
            // three parents for every label. Recheck the live chain before each tap.
            fun collect(
                node: AccessibilityNodeInfo,
                depth: Int,
                parentRow: AccessibilityNodeInfo? = null,
                rowDepth: Int = -1,
            ) {
                if (++count > 700 || depth > 45)
                    throw AppError(getString(R.string.task_page_too_complex))
                if (node.packageName?.toString() != flow.task.pkg) return
                if (node.isPassword) {
                    sensitive = true
                    return
                }
                val row =
                    when {
                        !node.isEnabled -> null
                        node.isClickable && node.isVisibleToUser -> node
                        depth - rowDepth < 4 -> parentRow
                        else -> null
                    }
                if (node.isVisibleToUser) {
                    val text = (node.text ?: node.contentDescription)?.toString().orEmpty().trim()
                    if (node.isEditable || text.isNotEmpty()) {
                        nodes.add(node)
                        items.add(
                            UiItem(
                                if (node.isShowingHintText) "" else text,
                                node.isEditable,
                                row != null,
                                node.isEditable &&
                                    (isSearchHint(node.hintText) ||
                                        isSearchHint(node.contentDescription) ||
                                        isSearchHint(node.viewIdResourceName)),
                                node.isEditable &&
                                    node.actionList.contains(
                                        AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER
                                    ),
                                if (row == null) 0 else rows.getOrPut(row) { rows.size + 1 },
                            )
                        )
                    }
                }
                val nearest = if (row === node) depth else rowDepth
                for (i in 0 until node.childCount) {
                    if (sensitive) break
                    node.getChild(i)?.let { collect(it, depth + 1, row, nearest) }
                }
            }
            if (root != null && pkg == flow.task.pkg) collect(root, 0)
            val now = SystemClock.elapsedRealtime() - start
            if (
                flow.canUsePicker() &&
                    items.isEmpty() &&
                    !sensitive &&
                    pkg == WECHAT &&
                    now in 1100L..10500L
            ) {
                val id = root!!.windowId
                if (
                    id >= 0 &&
                        pickerWindow == id &&
                        SystemClock.elapsedRealtime() - pickerSince >= 480
                ) {
                    badge?.text = getString(R.string.task_stop_wechat)
                    return withTimeoutOrNull(18000L - now) {
                        WeChatPicker(this@AppTaskService, id) {
                                unlocked() &&
                                    !loginPage &&
                                    expectedPackage == WECHAT &&
                                    pickerWindow == id &&
                                    foreground()?.let {
                                        it.windowId == id &&
                                            it.packageName?.toString() == WECHAT &&
                                            !it.isPassword
                                    } == true
                            }
                            .select(flow.query)
                    } ?: getString(R.string.task_picker_timeout)
                }
            }
            val step =
                flow.next(
                    pkg,
                    items,
                    now,
                    sensitive,
                    flow.task == AppTask.PLAY &&
                        !sensitive &&
                        pkg == flow.task.pkg &&
                        MusicControl.isPlaying(this, flow),
                )
            fun checked(index: Int): AccessibilityNodeInfo {
                val node = nodes[index]
                val original = items[index]
                if (
                    !unlocked() ||
                        loginPage ||
                        !node.refresh() ||
                        node.isPassword ||
                        !node.isEnabled ||
                        !node.isVisibleToUser ||
                        node.packageName?.toString() != flow.task.pkg ||
                        node.windowId != foreground()?.windowId ||
                        node.isEditable != original.editable ||
                        (if (node.isShowingHintText) ""
                        else (node.text ?: node.contentDescription)?.toString().orEmpty().trim()) !=
                            original.label
                )
                    throw AppError(getString(R.string.task_control_changed))
                return node
            }
            val ok =
                when (step) {
                    UiStep.Wait -> continue
                    is UiStep.End -> {
                        verified = step.verified
                        return step.reason
                    }
                    is UiStep.Tap -> {
                        val original = items[step.index]
                        val target =
                            clickable(checked(step.index))
                                ?: return getString(R.string.task_result_changed)
                        if (rows[target] != original.row)
                            return getString(R.string.task_result_moved)
                        if (flow.artist.isNotEmpty() && original.label.equals(flow.query, true)) {
                            val index = flow.artistIndex(items, original)
                            if (index < 0 || clickable(checked(index)) != target)
                                return getString(R.string.task_artist_unverified)
                        }
                        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    is UiStep.Enter ->
                        checked(step.index)
                            .performAction(
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                            )
                    is UiStep.Fill ->
                        checked(step.index)
                            .performAction(
                                AccessibilityNodeInfo.ACTION_SET_TEXT,
                                Bundle().apply {
                                    putCharSequence(
                                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                        flow.searchText,
                                    )
                                },
                            )
                }
            if (!ok) return getString(R.string.task_control_unavailable)
            nextCheck = APP_ACTION_SETTLE_MS
            badge?.text = getString(R.string.task_stop_check)
        }
    }

    private fun isSearchHint(value: CharSequence?): Boolean =
        value != null && (value.contains("搜索") || value.contains("search", ignoreCase = true))

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var target = node
        repeat(4) {
            if (
                target.packageName?.toString() != expectedPackage ||
                    target.isPassword ||
                    !target.isEnabled
            )
                return null
            if (target.isClickable && target.isVisibleToUser) return target
            target = target.parent ?: return null
        }
        return null
    }
}
