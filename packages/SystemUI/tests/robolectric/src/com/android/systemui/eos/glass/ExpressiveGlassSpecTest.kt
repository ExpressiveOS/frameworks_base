/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
        assertThat(active.scaledBlurRadiusPx(24)).isEqualTo(24)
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

    @Test
    fun resolveQsTileGlassColor_preservesSolidAndTransparent_andGuaranteesWcagAA() {
        val solid = ExpressiveGlassSpec(material = GlassMaterial.SOLID)
        val frosted = ExpressiveGlassSpec(material = GlassMaterial.FROSTED, tint = 22)
        val liquid = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, tint = 0)
        val liquidHighTint = ExpressiveGlassSpec(material = GlassMaterial.LIQUID, tint = 100)

        val cases = listOf(
            // Light theme active (#0B57D0 / white) & inactive (#DDE3EA / #1A1C1E)
            ComposeColor(0xFF0B57D0) to ComposeColor(0xFFFFFFFF),
            ComposeColor(0xFFDDE3EA) to ComposeColor(0xFF1A1C1E),
            // Dark theme active (#A8C7FA / #062E6F) & inactive (#2B2D31 / #E3E3E3)
            ComposeColor(0xFFA8C7FA) to ComposeColor(0xFF062E6F),
            ComposeColor(0xFF2B2D31) to ComposeColor(0xFFE3E3E3),
        )

        for ((bg, label) in cases) {
            // SOLID returns exact input Color untouched.
            assertThat(resolveQsTileGlassColor(bg, label, solid)).isEqualTo(bg)

            // Active Frosted and Liquid must strictly achieve >= 4.5:1 over black & white.
            for (spec in listOf(frosted, liquid, liquidHighTint)) {
                val resolved = resolveQsTileGlassColor(bg, label, spec)
                val fillArgb = resolved.toArgb()
                val labelArgb = label.toArgb()
                val overBlack = ColorUtils.compositeColors(fillArgb, Color.BLACK)
                val overWhite = ColorUtils.compositeColors(fillArgb, Color.WHITE)
                val worst = minOf(
                    ColorUtils.calculateContrast(labelArgb, overBlack),
                    ColorUtils.calculateContrast(labelArgb, overWhite),
                )
                assertThat(worst).isAtLeast(4.5)
            }
        }

        // Transparent/animating tile states remain transparent (no opaque floor).
        val transparent = ComposeColor(0xFF0B57D0).copy(alpha = 0f)
        assertThat(resolveQsTileGlassColor(transparent, ComposeColor.White, liquid))
            .isEqualTo(transparent)
        val nearZero = ComposeColor(0xFF0B57D0).copy(alpha = 0.02f)
        assertThat(resolveQsTileGlassColor(nearZero, ComposeColor.White, liquid))
            .isEqualTo(nearZero)

        // AGSL shader suppresses interior/shadow tint when uSuppressInteriorTint is set.
        assertThat(ExpressiveGlassShader.AGSL_SOURCE).contains("uSuppressInteriorTint")
    }
}
