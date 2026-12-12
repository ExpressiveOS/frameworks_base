/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.pie

import android.content.pm.UserInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.testing.TestableLooper
import android.view.Display
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.shared.system.InputChannelCompat
import com.android.systemui.shared.system.InputMonitorCompat
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class ExpressivePieControllerTest : SysuiTestCase() {

    private lateinit var fakeClock: FakeSystemClock
    private lateinit var fakeExecutor: FakeExecutor
    private lateinit var fakeSettings: FakeSettings
    private lateinit var fakeUserTracker: FakeUserTracker
    private lateinit var fakeConfigController: FakeConfigurationController
    private lateinit var windowManager: WindowManager
    private lateinit var commandQueue: CommandQueue
    private lateinit var displayTracker: DisplayTracker
    private lateinit var keyguardStateController: KeyguardStateController
    private lateinit var batteryController: BatteryController
    private lateinit var actionExecutor: PieActionExecutor
    private lateinit var inputMonitor: InputMonitorCompat
    private lateinit var inputReceiver: InputChannelCompat.InputEventReceiver

    private var currentBounds = Rect(0, 0, 1080, 2400)
    private var currentImeBottomInset = 0
    private var createdMonitors = mutableListOf<InputMonitorCompat>()
    private lateinit var controller: ExpressivePieController

    @Before
    fun setUp() {
        fakeClock = FakeSystemClock()
        fakeExecutor = FakeExecutor(fakeClock)
        fakeSettings = FakeSettings(UnconfinedTestDispatcher())
        fakeUserTracker = FakeUserTracker()
        fakeConfigController = FakeConfigurationController()
        windowManager = mock()
        commandQueue = mock()
        displayTracker = mock()
        keyguardStateController = mock()
        batteryController = mock()
        actionExecutor = mock()
        inputMonitor = mock()
        inputReceiver = mock()

        whenever(displayTracker.defaultDisplayId).thenReturn(Display.DEFAULT_DISPLAY)
        whenever(keyguardStateController.isShowing).thenReturn(false)
        whenever(inputMonitor.getInputReceiver(any(), any(), any())).thenReturn(inputReceiver)
        whenever(windowManager.currentWindowMetrics).thenAnswer {
            val insets = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, currentImeBottomInset))
                .build()
            WindowMetrics(Rect(currentBounds), insets)
        }

        controller = ExpressivePieController(
            context = mContext,
            mainHandler = Handler(Looper.getMainLooper()),
            mainExecutor = fakeExecutor,
            systemSettings = fakeSettings,
            windowManager = windowManager,
            configurationController = fakeConfigController,
            commandQueue = commandQueue,
            userTracker = fakeUserTracker,
            displayTracker = displayTracker,
            keyguardStateController = keyguardStateController,
            batteryController = batteryController,
            actionExecutor = actionExecutor,
        ).apply {
            inputMonitorFactory = { _, _, _ ->
                createdMonitors.add(inputMonitor)
                inputMonitor
            }
        }
    }

    @After
    fun tearDown() {
        controller.stop()
    }

    @Test
    fun parseActions_supportsMoreThanSixItemsAndPreservesOrder() {
        assertThat(PieConfig.DEFAULT_ACTIONS).containsExactly(
            PieActionId.BACK,
            PieActionId.HOME,
            PieActionId.RECENTS,
            PieActionId.NOTIFICATIONS,
            PieActionId.FLASHLIGHT,
            PieActionId.SCREENSHOT,
            PieActionId.POWER_MENU,
        ).inOrder()

        assertThat(PieConfig.parseActions(null)).isEqualTo(PieConfig.DEFAULT_ACTIONS)
        assertThat(PieConfig.parseActions("")).isEqualTo(PieConfig.DEFAULT_ACTIONS)

        val eightActions = PieConfig.parseActions(
            "camera, assistant, qs, back, home, recents, notifications, flashlight"
        )
        assertThat(eightActions).containsExactly(
            PieActionId.CAMERA,
            PieActionId.ASSISTANT,
            PieActionId.QS,
            PieActionId.BACK,
            PieActionId.HOME,
            PieActionId.RECENTS,
            PieActionId.NOTIFICATIONS,
            PieActionId.FLASHLIGHT,
        ).inOrder()
    }

    @Test
    fun parseActions_filtersUnknownsDeduplicatesAndFallsBackWhenEmpty() {
        val parsed = PieConfig.parseActions("back, unknown_action, BACK, home, , bogus, back, power")
        assertThat(parsed).containsExactly(
            PieActionId.BACK,
            PieActionId.HOME,
            PieActionId.POWER_MENU,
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
        val rightBottom = PieConfig(enabled = true, edge = PieEdge.RIGHT, zone = PieZone.BOTTOM_THIRD)
        assertThat(rightBottom.isInTriggerZone(1060f, 2000f, 1080, 2424, 48f, 0)).isTrue()
        assertThat(rightBottom.isInTriggerZone(2060f, 1800f, 1080, 2424, 48f, 0)).isFalse()
        assertThat(rightBottom.isInTriggerZone(1060f, 2000f, 2076, 2152, 48f, 0)).isFalse()
        assertThat(rightBottom.isInTriggerZone(2060f, 1800f, 2076, 2152, 48f, 0)).isTrue()

        currentBounds = Rect(0, 0, 1080, 2424)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_EDGES, PieEdge.RIGHT.id, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ZONE, PieZone.BOTTOM_THIRD.id, 0)
        controller.start()

        // Unfold to inner display 2076x2152 and dispatch config change.
        currentBounds = Rect(0, 0, 2076, 2152)
        fakeConfigController.notifyConfigurationChanged()

        // Old folded edge X=1060 must not trigger on unfolded display.
        controller.handleInputEvent(motionEvent(MotionEvent.ACTION_DOWN, 1060f, 2000f, 0L))
        fakeClock.advanceTime(300L)
        fakeExecutor.runAllReady()
        verify(inputMonitor, never()).pilferPointers()

        // New unfolded right edge X=2060 triggers cleanly.
        controller.handleInputEvent(motionEvent(MotionEvent.ACTION_DOWN, 2060f, 1800f, 400L))
        fakeClock.advanceTime(250L)
        fakeExecutor.runAllReady()
        verify(inputMonitor).pilferPointers()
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

        // Left edge: startAngle = -90 deg (top) -> 0 deg (middle) -> +90 deg (bottom)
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

        // Right edge: startAngle = +90 deg (bottom) -> 180 deg (middle) -> 270 deg (top)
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

        // Deadzones
        assertThat(PieConfig.resolveSelectedSlice(10f, 0f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isNull()
        assertThat(PieConfig.resolveSelectedSlice(220f, 0f, false, inner, outer, 36f, 84f, 88f, 140f))
            .isNull()
    }

    @Test
    fun holdStateMachine_fastSwipeExceedingSlopCancelsWithoutPilfering() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val slop = ViewConfiguration.get(mContext).scaledTouchSlop.toFloat()
        controller.handleInputEvent(motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L))
        controller.handleInputEvent(motionEvent(MotionEvent.ACTION_MOVE, 10f + slop + 12f, 2000f, 130L))

        fakeClock.advanceTime(300L)
        fakeExecutor.runAllReady()

        verify(inputMonitor, never()).pilferPointers()
        verify(windowManager, never()).addView(any(), any())
    }

    @Test
    fun holdStateMachine_stationaryHoldAt250msOpensAndPilfers() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        controller.handleInputEvent(motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L))
        fakeClock.advanceTime(200L)
        fakeExecutor.runAllReady()
        verify(inputMonitor, never()).pilferPointers()
        verify(windowManager, never()).addView(any(), any())

        fakeClock.advanceTime(50L)
        fakeExecutor.runAllReady()
        verify(inputMonitor).pilferPointers()
        verify(windowManager).addView(any(), any())

        // Move into inner HOME slice (straight inward from left edge, r ~ 60dp) and release
        val density = mContext.resources.displayMetrics.density
        controller.handleInputEvent(
            motionEvent(MotionEvent.ACTION_MOVE, 10f + 60f * density, 2000f, 360L)
        )
        controller.handleInputEvent(
            motionEvent(MotionEvent.ACTION_UP, 10f + 60f * density, 2000f, 380L)
        )

        verify(windowManager).removeViewImmediate(any())
        verify(actionExecutor).execute(PieActionId.HOME)
    }

    @Test
    fun holdStateMachine_cancelDetachesWithoutExecuting() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        val density = mContext.resources.displayMetrics.density
        controller.handleInputEvent(motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L))
        fakeClock.advanceTime(250L)
        fakeExecutor.runAllReady()

        controller.handleInputEvent(
            motionEvent(MotionEvent.ACTION_MOVE, 10f + 60f * density, 2000f, 360L)
        )
        controller.handleInputEvent(
            motionEvent(MotionEvent.ACTION_CANCEL, 10f + 60f * density, 2000f, 380L)
        )

        verify(windowManager).removeViewImmediate(any())
        verify(actionExecutor, never()).execute(any())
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
    fun keyguardShowing_suppressesTrigger() {
        whenever(keyguardStateController.isShowing).thenReturn(true)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        controller.start()

        controller.handleInputEvent(motionEvent(MotionEvent.ACTION_DOWN, 10f, 2000f, 100L))
        fakeClock.advanceTime(300L)
        fakeExecutor.runAllReady()

        verify(inputMonitor, never()).pilferPointers()
        verify(windowManager, never()).addView(any(), any())
    }

    @Test
    fun userSwitch_reloadsCurrentUserSettings() {
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 1, 0)
        fakeSettings.putIntForUser(Settings.System.EOS_PIE_ENABLED, 0, 10)
        controller.start()
        fakeExecutor.runAllReady()
        assertThat(createdMonitors).hasSize(1)

        val user0 = UserInfo(0, "Owner", UserInfo.FLAG_PRIMARY)
        val user10 = UserInfo(10, "Work", 0)
        fakeUserTracker.set(listOf(user0, user10), 1)
        fakeExecutor.runAllReady()

        verify(inputMonitor, times(1)).dispose()
        verify(inputReceiver, times(1)).dispose()
    }

    @Test
    fun pieView_rendersAllStylesAndClampsStatusHeader() {
        val view = ExpressivePieView(mContext)
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(2400, android.view.View.MeasureSpec.EXACTLY),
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
            // Near top edge (pivotY = 20f) and near bottom edge (pivotY = 2380f)
            view.show(cfg, 0f, 20f, false, 1080, 2400, 87, false)
            view.updateSelection(PieActionId.HOME)
            view.draw(canvas)

            view.show(cfg, 1080f, 2380f, true, 1080, 2400, 42, true)
            view.updateSelection(PieActionId.POWER_MENU)
            view.draw(canvas)
        }
        view.dismissImmediate()
        bitmap.recycle()
    }

    private fun motionEvent(action: Int, x: Float, y: Float, eventTime: Long): MotionEvent {
        return MotionEvent.obtain(0L, eventTime, action, x, y, 0)
    }
}
