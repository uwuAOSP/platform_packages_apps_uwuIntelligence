/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MessageCard(draft: Draft, active: () -> Boolean, finish: (String) -> Unit) {
    val context = LocalContext.current
    var body by remember(draft) { mutableStateOf(draft.body) }
    var ready by remember(draft) { mutableStateOf(false) }
    var issue by remember(draft) { mutableStateOf<String?>(null) }
    var target by remember(draft) { mutableStateOf<ReplyTarget?>(null) }
    var submitted by remember(draft) { mutableStateOf(false) }
    val valid = Draft.validBody(body)
    LaunchedEffect(draft) {
        val (problem, reply) =
            withContext(Dispatchers.IO) {
                val error =
                    try {
                        draft.check(context)
                    } catch (e: AppError) {
                        e.reason
                    } catch (_: Exception) {
                        context.getString(R.string.task_message_check_error)
                    }
                error to WeChatReplies.find(draft)
            }
        issue = problem
        target = reply
        ready = true
    }
    fun submit(block: (Draft) -> String) {
        if (!active() || !valid || submitted) return
        submitted = true
        val result =
            try {
                if (context.getSystemService(KeyguardManager::class.java)!!.isDeviceLocked)
                    context.getString(R.string.task_unlock_retry)
                else block(draft.copy(body = body))
            } catch (e: AppError) {
                e.reason
            } catch (_: Exception) {
                context.getString(R.string.task_message_incomplete, draft.channelName(context))
            }
        finish(result)
    }
    Text(
        context.getString(R.string.task_draft_title, draft.channelName(context), draft.recipient),
        style = MaterialTheme.typography.titleMedium,
    )
    OutlinedTextField(
        body,
        { body = it },
        Modifier.fillMaxWidth(),
        label = { Text(context.getString(R.string.task_message_body)) },
        minLines = 2,
        maxLines = 5,
        isError = !valid,
        supportingText =
            if (valid) null else ({ Text(context.getString(R.string.task_message_invalid)) }),
    )
    val reply = target
    val hint =
        when {
            !ready -> context.getString(R.string.task_checking_app)
            reply != null -> context.getString(R.string.task_wechat_notification, draft.recipient)
            issue != null -> issue!!
            draft.wechat && AppTaskService.current != null ->
                context.getString(R.string.task_wechat_find_recipient, draft.recipient)
            draft.wechat ->
                context.getString(R.string.task_wechat_choose_recipient, draft.recipient)
            draft.number == null ->
                context.getString(R.string.task_sms_choose_recipient, draft.recipient)
            else -> context.getString(R.string.task_sms_number_filled)
        }
    Text(hint, style = MaterialTheme.typography.bodyMedium)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton({
            if (!submitted && active()) finish(context.getString(R.string.task_message_cancelled))
        }) {
            Text(context.getString(R.string.task_cancel))
        }
        TextButton(
            {
                submit {
                    val clip =
                        ClipData.newPlainText(context.getString(R.string.task_draft_clip), it.body)
                    clip.description.extras =
                        PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                    context.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(clip)
                    context.getString(R.string.task_message_copied)
                }
            },
            enabled = valid,
        ) {
            Text(context.getString(R.string.task_copy_message))
        }
        if (reply != null)
            Button({ submit { WeChatReplies.send(context, it, reply) } }, enabled = valid) {
                Text(context.getString(R.string.task_confirm_reply))
            }
        else if (ready && issue == null)
            Button({ submit { it.open(context) } }, enabled = valid) {
                Text(
                    when {
                        !draft.wechat -> context.getString(R.string.task_open_sms)
                        AppTaskService.current != null ->
                            context.getString(R.string.task_find_contact)
                        else -> context.getString(R.string.task_choose_contact)
                    }
                )
            }
    }
}
