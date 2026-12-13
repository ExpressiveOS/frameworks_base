/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.domain

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.view.Display
import android.view.Surface
import androidx.compose.ui.geometry.Offset
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.time.SystemClock
import java.io.PrintWriter
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executor
import java.util.function.Consumer
import javax.inject.Inject
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Ref-counted, zero-leak [Sensor.TYPE_GRAVITY] tracker projecting 3D device tilt onto
 * rotation-aware
 * 2D screen-plane specular light coordinates with low-pass filtering (`tau = 80ms`) and deadband
 * (`>= 0.015 rad`, `>= 32ms`).
 */
@SysUISingleton
class GlassLightTiltTracker @Inject constructor(
    @Application private val context: Context,
    @Application private val applicationScope: CoroutineScope,
    @Main private val mainExecutor: DelayableExecutor,
    @Background private val bgHandler: Handler,
    private val sensorManager: SensorManager,
    private val displayTracker: DisplayTracker,
    private val glassRepository: ExpressiveGlassRepository,
    private val systemClock: SystemClock,
) : CoreStartable {

    companion object {
        const val SAMPLING_PERIOD_US = 50_000
        const val MAX_REPORT_LATENCY_US = 100_000
        const val IDLE_UNREGISTER_DELAY_MS = 1_000L
        const val LOW_PASS_TAU_MS = 80f
        const val MIN_ANGLE_CHANGE_RAD = 0.015f
        const val MIN_EMIT_INTERVAL_MS = 32L
        private const val FLAT_MAG_THRESHOLD = 1.2f

        @Volatile
        private var INSTANCE: GlassLightTiltTracker? = null

        @JvmStatic
        fun getOrNull(): GlassLightTiltTracker? = INSTANCE
    }

    private val _lightDirection = MutableStateFlow(ExpressiveGlassShader.DEFAULT_LIGHT_DIR)
    val lightDirection: StateFlow<Offset> = _lightDirection.asStateFlow()

    private val lock = Any()
    private val activeTokens = ArrayList<WeakReference<Any>>()
    fun interface TiltFloatListener {
        fun onTiltChanged(lightX: Float, lightY: Float)
    }

    private val tiltListeners = CopyOnWriteArraySet<Consumer<Offset>>()
    private val tiltFloatListeners = CopyOnWriteArraySet<TiltFloatListener>()

    private var isStarted: Boolean = false
    private var specJob: Job? = null
    private var currentSpec: ExpressiveGlassSpec = glassRepository.spec.value
    private var isDisplayOn: Boolean = true
    private var displayRotation: Int = Surface.ROTATION_0
    private var isSensorRegistered: Boolean = false
    private var cancelIdleUnregister: Runnable? = null

    private var filteredX: Float = ExpressiveGlassShader.DEFAULT_LIGHT_DIR.x
    private var filteredY: Float = ExpressiveGlassShader.DEFAULT_LIGHT_DIR.y
    private var lastSampleTimeMs: Long = -1L
    private var lastEmitTimeMs: Long = -1L

    private val displayCallback = object : DisplayTracker.Callback {
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != displayTracker.defaultDisplayId) return
            mainExecutor.execute {
                if (isStarted) {
                    refreshDisplayState()
                    evaluateSensorState(allowIdleDelay = false)
                }
            }
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null || event.values.size < 3) return
            handleGravitySample(event.values[0], event.values[1], event.values[2])
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun start() {
        if (isStarted) return
        isStarted = true
        INSTANCE = this

        refreshDisplayState()
        displayTracker.addDisplayChangeCallback(
            displayCallback,
            Executor { r -> mainExecutor.execute(r) },
        )
        specJob = applicationScope.launch {
            glassRepository.spec.collect { nextSpec ->
                synchronized(lock) {
                    currentSpec = nextSpec
                    if (!nextSpec.isEffectiveActive || !nextSpec.tiltEnabled) {
                        resetLightDirectionLocked()
                    }
                    evaluateSensorStateLocked(allowIdleDelay = false)
                }
            }
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        if (INSTANCE === this) {
            INSTANCE = null
        }
        specJob?.cancel()
        specJob = null
        displayTracker.removeCallback(displayCallback)
        synchronized(lock) {
            activeTokens.clear()
            cancelIdleTimerLocked()
            unregisterSensorLocked()
            resetLightDirectionLocked()
        }
    }

    fun onSurfaceShown(token: Any) {
        synchronized(lock) {
            pruneAndRemoveTokenLocked(token)
            activeTokens.add(WeakReference(token))
            cancelIdleTimerLocked()
            if (isStarted) {
                evaluateSensorStateLocked(allowIdleDelay = false)
            }
        }
    }

    fun onSurfaceHidden(token: Any) {
        synchronized(lock) {
            pruneAndRemoveTokenLocked(token)
            if (isStarted) {
                evaluateSensorStateLocked(allowIdleDelay = activeTokens.isEmpty())
            }
        }
    }

    fun addTiltListener(listener: Consumer<Offset>) {
        tiltListeners.add(listener)
        listener.accept(_lightDirection.value)
    }

    fun removeTiltListener(listener: Consumer<Offset>) {
        tiltListeners.remove(listener)
    }

    fun addTiltFloatListener(listener: TiltFloatListener) {
        tiltFloatListeners.add(listener)
        val cur = _lightDirection.value
        listener.onTiltChanged(cur.x, cur.y)
    }

    fun removeTiltFloatListener(listener: TiltFloatListener) {
        tiltFloatListeners.remove(listener)
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        synchronized(lock) {
            pw.println("GlassLightTiltTracker:")
            pw.println(
                "  tokens=${activeTokens.size} registered=$isSensorRegistered " +
                    "displayOn=$isDisplayOn rotation=$displayRotation " +
                    "light=${_lightDirection.value}"
            )
        }
    }

    private fun refreshDisplayState() {
        val display = runCatching {
            displayTracker.getDisplay(displayTracker.defaultDisplayId)
        }.getOrNull()
        synchronized(lock) {
            if (display != null) {
                isDisplayOn = display.state == Display.STATE_ON
                displayRotation = display.rotation
            } else {
                isDisplayOn = true
                displayRotation = Surface.ROTATION_0
            }
        }
    }

    private fun evaluateSensorState(allowIdleDelay: Boolean) {
        synchronized(lock) {
            evaluateSensorStateLocked(allowIdleDelay)
        }
    }

    private fun evaluateSensorStateLocked(allowIdleDelay: Boolean) {
        pruneDeadTokensLocked()
        val envAllowed = currentSpec.isEffectiveActive &&
            currentSpec.tiltEnabled &&
            currentSpec.animationsEnabled &&
            isDisplayOn

        if (!envAllowed) {
            cancelIdleTimerLocked()
            unregisterSensorLocked()
            return
        }

        if (activeTokens.isNotEmpty()) {
            cancelIdleTimerLocked()
            registerSensorLocked()
            return
        }

        // No active tokens remain.
        if (!isSensorRegistered) return
        if (allowIdleDelay) {
            if (cancelIdleUnregister == null) {
                cancelIdleUnregister = mainExecutor.executeDelayed({
                    synchronized(lock) {
                        cancelIdleUnregister = null
                        pruneDeadTokensLocked()
                        if (activeTokens.isEmpty()) {
                            unregisterSensorLocked()
                        }
                    }
                }, IDLE_UNREGISTER_DELAY_MS)
            }
        } else {
            cancelIdleTimerLocked()
            unregisterSensorLocked()
        }
    }

    private fun registerSensorLocked() {
        if (isSensorRegistered) return
        val gravity = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: return
        val ok = runCatching {
            sensorManager.registerListener(
                sensorListener,
                gravity,
                SAMPLING_PERIOD_US,
                MAX_REPORT_LATENCY_US,
                bgHandler,
            )
        }.getOrDefault(false)
        if (ok) {
            isSensorRegistered = true
            lastSampleTimeMs = -1L
        }
    }

    private fun unregisterSensorLocked() {
        if (!isSensorRegistered) return
        isSensorRegistered = false
        lastSampleTimeMs = -1L
        runCatching { sensorManager.unregisterListener(sensorListener) }
    }

    private fun cancelIdleTimerLocked() {
        cancelIdleUnregister?.let {
            cancelIdleUnregister = null
            it.run()
        }
    }

    private fun pruneDeadTokensLocked() {
        val it = activeTokens.iterator()
        while (it.hasNext()) {
            if (it.next().get() == null) {
                it.remove()
            }
        }
    }

    private fun pruneAndRemoveTokenLocked(token: Any) {
        val it = activeTokens.iterator()
        while (it.hasNext()) {
            val target = it.next().get()
            if (target == null || target === token) {
                it.remove()
            }
        }
    }

    private fun handleGravitySample(gx: Float, gy: Float, gz: Float) {
        if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite()) return

        var emitted: Offset? = null
        synchronized(lock) {
            if (!isStarted || !isSensorRegistered || !isDisplayOn ||
                !currentSpec.isEffectiveActive || !currentSpec.tiltEnabled
            ) {
                return
            }
            val nowMs = systemClock.elapsedRealtime()
            val dtMs = if (lastSampleTimeMs < 0L) {
                LOW_PASS_TAU_MS
            } else {
                (nowMs - lastSampleTimeMs).coerceIn(1L, 500L).toFloat()
            }
            lastSampleTimeMs = nowMs

            // Project device-upward sky vector onto screen coordinates (+X right, +Y down).
            val ux: Float
            val uy: Float
            when (displayRotation) {
                Surface.ROTATION_90 -> {
                    ux = -gy
                    uy = -gx
                }
                Surface.ROTATION_180 -> {
                    ux = -gx
                    uy = gy
                }
                Surface.ROTATION_270 -> {
                    ux = gy
                    uy = gx
                }
                else -> {
                    ux = gx
                    uy = -gy
                }
            }

            val mag = hypot(ux, uy)
            val defX = ExpressiveGlassShader.DEFAULT_LIGHT_DIR.x
            val defY = ExpressiveGlassShader.DEFAULT_LIGHT_DIR.y
            val targetX: Float
            val targetY: Float
            if (mag < 1e-3f) {
                targetX = defX
                targetY = defY
            } else if (mag < FLAT_MAG_THRESHOLD) {
                val blend = (mag / FLAT_MAG_THRESHOLD).coerceIn(0f, 1f)
                val bx = defX + blend * ((ux / mag) - defX)
                val by = defY + blend * ((uy / mag) - defY)
                val bNorm = hypot(bx, by)
                if (bNorm > 1e-4f) {
                    targetX = bx / bNorm
                    targetY = by / bNorm
                } else {
                    targetX = defX
                    targetY = defY
                }
            } else {
                targetX = ux / mag
                targetY = uy / mag
            }

            val alpha = 1f - exp(-dtMs / LOW_PASS_TAU_MS)
            val nextX = filteredX + alpha * (targetX - filteredX)
            val nextY = filteredY + alpha * (targetY - filteredY)
            val norm = hypot(nextX, nextY)
            if (norm > 1e-4f) {
                filteredX = nextX / norm
                filteredY = nextY / norm
            }

            val prev = _lightDirection.value
            val dot = (filteredX * prev.x + filteredY * prev.y).coerceIn(-1f, 1f)
            val angleRad = acos(dot)
            val elapsedEmit = if (lastEmitTimeMs < 0L) {
                MIN_EMIT_INTERVAL_MS
            } else {
                nowMs - lastEmitTimeMs
            }
            if (angleRad >= MIN_ANGLE_CHANGE_RAD && elapsedEmit >= MIN_EMIT_INTERVAL_MS) {
                val nextOffset = Offset(filteredX, filteredY)
                _lightDirection.value = nextOffset
                lastEmitTimeMs = nowMs
                emitted = nextOffset
            }
        }

        val out = emitted ?: return
        for (listener in tiltListeners) {
            listener.accept(out)
        }
        for (listener in tiltFloatListeners) {
            listener.onTiltChanged(out.x, out.y)
        }
    }

    private fun resetLightDirectionLocked() {
        val def = ExpressiveGlassShader.DEFAULT_LIGHT_DIR
        filteredX = def.x
        filteredY = def.y
        lastSampleTimeMs = -1L
        lastEmitTimeMs = -1L
        if (_lightDirection.value != def) {
            _lightDirection.value = def
            for (listener in tiltListeners) {
                listener.accept(def)
            }
            for (listener in tiltFloatListeners) {
                listener.onTiltChanged(def.x, def.y)
            }
        }
    }
}
