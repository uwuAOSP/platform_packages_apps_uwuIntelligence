/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

@file:Suppress("DEPRECATION")

package org.uwuaosp.assistant

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Camera
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*

class PhotoActivity : ComponentActivity(), SurfaceHolder.Callback {
    private val identify by lazy { intent.getBooleanExtra("identify", false) }
    private var camera: Camera? = null
    private lateinit var preview: SurfaceView
    private lateinit var picture: ImageView
    private lateinit var status: TextView
    private lateinit var save: Button
    private val handler = Handler(Looper.getMainLooper())
    private var jpeg: ByteArray? = null
    private var started = false
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) startPreview() else fail(getString(R.string.feature_camera_permission))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        val frame = FrameLayout(this)
        preview = SurfaceView(this)
        frame.addView(preview)
        picture =
            ImageView(this).apply {
                setBackgroundColor(Color.BLACK)
                visibility = View.GONE
            }
        frame.addView(picture)
        preview.holder.addCallback(this)
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(0xBB101018.toInt())
                setPadding(24, 36, 24, 120)
            }
        status =
            TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 20f
                setText(R.string.feature_camera_starting)
            }
        panel.addView(status)
        val row = LinearLayout(this)
        row.addView(
            Button(this).apply {
                setText(R.string.feature_cancel)
                setOnClickListener { finish() }
            }
        )
        save =
            Button(this).apply {
                setText(R.string.feature_camera_save)
                visibility = View.GONE
                setOnClickListener { savePhoto() }
            }
        row.addView(save)
        panel.addView(row)
        frame.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(frame)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            permission.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        if (!unlocked()) {
            finish()
            return
        }
        startPreview()
    }

    override fun onPause() {
        releaseCamera()
        if (started) finish()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        jpeg = null
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        startPreview()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        releaseCamera()
    }

    private fun releaseCamera() {
        handler.removeCallbacksAndMessages(null)
        camera?.release()
        camera = null
    }

    private fun fail(message: String) {
        releaseCamera()
        status.text = message
    }

    private fun startPreview() {
        if (
            started ||
                !isResumed ||
                !preview.holder.surface.isValid ||
                checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        )
            return
        started = true
        try {
            val front = intent.getBooleanExtra("front", false)
            val info = Camera.CameraInfo()
            val id =
                (0 until Camera.getNumberOfCameras()).first {
                    Camera.getCameraInfo(it, info)
                    info.facing ==
                        if (front) Camera.CameraInfo.CAMERA_FACING_FRONT
                        else Camera.CameraInfo.CAMERA_FACING_BACK
                }
            val cam = Camera.open(id)
            camera = cam
            cam.setDisplayOrientation(
                if (front) (360 - info.orientation) % 360 else info.orientation
            )
            val p = cam.parameters
            val size =
                p.supportedPictureSizes.filter { it.width <= 4096 }.maxByOrNull { it.width }
                    ?: p.pictureSize
            p.setPictureSize(size.width, size.height)
            val ratio = size.width.toFloat() / size.height
            val viewSize =
                p.supportedPreviewSizes.minBy {
                    kotlin.math.abs(it.width.toFloat() / it.height - ratio) * 10000 +
                        kotlin.math.abs(it.width - 1440)
                }
            p.setPreviewSize(viewSize.width, viewSize.height)
            if (p.supportedFocusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            p.setRotation(info.orientation)
            cam.parameters = p
            preview.layoutParams =
                FrameLayout.LayoutParams(-1, (preview.width * ratio).toInt(), Gravity.CENTER)
            cam.setPreviewDisplay(preview.holder)
            cam.startPreview()
            fun tick(n: Int) {
                if (camera !== cam) return
                if (n > 0) {
                    status.text =
                        resources.getQuantityString(R.plurals.feature_camera_countdown, n, n)
                    handler.postDelayed({ tick(n - 1) }, 1000)
                } else {
                    status.setText(R.string.feature_camera_busy)
                    handler.postDelayed({ fail(getString(R.string.feature_camera_timeout)) }, 8000)
                    try {
                        cam.takePicture(null, null) { bytes, _ ->
                            if (camera === cam) {
                                handler.removeCallbacksAndMessages(null)
                                if (bytes == null || bytes.isEmpty()) {
                                    fail(getString(R.string.feature_camera_empty))
                                    return@takePicture
                                }
                                releaseCamera()
                                if (identify) {
                                    scope.launch {
                                        val image =
                                            withContext(Dispatchers.Default) {
                                                runCatching {
                                                        VisionBitmaps.decode(
                                                            android.graphics.ImageDecoder
                                                                .createSource(
                                                                    java.nio.ByteBuffer.wrap(bytes)
                                                                )
                                                        )
                                                    }
                                                    .getOrNull()
                                            }
                                        if (image == null) fail(getString(R.string.vision_failed))
                                        else if (!isFinishing && isResumed && unlocked()) {
                                            setContent {
                                                ToolTheme { VisionEditor(image, false, ::finish) }
                                            }
                                        }
                                    }
                                    return@takePicture
                                }
                                jpeg = bytes
                                scope.launch {
                                    val bitmap =
                                        withContext(Dispatchers.Default) {
                                            runCatching {
                                                    val source =
                                                        android.graphics.ImageDecoder.createSource(
                                                            java.nio.ByteBuffer.wrap(bytes)
                                                        )
                                                    android.graphics.ImageDecoder.decodeBitmap(
                                                        source
                                                    ) { decoder, info, _ ->
                                                        decoder.setTargetSampleSize(
                                                            maxOf(1, info.size.width / 1080)
                                                        )
                                                    }
                                                }
                                                .getOrNull()
                                        }
                                    if (bitmap != null) {
                                        picture.setImageBitmap(bitmap)
                                        picture.visibility = View.VISIBLE
                                    }
                                }
                                status.setText(R.string.feature_camera_preview)
                                save.visibility = View.VISIBLE
                            }
                        }
                    } catch (e: Exception) {
                        fail(getString(R.string.feature_camera_failed))
                    }
                }
            }
            if (identify) {
                status.setText(R.string.vision_shutter_hint)
                save.setText(R.string.vision_shutter)
                save.visibility = View.VISIBLE
                save.setOnClickListener {
                    if (camera === cam && isResumed && unlocked()) {
                        save.visibility = View.GONE
                        tick(0)
                    }
                }
            } else tick(3)
        } catch (e: Exception) {
            fail(getString(R.string.feature_camera_unavailable))
        }
    }

    private fun savePhoto() {
        val data = jpeg ?: return
        save.isEnabled = false
        scope.launch {
            val saved =
                withContext(Dispatchers.IO) {
                    runCatching {
                            val values =
                                ContentValues().apply {
                                    put(
                                        MediaStore.Images.Media.DISPLAY_NAME,
                                        "uwu_${System.currentTimeMillis()}.jpg",
                                    )
                                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                                    put(MediaStore.Images.Media.IS_PENDING, 1)
                                }
                            val uri =
                                checkNotNull(
                                    contentResolver.insert(
                                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                        values,
                                    )
                                )
                            try {
                                checkNotNull(contentResolver.openOutputStream(uri)).use {
                                    it.write(data)
                                }
                                values.clear()
                                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                                check(contentResolver.update(uri, values, null, null) == 1)
                            } catch (e: Exception) {
                                contentResolver.delete(uri, null, null)
                                throw e
                            }
                        }
                        .isSuccess
                }
            if (saved) {
                Toast.makeText(
                        this@PhotoActivity,
                        R.string.feature_camera_saved,
                        Toast.LENGTH_SHORT,
                    )
                    .show()
                finish()
            } else {
                status.setText(R.string.feature_camera_save_failed)
                save.isEnabled = true
            }
        }
    }
}
