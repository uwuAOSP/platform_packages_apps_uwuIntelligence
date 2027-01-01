/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.MediaStore
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

class VisionActivity : ComponentActivity() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var request: ScreenRequest? = null
    private var visible = false

    private val picker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val uri = it.data?.data
            if (
                it.resultCode != RESULT_OK || uri == null || uri.scheme != "content" || !unlocked()
            ) {
                finish()
                return@registerForActivityResult
            }
            scope.launch {
                val bitmap =
                    withContext(Dispatchers.IO) {
                        runCatching {
                                VisionBitmaps.decode(
                                    ImageDecoder.createSource(contentResolver, uri)
                                )
                            }
                            .getOrNull()
                    }
                show(bitmap, false)
            }
        }

    private val consent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val grant = it.data
            if (it.resultCode != RESULT_OK || grant == null || !unlocked()) {
                finish()
                return@registerForActivityResult
            }
            val bounds = windowManager.maximumWindowMetrics.bounds
            val pending =
                ScreenRequest(bounds.width(), bounds.height()) { bitmap ->
                    request = null
                    show(bitmap, true)
                }
            request = pending
            try {
                startForegroundService(
                    Intent(this, ScreenCaptureService::class.java)
                        .putExtra("grant", grant)
                        .putExtras(Bundle().apply { putBinder("request", pending) })
                )
            } catch (_: Exception) {
                pending.finish(null)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        if (!unlocked() || savedInstanceState != null) {
            finish()
            return
        }
        if (intent.getBooleanExtra("screen", false)) {
            // Keep this window empty and transparent until the projection has stopped.
            try {
                val manager = getSystemService(MediaProjectionManager::class.java)!!
                consent.launch(
                    manager.createScreenCaptureIntent(
                        MediaProjectionConfig.createConfigForDefaultDisplay()
                    )
                )
            } catch (_: Exception) {
                show(null, true)
            }
        } else pick()
    }

    private fun pick() {
        visible = false
        try {
            picker.launch(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"))
        } catch (_: Exception) {
            show(null, false)
        }
    }

    private fun show(bitmap: Bitmap?, screen: Boolean) {
        if (isFinishing || isDestroyed || !unlocked()) {
            finish()
            return
        }
        visible = true
        // Apply projection protection only after our own capture has stopped.
        // Images from the photo picker keep their original screenshot restriction.
        if (screen) protectTaskAndScreenSharing()
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            ToolTheme {
                if (bitmap != null) VisionEditor(bitmap, screen, ::finish)
                else
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                        verticalArrangement =
                            Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    ) {
                        Text(
                            stringResource(
                                if (screen) R.string.capture_failed else R.string.vision_failed
                            )
                        )
                        if (screen) {
                            Button({
                                // Request a new grant from an empty window so that the
                                // error page cannot cover the app being captured.
                                if (unlocked() && !isFinishing) {
                                    AssistantTool.SCREEN.open(this@VisionActivity)
                                    finish()
                                }
                            }) {
                                Text(stringResource(R.string.capture_retry))
                            }
                            OutlinedButton({ pick() }) {
                                Text(stringResource(R.string.tool_gallery))
                            }
                        }
                        TextButton({ finish() }) { Text(stringResource(R.string.tool_close)) }
                    }
            }
        }
    }

    override fun onPause() {
        if (request != null) {
            request?.cancel()
            request = null
            finish()
        }
        super.onPause()
    }

    override fun onStop() {
        if (visible) finish()
        super.onStop()
    }

    override fun onDestroy() {
        request?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
