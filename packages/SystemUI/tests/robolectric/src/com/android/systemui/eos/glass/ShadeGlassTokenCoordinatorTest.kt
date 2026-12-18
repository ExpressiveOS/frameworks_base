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
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.domain.ShadeGlassTokenCoordinator
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserFileManager
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.statusbar.notification.domain.interactor.HeadsUpNotificationInteractor
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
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
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var testScope: TestScope
    private lateinit var clock: FakeSystemClock
    private lateinit var executor: FakeExecutor
    private lateinit var systemSettings: FakeSettings
    private lateinit var sensorManager: SensorManager
    private lateinit var repository: ExpressiveGlassRepository
    private lateinit var qsThemeRepository: EosQsThemeRepository
    private lateinit var tracker: GlassLightTiltTracker
    private lateinit var coordinator: ShadeGlassTokenCoordinator
    private lateinit var batteryController: BatteryController
    private var powerSave = false

    private val isAnyExpanded = MutableStateFlow(false)
    private val isKeyguardVisible = MutableStateFlow(false)
    private val isAwake = MutableStateFlow(true)
    private val areAnyNotificationsPresent = MutableStateFlow(true)
    private val hasPinnedRows = MutableStateFlow(false)
    private var showLockscreenNotifs = true
    private val lockscreenListeners =
        mutableListOf<NotificationLockscreenUserManager.NotificationStateChangedListener>()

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
        val userTracker = FakeUserTracker()
        batteryController = mock()
        powerSave = false
        whenever(batteryController.isPowerSave).thenAnswer { powerSave }

        repository = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = executor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            globalSettings = globalSettings,
            windowManager = wm,
            configurationController = FakeConfigurationController(),
            userTracker = userTracker,
            batteryController = batteryController,
        )
        qsThemeRepository = EosQsThemeRepository(
            context = mContext,
            mainExecutor = executor,
            backgroundExecutor = executor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = FakeUserFileManager(),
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

        val wakefulnessLifecycle = mock<WakefulnessLifecycle>()
        whenever(wakefulnessLifecycle.wakefulness)
            .thenReturn(WakefulnessLifecycle.WAKEFULNESS_AWAKE)
        tracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = testScope,
            mainExecutor = executor,
            bgHandler = Handler(Looper.getMainLooper()),
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            wakefulnessLifecycle = wakefulnessLifecycle,
            glassRepository = repository,
            qsThemeRepository = qsThemeRepository,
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
        lockscreenListeners.clear()
        showLockscreenNotifs = true
        val lockscreenUserManager = mock<NotificationLockscreenUserManager>()
        whenever(lockscreenUserManager.shouldShowLockscreenNotifications())
            .thenAnswer { showLockscreenNotifs }
        whenever(lockscreenUserManager.addNotificationStateChangedListener(any()))
            .thenAnswer { inv ->
            lockscreenListeners.add(inv.getArgument(0))
            Unit
        }
        whenever(lockscreenUserManager.removeNotificationStateChangedListener(any()))
            .thenAnswer { inv ->
                lockscreenListeners.remove(
                    inv.getArgument(
                        0,
                    )
                )
                Unit
            }

        coordinator = ShadeGlassTokenCoordinator(
            applicationScope = testScope,
            glassRepository = repository,
            qsThemeRepository = qsThemeRepository,
            tiltTracker = tracker,
            shadeInteractor = shadeInteractor,
            keyguardInteractor = keyguardInteractor,
            powerInteractor = powerInteractor,
            activeNotificationsInteractor = activeNotifs,
            headsUpInteractor = headsUp,
            lockscreenUserManager = lockscreenUserManager,
        )
    }

    @After
    fun tearDown() {
        coordinator.stop()
        tracker.stop()
        qsThemeRepository.stop()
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

    @Test
    fun solidAndTiltDisabled_holdZeroTokensEvenWhenShadeExpanded() {
        repository.start()
        tracker.start()
        coordinator.start()
        isAnyExpanded.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)

        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_TILT_ENABLED,
            0,
            UserHandle.USER_SYSTEM,
        )
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
    }

    @Test
    fun qsTilesOnly_acquiresOnShadeExpansion_notOnLockscreenNotifications() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        systemSettings.putStringForUser(
            Settings.System.EOS_GLASS_SURFACES,
            "qs_tiles",
            UserHandle.USER_SYSTEM,
        )
        repository.start()
        tracker.start()
        coordinator.start()

        isKeyguardVisible.value = true
        areAnyNotificationsPresent.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)

        isAnyExpanded.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(1)
    }

    @Test
    fun lockscreenHiddenNotifications_holdsZeroTokensUntilAllowed() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        showLockscreenNotifs = false
        repository.start()
        tracker.start()
        coordinator.start()

        isKeyguardVisible.value = true
        areAnyNotificationsPresent.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)

        showLockscreenNotifs = true
        lockscreenListeners.toList().forEach { it.onNotificationStateChanged() }
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(1)
    }

    @Test
    fun qsLiquidGlassPreset_activatesTiltUnderSolidGlobalAndHonorsOptOutAndBatterySaver() {
        repository.start()
        qsThemeRepository.start()
        tracker.start()
        coordinator.start()
        executor.runAllReady()

        // Selecting LIQUID_GLASS preset activates tilt on shade expansion even when SOLID.
        qsThemeRepository.selectPreset(EosQsPreset.LIQUID_GLASS)
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)

        isAnyExpanded.value = true
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(1)

        // Battery Saver strictly revokes QS Liquid Glass tilt token.
        powerSave = true
        repository.onPowerSaveChanged(true)
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)

        powerSave = false
        repository.onPowerSaveChanged(false)
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(1)

        // Global LIQUID with QS_TILES unchecked + Expressive preset respects opt-out.
        qsThemeRepository.selectPreset(EosQsPreset.EXPRESSIVE)
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, 0)
        systemSettings.putStringForUser(
            Settings.System.EOS_GLASS_SURFACES,
            "pie,dialogs",
            0,
        )
        executor.runAllReady()
        assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
    }

    @Test
    fun twentySixMountedNotificationBackgroundViews_acquireOneTokenOnExpandAndZeroWithin1500msOfCollapse() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        tracker.start()
        coordinator.start()
        executor.runAllReady()

        class MountedNotifBgView :
            com.android.systemui.statusbar.notification.row.NotificationBackgroundView(
                mContext,
                null,
            ) {
            private var attached = true
            override fun isAttachedToWindow(): Boolean = attached
            override fun isShown(): Boolean = true
            override fun getWindowVisibility(): Int = android.view.View.VISIBLE
            fun attach() = super.onAttachedToWindow()
            fun detach() {
                attached = false
                super.onDetachedFromWindow()
            }
        }

        val rows = List(26) { idx ->
            MountedNotifBgView().apply {
                setCustomBackground(
                    android.graphics.drawable.LayerDrawable(
                        arrayOf(
                            android.graphics.drawable.GradientDrawable(),
                            android.graphics.drawable.GradientDrawable(),
                        )
                    )
                )
                setRadius(24f, 24f)
                setActualHeight(132)
                setDrawableAlpha(if (idx % 6 == 5) 0 else 255)
                measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(
                        320,
                        android.view.View.MeasureSpec.EXACTLY,
                    ),
                    android.view.View.MeasureSpec.makeMeasureSpec(
                        132,
                        android.view.View.MeasureSpec.EXACTLY,
                    ),
                )
                layout(0, 0, 320, 132)
                attach()
                onVisibilityAggregated(true)
            }
        }

        try {
            // Confirm mounted rows actively bind to Liquid + SHADE_NOTIFICATIONS glass state,
            // while owning 0 TYPE_GRAVITY tokens while the shade is collapsed.
            assertThat(rows.first().shouldDrawNotificationGlassForTest()).isTrue()
            assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
            verify(sensorManager, never()).registerListener(
                any<SensorEventListener>(),
                any<Sensor>(),
                any<Int>(),
                any<Int>(),
                any<Handler>(),
            )

            // Expanding shade acquires strictly 1 shared token and registers TYPE_GRAVITY once.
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

            // Collapsing shade immediately releases the shared token at +0ms while keeping sensor
            // registered through the 1,000ms idle debounce, unregistering within <= 1.5s.
            isAnyExpanded.value = false
            executor.runAllReady()
            assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
            verify(sensorManager, never()).unregisterListener(any<SensorEventListener>())

            clock.advanceTime(GlassLightTiltTracker.IDLE_UNREGISTER_DELAY_MS - 1L)
            executor.runAllReady()
            verify(sensorManager, never()).unregisterListener(any<SensorEventListener>())

            clock.advanceTime(1L)
            executor.runAllReady()
            assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
            verify(sensorManager, times(1)).unregisterListener(any<SensorEventListener>())

            clock.advanceTime(1_500L - GlassLightTiltTracker.IDLE_UNREGISTER_DELAY_MS)
            executor.runAllReady()
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
            verify(sensorManager, times(1)).unregisterListener(any<SensorEventListener>())
        } finally {
            rows.forEach { it.detach() }
        }
    }
}
