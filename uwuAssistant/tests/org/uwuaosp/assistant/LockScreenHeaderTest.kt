/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

object LockScreenHeaderTest {
    @JvmStatic
    fun main(args: Array<String>) {
        check(headerForSpace(840, landscape = false) == 462)
        check(headerForSpace(400, landscape = false) == 120)
        check(headerForSpace(360, landscape = true) == 48)
        check(headerForSpace(186, landscape = true) == 0)

        for (landscape in listOf(false, true)) {
            var previous = 0
            for (available in 0..1200) {
                val height = headerForSpace(available, landscape)
                check(height in 0..(available - 280).coerceAtLeast(0))
                check(height - previous in 0..1)
                previous = height
            }
        }
        println("Lock screen header layout checks passed")
    }
}
