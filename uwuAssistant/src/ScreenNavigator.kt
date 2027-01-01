/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * All nodes live for one observation. Never keep a node across a suspension or put it in history.
 */
internal class ScreenNavigator(
    private val service: AppTaskService,
    private val target: String,
    private val previous: String?,
    private val permitted: () -> Boolean,
) {
    private var entered = false
    private var actions = 0
    private var window = -1
    private val deadline = SystemClock.uptimeMillis() + 18_000L

    private fun fail(id: Int): Nothing = throw AppError(service.getString(id))

    private fun verified(text: String) = ActionReceipt(Outcome.VERIFIED, text, target)

    private fun done(label: String) = verified(service.getString(R.string.exec_confirmed, label))

    private fun guard() {
        if (!service.usable(target) || !permitted()) fail(R.string.exec_changed)
        if (SystemClock.uptimeMillis() > deadline) fail(R.string.screen_limit)
    }

    private fun root(): AccessibilityNodeInfo? {
        guard()
        val node = service.foreground() ?: return null
        val pkg = node.packageName?.toString()
        if (pkg != target) {
            if (!entered && (pkg == service.packageName || pkg == previous)) return null
            fail(R.string.task_left_app)
        }
        entered = true
        return node
    }

    private data class Control(
        val node: AccessibilityNodeInfo,
        val id: String,
        val label: String,
        val browserAddress: Boolean = false,
    ) {
        val key
            get() = id to label

        fun row(): AccessibilityNodeInfo? {
            var n = node
            repeat(4) {
                if (
                    !n.isVisibleToUser ||
                        !n.isEnabled ||
                        n.isPassword ||
                        n.isCheckable ||
                        n.packageName != node.packageName ||
                        n.windowId != node.windowId
                )
                    return null
                if (n.isClickable) return n
                n = n.parent ?: return null
            }
            return null
        }
    }

    private fun label(n: AccessibilityNodeInfo) =
        (n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription)
            ?.toString()
            ?.trim()
            .orEmpty()
            .take(320)

    private fun searchField(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEditable || !node.isVisibleToUser || !node.isEnabled || node.isPassword)
            return false
        val id = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
        val hint =
            "${node.hintText?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()} ${node.supplementalDescription?.toString().orEmpty()}"
        val role =
            if (target == "com.android.chrome")
                node.extras.getString("AccessibilityNodeInfo.chromeRole")
            else null
        return SearchEvidence.isSearchField(id, hint, role)
    }

    private fun frame(includeAddress: Boolean): List<Control>? {
        val root = root() ?: return null
        val result = mutableListOf<Control>()
        var visits = 0
        fun visit(n: AccessibilityNodeInfo, depth: Int, inPage: Boolean) {
            if (depth > 45 || ++visits > 800) fail(R.string.task_page_too_complex)
            if (n.packageName?.toString() != target) return
            if (n.isPassword) fail(R.string.screen_denied)
            // Chrome has its own editable omnibox and clickable toolbar. Only its document
            // subtree participates in a task. The address is read solely to check a WEB result.
            val page = inPage || n.className?.toString() == "android.webkit.WebView"
            val address =
                includeAddress && !page && n.viewIdResourceName == "com.android.chrome:id/url_bar"
            if (n.isVisibleToUser && (page || address)) {
                val id = n.viewIdResourceName?.substringAfterLast('/').orEmpty()
                val text = label(n)
                if (
                    ScreenGoal.sensitive.containsMatchIn(text) ||
                        (n.isEditable &&
                            ScreenGoal.sensitive.containsMatchIn(
                                "$id ${n.hintText} ${n.contentDescription} ${n.supplementalDescription}"
                            ))
                )
                    fail(R.string.screen_denied)
                if (n.isEditable || n.isScrollable || text.isNotEmpty() || id.isNotBlank())
                    result.add(Control(n, id, text, address))
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1, page) }
        }
        visit(root, 0, target != "com.android.chrome")
        window = root.windowId
        return result
    }

    private suspend fun <T : Any> await(
        timeout: Long = 3500,
        error: Int = R.string.screen_empty,
        includeAddress: Boolean = false,
        read: (List<Control>) -> T?,
    ): T {
        val end = minOf(deadline, SystemClock.uptimeMillis() + timeout)
        do {
            currentCoroutineContext().ensureActive()
            val result = frame(includeAddress)?.let(read)
            if (result != null) return result
            service.waitForScreen()
        } while (SystemClock.uptimeMillis() < end)
        fail(error)
    }

    private fun checked(item: Control): AccessibilityNodeInfo {
        guard()
        val node = item.node
        if (
            !node.refresh() ||
                node.isPassword ||
                !node.isVisibleToUser ||
                !node.isEnabled ||
                node.packageName?.toString() != target ||
                node.windowId != window ||
                root()?.windowId != window ||
                label(node) != item.label ||
                node.viewIdResourceName?.substringAfterLast('/').orEmpty() != item.id
        )
            fail(R.string.task_control_changed)
        if (++actions > 18) fail(R.string.screen_limit)
        return node
    }

    private fun tap(item: Control) {
        val row = item.row() ?: fail(R.string.task_control_unavailable)
        checked(item)
        if (
            !row.refresh() ||
                row != item.row() ||
                row.isCheckable ||
                row.isEditable ||
                !row.isVisibleToUser ||
                !row.isEnabled ||
                !row.isClickable ||
                ScreenGoal.forbidden.containsMatchIn(label(row)) ||
                !row.performAction(ACTION_CLICK)
        )
            fail(R.string.task_control_changed)
    }

    private fun List<Control>.one(): Control? {
        if (size > 1) fail(R.string.screen_ambiguous)
        return singleOrNull()
    }

    private fun normalize(value: String) =
        value
            .replace("−", "-")
            .replace("–", "-")
            .replace("*", "×")
            .replace("/", "÷")
            .replace(Regex("[,\\s\\u00a0\\u202f]"), "")

    private suspend fun calculate(goal: ScreenGoal): ActionReceipt {
        if (target != "com.google.android.calculator") fail(R.string.screen_denied)
        var prefix = ""
        // Preserve an unfinished expression, including one entered by the user during this task.
        for (digit in goal.value + "=") {
            val id =
                when (digit) {
                    '+' -> "op_add"
                    '-' -> "op_sub"
                    '×' -> "op_mul"
                    '÷' -> "op_div"
                    '=' -> "eq"
                    else -> "digit_$digit"
                }
            await(error = R.string.task_control_changed) { items ->
                val formula = items.firstOrNull { it.id == "formula" }
                val completed = items.any { it.id == "result_final" && it.label.isNotEmpty() }
                if (formula == null && !(prefix.isEmpty() && completed)) return@await null
                val expression =
                    if (formula?.node?.isShowingHintText == true) ""
                    else normalize(formula?.node?.text?.toString().orEmpty())
                if (prefix.isEmpty() && expression.isNotEmpty()) fail(R.string.screen_untouched)
                if (expression != prefix) return@await null
                val key = items.filter { it.id == id }.one() ?: return@await null
                tap(key)
                true
            }
            prefix += digit
        }
        val actual = await { items ->
            val answer = items.firstOrNull { it.id == "result_final" } ?: return@await null
            val text = normalize(answer.node.text?.toString().orEmpty())
            if (text.toBigDecimalOrNull()?.compareTo(goal.expected.toBigDecimal()) == 0) text
            else null
        }
        return verified(service.getString(R.string.screen_result, actual))
    }

    private fun List<Control>.matching(goal: ScreenGoal): Control? {
        val hits =
            filter { item ->
                    if (goal.kind == ScreenGoal.Kind.TIMER_TAB)
                        item.id == "tab_menu_timer" ||
                            item.label.lowercase() in setOf("计时器", "倒计时", "timer")
                    else item.label.equals(goal.value, true)
                }
                .filter { it.row() != null }
                .distinctBy { it.row() }
        return hits.one()
    }

    private fun List<Control>.scroll(direction: Int): Control? =
        filter {
                it.node.isScrollable && it.node.actionList.any { action -> action.id == direction }
            }
            .one()

    // Only an explicit find request may move past the current viewport. Wait for two
    // matching observations after each scroll and stop if a list wraps around.
    private suspend fun reveal(goal: ScreenGoal) {
        val visited = mutableSetOf<List<Pair<String, String>>>()
        var previousPage: List<Pair<String, String>>? = null
        repeat(5) { page ->
            var prior: List<Pair<String, String>>? = null
            val found =
                await(timeout = 2400, error = R.string.screen_not_found) { items ->
                    if (items.isEmpty()) return@await null
                    val keys = items.map { it.key }
                    if (keys == previousPage || keys != prior) {
                        prior = keys
                        return@await null
                    }
                    if (!visited.add(keys)) fail(R.string.screen_not_found)
                    if (items.matching(goal) != null) return@await true
                    if (items.any { it.label.equals(goal.value, true) })
                        fail(R.string.screen_denied)
                    if (page == 4) fail(R.string.screen_not_found)
                    val list =
                        items.scroll(ACTION_SCROLL_FORWARD) ?: fail(R.string.screen_not_found)
                    if (!checked(list).performAction(ACTION_SCROLL_FORWARD))
                        fail(R.string.task_control_unavailable)
                    previousPage = keys
                    false
                }
            if (found) return
        }
        fail(R.string.screen_not_found)
    }

    suspend fun perform(goal: ScreenGoal, label: String): ActionReceipt {
        if (
            target in
                setOf(
                    "android",
                    "com.android.systemui",
                    "com.android.settings",
                    "com.android.permissioncontroller",
                    "com.google.android.permissioncontroller",
                    "com.android.packageinstaller",
                    "com.google.android.packageinstaller",
                    "com.eg.android.AlipayGphone",
                    WECHAT,
                    service.packageName,
                )
        )
            fail(R.string.screen_denied)
        when (goal.kind) {
            ScreenGoal.Kind.CALCULATE -> return calculate(goal)
            ScreenGoal.Kind.WEB,
            ScreenGoal.Kind.READ -> {
                val web = goal.kind == ScreenGoal.Kind.WEB
                val text =
                    await(timeout = 12500L, includeAddress = web) { items ->
                        if (web) {
                            val address =
                                items.singleOrNull { it.browserAddress }?.label ?: return@await null
                            val fields =
                                items
                                    .filter { it.node.isEditable && !it.browserAddress }
                                    .map { it.label }
                            val headings =
                                items
                                    .filter { !it.node.isEditable && it.id.isEmpty() }
                                    .map { it.label }
                            if (!SearchEvidence.matches(address, goal.value, fields, headings))
                                return@await null
                        }
                        val rows =
                            items
                                .asSequence()
                                .filter {
                                    !it.node.isEditable &&
                                        !it.browserAddress &&
                                        it.id !in setOf("url_bar", "search_box_text") &&
                                        it.label.length in 6..300 &&
                                        !it.label.startsWith("http") &&
                                        it.label != goal.value &&
                                        (!web || it.id.isBlank()) &&
                                        !it.label.contains(Regex("(?<!\\d)\\d{6,}(?!\\d)"))
                                }
                                .map { it.label }
                                .distinct()
                                .take(6)
                                .toList()
                        if (rows.size < (if (web) 2 else 1)) null else rows.joinToString("\n")
                    }
                val appName =
                    runCatching {
                            service.packageManager.getApplicationLabel(
                                service.packageManager.getApplicationInfo(target, 0)
                            )
                        }
                        .getOrNull() ?: target
                return verified(
                    service.getString(R.string.screen_web_results, appName) + "\n" + text
                )
            }
            ScreenGoal.Kind.FILL -> {
                await { items ->
                    val field = items.filter { searchField(it.node) }.one() ?: return@await null
                    val n = checked(field)
                    if (!searchField(n)) fail(R.string.task_control_changed)
                    if (!n.text.isNullOrBlank() && !n.isShowingHintText)
                        fail(R.string.screen_untouched)
                    if (
                        !n.performAction(
                            ACTION_SET_TEXT,
                            Bundle().apply {
                                putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, goal.value)
                            },
                        )
                    )
                        fail(R.string.task_control_unavailable)
                    true
                }
                await { items ->
                    items
                        .singleOrNull {
                            searchField(it.node) &&
                                !it.node.isShowingHintText &&
                                it.label == goal.value
                        }
                        ?.key
                }
            }
            else -> {
                if (goal.kind == ScreenGoal.Kind.FIND) reveal(goal)
                val before = await { items ->
                    if (items.isEmpty()) return@await null
                    val keys = items.map { it.key }
                    when (goal.kind) {
                        ScreenGoal.Kind.TIMER_TAB,
                        ScreenGoal.Kind.FIND,
                        ScreenGoal.Kind.TAP -> {
                            if (
                                goal.kind == ScreenGoal.Kind.TIMER_TAB &&
                                    items.any { it.id == "tab_menu_timer" && it.node.isSelected }
                            )
                                return@await keys
                            val item = items.matching(goal) ?: return@await null
                            if (item.row()?.isSelected != true) {
                                if (
                                    goal.kind != ScreenGoal.Kind.TIMER_TAB &&
                                        (!ScreenGoal.safeTarget(item.label) ||
                                            items.any {
                                                it.row() == item.row() &&
                                                    (it.node.isCheckable ||
                                                        ScreenGoal.forbidden.containsMatchIn(
                                                            it.label
                                                        ))
                                            })
                                )
                                    fail(R.string.screen_denied)
                                tap(item)
                            }
                        }
                        ScreenGoal.Kind.BACK -> {
                            guard()
                            if (
                                root()?.windowId != window ||
                                    !service.performGlobalAction(
                                        AccessibilityService.GLOBAL_ACTION_BACK
                                    )
                            )
                                fail(R.string.task_control_unavailable)
                        }
                        else -> {
                            val scroll =
                                if (goal.kind == ScreenGoal.Kind.DOWN) ACTION_SCROLL_FORWARD
                                else ACTION_SCROLL_BACKWARD
                            val item = items.scroll(scroll) ?: return@await null
                            if (!checked(item).performAction(scroll))
                                fail(R.string.task_control_unavailable)
                        }
                    }
                    keys
                }
                await(error = R.string.screen_limit) { items ->
                    if (items.isEmpty()) return@await null
                    val tab = goal.kind == ScreenGoal.Kind.TIMER_TAB
                    val selected =
                        (tab ||
                            goal.kind == ScreenGoal.Kind.TAP ||
                            goal.kind == ScreenGoal.Kind.FIND) &&
                            items.matching(goal)?.row()?.isSelected == true
                    val timerContent = items.any { it.id == "tab_menu_timer" && it.node.isSelected }
                    if (selected || tab && timerContent || !tab && before != items.map { it.key })
                        true
                    else null
                }
            }
        }
        return done(label)
    }
}
