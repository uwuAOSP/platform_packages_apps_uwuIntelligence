/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence.service.aosp

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.smartspace.SmartspaceConfig
import android.app.smartspace.SmartspaceSessionId
import android.app.smartspace.SmartspaceTargetEvent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.service.smartspace.SmartspaceService
import android.util.Log
import org.uwuaosp.intelligence.UwUIntelligenceApp
import org.uwuaosp.intelligence.core.model.LiveActivity
import org.uwuaosp.intelligence.core.store.LiveActivityStore
import org.uwuaosp.intelligence.features.smartspace.AssistantCardProvider
import org.uwuaosp.intelligence.features.smartspace.SmartspaceAggregator
import java.util.concurrent.ConcurrentHashMap

/**
 * Thin AOSP SmartspaceService adapter for org.uwuaosp.intelligence.
 * Delegates all aggregation and RemoteViews construction to features/smartspace.
 */
class UwUSmartspaceService : SmartspaceService(), LiveActivityStore.Listener {

    private val sessions = ConcurrentHashMap<SmartspaceSessionId, SmartspaceConfig>()
    private lateinit var aggregator: SmartspaceAggregator
    private var receiverRegistered = false

    private val systemSignalReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                UwUIntelligenceApp.instance.eventLog.record(TAG, "Signal: ${intent.action}")
                AssistantCardProvider.requestRefresh()
                pushAllSessions()
            }
        }

    override fun onCreate() {
        super.onCreate()
        val app = UwUIntelligenceApp.instance
        aggregator = SmartspaceAggregator(this, app.activityStore, app.featureFlags)
        app.activityStore.addListener(this)
        AssistantCardProvider.requestRefresh()

        val filter =
            IntentFilter().apply {
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(Intent.ACTION_USER_UNLOCKED)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
        registerReceiver(systemSignalReceiver, filter, RECEIVER_NOT_EXPORTED)
        receiverRegistered = true

        app.eventLog.record(TAG, "SmartspaceService created")
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            unregisterReceiver(systemSignalReceiver)
            receiverRegistered = false
        }
        UwUIntelligenceApp.instance.activityStore.removeListener(this)
        sessions.clear()
        UwUIntelligenceApp.instance.eventLog.record(TAG, "SmartspaceService destroyed")
        super.onDestroy()
    }

    override fun onCreateSmartspaceSession(
        config: SmartspaceConfig,
        sessionId: SmartspaceSessionId,
    ) {
        sessions[sessionId] = config
        UwUIntelligenceApp.instance.eventLog.record(
            TAG,
            "Session created: ${sessionId.id} surface=${config.uiSurface}",
        )
        pushUpdate(sessionId)
    }

    override fun notifySmartspaceEvent(
        sessionId: SmartspaceSessionId,
        event: SmartspaceTargetEvent,
    ) {
        UwUIntelligenceApp.instance.eventLog.record(
            TAG,
            "Event=${event.eventType} target=${event.smartspaceTarget?.smartspaceTargetId}",
        )
    }

    override fun onRequestSmartspaceUpdate(sessionId: SmartspaceSessionId) {
        pushUpdate(sessionId)
    }

    override fun onDestroySmartspaceSession(sessionId: SmartspaceSessionId) {
        sessions.remove(sessionId)
        UwUIntelligenceApp.instance.eventLog.record(TAG, "Session destroyed: ${sessionId.id}")
    }

    override fun onDestroy(sessionId: SmartspaceSessionId) {
        onDestroySmartspaceSession(sessionId)
    }

    override fun onActivitiesChanged(activities: List<LiveActivity>) {
        pushAllSessions()
    }

    private fun pushAllSessions() {
        sessions.keys.forEach { pushUpdate(it) }
    }

    private fun pushUpdate(sessionId: SmartspaceSessionId) {
        try {
            val targets = aggregator.buildTargets()
            updateSmartspaceTargets(sessionId, targets)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to push Smartspace targets for ${sessionId.id}", t)
            UwUIntelligenceApp.instance.eventLog.record(TAG, "Push error: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "UwUSmartspaceService"
    }
}
