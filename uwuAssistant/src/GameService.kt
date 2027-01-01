/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun GameControls(provider: Provider) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) { Text(stringResource(R.string.feature_game_enable)) }
    if (open) GameConsent(provider, null, { true }) { open = false }
}

@Composable
internal fun GameConsent(
    provider: Provider,
    selected: GameMode?,
    ready: () -> Boolean,
    cancel: () -> Unit,
) {
    val context = LocalContext.current
    var mode by remember(selected) { mutableStateOf(selected ?: GameMode.WAR) }
    fun start(preview: Boolean) {
        val service = GameService.connected
        if (service == null) {
            cancel()
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } else if (ready() && service.begin(mode, preview)) {
            (context as android.app.Activity).finish()
        } else {
            Toast.makeText(context, R.string.feature_game_open_failed, Toast.LENGTH_SHORT).show()
        }
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(selected?.titleRes ?: R.string.feature_game_select)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (selected == null)
                    GameMode.entries.forEach { item ->
                        TextButton({ mode = item }) {
                            Text((if (mode == item) "✓ " else "") + stringResource(item.titleRes))
                        }
                    }
                Text(stringResource(R.string.feature_game_consent, provider.url, provider.model))
            }
        },
        confirmButton = {
            TextButton({ start(false) }) {
                Text(
                    stringResource(
                        if (GameService.connected == null) R.string.feature_game_accessibility
                        else R.string.feature_game_accept
                    )
                )
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                TextButton(cancel) { Text(stringResource(R.string.feature_cancel)) }
                if (GameService.connected != null) {
                    TextButton({ start(true) }) {
                        Text(stringResource(R.string.feature_game_preview))
                    }
                }
            }
        },
    )
}

class GameService : AccessibilityService() {
    companion object {
        internal var connected by mutableStateOf<GameService?>(null)
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var badge: Button? = null
    private val wm
        get() = getSystemService(WindowManager::class.java)!!

    private data class Target(val id: Int, val pkg: String, val bounds: Rect)

    private var pinned: Target? = null

    override fun onServiceConnected() {
        connected = this
    }

    override fun onInterrupt() {
        stop()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (connected === this) connected = null
        stop()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        stop()
        scope.cancel()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val old = pinned ?: return
        if (target() != old) {
            stop()
            Toast.makeText(this, R.string.feature_game_window_changed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun target(): Target? {
        if (
            !getSystemService(PowerManager::class.java)!!.isInteractive ||
                getSystemService(KeyguardManager::class.java)!!.isDeviceLocked
        )
            return null
        val window =
            windows.firstOrNull {
                it.isActive &&
                    it.isFocused &&
                    it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.displayId == Display.DEFAULT_DISPLAY
            } ?: return null
        val root = window.root ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (GameMode.entries.none { pkg in it.packages }) return null
        var remaining = 100
        fun blocked(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (--remaining < 0 || depth > 18 || node.isEditable || node.isPassword) return true
            if (node.className?.toString() == "android.webkit.WebView") return true
            if (GameGuard.sensitive(node.text) || GameGuard.sensitive(node.contentDescription))
                return true
            return (0 until node.childCount).any { index ->
                node.getChild(index)?.let { blocked(it, depth + 1) } ?: true
            }
        }
        if (blocked(root, 0)) return null
        val bounds = Rect().also { window.getBoundsInScreen(it) }
        if (bounds.width() <= bounds.height() || bounds != wm.currentWindowMetrics.bounds)
            return null
        return Target(window.id, pkg, bounds)
    }

    private fun signedGame(pkg: String): Boolean {
        if (pkg != "com.miHoYo.hkrpg") return true
        // CN official Android distribution. PackageManager also checks signing history.
        val digest = "5100736054e8cb15f053fff63ca5c1bad96b0d71e0436c43dfa43b88536a6ba3"
        val bytes = ByteArray(32) { digest.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        return packageManager.hasSigningCertificate(pkg, bytes, PackageManager.CERT_INPUT_SHA256)
    }

    private fun stop() {
        pinned = null
        job?.cancel()
        job = null
        badge?.let { wm.removeViewImmediate(it) }
        badge = null
    }

    internal fun begin(mode: GameMode, preview: Boolean): Boolean {
        stop()
        val button =
            Button(this).apply {
                setText(R.string.feature_game_stop)
                setOnClickListener { stop() }
                filterTouchesWhenObscured = true
            }
        val params =
            WindowManager.LayoutParams(
                    -2,
                    -2,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT,
                )
                .apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        if (runCatching { wm.addView(button, params) }.isFailure) return false
        badge = button
        job =
            scope.launch {
                try {
                    delay(1000)
                    val game = target()
                    if (game == null || game.pkg !in mode.packages || !signedGame(game.pkg)) {
                        Toast.makeText(
                                this@GameService,
                                R.string.feature_game_fullscreen,
                                Toast.LENGTH_LONG,
                            )
                            .show()
                        return@launch
                    }
                    pinned = game
                    val reason = withTimeout(1200000) { play(game, mode, button, preview) }
                    Toast.makeText(this@GameService, reason, Toast.LENGTH_LONG).show()
                } catch (e: TimeoutCancellationException) {
                    Toast.makeText(
                            this@GameService,
                            R.string.feature_game_timeout,
                            Toast.LENGTH_SHORT,
                        )
                        .show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProviderError) {
                    Toast.makeText(
                            this@GameService,
                            getString(R.string.feature_game_http_error, e.status),
                            Toast.LENGTH_LONG,
                        )
                        .show()
                } catch (e: java.net.SocketTimeoutException) {
                    Toast.makeText(
                            this@GameService,
                            R.string.feature_game_vision_timeout,
                            Toast.LENGTH_LONG,
                        )
                        .show()
                } catch (e: Exception) {
                    Toast.makeText(
                            this@GameService,
                            R.string.feature_game_vision_error,
                            Toast.LENGTH_LONG,
                        )
                        .show()
                } finally {
                    if (badge === button) stop()
                }
            }
        return true
    }

    private suspend fun capture(id: Int): Bitmap =
        withTimeout(4000) {
            suspendCancellableCoroutine { c ->
                takeScreenshotOfWindow(
                    id,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onFailure(errorCode: Int) {
                            c.cancelWithFailure()
                        }

                        override fun onSuccess(screenshot: ScreenshotResult) {
                            screenshot.hardwareBuffer.use { buffer ->
                                if (!c.isActive) return
                                val image =
                                    runCatching {
                                            Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                                ?.copy(Bitmap.Config.ARGB_8888, false)
                                        }
                                        .getOrNull()
                                if (image == null) c.cancelWithFailure() else c.resume(image)
                            }
                        }
                    },
                )
            }
        }

    private fun CancellableContinuation<Bitmap>.cancelWithFailure() {
        resumeWith(Result.failure(IllegalStateException()))
    }

    private fun fingerprint(image: Bitmap): IntArray =
        IntArray(32 * 18) { i ->
            image.getPixel(
                (2 * (i % 32) + 1) * image.width / 64,
                (2 * (i / 32) + 1) * image.height / 36,
            )
        }

    private suspend fun play(
        game: Target,
        mode: GameMode,
        button: Button,
        preview: Boolean,
    ): String {
        val provider = Provider(this)
        val session = UUID.randomUUID().toString()
        var last: Move? = null
        val guard = GameGuard()
        val start = SystemClock.elapsedRealtime()
        repeat(120) { step ->
            check(target() == game)
            button.text =
                if (preview) getString(R.string.feature_game_stop_preview)
                else getString(R.string.feature_game_stop_step, step + 1)
            val image = capture(game.id)
            if (target() != game) {
                image.recycle()
                return getString(R.string.feature_game_window_changed)
            }
            val before = fingerprint(image)
            val reply =
                withContext(Dispatchers.IO) {
                    val jpeg = ByteArrayOutputStream()
                    try {
                        require(
                            image.width == game.bounds.width() &&
                                image.height == game.bounds.height()
                        )
                        val small =
                            Bitmap.createScaledBitmap(
                                image,
                                1280,
                                1280 * image.height / image.width,
                                true,
                            )
                        try {
                            // Cover the usual UID positions before encoding the frame.
                            val cleaned = small.copy(Bitmap.Config.ARGB_8888, true)
                            try {
                                val canvas = Canvas(cleaned)
                                val paint = Paint().apply { color = Color.BLACK }
                                val h = cleaned.height.toFloat()
                                for (x in listOf(0f, 1040f)) canvas.drawRect(
                                    x,
                                    h * .944f,
                                    x + 240,
                                    h,
                                    paint,
                                )
                                check(cleaned.compress(Bitmap.CompressFormat.JPEG, 82, jpeg))
                            } finally {
                                cleaned.recycle()
                            }
                        } finally {
                            if (small !== image) small.recycle()
                        }
                    } finally {
                        image.recycle()
                    }
                    val url =
                        "data:image/jpeg;base64," +
                            Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP)
                    val prompt =
                        getString(
                            R.string.prompt_game,
                            getString(mode.titleRes),
                            getString(mode.strategyRes),
                            mode.name,
                            last,
                        )
                    val content =
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("type", "image_url")
                                    .put("image_url", JSONObject().put("url", url))
                            )
                    ensureActive()
                    RequestCall.run { call ->
                        provider.complete(
                            session,
                            JSONArray()
                                .put(JSONObject().put("role", "system").put("content", prompt))
                                .put(JSONObject().put("role", "user").put("content", content)),
                            call,
                        )
                    }
                }
            val decision = mode.decode(reply)
            if (preview) {
                return when {
                    decision != null ->
                        getString(R.string.feature_game_preview_detected, getString(mode.titleRes))
                    runCatching { JSONObject(reply).optString("action") }.getOrNull() == "stop" ->
                        getString(R.string.feature_game_preview_stopped)
                    else -> getString(R.string.feature_game_invalid_response)
                }
            }
            val move = decision ?: return getString(R.string.feature_game_unsafe)
            if (guard.block(move)) return getString(R.string.feature_game_no_progress)
            if (move.type != "wait") {
                check(target() == game && SystemClock.elapsedRealtime() - start < 1200000)
                val current = capture(game.id)
                val after =
                    try {
                        fingerprint(current)
                    } finally {
                        current.recycle()
                    }
                val changed =
                    before.indices.count { i ->
                        val a = before[i]
                        val b = after[i]
                        kotlin.math.abs(Color.red(a) - Color.red(b)) +
                            kotlin.math.abs(Color.green(a) - Color.green(b)) +
                            kotlin.math.abs(Color.blue(a) - Color.blue(b)) > 100
                    }
                if (changed > before.size / 5) {
                    delay(800)
                    return@repeat
                }
                check(target() == game)
                perform(move, game.bounds)
            }
            last = move
            delay(if (move.type == "wait") 3000 else 1200)
        }
        return getString(R.string.feature_game_limit)
    }

    private suspend fun perform(move: Move, b: Rect) {
        fun x(v: Int) = b.left + b.width() * v / 1000f
        fun y(v: Int) = b.top + b.height() * v / 1000f
        val drag = move.type == "drag"
        val path =
            Path().apply {
                moveTo(x(move.x), y(move.y))
                if (drag) lineTo(x(move.toX), y(move.toY))
            }
        val gesture =
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, if (drag) 450L else 70L))
                .build()
        withTimeout(2000) {
            suspendCancellableCoroutine<Unit> { c ->
                check(
                    dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription) {
                                c.resume(Unit)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription) {
                                c.resumeWith(Result.failure(IllegalStateException()))
                            }
                        },
                        null,
                    )
                )
            }
        }
    }
}
