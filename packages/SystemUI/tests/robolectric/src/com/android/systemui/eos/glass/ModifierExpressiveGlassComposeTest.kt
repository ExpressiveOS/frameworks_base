/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosCompatShadowNativeSystemFonts
import com.android.systemui.eos.EosCompatShadowWindowManagerGlobal
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.eosComposeActivityThemeRule
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.GlassShaderRenderer
import com.android.systemui.eos.glass.ui.GlassShapeClipCache
import com.android.systemui.eos.glass.ui.LocalExpressiveGlassRepository
import com.android.systemui.eos.glass.ui.LocalGlassLightTiltTracker
import com.android.systemui.eos.glass.ui.MAX_COMPOSE_RIM_DP
import com.android.systemui.eos.glass.ui.drawComposeGlassBackdrop
import com.android.systemui.eos.glass.ui.expressiveGlass
import com.android.systemui.eos.glass.ui.resolveShapeRadiiAndClipPath
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserFileManager
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    shadows = [
        EosCompatShadowWindowManagerGlobal::class,
        EosCompatShadowNativeSystemFonts::class,
    ]
)
@RunWith(AndroidJUnit4::class)
class ModifierExpressiveGlassComposeTest : SysuiTestCase() {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val composeRule = createComposeRule(effectContext = testDispatcher)

    @Rule
    @JvmField
    val testChain: RuleChain = RuleChain
        .outerRule(EosSameThreadWatchdogRule())
        .around(eosComposeActivityThemeRule())
        .around(composeRule)

    @Test
    fun expressiveGlassModifier_solidPreservesModifier_andTiltPlusTouchDoNotRecompose() {
        val scope = TestScope(testDispatcher)
        val clock = FakeSystemClock()
        val executor = FakeExecutor(clock)
        val sysSettings = FakeSettings()
        val secSettings = FakeSettings()
        val globSettings = FakeGlobalSettings(testDispatcher)
        val wm = mock<WindowManager>()
        whenever(wm.isCrossWindowBlurEnabled).thenReturn(true)
        val battery = mock<BatteryController>()
        whenever(battery.isPowerSave).thenReturn(false)

        val userTracker = FakeUserTracker()
        val repo = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = executor,
            systemSettings = sysSettings,
            secureSettings = secSettings,
            globalSettings = globSettings,
            windowManager = wm,
            configurationController = FakeConfigurationController(),
            userTracker = userTracker,
            batteryController = battery,
        )
        val qsRepo = EosQsThemeRepository(
            context = mContext,
            mainExecutor = executor,
            backgroundExecutor = executor,
            systemSettings = sysSettings,
            secureSettings = secSettings,
            userTracker = userTracker,
            userFileManager = FakeUserFileManager(),
        )
        val sensorManager = mock<SensorManager>()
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
        val wakefulness = mock<WakefulnessLifecycle>()
        whenever(wakefulness.wakefulness).thenReturn(WakefulnessLifecycle.WAKEFULNESS_AWAKE)

        val tracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = scope,
            mainExecutor = executor,
            bgHandler = Handler(Looper.getMainLooper()),
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            wakefulnessLifecycle = wakefulness,
            glassRepository = repo,
            qsThemeRepository = qsRepo,
            systemClock = clock,
        )
        repo.start()
        tracker.start()
        executor.runAllReady()

        var solidComposedCount = 0
        var solidModifierSame = false
        var liquidComposedCount = 0

        try {
            composeRule.setContent {
                CompositionLocalProvider(
                    LocalExpressiveGlassRepository provides repo,
                    LocalGlassLightTiltTracker provides tracker,
                ) {
                    val baseMod = Modifier.size(120.dp)
                    val resolvedSolid = baseMod.expressiveGlass(
                        surface = GlassSurface.QS_TILES,
                        shape = RoundedCornerShape(24.dp),
                        isLightTheme = false,
                    )
                    if (!repo.spec.value.isEffectiveActive) {
                        solidModifierSame = (resolvedSolid === baseMod)
                        solidComposedCount++
                    } else {
                        liquidComposedCount++
                    }
                    Box(
                        modifier = resolvedSolid.testTag("glass_box"),
                    ) {
                        Text("Tile")
                    }
                }
            }
            composeRule.waitForIdle()
            assertThat(solidComposedCount).isEqualTo(1)
            assertThat(solidModifierSame).isTrue()

            // Switch to LIQUID (1 recomposition for material transition).
            sysSettings.putIntForUser(
                Settings.System.EOS_GLASS_MATERIAL,
                2,
                UserHandle.USER_SYSTEM,
            )
            executor.runAllReady()
            composeRule.waitForIdle()
            val afterLiquid = liquidComposedCount
            assertThat(afterLiquid).isEqualTo(1)

            // Tilt emission, click, and finger drag must cause ZERO recompositions.
            tracker.setLightDirectionForTest(Offset(0.707f, -0.707f))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("glass_box").performTouchInput { click() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("glass_box").performTouchInput {
                down(Offset(20f, 20f))
                moveBy(Offset(40f, 15f))
                up()
            }
            composeRule.waitForIdle()
            assertThat(liquidComposedCount).isEqualTo(afterLiquid)
        } finally {
            tracker.stop()
            repo.stop()
        }
    }

    @Test
    fun shadeAndQsSurfaces_holdZeroIdleGravityTokensFromModifier_whileVolumePanelOwnsToken() {
        val scope = TestScope(testDispatcher)
        val clock = FakeSystemClock()
        val executor = FakeExecutor(clock)
        val sysSettings = FakeSettings()
        val secSettings = FakeSettings()
        val globSettings = FakeGlobalSettings(testDispatcher)
        val wm = mock<WindowManager>()
        whenever(wm.isCrossWindowBlurEnabled).thenReturn(true)
        val battery = mock<BatteryController>()
        whenever(battery.isPowerSave).thenReturn(false)

        val userTracker = FakeUserTracker()
        val repo = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = executor,
            systemSettings = sysSettings,
            secureSettings = secSettings,
            globalSettings = globSettings,
            windowManager = wm,
            configurationController = FakeConfigurationController(),
            userTracker = userTracker,
            batteryController = battery,
        )
        val qsRepo = EosQsThemeRepository(
            context = mContext,
            mainExecutor = executor,
            backgroundExecutor = executor,
            systemSettings = sysSettings,
            secureSettings = secSettings,
            userTracker = userTracker,
            userFileManager = FakeUserFileManager(),
        )
        val sensorManager = mock<SensorManager>()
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
        val wakefulness = mock<WakefulnessLifecycle>()
        whenever(wakefulness.wakefulness).thenReturn(WakefulnessLifecycle.WAKEFULNESS_AWAKE)

        val tracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = scope,
            mainExecutor = executor,
            bgHandler = Handler(Looper.getMainLooper()),
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            wakefulnessLifecycle = wakefulness,
            glassRepository = repo,
            qsThemeRepository = qsRepo,
            systemClock = clock,
        )
        sysSettings.putIntForUser(
            Settings.System.EOS_GLASS_MATERIAL,
            2,
            UserHandle.USER_SYSTEM,
        )
        repo.start()
        tracker.start()
        executor.runAllReady()

        var showVolumePanel by mutableStateOf(false)
        try {
            composeRule.setContent {
                CompositionLocalProvider(
                    LocalExpressiveGlassRepository provides repo,
                    LocalGlassLightTiltTracker provides tracker,
                ) {
                    Column {
                        Box(
                            modifier = Modifier
                                .size(120.dp)
                                .expressiveGlass(
                                    surface = GlassSurface.QS_TILES,
                                    shape = GenericShape { size, _ ->
                                        addOval(
                                            androidx.compose.ui.geometry.Rect(
                                                0f,
                                                0f,
                                                size.width,
                                                size.height,
                                            )
                                        )
                                    },
                                    isLightTheme = false,
                                )
                        )
                        Box(
                            modifier = Modifier
                                .size(120.dp)
                                .expressiveGlass(
                                    surface = GlassSurface.SHADE_NOTIFICATIONS,
                                    shape = RoundedCornerShape(24.dp),
                                    isLightTheme = false,
                                )
                        )
                        if (showVolumePanel) {
                            Box(
                                modifier = Modifier
                                    .size(80.dp)
                                    .expressiveGlass(
                                        surface = GlassSurface.VOLUME_PANEL,
                                        shape = RoundedCornerShape(20.dp),
                                        isLightTheme = false,
                                    )
                            )
                        }
                    }
                }
            }
            composeRule.waitForIdle()
            executor.runAllReady()

            // ShadeGlassTokenCoordinator is sole token owner for QS_TILES & SHADE_NOTIFICATIONS.
            assertThat(tracker.activeTokenCountForTest).isEqualTo(0)
            verify(sensorManager, never()).registerListener(
                any<SensorEventListener>(),
                any<Sensor>(),
                any<Int>(),
                any<Int>(),
                any<Handler>(),
            )

            // Non-shade surfaces such as VOLUME_PANEL still acquire their own token while mounted.
            showVolumePanel = true
            composeRule.waitForIdle()
            executor.runAllReady()
            assertThat(tracker.activeTokenCountForTest).isEqualTo(1)
        } finally {
            tracker.stop()
            repo.stop()
        }
    }

    @Test
    fun composeGlassBackdrop_clampsMaxComposeRimToThreeDp() {
        assertThat(MAX_COMPOSE_RIM_DP).isEqualTo(3.0f)

        val density = 2.0f
        val renderer = GlassShaderRenderer()
        val bmp = android.graphics.Bitmap.createBitmap(
            200,
            100,
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        val canvas = android.graphics.Canvas(bmp)
        drawComposeGlassBackdrop(
            canvas = canvas,
            width = 200f,
            height = 100f,
            radiusTopLeft = 40f,
            radiusTopRight = 40f,
            radiusBottomRight = 40f,
            radiusBottomLeft = 40f,
            surface = GlassSurface.QS_TILES,
            spec = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, rimWidthDp = 6),
            density = density,
            lightDir = Offset(-0.44f, -0.89f),
            touchX = 100f,
            touchY = 50f,
            touchAlpha = 0f,
            isLightTheme = false,
            applyBackdropTint = false,
            renderer = renderer,
            backdropTintPaint = android.graphics.Paint(),
            backdropRectF = android.graphics.RectF(),
        )
        assertThat(renderer.lastRimWidthPx).isWithin(1e-3f).of(3.0f * density)
        bmp.recycle()
    }

    @Test
    fun resolveShapeRadiiAndClipPath_handlesCornerBasedRoundedAndGenericWithoutZeroCornerBleed() {
        val density = androidx.compose.ui.unit.Density(2f)
        val size = androidx.compose.ui.geometry.Size(160f, 80f)
        val radii = FloatArray(4)
        val scratch = androidx.compose.ui.graphics.Path()

        // 1. CornerBasedShape (Ltr & Rtl)
        val asymCorner = RoundedCornerShape(
            topStart = 10.dp,
            topEnd = 6.dp,
            bottomEnd = 14.dp,
            bottomStart = 4.dp,
        )
        val cornerClipLtr = resolveShapeRadiiAndClipPath(
            shape = asymCorner,
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 0f,
            outRadii = radii,
            scratchComposePath = scratch,
        )
        assertThat(cornerClipLtr).isNotNull()
        assertThat(cornerClipLtr!!.isEmpty).isFalse()
        assertThat(radii.toList()).containsExactly(20f, 12f, 28f, 8f).inOrder()

        resolveShapeRadiiAndClipPath(
            shape = asymCorner,
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Rtl,
            density = density,
            cornerRadiusFallbackPx = 0f,
            outRadii = radii,
            scratchComposePath = scratch,
        )
        assertThat(radii.toList()).containsExactly(12f, 20f, 8f, 28f).inOrder()

        // 2. Custom Shape returning Outline.Rounded
        val customRounded = object : androidx.compose.ui.graphics.Shape {
            override fun createOutline(
                size: androidx.compose.ui.geometry.Size,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                density: androidx.compose.ui.unit.Density,
            ): androidx.compose.ui.graphics.Outline =
                androidx.compose.ui.graphics.Outline.Rounded(
                    androidx.compose.ui.geometry.RoundRect(
                        left = 0f,
                        top = 0f,
                        right = size.width,
                        bottom = size.height,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(32f, 32f),
                    )
                )
        }
        val roundedClip = resolveShapeRadiiAndClipPath(
            shape = customRounded,
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 0f,
            outRadii = radii,
            scratchComposePath = scratch,
        )
        assertThat(roundedClip).isNotNull()
        assertThat(roundedClip!!.isEmpty).isFalse()
        assertThat(radii.toList()).containsExactly(32f, 32f, 32f, 32f).inOrder()

        // 3. Outline.Generic with 0f fallback auto-infers half minor dimension (40f) + clip path
        val ovalGeneric = GenericShape { s, _ ->
            addOval(androidx.compose.ui.geometry.Rect(0f, 0f, s.width, s.height))
        }
        val genericAutoClip = resolveShapeRadiiAndClipPath(
            shape = ovalGeneric,
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 0f,
            outRadii = radii,
            scratchComposePath = scratch,
        )
        assertThat(genericAutoClip).isNotNull()
        assertThat(genericAutoClip!!.isEmpty).isFalse()
        assertThat(radii.toList()).containsExactly(40f, 40f, 40f, 40f).inOrder()

        // 4. Outline.Generic with explicit fallback uses fallback radius + clip path
        val genericExplicitClip = resolveShapeRadiiAndClipPath(
            shape = ovalGeneric,
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 26f,
            outRadii = radii,
            scratchComposePath = scratch,
        )
        assertThat(genericExplicitClip).isNotNull()
        assertThat(radii.toList()).containsExactly(26f, 26f, 26f, 26f).inOrder()
    }

    @Test
    fun cutCornerShape_routesThroughOutlineGenericClipPathInsteadOfRoundedRect() {
        val density = androidx.compose.ui.unit.Density(2f)
        val size = androidx.compose.ui.geometry.Size(120f, 120f)
        val radii = FloatArray(4)
        val scratch = androidx.compose.ui.graphics.Path()
        val cutClip = resolveShapeRadiiAndClipPath(
            shape = CutCornerShape(20.dp),
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 0f,
            outRadii = radii,
            scratchComposePath = scratch,
        )
        assertThat(cutClip).isNotNull()
        // CutCornerShape with 0f fallback uses tight bevel radius min(2dp, 0.1 * minor) = 4px,
        // not an inscribed pill (60px).
        assertThat(radii[0]).isWithin(1e-3f).of(4f)

        val bmp = android.graphics.Bitmap.createBitmap(
            120,
            120,
            android.graphics.Bitmap.Config.ARGB_8888,
        )
        val canvas = android.graphics.Canvas(bmp)
        canvas.save()
        canvas.clipPath(cutClip!!)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.restore()

        // CutCornerShape(40px) bevel diagonal is x + y = 40; (14, 14) has x + y = 28 < 40 (outside),
        // whereas RoundedCornerShape(40px) includes (14, 14) since dist((14,14),(40,40)) = 36.8 < 40.
        assertThat(android.graphics.Color.alpha(bmp.getPixel(14, 14))).isEqualTo(0)
        assertThat(android.graphics.Color.alpha(bmp.getPixel(60, 60))).isEqualTo(255)
        bmp.recycle()

        // Verify steady-state GlassShapeClipCache hits without calling createOutline again.
        val cache = GlassShapeClipCache()
        var outlineCalls = 0
        val countingGeneric = object : androidx.compose.ui.graphics.Shape {
            override fun createOutline(
                size: androidx.compose.ui.geometry.Size,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                density: androidx.compose.ui.unit.Density,
            ): androidx.compose.ui.graphics.Outline {
                outlineCalls++
                return CutCornerShape(20.dp).createOutline(size, layoutDirection, density)
            }
        }
        val firstPath = cache.resolve(
            shape = countingGeneric,
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 0f,
        )
        val secondPath = cache.resolve(
            shape = countingGeneric,
            size = size,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 0f,
        )
        assertThat(firstPath).isSameInstanceAs(secondPath)
        assertThat(outlineCalls).isEqualTo(1)
        assertThat(cache.resolveCountForTest).isEqualTo(1)

        // Changing size invalidates the cache once, then steady-state hits again.
        cache.resolve(
            shape = countingGeneric,
            size = androidx.compose.ui.geometry.Size(140f, 120f),
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            density = density,
            cornerRadiusFallbackPx = 0f,
        )
        assertThat(outlineCalls).isEqualTo(2)
        assertThat(cache.resolveCountForTest).isEqualTo(2)

        // Compose Modifier.expressiveGlass integration with CutCornerShape + steady-state redraws.
        var createOutlineDuringComposeDraws = 0
        val composeCountingCutShape = object : androidx.compose.ui.graphics.Shape {
            override fun createOutline(
                size: androidx.compose.ui.geometry.Size,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                density: androidx.compose.ui.unit.Density,
            ): androidx.compose.ui.graphics.Outline {
                createOutlineDuringComposeDraws++
                return CutCornerShape(16.dp).createOutline(size, layoutDirection, density)
            }
        }
        var activeSpec by mutableStateOf(ExpressiveGlassSpec(material = GlassMaterial.LIQUID))
        composeRule.setContent {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .expressiveGlass(
                        surface = GlassSurface.DIALOGS,
                        shape = composeCountingCutShape,
                        isLightTheme = false,
                        specOverride = activeSpec,
                    )
                    .testTag("cut_glass_box")
            )
        }
        composeRule.waitForIdle()
        assertThat(createOutlineDuringComposeDraws).isEqualTo(1)

        // Press/release redraws with unchanged size/shape hit the remembered GlassShapeClipCache.
        composeRule.onNodeWithTag("cut_glass_box").performTouchInput { click() }
        composeRule.waitForIdle()
        assertThat(createOutlineDuringComposeDraws).isEqualTo(1)
    }

    @Test
    fun cornerRadiusFallbackProvider_readsStrictlyInDrawPhase_withZeroSolidOrMorphRecompositions() {
        val animatedFallbackPx = androidx.compose.runtime.mutableFloatStateOf(16f)
        var solidCompositions = 0
        var liquidCompositions = 0
        var providerCallsInSolid = 0
        var providerCallsInLiquid = 0
        var currentSpec by mutableStateOf(ExpressiveGlassSpec(material = GlassMaterial.SOLID))

        val genericOval = GenericShape { s, _ ->
            addOval(androidx.compose.ui.geometry.Rect(0f, 0f, s.width, s.height))
        }

        composeRule.setContent {
            val isSolid = !currentSpec.isEffectiveActive
            if (isSolid) {
                solidCompositions++
            } else {
                liquidCompositions++
            }
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .expressiveGlass(
                        surface = GlassSurface.QS_TILES,
                        shape = genericOval,
                        isLightTheme = false,
                        specOverride = currentSpec,
                        cornerRadiusFallbackProvider = {
                            if (isSolid) providerCallsInSolid++ else providerCallsInLiquid++
                            animatedFallbackPx.floatValue
                        },
                    )
            )
        }
        composeRule.waitForIdle()
        assertThat(solidCompositions).isEqualTo(1)
        assertThat(providerCallsInSolid).isEqualTo(0)

        // Animating fallback state in SOLID mode causes ZERO recompositions and ZERO provider reads.
        animatedFallbackPx.floatValue = 28f
        composeRule.waitForIdle()
        assertThat(solidCompositions).isEqualTo(1)
        assertThat(providerCallsInSolid).isEqualTo(0)

        // Switching to LIQUID reads cornerRadiusFallbackProvider in Draw phase, so animating the
        // fallback state across frames causes ZERO recompositions while redrawing with the new radius.
        currentSpec = ExpressiveGlassSpec(material = GlassMaterial.LIQUID)
        composeRule.waitForIdle()
        assertThat(liquidCompositions).isEqualTo(1)
        val drawsAfterLiquid = providerCallsInLiquid
        assertThat(drawsAfterLiquid).isAtLeast(1)

        animatedFallbackPx.floatValue = 36f
        composeRule.waitForIdle()
        assertThat(liquidCompositions).isEqualTo(1)
        assertThat(providerCallsInLiquid).isGreaterThan(drawsAfterLiquid)
    }
}
