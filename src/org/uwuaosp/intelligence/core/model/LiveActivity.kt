/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence.core.model

import android.app.PendingIntent
import android.content.Intent

/**
 * Normalized live activity model shared across all ingress sources
 * (UMSCompat, notification parsers, system sensors/alarms, debug simulator)
 * and all egress surfaces (Smartspace, ProgressStyle Live Updates, Smartspacer).
 */
data class LiveActivity(
    val id: String,
    val sourcePackage: String,
    val category: Category,
    val title: String,
    val subtitle: String? = null,
    val badge: String? = null,
    /** Optional 0..100 progress percentage; null hides the progress bar. */
    val progress: Int? = null,
    val priority: Int = PRIORITY_NORMAL,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val expiresAtMillis: Long = System.currentTimeMillis() + DEFAULT_TTL_MILLIS,
    val clickIntent: Intent? = null,
    val clickPendingIntent: PendingIntent? = null,
    val isSensitive: Boolean = true,
) {
    enum class Category {
        NAVIGATION,
        TAKEOUT,
        RIDEHAILING,
        PICKUP_CODE,
        TRAVEL,
        ALARM,
        ACCESSORY,
        WEATHER,
        GENERAL,
    }

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        nowMillis >= expiresAtMillis

    companion object {
        const val PRIORITY_LOW = 10
        const val PRIORITY_NORMAL = 50
        const val PRIORITY_HIGH = 80
        const val PRIORITY_URGENT = 100
        const val DEFAULT_TTL_MILLIS = 30 * 60 * 1000L
    }
}
