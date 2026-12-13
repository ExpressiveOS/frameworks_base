/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.testing.TestableLooper
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.domain.ShadeGlassTokenCoordinator
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.statusbar.notification.domain.interactor.HeadsUpNotificationInteractor
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class ShadeGlassTokenCoordinatorTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = TestRule { base, desc ->
        object : Statement() {
            override fun evaluate() {
                val testThread = Thread.currentThread()
                val timedOut = AtomicBoolean(false)
                val exec = Executors.newSingleThreadScheduledExecutor { r ->
                    Thread(r, "test-watchdog-${desc.methodName}").apply { isDaemon = true }
                }
                val future = exec.schedule({
                    timedOut.set(true)
                    testThread.interrupt()
                }, 10_000L, TimeUnit.MILLISECONDS)
                try {
                    base.evaluate()
                    if (timedOut.get()) {
                        throw AssertionError("Test ${desc.methodName} exceeded 10_000ms budget")
                    }
                } finally {
                    future.cancel(true)
                    exec.shutdownNow()
                    Thread.interrupted()
                }
            }
        }
    }

    private lateinit var testScope: TestScope
    private lateinit var clock: FakeSystemClock
    private lateinit var executor: FakeExecutor
    private lateinit var systemSettings: FakeSettings
    private lateinit var sensorManager: SensorManager
    private lateinit var repository: ExpressiveGlassRepository
    private lateinit var tracker: GlassLightTiltTracker
    private lateinit var coordinator: ShadeGlassTokenCoordinator

    private val isAnyExpanded = MutableStateFlow(false)
    private val isKeyguardVisible = MutableStateFlow(false)
    private val isAwake = MutableStateFlow(true)
    private val areAnyNotificationsPresent = MutableStateFlow(true)
    private val hasPinnedRows = MutableStateFlow(false)

    @Before
    fun setUp() {
        val dispatcher = UnconfinedTestDispatcher()
        testScope = TestScope(dispatcher)
        clock = FakeSystemClock()
        executor = FakeExecutor(clock)
        systemSettings = FakeSettings()
        val secureSettings = FakeSettings()
        val globalSettings = FakeGlobalSettings(dispatcher)
        val wm = mock<WindowManager>()
        whenever(wm.isCrossWindowBlurEnabled).thenReturn(true)
        val battery = mock<BatteryController>()
        whenever(battery.isPowerSave).thenReturn(false)

        repository = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = executor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            globalSettings = globalSettings,
            windowManager = wm,
            configurationController = FakeConfigurationController(),
            userTracker = FakeUserTracker(),
            batteryController = battery,
        )

        sensorManager = mock()
        val gravity = mock<Sensor>()
        whenever(sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)).thenReturn(gravity)
        whenever(
            sensorManager.registerListener(
                any<SensorEventListener>(),
                eq(gravity),
                any<Int>(),
                any<Int>(),
                any<Handler>(),
            )
        ).thenReturn(true)
        val display = mock<Display>()
        whenever(display.state).thenReturn(Display.STATE_ON)
        whenever(display.rotation).thenReturn(Surface.ROTATION_0)
        val displayTracker = mock<DisplayTracker>()
        whenever(displayTracker.defaultDisplayId).thenReturn(Display.DEFAULT_DISPLAY)
        whenever(displayTracker.getDisplay(Display.DEFAULT_DISPLAY)).thenReturn(display)

        tracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = testScope,
            mainExecutor = executor,
            bgHandler = Handler(Looper.getMainLooper()),
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            glassRepository = repository,
            systemClock = clock,
        )

        val shadeInteractor = mock<ShadeInteractor>()
        whenever(shadeInteractor.isAnyExpanded).thenReturn(isAnyExpanded)
        val keyguardInteractor = mock<KeyguardInteractor>()
        whenever(keyguardInteractor.isKeyguardVisible).thenReturn(isKeyguardVisible)
        val powerInteractor = mock<PowerInteractor>()
        whenever(powerInteractor.isAwake).thenReturn(isAwake)
        val activeNotifs = mock<ActiveNotificationsInteractor>()
        whenever(activeNotifs.areAnyNotificationsPresent).thenReturn(areAnyNotificationsPresent)
        val headsUp = mock<HeadsUpNotificationInteractor>()
        whenever(headsUp.hasPinnedRows).thenReturn(hasPinnedRows)

        coordinator = ShadeGlassTokenCoordinator(
            applicationScope = testScope,
            glassRepository = repository,
            tiltTracker = tracker,
            shadeInteractor = shadeInteractor,
            keyguardInteractor = keyguardInteractor,
            powerInteractor = powerInteractor,
            activeNotificationsInteractor = activeNotifs,
            headsUpInteractor = headsUp,
        )
    }

    @After
    fun tearDown() {
        coordinator.stop()
        tracker.stop()
        repository.stop()
    }

    @Test
    fun shadeCollapsedWithNotifications_holdsZeroTokens_andExpansionAcquiresSingleToken() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        tracker.start()
        coordinator.start()
        executor.runAllReady()

        // Even with active notifications present, collapsed shade leaves sensor completely off.
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
        verify(sensorManager, never()).registerListener(
            any<SensorEventListener>(),
            any<Sensor>(),
            any<Int>(),
            any<Int>(),
            any<Handler>(),
        )

        isAnyExpanded.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(1)
        verify(sensorManager, times(1)).registerListener(
            any<SensorEventListener>(),
            any<Sensor>(),
            any<Int>(),
            any<Int>(),
            any<Handler>(),
        )

        isAnyExpanded.value = false
        clock.advanceTime(GlassLightTiltTracker.IDLE_UNREGISTER_DELAY_MS)
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
        verify(sensorManager, times(1)).unregisterListener(any<SensorEventListener>())

        // Awake lockscreen with notifications acquires single token; sleep releases it.
        isKeyguardVisible.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(1)
        isAwake.value = false
        clock.advanceTime(GlassLightTiltTracker.IDLE_UNREGISTER_DELAY_MS)
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)

        // Awake pinned heads-up acquires token and unpinning releases it.
        isKeyguardVisible.value = false
        isAwake.value = true
        hasPinnedRows.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(1)
        hasPinnedRows.value = false
        clock.advanceTime(GlassLightTiltTracker.IDLE_UNREGISTER_DELAY_MS)
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
    }
}
