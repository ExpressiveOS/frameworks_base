/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import com.android.compose.theme.PlatformTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosCompatShadowBitmap
import com.android.systemui.eos.EosCompatShadowWindowManagerGlobal
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.eosComposeActivityThemeRule
import com.android.systemui.grid.ui.compose.VerticalSpannedGrid
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.shared.model.TileSpan
import com.android.systemui.qs.panels.ui.compose.LocalEosQsThemeRepository
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EosQsCustomizerSheet
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.settings.FakeUserFileManager
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@SmallTest
@Config(shadows = [EosCompatShadowWindowManagerGlobal::class, EosCompatShadowBitmap::class])
@RunWith(AndroidJUnit4::class)
class EosQsCustomizerSheetComposeTest : SysuiTestCase() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val composeRule = createComposeRule(effectContext = testDispatcher)
    private var repo: EosQsThemeRepository? = null

    @Rule
    @JvmField
    val testChain: RuleChain = RuleChain
        .outerRule(EosSameThreadWatchdogRule())
        .around(eosComposeActivityThemeRule())
        .around(composeRule)

    @After
    fun tearDown() {
        repo?.stop()
        repo = null
    }

    private fun createStartedRepo(): Pair<EosQsThemeRepository, FakeExecutor> {
        val clock = FakeSystemClock()
        val mainExecutor = FakeExecutor(clock)
        val bgExecutor = FakeExecutor(clock)
        val created = EosQsThemeRepository(
            context = context,
            mainExecutor = mainExecutor,
            backgroundExecutor = bgExecutor,
            systemSettings = FakeSettings(),
            secureSettings = FakeSettings(),
            userTracker = FakeUserTracker(userContext = context),
            userFileManager = FakeUserFileManager(),
        )
        created.start()
        bgExecutor.runAllReady()
        mainExecutor.runAllReady()
        repo = created
        return created to bgExecutor
    }

    @Test
    fun customizerSheet_switchesTabs_updatesPresetSpanFillSliderAndSavedLooks() {
        val (themeRepo, bgExecutor) = createStartedRepo()
        val resized = mutableListOf<Pair<TileSpec, Boolean>>()
        val wifiSpec = TileSpec.create("wifi")

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalEosQsThemeRepository provides themeRepo) {
                    EosQsCustomizerSheet(
                        selectedTileSpec = wifiSpec,
                        onResizeTile = { spec, toIcon -> resized.add(spec to toIcon) },
                        onClose = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Bento").performClick()
        bgExecutor.runAllReady()
        assertThat(themeRepo.themeSpec.value.preset).isEqualTo(EosQsPreset.BENTO)

        composeRule.onNodeWithText("Save current look").performScrollTo().performClick()
        bgExecutor.runAllReady()
        assertThat(themeRepo.savedThemes.value).hasSize(1)
        assertThat(themeRepo.savedThemes.value[0].name).isEqualTo("Bento #1")

        composeRule.onNodeWithText("Grid").performClick()
        composeRule.onNodeWithText("2x2").performScrollTo().performClick()
        bgExecutor.runAllReady()
        assertThat(themeRepo.themeSpec.value.spanFor("wifi")).isEqualTo(TileSpan(2, 2))
        assertThat(resized).containsExactly(wifiSpec to false)

        composeRule.onNodeWithText("Tiles").performClick()
        composeRule.onNodeWithText("Outline").performScrollTo().performClick()
        bgExecutor.runAllReady()
        assertThat(themeRepo.themeSpec.value.fillStyle).isEqualTo(QsFillStyle.OUTLINE)

        composeRule.onNodeWithText("Sliders").performClick()
        composeRule.onNodeWithText("Bottom").performScrollTo().performClick()
        bgExecutor.runAllReady()
        assertThat(themeRepo.themeSpec.value.brightnessSliderAtTop).isFalse()
    }

    @Test
    fun customizerSheet_pasteOversizedClipboard_rejectsSafelyWithoutCrashing() {
        val (themeRepo, bgExecutor) = createStartedRepo()
        val initialSpec = themeRepo.themeSpec.value
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("oversized", "eosqs1:" + "A".repeat(20_000)))

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalEosQsThemeRepository provides themeRepo) {
                    EosQsCustomizerSheet(
                        selectedTileSpec = null,
                        onResizeTile = { _, _ -> },
                        onClose = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Paste code").performClick()
        bgExecutor.runAllReady()
        composeRule.onNodeWithText("Invalid look code").assertExists()
        assertThat(themeRepo.themeSpec.value).isEqualTo(initialSpec)
    }

    @Test
    fun verticalSpannedGrid_packs2x2TileBeside1x1TilesWithoutHoles() {
        composeRule.setContent {
            VerticalSpannedGrid(
                columns = 4,
                columnSpacing = 0.dp,
                rowSpacing = 0.dp,
                spans = listOf(2, 1, 1, 1, 1),
                rowSpans = listOf(2, 1, 1, 1, 1),
                modifier = Modifier.width(240.dp).testTag("spanned_grid"),
            ) { spanIndex, _, _, _ ->
                val h = if (spanIndex == 0) 100.dp else 50.dp
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(h)
                        .testTag("tile_$spanIndex")
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tile_0")
            .assertLeftPositionInRootIsEqualTo(0.dp)
            .assertTopPositionInRootIsEqualTo(0.dp)
        composeRule.onNodeWithTag("tile_1")
            .assertLeftPositionInRootIsEqualTo(120.dp)
            .assertTopPositionInRootIsEqualTo(0.dp)
        composeRule.onNodeWithTag("tile_3")
            .assertLeftPositionInRootIsEqualTo(120.dp)
            .assertTopPositionInRootIsEqualTo(50.dp)
        composeRule.onNodeWithTag("tile_4")
            .assertLeftPositionInRootIsEqualTo(180.dp)
            .assertTopPositionInRootIsEqualTo(50.dp)

        val gridBounds = composeRule.onNodeWithTag("spanned_grid").getUnclippedBoundsInRoot()
        assertThat(gridBounds.bottom - gridBounds.top).isEqualTo(100.dp)
    }

    @Test
    fun gridTab_autoColumnChipClearsOverride_andCustomizePillMeets48dpTarget() {
        val (themeRepo, bgExecutor) = createStartedRepo()
        themeRepo.updateSpecNow { it.copy(columnsOverride = 5) }
        bgExecutor.runAllReady()

        composeRule.setContent {
            PlatformTheme {
                CompositionLocalProvider(LocalEosQsThemeRepository provides themeRepo) {
                    com.android.systemui.qs.panels.ui.compose.infinitegrid.CustomizePillButton(
                        expanded = false,
                        onClick = {},
                    )
                    EosQsCustomizerSheet(
                        selectedTileSpec = null,
                        onResizeTile = { _, _ -> },
                        onClose = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("eos_qs_customize_pill")
            .assertHeightIsAtLeast(48.dp)

        composeRule.onNodeWithText("Grid").performClick()
        composeRule.onNodeWithText("Auto").performScrollTo().performClick()
        bgExecutor.runAllReady()
        assertThat(themeRepo.themeSpec.value.columnsOverride).isNull()
    }


    @Test
    fun talkBackSemantics_tabsSlidersPillExpandedStateAndCloudyShapeAreExposed() {
        val (themeRepo, bgExecutor) = createStartedRepo()
        composeRule.setContent {
            PlatformTheme {
                CompositionLocalProvider(LocalEosQsThemeRepository provides themeRepo) {
                    com.android.systemui.qs.panels.ui.compose.infinitegrid.CustomizePillButton(
                        expanded = true,
                        onClick = {},
                    )
                    EosQsCustomizerSheet(
                        selectedTileSpec = null,
                        gridColumns = 4,
                        onResizeTile = { _, _ -> },
                        onClose = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("eos_qs_customize_pill").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded")
        )
        composeRule.onNode(
            SemanticsMatcher("is selectableGroup") {
                it.config.getOrNull(SemanticsProperties.SelectableGroup) != null
            }
        ).assertExists()

        composeRule.onNodeWithText("Preset").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        )

        composeRule.onNodeWithText("Grid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Tile height").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "72 dp")
        )

        composeRule.onNodeWithText("Tiles").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Active corner radius").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "33%")
        )
        composeRule.onNodeWithContentDescription("Inactive corner radius").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "50%")
        )
        composeRule.onNodeWithText("Labels").performScrollTo()
        composeRule.onNodeWithText("Cloudy").performScrollTo().performClick()
        composeRule.waitForIdle()
        bgExecutor.runAllReady()
        assertThat(themeRepo.themeSpec.value.iconShapeKey).isEqualTo("cloudy")
    }
}
