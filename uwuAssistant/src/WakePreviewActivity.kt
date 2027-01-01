/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

// An opaque sample scene keeps the account settings and conversations out of recordings.
class WakePreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        setContent {
            var replay by remember { mutableIntStateOf(0) }
            val clock = wakeClock(replay)
            var closing by remember { mutableStateOf(false) }
            val exit = assistantExit(replay, false, closing, { closing = true }, { finish() })
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xff192643), Color(0xff363e69), Color(0xff101128))
                            )
                        )
                        .wakeLight(clock) { exit.value }
                        .swipeDismiss(exit, closing) { closing = true }
                        .clickable(
                            interactionSource = null,
                            indication = null,
                            onClickLabel = stringResource(R.string.feature_replay),
                        ) {
                            if (!closing) replay++
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            stringResource(R.string.feature_brand),
                            color = Color.White,
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.feature_replay_hint),
                            color = Color.White.copy(alpha = .75f),
                        )
                    }
                    Box(
                        Modifier.align(Alignment.BottomCenter)
                            .assistantFade(clock, exit)
                            .safeDrawingPadding()
                            .padding(17.dp)
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                    ) {
                        VoiceSurface {
                            VoiceDock(
                                true,
                                false,
                                .45f + .42f * kotlin.math.sin(clock.value * 6f),
                                "",
                                true,
                                { replay++ },
                                { replay++ },
                                { closing = true },
                            )
                        }
                    }
                }
            }
        }
    }
}
