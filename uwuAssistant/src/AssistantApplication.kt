/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.Application

// Command parsing and background tasks have no Activity. Resolve text on demand so
// configuration changes never leave a cached translation or retain a panel.
internal lateinit var lookupString: (Int, Array<out Any>) -> String

internal fun assistantText(id: Int, vararg args: Any): String = lookupString(id, args)

class AssistantApplication : Application() {
    internal val reminderStore by lazy { ReminderStore(this) }

    override fun onCreate() {
        super.onCreate()
        lookupString = { id, args -> if (args.isEmpty()) getString(id) else getString(id, *args) }
    }
}
