/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.pie

import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Choreographer
import android.view.InputEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.annotation.VisibleForTesting
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.res.R
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.UserTracker
import com.android.systemui.shared.system.InputChannelCompat
import com.android.systemui.shared.system.InputMonitorCompat
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.SystemSettings
import java.io.PrintWriter
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlin.math.hypot

/**
 * CoreStartable driving ExpressiveOS clean-room Pie Controls:
 * observes per-user settings, dynamically tracks display bounds (including foldables) and IME
 * exclusion insets, arms a 250ms hold-to-pilfer touch state machine, and overlays
 * [ExpressivePieView] above active windows when triggered.
 */
@SysUISingleton
class ExpressivePieController @Inject constructor(
    @Application private val context: Context,
    @Main private val mainHandler: Handler,
    @Main private val mainExecutor: DelayableExecutor,
    private val systemSettings: SystemSettings,
    private val windowManager: WindowManager,
    private val configurationController: ConfigurationController,
    private val commandQueue: CommandQueue,
    private val userTracker: UserTracker,
    private val displayTracker: DisplayTracker,
    private val keyguardStateController: KeyguardStateController,
    private val batteryController: BatteryController,
    private val actionExecutor: PieActionExecutor,
) : CoreStartable,
    ConfigurationController.ConfigurationListener,
    CommandQueue.Callbacks,
    BatteryController.BatteryStateChangeCallback {

    private var currentConfig: PieConfig = PieConfig()
    private val displayBounds = Rect()
    private var imeBottomInsetPx: Int = 0
    private var imeVisibleFromCommandQueue: Boolean = false
    private var batteryLevel: Int = -1
    private var powerSaveMode: Boolean = false
    private var isStarted: Boolean = false

    private var inputMonitor: InputMonitorCompat? = null
    private var inputReceiver: InputChannelCompat.InputEventReceiver? = null
    private var pieView: ExpressivePieView? = null

    private var isTrackingHold: Boolean = false
    private var isPieOpen: Boolean = false
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var pivotX: Float = 0f
    private var pivotY: Float = 0f
    private var activeOnRightEdge: Boolean = false
    private var cancelPendingHoldToken: Runnable? = null

    @VisibleForTesting
    internal var inputMonitorFactory: (String, Int, Context) -> InputMonitorCompat =
        { tag, displayId, ctx -> InputMonitorCompat(tag, displayId, ctx) }

    private val openHoldRunnable = Runnable { openPieFromHold() }

    private val settingsObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            mainExecutor.execute { reloadConfig(userTracker.userId) }
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            reloadConfig(newUser)
        }
    }

    override fun start() {
        if (isStarted) return
        isStarted = true

        refreshDisplayMetrics()
        for (key in OBSERVED_KEYS) {
            systemSettings.registerContentObserverForUserAsync(
                key,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        userTracker.addCallback(userTrackerCallback, mainExecutor as Executor)
        configurationController.addCallback(this)
        commandQueue.addCallback(this)
        batteryController.addCallback(this)

        reloadConfig(userTracker.userId)
    }

    @VisibleForTesting
    internal fun stop() {
        if (!isStarted) return
        isStarted = false
        cancelPendingHold()
        detachPieView()
        disposeInputMonitor()
        systemSettings.unregisterContentObserverAsync(settingsObserver)
        userTracker.removeCallback(userTrackerCallback)
        configurationController.removeCallback(this)
        commandQueue.removeCallback(this)
        batteryController.removeCallback(this)
    }

    override fun onConfigChanged(newConfig: Configuration?) {
        refreshDisplayMetrics()
    }

    override fun onDensityOrFontScaleChanged() {
        refreshDisplayMetrics()
    }

    override fun onMaxBoundsChanged() {
        refreshDisplayMetrics()
    }

    override fun setImeWindowStatus(
        displayId: Int,
        vis: Int,
        backDisposition: Int,
        showImeSwitcherButton: Boolean,
    ) {
        if (displayId != displayTracker.defaultDisplayId) return
        imeVisibleFromCommandQueue = (vis and InputMethodService.IME_VISIBLE) != 0
        refreshDisplayMetrics()
    }

    override fun onBatteryLevelChanged(level: Int, pluggedIn: Boolean, charging: Boolean) {
        batteryLevel = level.coerceIn(0, 100)
    }

    override fun onPowerSaveChanged(isPowerSave: Boolean) {
        powerSaveMode = isPowerSave
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("ExpressivePieController:")
        pw.println("  enabled=${currentConfig.enabled} edge=${currentConfig.edge} zone=${currentConfig.zone}")
        pw.println("  style=${currentConfig.style} scale=${currentConfig.scalePercent}% showStatus=${currentConfig.showStatus}")
        pw.println("  actions=${currentConfig.actions.joinToString(",") { it.key }}")
        pw.println("  displayBounds=$displayBounds imeBottomInsetPx=$imeBottomInsetPx isPieOpen=$isPieOpen")
    }

    @VisibleForTesting
    internal fun handleInputEvent(event: InputEvent) {
        if (event !is MotionEvent) return
        if (!currentConfig.enabled) return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onActionDown(event)
            MotionEvent.ACTION_POINTER_DOWN -> if (!isPieOpen) cancelPendingHold()
            MotionEvent.ACTION_MOVE -> onActionMove(event)
            MotionEvent.ACTION_UP -> onActionUp(event)
            MotionEvent.ACTION_CANCEL -> onActionCancel()
        }
    }

    private fun onActionDown(event: MotionEvent) {
        if (event.pointerCount > 1 || keyguardStateController.isShowing) {
            cancelPendingHold()
            return
        }

        refreshDisplayMetrics()
        val width = displayBounds.width()
        val height = displayBounds.height()
        val edgeWidthPx = TRIGGER_EDGE_WIDTH_DP * context.resources.displayMetrics.density
        val effectiveImeInset = effectiveImeBottomInset(height)

        val x = event.rawX
        val y = event.rawY
        if (!currentConfig.isInTriggerZone(x, y, width, height, edgeWidthPx, effectiveImeInset)) {
            return
        }

        val onRight = currentConfig.resolveTriggerEdge(x, width, edgeWidthPx) ?: return
        cancelPendingHold()
        isTrackingHold = true
        downX = x
        downY = y
        activeOnRightEdge = onRight
        pivotX = if (onRight) width.toFloat() else 0f
        pivotY = y
        cancelPendingHoldToken = mainExecutor.executeDelayed(openHoldRunnable, HOLD_TIMEOUT_MS)
    }

    private fun onActionMove(event: MotionEvent) {
        val x = event.rawX
        val y = event.rawY

        if (isPieOpen) {
            updateSliceSelectionAt(x, y)
            return
        }
        if (!isTrackingHold) return

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        if (hypot(x - downX, y - downY) > touchSlop) {
            cancelPendingHold()
        }
    }

    private fun onActionUp(event: MotionEvent) {
        if (isPieOpen) {
            updateSliceSelectionAt(event.rawX, event.rawY)
            val view = pieView
            val chosen = view?.selectedAction
            if (chosen != null) {
                view.performTriggerHaptic()
            }
            detachPieView()
            if (chosen != null) {
                actionExecutor.execute(chosen)
            }
            return
        }
        cancelPendingHold()
    }

    private fun onActionCancel() {
        cancelPendingHold()
        detachPieView()
    }

    private fun openPieFromHold() {
        cancelPendingHoldToken = null
        if (!isTrackingHold || !currentConfig.enabled || keyguardStateController.isShowing) {
            isTrackingHold = false
            return
        }

        isTrackingHold = false
        inputMonitor?.pilferPointers()
        refreshDisplayMetrics()

        val view = pieView ?: ExpressivePieView(context).also { pieView = it }
        val resolvedBattery = if (batteryLevel in 0..100) {
            batteryLevel
        } else {
            context.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it in 0..100 } ?: 100
        }

        view.show(
            config = currentConfig,
            pivotX = pivotX,
            pivotY = pivotY,
            onRightEdge = activeOnRightEdge,
            viewportWidth = displayBounds.width(),
            viewportHeight = displayBounds.height(),
            batteryPercent = resolvedBattery,
            powerSaveMode = powerSaveMode,
        )

        val added = runCatching {
            windowManager.addView(view, buildWindowLayoutParams())
        }.onFailure { err ->
            Log.w(TAG, "Failed to attach ExpressivePieView", err)
        }.isSuccess

        if (added) {
            isPieOpen = true
        } else {
            view.dismissImmediate()
            pieView = null
            isPieOpen = false
        }
    }

    private fun updateSliceSelectionAt(x: Float, y: Float) {
        val view = pieView ?: return
        val scale = currentConfig.scaleFactor
        val selected = PieConfig.resolveSelectedSlice(
            dx = x - pivotX,
            dy = y - pivotY,
            onRightEdge = activeOnRightEdge,
            innerActions = currentConfig.innerActions,
            outerActions = currentConfig.outerActions,
            innerMinPx = view.innerMinPx(scale),
            innerMaxPx = view.innerMaxPx(scale),
            outerMinPx = view.outerMinPx(scale),
            outerMaxPx = view.outerMaxPx(scale),
        )
        view.updateSelection(selected)
    }

    private fun detachPieView() {
        isPieOpen = false
        val view = pieView ?: return
        view.dismissImmediate()
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun cancelPendingHold() {
        isTrackingHold = false
        cancelPendingHoldToken?.run()
        cancelPendingHoldToken = null
    }

    private fun reloadConfig(userId: Int) {
        val enabled = systemSettings.getIntForUser(
            Settings.System.EOS_PIE_ENABLED,
            0,
            userId,
        ) != 0
        val edge = PieEdge.fromId(
            systemSettings.getIntForUser(
                Settings.System.EOS_PIE_EDGES,
                PieEdge.BOTH.id,
                userId,
            )
        )
        val zone = PieZone.fromId(
            systemSettings.getIntForUser(
                Settings.System.EOS_PIE_ZONE,
                PieZone.BOTTOM_THIRD.id,
                userId,
            )
        )
        val style = PieVisualStyle.fromId(
            systemSettings.getIntForUser(
                Settings.System.EOS_PIE_STYLE,
                PieVisualStyle.CLASSIC.id,
                userId,
            )
        )
        val showStatus = systemSettings.getIntForUser(
            Settings.System.EOS_PIE_SHOW_STATUS,
            1,
            userId,
        ) != 0
        val scalePercent = PieConfig.clampScale(
            systemSettings.getIntForUser(
                Settings.System.EOS_PIE_SCALE,
                PieConfig.DEFAULT_SCALE_PERCENT,
                userId,
            )
        )
        val actions = PieConfig.parseActions(
            systemSettings.getStringForUser(Settings.System.EOS_PIE_ACTIONS, userId)
        )

        currentConfig = PieConfig(
            enabled = enabled,
            edge = edge,
            zone = zone,
            style = style,
            showStatus = showStatus,
            scalePercent = scalePercent,
            actions = actions,
        )

        if (enabled) {
            ensureInputMonitor()
        } else {
            cancelPendingHold()
            detachPieView()
            disposeInputMonitor()
        }
    }

    private fun ensureInputMonitor() {
        if (inputMonitor != null) return
        val monitor = inputMonitorFactory(
            INPUT_MONITOR_TAG,
            displayTracker.defaultDisplayId,
            context,
        )
        inputMonitor = monitor
        inputReceiver = monitor.getInputReceiver(
            Looper.getMainLooper(),
            Choreographer.getInstance(),
            this::handleInputEvent,
        )
    }

    private fun disposeInputMonitor() {
        inputReceiver?.let {
            inputReceiver = null
            it.dispose()
        }
        inputMonitor?.let {
            inputMonitor = null
            it.dispose()
        }
    }

    private fun refreshDisplayMetrics() {
        val metrics = windowManager.currentWindowMetrics
        displayBounds.set(metrics.bounds)
        imeBottomInsetPx = metrics.windowInsets.getInsets(WindowInsets.Type.ime()).bottom
    }

    private fun effectiveImeBottomInset(displayHeight: Int): Int {
        if (imeBottomInsetPx > 0) return imeBottomInsetPx
        return if (imeVisibleFromCommandQueue && displayHeight > 0) displayHeight / 3 else 0
    }

    private fun buildWindowLayoutParams(): LayoutParams {
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
            LayoutParams.FLAG_NOT_FOCUSABLE or
                LayoutParams.FLAG_NOT_TOUCHABLE or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        params.title = OVERLAY_TITLE
        params.accessibilityTitle = context.getString(R.string.eos_pie_overlay_title)
        params.windowAnimations = 0
        params.fitInsetsTypes = 0
        params.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        params.privateFlags = params.privateFlags or LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
        return params
    }

    companion object {
        private const val TAG = "ExpressivePieController"
        private const val INPUT_MONITOR_TAG = "expressive-pie"
        private const val OVERLAY_TITLE = "ExpressivePieOverlay"
        private const val HOLD_TIMEOUT_MS = 250L
        private const val TRIGGER_EDGE_WIDTH_DP = 24f

        private val OBSERVED_KEYS = arrayOf(
            Settings.System.EOS_PIE_ENABLED,
            Settings.System.EOS_PIE_EDGES,
            Settings.System.EOS_PIE_ZONE,
            Settings.System.EOS_PIE_STYLE,
            Settings.System.EOS_PIE_SHOW_STATUS,
            Settings.System.EOS_PIE_SCALE,
            Settings.System.EOS_PIE_ACTIONS,
        )
    }
}
