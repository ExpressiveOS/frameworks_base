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
import android.hardware.display.DisplayManager
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.BatteryManager
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityManager
import android.window.WindowContext
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.geometry.Offset
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryInteractor
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.res.R
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.UserTracker
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.shared.system.InputChannelCompat
import com.android.systemui.shared.system.InputMonitorCompat
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.GlobalSettings
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SystemSettings
import dagger.Lazy
import java.io.PrintWriter
import java.util.concurrent.Executor
import java.util.function.Consumer
import javax.inject.Inject
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * CoreStartable driving ExpressiveOS clean-room Pie Controls:
 * caches per-display geometry/slop via a single reused [WindowContext] (zero binder calls on
 * non-edge touches and zero WMS token churn across config changes), gates on keyguard,
 * SceneContainer device-entry, dreaming, wakefulness, shade expansion, IME visibility, and
 * TalkBack touch exploration, and arms a 250ms hold-to-pilfer touch state machine requiring
 * post-open drag past touch slop before arming slice execution.
 *
 * Battery Saver product policy: the input monitor stays active for accessibility/navigation
 * continuity while cross-window blur, NEON glow, and open animation are suspended.
 */
@SysUISingleton
class ExpressivePieController @Inject constructor(
    @Application private val context: Context,
    @Main private val mainExecutor: DelayableExecutor,
    @Application private val applicationScope: CoroutineScope,
    private val systemSettings: SystemSettings,
    private val secureSettings: SecureSettings,
    private val globalSettings: GlobalSettings,
    private val windowManager: WindowManager,
    private val configurationController: ConfigurationController,
    private val commandQueue: CommandQueue,
    private val userTracker: UserTracker,
    private val displayTracker: DisplayTracker,
    private val keyguardStateController: KeyguardStateController,
    private val keyguardInteractor: KeyguardInteractor,
    private val deviceEntryInteractor: Lazy<DeviceEntryInteractor>,
    private val wakefulnessLifecycle: WakefulnessLifecycle,
    private val shadeInteractor: ShadeInteractor,
    private val batteryController: BatteryController,
    private val accessibilityManager: AccessibilityManager,
    private val actionExecutor: PieActionExecutor,
    private val glassRepository: ExpressiveGlassRepository,
    private val glassLightTiltTracker: GlassLightTiltTracker,
) : CoreStartable,
    ConfigurationController.ConfigurationListener,
    CommandQueue.Callbacks,
    BatteryController.BatteryStateChangeCallback {

    private var currentConfig: PieConfig = PieConfig()
    private var uiContext: Context? = null
    private var uiContextDisplayId: Int = android.view.Display.INVALID_DISPLAY
    private var uiWindowManager: WindowManager? = null
    private val cachedDisplayBounds = Rect()
    private var cachedDensity: Float = context.resources.displayMetrics.density
    private var cachedEdgeWidthPx: Float = TRIGGER_EDGE_WIDTH_DP * cachedDensity
    private var cachedTouchSlopPx: Float = 24f
    private var imeBottomInsetPx: Int = 0
    private var imeVisibleFromCommandQueue: Boolean = false
    private var batteryLevel: Int = -1
    private var powerSaveMode: Boolean = false
    private var pureBlackActive: Boolean = false
    private var disableWindowBlurs: Boolean = false
    private var pendingConfigRefresh: Boolean = false
    private var configRefreshGeneration: Int = 0

    @Volatile
    private var shadeExpanded: Boolean = false

    @Volatile
    private var isDreaming: Boolean = false

    @Volatile
    private var isDeviceEntered: Boolean = true
    private var stateJobs: MutableList<Job> = mutableListOf()
    private var isStarted: Boolean = false

    private var inputMonitor: InputMonitorCompat? = null
    private var inputReceiver: InputChannelCompat.InputEventReceiver? = null
    private var pieView: ExpressivePieView? = null
    private var isViewAddedToWm: Boolean = false

    private var isTrackingHold: Boolean = false
    private var isPieOpen: Boolean = false
    private var selectionArmed: Boolean = false
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastPointerX: Float = 0f
    private var lastPointerY: Float = 0f
    private var openX: Float = 0f
    private var openY: Float = 0f
    private var pivotX: Float = 0f
    private var pivotY: Float = 0f
    private var activeOnRightEdge: Boolean = false
    private var cancelPendingHoldToken: Runnable? = null
    private val glassTiltToken = Any()
    private var glassTiltListenerRegistered = false
    private val glassTiltListener = Consumer<Offset> { dir ->
        pieView?.updateGlassLightDirection(dir)
    }

    @VisibleForTesting
    internal val cachedDisplayBoundsForTest: Rect
        get() = Rect(cachedDisplayBounds)

    @VisibleForTesting
    internal var inputMonitorFactory: (String, Int, Context) -> InputMonitorCompat =
        { tag, displayId, ctx -> InputMonitorCompat(tag, displayId, ctx) }

    @VisibleForTesting
    internal var uiContextFactory: (Context, Int) -> Context = { ctx, displayId ->
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val display = dm?.getDisplay(displayId)
        if (display != null) {
            runCatching {
                ctx.createWindowContext(display, LayoutParams.TYPE_NAVIGATION_BAR_PANEL, null)
            }.getOrElse { ctx }
        } else {
            ctx
        }
    }

    @VisibleForTesting
    internal var windowManagerFactory: (Context) -> WindowManager = { ctx ->
        ctx.getSystemService(WindowManager::class.java) ?: windowManager
    }

    private val openHoldRunnable = Runnable { openPieFromHold() }

    private val settingsObserver = object : ContentObserver(null) {
        override fun onChange(
            selfChange: Boolean,
            uris: Collection<Uri>,
            flags: Int,
            userId: Int,
        ) {
            if (userId != UserHandle.USER_ALL && userId != userTracker.userId) return
            mainExecutor.execute {
                if (isStarted) {
                    reloadConfig(userTracker.userId)
                }
            }
        }
    }

    private val globalBlurObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            mainExecutor.execute {
                if (isStarted) {
                    reloadAppearanceFlags(userTracker.userId)
                }
            }
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            cancelPendingHold()
            detachPieView()
            pieView = null
            val wasEnabled = currentConfig.enabled
            reloadConfig(newUser)
            if (wasEnabled && currentConfig.enabled) {
                refreshCachedMetrics()
                reloadAppearanceFlags(newUser)
            }
        }
    }

    private val keyguardCallback = object : KeyguardStateController.Callback {
        override fun onKeyguardShowingChanged() {
            if (keyguardStateController.isShowing) {
                cancelPendingHold()
                detachPieView()
            }
        }
    }

    private val wakefulnessObserver = object : WakefulnessLifecycle.Observer {
        override fun onStartedGoingToSleep() {
            cancelPendingHold()
            detachPieView()
        }

        override fun onFinishedGoingToSleep() {
            cancelPendingHold()
            detachPieView()
        }
    }

    override fun start() {
        if (isStarted) return
        isStarted = true

        for (key in OBSERVED_SYSTEM_KEYS) {
            systemSettings.registerContentObserverForUserAsync(
                key,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        for (key in OBSERVED_SECURE_KEYS) {
            secureSettings.registerContentObserverForUserAsync(
                key,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        globalSettings.registerContentObserverAsync(
            Settings.Global.DISABLE_WINDOW_BLURS,
            globalBlurObserver,
        )

        userTracker.addCallback(
            userTrackerCallback,
            Executor { command -> mainExecutor.execute(command) },
        )
        configurationController.addCallback(this)
        commandQueue.addCallback(this)
        batteryController.addCallback(this)
        keyguardStateController.addCallback(keyguardCallback)
        wakefulnessLifecycle.addObserver(wakefulnessObserver)

        stateJobs.add(
            applicationScope.launch {
                shadeInteractor.isAnyExpanded.collect { expanded ->
                    shadeExpanded = expanded
                    if (expanded) {
                        cancelOrDetachFromScope()
                    }
                }
            }
        )
        stateJobs.add(
            applicationScope.launch {
                keyguardInteractor.isDreaming.collect { dreaming ->
                    isDreaming = dreaming
                    if (dreaming) {
                        cancelOrDetachFromScope()
                    }
                }
            }
        )
        if (SceneContainerFlag.isEnabled) {
            stateJobs.add(
                applicationScope.launch {
                    deviceEntryInteractor.get().isDeviceEntered.collect { entered ->
                        isDeviceEntered = entered
                        if (!entered) {
                            cancelOrDetachFromScope()
                        }
                    }
                }
            )
        }
        stateJobs.add(
            applicationScope.launch {
                glassRepository.spec.collect { nextSpec ->
                    mainExecutor.execute {
                        if (!isStarted || !isPieOpen) return@execute
                        val openView = pieView ?: return@execute
                        openView.updateGlassSpec(nextSpec)
                        val glassActive = nextSpec.isSurfaceActive(GlassSurface.PIE)
                        if (glassActive && nextSpec.tiltEnabled) {
                            glassLightTiltTracker.onSurfaceShown(glassTiltToken)
                            if (!glassTiltListenerRegistered) {
                                glassLightTiltTracker.addTiltListener(glassTiltListener)
                                glassTiltListenerRegistered = true
                            }
                        } else {
                            if (glassTiltListenerRegistered) {
                                glassLightTiltTracker.removeTiltListener(glassTiltListener)
                                glassTiltListenerRegistered = false
                            }
                            glassLightTiltTracker.onSurfaceHidden(glassTiltToken)
                        }
                    }
                }
            }
        )

        reloadConfig(userTracker.userId)
    }

    @VisibleForTesting
    internal fun stop() {
        if (!isStarted) return
        isStarted = false
        for (job in stateJobs) {
            job.cancel()
        }
        stateJobs.clear()
        pendingConfigRefresh = false
        configRefreshGeneration++
        cancelPendingHold()
        detachPieView()
        pieView = null
        disposeInputMonitor()
        releaseUiContext()
        cachedDisplayBounds.setEmpty()
        imeBottomInsetPx = 0
        systemSettings.unregisterContentObserverAsync(settingsObserver)
        secureSettings.unregisterContentObserverAsync(settingsObserver)
        globalSettings.unregisterContentObserverAsync(globalBlurObserver)
        userTracker.removeCallback(userTrackerCallback)
        configurationController.removeCallback(this)
        commandQueue.removeCallback(this)
        batteryController.removeCallback(this)
        keyguardStateController.removeCallback(keyguardCallback)
        wakefulnessLifecycle.removeObserver(wakefulnessObserver)
    }

    private fun cancelOrDetachFromScope() {
        mainExecutor.execute {
            if (isStarted) {
                cancelPendingHold()
                detachPieView()
            }
        }
    }

    override fun onConfigChanged(newConfig: Configuration?) {
        handleDisplayOrConfigChange()
    }

    override fun onDensityOrFontScaleChanged() {
        handleDisplayOrConfigChange()
    }

    override fun onMaxBoundsChanged() {
        handleDisplayOrConfigChange()
    }

    override fun setImeWindowStatus(
        displayId: Int,
        vis: Int,
        backDisposition: Int,
        showImeSwitcherButton: Boolean,
    ) {
        if (displayId != displayTracker.defaultDisplayId) return
        imeVisibleFromCommandQueue = (vis and InputMethodService.IME_VISIBLE) != 0
        if (imeVisibleFromCommandQueue) {
            cancelPendingHold()
            detachPieView()
        } else {
            imeBottomInsetPx = 0
        }
    }

    override fun onBatteryLevelChanged(level: Int, pluggedIn: Boolean, charging: Boolean) {
        batteryLevel = level.coerceIn(0, 100)
    }

    override fun onPowerSaveChanged(isPowerSave: Boolean) {
        powerSaveMode = isPowerSave
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("ExpressivePieController:")
        pw.println(
            "  enabled=${currentConfig.enabled} edge=${currentConfig.edge} " +
                "zone=${currentConfig.zone}"
        )
        pw.println(
            "  style=${currentConfig.style} scale=${currentConfig.scalePercent}% " +
                "showStatus=${currentConfig.showStatus}"
        )
        pw.println("  actions=${currentConfig.actions.joinToString(",") { it.key }}")
        pw.println("  cachedDisplayBounds=$cachedDisplayBounds imeBottomInsetPx=$imeBottomInsetPx")
        pw.println(
            "  imeVisible=$imeVisibleFromCommandQueue shadeExpanded=$shadeExpanded " +
                "isDreaming=$isDreaming"
        )
        pw.println(
            "  deviceEntered=$isDeviceEntered pureBlack=$pureBlackActive " +
                "disableWindowBlurs=$disableWindowBlurs isPieOpen=$isPieOpen"
        )
    }

    @VisibleForTesting
    internal fun handleInputEvent(event: InputEvent) {
        if (event !is MotionEvent) return
        if (!currentConfig.enabled) return
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return
        if (event.actionMasked == MotionEvent.ACTION_DOWN &&
            event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER
        ) {
            return
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onActionDown(event)
            MotionEvent.ACTION_POINTER_DOWN -> if (!isPieOpen) cancelPendingHold()
            MotionEvent.ACTION_MOVE -> onActionMove(event)
            MotionEvent.ACTION_POINTER_UP -> onActionPointerUp(event)
            MotionEvent.ACTION_UP -> onActionUp(event)
            MotionEvent.ACTION_CANCEL -> onActionCancel()
        }
    }

    private fun onActionDown(event: MotionEvent) {
        if (event.pointerCount > 1) {
            cancelPendingHold()
            return
        }
        if (isPieOpen || pieView?.isAttachedToWindow == true) {
            detachPieView()
        }
        cancelPendingHold()

        // Pure in-memory edge-strip check first: zero synchronous binder calls on non-edge touches.
        val width = cachedDisplayBounds.width()
        val height = cachedDisplayBounds.height()
        val edgeWidthPx = cachedEdgeWidthPx
        val x = pointerRawX(event, 0)
        val y = pointerRawY(event, 0)
        if (!currentConfig.isInTriggerZone(x, y, width, height, edgeWidthPx, imeBottomInsetPx)) {
            return
        }

        // Suspend Pie arming over soft keyboards, locked/dreaming states, shade, and TalkBack.
        if (!isEnvironmentSafeForPie() || accessibilityManager.isTouchExplorationEnabled) {
            return
        }

        val onRight = currentConfig.resolveTriggerEdge(x, width, edgeWidthPx) ?: return
        val radii = PieConfig.computeRadii(cachedDensity, currentConfig.scaleFactor)
        val marginPx = EDGE_VERTICAL_MARGIN_DP * cachedDensity
        activePointerId = event.getPointerId(0)
        isTrackingHold = true
        selectionArmed = false
        downX = x
        downY = y
        lastPointerX = x
        lastPointerY = y
        activeOnRightEdge = onRight
        pivotX = if (onRight) width.toFloat() else 0f
        pivotY = PieConfig.clampPivotY(y, radii.outerMaxPx, marginPx, height)
        cancelPendingHoldToken = mainExecutor.executeDelayed(openHoldRunnable, HOLD_TIMEOUT_MS)
    }

    private fun onActionMove(event: MotionEvent) {
        val ptrIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
            event.findPointerIndex(activePointerId)
        } else {
            -1
        }
        if (ptrIdx < 0) {
            if (isPieOpen) detachPieView() else cancelPendingHold()
            return
        }

        val x = pointerRawX(event, ptrIdx)
        val y = pointerRawY(event, ptrIdx)

        if (isPieOpen) {
            updateSliceSelectionAt(x, y)
            return
        }
        if (!isTrackingHold) return

        lastPointerX = x
        lastPointerY = y
        if (hypot(x - downX, y - downY) > cachedTouchSlopPx) {
            cancelPendingHold()
        }
    }

    private fun onActionPointerUp(event: MotionEvent) {
        val liftedIdx = event.actionIndex
        val liftedId = event.getPointerId(liftedIdx)
        if (liftedId != activePointerId) {
            // Secondary finger lifting never hijacks or redirects the active pointer.
            return
        }
        if (isPieOpen) {
            finalizePieGesture(liftedIdx, event)
        } else {
            cancelPendingHold()
        }
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private fun onActionUp(event: MotionEvent) {
        if (isPieOpen) {
            val ptrIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                event.findPointerIndex(activePointerId)
            } else {
                0
            }
            if (ptrIdx >= 0) {
                finalizePieGesture(ptrIdx, event)
            } else {
                detachPieView()
            }
        } else {
            cancelPendingHold()
        }
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private fun finalizePieGesture(pointerIdx: Int, event: MotionEvent) {
        updateSliceSelectionAt(pointerRawX(event, pointerIdx), pointerRawY(event, pointerIdx))
        val view = pieView
        val chosen = view?.selectedAction
        val canExecute = selectionArmed && chosen != null && isEnvironmentSafeForPie()
        if (canExecute) {
            view?.performTriggerHaptic()
        }
        detachPieView()
        if (canExecute) {
            actionExecutor.execute(chosen!!)
        }
    }

    private fun onActionCancel() {
        cancelPendingHold()
        detachPieView()
        activePointerId = MotionEvent.INVALID_POINTER_ID
    }

    private fun openPieFromHold() {
        cancelPendingHoldToken = null
        if (
            !isTrackingHold ||
                !isEnvironmentSafeForPie() ||
                accessibilityManager.isTouchExplorationEnabled
        ) {
            isTrackingHold = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            return
        }

        isTrackingHold = false
        openX = lastPointerX
        openY = lastPointerY
        selectionArmed = false

        var targetView: ExpressivePieView? = null
        var wm = activeWindowManager()
        try {
            val pieCtx = ensureUiContext()
            wm = activeWindowManager()
            val radii = PieConfig.computeRadii(cachedDensity, currentConfig.scaleFactor)
            val marginPx = EDGE_VERTICAL_MARGIN_DP * cachedDensity
            val clampedPivotY = PieConfig.clampPivotY(
                rawY = pivotY,
                outerRadiusPx = radii.outerMaxPx,
                marginPx = marginPx,
                displayHeight = cachedDisplayBounds.height(),
            )
            pivotY = clampedPivotY

            targetView = pieView ?: ExpressivePieView(pieCtx).also { pieView = it }
            if (targetView.isAttachedToWindow) {
                runCatching { wm.removeViewImmediate(targetView) }
            }

            val resolvedBattery = if (batteryLevel in 0..100) {
                batteryLevel
            } else {
                context.getSystemService(BatteryManager::class.java)
                    ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    ?.takeIf { it in 0..100 } ?: 100
            }

            targetView.show(
                config = currentConfig,
                pivotX = pivotX,
                pivotY = clampedPivotY,
                onRightEdge = activeOnRightEdge,
                viewportWidth = cachedDisplayBounds.width(),
                viewportHeight = cachedDisplayBounds.height(),
                batteryPercent = resolvedBattery,
                powerSaveMode = powerSaveMode,
                pureBlackActive = pureBlackActive,
                disableWindowBlurs = disableWindowBlurs,
                userContext = userTracker.userContext,
                glassSpec = glassRepository.spec.value,
                glassLightDir = glassLightTiltTracker.lightDirection.value,
            )
            wm.addView(targetView, buildWindowLayoutParams())
            isViewAddedToWm = true
            isPieOpen = true
            val glassActive = glassRepository.spec.value.isSurfaceActive(GlassSurface.PIE)
            if (glassActive && glassRepository.spec.value.tiltEnabled) {
                glassLightTiltTracker.onSurfaceShown(glassTiltToken)
                if (!glassTiltListenerRegistered) {
                    glassLightTiltTracker.addTiltListener(glassTiltListener)
                    glassTiltListenerRegistered = true
                }
            }
            inputMonitor?.pilferPointers()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to attach ExpressivePieView", t)
            targetView?.dismissImmediate()
            if (targetView != null && (targetView.isAttachedToWindow || isViewAddedToWm)) {
                runCatching { wm.removeViewImmediate(targetView) }
            }
            isViewAddedToWm = false
            isPieOpen = false
            selectionArmed = false
            pieView = null
            activePointerId = MotionEvent.INVALID_POINTER_ID
        }
    }

    private fun updateSliceSelectionAt(x: Float, y: Float) {
        val view = pieView ?: return
        // Require drag past max(touchSlop, 16dp) after Pie opens so stationary bottom-corner or
        // scale-60 holds and minor thumb jitter never arm the slice under the thumb.
        if (!selectionArmed) {
            val armThresholdPx = maxOf(cachedTouchSlopPx, MIN_ARM_DRAG_DP * cachedDensity)
            if (hypot(x - openX, y - openY) <= armThresholdPx) {
                view.updateSelection(null, null)
                return
            }
            selectionArmed = true
        }

        val radii = view.currentRadii
        val selected = PieConfig.resolveSelectedSlice(
            dx = x - pivotX,
            dy = y - pivotY,
            onRightEdge = activeOnRightEdge,
            innerActions = currentConfig.innerActions,
            outerActions = currentConfig.outerActions,
            innerMinPx = radii.innerMinPx,
            innerMaxPx = radii.innerMaxPx,
            outerMinPx = radii.outerMinPx,
            outerMaxPx = radii.outerMaxPx,
        )
        val accessibleLabel = selected?.let { context.getString(actionLabelRes(it)) }
        view.updateSelection(selected, accessibleLabel)
    }

    private fun actionLabelRes(action: PieActionId): Int = when (action) {
        PieActionId.BACK -> R.string.eos_pie_action_back
        PieActionId.HOME -> R.string.eos_pie_action_home
        PieActionId.RECENTS -> R.string.eos_pie_action_recents
        PieActionId.NOTIFICATIONS -> R.string.eos_pie_action_notifications
        PieActionId.QS -> R.string.eos_pie_action_qs
        PieActionId.FLASHLIGHT -> R.string.eos_pie_action_flashlight
        PieActionId.SCREENSHOT -> R.string.eos_pie_action_screenshot
        PieActionId.POWER_MENU -> R.string.eos_pie_action_power
        PieActionId.ASSISTANT -> R.string.eos_pie_action_assistant
        PieActionId.CAMERA -> R.string.eos_pie_action_camera
    }

    private fun detachPieView() {
        if (glassTiltListenerRegistered) {
            glassLightTiltTracker.removeTiltListener(glassTiltListener)
            glassTiltListenerRegistered = false
        }
        glassLightTiltTracker.onSurfaceHidden(glassTiltToken)
        isPieOpen = false
        selectionArmed = false
        val view = pieView ?: return
        view.dismissImmediate()
        if (isViewAddedToWm || view.isAttachedToWindow) {
            runCatching { activeWindowManager().removeViewImmediate(view) }
            isViewAddedToWm = false
        }
    }

    private fun cancelPendingHold() {
        isTrackingHold = false
        selectionArmed = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        cancelPendingHoldToken?.run()
        cancelPendingHoldToken = null
    }

    private fun isEnvironmentSafeForPie(): Boolean {
        val keyguardBlocked = keyguardStateController.isShowing ||
            (SceneContainerFlag.isEnabled && !isDeviceEntered)
        val imeActive = imeVisibleFromCommandQueue || imeBottomInsetPx > 0
        return currentConfig.enabled &&
            !keyguardBlocked &&
            !isDreaming &&
            !shadeExpanded &&
            !imeActive &&
            wakefulnessLifecycle.wakefulness == WakefulnessLifecycle.WAKEFULNESS_AWAKE
    }

    private fun handleDisplayOrConfigChange() {
        cancelPendingHold()
        detachPieView()
        pieView = null
        if (!currentConfig.enabled) return
        if (pendingConfigRefresh) return
        pendingConfigRefresh = true
        val gen = ++configRefreshGeneration
        mainExecutor.execute {
            if (gen != configRefreshGeneration) return@execute
            pendingConfigRefresh = false
            if (!isStarted || !currentConfig.enabled) return@execute
            refreshCachedMetrics()
            reloadAppearanceFlags(userTracker.userId)
        }
    }

    private fun reloadConfig(userId: Int) {
        val enabled = readSystemInt(Settings.System.EOS_PIE_ENABLED, 0, userId) != 0
        val edge = PieEdge.fromId(
            readSystemInt(Settings.System.EOS_PIE_EDGES, PieEdge.BOTH.id, userId)
        )
        val zone = PieZone.fromId(
            readSystemInt(Settings.System.EOS_PIE_ZONE, PieZone.BOTTOM_THIRD.id, userId)
        )
        val style = PieVisualStyle.fromId(
            readSystemInt(Settings.System.EOS_PIE_STYLE, PieVisualStyle.CLASSIC.id, userId)
        )
        val showStatus = readSystemInt(Settings.System.EOS_PIE_SHOW_STATUS, 1, userId) != 0
        val scalePercent = PieConfig.clampScale(
            readSystemInt(Settings.System.EOS_PIE_SCALE, PieConfig.DEFAULT_SCALE_PERCENT, userId)
        )
        val rawActions = runCatching {
            systemSettings.getStringForUser(Settings.System.EOS_PIE_ACTIONS, userId)
        }.getOrNull()
        val actions = PieConfig.parseActions(rawActions)

        val wasEnabled = currentConfig.enabled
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
            if (!wasEnabled || uiContext == null || cachedDisplayBounds.isEmpty) {
                refreshCachedMetrics()
            }
            reloadAppearanceFlags(userId)
            ensureInputMonitor()
        } else {
            reloadAppearanceFlags(userId)
            pendingConfigRefresh = false
            configRefreshGeneration++
            cancelPendingHold()
            detachPieView()
            pieView = null
            disposeInputMonitor()
            releaseUiContext()
            cachedDisplayBounds.setEmpty()
            imeBottomInsetPx = 0
        }
    }

    private fun reloadAppearanceFlags(userId: Int) {
        val ctx = uiContext ?: context
        val nightMode =
            (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val eosBlack = readSecureInt(Settings.Secure.EOS_BLACK_THEME, 0, userId) == 1
        val berryBlack = readSecureInt(SETTING_BERRY_BLACK_THEME, 0, userId) == 1
        pureBlackActive = nightMode && (eosBlack || berryBlack)
        disableWindowBlurs = runCatching {
            globalSettings.getInt(Settings.Global.DISABLE_WINDOW_BLURS, 0) != 0
        }.getOrDefault(false)
    }

    private fun readSystemInt(key: String, default: Int, userId: Int): Int {
        return runCatching { systemSettings.getIntForUser(key, default, userId) }
            .getOrDefault(default)
    }

    private fun readSecureInt(key: String, default: Int, userId: Int): Int {
        return runCatching { secureSettings.getIntForUser(key, default, userId) }
            .getOrDefault(default)
    }

    private fun ensureInputMonitor() {
        if (inputMonitor != null) return
        val ctx = ensureUiContext()
        runCatching {
            val monitor = inputMonitorFactory(
                INPUT_MONITOR_TAG,
                displayTracker.defaultDisplayId,
                ctx,
            )
            inputMonitor = monitor
            inputReceiver = monitor.getInputReceiver(
                Looper.getMainLooper(),
                Choreographer.getInstance(),
                this::handleInputEvent,
            )
        }.onFailure { err ->
            Log.e(TAG, "Failed to initialize InputMonitorCompat; keeping Pie inactive", err)
            disposeInputMonitor()
        }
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

    private fun ensureUiContext(): Context {
        val targetDisplayId = displayTracker.defaultDisplayId
        val existing = uiContext
        if (existing != null && uiContextDisplayId == targetDisplayId) {
            return existing
        }
        releaseUiContext()
        val created = uiContextFactory(context, targetDisplayId)
        uiContext = created
        uiContextDisplayId = targetDisplayId
        uiWindowManager = windowManagerFactory(created)
        return created
    }

    private fun releaseUiContext() {
        val prev = uiContext
        uiContext = null
        uiContextDisplayId = android.view.Display.INVALID_DISPLAY
        uiWindowManager = null
        if (prev != null && prev !== context && prev is WindowContext) {
            runCatching { prev.release() }
        }
    }

    private fun activeWindowManager(): WindowManager = uiWindowManager ?: windowManager

    private fun refreshCachedMetrics() {
        runCatching {
            val ctx = ensureUiContext()
            val metrics = activeWindowManager().currentWindowMetrics
            cachedDisplayBounds.set(metrics.bounds)
            cachedDensity = ctx.resources.displayMetrics.density
            cachedEdgeWidthPx = TRIGGER_EDGE_WIDTH_DP * cachedDensity
            cachedTouchSlopPx = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        }.onFailure { err ->
            Log.w(TAG, "Failed to refresh cached display metrics", err)
        }
    }

    private fun pointerRawX(event: MotionEvent, pointerIndex: Int): Float {
        return if (pointerIndex == 0) {
            event.rawX
        } else {
            runCatching { event.getRawX(pointerIndex) }.getOrElse { event.getX(pointerIndex) }
        }
    }

    private fun pointerRawY(event: MotionEvent, pointerIndex: Int): Float {
        return if (pointerIndex == 0) {
            event.rawY
        } else {
            runCatching { event.getRawY(pointerIndex) }.getOrElse { event.getY(pointerIndex) }
        }
    }

    private fun buildWindowLayoutParams(): LayoutParams {
        val params = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
            // Intentionally non-touchable: touches arrive via the pilfering InputMonitorCompat
            // while normal touches continue flowing directly to underlying app windows.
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
        private const val EDGE_VERTICAL_MARGIN_DP = 16f
        private const val MIN_ARM_DRAG_DP = 16f
        private const val SETTING_BERRY_BLACK_THEME = "berry_black_theme"

        private val OBSERVED_SYSTEM_KEYS = arrayOf(
            Settings.System.EOS_PIE_ENABLED,
            Settings.System.EOS_PIE_EDGES,
            Settings.System.EOS_PIE_ZONE,
            Settings.System.EOS_PIE_STYLE,
            Settings.System.EOS_PIE_SHOW_STATUS,
            Settings.System.EOS_PIE_SCALE,
            Settings.System.EOS_PIE_ACTIONS,
        )

        private val OBSERVED_SECURE_KEYS = arrayOf(
            Settings.Secure.EOS_BLACK_THEME,
            SETTING_BERRY_BLACK_THEME,
        )
    }
}
