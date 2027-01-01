/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.intelligence.features.smartspace

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.SystemProperties
import android.os.UserManager
import java.util.concurrent.Executors
import org.uwuaosp.intelligence.R
import org.uwuaosp.intelligence.UwUIntelligenceApp
import org.uwuaosp.intelligence.core.model.LiveActivity

/**
 * A shared, redacted card for uwu Smartspace and the first-page Launcher3 pager. No assistant text,
 * package names, actions or arbitrary Intents are accepted from callers.
 */
class AssistantCardProvider : ContentProvider() {
    override fun onCreate() = true

    private fun requireCaller(expected: String): ApplicationInfo {
        if (callingPackage != expected) throw SecurityException()
        val info = requireNotNull(context).packageManager.getApplicationInfo(expected, 0)
        if (info.uid != Binder.getCallingUid()) throw SecurityException()
        return info
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        requireCaller(ASSISTANT)
        val app = requireNotNull(context)
        if (
            method != "refresh" ||
                app.packageManager.checkSignatures(app.packageName, ASSISTANT) !=
                    PackageManager.SIGNATURE_MATCH
        )
            throw SecurityException()
        // The assistant may still be publishing. Do not synchronously call back into it.
        requestRefresh()
        return Bundle.EMPTY
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val caller = requireCaller(LAUNCHER)
        if (
            caller.flags and
                (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        )
            throw SecurityException()
        require(uri == DISPLAY)
        val identity = Binder.clearCallingIdentity()
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val pm = requireNotNull(context).packageManager
            if (
                pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo
                    ?.packageName != LAUNCHER
            )
                throw SecurityException()
            val result = MatrixCursor(arrayOf("title", "subtitle", "task", "expires"))
            val card = refresh() ?: return result
            result.addRow(
                arrayOf<Any?>(
                    card.title,
                    card.subtitle,
                    if (card.id == TASK_ID) 1 else 0,
                    card.expiresAtMillis,
                )
            )
            return result
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()

    companion object {
        internal val enabled = SystemProperties.getBoolean("ro.uwu.test_features", false)
        private const val ASSISTANT = "org.uwuaosp.assistant"
        private const val LAUNCHER = "com.android.launcher3"
        private const val CARD_ID = "uwu_assistant_current"
        private const val TASK_ID = "uwu_assistant_pending"
        private val SOURCE = Uri.parse("content://org.uwuaosp.assistant.cards/current")
        private val DISPLAY = Uri.parse("content://org.uwuaosp.intelligence.assistant/current")
        private val executor = Executors.newSingleThreadExecutor()

        fun requestRefresh() {
            if (!enabled) return
            executor.execute {
                refresh()
                UwUIntelligenceApp.instance.contentResolver.notifyChange(DISPLAY, null, 0)
            }
        }

        @Synchronized
        private fun refresh(): LiveActivity? {
            if (!enabled) return null
            val app = UwUIntelligenceApp.instance
            val current = runCatching { read(app) }.getOrNull()
            val store = app.activityStore
            val old = store.snapshot().firstOrNull { it.sourcePackage == ASSISTANT }
            if (old != null && old.id != current?.id) store.remove(old.id)
            if (current != null && current != old) store.upsert(current)
            return current
        }

        private fun read(app: UwUIntelligenceApp): LiveActivity? {
            if (
                !app.featureFlags.smartspaceEnabled ||
                    !app.getSystemService(UserManager::class.java)!!.isUserUnlocked ||
                    app.getSystemService(KeyguardManager::class.java)!!.isDeviceLocked
            )
                return null
            val pm = app.packageManager
            val source =
                pm.resolveContentProvider(requireNotNull(SOURCE.authority), 0) ?: return null
            if (
                source.packageName != ASSISTANT ||
                    pm.checkSignatures(app.packageName, ASSISTANT) != PackageManager.SIGNATURE_MATCH
            )
                return null

            return app.contentResolver.query(SOURCE, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val kind = cursor.getString(cursor.getColumnIndexOrThrow("kind"))
                val created = cursor.getLong(cursor.getColumnIndexOrThrow("created"))
                val expires = cursor.getLong(cursor.getColumnIndexOrThrow("expires"))
                val now = System.currentTimeMillis()
                if (
                    created <= 0 || now !in created until expires || expires - created > 86_400_000L
                )
                    return null
                val title =
                    when (kind) {
                        "TASK" -> R.string.uwu_card_assistant_task
                        "CALENDAR" -> R.string.uwu_card_assistant_calendar
                        "TIME" -> R.string.uwu_card_assistant_time
                        "RAIN" -> R.string.uwu_card_assistant_rain
                        "HEAT" -> R.string.uwu_card_assistant_heat
                        "CHANGE" -> R.string.uwu_card_assistant_change
                        "INBOX" -> R.string.uwu_card_assistant_inbox
                        "UNAVAILABLE" -> R.string.uwu_card_assistant_unavailable
                        else -> return null
                    }
                val task = kind == "TASK"
                val action = if (task) "$ASSISTANT.SHOW_TASK" else "$ASSISTANT.SHOW_REMINDERS"
                val intent =
                    Intent(action)
                        .setClassName(ASSISTANT, "$ASSISTANT.AssistantActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                LiveActivity(
                    id = if (task) TASK_ID else CARD_ID,
                    sourcePackage = ASSISTANT,
                    category =
                        when (kind) {
                            "TIME" -> LiveActivity.Category.ALARM
                            "RAIN",
                            "HEAT",
                            "CHANGE" -> LiveActivity.Category.WEATHER
                            else -> LiveActivity.Category.GENERAL
                        },
                    title = app.getString(title),
                    subtitle =
                        app.getString(
                            if (task) R.string.uwu_card_assistant_resume
                            else R.string.uwu_card_assistant_open
                        ),
                    priority =
                        if (task || kind == "CALENDAR") LiveActivity.PRIORITY_HIGH
                        else LiveActivity.PRIORITY_NORMAL,
                    createdAtMillis = created,
                    expiresAtMillis = expires,
                    clickPendingIntent =
                        PendingIntent.getActivity(
                            app,
                            0,
                            intent,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                )
            }
        }
    }
}
