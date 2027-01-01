/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence.features.smartspace

import android.app.smartspace.SmartspaceAction
import android.app.smartspace.SmartspaceTarget
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Process
import android.view.View
import android.widget.RemoteViews
import org.uwuaosp.intelligence.R
import org.uwuaosp.intelligence.core.model.LiveActivity
import org.uwuaosp.intelligence.service.aosp.UwUSmartspaceService

/**
 * Builds SmartspaceTarget instances with both rich RemoteViews (consumed directly by
 * SystemUI's thin org.uwuaosp.systemui.smartspace shell) and standard headerAction
 * fields (for graceful fallback in Launcher3 or standard AOSP consumers).
 */
class SmartspaceCardRenderer(private val context: Context) {

    private val componentName = ComponentName(context, UwUSmartspaceService::class.java)

    fun toSmartspaceTarget(activity: LiveActivity): SmartspaceTarget {
        val iconRes =
            when (activity.category) {
                LiveActivity.Category.ALARM -> R.drawable.ic_smartspace_alarm
                else -> R.drawable.ic_smartspace_activity
            }

        val remoteViews =
            RemoteViews(context.packageName, R.layout.uwu_smartspace_live_card).apply {
                setImageViewResource(R.id.uwu_card_icon, iconRes)
                setTextViewText(R.id.uwu_card_title, activity.title)

                if (!activity.badge.isNullOrBlank()) {
                    setTextViewText(R.id.uwu_card_badge, activity.badge)
                    setViewVisibility(R.id.uwu_card_badge, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.uwu_card_badge, View.GONE)
                }

                if (!activity.subtitle.isNullOrBlank()) {
                    setTextViewText(R.id.uwu_card_subtitle, activity.subtitle)
                    setViewVisibility(R.id.uwu_card_subtitle, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.uwu_card_subtitle, View.GONE)
                }

                val progress = activity.progress
                if (progress != null) {
                    setProgressBar(R.id.uwu_card_progress, 100, progress.coerceIn(0, 100), false)
                    setViewVisibility(R.id.uwu_card_progress, View.VISIBLE)
                } else {
                    setViewVisibility(R.id.uwu_card_progress, View.GONE)
                }

                activity.clickPendingIntent?.let { pi ->
                    setOnClickPendingIntent(R.id.uwu_card_root, pi)
                }
            }

        val actionBuilder =
            SmartspaceAction.Builder("action_${activity.id}", activity.title)
                .setIcon(Icon.createWithResource(context, iconRes))
        activity.subtitle?.let { actionBuilder.setSubtitle(it) }
        activity.clickIntent?.let { actionBuilder.setIntent(it) }
        activity.clickPendingIntent?.let { actionBuilder.setPendingIntent(it) }

        return SmartspaceTarget.Builder(activity.id, componentName, Process.myUserHandle())
            .setFeatureType(mapFeatureType(activity.category))
            .setSensitive(activity.isSensitive)
            .setHeaderAction(actionBuilder.build())
            .setRemoteViews(remoteViews)
            .setCreationTimeMillis(activity.createdAtMillis)
            .setExpiryTimeMillis(activity.expiresAtMillis)
            .setScore(activity.priority.toFloat())
            .build()
    }

    private fun mapFeatureType(category: LiveActivity.Category): Int =
        when (category) {
            LiveActivity.Category.WEATHER -> SmartspaceTarget.FEATURE_WEATHER
            LiveActivity.Category.ALARM -> SmartspaceTarget.FEATURE_ALARM
            LiveActivity.Category.TRAVEL -> SmartspaceTarget.FEATURE_FLIGHT
            LiveActivity.Category.TAKEOUT,
            LiveActivity.Category.PICKUP_CODE -> SmartspaceTarget.FEATURE_PACKAGE_TRACKING
            LiveActivity.Category.NAVIGATION,
            LiveActivity.Category.RIDEHAILING -> SmartspaceTarget.FEATURE_COMMUTE_TIME
            else -> SmartspaceTarget.FEATURE_UNDEFINED
        }
}
