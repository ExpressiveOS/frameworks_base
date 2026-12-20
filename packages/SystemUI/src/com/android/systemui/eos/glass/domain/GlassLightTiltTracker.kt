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
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.geometry.Offset
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.time.SystemClock
import java.io.PrintWriter
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Ref-counted, zero-leak [Sensor.TYPE_GRAVITY] tracker projecting 3D device tilt onto
 * rotation-aware 2D screen-plane specular light coordinates with low-pass filtering (`tau = 80ms`),
 * deadband (`>= 0.015 rad`, `>= 32ms`), background-thread sensor sampling, and coalesced
 * main-thread UI dispatch.
 */
@SysUISingleton
class GlassLightTiltTracker @Inject constructor(
    @Application private val context: Context,
    @Application private val applicationScope: CoroutineScope,
    @Main private val mainExecutor: DelayableExecutor,
    @Background private val bgHandler: Handler,
    private val sensorManager: SensorManager,
    private val displayTracker: DisplayTracker,
    private val wakefulnessLifecycle: WakefulnessLifecycle,
    private val glassRepository: ExpressiveGlassRepository,
    private val qsThemeRepository: EosQsThemeRepository,
    private val systemClock: SystemClock,
) : CoreStartable {

    fun interface TiltFloatListener {
        fun onTiltChanged(lightX: Float, lightY: Float)
    }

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
    private val sensorBinderLock = Any()
    private val activeTokens = ArrayList<WeakReference<Any>>()

    private val tiltListeners = CopyOnWriteArraySet<Consumer<Offset>>()
    private val tiltFloatListeners = CopyOnWriteArraySet<TiltFloatListener>()
    private val uiDispatchPending = AtomicBoolean(false)

    @Volatile
    private var isStarted: Boolean = false
    @Volatile
    private var isSensorRegistered: Boolean = false
    private var specJob: Job? = null
    private var currentSpec: ExpressiveGlassSpec = glassRepository.spec.value
    private var currentQsRequestsGlass: Boolean =
        qsThemeRepository.isTileGlassRequested()
    private var isDisplayOn: Boolean = true
    private var isAwake: Boolean = true
    private var displayRotation: Int = Surface.ROTATION_0
    private var cancelIdleUnregister: Runnable? = null

    private var filteredX: Float = ExpressiveGlassShader.DEFAULT_LIGHT_DIR.x
    private var filteredY: Float = ExpressiveGlassShader.DEFAULT_LIGHT_DIR.y
    private var lastSampleTimeMs: Long = -1L
    private var lastEmitTimeMs: Long = -1L

    @VisibleForTesting
    internal val activeTokenCountForTest: Int
        get() = synchronized(lock) {
            pruneDeadTokensLocked()
            activeTokens.size
        }

    private val dispatchUiRunnable = Runnable {
        uiDispatchPending.set(false)
        if (!isStarted) return@Runnable
        val latest = _lightDirection.value
        for (listener in tiltListeners) {
            listener.accept(latest)
        }
        for (listener in tiltFloatListeners) {
            listener.onTiltChanged(latest.x, latest.y)
        }
    }

    private val displayCallback = object : DisplayTracker.Callback {
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != displayTracker.defaultDisplayId || !isStarted) return
            refreshDisplayState()
            evaluateSensorState(allowIdleDelay = false)
        }
    }

    private val wakefulnessObserver = object : WakefulnessLifecycle.Observer {
        override fun onStartedGoingToSleep() {
            updateAwakeState(awake = false)
        }

        override fun onFinishedGoingToSleep() {
            updateAwakeState(awake = false)
        }

        override fun onStartedWakingUp() {
            updateAwakeState(awake = true)
        }

        override fun onFinishedWakingUp() {
            updateAwakeState(awake = true)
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
        synchronized(lock) {
            isAwake = runCatching {
                isAwakeState(wakefulnessLifecycle.wakefulness)
            }.getOrDefault(true)
        }
        wakefulnessLifecycle.addObserver(wakefulnessObserver)
        displayTracker.addDisplayChangeCallback(displayCallback, mainExecutor)
        specJob = applicationScope.launch {
            combine(
                glassRepository.spec,
                qsThemeRepository.qsRequestsGlass,
                ::Pair,
            ).collect { (nextSpec, requestsGlass) ->
                var resetChanged = false
                synchronized(lock) {
                    currentSpec = nextSpec
                    currentQsRequestsGlass = requestsGlass
                    if (!isEnvGlassActiveLocked() || !nextSpec.tiltEnabled) {
                        resetChanged = resetLightDirectionLocked()
                    }
                }
                if (resetChanged) {
                    scheduleUiDispatch()
                }
                evaluateSensorState(allowIdleDelay = false)
            }
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        if (INSTANCE === this) {
            INSTANCE = null
        }
        uiDispatchPending.set(false)
        specJob?.cancel()
        specJob = null
        wakefulnessLifecycle.removeObserver(wakefulnessObserver)
        displayTracker.removeCallback(displayCallback)
        synchronized(lock) {
            activeTokens.clear()
            cancelIdleTimerLocked()
            resetLightDirectionLocked()
        }
        syncSensorBinderState()
    }

    fun onSurfaceShown(token: Any) {
        synchronized(lock) {
            pruneAndRemoveTokenLocked(token)
            activeTokens.add(WeakReference(token))
            cancelIdleTimerLocked()
        }
        if (isStarted) {
            evaluateSensorState(allowIdleDelay = false)
        }
    }

    fun onSurfaceHidden(token: Any) {
        val emptyAfterRemove = synchronized(lock) {
            pruneAndRemoveTokenLocked(token)
            activeTokens.isEmpty()
        }
        if (isStarted) {
            evaluateSensorState(allowIdleDelay = emptyAfterRemove)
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

    @VisibleForTesting
    internal fun setLightDirectionForTest(direction: Offset) {
        synchronized(lock) {
            filteredX = direction.x
            filteredY = direction.y
            _lightDirection.value = direction
        }
        val latest = _lightDirection.value
        for (listener in tiltListeners) {
            listener.accept(latest)
        }
        for (listener in tiltFloatListeners) {
            listener.onTiltChanged(latest.x, latest.y)
        }
    }

    private fun isAwakeState(wakefulness: Int): Boolean =
        wakefulness == WakefulnessLifecycle.WAKEFULNESS_AWAKE ||
            wakefulness == WakefulnessLifecycle.WAKEFULNESS_WAKING

    private fun updateAwakeState(awake: Boolean) {
        var resetChanged = false
        synchronized(lock) {
            isAwake = awake
            if (!awake) {
                resetChanged = resetLightDirectionLocked()
            }
        }
        if (resetChanged) {
            scheduleUiDispatch()
        }
        evaluateSensorState(allowIdleDelay = false)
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
        var needBinderSync = false
        synchronized(lock) {
            pruneDeadTokensLocked()
            val envAllowed = isEnvAllowedLocked()
            if (!envAllowed) {
                cancelIdleTimerLocked()
                needBinderSync = true
            } else if (activeTokens.isNotEmpty()) {
                cancelIdleTimerLocked()
                needBinderSync = true
            } else if (isSensorRegistered) {
                if (allowIdleDelay) {
                    scheduleIdleUnregisterLocked()
                } else {
                    cancelIdleTimerLocked()
                    needBinderSync = true
                }
            } else {
                cancelIdleTimerLocked()
            }
        }
        if (needBinderSync) {
            syncSensorBinderState()
        }
    }

    private fun syncSensorBinderState() {
        synchronized(sensorBinderLock) {
            val shouldRegister = synchronized(lock) {
                pruneDeadTokensLocked()
                isEnvAllowedLocked() && activeTokens.isNotEmpty()
            }
            if (shouldRegister && !isSensorRegistered) {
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
                    synchronized(lock) { lastSampleTimeMs = -1L }
                    isSensorRegistered = true
                }
            } else if (!shouldRegister && isSensorRegistered) {
                isSensorRegistered = false
                synchronized(lock) { lastSampleTimeMs = -1L }
                runCatching { sensorManager.unregisterListener(sensorListener) }
            }
        }
    }

    /**
     * Glass lighting activates when global Liquid/Frosted Glass is effective OR when
     * QS Studio explicitly requested `QsFillStyle.GLASS` and all hardware, power,
     * Pure Black OLED, and high-contrast runtime floors pass.
     */
    private fun isEnvGlassActiveLocked(): Boolean =
        currentSpec.isEffectiveActive ||
            (currentQsRequestsGlass &&
                currentSpec.windowBlurAllowed &&
                !currentSpec.batterySaverActive &&
                !currentSpec.pureBlackDarkActive &&
                !currentSpec.highContrastActive)

    private fun isEnvAllowedLocked(): Boolean =
        isStarted &&
            isEnvGlassActiveLocked() &&
            currentSpec.tiltEnabled &&
            currentSpec.animationsEnabled &&
            isDisplayOn &&
            isAwake

    private fun scheduleIdleUnregisterLocked() {
        if (cancelIdleUnregister == null) {
            cancelIdleUnregister = mainExecutor.executeDelayed({
                synchronized(lock) {
                    cancelIdleUnregister = null
                    pruneDeadTokensLocked()
                }
                syncSensorBinderState()
            }, IDLE_UNREGISTER_DELAY_MS)
        }
    }

    private fun cancelIdleTimerLocked() {
        cancelIdleUnregister?.let {
            cancelIdleUnregister = null
            it.run()
        }
    }

    private fun pruneDeadTokensLocked() {
        var i = 0
        while (i < activeTokens.size) {
            if (activeTokens[i].get() == null) {
                activeTokens.removeAt(i)
            } else {
                i++
            }
        }
    }

    private fun pruneAndRemoveTokenLocked(token: Any) {
        var i = 0
        while (i < activeTokens.size) {
            val target = activeTokens[i].get()
            if (target == null || target === token) {
                activeTokens.removeAt(i)
            } else {
                i++
            }
        }
    }

    private fun scheduleUiDispatch() {
        if (!isStarted) return
        if (uiDispatchPending.compareAndSet(false, true)) {
            mainExecutor.execute(dispatchUiRunnable)
        }
    }

    private fun handleGravitySample(gx: Float, gy: Float, gz: Float) {
        if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite()) return

        var shouldDispatch = false
        synchronized(lock) {
            if (!isStarted || !isSensorRegistered || !isDisplayOn || !isAwake ||
                !isEnvGlassActiveLocked() || !currentSpec.tiltEnabled
            ) {
                return
            }
            pruneDeadTokensLocked()
            if (activeTokens.isEmpty()) {
                scheduleIdleUnregisterLocked()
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
            val defX = ExpressiveGlassShader.DEFAULT_LIGHT_DIR_X
            val defY = ExpressiveGlassShader.DEFAULT_LIGHT_DIR_Y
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
                _lightDirection.value = Offset(filteredX, filteredY)
                lastEmitTimeMs = nowMs
                shouldDispatch = true
            }
        }

        if (shouldDispatch) {
            scheduleUiDispatch()
        }
    }

    private fun resetLightDirectionLocked(): Boolean {
        val def = ExpressiveGlassShader.DEFAULT_LIGHT_DIR
        filteredX = def.x
        filteredY = def.y
        lastSampleTimeMs = -1L
        lastEmitTimeMs = -1L
        if (_lightDirection.value != def) {
            _lightDirection.value = def
            return true
        }
        return false
    }
}
