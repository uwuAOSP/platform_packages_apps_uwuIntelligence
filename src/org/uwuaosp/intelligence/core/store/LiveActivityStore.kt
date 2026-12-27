/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence.core.store

import android.os.Handler
import android.os.Looper
import org.uwuaosp.intelligence.core.model.LiveActivity
import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-memory, thread-safe live activity bus with deduplication, priority sorting,
 * and active TTL expiry scheduling.
 */
class LiveActivityStore(
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
) {
    interface Listener {
        fun onActivitiesChanged(activities: List<LiveActivity>)
    }

    private val lock = Any()
    private val activities = LinkedHashMap<String, LiveActivity>()
    private val listeners = CopyOnWriteArraySet<Listener>()

    private val expiryRunnable = Runnable {
        val snapshot =
            synchronized(lock) {
                val removed = pruneExpiredLocked()
                scheduleNextExpiryLocked()
                if (!removed) return@Runnable
                sortedSnapshotLocked()
            }
        notifyListeners(snapshot)
    }

    fun upsert(activity: LiveActivity) {
        val snapshot =
            synchronized(lock) {
                pruneExpiredLocked()
                activities[activity.id] = activity
                scheduleNextExpiryLocked()
                sortedSnapshotLocked()
            }
        notifyListeners(snapshot)
    }

    fun remove(id: String) {
        val snapshot =
            synchronized(lock) {
                pruneExpiredLocked()
                val removed = activities.remove(id) != null
                scheduleNextExpiryLocked()
                if (!removed) return
                sortedSnapshotLocked()
            }
        notifyListeners(snapshot)
    }

    fun clearAll() {
        val snapshot =
            synchronized(lock) {
                mainHandler.removeCallbacks(expiryRunnable)
                if (activities.isEmpty()) return
                activities.clear()
                emptyList<LiveActivity>()
            }
        notifyListeners(snapshot)
    }

    fun snapshot(): List<LiveActivity> =
        synchronized(lock) {
            pruneExpiredLocked()
            scheduleNextExpiryLocked()
            sortedSnapshotLocked()
        }

    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onActivitiesChanged(snapshot())
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    private fun pruneExpiredLocked(now: Long = System.currentTimeMillis()): Boolean {
        var removed = false
        val it = activities.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.isExpired(now)) {
                it.remove()
                removed = true
            }
        }
        return removed
    }

    private fun scheduleNextExpiryLocked(now: Long = System.currentTimeMillis()) {
        mainHandler.removeCallbacks(expiryRunnable)
        val earliest = activities.values.minOfOrNull { it.expiresAtMillis } ?: return
        val delayMs = (earliest - now).coerceAtLeast(250L)
        mainHandler.postDelayed(expiryRunnable, delayMs)
    }

    private fun sortedSnapshotLocked(): List<LiveActivity> =
        activities.values.sortedWith(
            compareByDescending<LiveActivity> { it.priority }
                .thenByDescending { it.createdAtMillis }
        )

    private fun notifyListeners(snapshot: List<LiveActivity>) {
        listeners.forEach { it.onActivitiesChanged(snapshot) }
    }
}
