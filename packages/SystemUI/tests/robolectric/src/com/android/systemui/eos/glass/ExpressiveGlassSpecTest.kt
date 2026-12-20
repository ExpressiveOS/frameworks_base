/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.eos.glass.ui.GlassShaderRenderer
import com.android.systemui.eos.glass.ui.MAX_COMPOSE_RIM_DP
import com.android.systemui.eos.glass.ui.drawComposeGlassBackdrop
import com.android.systemui.eos.glass.ui.resolveComposeGlassBackTintAlpha
import com.android.systemui.eos.glass.ui.resolveQsTileGlassColor
import com.google.common.truth.Truth.assertThat
import kotlin.math.hypot
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@SmallTest
@RunWith(AndroidJUnit4::class)
class ExpressiveGlassSpecTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    @Test
    fun solidMaterialOrBatterySaverOrPureBlackOrDisabledBlurs_deactivatesAllSurfaces() {
        val solid = ExpressiveGlassSpec(material = GlassMaterial.SOLID)
        assertThat(solid.isEffectiveActive).isFalse()
        assertThat(solid.scaledBlurRadiusPx(24)).isEqualTo(0)
        for (surface in GlassSurface.entries) {
            assertThat(solid.isSurfaceActive(surface)).isFalse()
        }

        val active = ExpressiveGlassSpec(material = GlassMaterial.LIQUID)
        assertThat(active.isEffectiveActive).isTrue()
        assertThat(active.scaledBlurRadiusPx(24)).isEqualTo(33)
        assertThat(active.copy(blurStrength = 50).scaledBlurRadiusPx(24)).isEqualTo(24)
        for (surface in GlassSurface.entries) {
            assertThat(active.isSurfaceActive(surface)).isTrue()
        }

        val batterySaver = active.copy(batterySaverActive = true)
        assertThat(batterySaver.isEffectiveActive).isFalse()
        assertThat(batterySaver.scaledBlurRadiusPx(24)).isEqualTo(0)
        for (surface in GlassSurface.entries) {
            assertThat(batterySaver.isSurfaceActive(surface)).isFalse()
        }

        val pureBlack = active.copy(pureBlackDarkActive = true)
        assertThat(pureBlack.isEffectiveActive).isFalse()
        for (surface in GlassSurface.entries) {
            assertThat(pureBlack.isSurfaceActive(surface)).isFalse()
        }

        val noBlurs = active.copy(windowBlurAllowed = false)
        assertThat(noBlurs.isEffectiveActive).isFalse()
        for (surface in GlassSurface.entries) {
            assertThat(noBlurs.isSurfaceActive(surface)).isFalse()
        }

        val highContrast = active.copy(highContrastActive = true)
        assertThat(highContrast.isEffectiveActive).isFalse()
        for (surface in GlassSurface.entries) {
            assertThat(highContrast.isSurfaceActive(surface)).isFalse()
        }
    }

    @Test
    fun computeBlurScale_isMonotonicPositiveAndClamped() {
        assertThat(ExpressiveGlassSpec.computeBlurScale(-50)).isWithin(1e-4f).of(0.15f)
        assertThat(ExpressiveGlassSpec.computeBlurScale(0)).isWithin(1e-4f).of(0.15f)
        assertThat(ExpressiveGlassSpec.computeBlurScale(50)).isWithin(1e-4f).of(1.0f)
        assertThat(ExpressiveGlassSpec.computeBlurScale(100)).isWithin(1e-4f).of(2.5f)
        assertThat(ExpressiveGlassSpec.computeBlurScale(250)).isWithin(1e-4f).of(2.5f)

        var prev = 0f
        for (pct in 0..100) {
            val scale = ExpressiveGlassSpec.computeBlurScale(pct)
            assertThat(scale.isFinite()).isTrue()
            assertThat(scale).isGreaterThan(0f)
            assertThat(scale).isGreaterThan(prev)
            prev = scale
        }

        val maxBlur = ExpressiveGlassSpec(material = GlassMaterial.FROSTED, blurStrength = 100)
        assertThat(maxBlur.scaledBlurRadiusPx(100)).isEqualTo(160)
        assertThat(maxBlur.scaledBlurRadiusPx(0)).isEqualTo(0)
    }

    @Test
    fun parseSurfaces_handlesNullEmptyUnknownsAndSubsets() {
        assertThat(ExpressiveGlassSpec.parseSurfaces(null))
            .containsExactlyElementsIn(GlassSurface.entries)
        assertThat(ExpressiveGlassSpec.parseSurfaces("")).isEmpty()
        assertThat(ExpressiveGlassSpec.parseSurfaces("   ")).isEmpty()
        assertThat(ExpressiveGlassSpec.parseSurfaces("unknown,invalid")).isEmpty()

        val subset = ExpressiveGlassSpec.parseSurfaces(
            " qs_tiles , UNKNOWN , pie , QS_TILES , dialogs "
        )
        assertThat(subset).containsExactly(
            GlassSurface.QS_TILES,
            GlassSurface.PIE,
            GlassSurface.DIALOGS,
        )
    }

    @Test
    fun shaderUniformClamping_handlesZeroBoundsAndOversizedCornerRadiiSafely() {
        val zeroBounds = ExpressiveGlassShader.clampUniforms(
            width = 0f,
            height = 0f,
            radiusTopLeft = 40f,
            radiusTopRight = 40f,
            radiusBottomRight = 40f,
            radiusBottomLeft = 40f,
            rimWidthPx = 30f,
            lightDirX = 0f,
            lightDirY = 0f,
        )
        assertThat(zeroBounds.isDegenerate).isTrue()
        assertThat(zeroBounds.radiusTopLeft).isEqualTo(0f)
        assertThat(zeroBounds.lightDirX.isFinite()).isTrue()
        assertThat(zeroBounds.lightDirY.isFinite()).isTrue()
        assertThat(hypot(zeroBounds.lightDirX, zeroBounds.lightDirY)).isWithin(1e-4f).of(1f)

        val oversized = ExpressiveGlassShader.clampUniforms(
            width = 100f,
            height = 60f,
            radiusTopLeft = 999f,
            radiusTopRight = -5f,
            radiusBottomRight = 45f,
            radiusBottomLeft = Float.NaN,
            rimWidthPx = 120f,
            lightDirX = Float.NaN,
            lightDirY = 2f,
        )
        assertThat(oversized.isDegenerate).isFalse()
        assertThat(oversized.radiusTopLeft).isWithin(1e-4f).of(30f)
        assertThat(oversized.radiusTopRight).isEqualTo(0f)
        assertThat(oversized.radiusBottomRight).isWithin(1e-4f).of(30f)
        assertThat(oversized.radiusBottomLeft).isEqualTo(0f)
        assertThat(oversized.rimWidthPx).isWithin(1e-4f).of(27f)
        assertThat(hypot(oversized.lightDirX, oversized.lightDirY)).isWithin(1e-4f).of(1f)
    }

    @Test
    fun wcagContrastSafeFill_preservesReadableContrastOverBlackAndWhiteBackdrops() {
        val bases = listOf(0xFF1F2430.toInt(), 0xFFF4F7FC.toInt())
        for (base in bases) {
            for (pct in listOf(0, 22, 50, 100)) {
                val (fill, ink) = ExpressiveGlassSpec.resolveContrastSafeFill(
                    baseTintRgb = base,
                    preferredLightInk = Color.WHITE,
                    preferredDarkInk = 0xFF1A1C1E.toInt(),
                    tintPercent = pct,
                    minRatio = 4.5,
                )
                val overBlack = ColorUtils.compositeColors(fill, Color.BLACK)
                val overWhite = ColorUtils.compositeColors(fill, Color.WHITE)
                val worst = minOf(
                    ColorUtils.calculateContrast(ink, overBlack),
                    ColorUtils.calculateContrast(ink, overWhite),
                )
                assertThat(worst).isAtLeast(4.5)
            }
        }
    }

    @Test
    fun wcagContrastSafeFillForFixedInk_stepsAlphaForDialogFixedThemeInk() {
        val lightFill = ExpressiveGlassSpec.resolveContrastSafeFillForFixedInk(
            baseTintRgb = 0xFFF4F7FC.toInt(),
            fixedInk = 0xFF1A1C1E.toInt(),
            tintPercent = 0,
            minRatio = 4.5,
        )
        val darkFill = ExpressiveGlassSpec.resolveContrastSafeFillForFixedInk(
            baseTintRgb = 0xFF1D2230.toInt(),
            fixedInk = Color.WHITE,
            tintPercent = 0,
            minRatio = 4.5,
        )
        val lightWorst = minOf(
            ColorUtils.calculateContrast(
                0xFF1A1C1E.toInt(),
                ColorUtils.compositeColors(lightFill, Color.BLACK),
            ),
            ColorUtils.calculateContrast(
                0xFF1A1C1E.toInt(),
                ColorUtils.compositeColors(lightFill, Color.WHITE),
            ),
        )
        val darkWorst = minOf(
            ColorUtils.calculateContrast(
                Color.WHITE,
                ColorUtils.compositeColors(darkFill, Color.BLACK),
            ),
            ColorUtils.calculateContrast(
                Color.WHITE,
                ColorUtils.compositeColors(darkFill, Color.WHITE),
            ),
        )
        assertThat(lightWorst).isAtLeast(4.5)
        assertThat(darkWorst).isAtLeast(4.5)

        ExpressiveGlassShader.warmUp()
        val sharedShader = ExpressiveGlassShader.obtainSharedShader()
        assertThat(sharedShader).isNotNull()
        assertThat(ExpressiveGlassShader.obtainSharedShader()).isSameInstanceAs(sharedShader)

        val renderer = GlassShaderRenderer()
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        renderer.draw(
            canvas = canvas,
            width = 64f,
            height = 64f,
            radiusTopLeft = 12f,
            radiusTopRight = 12f,
            radiusBottomRight = 12f,
            radiusBottomLeft = 12f,
            spec = ExpressiveGlassSpec(material = GlassMaterial.LIQUID),
            density = 2f,
            lightDirX = -0.44f,
            lightDirY = -0.89f,
            touchX = 32f,
            touchY = 32f,
            touchAlpha = 0f,
            isLightTheme = false,
            tintOverlayAlphaOverride = 0f,
        )
        val sc = shadowOf(canvas)
        assertThat(sc.roundRectPaintHistoryCount).isEqualTo(1)
        val rimEvent = sc.getLastDrawnRoundRect()
        assertThat(rimEvent.paint.style).isEqualTo(Paint.Style.STROKE)
        assertThat(Color.alpha(rimEvent.paint.color)).isGreaterThan(0)
        assertThat(rimEvent.left).isWithin(1e-3f).of(rimEvent.paint.strokeWidth * 0.5f)
        assertThat(rimEvent.right).isWithin(1e-3f).of(64f - rimEvent.paint.strokeWidth * 0.5f)
        bmp.recycle()
    }

    private data class TilePaletteCase(
        val bg: ComposeColor,
        val label: ComposeColor,
        val secondaryLabel: ComposeColor,
        val icon: ComposeColor,
        val includeIcon: Boolean = true,
    )

    private fun worstContrast(fillArgb: Int, inkArgb: Int): Double {
        val overBlack = ColorUtils.compositeColors(fillArgb, Color.BLACK)
        val overWhite = ColorUtils.compositeColors(fillArgb, Color.WHITE)
        return minOf(
            ColorUtils.calculateContrast(inkArgb, overBlack),
            ColorUtils.calculateContrast(inkArgb, overWhite),
        )
    }

    @Test
    fun resolveQsTileGlassColor_preservesSolidAndTransparent_andGuaranteesWcagAA() {
        val solid = ExpressiveGlassSpec(material = GlassMaterial.SOLID)
        val frosted = ExpressiveGlassSpec(material = GlassMaterial.FROSTED, tint = 22)
        val liquid = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, tint = 0)
        val liquidHighTint = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, tint = 100)

        val cases = listOf(
            // Light active (#0B57D0 / white) & inactive (#DDE3EA / #1A1C1E / secondary #444746)
            TilePaletteCase(
                bg = ComposeColor(0xFF0B57D0),
                label = ComposeColor(0xFFFFFFFF),
                secondaryLabel = ComposeColor(0xFFE3ECFA),
                icon = ComposeColor(0xFFFFFFFF),
            ),
            TilePaletteCase(
                bg = ComposeColor(0xFFDDE3EA),
                label = ComposeColor(0xFF1A1C1E),
                secondaryLabel = ComposeColor(0xFF444746),
                icon = ComposeColor(0xFF1A1C1E),
            ),
            // Light active dual-target (icon sits on primary pill; labels sit on surfaceEffect1)
            TilePaletteCase(
                bg = ComposeColor(0xFFDDE3EA),
                label = ComposeColor(0xFF1A1C1E),
                secondaryLabel = ComposeColor(0xFF444746),
                icon = ComposeColor(0xFFFFFFFF),
                includeIcon = false,
            ),
            // Dark active (#A8C7FA / #062E6F) & inactive (#2B2D31 / #E3E3E3 / #C4C7C5)
            TilePaletteCase(
                bg = ComposeColor(0xFFA8C7FA),
                label = ComposeColor(0xFF062E6F),
                secondaryLabel = ComposeColor(0xFF0842A0),
                icon = ComposeColor(0xFF062E6F),
            ),
            TilePaletteCase(
                bg = ComposeColor(0xFF2B2D31),
                label = ComposeColor(0xFFE3E3E3),
                secondaryLabel = ComposeColor(0xFFC4C7C5),
                icon = ComposeColor(0xFFE3E3E3),
            ),
        )

        for (case in cases) {
            val solidResolved = resolveQsTileGlassColor(
                case.bg,
                case.label,
                case.secondaryLabel,
                case.icon,
                solid,
                case.includeIcon,
            )
            assertThat(solidResolved).isEqualTo(case.bg)

            for (spec in listOf(frosted, liquid, liquidHighTint)) {
                val resolved = resolveQsTileGlassColor(
                    case.bg,
                    case.label,
                    case.secondaryLabel,
                    case.icon,
                    spec,
                    case.includeIcon,
                )
                val fillArgb = resolved.toArgb()
                assertThat(worstContrast(fillArgb, case.label.toArgb())).isAtLeast(4.5)
                assertThat(worstContrast(fillArgb, case.secondaryLabel.toArgb())).isAtLeast(4.5)
                if (case.includeIcon) {
                    assertThat(worstContrast(fillArgb, case.icon.toArgb())).isAtLeast(3.0)
                }
            }
        }

        // Direct check on ExpressiveGlassSpec.resolveContrastSafeFillForFixedInks helper.
        val multiSafe = ExpressiveGlassSpec.resolveContrastSafeFillForFixedInks(
            baseTintRgb = 0xFF2B2D31.toInt(),
            fixedInks = intArrayOf(0xFFE3E3E3.toInt(), 0xFFC4C7C5.toInt(), 0xFFE3E3E3.toInt()),
            minRatios = doubleArrayOf(4.5, 4.5, 3.0),
            tintPercent = 0,
            minAlpha = 0x8C,
        )
        assertThat(worstContrast(multiSafe, 0xFFE3E3E3.toInt())).isAtLeast(4.5)
        assertThat(worstContrast(multiSafe, 0xFFC4C7C5.toInt())).isAtLeast(4.5)
        assertThat(worstContrast(multiSafe, 0xFFE3E3E3.toInt())).isAtLeast(3.0)

        // Transparent/animating tile states remain transparent (no opaque floor).
        val transparent = ComposeColor(0xFF0B57D0).copy(alpha = 0f)
        val resolvedZero = resolveQsTileGlassColor(
            transparent,
            ComposeColor.White,
            ComposeColor.White,
            ComposeColor.White,
            liquid,
        )
        assertThat(resolvedZero).isEqualTo(transparent)
        val nearZero = ComposeColor(0xFF0B57D0).copy(alpha = 0.02f)
        val resolvedNear = resolveQsTileGlassColor(
            nearZero,
            ComposeColor.White,
            ComposeColor.White,
            ComposeColor.White,
            liquid,
        )
        assertThat(resolvedNear).isEqualTo(nearZero)

        // AGSL shader suppresses interior/shadow tint when uSuppressInteriorTint is set.
        assertThat(ExpressiveGlassShader.AGSL_SOURCE).contains("uSuppressInteriorTint")
    }

    @Test
    fun hardwareRuntimeShader_bindsAllUniforms_andDrawsWhenHardwareAccelerated() {
        val shader = RuntimeShader(ExpressiveGlassShader.AGSL_SOURCE)
        shader.setFloatUniform("uResolution", 160f, 80f)
        shader.setFloatUniform("uRadii", 24f, 24f, 24f, 24f)
        shader.setFloatUniform("uRimWidth", 4f)
        shader.setFloatUniform("uDensity", 2f)
        shader.setFloatUniform("uLightDir", -0.44f, -0.89f)
        shader.setFloatUniform("uRimLight", 1.0f)
        shader.setFloatUniform("uRefraction", 0.7f)
        shader.setFloatUniform("uDispersion", 0.5f)
        shader.setFloatUniform("uTintAlpha", 0.16f)
        shader.setFloatUniform("uTintColor", 0.96f, 0.98f, 1.0f, 1.0f)
        shader.setFloatUniform("uTouchPos", 80f, 40f)
        shader.setFloatUniform("uTouchAlpha", 0.5f)
        shader.setFloatUniform("uIsLightTheme", 1.0f)
        shader.setFloatUniform("uSuppressInteriorTint", 1.0f)

        val bmp = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
        var drewShaderRect = false
        var boundShader = false
        val hwCanvas = object : Canvas(bmp) {
            override fun isHardwareAccelerated(): Boolean = true

            override fun drawRect(
                left: Float,
                top: Float,
                right: Float,
                bottom: Float,
                paint: Paint,
            ) {
                drewShaderRect = true
                boundShader = paint.shader != null
                super.drawRect(left, top, right, bottom, paint)
            }
        }
        val renderer = GlassShaderRenderer()
        renderer.draw(
            canvas = hwCanvas,
            width = 160f,
            height = 80f,
            radiusTopLeft = 24f,
            radiusTopRight = 24f,
            radiusBottomRight = 24f,
            radiusBottomLeft = 24f,
            spec = ExpressiveGlassSpec(material = GlassMaterial.LIQUID),
            density = 2f,
            lightDirX = -0.44f,
            lightDirY = -0.89f,
            touchX = 80f,
            touchY = 40f,
            touchAlpha = 0.5f,
            isLightTheme = false,
            tintOverlayAlphaOverride = 0f,
        )
        assertThat(drewShaderRect).isTrue()
        assertThat(boundShader).isTrue()
        bmp.recycle()
    }

    @Test
    fun composeQsTileBackdrop_skipsExtraBackTintPreservesWcagAA_andClampsRimToTenDp() {
        val density = 2.0f
        val specTint22 = ExpressiveGlassSpec(
            material = GlassMaterial.LIQUID,
            rimWidthDp = 32,
            tint = 22,
        )
        val specTint100 = ExpressiveGlassSpec(
            material = GlassMaterial.LIQUID,
            rimWidthDp = 32,
            tint = 100,
        )

        // QS_TILES skips redundant back tint so fill pixels under text preserve full WCAG AA.
        for (spec in listOf(specTint22, specTint100)) {
            assertThat(resolveComposeGlassBackTintAlpha(GlassSurface.QS_TILES, spec)).isEqualTo(0f)

            val lightActiveBg = ComposeColor(0xFF0B57D0)
            val lightSecondary = ComposeColor(0xFFE3ECFA)
            val lightFill = resolveQsTileGlassColor(
                baseColor = lightActiveBg,
                labelColor = ComposeColor.White,
                secondaryLabelColor = lightSecondary,
                iconColor = ComposeColor.White,
                spec = spec,
            ).toArgb()
            val lightAlpha = resolveComposeGlassBackTintAlpha(GlassSurface.QS_TILES, spec)
            val lightOverlay = Color.argb((lightAlpha * 255f).toInt(), 245, 250, 255)
            val lightPixel = if (lightAlpha > 0f) {
                ColorUtils.compositeColors(lightOverlay, lightFill)
            } else {
                lightFill
            }
            assertThat(worstContrast(lightPixel, lightSecondary.toArgb())).isAtLeast(4.5)

            val darkActiveBg = ComposeColor(0xFFA8C7FA)
            val darkSecondary = ComposeColor(0xFF0842A0)
            val darkFill = resolveQsTileGlassColor(
                baseColor = darkActiveBg,
                labelColor = ComposeColor(0xFF062E6F),
                secondaryLabelColor = darkSecondary,
                iconColor = ComposeColor(0xFF062E6F),
                spec = spec,
            ).toArgb()
            val darkAlpha = resolveComposeGlassBackTintAlpha(GlassSurface.QS_TILES, spec)
            val darkOverlay = Color.argb((darkAlpha * 255f).toInt(), 36, 41, 56)
            val darkPixel = if (darkAlpha > 0f) {
                ColorUtils.compositeColors(darkOverlay, darkFill)
            } else {
                darkFill
            }
            assertThat(worstContrast(darkPixel, darkSecondary.toArgb())).isAtLeast(4.5)
        }

        // Compose QS_TILES backdrop draws 1 rim stroke (0 back tint rects) with rim <= 10dp.
        val renderer = GlassShaderRenderer()
        val backPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rectF = RectF()
        val bmp = Bitmap.createBitmap(200, 144, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawComposeGlassBackdrop(
            canvas = canvas,
            width = 200f,
            height = 144f,
            radiusTopLeft = 48f,
            radiusTopRight = 48f,
            radiusBottomRight = 48f,
            radiusBottomLeft = 48f,
            surface = GlassSurface.QS_TILES,
            spec = specTint100,
            density = density,
            lightDir = Offset(-0.44f, -0.89f),
            touchX = 100f,
            touchY = 72f,
            touchAlpha = 0f,
            isLightTheme = true,
            applyBackdropTint = false,
            renderer = renderer,
            backdropTintPaint = backPaint,
            backdropRectF = rectF,
        )
        assertThat(renderer.lastRimWidthPx).isAtMost(MAX_COMPOSE_RIM_DP * density)
        assertThat(renderer.lastRimWidthPx).isAtMost(10f * density)
        val sc = shadowOf(canvas)
        assertThat(sc.roundRectPaintHistoryCount).isEqualTo(1)
        assertThat(sc.getLastDrawnRoundRect().paint.style).isEqualTo(Paint.Style.STROKE)
        bmp.recycle()
    }

    @Test
    fun resolveContrastSafeFillForThreeInks_matchesFixedInksArrayParity() {
        val tints = listOf(0, 22, 50, 100)
        val minAlphas = listOf(0x38, 0x8C)
        val bg = 0xFF0B57D0.toInt()
        val ink1 = 0xFFFFFFFF.toInt()
        val ink2 = 0xFFE3ECFA.toInt()
        val ink3 = 0xFFD0BCFF.toInt()
        for (tint in tints) {
            for (minAlpha in minAlphas) {
                val arr3 = ExpressiveGlassSpec.resolveContrastSafeFillForFixedInks(
                    baseTintRgb = bg,
                    fixedInks = intArrayOf(ink1, ink2, ink3),
                    minRatios = doubleArrayOf(4.5, 4.5, 3.0),
                    tintPercent = tint,
                    minAlpha = minAlpha,
                )
                val prim3 = ExpressiveGlassSpec.resolveContrastSafeFillForThreeInks(
                    baseTintRgb = bg,
                    ink1 = ink1,
                    minRatio1 = 4.5,
                    ink2 = ink2,
                    minRatio2 = 4.5,
                    ink3 = ink3,
                    minRatio3 = 3.0,
                    tintPercent = tint,
                    minAlpha = minAlpha,
                )
                assertThat(prim3).isEqualTo(arr3)

                val arr2 = ExpressiveGlassSpec.resolveContrastSafeFillForFixedInks(
                    baseTintRgb = bg,
                    fixedInks = intArrayOf(ink1, ink2),
                    minRatios = doubleArrayOf(4.5, 4.5),
                    tintPercent = tint,
                    minAlpha = minAlpha,
                )
                val prim2 = ExpressiveGlassSpec.resolveContrastSafeFillForThreeInks(
                    baseTintRgb = bg,
                    ink1 = ink1,
                    minRatio1 = 4.5,
                    ink2 = ink2,
                    minRatio2 = 4.5,
                    tintPercent = tint,
                    minAlpha = minAlpha,
                )
                assertThat(prim2).isEqualTo(arr2)
            }
        }

        // Translucent base fill (e.g. unavailable tile at 0.58f) must not be halved.
        val unavail = resolveQsTileGlassColor(
            baseColor = ComposeColor(0xFFECE6F0).copy(alpha = 0.58f),
            labelColor = ComposeColor(0xFF1D1B20),
            secondaryLabelColor = ComposeColor(0xFF49454F),
            iconColor = ComposeColor(0xFF1D1B20),
            spec = ExpressiveGlassSpec(material = GlassMaterial.LIQUID),
        )
        assertThat(worstContrast(unavail.toArgb(), 0xFF1D1B20.toInt())).isAtLeast(4.5)
    }

    @Test
    fun defaultSpecUsesIos27HairlineDefaults() {
        assertThat(ExpressiveGlassSpec.MIN_RIM_WIDTH_DP).isEqualTo(1)
        assertThat(ExpressiveGlassSpec.DEFAULT_RIM_WIDTH_DP).isEqualTo(2)
        assertThat(ExpressiveGlassSpec.MAX_RIM_WIDTH_DP).isEqualTo(6)
        assertThat(ExpressiveGlassSpec.DEFAULT_BLUR_STRENGTH).isEqualTo(65)
        assertThat(ExpressiveGlassSpec.DEFAULT_RIM_LIGHT).isEqualTo(55)
        assertThat(ExpressiveGlassSpec.DEFAULT_REFRACTION).isEqualTo(45)
        assertThat(ExpressiveGlassSpec.DEFAULT_DISPERSION).isEqualTo(25)
        assertThat(ExpressiveGlassSpec.DEFAULT_TINT).isEqualTo(20)

        val defaultSpec = ExpressiveGlassSpec()
        assertThat(defaultSpec.material).isEqualTo(GlassMaterial.SOLID)
        assertThat(defaultSpec.isEffectiveActive).isFalse()
        assertThat(defaultSpec.blurStrength).isEqualTo(65)
        assertThat(defaultSpec.rimLight).isEqualTo(55)
        assertThat(defaultSpec.refraction).isEqualTo(45)
        assertThat(defaultSpec.dispersion).isEqualTo(25)
        assertThat(defaultSpec.tint).isEqualTo(20)
        assertThat(defaultSpec.rimWidthDp).isEqualTo(2)
        assertThat(defaultSpec.effectiveRimWidthDp).isEqualTo(2f)
    }

    @Test
    fun legacyRimWidthAbove6ClampsToIos27MaxAndBelow1ClampsTo1() {
        val legacy14 = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, rimWidthDp = 14)
        assertThat(legacy14.effectiveRimWidthDp).isEqualTo(6f)
        assertThat(legacy14.normalized().rimWidthDp).isEqualTo(6)

        val legacy32 = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, rimWidthDp = 32)
        assertThat(legacy32.effectiveRimWidthDp).isEqualTo(6f)
        assertThat(legacy32.normalized().rimWidthDp).isEqualTo(6)

        val zeroRim = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, rimWidthDp = 0)
        assertThat(zeroRim.effectiveRimWidthDp).isEqualTo(1f)
        assertThat(zeroRim.normalized().rimWidthDp).isEqualTo(1)

        val negativeRim = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, rimWidthDp = -5)
        assertThat(negativeRim.effectiveRimWidthDp).isEqualTo(1f)
        assertThat(negativeRim.normalized().rimWidthDp).isEqualTo(1)
    }

    @Test
    fun agslShaderOmitsBubblySinCausticAndInnerShadowTrough() {
        val agsl = ExpressiveGlassShader.AGSL_SOURCE
        assertThat(agsl).doesNotContain("causticBand")
        assertThat(agsl).doesNotContain("innerRefractShade")
        assertThat(agsl).doesNotContain("sin(")
        assertThat(agsl).doesNotContain("shadowEdge")
        assertThat(agsl).contains("uniform float uDensity;")
        assertThat(agsl).contains("planeSheen")
        assertThat(agsl).contains("primaryFresnel")
        assertThat(agsl).contains("microEdge")
    }

    @Test
    fun agslShaderAppliesSmoothRimWin_eliminatingInnerHairlineCutoff() {
        val agsl = ExpressiveGlassShader.AGSL_SOURCE
        assertThat(agsl).contains("0.35 * min(uResolution.x, uResolution.y)")
        assertThat(agsl).contains("float rimWin = 1.0 - smoothstep(0.55 * rimW, rimW, depth);")
        assertThat(agsl).contains("1.15 * safeDensity")
        assertThat(agsl).contains("rimW * 0.55")
        assertThat(agsl).contains("1.35 * safeDensity * uDispersion")
        assertThat(agsl).contains("uRefraction * 0.52")
        assertThat(agsl).contains("mix(1.0, 0.84, uIsLightTheme)")
        assertThat(agsl).contains("* rimWin")

        for (density in listOf(3.5f, 4.0f)) {
            for (isLightTheme in listOf(false, true)) {
                for (suppressTint in listOf(true, false)) {
                    for (rimWidthDp in 1..6) {
                        val spec = ExpressiveGlassSpec(
                            material = GlassMaterial.LIQUID,
                            rimWidthDp = rimWidthDp,
                        )
                        val rimW = rimWidthDp * density
                        val alphaInside = ExpressiveGlassShader.evaluateRimAlphaForTest(
                            depthPx = rimW - 0.5f,
                            rimWidthPx = rimW,
                            density = density,
                            nDotL = 0.5f,
                            spec = spec,
                            isLightTheme = isLightTheme,
                            suppressInteriorTint = suppressTint,
                            planeSheenDot = 0.35f,
                        )
                        val alphaOutside = ExpressiveGlassShader.evaluateRimAlphaForTest(
                            depthPx = rimW + 0.5f,
                            rimWidthPx = rimW,
                            density = density,
                            nDotL = 0.5f,
                            spec = spec,
                            isLightTheme = isLightTheme,
                            suppressInteriorTint = suppressTint,
                            planeSheenDot = 0.35f,
                        )
                        val alphaOuterPeak = ExpressiveGlassShader.evaluateRimAlphaForTest(
                            depthPx = 0.5f,
                            rimWidthPx = rimW,
                            density = density,
                            nDotL = 0.5f,
                            spec = spec,
                            isLightTheme = isLightTheme,
                            suppressInteriorTint = suppressTint,
                            planeSheenDot = 0.35f,
                        )
                        assertThat(kotlin.math.abs(alphaInside - alphaOutside)).isLessThan(0.01f)
                        assertThat(alphaOuterPeak).isGreaterThan(alphaOutside + 0.10f)

                        // Touch-alpha early-out boundary must also show zero rim-band jump.
                        val touchOff = ExpressiveGlassShader.evaluateRimAlphaForTest(
                            depthPx = rimW + 0.5f,
                            rimWidthPx = rimW,
                            density = density,
                            nDotL = 0.8f,
                            spec = spec,
                            isLightTheme = isLightTheme,
                            suppressInteriorTint = suppressTint,
                            touchAlpha = 0f,
                            touchGaussian = 0.5f,
                        )
                        val touchJustAboveThreshold = ExpressiveGlassShader.evaluateRimAlphaForTest(
                            depthPx = rimW + 0.5f,
                            rimWidthPx = rimW,
                            density = density,
                            nDotL = 0.8f,
                            spec = spec,
                            isLightTheme = isLightTheme,
                            suppressInteriorTint = suppressTint,
                            touchAlpha = 0.002f,
                            touchGaussian = 0.5f,
                        )
                        assertThat(kotlin.math.abs(touchJustAboveThreshold - touchOff))
                            .isLessThan(0.002f)
                    }
                }
            }
        }

        // Verify 0.35 * min(uResolution.x, uResolution.y) rim clamp parity in evaluateRimAlphaForTest:
        // on a 20x20 surface, rimW clamps to 0.35 * 20 = 7px even when rimWidthPx = 40px.
        val clampedSmallSurface = ExpressiveGlassShader.evaluateRimAlphaForTest(
            depthPx = 7.5f,
            rimWidthPx = 40f,
            density = 4f,
            nDotL = 0.8f,
            spec = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, rimWidthDp = 6),
            suppressInteriorTint = true,
            surfaceWidthPx = 20f,
            surfaceHeightPx = 20f,
        )
        assertThat(clampedSmallSurface).isEqualTo(0f)
    }
}
