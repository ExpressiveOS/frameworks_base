/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import android.content.pm.UserInfo
import android.os.UserHandle
import android.provider.Settings
import android.testing.TestableLooper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.EosQsThemeCodec
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class EosQsThemeRepositoryTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var fakeClock: FakeSystemClock
    private lateinit var mainExecutor: FakeExecutor
    private lateinit var bgExecutor: FakeExecutor
    private lateinit var systemSettings: FakeSettings
    private lateinit var secureSettings: FakeSettings
    private lateinit var userTracker: FakeUserTracker
    private lateinit var repository: EosQsThemeRepository

    @Before
    fun setUp() {
        fakeClock = FakeSystemClock()
        mainExecutor = FakeExecutor(fakeClock)
        bgExecutor = FakeExecutor(fakeClock)
        systemSettings = FakeSettings()
        secureSettings = FakeSettings()
        userTracker = FakeUserTracker()
        repository = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
        )
    }

    @After
    fun tearDown() {
        repository.stop()
    }

    @Test
    fun legacyQsPanelStyleClassic_migratesToClassicPresetWhenUnset() {
        systemSettings.putIntForUser(Settings.System.QS_PANEL_STYLE, 1, UserHandle.USER_SYSTEM)
        repository.start()
        mainExecutor.runAllReady()

        val spec = repository.themeSpec.value
        assertThat(spec.preset).isEqualTo(EosQsPreset.CLASSIC)
        assertThat(spec.labelMode).isEqualTo(QsLabelMode.BELOW)
    }

    @Test
    fun selectPresetAndUpdateSpec_emitsLiveStateWithoutRestart() {
        repository.start()
        mainExecutor.runAllReady()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.EXPRESSIVE)

        repository.selectPreset(EosQsPreset.LIQUID_GLASS)
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.LIQUID_GLASS)
        assertThat(repository.themeSpec.value.fillStyle).isEqualTo(QsFillStyle.GLASS)

        bgExecutor.runAllReady()
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.EOS_QS_PRESET,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(EosQsPreset.LIQUID_GLASS.id)

        repository.selectPreset(EosQsPreset.CLASSIC)
        bgExecutor.runAllReady()
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_PANEL_STYLE,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(1)

        repository.resetCurrentPreset()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.CLASSIC)
        assertThat(repository.themeSpec.value.columns).isEqualTo(EosQsThemeSpec.DEFAULT_COLUMNS)
    }

    @Test
    fun updateSpec_debounces120msOnBackgroundExecutorAndDoesNotThrashMainThread() {
        repository.start()
        mainExecutor.runAllReady()

        repository.updateSpec { it.copy(tileHeightDp = 60) }
        repository.updateSpec { it.copy(tileHeightDp = 68) }
        repository.updateSpec { it.copy(tileHeightDp = 80, activeCornerPercent = 20) }

        // UI StateFlow updates immediately at 120Hz before settings binder write runs.
        assertThat(repository.themeSpec.value.tileHeightDp).isEqualTo(80)
        assertThat(repository.themeSpec.value.activeCornerPercent).isEqualTo(20)

        // Before 120ms elapses, no Settings write has happened yet.
        fakeClock.advanceTime(60L)
        bgExecutor.runAllReady()
        assertThat(
            systemSettings.getStringForUser(
                Settings.System.EOS_QS_THEME_SPEC,
                UserHandle.USER_SYSTEM,
            )
        ).isNull()

        // Advancing past 120ms flushes only the latest coalesced spec on bgExecutor.
        fakeClock.advanceTime(70L)
        bgExecutor.runAllReady()
        val persisted = systemSettings.getStringForUser(
            Settings.System.EOS_QS_THEME_SPEC,
            UserHandle.USER_SYSTEM,
        )
        assertThat(persisted).isNotNull()
        val decoded = EosQsThemeCodec.decode(persisted)
        assertThat(decoded.tileHeightDp).isEqualTo(80)
        assertThat(decoded.activeCornerPercent).isEqualTo(20)
    }

    @Test
    fun userSwitchAndCrossUserContentChanges_reloadTargetUserAndIgnoreOtherUsers() {
        systemSettings.putIntForUser(
            Settings.System.EOS_QS_PRESET,
            EosQsPreset.BENTO.id,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_QS_PRESET,
            EosQsPreset.BLUEPRINT.id,
            10,
        )
        repository.start()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)

        // Write for another user (10) must be ignored while user 0 is active.
        systemSettings.putIntForUser(
            Settings.System.EOS_QS_PRESET,
            EosQsPreset.SOFT_TONAL.id,
            10,
        )
        mainExecutor.runAllReady()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)

        // Switching to user 10 loads user 10 settings cleanly.
        userTracker.set(listOf(UserInfo(10, "Work", 0)), 0)
        mainExecutor.runAllReady()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.SOFT_TONAL)
    }

    @Test
    fun legacySync_volumeSliderAndBrightnessPositionSyncBidirectionally() {
        repository.start()
        mainExecutor.runAllReady()

        repository.updateSpec {
            it.copy(showVolumeSlider = false, brightnessSliderAtTop = false, columns = 5)
        }
        fakeClock.advanceTime(130L)
        bgExecutor.runAllReady()

        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_SHOW_VOLUME_SLIDER,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(0)
        assertThat(
            secureSettings.getIntForUser(
                Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(1)
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_TILES_COLUMNS,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(5)

        // External write from Expressive Studio updates repository state.
        systemSettings.putIntForUser(
            Settings.System.QS_SHOW_VOLUME_SLIDER,
            1,
            UserHandle.USER_SYSTEM,
        )
        secureSettings.putIntForUser(
            Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
            0,
            UserHandle.USER_SYSTEM,
        )
        mainExecutor.runAllReady()

        assertThat(repository.themeSpec.value.showVolumeSlider).isTrue()
        assertThat(repository.themeSpec.value.brightnessSliderAtTop).isTrue()
    }

    @Test
    fun applyShareCode_updatesStateAndRejectsGarbageWithoutMutatingState() {
        repository.start()
        repository.selectPreset(EosQsPreset.BENTO)
        bgExecutor.runAllReady()

        assertThat(repository.applyShareCode("invalid-garbage")).isFalse()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)

        val shared = EosQsThemeSpec.defaultForPreset(EosQsPreset.SOFT_TONAL).copy(columns = 3)
        val code = EosQsThemeCodec.exportShareCode(shared)
        assertThat(repository.applyShareCode(code)).isTrue()
        assertThat(repository.themeSpec.value).isEqualTo(shared)
    }

    @Test
    fun savedThemes_saveApplyDeletePersistBoundedList() {
        repository.start()
        repository.selectPreset(EosQsPreset.BLUEPRINT)
        bgExecutor.runAllReady()

        assertThat(repository.saveCurrentTheme("   ")).isFalse()
        assertThat(repository.saveCurrentTheme("My Blueprint")).isTrue()
        bgExecutor.runAllReady()

        assertThat(repository.savedThemes.value).hasSize(1)
        assertThat(repository.savedThemes.value[0].name).isEqualTo("My Blueprint")

        repository.selectPreset(EosQsPreset.EXPRESSIVE)
        bgExecutor.runAllReady()
        assertThat(repository.applySavedTheme(repository.savedThemes.value[0])).isTrue()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BLUEPRINT)

        assertThat(repository.deleteSavedTheme("My Blueprint")).isTrue()
        bgExecutor.runAllReady()
        assertThat(repository.savedThemes.value).isEmpty()
    }
}
