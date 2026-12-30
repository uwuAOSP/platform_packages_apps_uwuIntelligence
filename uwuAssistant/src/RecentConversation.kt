/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.*

/** Main-thread, opt-in cache. Never retains an Activity, action, credential or message draft. */
internal object RecentConversation {
    private val handler = Handler(Looper.getMainLooper())
    private var snapshot by mutableStateOf<ConversationSnapshot?>(null)
    private val expire = Runnable { snapshot = null }

    fun save(value: ConversationSnapshot) {
        clear()
        snapshot = value
        handler.postDelayed(expire, ConversationSnapshot.LIFETIME_MS)
    }

    fun available() = snapshot?.validAt(SystemClock.elapsedRealtime()) == true

    fun restore(): ConversationSnapshot? =
        snapshot?.takeIf { it.validAt(SystemClock.elapsedRealtime()) }

    fun clear() {
        handler.removeCallbacks(expire)
        snapshot = null
    }
}
