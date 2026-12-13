/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.util.DisplayMetrics
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.grid.ui.compose.VerticalSpannedGrid
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.shared.model.TileSpan
import com.android.systemui.qs.panels.ui.compose.LocalEosQsThemeRepository
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EosQsCustomizerSheet
import com.android.systemui.qs.pipeline.shared.TileSpec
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
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLegacyBitmap
import org.robolectric.shadows.ShadowWindowManagerGlobal
import org.robolectric.util.ReflectionHelpers

@SmallTest
@Config(
    shadows = [
        EosQsCustomizerSheetComposeTest.CompatShadowWindowManagerGlobal::class,
        EosQsCustomizerSheetComposeTest.CompatShadowBitmap::class,
    ]
)
@RunWith(AndroidJUnit4::class)
class EosQsCustomizerSheetComposeTest : SysuiTestCase() {

    @Implements(Bitmap::class)
    class CompatShadowBitmap : ShadowLegacyBitmap() {
        companion object {
            @JvmStatic
            @Implementation(minSdk = Build.VERSION_CODES.O)
            fun createBitmap(
                display: DisplayMetrics?,
                width: Int,
                height: Int,
                config: Bitmap.Config,
                hasAlpha: Boolean,
                colorSpace: ColorSpace,
            ): Bitmap = Bitmap.createBitmap(display, width, height, config, hasAlpha)
        }
    }

    @Implements(
        className = "android.view.WindowManagerGlobal",
        isInAndroidSdk = false,
    )
    class CompatShadowWindowManagerGlobal : ShadowWindowManagerGlobal() {
        override fun createWindowSessionDelegate(): WindowSessionDelegate =
            object : WindowSessionDelegate() {
                override fun addToDisplay(args: Array<Any>): Any {
                    val relayoutCls = Class.forName("android.view.WindowRelayoutResult")
                    val relayout = ReflectionHelpers.callConstructor(relayoutCls)
                    val expandedArgs = arrayOf(*args, relayout)
                    super.addToDisplay(expandedArgs)
                    val resCls = Class.forName("android.view.AddWindowResult")
                    val addResult = ReflectionHelpers.callConstructor(resCls)
                    ReflectionHelpers.setField(addResult, "relayoutResult", relayout)
                    ReflectionHelpers.setField(addResult, "returnCode", 0)
                    ReflectionHelpers.setField(addResult, "appVisible", true)
                    ReflectionHelpers.setField(addResult, "inTouchMode", inTouchMode)
                    return addResult
                }
            }
    }

    private val testDispatcher = UnconfinedTestDispatcher()
    private val composeRule = createComposeRule(effectContext = testDispatcher)
    private var repo: EosQsThemeRepository? = null

    @Rule
    @JvmField
    val testChain: RuleChain = RuleChain
        .outerRule(EosSameThreadWatchdogRule())
        .around(
            TestRule { base, _ ->
                object : Statement() {
                    override fun evaluate() {
                        val app = ApplicationProvider.getApplicationContext<Application>()
                        val cn = ComponentName(app, ComponentActivity::class.java)
                        val info = app.packageManager.getActivityInfo(cn, 0).apply {
                            theme = android.R.style.Theme_DeviceDefault_NoActionBar
                        }
                        shadowOf(app.packageManager).addOrUpdateActivity(info)
                        base.evaluate()
                    }
                }
            }
        )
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
            userTracker = FakeUserTracker(),
        )
        created.start()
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

        composeRule.onNodeWithText("Save look").performScrollTo().performClick()
        bgExecutor.runAllReady()
        assertThat(themeRepo.savedThemes.value).hasSize(1)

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
}
