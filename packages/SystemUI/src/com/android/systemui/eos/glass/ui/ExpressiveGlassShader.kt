/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.ui

import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Clamped geometric and lighting uniforms passed to the clean-room AGSL glass shader. */
data class ClampedGlassUniforms(
    val width: Float,
    val height: Float,
    val radiusTopLeft: Float,
    val radiusTopRight: Float,
    val radiusBottomRight: Float,
    val radiusBottomLeft: Float,
    val rimWidthPx: Float,
    val lightDirX: Float,
    val lightDirY: Float,
    val isDegenerate: Boolean,
)

/**
 * Clean-room AGSL [RuntimeShader] and Android 17 [RenderEffect] helpers for Expressive Glass.
 * Uses exact per-corner rounded-rect SDF, analytical outward normals, Fresnel specular catch-light,
 * chromatic prism rim dispersion in [GlassMaterial.LIQUID] mode, touch-point light pools, and
 * adaptive light/dark bevel shadows.
 */
object ExpressiveGlassShader {

    const val DEFAULT_LIGHT_DIR_X = -0.4472136f
    const val DEFAULT_LIGHT_DIR_Y = -0.8944272f
    val DEFAULT_LIGHT_DIR = Offset(DEFAULT_LIGHT_DIR_X, DEFAULT_LIGHT_DIR_Y)

    const val AGSL_SOURCE: String = """
        uniform float2 uResolution;
        uniform float4 uRadii;
        uniform float uRimWidth;
        uniform float2 uLightDir;
        uniform float uRimLight;
        uniform float uRefraction;
        uniform float uDispersion;
        uniform float uTintAlpha;
        uniform float4 uTintColor;
        uniform float2 uTouchPos;
        uniform float uTouchAlpha;
        uniform float uIsLightTheme;

        half4 main(float2 fragCoord) {
            if (uResolution.x <= 1.0 || uResolution.y <= 1.0) {
                return half4(0.0);
            }

            float2 halfSize = 0.5 * uResolution;
            float2 p = fragCoord - halfSize;

            float r = (p.x >= 0.0)
                ? ((p.y >= 0.0) ? uRadii.z : uRadii.y)
                : ((p.y >= 0.0) ? uRadii.w : uRadii.x);
            float maxR = 0.5 * min(uResolution.x, uResolution.y);
            r = clamp(r, 0.0, maxR);

            float2 q = abs(p) - halfSize + float2(r);
            float qMax = max(q.x, q.y);
            float2 qPos = max(q, float2(0.0));
            float dist = min(qMax, 0.0) + length(qPos) - r;

            float insideMask = 1.0 - smoothstep(-0.75, 0.75, dist);
            if (insideMask <= 0.001) {
                return half4(0.0);
            }

            float2 signP = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
            float2 normal;
            float qLen = length(qPos);
            if (qLen > 0.0001) {
                normal = (qPos / qLen) * signP;
            } else if (q.x > q.y) {
                normal = float2(signP.x, 0.0);
            } else {
                normal = float2(0.0, signP.y);
            }

            float depth = max(0.0, -dist);
            float rimW = max(1.0, min(uRimWidth, 0.45 * min(uResolution.x, uResolution.y)));
            float edgeProx = clamp(1.0 - depth / rimW, 0.0, 1.0);
            float bevel = pow(edgeProx, 2.0);
            float hairline = exp(-depth * 0.85);

            float nDotL = dot(normal, uLightDir);
            float primaryLight = pow(max(0.0, nDotL), 1.35);
            float bounceLight = pow(max(0.0, -nDotL), 2.2) * 0.28;
            float glint = pow(max(0.0, nDotL), 7.0) * (0.45 + 0.55 * uRefraction);
            float bevelBoost = 1.0 + 0.65 * uRefraction;

            float rimEnergy =
                ((0.14 + 0.86 * (primaryLight + bounceLight)) * bevel * bevelBoost
                    + glint * hairline) * uRimLight;

            float dispShift = 2.4 * uDispersion;
            float tR = pow(clamp(1.0 - max(0.0, depth - dispShift * 0.5) / rimW, 0.0, 1.0), 2.1);
            float tB = pow(clamp(1.0 - (depth + dispShift * 0.5) / rimW, 0.0, 1.0), 1.9);
            float dispMix = uDispersion * (0.35 + 0.65 * (primaryLight + bounceLight));
            float3 dispTint = float3(
                mix(1.0, 1.0 + 0.34 * (tR - bevel + 0.12), dispMix),
                mix(1.0, 1.0 + 0.06 * (bevel - tB), dispMix),
                mix(1.0, 1.0 + 0.38 * (tB - tR + 0.14), dispMix)
            );

            float3 baseHighlight = mix(
                float3(0.96, 0.98, 1.0), float3(1.0, 1.0, 1.0), uIsLightTheme);
            float lightThemeAtten = mix(1.0, 0.82, uIsLightTheme);
            float shadowEdge = uIsLightTheme * (1.0 - primaryLight) * hairline * 0.16 * uRimLight;

            float touchRadius = max(36.0, 0.42 * min(uResolution.x, uResolution.y));
            float dTouch = length(fragCoord - uTouchPos);
            float gaussian = exp(-(dTouch * dTouch) / (2.0 * touchRadius * touchRadius * 0.25));
            float touchEnergy = gaussian * (0.16 + 0.52 * bevel) * uTouchAlpha;

            float3 glowRgb = clamp(
                baseHighlight * dispTint * (rimEnergy * lightThemeAtten + touchEnergy),
                0.0,
                1.0
            ) * insideMask;
            float glowA = clamp(max(glowRgb.r, max(glowRgb.g, glowRgb.b)), 0.0, 1.0);

            float tintA = clamp(uTintAlpha + shadowEdge * 0.5, 0.0, 1.0) * insideMask;
            float3 tintRgb = mix(uTintColor.rgb, float3(0.10, 0.12, 0.16), shadowEdge);

            float3 outRgb = glowRgb + tintRgb * tintA * (1.0 - glowA);
            float outA = clamp(glowA + tintA * (1.0 - glowA), 0.0, 1.0);
            return half4(half3(outRgb), half(outA));
        }
    """

    fun clampUniforms(
        width: Float,
        height: Float,
        radiusTopLeft: Float,
        radiusTopRight: Float,
        radiusBottomRight: Float,
        radiusBottomLeft: Float,
        rimWidthPx: Float,
        lightDirX: Float,
        lightDirY: Float,
    ): ClampedGlassUniforms {
        val safeW = if (width.isFinite() && width > 0f) width else 0f
        val safeH = if (height.isFinite() && height > 0f) height else 0f
        val degenerate = safeW <= 1f || safeH <= 1f
        val maxR = if (degenerate) 0f else 0.5f * min(safeW, safeH)
        val maxRim = if (degenerate) 1f else max(1f, 0.45f * min(safeW, safeH))

        fun clampR(v: Float): Float =
            if (!v.isFinite() || degenerate) 0f else v.coerceIn(0f, maxR)

        val safeRim = if (!rimWidthPx.isFinite()) 1f else rimWidthPx.coerceIn(1f, maxRim)

        val rawLx = if (lightDirX.isFinite()) lightDirX else DEFAULT_LIGHT_DIR.x
        val rawLy = if (lightDirY.isFinite()) lightDirY else DEFAULT_LIGHT_DIR.y
        val len = hypot(rawLx, rawLy)
        val nx: Float
        val ny: Float
        if (len > 1e-4f) {
            nx = rawLx / len
            ny = rawLy / len
        } else {
            nx = DEFAULT_LIGHT_DIR.x
            ny = DEFAULT_LIGHT_DIR.y
        }

        return ClampedGlassUniforms(
            width = safeW,
            height = safeH,
            radiusTopLeft = clampR(radiusTopLeft),
            radiusTopRight = clampR(radiusTopRight),
            radiusBottomRight = clampR(radiusBottomRight),
            radiusBottomLeft = clampR(radiusBottomLeft),
            rimWidthPx = safeRim,
            lightDirX = nx,
            lightDirY = ny,
            isDegenerate = degenerate,
        )
    }

    /**
     * Builds an Android 17 intra-window backdrop [RenderEffect] combining Gaussian blur, color
     * saturation vibrancy boost, and optional translucent surface tint overlay.
     */
    fun createBackdropEffect(
        blurRadiusPx: Float,
        saturation: Float = 1.45f,
        baseTintColor: Int = Color.TRANSPARENT,
    ): RenderEffect? {
        if (!blurRadiusPx.isFinite() || blurRadiusPx <= 0.5f) return null
        return runCatching {
            val maxRadius = ExpressiveGlassSpec.MAX_BLUR_RADIUS_PX.toFloat()
            val safeRadius = blurRadiusPx.coerceIn(1f, maxRadius)
            val safeSat = if (saturation.isFinite()) saturation.coerceIn(0.5f, 2.5f) else 1.45f
            val blur = RenderEffect.createBlurEffect(safeRadius, safeRadius, Shader.TileMode.CLAMP)
            val matrix = ColorMatrix().apply { setSaturation(safeSat) }
            val saturated = RenderEffect.createColorFilterEffect(
                ColorMatrixColorFilter(matrix), blur)
            if (Color.alpha(baseTintColor) > 0) {
                RenderEffect.createColorFilterEffect(
                    BlendModeColorFilter(baseTintColor, BlendMode.SRC_OVER),
                    saturated,
                )
            } else {
                saturated
            }
        }.getOrNull()
    }
}

/**
 * Per-view / per-node reusable shader drawer caching [RuntimeShader] and [Paint] so `onDraw` and
 * Compose `onDrawWithContent` perform zero object allocations at 120Hz.
 */
class GlassShaderRenderer {

    private var shader: RuntimeShader? = null
    private var shaderFailed: Boolean = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        radiusTopLeft: Float,
        radiusTopRight: Float,
        radiusBottomRight: Float,
        radiusBottomLeft: Float,
        spec: ExpressiveGlassSpec,
        density: Float,
        lightDir: Offset,
        touchX: Float,
        touchY: Float,
        touchAlpha: Float,
        isLightTheme: Boolean,
        tintOverlayAlphaOverride: Float? = null,
    ) {
        draw(
            canvas = canvas,
            width = width,
            height = height,
            radiusTopLeft = radiusTopLeft,
            radiusTopRight = radiusTopRight,
            radiusBottomRight = radiusBottomRight,
            radiusBottomLeft = radiusBottomLeft,
            spec = spec,
            density = density,
            lightDirX = lightDir.x,
            lightDirY = lightDir.y,
            touchX = touchX,
            touchY = touchY,
            touchAlpha = touchAlpha,
            isLightTheme = isLightTheme,
            tintOverlayAlphaOverride = tintOverlayAlphaOverride,
        )
    }

    @JvmOverloads
    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        radiusTopLeft: Float,
        radiusTopRight: Float,
        radiusBottomRight: Float,
        radiusBottomLeft: Float,
        spec: ExpressiveGlassSpec,
        density: Float,
        lightDirX: Float,
        lightDirY: Float,
        touchX: Float,
        touchY: Float,
        touchAlpha: Float,
        isLightTheme: Boolean,
        tintOverlayAlphaOverride: Float? = null,
    ) {
        if (!spec.isEffectiveActive) return
        val clamped = ExpressiveGlassShader.clampUniforms(
            width = width,
            height = height,
            radiusTopLeft = radiusTopLeft,
            radiusTopRight = radiusTopRight,
            radiusBottomRight = radiusBottomRight,
            radiusBottomLeft = radiusBottomLeft,
            rimWidthPx = spec.effectiveRimWidthDp * density,
            lightDirX = lightDirX,
            lightDirY = lightDirY,
        )
        if (clamped.isDegenerate) return

        val rtShader = obtainShader()
        if (rtShader == null) {
            drawFallbackRim(canvas, clamped, spec, density, isLightTheme)
            return
        }

        val tintFrac = (tintOverlayAlphaOverride ?: (spec.effectiveTintFraction * 0.24f))
            .coerceIn(0f, 0.72f)
        val tintR = if (isLightTheme) 0.96f else 0.14f
        val tintG = if (isLightTheme) 0.98f else 0.16f
        val tintB = if (isLightTheme) 1.00f else 0.22f
        val safeTouchAlpha = if (spec.touchGlowEnabled && touchAlpha.isFinite()) {
            touchAlpha.coerceIn(0f, 1f)
        } else {
            0f
        }
        val safeTouchX = if (touchX.isFinite()) {
            touchX.coerceIn(0f, clamped.width)
        } else {
            clamped.width * 0.5f
        }
        val safeTouchY = if (touchY.isFinite()) {
            touchY.coerceIn(0f, clamped.height)
        } else {
            clamped.height * 0.5f
        }

        rtShader.setFloatUniform("uResolution", clamped.width, clamped.height)
        rtShader.setFloatUniform(
            "uRadii",
            clamped.radiusTopLeft,
            clamped.radiusTopRight,
            clamped.radiusBottomRight,
            clamped.radiusBottomLeft,
        )
        rtShader.setFloatUniform("uRimWidth", clamped.rimWidthPx)
        rtShader.setFloatUniform("uLightDir", clamped.lightDirX, clamped.lightDirY)
        rtShader.setFloatUniform("uRimLight", spec.effectiveRimLight)
        rtShader.setFloatUniform("uRefraction", spec.effectiveRefraction)
        rtShader.setFloatUniform("uDispersion", spec.effectiveDispersion)
        rtShader.setFloatUniform("uTintAlpha", tintFrac)
        rtShader.setFloatUniform("uTintColor", tintR, tintG, tintB, 1f)
        rtShader.setFloatUniform("uTouchPos", safeTouchX, safeTouchY)
        rtShader.setFloatUniform("uTouchAlpha", safeTouchAlpha)
        rtShader.setFloatUniform("uIsLightTheme", if (isLightTheme) 1f else 0f)

        paint.shader = rtShader
        canvas.drawRect(0f, 0f, clamped.width, clamped.height, paint)
    }

    private fun obtainShader(): RuntimeShader? {
        if (shaderFailed) return null
        val existing = shader
        if (existing != null) return existing
        val created = runCatching { RuntimeShader(ExpressiveGlassShader.AGSL_SOURCE) }.getOrNull()
        if (created == null) {
            shaderFailed = true
        } else {
            shader = created
        }
        return created
    }

    private fun drawFallbackRim(
        canvas: Canvas,
        c: ClampedGlassUniforms,
        spec: ExpressiveGlassSpec,
        density: Float,
        isLightTheme: Boolean,
    ) {
        val alpha = (spec.effectiveRimLight * if (isLightTheme) 0x55 else 0x80)
            .toInt()
            .coerceIn(0, 0xFF)
        if (alpha == 0) return
        fallbackStrokePaint.strokeWidth = max(1f, 1.25f * density)
        fallbackStrokePaint.color = Color.argb(alpha, 255, 255, 255)
        val inset = fallbackStrokePaint.strokeWidth * 0.5f
        val rSum = c.radiusTopLeft + c.radiusTopRight + c.radiusBottomRight + c.radiusBottomLeft
        val r = rSum * 0.25f
        canvas.drawRoundRect(
            inset,
            inset,
            c.width - inset,
            c.height - inset,
            r,
            r,
            fallbackStrokePaint,
        )
    }
}
