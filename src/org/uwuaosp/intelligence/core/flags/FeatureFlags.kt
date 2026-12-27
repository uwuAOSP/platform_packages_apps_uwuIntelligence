/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence.core.flags

import android.content.Context
import android.content.SharedPreferences

/**
 * Per-module feature toggles allowing each intelligence capability to be enabled
 * or isolated independently.
 */
class FeatureFlags(context: Context) {
    private val prefs: SharedPreferences =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var smartspaceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SMARTSPACE, true)
        set(value) = prefs.edit().putBoolean(KEY_SMARTSPACE, value).apply()

    var smartspaceAlarmsEnabled: Boolean
        get() = prefs.getBoolean(KEY_SMARTSPACE_ALARMS, true)
        set(value) = prefs.edit().putBoolean(KEY_SMARTSPACE_ALARMS, value).apply()

    companion object {
        private const val PREFS_NAME = "uwu_intelligence_flags"
        private const val KEY_SMARTSPACE = "feature_smartspace"
        private const val KEY_SMARTSPACE_ALARMS = "feature_smartspace_alarms"
    }
}
