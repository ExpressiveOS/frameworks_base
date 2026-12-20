/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.pie

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.hardware.input.InputManagerGlobal
import android.os.Bundle
import android.os.Handler
import android.os.RemoteException
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.WindowManager
import android.view.WindowManagerGlobal
import androidx.annotation.VisibleForTesting
import com.android.internal.util.ScreenshotHelper
import com.android.systemui.LauncherProxyService
import com.android.systemui.assist.AssistManager
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.policy.FlashlightController
import dagger.Lazy
import javax.inject.Inject

/** Executes [PieActionId] actions on behalf of [ExpressivePieController]. */
@SysUISingleton
open class PieActionExecutor @Inject constructor(
    @Application private val context: Context,
    @Main private val mainHandler: Handler,
    private val commandQueue: CommandQueue,
    private val flashlightController: FlashlightController,
    private val activityStarter: ActivityStarter,
    private val assistManager: Lazy<AssistManager>,
    private val launcherProxyService: LauncherProxyService,
) {
    private val screenshotHelper: ScreenshotHelper by lazy { ScreenshotHelper(context) }

    @VisibleForTesting
    internal var keyInjector: (Int) -> Unit = ::injectKeyInternal

    @VisibleForTesting
    internal var framePost: (Runnable) -> Unit = { task ->
        Choreographer.getInstance().postFrameCallback {
            mainHandler.postDelayed(task, SCREENSHOT_CAPTURE_DELAY_MS)
        }
    }

    @VisibleForTesting
    internal var screenshotHelperOverrideForTest: ScreenshotHelper? = null

    open fun execute(action: PieActionId) {
        when (action) {
            PieActionId.BACK -> keyInjector(KeyEvent.KEYCODE_BACK)
            PieActionId.HOME -> keyInjector(KeyEvent.KEYCODE_HOME)
            PieActionId.RECENTS -> triggerRecents()
            PieActionId.NOTIFICATIONS -> commandQueue.animateExpandNotificationsPanel()
            PieActionId.QS -> commandQueue.animateExpandSettingsPanel(null)
            PieActionId.FLASHLIGHT -> toggleFlashlight()
            PieActionId.SCREENSHOT -> triggerScreenshot()
            PieActionId.POWER_MENU -> showPowerMenu()
            PieActionId.ASSISTANT -> launchAssistant()
            PieActionId.CAMERA -> launchCamera()
        }
    }

    private fun triggerRecents() {
        val hasProxy = runCatching { launcherProxyService.proxy != null }.getOrDefault(false)
        if (hasProxy) {
            commandQueue.toggleRecentApps()
        } else {
            keyInjector(KeyEvent.KEYCODE_APP_SWITCH)
        }
    }

    private fun injectKeyInternal(keyCode: Int) {
        val downTime = SystemClock.uptimeMillis()
        val im = InputManagerGlobal.getInstance()
        val downEvent = KeyEvent(
            downTime,
            downTime,
            KeyEvent.ACTION_DOWN,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            KeyEvent.FLAG_FROM_SYSTEM,
            InputDevice.SOURCE_KEYBOARD,
        )
        val upEvent = KeyEvent(
            downTime,
            SystemClock.uptimeMillis(),
            KeyEvent.ACTION_UP,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            KeyEvent.FLAG_FROM_SYSTEM,
            InputDevice.SOURCE_KEYBOARD,
        )
        im.injectInputEvent(downEvent, InputManager.INJECT_INPUT_EVENT_MODE_ASYNC)
        im.injectInputEvent(upEvent, InputManager.INJECT_INPUT_EVENT_MODE_ASYNC)
    }

    private fun toggleFlashlight() {
        if (!flashlightController.hasFlashlight()) return
        flashlightController.setFlashlight(!flashlightController.isEnabled)
    }

    private fun triggerScreenshot() {
        // Wait for the next composited frame + settle delay so overlay detachment commits first.
        framePost(Runnable {
            try {
                (screenshotHelperOverrideForTest ?: screenshotHelper).takeScreenshot(
                    WindowManager.TAKE_SCREENSHOT_FULLSCREEN,
                    WindowManager.ScreenshotSource.SCREENSHOT_OTHER,
                    mainHandler,
                    null,
                )
            } catch (e: Exception) {
                Log.w(TAG, "ScreenshotHelper failed; falling back to SYSRQ", e)
                keyInjector(KeyEvent.KEYCODE_SYSRQ)
            }
        })
    }

    private fun showPowerMenu() {
        try {
            WindowManagerGlobal.getWindowManagerService()?.showGlobalActions()
        } catch (e: RemoteException) {
            Log.w(TAG, "Failed to show global actions", e)
        }
    }

    private fun launchAssistant() {
        try {
            assistManager.get().startAssist(Bundle())
        } catch (e: Exception) {
            Log.w(TAG, "AssistManager failed; falling back to KEYCODE_ASSIST", e)
            keyInjector(KeyEvent.KEYCODE_ASSIST)
        }
    }

    private fun launchCamera() {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activityStarter.postStartActivityDismissingKeyguard(intent, 0)
    }

    companion object {
        private const val TAG = "PieActionExecutor"
        private const val SCREENSHOT_CAPTURE_DELAY_MS = 50L
    }
}
