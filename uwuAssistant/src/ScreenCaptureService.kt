/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Handler
import android.os.Looper
import kotlin.math.roundToInt

// The service and the private activity run in one process. Only the local callback
// crosses the service start boundary. No bitmap is serialized into a system intent.
internal class ScreenRequest(
    val width: Int,
    val height: Int,
    private var result: ((Bitmap?) -> Unit)?,
) : Binder() {
    val active
        get() = result != null

    var stop: (() -> Unit)? = null

    fun finish(bitmap: Bitmap?) {
        val callback = result
        result = null
        stop = null
        callback?.invoke(bitmap)
    }

    fun cancel() {
        result = null
        stop?.invoke()
        stop = null
    }
}

class ScreenCaptureService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var request: ScreenRequest? = null
    private val callback =
        object : MediaProjection.Callback() {
            override fun onStop() {
                complete(null)
            }
        }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val next = intent?.extras?.getBinder("request") as? ScreenRequest
        if (request != null) {
            next?.finish(null)
            return START_NOT_STICKY
        }
        request = next
        try {
            val channel = "circle_capture"
            getSystemService(NotificationManager::class.java)!!.createNotificationChannel(
                NotificationChannel(
                    channel,
                    getString(R.string.tool_screen),
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
            val notification =
                Notification.Builder(this, channel)
                    .setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle(getString(R.string.capture_active))
                    .setOngoing(true)
                    .build()
            startForeground(
                7104,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            check(next != null && next.active && unlocked())
            next.stop = { complete(null) }
            val grant = checkNotNull(intent.getParcelableExtra("grant", Intent::class.java))
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            projection =
                checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, grant)).also {
                    it.registerCallback(callback, handler)
                }
            // Let the system consent sheet leave. Opening the display does not guarantee
            // that SurfaceFlinger has attached the mirrored content to its first buffer.
            handler.postDelayed({ capture() }, 350)
            handler.postDelayed({ complete(null) }, 5000)
        } catch (_: Exception) {
            complete(null)
        }
        return START_NOT_STICKY
    }

    private fun capture() {
        try {
            check(request?.active == true && unlocked())
            val source = checkNotNull(request)
            val scale =
                minOf(1f, VisionBitmaps.MAX_SIDE.toFloat() / maxOf(source.width, source.height))
            val width = (source.width * scale).roundToInt()
            val height = (source.height * scale).roundToInt()
            val sink = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            reader = sink
            var waitingForContent = false
            sink.setOnImageAvailableListener(
                { frames ->
                    if (reader !== frames) return@setOnImageAvailableListener
                    val bitmap =
                        try {
                            check(request?.active == true && unlocked())
                            val image =
                                frames.acquireLatestImage() ?: return@setOnImageAvailableListener
                            image.use(::copyIfVisible)
                        } catch (_: Exception) {
                            complete(null)
                            return@setOnImageAvailableListener
                        }
                    if (bitmap == null) {
                        // Keep the same authorized display. A protected window may stay
                        // black indefinitely, so subsequent blanks never extend this timeout.
                        if (!waitingForContent) {
                            waitingForContent = true
                            handler.postDelayed({ complete(null) }, 1500)
                        }
                        return@setOnImageAvailableListener
                    }
                    complete(bitmap)
                },
                handler,
            )
            display =
                checkNotNull(projection)
                    .createVirtualDisplay(
                        "uwuAssistant",
                        width,
                        height,
                        resources.displayMetrics.densityDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        sink.surface,
                        null,
                        handler,
                    )
        } catch (_: Exception) {
            complete(null)
        }
    }

    private fun copyIfVisible(image: Image): Bitmap? {
        val plane = image.planes.single()
        check(plane.pixelStride == 4)
        val pixels = ScreenPixels(plane.buffer, image.width, image.height, plane.rowStride)
        if (!pixels.hasContent()) return null
        return Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(pixels.packed())
        }
    }

    private fun complete(bitmap: Bitmap?) {
        val current = request
        request = null
        handler.removeCallbacksAndMessages(null)
        display?.release()
        display = null
        reader?.close()
        reader = null
        projection?.unregisterCallback(callback)
        projection?.stop()
        projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        current?.finish(bitmap)
    }

    override fun onDestroy() {
        if (request != null) complete(null)
        super.onDestroy()
    }
}
