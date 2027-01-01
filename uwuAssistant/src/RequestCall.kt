/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine

// Each UI request owns its connections. Disconnect on an IO thread since Android's
// HTTP implementation can block while another thread is reading the response.
internal class RequestCall private constructor() {
    private val current = AtomicReference<HttpsURLConnection?>()
    @Volatile private var stopped = false

    fun attach(connection: HttpsURLConnection) {
        current.set(connection)
        checkActive()
    }

    fun checkActive() {
        if (stopped) throw CancellationException()
    }

    private fun stop() {
        stopped = true
        val connection = current.getAndSet(null) ?: return
        Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { connection.disconnect() } }
    }

    companion object {
        suspend fun <T> run(block: (RequestCall) -> T): T = suspendCancellableCoroutine { result ->
            val call = RequestCall()
            result.invokeOnCancellation { call.stop() }
            Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                if (result.isActive) result.resumeWith(runCatching { block(call) })
            }
        }
    }
}
