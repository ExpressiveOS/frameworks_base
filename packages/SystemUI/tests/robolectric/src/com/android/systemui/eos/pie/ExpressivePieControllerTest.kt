/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.pie

import android.content.pm.UserInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Rect
import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.os.Looper
import android.provider.Settings
import android.testing.TestableLooper
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import android.view.accessibility.AccessibilityManager
import android.window.WindowContext
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryInteractor
import com.android.systemui.eos.EosCompatShadowNativeSystemFonts
import com.android.systemui.eos.EosCompatShadowWindowManagerGlobal
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.flags.EnableSceneContainer
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.shared.system.InputChannelCompat
import com.android.systemui.shared.system.InputMonitorCompat
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import dagger.Lazy
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

@SmallTest
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    shadows = [
        EosCompatShadowWindowManagerGlobal::class,
        EosCompatShadowNativeSystemFonts::class,
    ]
)
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class ExpressivePieControllerTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var testDispatcher: TestDispatcher
    private lateinit var testScope: TestScope
    private lateinit var fakeClock: FakeSystemClock
    private lateinit var fakeExecutor: FakeExecutor
    private lateinit var fakeSettings: FakeSettings
    private lateinit var fakeGlobalSettings: FakeGlobalSettings
    private lateinit var fakeUserTracker: FakeUserTracker
    private lateinit var fakeConfigController: FakeConfigurationController
    private lateinit var windowManager: WindowManager
    private lateinit var uiWindowManager: WindowManager
    private lateinit var commandQueue: CommandQueue
    private lateinit var displayTracker: DisplayTracker
    private lateinit var keyguardStateController: KeyguardStateController
    private lateinit var keyguardInteractor: KeyguardInteractor
    private lateinit var dreamingFlow: MutableStateFlow<Boolean>
    private lateinit var deviceEntryInteractor: DeviceEntryInteractor
    private lateinit var deviceEnteredFlow: MutableStateFlow<Boolean>
    private lateinit var wakefulnessLifecycle: WakefulnessLifecycle
    private lateinit var shadeInteractor: ShadeInteractor
    private lateinit var shadeExpandedFlow: MutableStateFlow<Boolean>
    private lateinit var batteryController: BatteryController
    private lateinit var accessibilityManager: AccessibilityManager
    private lateinit var actionExecutor: PieActionExecutor
    private lateinit var glassSpecFlow: MutableStateFlow<ExpressiveGlassSpec>
    private lateinit var glassRepository: ExpressiveGlassRepository
    private lateinit var glassLightTiltTracker: GlassLightTiltTracker
    private lateinit var inputMonitor: InputMonitorCompat
    private lateinit var inputReceiver: InputChannelCompat.InputEventReceiver

    private var currentBounds = Rect(0, 0, 1080, 2400)
    private var currentImeBottomInset = 0
    private var currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_AWAKE
    private var createdMonitors = mutableListOf<InputMonitorCompat>()
    private var uiContextCreationCount = 0
    private val keyguardCallbacks = mutableListOf<KeyguardStateController.Callback>()
    private val wakefulnessObservers = mutableListOf<WakefulnessLifecycle.Observer>()
    private lateinit var controller: ExpressivePieController

    @Before
    fun setUp() {
        testDispatcher = UnconfinedTestDispatcher()
        testScope = TestScope(testDispatcher)
        fakeClock = FakeSystemClock()
        fakeExecutor = FakeExecutor(fakeClock)
        fakeSettings = FakeSettings(testDispatcher)
        fakeGlobalSettings = FakeGlobalSettings(testDispatcher)
        fakeUserTracker = FakeUserTracker()
        fakeConfigController = FakeConfigurationController()
        windowManager = mock()
        uiWindowManager = mock()
        commandQueue = mock()
        displayTracker = mock()
        keyguardStateController = mock()
        keyguardInteractor = mock()
        dreamingFlow = MutableStateFlow(false)
        deviceEntryInteractor = mock()
        deviceEnteredFlow = MutableStateFlow(true)
        wakefulnessLifecycle = mock()
        shadeInteractor = mock()
        shadeExpandedFlow = MutableStateFlow(false)
        batteryController = mock()
        accessibilityManager = mock()
        actionExecutor = mock()
        inputMonitor = mock()
        inputReceiver = mock()

        createdMonitors.clear()
        uiContextCreationCount = 0
        keyguardCallbacks.clear()
        wakefulnessObservers.clear()
        currentBounds = Rect(0, 0, 1080, 2400)
        currentImeBottomInset = 0
        currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_AWAKE

        whenever(displayTracker.defaultDisplayId).thenReturn(Display.DEFAULT_DISPLAY)
        whenever(keyguardStateController.isShowing).thenReturn(false)
        whenever(keyguardInteractor.isDreaming).thenReturn(dreamingFlow)
        whenever(deviceEntryInteractor.isDeviceEntered).thenReturn(deviceEnteredFlow)
        whenever(wakefulnessLifecycle.wakefulness).thenAnswer { currentWakefulness }
        whenever(shadeInteractor.isAnyExpanded).thenReturn(shadeExpandedFlow)
        whenever(accessibilityManager.isTouchExplorationEnabled).thenReturn(false)
        whenever(keyguardStateController.addCallback(any())).thenAnswer { inv ->
            keyguardCallbacks.add(inv.getArgument(0))
            Unit
        }
        whenever(keyguardStateController.removeCallback(any())).thenAnswer { inv ->
            keyguardCallbacks.remove(inv.getArgument(0) as KeyguardStateController.Callback)
            Unit
        }
        whenever(wakefulnessLifecycle.addObserver(any())).thenAnswer { inv ->
            wakefulnessObservers.add(inv.getArgument(0))
            Unit
        }
        whenever(wakefulnessLifecycle.removeObserver(any())).thenAnswer { inv ->
            wakefulnessObservers.remove(inv.getArgument(0) as WakefulnessLifecycle.Observer)
            Unit
        }
        whenever(inputMonitor.getInputReceiver(any(), any(), any())).thenReturn(inputReceiver)
        whenever(uiWindowManager.currentWindowMetrics).thenAnswer {
            val insets = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, currentImeBottomInset))
                .build()
            WindowMetrics(Rect(currentBounds), insets)
        }

        glassSpecFlow = MutableStateFlow(ExpressiveGlassSpec())
        glassRepository = mock()
        whenever(glassRepository.spec).thenReturn(glassSpecFlow)
        glassLightTiltTracker = mock()
        whenever(glassLightTiltTracker.lightDirection)
            .thenReturn(MutableStateFlow(ExpressiveGlassShader.DEFAULT_LIGHT_DIR))
        controller = ExpressivePieController(
            context = mContext,
            mainExecutor = fakeExecutor,
            applicationScope = testScope,
            systemSettings = fakeSettings,
            secureSettings = fakeSettings,
            globalSettings = fakeGlobalSettings,
            windowManager = windowManager,
            configurationController = fakeConfigController,
            commandQueue = commandQueue,
            userTracker = fakeUserTracker,
            displayTracker = displayTracker,
            keyguardStateController = keyguardStateController,
            keyguardInteractor = keyguardInteractor,
            deviceEntryInteractor = Lazy { deviceEntryInteractor },
            wakefulnessLifecycle = wakefulnessLifecycle,
            shadeInteractor = shadeInteractor,
            batteryController = batteryController,
            accessibilityManager = accessibilityManager,
            actionExecutor = actionExecutor,
            glassRepository = glassRepository,
            glassLightTiltTracker = glassLightTiltTracker,
        )
        controller.uiContextFactory = { ctx, _ ->
            uiContextCreationCount++
            ctx
        }
        controller.windowManagerFactory = { uiWindowManager }
        controller.inputMonitorFactory = { _, _, _ ->
            createdMonitors.add(inputMonitor)
            inputMonitor
        }
    }

    @After
    fun tearDown() {
        controller.stop()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun parseActions_supportsMoreThanSixItemsAndPreservesOrder() {
        val raw = "camera,assistant,qs,notifications,flashlight,screenshot,power,home"
        val parsed = PieConfig.parseActions(raw)

        assertThat(parsed).containsExactly(
            PieActionId.CAMERA,
            PieActionId.ASSISTANT,
            PieActionId.QS,
            PieActionId.NOTIFICATIONS,
            PieActionId.FLASHLIGHT,
            PieActionId.SCREENSHOT,
            PieActionId.POWER_MENU,
            PieActionId.HOME,
        ).inOrder()

        assertThat(PieConfig.parseActions(PieConfig.DEFAULT_ACTIONS_RAW))
            .containsExactlyElementsIn(PieConfig.DEFAULT_ACTIONS)
            .inOrder()
    }

    @Test
    fun parseActions_filtersUnknownsDeduplicatesAndFallsBackWhenEmpty() {
        val parsed = PieConfig.parseActions(" ,back, unknown,HOME, back, recents, bogus ")
        assertThat(parsed).containsExactly(
            PieActionId.BACK,
            PieActionId.HOME,
            PieActionId.RECENTS,
        ).inOrder()

        assertThat(PieConfig.parseActions("invalid, , foo")).isEqualTo(PieConfig.DEFAULT_ACTIONS)

        val tenActions = PieConfig.parseActions(
            "back,home,recents,notifications,qs,flashlight,screenshot,power,assistant,camera"
        )
        assertThat(tenActions).hasSize(9)
        assertThat(tenActions.last()).isEqualTo(PieActionId.ASSISTANT)

        assertThat(PieConfig.clampScale(20)).isEqualTo(60)
        assertThat(PieConfig.clampScale(100)).isEqualTo(100)
        assertThat(PieConfig.clampScale(220)).isEqualTo(150)
    }

    @Test
    fun computeRadii_andClampPivotY_keepFullRingOnScreenAndErgonomicDepth() {
        val density = 3f
        val minRadii = PieConfig.computeRadii(density, 0.6f)
        assertThat(minRadii.innerMinPx).isAtLeast(28f * density - 0.01f)
        assertThat(minRadii.innerMaxPx - minRadii.innerMinPx).isAtLeast(48f * density - 0.01f)
        assertThat(minRadii.outerMaxPx - minRadii.outerMinPx).isAtLeast(44f * density - 0.01f)

        val normalRadii = PieConfig.computeRadii(density, 1.0f)
        assertThat(normalRadii.innerMinPx).isWithin(0.01f).of(36f * density)
        assertThat(normalRadii.innerMaxPx).isWithin(0.01f).of(84f * density)
        assertThat(normalRadii.outerMinPx).isWithin(0.01f).of(88f * density)
        assertThat(normalRadii.outerMaxPx).isWithin(0.01f).of(140f * density)

        val r3 = normalRadii.outerMaxPx
        val margin = 16f * density
        assertThat(PieConfig.clampPivotY(2390f, r3, margin, 2400))
            .isWithin(0.01f).of(2400f - r3 - margin)
        assertThat(PieConfig.clampPivotY(10f, r3, margin, 2400))
            .isWithin(0.01f).of(r3 + margin)
        assertThat(PieConfig.clampPivotY(100f, r3, margin, 400))
            .isWithin(0.01f).of(200f)
    }

    @Test
    fun isInTriggerZone_respectsLeftRightBothZonesAndImeExclusion() {
        val leftBottom = PieConfig(enabled = true, edge = PieEdge.LEFT, zone = PieZone.BOTTOM_THIRD)
        assertThat(leftBottom.isInTriggerZone(10f, 1800f, 1080, 2400, 48f, 0)).isTrue()
        assertThat(leftBottom.isInTriggerZone(1065f, 1800f, 1080, 2400, 48f, 0)).isFalse()
        assertThat(leftBottom.isInTriggerZone(10f, 1000f, 1080, 2400, 48f, 0)).isFalse()
        assertThat(leftBottom.isInTriggerZone(80f, 1800f, 1080, 2400, 48f, 0)).isFalse()

        val rightMiddle = PieConfig(enabled = true, edge = PieEdge.RIGHT, zone = PieZone.MIDDLE_THIRD)
        assertThat(rightMiddle.isInTriggerZone(1065f, 1200f, 1080, 2400, 48f, 0)).isTrue()
        assertThat(rightMiddle.isInTriggerZone(10f, 1200f, 1080, 2400, 48f, 0)).isFalse()
        assertThat(rightMiddle.isInTriggerZone(1065f, 200f, 1080, 2400, 48f, 0)).isFalse()
        assertThat(rightMiddle.isInTriggerZone(1065f, 2200f, 1080, 2400, 48f, 0)).isFalse()

        val bothFull = PieConfig(enabled = true, edge = PieEdge.BOTH, zone = PieZone.FULL_EDGE)
        assertThat(bothFull.isInTriggerZone(10f, 100f, 1080, 2400, 48f, 0)).isTrue()
        assertThat(bothFull.isInTriggerZone(1065f, 2300f, 1080, 2400, 48f, 0)).isTrue()
        assertThat(bothFull.isInTriggerZone(10f, 1700f, 1080, 2400, 48f, 750)).isFalse()
        assertThat(bothFull.isInTriggerZone(10f, 1600f, 1080, 2400, 48f, 750)).isTrue()
        assertThat(bothFull.isInTriggerZone(10f, 100f, 0, 2400, 48f, 0)).isFalse()
    }

    @Test
    fun isInTriggerZone_updatesWithFoldableDisplayBounds() {
        currentBounds = Rect(0, 0, 1080, 2424)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_EDGES, PieEdge.RIGHT.id, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.BOTTOM_THIRD.id, 0)
        controller.start()

        assertThat(controller.cachedDisplayBoundsForTest).isEqualTo(Rect(0, 0, 1080, 2424))

        // Unfold to inner display 2076x2152 and dispatch config change BEFORE sending touches.
        currentBounds = Rect(0, 0, 2076, 2152)
        fakeConfigController.notifyConfigurationChanged()
        fakeExecutor.runAllReady()

        assertThat(controller.cachedDisplayBoundsForTest).isEqualTo(Rect(0, 0, 2076, 2152))
        val sw = StringWriter()
        controller.dump(PrintWriter(sw), emptyArray())
        assertThat(sw.toString()).contains("cachedDisplayBounds=Rect(0, 0 - 2076, 2152)")

        clearInvocations(uiWindowManager)

        val oldEdgeDown = motionEvent(MotionEvent.ACTION_DOWN, 1060f, 2000f, 0L)
        val newEdgeDown = motionEvent(MotionEvent.ACTION_DOWN, 2060f, 1800f, 400L)
        try {
            controller.handleInputEvent(oldEdgeDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).pilferPointers()

            controller.handleInputEvent(newEdgeDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(inputMonitor).pilferPointers()
            verify(uiWindowManager, never()).currentWindowMetrics
        } finally {
            oldEdgeDown.recycle()
            newEdgeDown.recycle()
        }
    }

    @Test
    fun configChanges_reuseSingleWindowContextAndCoalesceRefresh() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()
        assertThat(uiContextCreationCount).isEqualTo(1)
        clearInvocations(uiWindowManager)

        fakeConfigController.notifyConfigurationChanged()
        controller.onMaxBoundsChanged()
        controller.onDensityOrFontScaleChanged()
        fakeExecutor.runAllReady()

        assertThat(uiContextCreationCount).isEqualTo(1)
        verify(uiWindowManager, times(1)).currentWindowMetrics
    }

    @Test
    fun reenableAfterRotationWhileDisabled_refreshesBoundsAndReleasesTokenWhileDisabled() {
        val mockWinCtx: WindowContext = mock()
        whenever(mockWinCtx.resources).thenReturn(mContext.resources)
        whenever(mockWinCtx.getSystemService(WindowManager::class.java)).thenReturn(uiWindowManager)
        controller.uiContextFactory = { ctx, _ ->
            uiContextCreationCount++
            if (uiContextCreationCount == 1) mockWinCtx else ctx
        }

        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.FULL_EDGE.id, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()
        assertThat(uiContextCreationCount).isEqualTo(1)
        assertThat(controller.cachedDisplayBoundsForTest).isEqualTo(Rect(0, 0, 1080, 2400))

        // Disabling must release the WindowContext token immediately.
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 0, 0)
        fakeExecutor.runAllReady()
        verify(mockWinCtx, times(1)).release()

        // Rotate/unfold to landscape while disabled, then re-enable.
        currentBounds = Rect(0, 0, 2400, 1080)
        fakeConfigController.notifyConfigurationChanged()
        fakeExecutor.runAllReady()
        assertThat(uiContextCreationCount).isEqualTo(1)

        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeExecutor.runAllReady()
        assertThat(uiContextCreationCount).isEqualTo(2)
        assertThat(controller.cachedDisplayBoundsForTest).isEqualTo(Rect(0, 0, 2400, 1080))

        val staleEdgeDown = motionEvent(MotionEvent.ACTION_DOWN, 1060f, 600f, 100L)
        val staleEdgeUp = motionEvent(MotionEvent.ACTION_UP, 1060f, 600f, 450L)
        val landscapeRightDown = motionEvent(MotionEvent.ACTION_DOWN, 2390f, 600f, 600L)
        val landscapeRightUp = motionEvent(MotionEvent.ACTION_UP, 2390f, 600f, 950L)
        try {
            controller.handleInputEvent(staleEdgeDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).pilferPointers()
            verify(uiWindowManager, never()).addView(any(), any())
            controller.handleInputEvent(staleEdgeUp)

            controller.handleInputEvent(landscapeRightDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, times(1)).pilferPointers()
            verify(uiWindowManager, times(1)).addView(any(), any())
            controller.handleInputEvent(landscapeRightUp)
        } finally {
            staleEdgeDown.recycle()
            staleEdgeUp.recycle()
            landscapeRightDown.recycle()
            landscapeRightUp.recycle()
        }
    }

    @Test
    fun disabledAtStart_defersWindowContextUntilEnabled_andStopReleasesIt() {
        val mockWinCtx: WindowContext = mock()
        whenever(mockWinCtx.resources).thenReturn(mContext.resources)
        whenever(mockWinCtx.getSystemService(WindowManager::class.java)).thenReturn(uiWindowManager)
        controller.uiContextFactory = { _, _ ->
            uiContextCreationCount++
            mockWinCtx
        }

        // Disabled at start -> zero WindowContext created even across config changes.
        controller.start()
        fakeConfigController.notifyConfigurationChanged()
        fakeExecutor.runAllReady()
        assertThat(uiContextCreationCount).isEqualTo(0)

        // Enabling creates exactly one WindowContext; stop() releases it cleanly.
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeExecutor.runAllReady()
        assertThat(uiContextCreationCount).isEqualTo(1)

        controller.stop()
        verify(mockWinCtx).release()
    }

    @Test
    fun setImeWindowStatus_detachesAlreadyOpenPie() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val up = motionEvent(MotionEvent.ACTION_UP, 10f, 2000f, 400L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager).addView(any(), any())

            controller.setImeWindowStatus(
                Display.DEFAULT_DISPLAY,
                InputMethodService.IME_VISIBLE,
                0,
                false,
            )
            verify(uiWindowManager).removeViewImmediate(any())
            controller.handleInputEvent(up)
            verify(actionExecutor, never()).execute(any())
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    @Test
    fun nonEdgeTouches_makeZeroWindowManagerBinderCalls() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()
        clearInvocations(uiWindowManager)

        val down = motionEvent(MotionEvent.ACTION_DOWN, 540f, 1200f, 100L)
        val move = motionEvent(MotionEvent.ACTION_MOVE, 560f, 1200f, 116L)
        val up = motionEvent(MotionEvent.ACTION_UP, 560f, 1200f, 132L)
        try {
            controller.handleInputEvent(down)
            controller.handleInputEvent(move)
            controller.handleInputEvent(up)
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
        }

        verify(uiWindowManager, never()).currentWindowMetrics
    }

    @Test
    fun nonTouchscreenOrStylusEvent_isIgnored() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val mouseDown = multiPointerEvent(
            action = MotionEvent.ACTION_DOWN,
            eventTime = 100L,
            ids = intArrayOf(0),
            xs = floatArrayOf(10f),
            ys = floatArrayOf(2000f),
            source = InputDevice.SOURCE_MOUSE,
            toolType = MotionEvent.TOOL_TYPE_MOUSE,
        )
        val stylusDown = multiPointerEvent(
            action = MotionEvent.ACTION_DOWN,
            eventTime = 500L,
            ids = intArrayOf(0),
            xs = floatArrayOf(10f),
            ys = floatArrayOf(2000f),
            source = InputDevice.SOURCE_TOUCHSCREEN,
            toolType = MotionEvent.TOOL_TYPE_STYLUS,
        )
        try {
            controller.handleInputEvent(mouseDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()

            controller.handleInputEvent(stylusDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()

            verify(inputMonitor, never()).pilferPointers()
            verify(uiWindowManager, never()).addView(any(), any())
        } finally {
            mouseDown.recycle()
            stylusDown.recycle()
        }
    }

    @Test
    fun setImeWindowStatus_suppressesMiddleThirdAndFullEdgeKeyboardTouches() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.MIDDLE_THIRD.id, 0)
        controller.start()
        clearInvocations(uiWindowManager)

        controller.setImeWindowStatus(
            Display.DEFAULT_DISPLAY,
            InputMethodService.IME_VISIBLE,
            0,
            false,
        )
        verify(uiWindowManager, never()).currentWindowMetrics

        val blockedDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2400f * 0.6f, 100L)
        val restoredDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2400f * 0.5f, 500L)
        try {
            controller.handleInputEvent(blockedDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).pilferPointers()
            verify(uiWindowManager, never()).addView(any(), any())

            controller.setImeWindowStatus(Display.DEFAULT_DISPLAY, 0, 0, false)
            controller.handleInputEvent(restoredDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(inputMonitor).pilferPointers()
        } finally {
            blockedDown.recycle()
            restoredDown.recycle()
        }
    }

    @Test
    fun resolveSelectedSlice_matchesLeftAndRightSemicirclesTopMiddleBottom() {
        val inner = listOf(PieActionId.BACK, PieActionId.HOME, PieActionId.RECENTS)
        val outer = listOf(
            PieActionId.NOTIFICATIONS,
            PieActionId.FLASHLIGHT,
            PieActionId.SCREENSHOT,
            PieActionId.POWER_MENU,
        )

        assertThat(PieConfig.resolveSelectedSlice(20f, -56f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.BACK)
        assertThat(PieConfig.resolveSelectedSlice(60f, 0f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.HOME)
        assertThat(PieConfig.resolveSelectedSlice(20f, 56f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.RECENTS)

        assertThat(PieConfig.resolveSelectedSlice(25f, -112f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.NOTIFICATIONS)
        assertThat(PieConfig.resolveSelectedSlice(105f, -45f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.FLASHLIGHT)
        assertThat(PieConfig.resolveSelectedSlice(105f, 45f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.SCREENSHOT)
        assertThat(PieConfig.resolveSelectedSlice(25f, 112f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.POWER_MENU)

        assertThat(PieConfig.resolveSelectedSlice(-20f, 56f, true, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.BACK)
        assertThat(PieConfig.resolveSelectedSlice(-60f, 0f, true, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.HOME)
        assertThat(PieConfig.resolveSelectedSlice(-20f, -56f, true, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.RECENTS)

        assertThat(PieConfig.resolveSelectedSlice(-25f, 112f, true, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.NOTIFICATIONS)
        assertThat(PieConfig.resolveSelectedSlice(-105f, 45f, true, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.FLASHLIGHT)
        assertThat(PieConfig.resolveSelectedSlice(-105f, -45f, true, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.SCREENSHOT)
        assertThat(PieConfig.resolveSelectedSlice(-25f, -112f, true, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.POWER_MENU)

        assertThat(PieConfig.resolveSelectedSlice(10f, 0f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isNull()
        assertThat(PieConfig.resolveSelectedSlice(220f, 0f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isNull()
    }

    @Test
    fun resolveSelectedSlice_threeOrFewerActionsUsesOuterRingFallback() {
        val inner = listOf(PieActionId.BACK, PieActionId.HOME, PieActionId.RECENTS)
        val outer = emptyList<PieActionId>()

        assertThat(PieConfig.resolveSelectedSlice(25f, -112f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.BACK)
        assertThat(PieConfig.resolveSelectedSlice(115f, 0f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.HOME)
        assertThat(PieConfig.resolveSelectedSlice(25f, 112f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isEqualTo(PieActionId.RECENTS)
    }

    @Test
    fun holdStateMachine_fastSwipeExceedingSlopCancelsWithoutPilfering() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val slop = ViewConfiguration.get(mContext).scaledTouchSlop.toFloat()
        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val move = motionEvent(MotionEvent.ACTION_MOVE, 10f + slop + 12f, 2000f, 130L)
        try {
            controller.handleInputEvent(down)
            controller.handleInputEvent(move)

            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()

            verify(inputMonitor, never()).pilferPointers()
            verify(uiWindowManager, never()).addView(any(), any())
        } finally {
            down.recycle()
            move.recycle()
        }
    }

    @Test
    fun holdStateMachine_stationaryHoldAt250msOpensAndPilfers() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val move = motionEvent(MotionEvent.ACTION_MOVE, 10f + 60f * density, 2000f, 360L)
        val up = motionEvent(MotionEvent.ACTION_UP, 10f + 60f * density, 2000f, 380L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(200L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).pilferPointers()
            verify(uiWindowManager, never()).addView(any(), any())

            fakeClock.advanceTime(50L)
            fakeExecutor.runAllReady()
            verify(inputMonitor).pilferPointers()
            verify(uiWindowManager).addView(any(), any())

            controller.handleInputEvent(move)
            controller.handleInputEvent(up)

            verify(uiWindowManager).removeViewImmediate(any())
            verify(windowManager, never()).addView(any(), any())
            verify(windowManager, never()).removeViewImmediate(any())
            verify(windowManager, never()).currentWindowMetrics
            verify(actionExecutor).execute(PieActionId.HOME)
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
        }
    }

    @Test
    fun stationaryReleaseAfterBottomClamp_executesNothing() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_EDGES, PieEdge.BOTH.id, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.BOTTOM_THIRD.id, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        val clampedY = PieConfig.clampPivotY(
            2385f,
            PieConfig.computeRadii(density, 1f).outerMaxPx,
            16f * density,
            2400,
        )
        assertThat(clampedY).isLessThan(2300f)

        val events = mutableListOf<MotionEvent>()
        try {
            // Stationary hold+release at both inner-clamped (2300f) and outer-clamped (2385f)
            // on left AND right edges must never run RECENTS/POWER_MENU/BACK/NOTIFICATIONS.
            for (y in floatArrayOf(2300f, 2385f)) {
                for (x in floatArrayOf(10f, 1070f)) {
                    val down = motionEvent(MotionEvent.ACTION_DOWN, x, y, 100L).also(events::add)
                    val up = motionEvent(MotionEvent.ACTION_UP, x, y, 380L).also(events::add)
                    controller.handleInputEvent(down)
                    fakeClock.advanceTime(250L)
                    fakeExecutor.runAllReady()
                    controller.handleInputEvent(up)
                }
            }
            verify(actionExecutor, never()).execute(any())

            // Minor jitter (~12.8dp <= 16dp) after opening in clamped bottom corner must not arm.
            val jitterDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2385f, 600L).also(events::add)
            val jitterMove = motionEvent(
                MotionEvent.ACTION_MOVE,
                10f + 10f * density,
                2385f + 8f * density,
                860L,
            ).also(events::add)
            val jitterUp = motionEvent(
                MotionEvent.ACTION_UP,
                10f + 10f * density,
                2385f + 8f * density,
                880L,
            ).also(events::add)
            controller.handleInputEvent(jitterDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            controller.handleInputEvent(jitterMove)
            controller.handleInputEvent(jitterUp)
            verify(actionExecutor, never()).execute(any())

            // Dragging past arm threshold after opening on clamped bottom corner still executes.
            val dragDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2385f, 1000L).also(events::add)
            val dragMove = motionEvent(
                MotionEvent.ACTION_MOVE,
                25f * density,
                clampedY + 112f * density,
                1260L,
            ).also(events::add)
            val dragUp = motionEvent(
                MotionEvent.ACTION_UP,
                25f * density,
                clampedY + 112f * density,
                1280L,
            ).also(events::add)
            controller.handleInputEvent(dragDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            controller.handleInputEvent(dragMove)
            controller.handleInputEvent(dragUp)
            verify(actionExecutor).execute(PieActionId.POWER_MENU)
        } finally {
            events.forEach { it.recycle() }
        }
    }

    @Test
    fun stationaryReleaseAtScale60_executesNothing() {
        val density = mContext.resources.displayMetrics.density
        assertThat(PieConfig.computeRadii(density, 0.6f).innerMinPx)
            .isAtLeast(28f * density - 0.01f)

        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_SCALE, 60, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.FULL_EDGE.id, 0)
        controller.start()

        val down = motionEvent(MotionEvent.ACTION_DOWN, 22f * density, 1200f, 100L)
        val up = motionEvent(MotionEvent.ACTION_UP, 22f * density, 1200f, 380L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            controller.handleInputEvent(up)
            verify(actionExecutor, never()).execute(any())
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    @Test
    fun holdStateMachine_bottomEdgeTouchClampsPivotSoBottomSliceRemainsSelectable() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.FULL_EDGE.id, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        val radii = PieConfig.computeRadii(density, 1f)
        val clampedY = PieConfig.clampPivotY(2390f, radii.outerMaxPx, 16f * density, 2400)
        assertThat(clampedY).isLessThan(2390f)

        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2390f, 100L)
        val move = motionEvent(
            MotionEvent.ACTION_MOVE,
            25f * density,
            clampedY + 112f * density,
            360L,
        )
        val up = motionEvent(
            MotionEvent.ACTION_UP,
            25f * density,
            clampedY + 112f * density,
            380L,
        )
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()

            controller.handleInputEvent(move)
            controller.handleInputEvent(up)

            verify(actionExecutor).execute(PieActionId.POWER_MENU)
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
        }
    }

    @Test
    fun multitouch_secondaryPointerLiftDoesNotHijackActivePointer() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val moveHome = motionEvent(MotionEvent.ACTION_MOVE, 60f * density, 2000f, 360L)
        val ptrDown2 = multiPointerEvent(
            action = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            eventTime = 370L,
            ids = intArrayOf(0, 1),
            xs = floatArrayOf(60f * density, 25f * density),
            ys = floatArrayOf(2000f, 2000f + 112f * density),
        )
        val ptrUpSecondary = multiPointerEvent(
            action = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            eventTime = 380L,
            ids = intArrayOf(0, 1),
            xs = floatArrayOf(60f * density, 25f * density),
            ys = floatArrayOf(2000f, 2000f + 112f * density),
        )
        val upPrimary = motionEvent(MotionEvent.ACTION_UP, 60f * density, 2000f, 400L)

        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            controller.handleInputEvent(moveHome)
            controller.handleInputEvent(ptrDown2)
            controller.handleInputEvent(ptrUpSecondary)

            verify(actionExecutor, never()).execute(any())

            controller.handleInputEvent(upPrimary)
            verify(actionExecutor).execute(PieActionId.HOME)
        } finally {
            down.recycle()
            moveHome.recycle()
            ptrDown2.recycle()
            ptrUpSecondary.recycle()
            upPrimary.recycle()
        }
    }

    @Test
    fun holdStateMachine_cancelDetachesWithoutExecuting() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val move = motionEvent(MotionEvent.ACTION_MOVE, 10f + 60f * density, 2000f, 360L)
        val cancel = motionEvent(MotionEvent.ACTION_CANCEL, 10f + 60f * density, 2000f, 380L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()

            controller.handleInputEvent(move)
            controller.handleInputEvent(cancel)

            verify(uiWindowManager).removeViewImmediate(any())
            verify(actionExecutor, never()).execute(any())
        } finally {
            down.recycle()
            move.recycle()
            cancel.recycle()
        }
    }

    @Test
    fun configChangeMidOpen_cancelsWithoutExecuting() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val move = motionEvent(MotionEvent.ACTION_MOVE, 10f + 60f * density, 2000f, 360L)
        val up = motionEvent(MotionEvent.ACTION_UP, 10f + 60f * density, 2000f, 380L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            controller.handleInputEvent(move)

            currentBounds = Rect(0, 0, 2400, 1080)
            fakeConfigController.notifyConfigurationChanged()
            fakeExecutor.runAllReady()

            verify(uiWindowManager).removeViewImmediate(any())
            controller.handleInputEvent(up)
            verify(actionExecutor, never()).execute(any())
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
        }
    }

    @Test
    fun openPieFromHold_addViewFailureDoesNotOrphanView() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        doThrow(WindowManager.BadTokenException("test failure"))
            .whenever(uiWindowManager).addView(any(), any())

        val down1 = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val up1 = motionEvent(MotionEvent.ACTION_UP, 10f, 2000f, 400L)
        val down2 = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 600L)
        try {
            controller.handleInputEvent(down1)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).pilferPointers()
            controller.handleInputEvent(up1)

            doNothing().whenever(uiWindowManager).addView(any(), any())
            controller.handleInputEvent(down2)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager, times(2)).addView(any(), any())
            verify(inputMonitor).pilferPointers()
        } finally {
            down1.recycle()
            up1.recycle()
            down2.recycle()
        }
    }

    @Test
    fun disabledConfig_disposesInputMonitor() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()
        fakeExecutor.runAllReady()
        assertThat(createdMonitors).hasSize(1)

        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 0, 0)
        fakeExecutor.runAllReady()

        verify(inputMonitor).dispose()
        verify(inputReceiver).dispose()
    }

    @Test
    fun keyguardShowing_suppressesAtDownMidHoldAndMidOpen() {
        whenever(keyguardStateController.isShowing).thenReturn(true)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val blockedDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        try {
            controller.handleInputEvent(blockedDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).pilferPointers()
            verify(uiWindowManager, never()).addView(any(), any())
        } finally {
            blockedDown.recycle()
        }

        whenever(keyguardStateController.isShowing).thenReturn(false)
        val midHoldDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 500L)
        try {
            controller.handleInputEvent(midHoldDown)
            fakeClock.advanceTime(120L)
            whenever(keyguardStateController.isShowing).thenReturn(true)
            keyguardCallbacks.forEach { it.onKeyguardShowingChanged() }
            fakeClock.advanceTime(200L)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).pilferPointers()
            verify(uiWindowManager, never()).addView(any(), any())
        } finally {
            midHoldDown.recycle()
        }

        whenever(keyguardStateController.isShowing).thenReturn(false)
        val density = mContext.resources.displayMetrics.density
        val openDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 1000L)
        val openMove = motionEvent(MotionEvent.ACTION_MOVE, 60f * density, 2000f, 1300L)
        val openUp = motionEvent(MotionEvent.ACTION_UP, 60f * density, 2000f, 1320L)
        try {
            controller.handleInputEvent(openDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            controller.handleInputEvent(openMove)
            whenever(keyguardStateController.isShowing).thenReturn(true)
            controller.handleInputEvent(openUp)
            verify(actionExecutor, never()).execute(any())
        } finally {
            openDown.recycle()
            openMove.recycle()
            openUp.recycle()
        }
    }

    @Test
    @EnableSceneContainer
    fun sceneContainer_lockscreenAndBouncerBlockPieExecution() {
        assertThat(SceneContainerFlag.isEnabled).isTrue()
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        // Lockscreen/Bouncer active under SceneContainer (deviceEntered == false)
        deviceEnteredFlow.value = false
        fakeExecutor.runAllReady()

        val density = mContext.resources.displayMetrics.density
        val blockedDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val openDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 500L)
        val openMove = motionEvent(MotionEvent.ACTION_MOVE, 60f * density, 2000f, 800L)
        val openUp = motionEvent(MotionEvent.ACTION_UP, 60f * density, 2000f, 820L)
        try {
            controller.handleInputEvent(blockedDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager, never()).addView(any(), any())

            // Unlock to GONE scene, open pie, then transition back to Bouncer/Lockscreen mid-open.
            deviceEnteredFlow.value = true
            fakeExecutor.runAllReady()
            controller.handleInputEvent(openDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager).addView(any(), any())
            controller.handleInputEvent(openMove)

            deviceEnteredFlow.value = false
            fakeExecutor.runAllReady()
            verify(uiWindowManager).removeViewImmediate(any())
            controller.handleInputEvent(openUp)
            verify(actionExecutor, never()).execute(any())
        } finally {
            blockedDown.recycle()
            openDown.recycle()
            openMove.recycle()
            openUp.recycle()
        }
    }

    @Test
    fun isDreaming_suppressesTriggerAndDetachesOpenPie() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        dreamingFlow.value = true
        fakeExecutor.runAllReady()

        val blockedDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val openDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 500L)
        val openUp = motionEvent(MotionEvent.ACTION_UP, 10f, 2000f, 800L)
        try {
            controller.handleInputEvent(blockedDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager, never()).addView(any(), any())

            dreamingFlow.value = false
            fakeExecutor.runAllReady()
            controller.handleInputEvent(openDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager).addView(any(), any())

            dreamingFlow.value = true
            fakeExecutor.runAllReady()
            verify(uiWindowManager).removeViewImmediate(any())
            controller.handleInputEvent(openUp)
            verify(actionExecutor, never()).execute(any())
        } finally {
            blockedDown.recycle()
            openDown.recycle()
            openUp.recycle()
        }
    }

    @Test
    fun wakefulnessGoingToSleep_detachesOpenPieAndSuppressesTrigger() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val move = motionEvent(MotionEvent.ACTION_MOVE, 60f * density, 2000f, 360L)
        val up = motionEvent(MotionEvent.ACTION_UP, 60f * density, 2000f, 380L)
        val asleepDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 500L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            controller.handleInputEvent(move)

            currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_GOING_TO_SLEEP
            wakefulnessObservers.forEach { it.onStartedGoingToSleep() }
            verify(uiWindowManager).removeViewImmediate(any())

            controller.handleInputEvent(up)
            verify(actionExecutor, never()).execute(any())

            currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_ASLEEP
            controller.handleInputEvent(asleepDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager, times(1)).addView(any(), any())
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
            asleepDown.recycle()
        }
    }

    @Test
    fun shadeExpanded_suppressesTriggerAndDetachesOpenPie() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        shadeExpandedFlow.value = true
        fakeExecutor.runAllReady()

        val blockedDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val openDown = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 500L)
        val openUp = motionEvent(MotionEvent.ACTION_UP, 10f, 2000f, 800L)
        try {
            controller.handleInputEvent(blockedDown)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager, never()).addView(any(), any())

            shadeExpandedFlow.value = false
            fakeExecutor.runAllReady()
            controller.handleInputEvent(openDown)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager).addView(any(), any())

            shadeExpandedFlow.value = true
            fakeExecutor.runAllReady()
            verify(uiWindowManager).removeViewImmediate(any())
            controller.handleInputEvent(openUp)
            verify(actionExecutor, never()).execute(any())
        } finally {
            blockedDown.recycle()
            openDown.recycle()
            openUp.recycle()
        }
    }

    @Test
    fun touchExplorationEnabled_suppressesTrigger() {
        whenever(accessibilityManager.isTouchExplorationEnabled).thenReturn(true)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(300L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager, never()).addView(any(), any())
            verify(inputMonitor, never()).pilferPointers()
        } finally {
            down.recycle()
        }
    }

    @Test
    fun userSwitch_detachesOpenPieAndFiltersOtherUserContentChanges() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 10)
        controller.start()
        fakeExecutor.runAllReady()

        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L)
        val up = motionEvent(MotionEvent.ACTION_UP, 10f, 2000f, 400L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()
            verify(uiWindowManager).addView(any(), any())

            val user0 = UserInfo(0, "Owner", UserInfo.FLAG_PRIMARY)
            val user10 = UserInfo(10, "Work", 0)
            fakeUserTracker.set(listOf(user0, user10), 1)
            fakeExecutor.runAllReady()

            verify(uiWindowManager).removeViewImmediate(any())
            controller.handleInputEvent(up)
            verify(actionExecutor, never()).execute(any())

            fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 0, 0)
            fakeExecutor.runAllReady()
            verify(inputMonitor, never()).dispose()

            fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 0, 10)
            fakeExecutor.runAllReady()
            verify(inputMonitor, times(1)).dispose()
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    @Test
    fun malformedSettings_fallbackCleanlyThroughController() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putStringForUser(Settings.System.EOS_PIE_SCALE, "abc", 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_EDGES, 99, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, -5, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_STYLE, 77, 0)
        fakeSettings.putStringForUser(Settings.System.EOS_PIE_ACTIONS, ",,,", 0)

        controller.start()
        fakeExecutor.runAllReady()

        val sw = StringWriter()
        controller.dump(PrintWriter(sw), emptyArray())
        val dump = sw.toString()
        assertThat(dump).contains("enabled=true")
        assertThat(dump).contains("edge=BOTH")
        assertThat(dump).contains("zone=BOTTOM_THIRD")
        assertThat(dump).contains("style=CLASSIC")
        assertThat(dump).contains("scale=100%")
        assertThat(dump).contains("actions=${PieConfig.DEFAULT_ACTIONS_RAW}")
    }

    @Test
    fun pieView_rendersAllStylesAndClampsStatusHeader() {
        val density = mContext.resources.displayMetrics.density
        val view = ExpressivePieView(mContext)
        assertThat(view.hasOverlappingRendering()).isFalse()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1080, 2400)
        val bitmap = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        for (style in PieVisualStyle.entries) {
            val cfg = PieConfig(
                enabled = true,
                edge = PieEdge.BOTH,
                zone = PieZone.FULL_EDGE,
                style = style,
                showStatus = true,
                scalePercent = 110,
                actions = PieConfig.DEFAULT_ACTIONS,
            )

            view.show(cfg, 0f, 20f, false, 1080, 2400, 87, false)
            view.updateSelection(PieActionId.HOME, "Home")
            assertThat(view.contentDescription.toString()).isEqualTo("Home")
            view.draw(canvas)
            assertHeaderNonOverlapping(
                header = view.headerBoundsForTest,
                pivotX = 0f,
                pivotY = 20f,
                outerRadiusPx = view.outerRadiusPxForTest,
                viewportWidth = 1080f,
                viewportHeight = 2400f,
                verticalMarginPx = 48f * density,
            )

            view.show(cfg, 1080f, 2380f, true, 1080, 2400, 42, true)
            view.updateSelection(PieActionId.POWER_MENU, "Power menu")
            view.draw(canvas)
            assertHeaderNonOverlapping(
                header = view.headerBoundsForTest,
                pivotX = 1080f,
                pivotY = 2380f,
                outerRadiusPx = view.outerRadiusPxForTest,
                viewportWidth = 1080f,
                viewportHeight = 2400f,
                verticalMarginPx = 48f * density,
            )
        }
        view.dismissImmediate()
        bitmap.recycle()
    }

    @Test
    fun pieView_nightModeFrostedGlassHeaderMeetsWcagAAWithBlurOn() {
        val nightConfig = Configuration(mContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_YES
        }
        val nightContext = mContext.createConfigurationContext(nightConfig)
        val view = ExpressivePieView(nightContext)
        view.hardwareBlurAvailableOverrideForTest = true

        val frostedCfg = PieConfig(
            enabled = true,
            style = PieVisualStyle.FROSTED_GLASS,
            showStatus = true,
            actions = PieConfig.DEFAULT_ACTIONS,
        )
        view.show(frostedCfg, 0f, 1200f, false, 1080, 2400, 88, false)
        assertThat(view.isBlurActiveForTest).isTrue()
        assertWorstCaseContrast(view.headerTextColorForTest, view.headerBgColorForTest, 4.5)
        assertWorstCaseContrast(view.idleIconTintForTest, view.idleFillColorForTest, 3.0)
        assertWorstCaseContrast(view.activeIconTintForTest, view.activeFillColorForTest, 3.0)
        view.dismissImmediate()
    }

    @Test
    fun pieView_frostedGlassBlurPureBlackAndContrastMeetWcag() {
        val frostedCfg = PieConfig(
            enabled = true,
            style = PieVisualStyle.FROSTED_GLASS,
            showStatus = true,
            actions = PieConfig.DEFAULT_ACTIONS,
        )

        val view = ExpressivePieView(mContext)
        view.hardwareBlurAvailableOverrideForTest = true

        view.show(frostedCfg, 0f, 1200f, false, 1080, 2400, 90, false, pureBlackActive = false, disableWindowBlurs = false)
        assertThat(view.isBlurActiveForTest).isTrue()

        view.show(frostedCfg, 0f, 1200f, false, 1080, 2400, 90, false, pureBlackActive = true, disableWindowBlurs = false)
        assertThat(view.isBlurActiveForTest).isFalse()
        assertThat(view.idleFillColorForTest).isEqualTo(0xFF000000.toInt())
        assertThat(view.headerBgColorForTest).isEqualTo(0xFF000000.toInt())
        assertThat(ColorUtils.calculateContrast(view.headerTextColorForTest, view.headerBgColorForTest))
            .isAtLeast(4.5)
        assertThat(ColorUtils.calculateContrast(view.idleIconTintForTest, view.idleFillColorForTest))
            .isAtLeast(3.0)

        view.show(frostedCfg, 0f, 1200f, false, 1080, 2400, 90, powerSaveMode = true, pureBlackActive = false, disableWindowBlurs = true)
        assertThat(view.isBlurActiveForTest).isFalse()
        assertThat(Color.alpha(view.idleFillColorForTest)).isAtLeast(0xE6)
        assertThat(Color.alpha(view.headerBgColorForTest)).isAtLeast(0xE6)
        assertWorstCaseContrast(view.headerTextColorForTest, view.headerBgColorForTest, 4.5)
        assertWorstCaseContrast(view.idleIconTintForTest, view.idleFillColorForTest, 3.0)
        assertWorstCaseContrast(view.activeIconTintForTest, view.activeFillColorForTest, 3.0)

        for (style in listOf(PieVisualStyle.CLASSIC, PieVisualStyle.NEON)) {
            view.show(frostedCfg.copy(style = style), 0f, 1200f, false, 1080, 2400, 90, false)
            assertWorstCaseContrast(view.headerTextColorForTest, view.headerBgColorForTest, 4.5)
            assertWorstCaseContrast(view.idleIconTintForTest, view.idleFillColorForTest, 3.0)
            assertWorstCaseContrast(view.activeIconTintForTest, view.activeFillColorForTest, 3.0)
        }
        view.dismissImmediate()
    }


    @Test
    fun liquidGlassActive_upgradesPieBlurAndRegistersTiltTracker() {
        val liquidSpec = ExpressiveGlassSpec(
            material = GlassMaterial.LIQUID,
            blurStrength = 100,
            rimWidthDp = 32,
            enabledSurfaces = setOf(GlassSurface.PIE),
        )
        whenever(glassRepository.spec).thenReturn(MutableStateFlow(liquidSpec))
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_STYLE, PieVisualStyle.CLASSIC.id, 0)
        controller.start()
        fakeExecutor.runAllReady()

        val down = motionEvent(MotionEvent.ACTION_DOWN, 12f, 1800f, 100L)
        val up = motionEvent(MotionEvent.ACTION_UP, 12f, 1800f, 400L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()

            verify(glassLightTiltTracker).onSurfaceShown(any())
            val viewCaptor = argumentCaptor<View>()
            verify(uiWindowManager).addView(viewCaptor.capture(), any())
            val pieView = viewCaptor.firstValue as ExpressivePieView
            pieView.hardwareBlurAvailableOverrideForTest = true
            assertThat(pieView.isBlurActiveForTest).isTrue()
            pieView.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
            )
            pieView.layout(0, 0, 1080, 2400)
            val pieBmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
            val pieCanvas = Canvas(pieBmp)
            pieView.draw(pieCanvas)
            pieBmp.recycle()
            val d = mContext.resources.displayMetrics.density
            assertThat(pieView.lastHeaderRimWidthPxForTest).isGreaterThan(0f)
            assertThat(pieView.lastHeaderRimWidthPxForTest).isAtMost(4f * d + 1e-3f)

            controller.handleInputEvent(up)
            verify(glassLightTiltTracker).onSurfaceHidden(any())
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun assertHeaderNonOverlapping(
        header: RectF,
        pivotX: Float,
        pivotY: Float,
        outerRadiusPx: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        verticalMarginPx: Float,
    ) {
        assertThat(header.isEmpty).isFalse()
        assertThat(header.left).isAtLeast(0f)
        assertThat(header.right).isAtMost(viewportWidth)
        assertThat(header.top).isAtLeast(verticalMarginPx - 0.5f)
        assertThat(header.bottom).isAtMost(viewportHeight - verticalMarginPx + 0.5f)

        val closestX = pivotX.coerceIn(header.left, header.right)
        val closestY = pivotY.coerceIn(header.top, header.bottom)
        val distToOuterCircle = hypot(closestX - pivotX, closestY - pivotY)
        assertThat(distToOuterCircle).isGreaterThan(outerRadiusPx)
    }

    @Test
    fun openPie_updatesLiveOnMidOpenGlassSpecChange() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(
            Settings.System.EOS_PIE_STYLE,
            PieVisualStyle.FROSTED_GLASS.id,
            0,
        )
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.FULL_EDGE.id, 0)
        controller.start()

        val down = motionEvent(MotionEvent.ACTION_DOWN, 10f, 1200f, 100L)
        try {
            controller.handleInputEvent(down)
            fakeClock.advanceTime(250L)
            fakeExecutor.runAllReady()

            val viewCaptor = argumentCaptor<View>()
            verify(uiWindowManager).addView(viewCaptor.capture(), any())
            val pieView = viewCaptor.firstValue as ExpressivePieView
            pieView.hardwareBlurAvailableOverrideForTest = true
            clearInvocations(glassLightTiltTracker)

            glassSpecFlow.value = ExpressiveGlassSpec(
                material = GlassMaterial.LIQUID,
                tint = 85,
            )
            fakeExecutor.runAllReady()
            verify(glassLightTiltTracker, times(1)).onSurfaceShown(any())
            verify(glassLightTiltTracker, times(1)).addTiltListener(any())
            assertThat(pieView.isBlurActiveForTest).isTrue()
            assertWorstCaseContrast(
                pieView.headerTextColorForTest,
                pieView.headerBgColorForTest,
                4.5,
            )

            glassSpecFlow.value = ExpressiveGlassSpec(material = GlassMaterial.SOLID)
            fakeExecutor.runAllReady()
            verify(glassLightTiltTracker, times(1)).removeTiltListener(any())
            verify(glassLightTiltTracker, times(1)).onSurfaceHidden(any())
        } finally {
            down.recycle()
        }
    }

    @Test
    fun pieView_roundsRadialSliceCornersInRasterizedPixelsAndDrawsFrostedPlatterTint() {
        val prevScale = android.animation.ValueAnimator.getDurationScale()
        android.animation.ValueAnimator.setDurationScale(0f)
        try {
            val classicThreeSliceCfg = PieConfig(
                enabled = true,
                style = PieVisualStyle.CLASSIC,
                showStatus = false,
                actions = listOf(PieActionId.BACK, PieActionId.HOME, PieActionId.RECENTS),
            )
            val xxhdpiCfg =
                Configuration(mContext.resources.configuration).apply { densityDpi = 480 }
            val geomView = ExpressivePieView(mContext.createConfigurationContext(xxhdpiCfg))
            assertThat(ExpressivePieView.SLICE_CORNER_RADIUS_DP).isEqualTo(9f)
            assertThat(geomView.hasSlicePathEffectForTest).isFalse()

            // Direct rasterization of buildFilletedAnnularSectorPath onto ARGB_8888 Bitmap.
            val helperBmp = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
            val helperCanvas = Canvas(helperBmp)
            val helperPath = android.graphics.Path()
            val helperPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.FILL
                color = Color.WHITE
            }
            val hCx = 80f
            val hCy = 200f
            val hIn = 90f
            val hOut = 150f
            val hStartDeg = -32f
            val hSweepDeg = 64f
            buildFilletedAnnularSectorPath(
                out = helperPath,
                cx = hCx,
                cy = hCy,
                innerR = hIn,
                outerR = hOut,
                startDeg = hStartDeg,
                sweepDeg = hSweepDeg,
                cornerRadiusPx = 27f,
            )
            helperCanvas.drawPath(helperPath, helperPaint)
            val hStartRad = Math.toRadians(hStartDeg.toDouble())
            val hEndRad = Math.toRadians((hStartDeg + hSweepDeg).toDouble())
            val hEpsOut = 1.5 / hOut.toDouble()
            val hEpsIn = 1.5 / hIn.toDouble()
            fun sampleHelperAlpha(r: Float, angleRad: Double): Int {
                val px = kotlin.math.floor(hCx + r * cos(angleRad).toFloat()).toInt()
                val py = kotlin.math.floor(hCy + r * sin(angleRad).toFloat()).toInt()
                return Color.alpha(helperBmp.getPixel(px, py))
            }
            assertThat(sampleHelperAlpha((hIn + hOut) * 0.5f, 0.0)).isGreaterThan(0)
            assertThat(sampleHelperAlpha(hOut - 3f, 0.0)).isGreaterThan(0)
            assertThat(sampleHelperAlpha(hOut - 1.5f, hStartRad + hEpsOut)).isEqualTo(0)
            assertThat(sampleHelperAlpha(hOut - 1.5f, hEndRad - hEpsOut)).isEqualTo(0)
            assertThat(sampleHelperAlpha(hIn + 1.5f, hStartRad + hEpsIn)).isEqualTo(0)
            assertThat(sampleHelperAlpha(hIn + 1.5f, hEndRad - hEpsIn)).isEqualTo(0)
            helperBmp.recycle()
            val pivotX = 120f
            val pivotY = 400f
            geomView.show(
                config = classicThreeSliceCfg,
                pivotX = pivotX,
                pivotY = pivotY,
                onRightEdge = false,
                viewportWidth = 800,
                viewportHeight = 800,
                batteryPercent = 90,
                powerSaveMode = false,
            )
            geomView.measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            )
            geomView.layout(0, 0, 800, 800)

            val geomBmp = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
            val geomCanvas = Canvas(geomBmp)
            geomView.draw(geomCanvas)

            // Middle slice (index 1 of 3 on left edge): [-28.8 deg, +28.8 deg] across inner ring.
            val rIn = geomView.currentRadii.innerMinPx
            val rOut = geomView.currentRadii.innerMaxPx
            val startRad = Math.toRadians(-28.8)
            val endRad = Math.toRadians(28.8)
            val epsOuter = 1.5 / rOut.toDouble()
            val epsInner = 1.5 / rIn.toDouble()

            fun sampleAlpha(r: Float, angleRad: Double): Int {
                val x = kotlin.math.floor(pivotX + r * cos(angleRad).toFloat()).toInt()
                val y = kotlin.math.floor(pivotY + r * sin(angleRad).toFloat()).toInt()
                return Color.alpha(geomBmp.getPixel(x, y))
            }

            // Slice center and mid-outer-arc interior must be rendered opaque/non-zero.
            assertThat(sampleAlpha((rIn + rOut) * 0.5f, 0.0)).isGreaterThan(0)
            assertThat(sampleAlpha(rOut - 3f, 0.0)).isGreaterThan(0)

            // All 4 sharp corner tips (~1.5px inside unfilleted corners) must be transparent (0).
            assertThat(sampleAlpha(rOut - 1.5f, startRad + epsOuter)).isEqualTo(0)
            assertThat(sampleAlpha(rOut - 1.5f, endRad - epsOuter)).isEqualTo(0)
            assertThat(sampleAlpha(rIn + 1.5f, startRad + epsInner)).isEqualTo(0)
            assertThat(sampleAlpha(rIn + 1.5f, endRad - epsInner)).isEqualTo(0)
            geomView.dismissImmediate()
            geomBmp.recycle()

            // Runtime density update (1.0f -> 3.0f after construction) must dynamically scale the
            // 9dp fillet radius from 9px to 27px so (rOut - 6px, startRad + 6px/rOut) is filleted out.
            val mdpiCfg =
                Configuration(mContext.resources.configuration).apply { densityDpi = 160 }
            val dynDensityView = ExpressivePieView(mContext.createConfigurationContext(mdpiCfg))
            dynDensityView.resources.displayMetrics.density = 3.0f
            dynDensityView.resources.displayMetrics.densityDpi = 480
            dynDensityView.show(
                config = classicThreeSliceCfg,
                pivotX = pivotX,
                pivotY = pivotY,
                onRightEdge = false,
                viewportWidth = 800,
                viewportHeight = 800,
                batteryPercent = 90,
                powerSaveMode = false,
            )
            dynDensityView.measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            )
            dynDensityView.layout(0, 0, 800, 800)
            val dynBmp = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
            dynDensityView.draw(Canvas(dynBmp))
            val dynROut = dynDensityView.currentRadii.innerMaxPx
            val dynAngle = startRad + (6.0 / dynROut.toDouble())
            val dynX = kotlin.math.floor(pivotX + (dynROut - 6f) * cos(dynAngle).toFloat()).toInt()
            val dynY = kotlin.math.floor(pivotY + (dynROut - 6f) * sin(dynAngle).toFloat()).toInt()
            assertThat(Color.alpha(dynBmp.getPixel(dynX, dynY))).isEqualTo(0)
            dynDensityView.dismissImmediate()
            dynBmp.recycle()

            // Frosted platter tint verification in light (0x22FFFFFF) and dark (0x18FFFFFF) themes.
            val frostedCfg = PieConfig(
                enabled = true,
                style = PieVisualStyle.FROSTED_GLASS,
                showStatus = true,
                actions = PieConfig.DEFAULT_ACTIONS,
            )
            val lightConfig =
                android.content.res.Configuration(mContext.resources.configuration).apply {
                    uiMode =
                        (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                            android.content.res.Configuration.UI_MODE_NIGHT_NO
                }
            val darkConfig =
                android.content.res.Configuration(mContext.resources.configuration).apply {
                    uiMode =
                        (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                            android.content.res.Configuration.UI_MODE_NIGHT_YES
                }

            val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
            val lightView = ExpressivePieView(mContext.createConfigurationContext(lightConfig))
            lightView.hardwareBlurAvailableOverrideForTest = true
            lightView.show(frostedCfg, 0f, 1200f, false, 1080, 2400, 92, powerSaveMode = false)
            lightView.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
            )
            lightView.layout(0, 0, 1080, 2400)
            val lightDrawnColors = mutableListOf<Int>()
            val lightCanvas = object : Canvas(bmp) {
                override fun drawPath(
                    path: android.graphics.Path,
                    paint: android.graphics.Paint,
                ) {
                    lightDrawnColors.add(paint.color)
                    super.drawPath(path, paint)
                }
            }
            lightView.draw(lightCanvas)
            assertThat(lightDrawnColors.first()).isEqualTo(0x22FFFFFF)
            lightView.dismissImmediate()

            val darkView = ExpressivePieView(mContext.createConfigurationContext(darkConfig))
            darkView.hardwareBlurAvailableOverrideForTest = true
            darkView.show(frostedCfg, 0f, 1200f, false, 1080, 2400, 92, powerSaveMode = false)
            darkView.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
            )
            darkView.layout(0, 0, 1080, 2400)
            val darkDrawnColors = mutableListOf<Int>()
            val darkCanvas = object : Canvas(bmp) {
                override fun drawPath(
                    path: android.graphics.Path,
                    paint: android.graphics.Paint,
                ) {
                    darkDrawnColors.add(paint.color)
                    super.drawPath(path, paint)
                }
            }
            darkView.draw(darkCanvas)
            assertThat(darkDrawnColors.first()).isEqualTo(0x18FFFFFF)
            darkView.dismissImmediate()
            bmp.recycle()
        } finally {
            android.animation.ValueAnimator.setDurationScale(prevScale)
        }
    }

    private fun assertWorstCaseContrast(fg: Int, bg: Int, minContrast: Double) {
        val overBlack = ColorUtils.compositeColors(bg, Color.BLACK)
        val overWhite = ColorUtils.compositeColors(bg, Color.WHITE)
        val worst = minOf(
            ColorUtils.calculateContrast(fg, overBlack),
            ColorUtils.calculateContrast(fg, overWhite),
        )
        assertThat(worst).isAtLeast(minContrast)
    }

    private fun motionEvent(action: Int, x: Float, y: Float, eventTime: Long): MotionEvent {
        return multiPointerEvent(
            action = action,
            eventTime = eventTime,
            ids = intArrayOf(0),
            xs = floatArrayOf(x),
            ys = floatArrayOf(y),
        )
    }

    private fun multiPointerEvent(
        action: Int,
        eventTime: Long,
        ids: IntArray,
        xs: FloatArray,
        ys: FloatArray,
        source: Int = InputDevice.SOURCE_TOUCHSCREEN,
        toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
    ): MotionEvent {
        val props = Array(ids.size) { i ->
            MotionEvent.PointerProperties().apply {
                id = ids[i]
                this.toolType = toolType
            }
        }
        val coords = Array(ids.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = xs[i]
                y = ys[i]
                pressure = 1f
                size = 1f
            }
        }
        return MotionEvent.obtain(
            0L,
            eventTime,
            action,
            ids.size,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            source,
            0,
        )
    }
}
