/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.compose.theme.PlatformTheme
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosCompatShadowBitmap
import com.android.systemui.eos.EosCompatShadowWindowManagerGlobal
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.eosComposeActivityThemeRule
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.resolveQsTileGlassColor
import com.android.systemui.qs.panels.shared.model.EosQsColorTokens
import com.android.systemui.qs.panels.shared.model.EosQsPaletteSpec
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.ui.compose.infinitegrid.QSTileIconShapes
import com.android.systemui.qs.panels.ui.compose.infinitegrid.rememberEosAnimatedTileShape
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import androidx.compose.ui.semantics.getOrNull
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.qs.panels.ui.compose.EosQsVolumeSliderBar
import com.android.systemui.qs.ui.composable.QsBrightnessSettings
import com.android.systemui.qs.ui.composable.shouldShowStandaloneVolumeSlider
import com.android.systemui.qs.panels.ui.compose.infinitegrid.TileColors
import com.android.systemui.qs.panels.ui.compose.infinitegrid.LargeTileContent
import com.android.systemui.qs.panels.ui.compose.infinitegrid.TileContainer
import com.android.systemui.qs.panels.ui.viewmodel.AccessibilityUiState
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@SmallTest
@Config(shadows = [EosCompatShadowWindowManagerGlobal::class, EosCompatShadowBitmap::class])
@RunWith(AndroidJUnit4::class)
class EosQsVolumeAndPresetContrastTest : SysuiTestCase() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val composeRule = createComposeRule(effectContext = testDispatcher)

    @Rule
    @JvmField
    val testChain: RuleChain = RuleChain
        .outerRule(EosSameThreadWatchdogRule())
        .around(eosComposeActivityThemeRule())
        .around(composeRule)

    private fun lightPalette() = EosQsPaletteSpec(
        primary = 0xFF6750A4.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xFFEADDFF.toInt(),
        onPrimaryContainer = 0xFF21005D.toInt(),
        secondaryContainer = 0xFFE8DEF8.toInt(),
        onSecondaryContainer = 0xFF1D192B.toInt(),
        surfaceBackdrop = 0xFFFEF7FF.toInt(),
        surfaceEffect1 = 0xFFE6E0E9.toInt(),
        surfaceEffect2 = 0xFFDAD3DF.toInt(),
        surfaceContainerLow = 0xFFF7F2FA.toInt(),
        surfaceContainerHigh = 0xFFECE6F0.toInt(),
        onSurface = 0xFF1D1B20.toInt(),
        onSurfaceVariant = 0xFF49454F.toInt(),
        outline = 0xFF79747E.toInt(),
        outlineVariant = 0xFFCAC4D0.toInt(),
        isLightTheme = true,
        pureBlackDark = false,
    )

    private fun darkPalette(pureBlack: Boolean) = EosQsPaletteSpec(
        primary = 0xFFD0BCFF.toInt(),
        onPrimary = 0xFF381E72.toInt(),
        primaryContainer = 0xFF4F378B.toInt(),
        onPrimaryContainer = 0xFFEADDFF.toInt(),
        secondaryContainer = 0xFF4A4458.toInt(),
        onSecondaryContainer = 0xFFE8DEF8.toInt(),
        surfaceBackdrop = if (pureBlack) 0xFF000000.toInt() else 0xFF141218.toInt(),
        surfaceEffect1 = if (pureBlack) 0xFF121212.toInt() else 0xFF2B2930.toInt(),
        surfaceEffect2 = if (pureBlack) 0xFF1D1D1D.toInt() else 0xFF36343B.toInt(),
        surfaceContainerLow = if (pureBlack) 0xFF0A0A0A.toInt() else 0xFF1D1B20.toInt(),
        surfaceContainerHigh = if (pureBlack) 0xFF181818.toInt() else 0xFF2B2930.toInt(),
        onSurface = 0xFFE6E0E9.toInt(),
        onSurfaceVariant = 0xFFCAC4D0.toInt(),
        outline = 0xFF938F99.toInt(),
        outlineVariant = 0xFF49454F.toInt(),
        isLightTheme = false,
        pureBlackDark = pureBlack,
    )

    @Test
    fun allSixPresets_meetWcagAAAcrossLightDarkAndPureBlackModes() {
        val palettes = listOf(lightPalette(), darkPalette(false), darkPalette(true))
        for (palette in palettes) {
            for (preset in EosQsPreset.entries) {
                val spec = EosQsThemeSpec.defaultForPreset(preset)
                for (isActive in listOf(true, false)) {
                    for (isDual in listOf(false, true)) {
                        val iconOnly = preset == EosQsPreset.CLASSIC
                        val resolved = EosQsColorTokens.resolveArgb(
                            palette = palette,
                            spec = spec,
                            isActive = isActive,
                            isUnavailable = false,
                            isDualTarget = isDual,
                            iconOnly = iconOnly,
                        )
                        val effectiveBg = EosQsColorTokens.effectiveBackdropForContrast(
                            bgArgb = resolved.background,
                            panelBackdropArgb = palette.surfaceBackdrop,
                        )
                        val labelBg = if (iconOnly) palette.surfaceBackdrop else effectiveBg
                        val labelColor = if (iconOnly) resolved.classicLabel else resolved.label
                        val secColor = if (iconOnly) {
                            resolved.classicSecondaryLabel
                        } else {
                            resolved.secondaryLabel
                        }
                        val iconBg = if (isDual && !iconOnly) {
                            EosQsColorTokens.effectiveBackdropForContrast(
                                resolved.iconBackground,
                                palette.surfaceBackdrop,
                            )
                        } else {
                            effectiveBg
                        }

                        assertThat(ColorUtils.calculateContrast(labelColor, labelBg))
                            .isAtLeast(4.5)
                        assertThat(ColorUtils.calculateContrast(secColor, labelBg))
                            .isAtLeast(4.5)
                        assertThat(ColorUtils.calculateContrast(resolved.icon, iconBg))
                            .isAtLeast(3.0)

                        if (preset == EosQsPreset.BLUEPRINT) {
                            assertThat(resolved.border).isNotNull()
                            assertThat(
                                ColorUtils.calculateContrast(
                                    resolved.border!!,
                                    palette.surfaceBackdrop,
                                )
                            ).isAtLeast(3.0)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun liquidGlassPreset_respectsPowerAndA11yFloors_andGuaranteesGlassContrast() {
        val solidRepoSpec = ExpressiveGlassSpec(
            material = GlassMaterial.SOLID,
            windowBlurAllowed = true,
            batterySaverActive = false,
            pureBlackDarkActive = false,
            highContrastActive = false,
        )
        val enabledGlass = EosQsColorTokens.resolveEffectiveTileGlassSpec(
            repoSpec = solidRepoSpec,
            wantsTileGlass = true,
        )
        assertThat(enabledGlass.isSurfaceActive(GlassSurface.QS_TILES)).isTrue()

        for (gated in listOf(
            solidRepoSpec.copy(windowBlurAllowed = false),
            solidRepoSpec.copy(batterySaverActive = true),
            solidRepoSpec.copy(pureBlackDarkActive = true),
            solidRepoSpec.copy(highContrastActive = true),
        )) {
            val blocked = EosQsColorTokens.resolveEffectiveTileGlassSpec(gated, true)
            assertThat(blocked.isSurfaceActive(GlassSurface.QS_TILES)).isFalse()
        }

        val resolved = EosQsColorTokens.resolveArgb(
            palette = darkPalette(pureBlack = false),
            spec = EosQsThemeSpec.defaultForPreset(EosQsPreset.LIQUID_GLASS),
            isActive = true,
            isUnavailable = false,
            isDualTarget = false,
            iconOnly = false,
        )
        val glassColor = resolveQsTileGlassColor(
            baseColor = androidx.compose.ui.graphics.Color(resolved.background),
            labelColor = androidx.compose.ui.graphics.Color(resolved.label),
            secondaryLabelColor = androidx.compose.ui.graphics.Color(resolved.secondaryLabel),
            iconColor = androidx.compose.ui.graphics.Color(resolved.icon),
            spec = enabledGlass,
            includeIconContrast = true,
        )
        val argb = Color.argb(
            (glassColor.alpha * 255f).toInt(),
            (glassColor.red * 255f).toInt(),
            (glassColor.green * 255f).toInt(),
            (glassColor.blue * 255f).toInt(),
        )
        val overBlack = ColorUtils.compositeColors(argb, Color.BLACK)
        val overWhite = ColorUtils.compositeColors(argb, Color.WHITE)
        assertThat(ColorUtils.calculateContrast(resolved.label, overBlack)).isAtLeast(4.5)
        assertThat(ColorUtils.calculateContrast(resolved.label, overWhite)).isAtLeast(4.5)
    }

    @Test
    fun volumeSliderBar_dispatchesAudioWritesOffUiThread_andReceivesExternalBroadcast() {
        val clock = FakeSystemClock()
        val ioExecutor = FakeExecutor(clock)
        val mainExecutor = FakeExecutor(clock)
        val audioManager = mock<AudioManager>()
        whenever(audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)).thenReturn(0)
        whenever(audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).thenReturn(15)
        whenever(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenReturn(6)
        whenever(audioManager.ringerModeInternal).thenReturn(AudioManager.RINGER_MODE_NORMAL)

        var mounted by mutableStateOf(true)
        composeRule.setContent {
            PlatformTheme {
                if (mounted) {
                    EosQsVolumeSliderBar(
                        audioManager = audioManager,
                        ioExecutor = ioExecutor,
                        mainExecutor = mainExecutor,
                        bgHandler = Handler(Looper.getMainLooper()),
                        hapticsEnabled = false,
                        showRingerOverride = true,
                        sliderTestTag = "eos_vol_slider",
                        ringerButtonTestTag = "eos_ringer_btn",
                    )
                }
            }
        }
        ioExecutor.runAllReady()
        mainExecutor.runAllReady()
        composeRule.waitForIdle()

        val sliderNode = composeRule.onNodeWithTag("eos_vol_slider")
        val ringerNode = composeRule.onNodeWithTag("eos_ringer_btn")

        sliderNode.assertHeightIsAtLeast(48.dp)
        ringerNode.assertHeightIsAtLeast(48.dp)
        ringerNode.assertWidthIsAtLeast(48.dp)
        sliderNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(6f, 0f..15f, 0),
            )
        )

        // Accessibility setProgress updates local state without synchronous binder IPC.
        sliderNode.performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
        composeRule.waitForIdle()
        verify(audioManager, never()).setStreamVolume(any(), any(), any())

        ioExecutor.runAllReady()
        verify(audioManager).setStreamVolume(eq(AudioManager.STREAM_MUSIC), eq(12), eq(0))

        // Quick-tap ringer button also dispatches off the UI thread.
        ringerNode.performClick()
        composeRule.waitForIdle()
        verify(audioManager, never()).setRingerModeInternal(any())

        ioExecutor.runAllReady()
        verify(audioManager).setRingerModeInternal(any())

        // External VOLUME_CHANGED_ACTION broadcast updates slider state.
        val app = RuntimeEnvironment.getApplication()
        val registeredCountBeforeDispose = shadowOf(app).registeredReceivers.count {
            it.intentFilter.hasAction(AudioManager.VOLUME_CHANGED_ACTION)
        }
        assertThat(registeredCountBeforeDispose).isGreaterThan(0)

        val volIntent = Intent(AudioManager.VOLUME_CHANGED_ACTION).apply {
            putExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, AudioManager.STREAM_MUSIC)
            putExtra(AudioManager.EXTRA_VOLUME_STREAM_VALUE, 3)
        }
        for (wrapper in shadowOf(app).registeredReceivers) {
            if (wrapper.intentFilter.hasAction(AudioManager.VOLUME_CHANGED_ACTION)) {
                wrapper.broadcastReceiver.onReceive(app, volIntent)
            }
        }
        mainExecutor.runAllReady()
        composeRule.waitForIdle()
        sliderNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(3f, 0f..15f, 0),
            )
        )

        // Disposing composable unregisters receiver deterministically.
        mounted = false
        composeRule.waitForIdle()
        val registeredCountAfterDispose = shadowOf(app).registeredReceivers.count {
            it.intentFilter.hasAction(AudioManager.VOLUME_CHANGED_ACTION)
        }
        assertThat(registeredCountAfterDispose).isLessThan(registeredCountBeforeDispose)
    }

    @Test
    fun allSixPresets_unavailableStateMeetsContrastFloor() {
        val palettes = listOf(lightPalette(), darkPalette(false), darkPalette(true))
        for (palette in palettes) {
            for (preset in EosQsPreset.entries) {
                val spec = EosQsThemeSpec.defaultForPreset(preset)
                val res = EosQsColorTokens.resolveArgb(
                    palette = palette,
                    spec = spec,
                    isActive = false,
                    isUnavailable = true,
                    isDualTarget = false,
                    iconOnly = false,
                )
                val bg = EosQsColorTokens.effectiveBackdropForContrast(
                    bgArgb = res.background,
                    panelBackdropArgb = palette.surfaceBackdrop,
                )
                assertThat(ColorUtils.calculateContrast(res.label, bg)).isAtLeast(4.5)
                assertThat(ColorUtils.calculateContrast(res.icon, bg)).isAtLeast(3.0)
            }
        }
    }

    @Test
    fun volumeSliderBar_supportsMaxVolume25AndDndRingerInternalRefresh() {
        val clock = FakeSystemClock()
        val ioExecutor = FakeExecutor(clock)
        val mainExecutor = FakeExecutor(clock)
        val audioManager = mock<AudioManager>()
        whenever(audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)).thenReturn(0)
        whenever(audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).thenReturn(25)
        whenever(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenReturn(18)
        whenever(audioManager.ringerModeInternal).thenReturn(AudioManager.RINGER_MODE_NORMAL)

        composeRule.setContent {
            PlatformTheme {
                EosQsVolumeSliderBar(
                    audioManager = audioManager,
                    ioExecutor = ioExecutor,
                    mainExecutor = mainExecutor,
                    bgHandler = Handler(Looper.getMainLooper()),
                    hapticsEnabled = false,
                    showRingerOverride = true,
                    sliderTestTag = "eos_vol_25",
                    ringerButtonTestTag = "eos_ringer_25",
                )
            }
        }
        ioExecutor.runAllReady()
        mainExecutor.runAllReady()
        composeRule.waitForIdle()

        val sliderNode = composeRule.onNodeWithTag("eos_vol_25")
        sliderNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(18f, 0f..25f, 0),
            )
        )

        val app = RuntimeEnvironment.getApplication()
        val volIntent = Intent(AudioManager.VOLUME_CHANGED_ACTION).apply {
            putExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, AudioManager.STREAM_MUSIC)
            putExtra(AudioManager.EXTRA_VOLUME_STREAM_VALUE, 22)
        }
        for (wrapper in shadowOf(app).registeredReceivers) {
            if (wrapper.intentFilter.hasAction(AudioManager.VOLUME_CHANGED_ACTION)) {
                wrapper.broadcastReceiver.onReceive(app, volIntent)
            }
        }
        mainExecutor.runAllReady()
        composeRule.waitForIdle()
        sliderNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(22f, 0f..25f, 0),
            )
        )

        whenever(audioManager.ringerModeInternal).thenReturn(AudioManager.RINGER_MODE_VIBRATE)
        val ringerIntent = Intent(AudioManager.RINGER_MODE_CHANGED_ACTION).apply {
            putExtra(AudioManager.EXTRA_RINGER_MODE, AudioManager.RINGER_MODE_SILENT)
        }
        for (wrapper in shadowOf(app).registeredReceivers) {
            if (wrapper.intentFilter.hasAction(AudioManager.RINGER_MODE_CHANGED_ACTION)) {
                wrapper.broadcastReceiver.onReceive(app, ringerIntent)
            }
        }
        ioExecutor.runAllReady()
        mainExecutor.runAllReady()
        composeRule.waitForIdle()
        val expectedVibrate = context.getString(
            com.android.systemui.res.R.string.accessibility_ringer_vibrate
        )
        composeRule.onNodeWithTag("eos_ringer_25").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedVibrate)
        )
    }

    @Test
    fun commonTile_hiddenLabelsExposesContentDescriptionAndStateForTalkBack() {
        val a11y = AccessibilityUiState(
            contentDescription = "Wi-Fi",
            stateDescription = "Connected",
            accessibilityRole = androidx.compose.ui.semantics.Role.Switch,
            toggleableState = androidx.compose.ui.state.ToggleableState.On,
            clickLabel = "Toggle",
        )
        composeRule.setContent {
            PlatformTheme {
                val colors = TileColors(
                    background = androidx.compose.ui.graphics.Color.Blue,
                    iconBackground = androidx.compose.ui.graphics.Color.Blue,
                    label = androidx.compose.ui.graphics.Color.White,
                    secondaryLabel = androidx.compose.ui.graphics.Color.White,
                    icon = androidx.compose.ui.graphics.Color.White,
                    outline = androidx.compose.ui.graphics.Color.White,
                    classicLabel = androidx.compose.ui.graphics.Color.White,
                    classicSecondaryLabel = androidx.compose.ui.graphics.Color.White,
                )
                TileContainer(
                    onClick = {},
                    onLongClick = {},
                    accessibilityUiState = a11y,
                    iconOnly = false,
                    isDualTarget = false,
                    interactionSource = null,
                    hideLabels = true,
                    modifier = androidx.compose.ui.Modifier.testTag("hidden_label_tile"),
                ) {
                    LargeTileContent(
                        label = "Wi-Fi",
                        secondaryLabel = "Connected",
                        iconProvider = {
                            Icon.Resource(
                                com.android.systemui.res.R.drawable.ic_volume_media,
                                null,
                            )
                        },
                        sideDrawable = null,
                        colors = colors,
                        squishiness = { 1f },
                        accessibilityUiState = a11y,
                        hideLabels = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val node = composeRule.onNodeWithTag("hidden_label_tile")
        node.assert(
            SemanticsMatcher("has Wi-Fi contentDescription") { n ->
                n.config.getOrNull(SemanticsProperties.ContentDescription)
                    ?.any { it.contains("Wi-Fi") } == true
            }
        )
        node.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Connected")
        )
    }


    @Test
    fun fullPresetFillDualIconMatrix_meetsContrastAndTranslucentFallbackAcrossBackdrops() {
        val palettes = listOf(lightPalette(), darkPalette(false), darkPalette(true))
        for (palette in palettes) {
            for (preset in EosQsPreset.entries) {
                for (fill in QsFillStyle.entries) {
                    val spec = EosQsThemeSpec.defaultForPreset(preset).copy(fillStyle = fill)
                    for (active in listOf(true, false)) {
                        for (unavailable in listOf(false, true)) {
                            for (dual in listOf(false, true)) {
                                for (iconOnly in listOf(false, true)) {
                                    for (glassShaderActive in listOf(true, false)) {
                                        val res = EosQsColorTokens.resolveArgb(
                                            palette = palette,
                                            spec = spec,
                                            isActive = active,
                                            isUnavailable = unavailable,
                                            isDualTarget = dual,
                                            iconOnly = iconOnly,
                                            isGlassShaderActive = glassShaderActive,
                                        )
                                        val bg = EosQsColorTokens.effectiveBackdropForContrast(
                                            bgArgb = res.background,
                                            panelBackdropArgb = palette.surfaceBackdrop,
                                        )
                                        assertThat(
                                            ColorUtils.calculateContrast(res.label, bg)
                                        ).isAtLeast(4.5)
                                        assertThat(
                                            ColorUtils.calculateContrast(res.secondaryLabel, bg)
                                        ).isAtLeast(4.5)

                                        // EditTile 2x2 badge uses res.label over resolved bg.
                                        if (fill == QsFillStyle.GLASS && glassShaderActive) {
                                            val gColor = resolveQsTileGlassColor(
                                                baseColor = androidx.compose.ui.graphics.Color(
                                                    res.background,
                                                ),
                                                labelColor = androidx.compose.ui.graphics.Color(
                                                    res.label,
                                                ),
                                                secondaryLabelColor =
                                                    androidx.compose.ui.graphics.Color(
                                                        res.secondaryLabel,
                                                    ),
                                                iconColor = androidx.compose.ui.graphics.Color(
                                                    res.icon,
                                                ),
                                                spec = ExpressiveGlassSpec(
                                                    material = GlassMaterial.LIQUID,
                                                ),
                                                includeIconContrast = !(dual && !iconOnly),
                                            )
                                            val gArgb = Color.argb(
                                                (gColor.alpha * 255f).roundToInt(),
                                                (gColor.red * 255f).roundToInt(),
                                                (gColor.green * 255f).roundToInt(),
                                                (gColor.blue * 255f).roundToInt(),
                                            )
                                            assertThat(
                                                ColorUtils.calculateContrast(
                                                    res.label,
                                                    ColorUtils.compositeColors(gArgb, Color.BLACK),
                                                )
                                            ).isAtLeast(4.5)
                                            assertThat(
                                                ColorUtils.calculateContrast(
                                                    res.label,
                                                    ColorUtils.compositeColors(gArgb, Color.WHITE),
                                                )
                                            ).isAtLeast(4.5)
                                        }

                                        val iconBg = EosQsColorTokens.effectiveBackdropForContrast(
                                            bgArgb = res.iconBackground,
                                            panelBackdropArgb = palette.surfaceBackdrop,
                                        )
                                        assertThat(
                                            ColorUtils.calculateContrast(res.icon, iconBg)
                                        ).isAtLeast(3.0)

                                        if (Color.alpha(res.background) < 0xFE &&
                                            !palette.pureBlackDark
                                        ) {
                                            val overBlk = ColorUtils.compositeColors(
                                                res.background,
                                                Color.BLACK,
                                            )
                                            val overWht = ColorUtils.compositeColors(
                                                res.background,
                                                Color.WHITE,
                                            )
                                            assertThat(
                                                ColorUtils.calculateContrast(res.label, overBlk)
                                            ).isAtLeast(4.5)
                                            assertThat(
                                                ColorUtils.calculateContrast(res.label, overWht)
                                            ).isAtLeast(4.5)
                                        }

                                        val badgeBg = EosQsColorTokens.effectiveBackdropForContrast(
                                            bgArgb = res.iconBadgeBackground,
                                            panelBackdropArgb = palette.surfaceBackdrop,
                                        )
                                        assertThat(
                                            ColorUtils.calculateContrast(res.icon, badgeBg)
                                        ).isAtLeast(3.0)

                                        res.border?.let { stroke ->
                                            assertThat(
                                                ColorUtils.calculateContrast(
                                                    stroke,
                                                    palette.surfaceBackdrop,
                                                )
                                            ).isAtLeast(3.0)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val gatedGlass = EosQsColorTokens.resolveArgb(
            palette = darkPalette(pureBlack = false),
            spec = EosQsThemeSpec.defaultForPreset(EosQsPreset.LIQUID_GLASS),
            isActive = true,
            isUnavailable = false,
            isDualTarget = false,
            iconOnly = false,
            isGlassShaderActive = false,
        )
        assertThat(Color.alpha(gatedGlass.background)).isIn(204..255)
    }

    @Test
    fun rememberEosAnimatedTileShape_updatesOutlineWhenCornerAnimates() {
        var targetCorner by mutableStateOf(8.dp)
        lateinit var capturedShape: Shape
        composeRule.setContent {
            PlatformTheme {
                val (shape, _) = rememberEosAnimatedTileShape(
                    targetCorner = targetCorner,
                    animatorsEnabled = false,
                )
                capturedShape = shape
            }
        }
        composeRule.waitForIdle()
        val size = Size(200f, 100f)
        val density = Density(2f)
        val outline1 = capturedShape.createOutline(size, LayoutDirection.Ltr, density)
            as Outline.Rounded
        assertThat(outline1.roundRect.topLeftCornerRadius.x).isWithin(0.1f).of(16f)

        targetCorner = 24.dp
        composeRule.waitForIdle()
        val outline2 = capturedShape.createOutline(size, LayoutDirection.Ltr, density)
            as Outline.Rounded
        assertThat(outline2.roundRect.topLeftCornerRadius.x).isWithin(0.1f).of(48f)
    }

    @Test
    fun singleTargetCustomIconBacking_andNullGlassTileContent_renderCleanly() {
        composeRule.setContent {
            PlatformTheme {
                val colors = TileColors(
                    background = androidx.compose.ui.graphics.Color.DarkGray,
                    iconBackground = androidx.compose.ui.graphics.Color.Gray,
                    label = androidx.compose.ui.graphics.Color.White,
                    secondaryLabel = androidx.compose.ui.graphics.Color.White,
                    icon = androidx.compose.ui.graphics.Color.White,
                    outline = androidx.compose.ui.graphics.Color.White,
                    classicLabel = androidx.compose.ui.graphics.Color.White,
                    classicSecondaryLabel = androidx.compose.ui.graphics.Color.White,
                )
                LargeTileContent(
                    label = "Flashlight",
                    secondaryLabel = "Off",
                    iconProvider = {
                        Icon.Resource(com.android.systemui.res.R.drawable.ic_volume_media, null)
                    },
                    sideDrawable = null,
                    colors = colors,
                    squishiness = { 1f },
                    iconBackingShape = QSTileIconShapes.shapeForKey("squircle"),
                    hasCustomIconShape = true,
                    iconBadgeColor = androidx.compose.ui.graphics.Color.Black,
                    toggleClick = null,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Flashlight").assertExists()
    }

    @Test
    fun standaloneQsVolume_respectsUpgradeOptInAndShowVolumeToggle() {
        val stockSpec = EosQsThemeSpec()
        assertThat(
            shouldShowStandaloneVolumeSlider(
                showBrightnessSlider = false,
                themeSpec = stockSpec,
                brightnessSettings = QsBrightnessSettings(
                    sliderAtTop = true,
                    showSlider = 0,
                    volumeMode = 3,
                    hasExplicitVolumeSetting = false,
                ),
            )
        ).isFalse()

        assertThat(
            shouldShowStandaloneVolumeSlider(
                showBrightnessSlider = false,
                themeSpec = stockSpec,
                brightnessSettings = QsBrightnessSettings(
                    sliderAtTop = true,
                    showSlider = 0,
                    volumeMode = 2,
                    hasExplicitVolumeSetting = false,
                ),
            )
        ).isTrue()

        assertThat(
            shouldShowStandaloneVolumeSlider(
                showBrightnessSlider = false,
                themeSpec = stockSpec.copy(showVolumeSlider = false),
                brightnessSettings = QsBrightnessSettings(
                    sliderAtTop = true,
                    showSlider = 0,
                    volumeMode = 3,
                    hasExplicitVolumeSetting = true,
                ),
            )
        ).isFalse()
    }

    @Test
    fun resolveArgb_withTranslucentSurfaceBackdrop_neverThrowsContrastException() {
        val translucentPalette = EosQsPaletteSpec(
            primary = 0xFF4F8CFF.toInt(),
            onPrimary = 0xFF001B3D.toInt(),
            primaryContainer = 0xFFD6E3FF.toInt(),
            onPrimaryContainer = 0xFF001B3D.toInt(),
            secondaryContainer = 0xFFDCE2F9.toInt(),
            onSecondaryContainer = 0xFF141B2C.toInt(),
            surfaceBackdrop = 0x80121318.toInt(),
            surfaceEffect1 = 0xCC1E2028.toInt(),
            surfaceEffect2 = 0xCC282A34.toInt(),
            surfaceContainerLow = 0xFF1A1C22.toInt(),
            surfaceContainerHigh = 0xFF282A32.toInt(),
            onSurface = 0xFFE3E2E6.toInt(),
            onSurfaceVariant = 0xFFC4C6D0.toInt(),
            outline = 0xFF8E9099.toInt(),
            outlineVariant = 0xFF44474F.toInt(),
            isLightTheme = false,
            pureBlackDark = false,
        )
        for (preset in EosQsPreset.entries) {
            val resolved = EosQsColorTokens.resolveArgb(
                palette = translucentPalette,
                spec = EosQsThemeSpec.defaultForPreset(preset),
                isActive = true,
                isUnavailable = false,
                isDualTarget = true,
                iconOnly = false,
            )
            assertThat(resolved.label).isNotEqualTo(0)
        }
    }
}
