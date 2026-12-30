/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.text.InputType
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import kotlin.coroutines.resume
import kotlinx.coroutines.*

// This path ends at recipient selection. No message text or send action is available here.
internal class WeChatPicker(
    private val service: AccessibilityService,
    private val id: Int,
    private val active: () -> Boolean,
) {
    private val dp = service.resources.displayMetrics.density
    private val bounds =
        service
            .getSystemService(android.view.WindowManager::class.java)!!
            .maximumWindowMetrics
            .bounds

    private fun checkPage() {
        check(
            active() &&
                bounds.left == 0 &&
                bounds.top == 0 &&
                bounds.height() > bounds.width() &&
                bounds.width() / dp in 320f..600f
        )
        val window = service.windows.single { it.id == id && it.isActive && it.isFocused }
        check(Rect().also { window.getBoundsInScreen(it) } == bounds)
    }

    private suspend fun locate(query: String?): PickerBox? {
        checkPage()
        val keyboard =
            service.windows
                .filter {
                    it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.displayId == 0
                }
                .minOfOrNull { window -> Rect().also { window.getBoundsInScreen(it) }.top }
                ?: bounds.bottom
        val bitmap =
            withTimeout(2500) {
                suspendCancellableCoroutine<Bitmap?> { c ->
                    service.takeScreenshotOfWindow(
                        id,
                        service.mainExecutor,
                        object : AccessibilityService.TakeScreenshotCallback {
                            override fun onFailure(errorCode: Int) {
                                c.resume(null)
                            }

                            override fun onSuccess(
                                screenshot: AccessibilityService.ScreenshotResult
                            ) {
                                screenshot.hardwareBuffer.use { buffer ->
                                    if (!c.isActive) return
                                    val image =
                                        runCatching {
                                                val wrapped =
                                                    Bitmap.wrapHardwareBuffer(
                                                        buffer,
                                                        screenshot.colorSpace,
                                                    ) ?: return@runCatching null
                                                try {
                                                    wrapped.copy(Bitmap.Config.ARGB_8888, false)
                                                } finally {
                                                    wrapped.recycle()
                                                }
                                            }
                                            .getOrNull()
                                    c.resume(image) { _, value, _ -> value?.recycle() }
                                }
                            }
                        },
                    )
                }
            } ?: error("capture")
        try {
            checkPage()
            check(bitmap.width == bounds.width() && bitmap.height == bounds.height())
            return withContext(Dispatchers.Default) {
                val text = PickerText(bitmap, dp)
                if (query == null) text.search() else text.result(query, keyboard)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun tap(box: PickerBox) {
        currentCoroutineContext().ensureActive()
        checkPage()
        val path = Path().apply { moveTo(box.cx.toFloat(), box.cy.toFloat()) }
        val gesture =
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 55))
                .build()
        withTimeout(1800) {
            suspendCancellableCoroutine<Unit> { c ->
                check(
                    service.dispatchGesture(
                        gesture,
                        object : AccessibilityService.GestureResultCallback() {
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

    private fun editor(
        expected: String
    ): android.accessibilityservice.InputMethod.AccessibilityInputConnection? {
        checkPage()
        val method = service.inputMethod ?: return null
        val info = method.currentInputEditorInfo ?: return null
        if (!method.currentInputStarted || info.packageName != WECHAT) return null
        val hint = info.hintText?.toString()
        check(
            (hint == "搜索" || hint == "Search") &&
                info.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEARCH &&
                info.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION) ==
                    InputType.TYPE_CLASS_TEXT
        )
        val connection = method.currentInputConnection ?: return null
        val value = connection.getSurroundingText(65, 65, 0) ?: return null
        check(
            value.text.toString() == expected &&
                value.selectionStart == expected.length &&
                value.selectionEnd == expected.length &&
                value.offset == 0
        )
        checkPage()
        check(method.currentInputEditorInfo === info)
        return connection
    }

    suspend fun select(query: String): String {
        val failed = service.getString(R.string.task_picker_unverified)
        val flag = AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
        var requested = false
        try {
            val hint = locate(null) ?: return failed
            delay(450)
            if (locate(null) != hint) return failed
            checkPage()
            check(service.serviceInfo.flags and flag == 0)
            requested = true
            service.serviceInfo = service.serviceInfo.apply { flags = flags or flag }
            tap(hint)
            delay(650)
            val connection =
                withTimeoutOrNull(2300) {
                    var editor = editor("")
                    while (editor == null) {
                        delay(150)
                        editor = editor("")
                    }
                    editor
                } ?: return service.getString(R.string.task_picker_input_failed)
            connection.commitText(query, 1, null)
            delay(950)
            if (editor(query) == null) return failed
            val manual = service.getString(R.string.task_picker_ambiguous)
            val target =
                locate(query)
                    ?: run {
                        delay(1700)
                        if (editor(query) == null) return manual
                        locate(query) ?: return manual
                    }
            delay(720)
            if (editor(query) == null || locate(query) != target || editor(query) == null)
                return manual
            service.serviceInfo = service.serviceInfo.apply { flags = flags and flag.inv() }
            requested = false
            tap(target)
            return service.getString(R.string.task_picker_selected)
        } catch (_: TimeoutCancellationException) {
            return failed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return failed
        } finally {
            if (requested)
                service.serviceInfo = service.serviceInfo.apply { flags = flags and flag.inv() }
        }
    }
}
