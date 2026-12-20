/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.animation.ValueAnimator
import android.content.pm.UserInfo
import android.content.res.Configuration
import android.os.UserHandle
import android.provider.Settings
import android.testing.TestableLooper
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import java.util.function.Consumer
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class ExpressiveGlassRepositoryTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var fakeClock: FakeSystemClock
    private lateinit var fakeExecutor: FakeExecutor
    private lateinit var systemSettings: FakeSettings
    private lateinit var secureSettings: FakeSettings
    private lateinit var globalSettings: FakeGlobalSettings
    private lateinit var windowManager: WindowManager
    private lateinit var configurationController: FakeConfigurationController
    private lateinit var userTracker: FakeUserTracker
    private lateinit var batteryController: BatteryController
    private lateinit var repository: ExpressiveGlassRepository
    private var blurEnabledFromWm = true

    @Before
    fun setUp() {
        fakeClock = FakeSystemClock()
        fakeExecutor = FakeExecutor(fakeClock)
        systemSettings = FakeSettings()
        secureSettings = FakeSettings()
        globalSettings = FakeGlobalSettings(UnconfinedTestDispatcher())
        windowManager = mock()
        blurEnabledFromWm = true
        whenever(windowManager.isCrossWindowBlurEnabled).thenAnswer { blurEnabledFromWm }
        configurationController = FakeConfigurationController()
        userTracker = FakeUserTracker()
        batteryController = mock()
        whenever(batteryController.isPowerSave).thenAnswer { false }
        setNightMode(false)

        repository = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = fakeExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            globalSettings = globalSettings,
            windowManager = windowManager,
            configurationController = configurationController,
            userTracker = userTracker,
            batteryController = batteryController,
        )
    }

    @After
    fun tearDown() {
        repository.stop()
        ValueAnimator.setDurationScale(1f)
    }

    @Test
    fun defaultsAndSettingsUpdates_propagateCorrectly() {
        repository.start()
        val initial = repository.spec.value
        assertThat(initial.material).isEqualTo(GlassMaterial.SOLID)
        assertThat(initial.isEffectiveActive).isFalse()
        assertThat(initial.blurStrength).isEqualTo(65)
        assertThat(initial.refraction).isEqualTo(45)
        assertThat(initial.rimLight).isEqualTo(55)
        assertThat(initial.rimWidthDp).isEqualTo(2)
        assertThat(initial.dispersion).isEqualTo(25)
        assertThat(initial.tint).isEqualTo(20)
        assertThat(initial.tiltEnabled).isTrue()
        assertThat(initial.touchGlowEnabled).isTrue()
        assertThat(initial.enabledSurfaces).containsExactlyElementsIn(GlassSurface.entries)

        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_BLUR_STRENGTH,
            80,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_REFRACTION,
            75,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_RIM_LIGHT,
            90,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_RIM_WIDTH,
            5,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_DISPERSION,
            60,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_TINT, 35, UserHandle.USER_SYSTEM)
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_TILT_ENABLED,
            0,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_TOUCH_GLOW,
            0,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putStringForUser(
            Settings.System.EOS_GLASS_SURFACES,
            "qs_tiles,pie",
            UserHandle.USER_SYSTEM,
        )
        fakeExecutor.runAllReady()

        val updated = repository.spec.value
        assertThat(updated.material).isEqualTo(GlassMaterial.LIQUID)
        assertThat(updated.isEffectiveActive).isTrue()
        assertThat(updated.blurStrength).isEqualTo(80)
        assertThat(updated.refraction).isEqualTo(75)
        assertThat(updated.rimLight).isEqualTo(90)
        assertThat(updated.rimWidthDp).isEqualTo(5)
        assertThat(updated.dispersion).isEqualTo(60)
        assertThat(updated.tint).isEqualTo(35)
        assertThat(updated.tiltEnabled).isFalse()
        assertThat(updated.touchGlowEnabled).isFalse()
        assertThat(updated.isSurfaceActive(GlassSurface.QS_TILES)).isTrue()
        assertThat(updated.isSurfaceActive(GlassSurface.PIE)).isTrue()
        assertThat(updated.isSurfaceActive(GlassSurface.DIALOGS)).isFalse()

        // Legacy 14dp stored on upgraded devices clamps cleanly to 6dp max.
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_RIM_WIDTH,
            14,
            UserHandle.USER_SYSTEM,
        )
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.rimWidthDp).isEqualTo(6)
    }

    @Test
    fun environmentGates_disableBlursBatterySaverPureBlackAndWmListener() {
        val blurListenerCaptor = argumentCaptor<Consumer<Boolean>>()
        val batteryCaptor = argumentCaptor<BatteryController.BatteryStateChangeCallback>()

        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        verify(windowManager).addCrossWindowBlurEnabledListener(any(), blurListenerCaptor.capture())
        verify(batteryController).addCallback(batteryCaptor.capture())
        assertThat(repository.spec.value.isEffectiveActive).isTrue()

        globalSettings.putInt(Settings.Global.DISABLE_WINDOW_BLURS, 1)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isFalse()

        globalSettings.putInt(Settings.Global.DISABLE_WINDOW_BLURS, 0)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isTrue()

        blurEnabledFromWm = false
        blurListenerCaptor.firstValue.accept(false)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isFalse()

        blurEnabledFromWm = true
        blurListenerCaptor.firstValue.accept(true)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isTrue()

        batteryCaptor.firstValue.onPowerSaveChanged(true)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isFalse()

        batteryCaptor.firstValue.onPowerSaveChanged(false)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isTrue()

        secureSettings.putIntForUser(Settings.Secure.EOS_BLACK_THEME, 1, UserHandle.USER_SYSTEM)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isTrue()

        setNightMode(true)
        configurationController.notifyConfigurationChanged()
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.pureBlackDarkActive).isTrue()
        assertThat(repository.spec.value.isEffectiveActive).isFalse()
    }

    @Test
    fun userSwitch_loadsTargetUserSettingsAndAnimatorScale() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 1, UserHandle.USER_SYSTEM)
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, 10)
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_DISPERSION, 88, 10)
        globalSettings.putFloat(Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        repository.start()

        assertThat(repository.spec.value.material).isEqualTo(GlassMaterial.FROSTED)
        assertThat(repository.spec.value.animationsEnabled).isFalse()

        globalSettings.putFloat(Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.animationsEnabled).isTrue()

        userTracker.set(listOf(UserInfo(10, "Work", 0)), 0)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.material).isEqualTo(GlassMaterial.LIQUID)
        assertThat(repository.spec.value.dispersion).isEqualTo(88)
    }

    @Test
    fun berryBlackThemeInNightMode_alsoDisablesEffectiveGlass() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        setNightMode(true)
        secureSettings.putIntForUser("berry_black_theme", 1, UserHandle.USER_SYSTEM)
        repository.start()
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.pureBlackDarkActive).isTrue()
        assertThat(repository.spec.value.isEffectiveActive).isFalse()
    }

    @Test
    fun malformedSettingsAndCrossUserWrites_clampSafelyAndIgnoreOtherUsers() {
        systemSettings.putStringForUser(
            Settings.System.EOS_GLASS_MATERIAL,
            "not_a_number",
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_RIM_WIDTH,
            999,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_BLUR_STRENGTH,
            -25,
            UserHandle.USER_SYSTEM,
        )
        repository.start()
        fakeExecutor.runAllReady()

        assertThat(repository.spec.value.material).isEqualTo(GlassMaterial.SOLID)
        assertThat(repository.spec.value.rimWidthDp).isEqualTo(ExpressiveGlassSpec.MAX_RIM_WIDTH_DP)
        assertThat(repository.spec.value.blurStrength).isEqualTo(0)

        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 7, UserHandle.USER_SYSTEM)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.material).isEqualTo(GlassMaterial.SOLID)

        // Writing material=2 for user 10 must not affect active user 0.
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, 10)
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.material).isEqualTo(GlassMaterial.SOLID)
        assertThat(repository.spec.value.isEffectiveActive).isFalse()
    }

    @Test
    fun configChanged_sameNightModeSkipsReload_whileNightModeChangeReloads() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        secureSettings.putIntForUser(Settings.Secure.EOS_BLACK_THEME, 1, UserHandle.USER_SYSTEM)
        repository.start()
        fakeExecutor.runAllReady()
        val initialReloadCount = repository.reloadCountForTest

        val landscape = Configuration(mContext.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
        }
        repository.onConfigChanged(landscape)
        assertThat(repository.reloadCountForTest).isEqualTo(initialReloadCount)

        setNightMode(true)
        repository.onConfigChanged(Configuration(mContext.resources.configuration))
        assertThat(repository.reloadCountForTest).isEqualTo(initialReloadCount + 1)
        assertThat(repository.spec.value.pureBlackDarkActive).isTrue()
    }

    @Test
    fun highContrastTextAndUiModeContrast_disableEffectiveGlass() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.isEffectiveActive).isTrue()

        secureSettings.putIntForUser(
            Settings.Secure.ACCESSIBILITY_HIGH_TEXT_CONTRAST_ENABLED,
            1,
            UserHandle.USER_SYSTEM,
        )
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.highContrastActive).isTrue()
        assertThat(repository.spec.value.isEffectiveActive).isFalse()

        secureSettings.putIntForUser(
            Settings.Secure.ACCESSIBILITY_HIGH_TEXT_CONTRAST_ENABLED,
            0,
            UserHandle.USER_SYSTEM,
        )
        fakeExecutor.runAllReady()
        assertThat(repository.spec.value.highContrastActive).isFalse()
        assertThat(repository.spec.value.isEffectiveActive).isTrue()

        repository.setUiModeContrastForTest(0.6f)
        assertThat(repository.spec.value.highContrastActive).isTrue()
        assertThat(repository.spec.value.isEffectiveActive).isFalse()

        repository.setUiModeContrastForTest(0.0f)
        assertThat(repository.spec.value.highContrastActive).isFalse()
        assertThat(repository.spec.value.isEffectiveActive).isTrue()
    }

    private fun setNightMode(night: Boolean) {
        val config = Configuration(mContext.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        mContext.resources.updateConfiguration(config, mContext.resources.displayMetrics)
    }
}
