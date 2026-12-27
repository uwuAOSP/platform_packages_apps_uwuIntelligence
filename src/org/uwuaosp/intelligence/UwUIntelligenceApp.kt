/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence

import android.app.Application
import org.uwuaosp.intelligence.core.debug.EventLog
import org.uwuaosp.intelligence.core.flags.FeatureFlags
import org.uwuaosp.intelligence.core.store.LiveActivityStore

class UwUIntelligenceApp : Application() {
    lateinit var activityStore: LiveActivityStore
        private set
    lateinit var featureFlags: FeatureFlags
        private set
    lateinit var eventLog: EventLog
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        activityStore = LiveActivityStore()
        featureFlags = FeatureFlags(this)
        eventLog = EventLog()
        eventLog.record("App", "UwUIntelligenceApp initialized")
    }

    companion object {
        @Volatile
        lateinit var instance: UwUIntelligenceApp
            private set
    }
}
