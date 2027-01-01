/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

// Keep the upper part of the real lock screen clear. As the keyboard rises, give
// the editor at least 280 dp where possible without jumping between height presets.
internal fun headerForSpace(availableDp: Int, landscape: Boolean): Int {
    val room = (availableDp - 280).coerceAtLeast(0)
    return minOf(room, if (landscape) 48 else availableDp.coerceAtLeast(0) * 55 / 100)
}

@Composable
internal fun lockScreenSpace(insets: WindowInsets) = with(LocalDensity.current) {
    val config = LocalConfiguration.current
    val padding = (insets.getTop(this) + insets.getBottom(this)).toDp()
    headerForSpace(
        (config.screenHeightDp - padding.value).toInt(),
        landscape = config.screenHeightDp < config.screenWidthDp,
    ).dp
}
