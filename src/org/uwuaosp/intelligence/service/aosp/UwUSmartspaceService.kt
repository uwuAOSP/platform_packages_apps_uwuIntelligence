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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.uwuaosp.intelligence.UwUIntelligenceApp
import org.uwuaosp.intelligence.core.model.LiveActivity
import org.uwuaosp.intelligence.core.store.LiveActivityStore
import org.uwuaosp.intelligence.features.smartspace.AssistantCardProvider
import org.uwuaosp.intelligence.features.smartspace.SmartspaceAggregator

/**
 * Thin AOSP SmartspaceService adapter for org.uwuaosp.intelligence.
 * Delegates all aggregation and RemoteViews construction to features/smartspace.
 */
class UwUSmartspaceService : SmartspaceService(), LiveActivityStore.Listener {

    private val sessions = mutableSetOf<SmartspaceSessionId>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private lateinit var aggregator: SmartspaceAggregator
    private var receiverRegistered = false

    private val systemSignalReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                UwUIntelligenceApp.instance.eventLog.record(TAG, "Signal: ${intent.action}")
                AssistantCardProvider.requestRefresh()
                updates.trySend(Unit)
            }
        }

    override fun onCreate() {
        super.onCreate()
        val app = UwUIntelligenceApp.instance
        aggregator = SmartspaceAggregator(this, app.activityStore, app.featureFlags)
        scope.launch {
            for (ignored in updates) {
                if (sessions.isEmpty()) continue
                try {
                    val targets = withContext(Dispatchers.IO) { aggregator.buildTargets() }
                    // Read the active sessions after the query; some may have closed meanwhile.
                    sessions.forEach { updateSmartspaceTargets(it, targets) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to publish Smartspace targets", e)
                }
            }
        }
        app.activityStore.addListener(this)
        AssistantCardProvider.requestRefresh()

        val filter =
            IntentFilter().apply {
                addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_USER_UNLOCKED)
                if (AssistantCardProvider.enabled) {
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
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
        updates.close()
        scope.cancel()
        sessions.clear()
        UwUIntelligenceApp.instance.eventLog.record(TAG, "SmartspaceService destroyed")
        super.onDestroy()
    }

    override fun onCreateSmartspaceSession(
        config: SmartspaceConfig,
        sessionId: SmartspaceSessionId,
    ) {
        sessions.add(sessionId)
        UwUIntelligenceApp.instance.eventLog.record(
            TAG,
            "Session created: ${sessionId.id} surface=${config.uiSurface}",
        )
        updates.trySend(Unit)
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
        if (sessionId in sessions) updates.trySend(Unit)
    }

    override fun onDestroySmartspaceSession(sessionId: SmartspaceSessionId) {
        sessions.remove(sessionId)
        UwUIntelligenceApp.instance.eventLog.record(TAG, "Session destroyed: ${sessionId.id}")
    }

    override fun onDestroy(sessionId: SmartspaceSessionId) {
        onDestroySmartspaceSession(sessionId)
    }

    override fun onActivitiesChanged(activities: List<LiveActivity>) {
        updates.trySend(Unit)
    }

    companion object {
        private const val TAG = "UwUSmartspaceService"
    }
}
