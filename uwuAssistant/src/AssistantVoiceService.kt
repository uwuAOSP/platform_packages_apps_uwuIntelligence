/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

class AssistantVoiceService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        setDisabledShowContext(
            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT
        )
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        showSession(Bundle(), 0)
    }
}

class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistantSession(this)
}

// A local Binder keeps the pending question out of parcelled extras and saved state.
// A remote caller cannot supply an instance of this class.
internal class UnlockRequest(question: String?) : Binder() {
    class Pending(val question: String?)

    private var pending: Pending? = Pending(question)

    fun take(): Pending? = pending.also { pending = null }

    companion object {
        const val KEY = "org.uwuaosp.assistant.UNLOCK"
    }
}

private class PanelOwner : SavedStateRegistryOwner, ViewModelStoreOwner {
    override val lifecycle = LifecycleRegistry(this)
    override val viewModelStore = ViewModelStore()
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = controller.savedStateRegistry

    init {
        controller.performAttach()
        controller.performRestore(null)
        lifecycle.currentState = Lifecycle.State.CREATED
    }
}

// A TYPE_VOICE_INTERACTION window sits above the live keyguard without occluding it.
// Never start an activity over the clock unless the user explicitly asks to authenticate.
private class AssistantSession(service: Context) : VoiceInteractionSession(service) {
    private val guard = context.getSystemService(KeyguardManager::class.java)!!
    private var useWindow = false
    private var handingOff = false
    private var panel: AssistantPanel? = null
    private var owner: PanelOwner? = null
    private var content: ComposeView? = null
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF || !guard.isKeyguardLocked) hide()
        }
    }

    init {
        // VoiceInteractionWindow attaches before onShow, including its initial IME policy.
        setTheme(R.style.AssistantSession)
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        useWindow = guard.isKeyguardLocked || guard.isDeviceLocked
        setUiEnabled(useWindow)
    }

    private fun openActivity(request: UnlockRequest? = null) {
        if (handingOff) return
        handingOff = true
        val intent = Intent(context, AssistantActivity::class.java).setAction(Intent.ACTION_ASSIST)
        if (request != null) {
            intent.putExtras(Bundle().apply { putBinder(UnlockRequest.KEY, request) })
        }
        try {
            startAssistantActivity(intent)
        } catch (e: IllegalStateException) {
            // The system can hide the session between the click and the activity launch.
            Log.w("AssistantSession", "Session ended before launching the assistant", e)
        } finally {
            hide()
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        releasePanel()
        handingOff = false
        if (!useWindow) {
            openActivity()
            return
        }
        val win = checkNotNull(window.window)
        win.addFlags(LayoutParams.FLAG_SECURE)
        win.setDecorFitsSystemWindows(false)
        val host = PanelOwner()
        owner = host
        win.decorView.setViewTreeLifecycleOwner(host)
        win.decorView.setViewTreeSavedStateRegistryOwner(host)
        win.decorView.setViewTreeViewModelStoreOwner(host)
        val active = AssistantPanel(context, host, host.lifecycle, win, ::hide) { question ->
            openActivity(UnlockRequest(question))
        }
        panel = active
        active.open(Intent(Intent.ACTION_ASSIST), context.packageName, true)
        active.resume()
        content = ComposeView(context).also { view ->
            view.setContent { active.Content() }
            setContentView(view)
        }
        host.lifecycle.currentState = Lifecycle.State.RESUMED
        context.registerReceiver(
            screen,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) },
            Context.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onBackPressed() {
        panel?.back?.invoke() ?: hide()
    }

    override fun onHide() {
        releasePanel()
        super.onHide()
    }

    override fun onDestroy() {
        releasePanel()
        super.onDestroy()
    }

    private fun releasePanel() {
        val host = owner ?: return
        context.unregisterReceiver(screen)
        host.lifecycle.currentState = Lifecycle.State.CREATED
        panel?.pause()
        content?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.disposeComposition()
        }
        content = null
        panel?.release()
        panel = null
        host.lifecycle.currentState = Lifecycle.State.DESTROYED
        host.viewModelStore.clear()
        owner = null
    }
}
