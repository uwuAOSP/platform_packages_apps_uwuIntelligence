/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.KeyguardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.UserManager

/**
 * One read-only row for the signed intelligence host. No titles, extras, identifiers or intents.
 */
class ReminderProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val app = requireNotNull(context)
        val host = "org.uwuaosp.intelligence"
        if (
            callingPackage != host ||
                Binder.getCallingUid() != app.packageManager.getPackageUid(host, 0)
        )
            throw SecurityException()
        require(uri == Uri.parse("content://org.uwuaosp.assistant.cards/current"))
        val result = MatrixCursor(arrayOf("kind", "created", "expires"))
        val token = Binder.clearCallingIdentity()
        try {
            if (
                !app.getSystemService(UserManager::class.java)!!.isUserUnlocked ||
                    app.getSystemService(KeyguardManager::class.java)!!.isDeviceLocked
            )
                return result
            val store = app.reminders
            if (!store.enabled(ReminderOption.HOME)) return result
            val card = store.cards().firstOrNull() ?: return result
            result.addRow(arrayOf<Any>(card.kind.name, card.created, card.expires))
            return result
        } finally {
            Binder.restoreCallingIdentity(token)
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
}
