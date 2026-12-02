/*
 * Copyright (C) 2019-2024 crDroid Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui

import android.app.ActivityTaskManager
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView
import android.window.TaskFpsCallback
import androidx.core.graphics.ColorUtils
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.res.R
import com.android.systemui.shared.system.TaskStackChangeListener
import com.android.systemui.shared.system.TaskStackChangeListeners
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class FPSInfoService @Inject constructor(
    private val wakefulnessLifecycle: WakefulnessLifecycle,
    @Main private val handler: Handler
) : Service() {

    private lateinit var coroutineScope: CoroutineScope
    private var windowManager: WindowManager? = null
    private lateinit var fpsInfoView: TextView
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private var initFailed = false

    private var fpsReadJob: Job? = null
    private var observerRegistered = false
    private var taskStackRegistered = false
    private var sysfsFile: RandomAccessFile? = null
    private var useSysfs = false
    private var fpsNodePath: String = ""

    private var activeTaskId: Int = -1
    private var fpsCallbackRegistered = false

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        privateFlags = privateFlags or WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
    }

    private val taskFpsCallback = object : TaskFpsCallback() {
        override fun onFpsReported(fps: Float) {
            val rounded = if (fps.isFinite() && fps >= 0f) fps.roundToInt() else 0
            handler.post {
                if (::fpsInfoView.isInitialized && fpsInfoView.parent != null) {
                    fpsInfoView.text = getString(R.string.fps_text_placeholder, rounded)
                    fpsInfoView.visibility = View.VISIBLE
                }
            }
        }
    }

    private val taskStackChangeListener = object : TaskStackChangeListener {
        override fun onTaskStackChanged() {
            if (!useSysfs && isDeviceAwake()) {
                refreshTrackedTaskFps()
            }
        }
    }

    private val wakefulnessObserver = object : WakefulnessLifecycle.Observer {
        override fun onStartedGoingToSleep() {
            stopReading()
        }

        override fun onStartedWakingUp() {
            startReading()
        }
    }

    override fun onCreate() {
        super.onCreate()
        coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val wm = getSystemService(WindowManager::class.java)
        if (wm == null) {
            Log.e(TAG, "WindowManager unavailable")
            initFailed = true
            stopSelf()
            return
        }
        windowManager = wm
        lastOrientation = resources.configuration.orientation
        layoutParams.y = getTopInset()

        fpsInfoView = TextView(this).apply {
            text = getString(R.string.fps_text_placeholder, 0)
            setBackgroundColor(ColorUtils.setAlphaComponent(Color.BLACK, BACKGROUND_ALPHA))
            setTextColor(Color.WHITE)
            val padding = resources.getDimensionPixelSize(R.dimen.fps_info_text_padding)
            setPadding(padding, padding, padding, padding)
        }

        fpsNodePath = getString(R.string.config_fpsInfoSysNode)
        if (fpsNodePath.isNotBlank()) {
            val file = File(fpsNodePath)
            if (file.exists() && file.canRead()) {
                try {
                    sysfsFile = RandomAccessFile(fpsNodePath, "r")
                    useSysfs = true
                } catch (e: IOException) {
                    Log.w(TAG, "Sysfs node $fpsNodePath unreadable, using TaskFpsCallback: ${e.message}")
                    useSysfs = false
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (initFailed) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!observerRegistered) {
            wakefulnessLifecycle.addObserver(wakefulnessObserver)
            observerRegistered = true
        }
        if (isDeviceAwake()) {
            startReading()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (initFailed) return
        if (lastOrientation != newConfig.orientation) {
            lastOrientation = newConfig.orientation
            layoutParams.y = getTopInset()
            if (::fpsInfoView.isInitialized && fpsInfoView.parent != null) {
                runCatching { windowManager?.updateViewLayout(fpsInfoView, layoutParams) }
            }
        }
    }

    private fun isDeviceAwake(): Boolean {
        val state = wakefulnessLifecycle.wakefulness
        return state == WakefulnessLifecycle.WAKEFULNESS_AWAKE ||
            state == WakefulnessLifecycle.WAKEFULNESS_WAKING
    }

    private fun getTopInset(): Int {
        val wm = windowManager ?: return 0
        return wm.currentWindowMetrics
            .windowInsets.getInsets(WindowInsets.Type.statusBars()).top
    }

    private fun startReading() {
        if (initFailed || !::fpsInfoView.isInitialized) return
        val wm = windowManager ?: return
        if (fpsInfoView.parent == null) {
            runCatching { wm.addView(fpsInfoView, layoutParams) }
        }
        if (useSysfs) {
            fpsReadJob?.cancel()
            fpsReadJob = coroutineScope.launch {
                while (isActive) {
                    val fps = measureSysfsFps()
                    handler.post {
                        if (fpsInfoView.parent != null) {
                            fpsInfoView.text = getString(R.string.fps_text_placeholder, fps)
                            fpsInfoView.visibility = View.VISIBLE
                        }
                    }
                    delay(FPS_MEASURE_INTERVAL_DEFAULT)
                }
            }
        } else {
            if (!taskStackRegistered) {
                TaskStackChangeListeners.getInstance().registerTaskStackListener(taskStackChangeListener)
                taskStackRegistered = true
            }
            refreshTrackedTaskFps()
        }
    }

    private fun refreshTrackedTaskFps() {
        coroutineScope.launch {
            val focusedTaskId = runCatching {
                ActivityTaskManager.getService().focusedRootTaskInfo?.taskId ?: -1
            }.getOrDefault(-1)
            handler.post {
                if (!isDeviceAwake() || !::fpsInfoView.isInitialized || fpsInfoView.parent == null) {
                    return@post
                }
                if (focusedTaskId < 0) return@post
                if (focusedTaskId == activeTaskId && fpsCallbackRegistered) return@post
                unregisterTaskFpsCallbackLocked()
                val wm = windowManager ?: return@post
                runCatching {
                    wm.registerTaskFpsCallback(focusedTaskId, mainExecutor, taskFpsCallback)
                    activeTaskId = focusedTaskId
                    fpsCallbackRegistered = true
                }.onFailure { e ->
                    Log.w(TAG, "registerTaskFpsCallback($focusedTaskId) failed: ${e.message}")
                    activeTaskId = -1
                    fpsCallbackRegistered = false
                }
            }
        }
    }

    private fun unregisterTaskFpsCallbackLocked() {
        if (fpsCallbackRegistered) {
            runCatching { windowManager?.unregisterTaskFpsCallback(taskFpsCallback) }
            fpsCallbackRegistered = false
        }
        activeTaskId = -1
    }

    private fun stopReading() {
        fpsReadJob?.cancel()
        fpsReadJob = null
        if (taskStackRegistered) {
            TaskStackChangeListeners.getInstance().unregisterTaskStackListener(taskStackChangeListener)
            taskStackRegistered = false
        }
        unregisterTaskFpsCallbackLocked()
        removeFpsViewIfNeeded()
    }

    private fun removeFpsViewIfNeeded() {
        if (::fpsInfoView.isInitialized && fpsInfoView.parent != null) {
            runCatching { windowManager?.removeViewImmediate(fpsInfoView) }
        }
    }

    private fun measureSysfsFps(): Int {
        val file = sysfsFile ?: return 0
        val measuredFps: String? = try {
            file.seek(0L)
            file.readLine()
        } catch (e: IOException) {
            null
        }
        if (measuredFps.isNullOrBlank()) return 0
        val fpsValue = measuredFps.trim().let {
            if (it.contains(": ")) it.split("\\s+".toRegex()).getOrNull(1) ?: it else it
        }.toFloatOrNull()
        return fpsValue?.roundToInt() ?: 0
    }

    override fun onDestroy() {
        stopReading()
        if (::coroutineScope.isInitialized) {
            coroutineScope.cancel()
        }
        try {
            sysfsFile?.close()
        } catch (_: IOException) {}
        sysfsFile = null
        if (observerRegistered) {
            wakefulnessLifecycle.removeObserver(wakefulnessObserver)
            observerRegistered = false
        }
        removeFpsViewIfNeeded()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        private const val TAG = "FPSInfoService"
        private const val FPS_MEASURE_INTERVAL_DEFAULT = 1000L
        private const val BACKGROUND_ALPHA = 120
    }
}
