/*
 * Copyright (C) 2019-2025 crDroid Android Project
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
import androidx.core.graphics.ColorUtils
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.res.R
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class CPUInfoService @Inject constructor(
    private val wakefulnessLifecycle: WakefulnessLifecycle,
    @Main private val handler: Handler
) : Service() {

    private var windowManager: WindowManager? = null
    private lateinit var cpuInfoView: TextView
    private var lastOrientation: Int = Configuration.ORIENTATION_UNDEFINED
    private lateinit var coroutineScope: CoroutineScope
    private var initFailed = false

    private var readJob: Job? = null
    private var observerRegistered = false
    private var cpuTempDivider = 1000
    private var cpuTempSensor = ""
    private var cpuDisplayString = ""

    private val fileMap = mutableMapOf<String, RandomAccessFile>()

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        privateFlags = privateFlags or WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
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

        cpuTempDivider = resources.getInteger(R.integer.config_cpuTempDivider).coerceAtLeast(1)
        cpuTempSensor = getString(R.string.config_cpuTempSensor)
        cpuDisplayString = getString(R.string.config_displayCpus)

        cpuInfoView = TextView(this).apply {
            setBackgroundColor(ColorUtils.setAlphaComponent(Color.BLACK, BACKGROUND_ALPHA))
            setTextColor(Color.WHITE)
            val padding = resources.getDimensionPixelSize(R.dimen.fps_info_text_padding)
            setPadding(padding, padding, padding, padding)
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
            if (::cpuInfoView.isInitialized && cpuInfoView.parent != null) {
                runCatching { windowManager?.updateViewLayout(cpuInfoView, layoutParams) }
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

    private fun parseCpuList(displayCpus: String): List<String> {
        return if (displayCpus.isNotBlank()) {
            displayCpus.split(",").map { it.trim() }.filter { it.toIntOrNull() != null }
        } else {
            val path = "/sys/devices/system/cpu/present"
            val range = try {
                File(path).bufferedReader().use { it.readLine() }
            } catch (e: IOException) {
                null
            } ?: return listOf("0")

            when {
                range.contains("-") -> {
                    val bounds = range.split("-").mapNotNull { it.trim().toIntOrNull() }
                    if (bounds.size == 2 && bounds[0] <= bounds[1]) {
                        (bounds[0]..bounds[1]).map { it.toString() }
                    } else {
                        listOf("0")
                    }
                }
                range.contains(",") -> {
                    range.split(",").map { it.trim() }.filter { it.toIntOrNull() != null }
                }
                else -> listOf("0")
            }
        }
    }

    private fun startReading() {
        if (initFailed || !::cpuInfoView.isInitialized) return
        val wm = windowManager ?: return
        readJob?.cancel()
        if (cpuInfoView.parent == null) {
            runCatching { wm.addView(cpuInfoView, layoutParams) }
        }
        readJob = coroutineScope.launch {
            val cpus = parseCpuList(cpuDisplayString)
            while (isActive) {
                val builder = StringBuilder()
                val rawTemp = if (cpuTempSensor.isNotBlank()) {
                    readLineIsolated(cpuTempSensor)?.trim()?.toIntOrNull()
                } else {
                    null
                }
                if (rawTemp != null) {
                    val effectiveDivider = if (cpuTempDivider == 1 && rawTemp > 1000) {
                        1000
                    } else {
                        cpuTempDivider
                    }
                    builder.append("Temp: ${rawTemp / effectiveDivider}°C\n")
                }

                cpus.forEach { cpu ->
                    val freqPath = "/sys/devices/system/cpu/cpu$cpu/cpufreq/scaling_cur_freq"
                    val govPath = "/sys/devices/system/cpu/cpu$cpu/cpufreq/scaling_governor"
                    val freq = readLineIsolated(freqPath)?.trim()?.toIntOrNull()?.div(1000) ?: 0
                    val gov = readLineIsolated(govPath)?.trim() ?: "N/A"
                    if (freq > 0) {
                        builder.append("cpu$cpu: $gov ${freq}MHz\n")
                    } else {
                        builder.append("cpu$cpu: offline\n")
                    }
                }

                val output = builder.toString().trim()
                handler.post {
                    if (cpuInfoView.parent != null) {
                        cpuInfoView.text = output
                        cpuInfoView.visibility = View.VISIBLE
                    }
                }
                delay(MEASURE_INTERVAL_DEFAULT)
            }
        }
    }

    private fun stopReading() {
        readJob?.cancel()
        readJob = null
        removeViewIfNeeded()
    }

    private fun removeViewIfNeeded() {
        if (::cpuInfoView.isInitialized && cpuInfoView.parent != null) {
            runCatching { windowManager?.removeViewImmediate(cpuInfoView) }
        }
    }

    private fun readLineIsolated(path: String): String? {
        if (path.isBlank()) return null
        var file = fileMap[path]
        if (file == null) {
            file = try {
                RandomAccessFile(path, "r").also { fileMap[path] = it }
            } catch (_: IOException) {
                return null
            } catch (_: SecurityException) {
                return null
            }
        }
        return try {
            file.seek(0L)
            file.readLine()
        } catch (_: IOException) {
            // Core may have hotplugged offline; drop handle so we lazily reopen when back online
            try { file.close() } catch (_: IOException) {}
            fileMap.remove(path)
            null
        }
    }

    override fun onDestroy() {
        stopReading()
        if (::coroutineScope.isInitialized) {
            coroutineScope.cancel()
        }
        fileMap.values.forEach {
            try { it.close() } catch (_: IOException) {}
        }
        fileMap.clear()
        if (observerRegistered) {
            wakefulnessLifecycle.removeObserver(wakefulnessObserver)
            observerRegistered = false
        }
        removeViewIfNeeded()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        private const val TAG = "CPUInfoService"
        private const val MEASURE_INTERVAL_DEFAULT = 1000L
        private const val BACKGROUND_ALPHA = 120
    }
}
