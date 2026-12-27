/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.intelligence.core.debug

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Bounded in-memory event ring buffer for inspecting signals and service callbacks
 * from the debug activity without writing PII to disk.
 */
class EventLog(private val maxEntries: Int = 50) {
    private val lock = Any()
    private val entries = ArrayDeque<String>(maxEntries)
    private val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun record(tag: String, message: String) {
        val line = "${formatter.format(Date())} [$tag] $message"
        synchronized(lock) {
            if (entries.size >= maxEntries) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { entries.toList().asReversed() }

    fun clear() = synchronized(lock) { entries.clear() }
}
