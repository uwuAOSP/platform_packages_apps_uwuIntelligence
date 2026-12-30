/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject

internal const val WECHAT = "com.tencent.mm"

internal data class Draft(val channel: String, val recipient: String, val body: String) {
    val wechat
        get() = channel == "微信"

    fun channelName(context: Context) = context.getString(channelLabel(wechat))

    val number
        get() = recipient.takeIf { Regex("[+]?[0-9]{3,18}").matches(it) }

    private fun target(context: Context): String {
        if (wechat) return WECHAT
        return Telephony.Sms.getDefaultSmsPackage(context)
            ?: throw AppError(context.getString(R.string.task_sms_default))
    }

    private fun intent(context: Context): Intent {
        val intent =
            if (wechat)
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)
            else
                Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number.orEmpty(), null))
                    .putExtra("sms_body", body)
        intent.setPackage(target(context))
        if (wechat) {
            val share =
                context.packageManager.queryIntentActivities(intent, 0).singleOrNull {
                    it.activityInfo.exported &&
                        it.activityInfo.packageName == WECHAT &&
                        it.activityInfo.name == "com.tencent.mm.ui.tools.ShareImgUI"
                } ?: throw AppError(context.getString(R.string.task_wechat_share_missing))
            intent.setClassName(WECHAT, share.activityInfo.name)
        }
        return intent
    }

    fun check(context: Context): String? {
        val pm = context.packageManager
        if (wechat && pm.getLaunchIntentForPackage(WECHAT) == null)
            return context.getString(R.string.task_wechat_missing)
        return if (intent(context).resolveActivity(pm) == null)
            context.getString(R.string.task_draft_unsupported, channelName(context))
        else null
    }

    // Only used to recognize a quoted draft. Delivery always requires explicit review.
    fun explicitSend(request: String): Boolean {
        if (!wechat || !validBody(body) || recipient.isBlank() || recipient == body) return false
        val who = Regex.escape(recipient)
        val what = Regex.escape(body)
        val prefix = """(?:请你|请|麻烦你|麻烦|帮我|替我|给我)*(?:通过|用|在)?微信(?:上|里)?"""
        val verb = """(?:发微信|发条消息|发送消息|发消息|发送|发一句|发一条消息|发|说|回复)"""
        val command =
            """(?:${prefix}(?:(?:给|向)$who$verb|(?:告诉|回复|发给)$who(?:说)?)|(?:请你|请|麻烦你|帮我|替我|给我)*(?:给|向)$who(?:发微信|发送微信|发条微信|发一条微信)(?:说|消息)?)"""
        return Regex("""$command[，,:： ]*(?:内容为|内容是)?[，,:： ]*$what[。！!]?""").matches(request.trim())
    }

    fun open(context: Context): String {
        require(validBody(body))
        val intent = intent(context)
        val service = AppTaskService.current
        if (wechat && service != null) {
            service.begin(AppTask.CONTACT, recipient) { context.startActivity(intent) }
            return context.getString(R.string.task_wechat_requested, recipient)
        }
        context.startActivity(intent)
        return context.getString(R.string.task_draft_opened, channelName(context))
    }

    companion object {
        private fun channelLabel(wechat: Boolean) =
            if (wechat) R.string.task_wechat else R.string.task_sms

        private val hidden = Regex("[\u202A-\u202E\u2066-\u2069\u200E\u200F]")

        fun validBody(text: String) =
            text.isNotBlank() &&
                text.length <= 2000 &&
                text.none { it.isISOControl() && it != '\n' } &&
                !hidden.containsMatchIn(text)

        fun parse(json: JSONObject): Reply {
            fun field(name: String) =
                if (json.isNull(name)) ""
                else (json.get(name) as? String ?: throw IllegalArgumentException(name)).trim()
            val channel =
                when (field("name").lowercase()) {
                    "微信",
                    "wechat" -> "微信"
                    "短信",
                    "sms" -> "短信"
                    "" -> return Reply.Chat(assistantText(R.string.task_message_channel))
                    else ->
                        return Reply.Chat(assistantText(R.string.task_message_channel_unsupported))
                }
            val to = field("recipient")
            val body = field("body")
            if (to.isBlank())
                return Reply.Chat(
                    assistantText(
                        R.string.task_message_recipient,
                        assistantText(channelLabel(channel == "微信")),
                    )
                )
            require(to.length <= 64 && to.none { it.isISOControl() } && !hidden.containsMatchIn(to))
            if (body.isBlank()) return Reply.Chat(assistantText(R.string.task_message_content, to))
            require(validBody(body))
            return Reply.ComposeMessage(Draft(channel, to, body))
        }
    }
}

// Only bind a confirmation to one unchanged, direct conversation in the current profile.
internal data class ReplyTarget(
    val key: String,
    val posted: Long,
    val sender: String,
    val inputKey: String,
    val action: PendingIntent,
)

internal object ReplyPolicy {
    fun direct(
        recipient: String,
        title: String?,
        group: Boolean,
        summary: Boolean,
        conversationTitle: String?,
        senders: List<Pair<String?, String?>>,
    ): Boolean =
        !group &&
            !summary &&
            conversationTitle == null &&
            title == recipient &&
            senders.isNotEmpty() &&
            senders.all { it.first == recipient && it.second == senders.first().second }

    fun <T> unique(items: List<T>, recipient: String, title: (T) -> String?): T? =
        items.singleOrNull { title(it) == recipient }

    fun <T> unchanged(current: T?, approved: T) {
        if (current == null || current != approved)
            throw AppError(assistantText(R.string.task_reply_stale))
    }
}

class WeChatReplies : NotificationListenerService() {
    override fun onListenerConnected() {
        connected = this
        scheduleDigest()
    }

    private val updates = android.os.Handler(android.os.Looper.getMainLooper())
    private val recount = Runnable {
        if (connected !== this || !reminders.enabled(ReminderOption.DIGEST)) return@Runnable
        val counts =
            runCatching {
                    InboxCount.count(
                        activeNotifications
                            .asSequence()
                            .filter {
                                it.user == Process.myUserHandle() &&
                                    it.packageName != packageName &&
                                    !it.isOngoing &&
                                    it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
                            }
                            .map { it.notification.category }
                    )
                }
                .getOrNull()
        reminders.digest(counts)
    }

    private fun scheduleDigest() {
        updates.removeCallbacks(recount)
        if (reminders.enabled(ReminderOption.DIGEST)) updates.postDelayed(recount, 650)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = scheduleDigest()

    override fun onNotificationRemoved(sbn: StatusBarNotification) = scheduleDigest()

    override fun onListenerDisconnected() {
        updates.removeCallbacks(recount)
        if (connected === this) {
            connected = null
            reminders.digest(null)
        }
    }

    override fun onDestroy() {
        updates.removeCallbacks(recount)
        if (connected === this) {
            connected = null
            reminders.digest(null)
        }
        super.onDestroy()
    }

    private fun target(sbn: StatusBarNotification, recipient: String): ReplyTarget? {
        val n = sbn.notification
        val messages =
            Notification.MessagingStyle.Message.getMessagesFromBundleArray(
                n.extras.getParcelableArray(
                    Notification.EXTRA_MESSAGES,
                    android.os.Parcelable::class.java,
                )
            )
        val sender = messages.lastOrNull()?.senderPerson ?: return null
        if (
            !ReplyPolicy.direct(
                recipient,
                n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, true),
                n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
                messages.mapNotNull { it.senderPerson }.map { it.name?.toString() to it.key },
            )
        )
            return null
        val action =
            n.actions?.singleOrNull {
                it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
            } ?: return null
        val input =
            action.remoteInputs?.singleOrNull()?.takeIf { it.allowFreeFormInput } ?: return null
        val pi = action.actionIntent ?: return null
        if (pi.creatorPackage != WECHAT || pi.creatorUid != sbn.uid || pi.isImmutable) return null
        return ReplyTarget(sbn.key, sbn.postTime, sender.key.orEmpty(), input.resultKey, pi)
    }

    companion object {
        @Volatile private var connected: WeChatReplies? = null

        internal fun refreshCounts() {
            connected?.scheduleDigest()
        }

        /** Correlate an ongoing countdown with its owner and the requested deadline. */
        internal fun timers(pkg: String): Map<String, Long>? {
            val listener = connected ?: return null
            return runCatching {
                    listener.activeNotifications
                        .filter { entry ->
                            val n = entry.notification
                            entry.user == Process.myUserHandle() &&
                                entry.packageName == pkg &&
                                entry.isOngoing &&
                                n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
                                n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
                        }
                        .associate { it.key to it.notification.`when` }
                }
                .getOrNull()
        }

        internal fun find(draft: Draft): ReplyTarget? {
            if (!draft.wechat) return null
            val listener = connected ?: return null
            return runCatching {
                    val candidates =
                        listener.activeNotifications.filter {
                            it.packageName == WECHAT && it.user == Process.myUserHandle()
                        }
                    val sbn =
                        ReplyPolicy.unique(candidates, draft.recipient) {
                            it.notification.extras
                                .getCharSequence(Notification.EXTRA_TITLE)
                                ?.toString()
                        } ?: return null
                    listener.target(sbn, draft.recipient)
                }
                .getOrNull()
        }

        internal fun send(context: Context, draft: Draft, expected: ReplyTarget): String {
            require(draft.wechat && Draft.validBody(draft.body))
            ReplyPolicy.unchanged(find(draft), expected)
            val input = RemoteInput.Builder(expected.inputKey).build()
            val data = Intent()
            RemoteInput.addResultsToIntent(
                arrayOf(input),
                data,
                Bundle().apply { putCharSequence(expected.inputKey, draft.body) },
            )
            RemoteInput.setResultsSource(data, RemoteInput.SOURCE_FREE_FORM_INPUT)
            expected.action.send(context, 0, data)
            return context.getString(R.string.task_wechat_reply_submitted)
        }
    }
}
