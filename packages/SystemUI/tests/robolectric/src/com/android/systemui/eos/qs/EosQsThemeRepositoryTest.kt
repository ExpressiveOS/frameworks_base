/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import com.android.systemui.settings.FakeUserFileManager
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.settings.SystemSettings
import com.android.systemui.util.time.FakeSystemClock
import com.android.systemui.qs.panels.shared.model.TileSpan
import com.android.systemui.qs.panels.shared.model.SizedTileImpl
import com.android.systemui.qs.panels.shared.model.splitInRowsSequence
import com.android.systemui.qs.panels.ui.viewmodel.InfiniteGridViewModel
import com.android.systemui.qs.panels.ui.viewmodel.QuickQuickSettingsViewModel
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.google.common.truth.Truth.assertThat
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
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
    private lateinit var userFileManager: FakeUserFileManager
    private lateinit var repository: EosQsThemeRepository

    @Before
    fun setUp() {
        fakeClock = FakeSystemClock()
        mainExecutor = FakeExecutor(fakeClock)
        bgExecutor = FakeExecutor(fakeClock)
        systemSettings = FakeSettings()
        secureSettings = FakeSettings()
        userTracker = FakeUserTracker()
        userFileManager = FakeUserFileManager()
        repository = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = userFileManager,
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
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        val spec = repository.themeSpec.value
        assertThat(spec.preset).isEqualTo(EosQsPreset.CLASSIC)
        assertThat(spec.labelMode).isEqualTo(QsLabelMode.BELOW)
    }

    @Test
    fun selectPresetAndUpdateSpec_emitsLiveStateWithoutRestart() {
        repository.start()
        bgExecutor.runAllReady()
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
        assertThat(repository.themeSpec.value.columnsOverride).isNull()
    }

    @Test
    fun updateSpec_debounces120msOnBackgroundExecutorAndDoesNotThrashMainThread() {
        repository.start()
        bgExecutor.runAllReady()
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
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)

        // Write for another user (10) must be ignored while user 0 is active.
        systemSettings.putIntForUser(
            Settings.System.EOS_QS_PRESET,
            EosQsPreset.SOFT_TONAL.id,
            10,
        )
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)

        // Switching to user 10 loads user 10 settings cleanly on @Background.
        userTracker.set(listOf(UserInfo(10, "Work", 0)), 0)
        mainExecutor.runAllReady()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.SOFT_TONAL)
    }

    @Test
    fun legacySync_volumeSliderAndBrightnessPositionSyncBidirectionally() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repository.updateSpec {
            it.copy(showVolumeSlider = false, brightnessSliderAtTop = false, columnsOverride = 5)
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
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        assertThat(repository.themeSpec.value.showVolumeSlider).isTrue()
        assertThat(repository.themeSpec.value.brightnessSliderAtTop).isTrue()
    }

    @Test
    fun applyShareCode_updatesStateAndRejectsGarbageWithoutMutatingState() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
        repository.selectPreset(EosQsPreset.BENTO)
        bgExecutor.runAllReady()

        assertThat(repository.applyShareCode("invalid-garbage")).isFalse()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)

        val shared = EosQsThemeSpec.defaultForPreset(EosQsPreset.SOFT_TONAL)
            .copy(columnsOverride = 3)
        val code = EosQsThemeCodec.exportShareCode(shared)
        assertThat(repository.applyShareCode(code)).isTrue()
        assertThat(repository.themeSpec.value).isEqualTo(shared)
    }

    @Test
    fun savedThemes_saveApplyDeletePersistBoundedList() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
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

        // Saved looks persist in UserFileManager storage, not quota-limited Settings.System.
        assertThat(
            systemSettings.getStringForUser(
                Settings.System.EOS_QS_SAVED_THEMES,
                UserHandle.USER_SYSTEM,
            )
        ).isNull()
        val storedPrefs = userFileManager
            .getSharedPreferences(
                "eos_qs_saved_looks",
                Context.MODE_PRIVATE,
                UserHandle.USER_SYSTEM,
            )
            .getString("saved_looks_json", null)
        assertThat(storedPrefs).contains("My Blueprint")

        assertThat(repository.deleteSavedTheme("My Blueprint")).isTrue()
        bgExecutor.runAllReady()
        assertThat(repository.savedThemes.value).isEmpty()
    }

    @Test
    fun writeOrderAndSelfEcho_applyShareCodeWritesSpecFirstAndDoesNotRevertToPresetDefaults() {
        val observedWrites = mutableListOf<String>()
        val baseFake = FakeSettings()
        val recordingSettings = object : SystemSettings by baseFake {
            override fun putStringForUser(name: String, value: String?, userHandle: Int): Boolean {
                observedWrites.add("str:$name")
                return baseFake.putStringForUser(name, value, userHandle)
            }

            override fun putIntForUser(name: String, value: Int, userHandle: Int): Boolean {
                observedWrites.add("int:$name")
                return baseFake.putIntForUser(name, value, userHandle)
            }
        }
        val repo = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = recordingSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = userFileManager,
        )
        repo.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        recordingSettings.putIntForUser(
            Settings.System.EOS_QS_PRESET,
            EosQsPreset.EXPRESSIVE.id,
            UserHandle.USER_SYSTEM,
        )
        observedWrites.clear()

        val custom = EosQsThemeSpec.defaultForPreset(EosQsPreset.BENTO).copy(
            tileHeightDp = 84,
            activeCornerPercent = 12,
            showVolumeSlider = false,
        )
        assertThat(repo.applyShareCode(EosQsThemeCodec.exportShareCode(custom))).isTrue()
        // Simulate intermediate EOS_QS_PRESET echo arriving while write is in-flight
        val presetUri = Settings.System.getUriFor(Settings.System.EOS_QS_PRESET)
        repo.onSettingsChangedForTesting(setOf(Settings.System.EOS_QS_PRESET))
        assertThat(presetUri).isNotNull()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        val specIdx = observedWrites.indexOf("str:${Settings.System.EOS_QS_THEME_SPEC}")
        val presetIdx = observedWrites.indexOf("int:${Settings.System.EOS_QS_PRESET}")
        assertThat(specIdx).isAtLeast(0)
        assertThat(presetIdx).isGreaterThan(specIdx)
        assertThat(repo.themeSpec.value).isEqualTo(custom)
        repo.stop()
    }

    @Test
    fun columnsOverride_autoDoesNotForceWriteQsTilesColumns_andClearResetsToAuto() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repository.selectPreset(EosQsPreset.LIQUID_GLASS)
        bgExecutor.runAllReady()
        assertThat(
            systemSettings.getStringForUser(
                Settings.System.QS_TILES_COLUMNS,
                UserHandle.USER_SYSTEM,
            )
        ).isNull()

        repository.updateSpecNow { it.copy(columnsOverride = 5) }
        bgExecutor.runAllReady()
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_TILES_COLUMNS,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(5)

        repository.clearColumnsOverride()
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.columnsOverride).isNull()
        assertThat(
            systemSettings.getStringForUser(
                Settings.System.QS_TILES_COLUMNS,
                UserHandle.USER_SYSTEM,
            )
        ).isNull()
    }

    @Test
    fun legacySync_changingQsTilesColumnsKeepsStockTileAppearance() {
        systemSettings.putIntForUser(Settings.System.QS_TILES_COLUMNS, 5, UserHandle.USER_SYSTEM)
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        assertThat(repository.themeSpec.value.columnsOverride).isEqualTo(5)
        assertThat(repository.themeSpec.value.isStockTileAppearance()).isTrue()
    }

    @Test
    fun clipboardCopyAndPaste_usesUserContextAndRejectsContentUriOrOversizedWithoutCoerce() {
        val secondaryCm = mock<ClipboardManager>()
        val secondaryCtx = mock<Context>()
        whenever(secondaryCtx.getSystemService(ClipboardManager::class.java))
            .thenReturn(secondaryCm)
        val secondaryTracker = FakeUserTracker(_userId = 10, userContext = secondaryCtx)
        val repo = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            userTracker = secondaryTracker,
            userFileManager = userFileManager,
        )
        repo.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repo.selectPreset(EosQsPreset.BENTO)
        assertThat(repo.copyShareCodeToClipboard()).isTrue()
        verify(secondaryCm).setPrimaryClip(any())

        val uriItem = mock<ClipData.Item>()
        whenever(uriItem.text).thenReturn(null)
        val uriClip = mock<ClipData>()
        whenever(uriClip.itemCount).thenReturn(1)
        whenever(uriClip.getItemAt(0)).thenReturn(uriItem)
        whenever(secondaryCm.primaryClip).thenReturn(uriClip)
        assertThat(repo.pasteShareCodeFromClipboard()).isEqualTo(
            EosQsThemeRepository.PasteResult.INVALID
        )
        verify(uriItem, never()).coerceToText(any())

        val blueprint = EosQsThemeSpec.defaultForPreset(EosQsPreset.BLUEPRINT)
            .copy(showVolumeSlider = false)
        val shareCode = EosQsThemeCodec.exportShareCode(blueprint)
        val validItem = mock<ClipData.Item>()
        whenever(validItem.text).thenReturn(shareCode)
        val validClip = mock<ClipData>()
        whenever(validClip.itemCount).thenReturn(1)
        whenever(validClip.getItemAt(0)).thenReturn(validItem)
        whenever(secondaryCm.primaryClip).thenReturn(validClip)

        assertThat(repo.pasteShareCodeFromClipboard()).isEqualTo(
            EosQsThemeRepository.PasteResult.APPLIED
        )
        assertThat(repo.themeSpec.value).isEqualTo(blueprint)
        repo.stop()
    }

    @Test
    fun infiniteGridViewModel_paginates2x2TilesWithoutExceedingPageRowBudget() {
        val tiles = (0 until 7).map { mock<TileViewModel>() }
        val spans = listOf(
            TileSpan(width = 2, height = 2),
            TileSpan(width = 1, height = 1),
            TileSpan(width = 1, height = 1),
            TileSpan(width = 1, height = 1),
            TileSpan(width = 1, height = 1),
            TileSpan(width = 2, height = 2),
            TileSpan(width = 1, height = 1),
        )
        val pages3Rows = InfiniteGridViewModel.splitIntoPages2D(
            tiles = tiles,
            columns = 4,
            maxRowsPerPage = 3,
            spanAt = { spans[it] },
        )
        assertThat(pages3Rows).hasSize(2)
        assertThat(pages3Rows[0]).hasSize(5)
        assertThat(pages3Rows[1]).hasSize(2)

        val pages1Row = InfiniteGridViewModel.splitIntoPages2D(
            tiles = tiles.take(3),
            columns = 4,
            maxRowsPerPage = 1,
            spanAt = { spans[it] },
        )
        assertThat(pages1Row).hasSize(1)
        assertThat(pages1Row[0]).hasSize(3)
    }

    @Test
    fun clearTileSpanAndReset_clearsCustomSpansWhilePreservingOtherPrefs() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repository.updateSpecNow { cur ->
            cur.copy(
                preset = EosQsPreset.BENTO,
                showVolumeSlider = false,
                tileSpans = mapOf(
                    "wifi" to TileSpan(2, 2),
                    "bt" to TileSpan(2, 1),
                ),
            )
        }
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.tileSpans).hasSize(2)

        repository.clearTileSpan("wifi")
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.tileSpans).doesNotContainKey("wifi")
        assertThat(repository.themeSpec.value.spanFor("bt")).isEqualTo(TileSpan(2, 1))
        assertThat(repository.themeSpec.value.showVolumeSlider).isFalse()

        repository.clearAllTileSpans()
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.tileSpans).isEmpty()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)
        assertThat(repository.themeSpec.value.showVolumeSlider).isFalse()
    }


    @Test
    fun settingsQuotaException_doesNotCrashAndPersistsSavedLooksInUserFileManager() {
        val baseFake = FakeSettings()
        val throwingSettings = object : SystemSettings by baseFake {
            override fun putStringForUser(name: String, value: String?, userHandle: Int): Boolean {
                throw IllegalStateException("You are adding too many system settings. ")
            }

            override fun putIntForUser(name: String, value: Int, userHandle: Int): Boolean {
                throw IllegalStateException("You are adding too many system settings. ")
            }
        }
        val quotaRepo = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = throwingSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = userFileManager,
        )
        quotaRepo.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        quotaRepo.selectPreset(EosQsPreset.BENTO)
        quotaRepo.updateSpec { it.copy(tileHeightDp = 82) }
        fakeClock.advanceTime(150L)
        bgExecutor.runAllReady()

        assertThat(quotaRepo.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)
        assertThat(quotaRepo.themeSpec.value.tileHeightDp).isEqualTo(82)
        assertThat(quotaRepo.saveCurrentTheme("Quota Safe Look")).isTrue()
        bgExecutor.runAllReady()
        quotaRepo.stop()

        val restarted = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = throwingSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = userFileManager,
        )
        restarted.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
        assertThat(restarted.savedThemes.value).hasSize(1)
        assertThat(restarted.savedThemes.value[0].name).isEqualTo("Quota Safe Look")
        restarted.stop()
    }

    @Test
    fun legacyLabelHideZeroEcho_preservesBelowModeAfterHiddenToBelow() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repository.updateSpecNow {
            EosQsThemeSpec.defaultForPreset(EosQsPreset.BENTO).copy(labelMode = QsLabelMode.HIDDEN)
        }
        bgExecutor.runAllReady()
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_TILE_LABEL_HIDE,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(1)

        repository.updateSpecNow { it.copy(labelMode = QsLabelMode.BELOW) }
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.labelMode).isEqualTo(QsLabelMode.BELOW)
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_TILE_LABEL_HIDE,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(0)

        // Delayed Settings observer callback for QS_TILE_LABEL_HIDE = 0 must not revert BELOW.
        repository.onSettingsChangedForTesting(setOf(Settings.System.QS_TILE_LABEL_HIDE))
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
        assertThat(repository.themeSpec.value.labelMode).isEqualTo(QsLabelMode.BELOW)
    }

    @Test
    fun legacyIconShapeLabelHideAndTabletColumns_preserveStockTileAppearance() {
        systemSettings.putIntForUser(Settings.System.QS_PANEL_STYLE, 0, UserHandle.USER_SYSTEM)
        systemSettings.putStringForUser(
            Settings.System.QS_TILE_ICON_SHAPE,
            "squircle",
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(Settings.System.QS_TILE_LABEL_HIDE, 1, UserHandle.USER_SYSTEM)
        systemSettings.putIntForUser(Settings.System.QS_TILES_COLUMNS, 6, UserHandle.USER_SYSTEM)

        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        val spec = repository.themeSpec.value
        assertThat(spec.isStockTileAppearance()).isTrue()
        assertThat(spec.iconShapeKey).isEqualTo("squircle")
        assertThat(spec.labelMode).isEqualTo(QsLabelMode.INSIDE)
        assertThat(spec.columnsOverride).isNull()

        repository.updateSpecNow(markCustomChrome = false) { it.copy(showVolumeSlider = false) }
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.isStockTileAppearance()).isTrue()
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_TILES_COLUMNS,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(6)
    }

    @Test
    fun selectPreset_preservesColumnsOverrideAcrossPresetSwitches() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repository.updateSpecNow(markCustomChrome = false) { it.copy(columnsOverride = 5) }
        bgExecutor.runAllReady()

        repository.selectPreset(EosQsPreset.BENTO)
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)
        assertThat(repository.themeSpec.value.columnsOverride).isEqualTo(5)
        assertThat(
            systemSettings.getIntForUser(
                Settings.System.QS_TILES_COLUMNS,
                -1,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(5)
    }

    @Test
    fun selectPreset_preservesTileSpansAndQsRequestsGlass_whileResetClearsSpans() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repository.updateSpecNow {
            EosQsThemeSpec.defaultForPreset(EosQsPreset.BENTO).copy(
                tileSpans = mapOf("wifi" to TileSpan(2, 2)),
            )
        }
        bgExecutor.runAllReady()
        assertThat(repository.qsRequestsGlass.value).isFalse()

        repository.selectPreset(EosQsPreset.LIQUID_GLASS)
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.spanFor("wifi")).isEqualTo(TileSpan(2, 2))
        assertThat(repository.qsRequestsGlass.value).isTrue()
        assertThat(repository.isTileGlassRequested()).isTrue()

        repository.resetCurrentPreset()
        bgExecutor.runAllReady()
        assertThat(repository.themeSpec.value.tileSpans).isEmpty()
        assertThat(repository.qsRequestsGlass.value).isTrue()
    }

    @Test
    fun updateSpec_debounceRace_preservesPendingFlagUntilLatestCompletes() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        repository.updateSpec { it.copy(tileHeightDp = 64) }
        fakeClock.advanceTime(60L)
        repository.updateSpec { it.copy(tileHeightDp = 86) }
        fakeClock.advanceTime(130L)
        bgExecutor.runAllReady()

        val saved = systemSettings.getStringForUser(
            Settings.System.EOS_QS_THEME_SPEC,
            UserHandle.USER_SYSTEM,
        )
        assertThat(EosQsThemeCodec.decode(saved).tileHeightDp).isEqualTo(86)
    }

    @Test
    fun applyShareCode_withNameDoesNotSilentlyAutoSaveOrEvictSavedLooks() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        assertThat(repository.saveCurrentTheme("User Saved")).isTrue()
        val code = EosQsThemeCodec.exportShareCode(
            EosQsThemeSpec.defaultForPreset(EosQsPreset.BLUEPRINT),
            name = "Pasted Look",
        )
        assertThat(repository.applyShareCode(code)).isTrue()
        bgExecutor.runAllReady()

        assertThat(repository.themeSpec.value.preset).isEqualTo(EosQsPreset.BLUEPRINT)
        assertThat(repository.savedThemes.value).hasSize(1)
        assertThat(repository.savedThemes.value[0].name).isEqualTo("User Saved")
    }

    @Test
    fun reloadSavedThemes_keepsLegacySettingIfCommitFails_andClearsOnCommit() {
        val spec = EosQsThemeSpec.defaultForPreset(EosQsPreset.BENTO)
        val legacy = "[{\"n\":\"KeepMe\",\"s\":" +
            EosQsThemeCodec.encode(spec) + "}]"
        systemSettings.putStringForUser(
            Settings.System.EOS_QS_SAVED_THEMES,
            legacy,
            UserHandle.USER_SYSTEM,
        )
        val failingFileMgr = mock<com.android.systemui.settings.UserFileManager>()
        whenever(failingFileMgr.getSharedPreferences(any(), any(), any()))
            .thenThrow(IllegalStateException("disk unavailable"))
        val failRepo = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = failingFileMgr,
        )
        failRepo.start()
        bgExecutor.runAllReady()
        assertThat(failRepo.savedThemes.value).hasSize(1)
        assertThat(
            systemSettings.getStringForUser(
                Settings.System.EOS_QS_SAVED_THEMES,
                UserHandle.USER_SYSTEM,
            )
        ).isEqualTo(legacy)
        failRepo.stop()

        repository.start()
        bgExecutor.runAllReady()
        assertThat(repository.savedThemes.value).hasSize(1)
        assertThat(repository.savedThemes.value[0].name).isEqualTo("KeepMe")
        assertThat(
            systemSettings.getStringForUser(
                Settings.System.EOS_QS_SAVED_THEMES,
                UserHandle.USER_SYSTEM,
            )
        ).isNull()
    }

    @Test
    fun directBootLockedStart_refusesDestructiveSaveUntilUnlock_andReloadsSavedThemesOnUnlock() {
        val realPrefs = userFileManager.getSharedPreferences(
            EosQsThemeRepository.PREFS_SAVED_LOOKS,
            Context.MODE_PRIVATE,
            UserHandle.USER_SYSTEM,
        )
        val existing = com.android.systemui.qs.panels.shared.model.SavedQsTheme(
            name = "My Night Look",
            shareCode = EosQsThemeCodec.exportShareCode(EosQsThemeSpec()),
            presetId = EosQsPreset.EXPRESSIVE.id,
        )
        realPrefs.edit().putString(
            EosQsThemeRepository.KEY_SAVED_LOOKS_JSON,
            EosQsThemeCodec.encodeSavedThemesCompact(listOf(existing)),
        ).commit()

        var unlocked = false
        val gatedFileMgr = mock<com.android.systemui.settings.UserFileManager>()
        whenever(gatedFileMgr.getSharedPreferences(any(), any(), any())).thenAnswer {
            if (!unlocked) throw IllegalStateException("CE storage locked")
            realPrefs
        }
        val directBootRepo = EosQsThemeRepository(
            context = mContext,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = gatedFileMgr,
        )
        directBootRepo.start()
        bgExecutor.runAllReady()
        assertThat(directBootRepo.saveCurrentTheme("Should Not Wipe")).isFalse()

        unlocked = true
        assertThat(directBootRepo.saveCurrentTheme("Daytime Glass")).isTrue()
        bgExecutor.runAllReady()
        assertThat(directBootRepo.savedThemes.value.map { it.name })
            .containsExactly("Daytime Glass", "My Night Look")
            .inOrder()
        directBootRepo.stop()
    }

    @Test
    fun userSwitchBeforeBackgroundReload_saveCurrentThemeIsolatesPerUserSavedLooks() {
        repository.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()

        assertThat(repository.saveCurrentTheme("User0 Look")).isTrue()
        bgExecutor.runAllReady()

        // Switch to user 10 and save a user-10-only look.
        userTracker.set(listOf(UserInfo(10, "Work", 0)), 0)
        mainExecutor.runAllReady()
        bgExecutor.runAllReady()
        assertThat(repository.savedThemes.value).isEmpty()
        assertThat(repository.saveCurrentTheme("User10 Look")).isTrue()
        bgExecutor.runAllReady()
        assertThat(repository.savedThemes.value.map { it.name }).containsExactly("User10 Look")

        // Switch back to user 0 and immediately save BEFORE bgExecutor runs reloadAll(0).
        userTracker.set(listOf(UserInfo(UserHandle.USER_SYSTEM, "Owner", 0)), 0)
        mainExecutor.runAllReady()
        assertThat(repository.savedThemes.value).isEmpty()
        assertThat(repository.saveCurrentTheme("User0 Immediate")).isTrue()
        bgExecutor.runAllReady()

        assertThat(repository.savedThemes.value.map { it.name })
            .containsExactly("User0 Immediate", "User0 Look")
            .inOrder()
        val user0Prefs = userFileManager
            .getSharedPreferences(
                EosQsThemeRepository.PREFS_SAVED_LOOKS,
                Context.MODE_PRIVATE,
                UserHandle.USER_SYSTEM,
            )
            .getString(EosQsThemeRepository.KEY_SAVED_LOOKS_JSON, null)
        assertThat(user0Prefs).contains("User0 Immediate")
        assertThat(user0Prefs).contains("User0 Look")
        assertThat(user0Prefs).doesNotContain("User10 Look")
    }

    @Test
    fun quickQuickSettingsViewModel_oneColumnWithDefaultLargeTile_clampsWidthWithoutThrowing() {
        val wifi = TileSpec.create("wifi")
        for (cols in listOf(1, 0)) {
            val safeCols = cols.coerceAtLeast(1)
            val width = QuickQuickSettingsViewModel.resolveQqsTileWidth(
                spec = wifi,
                columns = cols,
                largeTilesSpan = 2,
                largeTiles = setOf(wifi),
                themeSpec = EosQsThemeSpec(),
            )
            assertThat(width).isEqualTo(1)
            val rows = splitInRowsSequence(listOf(SizedTileImpl(wifi, width)), safeCols).toList()
            assertThat(rows).hasSize(1)
        }
    }
}
