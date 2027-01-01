/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

// No follow-up interaction should be attempted until the target can update its UI.
internal const val APP_ACTION_SETTLE_MS = 600L

internal enum class AppTask(val pkg: String) {
    CONTACT(WECHAT),
    SEARCH(MusicControl.NETEASE),
    PLAY(MusicControl.NETEASE),
}

internal data class UiItem(
    val label: String,
    val editable: Boolean,
    val clickable: Boolean,
    val searchField: Boolean = false,
    val canEnter: Boolean = false,
    // Nodes sharing the nearest clickable row have the same nonzero ID within a frame.
    val row: Int = 0,
)

internal sealed interface UiStep {
    data object Wait : UiStep

    data class Tap(val index: Int) : UiStep

    data class Fill(val index: Int) : UiStep

    data class Enter(val index: Int) : UiStep

    data class End(val reason: String, val verified: Boolean = false) : UiStep
}

internal class AppFlow(val task: AppTask, val query: String, val artist: String = "") {
    val searchText = if (artist.isEmpty()) query else "$artist $query"

    fun matchesTrack(title: String?, performer: String?): Boolean =
        task == AppTask.PLAY &&
            title?.trim().equals(query, ignoreCase = true) &&
            (artist.isEmpty() || performer?.trim().equals(artist, ignoreCase = true))

    fun artistIndex(items: List<UiItem>, item: UiItem): Int {
        if (item.row == 0 || artist.isEmpty()) return -1
        return items.indexOfFirst {
            it !== item &&
                !it.editable &&
                it.row == item.row &&
                it.label.substringBefore(" - ").trim().equals(artist, ignoreCase = true)
        }
    }

    private fun matchesRow(items: List<UiItem>, item: UiItem): Boolean {
        return artist.isEmpty() || artistIndex(items, item) >= 0
    }

    private val contact = task == AppTask.CONTACT
    private var opened = false
    private var filled = false
    private var submitted = false
    private var selected = false
    private var arrived = false
    private var missingSince: Long? = null
    private var emptySince: Long? = null
    private var lastAction = -1000L
    private var candidateSince = 0L
    private var candidate: List<UiItem>? = null

    // These labels belong to the target apps, whose language may differ from ours.
    private companion object {
        val searchLabels = setOf("搜索", "搜索联系人", "Search", "搜索音乐", "搜索歌曲")
        val blocked =
            setOf(
                "发送",
                "Send",
                "确认",
                "支付",
                "付款",
                "登录",
                "注册",
                "取消",
                "删除",
                "确定",
                "完成",
                "分享",
                "转发",
                "同意",
                "下一步",
                "搜索",
                "返回",
                "关闭",
                "Confirm",
                "Pay",
                "Log in",
                "Sign up",
                "Cancel",
                "Delete",
                "OK",
                "Done",
                "Share",
                "Forward",
                "Agree",
                "Next",
                "Search",
                "Back",
                "Close",
            )
        val signInLabels =
            setOf(
                "登录微信",
                "同意并登录",
                "手机号登录",
                "验证码登录",
                "扫码登录",
                "请先登录",
                "登录/注册",
                "登录或注册",
                "Log in to WeChat",
                "Log In",
                "Sign In",
                "Sign in",
                "Log in",
            )
        val sensitiveLabels =
            setOf(
                "确认支付",
                "输入支付密码",
                "立即付款",
                "开通会员",
                "确认购买",
                "确认订单",
                "请输入验证码",
                "Confirm payment",
                "Enter payment password",
                "Pay now",
                "Confirm purchase",
                "Confirm order",
                "Enter verification code",
            )
        val sendLabels = setOf("发送", "Send")
        val pickerLabels =
            setOf(
                "选择",
                "选择一个聊天",
                "选择聊天",
                "选择联系人",
                "发送给",
                "发送给朋友",
                "Select a Chat",
                "Select Contacts",
            )
        val noResults =
            setOf(
                "无搜索结果",
                "暂无搜索结果",
                "未找到相关联系人",
                "没有找到相关结果",
                "无结果",
                "No results",
                "No results found",
            )
        val ambiguousContacts =
            setOf("群聊", "群聊成员", "公众号", "Group Chats", "更多联系人", "Official Accounts", "More Contacts")
        val musicResults = setOf("综合", "单曲", "歌曲", "专辑", "歌手", "Songs", "Albums", "Artists")
        val pickerName = Regex("[一-鿿A-Za-z0-9]{2,16}")
    }

    init {
        require(
            query.isNotBlank() &&
                searchText.length <= (if (contact) 64 else 120) &&
                (artist.isEmpty() ||
                    task == AppTask.PLAY &&
                        artist.isNotBlank() &&
                        artist.length <= 64 &&
                        artist.none { it.isISOControl() }) &&
                query.none { it.isISOControl() }
        )
    }

    private val blockedQuery = blocked.any { it.equals(query, true) }
    private val pickerEligible = contact && !blockedQuery && pickerName.matches(query)

    fun canUsePicker() = pickerEligible && !opened && !filled && !selected

    fun next(
        pkg: String,
        items: List<UiItem>,
        elapsed: Long,
        sensitive: Boolean,
        playing: Boolean,
    ): UiStep {
        if (elapsed >= 18000) return UiStep.End(assistantText(R.string.task_page_timeout))
        if (pkg.isEmpty()) {
            // A window can disappear briefly during the target app's activity transition.
            candidate = null
            val since = missingSince ?: elapsed.also { missingSince = it }
            return if (elapsed - since < 3500) UiStep.Wait
            else UiStep.End(assistantText(R.string.task_page_unverified))
        }
        missingSince = null
        if (pkg != task.pkg)
            return if (!arrived && elapsed < 3500 && pkg == "org.uwuaosp.assistant") UiStep.Wait
            else UiStep.End(assistantText(R.string.task_left_app))
        arrived = true
        if (contact && items.isEmpty() && !sensitive) {
            candidate = null
            val since = emptySince ?: elapsed.also { emptySince = it }
            return if (elapsed - since < 10500) UiStep.Wait
            else UiStep.End(assistantText(R.string.task_wechat_no_controls))
        }
        emptySince = null
        if (
            sensitive ||
                items.any { it.label in signInLabels } ||
                items.any { it.label == "登录" } && items.any { it.label == "注册" }
        )
            return UiStep.End(assistantText(R.string.task_sign_in))
        if (items.any { it.label in sensitiveLabels })
            return UiStep.End(assistantText(R.string.task_manual_required))
        if (task == AppTask.PLAY && playing)
            return UiStep.End(assistantText(R.string.task_music_playing), verified = true)
        if (elapsed - lastAction < APP_ACTION_SETTLE_MS) return UiStep.Wait
        if (selected) {
            if (
                contact &&
                    items.any { it.label in sendLabels } &&
                    items.any { !it.editable && it.label == query }
            )
                return UiStep.End(assistantText(R.string.task_contact_found))
            return if (elapsed - lastAction >= 4000)
                UiStep.End(
                    if (contact) assistantText(R.string.task_wechat_review)
                    else assistantText(R.string.task_play_unverified)
                )
            else UiStep.Wait
        }
        if (contact && !opened && !filled && items.none { it.label in pickerLabels })
            return UiStep.Wait
        val field = items.indices.singleOrNull { items[it].editable }
        if (!filled) {
            if (field != null && items[field].searchField) {
                if (contact && items[field].label.isNotEmpty())
                    return UiStep.End(assistantText(R.string.task_search_not_empty))
                filled = true
                lastAction = elapsed
                return UiStep.Fill(field)
            }
            if (!opened && items.none { it.editable }) {
                val index =
                    items.indices.singleOrNull {
                        items[it].clickable && items[it].label in searchLabels
                    }
                if (index != null) {
                    opened = true
                    lastAction = elapsed
                    return UiStep.Tap(index)
                }
            }
            return UiStep.Wait
        }
        if (field == null || items[field].label != searchText) {
            candidate = null
            return if (field != null && items[field].label.isNotBlank())
                UiStep.End(assistantText(R.string.task_search_changed))
            else UiStep.Wait
        }
        if (contact && items.any { it.label in sendLabels })
            return UiStep.End(assistantText(R.string.task_wechat_check))
        if (!contact && !submitted) {
            val search =
                items.indices.singleOrNull {
                    items[it].clickable &&
                        !items[it].editable &&
                        (items[it].label == "搜索" || items[it].label == "Search")
                }
            val step =
                when {
                    items[field].canEnter -> UiStep.Enter(field)
                    search != null -> UiStep.Tap(search)
                    else -> return UiStep.Wait
                }
            submitted = true
            lastAction = elapsed
            return step
        }
        if (items.any { it.label in noResults })
            return UiStep.End(assistantText(R.string.task_result_missing))
        if (contact && items.any { it.label in ambiguousContacts })
            return UiStep.End(assistantText(R.string.task_multiple_contacts))
        if (!contact) {
            val results = items.any { it.label in musicResults }
            if (!results) return UiStep.Wait
            if (task == AppTask.SEARCH)
                return UiStep.End(assistantText(R.string.task_music_results), verified = true)
        }
        val matches =
            items.indices.filter {
                val item = items[it]
                !item.editable &&
                    item.label.equals(query, ignoreCase = !contact) &&
                    matchesRow(items, item)
            }
        if (matches.size > 1) return UiStep.End(assistantText(R.string.task_ambiguous_results))
        val index = matches.singleOrNull()
        if (blockedQuery || index == null || !items[index].clickable) {
            candidate = null
            return if (elapsed - lastAction > 4200)
                UiStep.End(assistantText(R.string.task_no_unique_match))
            else UiStep.Wait
        }
        // Debounce changing results. The executor resolves the target again from this frame.
        if (candidate != items) {
            candidate = items.toList()
            candidateSince = elapsed
            return UiStep.Wait
        }
        if (elapsed - candidateSince < 650) return UiStep.Wait
        selected = true
        lastAction = elapsed
        return UiStep.Tap(index)
    }
}
