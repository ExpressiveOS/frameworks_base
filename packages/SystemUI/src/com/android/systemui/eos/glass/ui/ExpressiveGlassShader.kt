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
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Clamped geometric and lighting uniforms passed to the clean-room AGSL glass shader. */
data class ClampedGlassUniforms(
    var width: Float = 0f,
    var height: Float = 0f,
    var radiusTopLeft: Float = 0f,
    var radiusTopRight: Float = 0f,
    var radiusBottomRight: Float = 0f,
    var radiusBottomLeft: Float = 0f,
    var rimWidthPx: Float = 1f,
    var lightDirX: Float = ExpressiveGlassShader.DEFAULT_LIGHT_DIR_X,
    var lightDirY: Float = ExpressiveGlassShader.DEFAULT_LIGHT_DIR_Y,
    var isDegenerate: Boolean = true,
)

/**
 * Clean-room AGSL [RuntimeShader] and Android 17 [RenderEffect] helpers for Expressive Glass.
 * Shares one compiled [RuntimeShader] per thread via [ThreadLocal] to eliminate first-frame
 * multi-surface shader compilation stutter, supports interior early-out for fill-rate savings,
 * and uses analytical rounded-rect SDF bevel refraction, chromatic dispersion, and touch pools.
 */
object ExpressiveGlassShader {

    const val DEFAULT_LIGHT_DIR_X = -0.4472136f
    const val DEFAULT_LIGHT_DIR_Y = -0.8944272f
    val DEFAULT_LIGHT_DIR = Offset(DEFAULT_LIGHT_DIR_X, DEFAULT_LIGHT_DIR_Y)

    private val threadLocalShader = ThreadLocal<RuntimeShader?>()
    @Volatile
    private var shaderCompileFailed = false

    const val AGSL_SOURCE: String = """
        uniform float2 uResolution;
        uniform float4 uRadii;
        uniform float uRimWidth;
        uniform float uDensity;
        uniform float2 uLightDir;
        uniform float uRimLight;
        uniform float uRefraction;
        uniform float uDispersion;
        uniform float uTintAlpha;
        uniform float4 uTintColor;
        uniform float2 uTouchPos;
        uniform float uTouchAlpha;
        uniform float uIsLightTheme;
        uniform float uSuppressInteriorTint;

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

            float depth = max(0.0, -dist);
            float rimW = max(1.0, min(uRimWidth, 0.35 * min(uResolution.x, uResolution.y)));
            if (depth > rimW && uTouchAlpha <= 0.001) {
                if (uSuppressInteriorTint > 0.5) {
                    return half4(0.0);
                }
                float maxDim = max(uResolution.x, uResolution.y);
                float planeSheen = 0.024 * clamp(dot(p / maxDim, uLightDir), -1.0, 1.0);
                float sheetA = clamp(uTintAlpha + max(0.0, planeSheen), 0.0, 1.0) * insideMask;
                if (sheetA <= 0.0001) {
                    return half4(0.0);
                }
                float sheenLift = clamp(max(0.0, planeSheen) * 8.0, 0.0, 0.25);
                float3 sheetRgb = mix(uTintColor.rgb, float3(1.0), sheenLift);
                return half4(half3(sheetRgb * sheetA), half(sheetA));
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

            float safeDensity = max(1.0, uDensity);
            float rimWin = 1.0 - smoothstep(0.55 * rimW, rimW, depth);
            rimWin *= rimWin;
            float hairline = exp(-depth / max(1.0, 1.15 * safeDensity)) * rimWin;
            float nDotL = dot(normal, uLightDir);
            float primaryFresnel = pow(max(0.0, nDotL), 1.55);
            float grazingBounce = pow(max(0.0, -nDotL), 2.35) * 0.18;
            float specularGlint = pow(max(0.0, nDotL), 6.0) * (0.30 + 0.45 * uRefraction);

            float microEdge = exp(-depth / max(1.0, rimW * 0.55)) * rimWin;
            float rimEnergy = (
                (0.22 + 0.78 * (primaryFresnel + grazingBounce)) * hairline
                    + specularGlint * hairline
                    + microEdge * uRefraction * 0.22 * (0.35 + 0.65 * primaryFresnel)
            ) * uRimLight;

            float dispShift = 0.85 * safeDensity * uDispersion;
            float edgeR = exp(-max(0.0, depth - dispShift * 0.5) / max(1.0, rimW * 0.55)) * rimWin;
            float edgeB = exp(-(depth + dispShift * 0.5) / max(1.0, rimW * 0.55)) * rimWin;
            float dispMix = microEdge * uDispersion * (0.30 + 0.70 * (primaryFresnel + grazingBounce));
            float3 dispTint = float3(
                mix(1.0, 1.0 + 0.24 * (edgeR - microEdge + 0.06), dispMix),
                mix(1.0, 1.0 + 0.04 * (microEdge - edgeB), dispMix),
                mix(1.0, 1.0 + 0.28 * (edgeB - edgeR + 0.08), dispMix)
            );

            float3 baseHighlight = mix(
                float3(0.96, 0.98, 1.0), float3(1.0, 1.0, 1.0), uIsLightTheme);
            float lightThemeAtten = mix(1.0, 0.84, uIsLightTheme);
            float suppressTint = step(0.5, uSuppressInteriorTint);

            float touchRadius = max(36.0, 0.42 * min(uResolution.x, uResolution.y));
            float dTouch = length(fragCoord - uTouchPos);
            float gaussian = exp(-(dTouch * dTouch) / (2.0 * touchRadius * touchRadius * 0.25));
            float touchEnergy = gaussian * (0.14 + 0.34 * microEdge) * uTouchAlpha;

            float3 glowRgb = clamp(
                baseHighlight * dispTint * (rimEnergy * lightThemeAtten + touchEnergy),
                0.0,
                1.0
            ) * insideMask;
            float glowA = clamp(max(glowRgb.r, max(glowRgb.g, glowRgb.b)), 0.0, 1.0);

            float maxDim = max(uResolution.x, uResolution.y);
            float planeSheen = 0.024 * clamp(dot(p / maxDim, uLightDir), -1.0, 1.0);
            float sheenLift = clamp(max(0.0, planeSheen) * 8.0, 0.0, 0.25);
            float3 tintRgb = mix(uTintColor.rgb, float3(1.0), sheenLift);
            float tintA = (1.0 - suppressTint)
                * clamp(uTintAlpha + max(0.0, planeSheen), 0.0, 1.0) * insideMask;

            float3 outRgb = glowRgb + tintRgb * tintA * (1.0 - glowA);
            float outA = clamp(glowA + tintA * (1.0 - glowA), 0.0, 1.0);
            return half4(half3(outRgb), half(outA));
        }
    """

    /** Pre-warms the UI-thread shared [RuntimeShader] when Liquid/Frosted Glass becomes active. */
    fun warmUp() {
        obtainSharedShader()
    }

    internal fun markShaderFailed() {
        shaderCompileFailed = true
        threadLocalShader.remove()
    }

    internal fun obtainSharedShader(): RuntimeShader? {
        if (shaderCompileFailed) return null
        threadLocalShader.get()?.let { return it }
        val created = runCatching { RuntimeShader(AGSL_SOURCE) }.getOrNull()
        if (created == null) {
            shaderCompileFailed = true
        } else {
            threadLocalShader.set(created)
        }
        return created
    }

    @JvmOverloads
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
        maxRimWidthPx: Float = -1f,
    ): ClampedGlassUniforms {
        val out = ClampedGlassUniforms()
        clampUniformsInto(
            width = width,
            height = height,
            radiusTopLeft = radiusTopLeft,
            radiusTopRight = radiusTopRight,
            radiusBottomRight = radiusBottomRight,
            radiusBottomLeft = radiusBottomLeft,
            rimWidthPx = rimWidthPx,
            lightDirX = lightDirX,
            lightDirY = lightDirY,
            out = out,
            maxRimWidthPx = maxRimWidthPx,
        )
        return out
    }

    @JvmOverloads
    fun clampUniformsInto(
        width: Float,
        height: Float,
        radiusTopLeft: Float,
        radiusTopRight: Float,
        radiusBottomRight: Float,
        radiusBottomLeft: Float,
        rimWidthPx: Float,
        lightDirX: Float,
        lightDirY: Float,
        out: ClampedGlassUniforms,
        maxRimWidthPx: Float = -1f,
    ) {
        val safeW = if (width.isFinite() && width > 0f) width else 0f
        val safeH = if (height.isFinite() && height > 0f) height else 0f
        val degenerate = safeW <= 1f || safeH <= 1f
        val maxR = if (degenerate) 0f else 0.5f * min(safeW, safeH)
        val geomMaxRim = if (degenerate) 1f else max(1f, 0.45f * min(safeW, safeH))
        val maxRim = if (maxRimWidthPx.isFinite() && maxRimWidthPx > 0f) {
            min(geomMaxRim, max(1f, maxRimWidthPx))
        } else {
            geomMaxRim
        }

        fun clampR(v: Float): Float =
            if (!v.isFinite() || degenerate) 0f else v.coerceIn(0f, maxR)

        val safeRim = if (!rimWidthPx.isFinite()) 1f else rimWidthPx.coerceIn(1f, maxRim)

        val rawLx = if (lightDirX.isFinite()) lightDirX else DEFAULT_LIGHT_DIR_X
        val rawLy = if (lightDirY.isFinite()) lightDirY else DEFAULT_LIGHT_DIR_Y
        val len = hypot(rawLx, rawLy)
        val nx: Float
        val ny: Float
        if (len > 1e-4f) {
            nx = rawLx / len
            ny = rawLy / len
        } else {
            nx = DEFAULT_LIGHT_DIR_X
            ny = DEFAULT_LIGHT_DIR_Y
        }

        out.width = safeW
        out.height = safeH
        out.radiusTopLeft = clampR(radiusTopLeft)
        out.radiusTopRight = clampR(radiusTopRight)
        out.radiusBottomRight = clampR(radiusBottomRight)
        out.radiusBottomLeft = clampR(radiusBottomLeft)
        out.rimWidthPx = safeRim
        out.lightDirX = nx
        out.lightDirY = ny
        out.isDegenerate = degenerate
    }

    /**
     * Builds an Android 17 intra-window backdrop [RenderEffect] combining Gaussian blur, color
     * saturation vibrancy boost, and optional translucent surface tint overlay.
     */
    @JvmOverloads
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

    /**
     * Exact Kotlin scalar mirror of [AGSL_SOURCE] output alpha across the inner `depth == rimW`
     * boundary so Robolectric tests can verify smooth `rimWin` continuity without GPU execution.
     */
    internal fun evaluateRimAlphaForTest(
        depthPx: Float,
        rimWidthPx: Float,
        density: Float,
        nDotL: Float,
        spec: ExpressiveGlassSpec,
        isLightTheme: Boolean = false,
        suppressInteriorTint: Boolean = true,
        planeSheenDot: Float = 0f,
        touchAlpha: Float = 0f,
        touchGaussian: Float = 1f,
        surfaceWidthPx: Float = 200f,
        surfaceHeightPx: Float = 200f,
    ): Float {
        if (surfaceWidthPx <= 1f || surfaceHeightPx <= 1f) return 0f
        val dist = -depthPx
        val tInside = ((dist - (-0.75f)) / 1.5f).coerceIn(0f, 1f)
        val insideMask = 1f - (tInside * tInside * (3f - 2f * tInside))
        if (insideMask <= 0.001f) return 0f

        val depth = max(0f, depthPx)
        val rimW = max(1f, min(rimWidthPx, 0.35f * min(surfaceWidthPx, surfaceHeightPx)))
        val safeTouchAlpha = if (spec.touchGlowEnabled && touchAlpha.isFinite()) {
            touchAlpha.coerceIn(0f, 1f)
        } else {
            0f
        }
        val tintAlpha = (spec.effectiveTintFraction * 0.24f).coerceIn(0f, 0.72f)
        val planeSheen = 0.024f * planeSheenDot.coerceIn(-1f, 1f)

        if (depth > rimW && safeTouchAlpha <= 0.001f) {
            if (suppressInteriorTint) return 0f
            val sheetA = (tintAlpha + max(0f, planeSheen)).coerceIn(0f, 1f) * insideMask
            return if (sheetA <= 0.0001f) 0f else sheetA
        }

        val safeDensity = max(1f, density)
        val tWin = ((depth - 0.55f * rimW) / max(1e-5f, 0.45f * rimW)).coerceIn(0f, 1f)
        var rimWin = 1f - (tWin * tWin * (3f - 2f * tWin))
        rimWin *= rimWin

        val hairline = exp(-depth / max(1f, 1.15f * safeDensity)) * rimWin
        val primaryFresnel = max(0f, nDotL).pow(1.55f)
        val grazingBounce = max(0f, -nDotL).pow(2.35f) * 0.18f
        val uRefraction = spec.effectiveRefraction
        val uDispersion = spec.effectiveDispersion
        val uRimLight = spec.effectiveRimLight
        val specularGlint = max(0f, nDotL).pow(6.0f) * (0.30f + 0.45f * uRefraction)

        val microEdge = exp(-depth / max(1f, rimW * 0.55f)) * rimWin
        val rimEnergy = (
            (0.22f + 0.78f * (primaryFresnel + grazingBounce)) * hairline
                + specularGlint * hairline
                + microEdge * uRefraction * 0.22f * (0.35f + 0.65f * primaryFresnel)
            ) * uRimLight

        val dispShift = 0.85f * safeDensity * uDispersion
        val edgeR = exp(-max(0f, depth - dispShift * 0.5f) / max(1f, rimW * 0.55f)) * rimWin
        val edgeB = exp(-(depth + dispShift * 0.5f) / max(1f, rimW * 0.55f)) * rimWin
        val dispMix = microEdge * uDispersion * (0.30f + 0.70f * (primaryFresnel + grazingBounce))
        fun mixScalar(a: Float, b: Float, m: Float): Float = a + (b - a) * m
        val dispR = mixScalar(1f, 1f + 0.24f * (edgeR - microEdge + 0.06f), dispMix)
        val dispG = mixScalar(1f, 1f + 0.04f * (microEdge - edgeB), dispMix)
        val dispB = mixScalar(1f, 1f + 0.28f * (edgeB - edgeR + 0.08f), dispMix)

        val baseR = if (isLightTheme) 1.0f else 0.96f
        val baseG = if (isLightTheme) 1.0f else 0.98f
        val baseB = 1.0f
        val lightThemeAtten = if (isLightTheme) 0.84f else 1.0f
        val touchEnergy = touchGaussian * (0.14f + 0.34f * microEdge) * safeTouchAlpha
        val scale = rimEnergy * lightThemeAtten + touchEnergy

        val glowR = (baseR * dispR * scale).coerceIn(0f, 1f) * insideMask
        val glowG = (baseG * dispG * scale).coerceIn(0f, 1f) * insideMask
        val glowB = (baseB * dispB * scale).coerceIn(0f, 1f) * insideMask
        val glowA = maxOf(glowR, glowG, glowB).coerceIn(0f, 1f)

        val tintA = if (suppressInteriorTint) {
            0f
        } else {
            (tintAlpha + max(0f, planeSheen)).coerceIn(0f, 1f) * insideMask
        }
        return (glowA + tintA * (1f - glowA)).coerceIn(0f, 1f)
    }
}

/**
 * Per-view / per-node zero-allocation drawer using [ExpressiveGlassShader.obtainSharedShader]
 * and pre-allocated [Paint] / [ClampedGlassUniforms] holders so 120Hz draws never allocate.
 */
class GlassShaderRenderer {

    var lastRimWidthPx: Float = 0f
        private set

    private val clamped = ClampedGlassUniforms()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackRectF = RectF()
    private val fallbackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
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
        lightDir: Offset,
        touchX: Float,
        touchY: Float,
        touchAlpha: Float,
        isLightTheme: Boolean,
        tintOverlayAlphaOverride: Float = DEFAULT_TINT_ALPHA_OVERRIDE,
        maxRimWidthPx: Float = -1f,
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
            maxRimWidthPx = maxRimWidthPx,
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
        tintOverlayAlphaOverride: Float = DEFAULT_TINT_ALPHA_OVERRIDE,
        maxRimWidthPx: Float = -1f,
    ) {
        if (!spec.isEffectiveActive) {
            lastRimWidthPx = 0f
            return
        }
        ExpressiveGlassShader.clampUniformsInto(
            width = width,
            height = height,
            radiusTopLeft = radiusTopLeft,
            radiusTopRight = radiusTopRight,
            radiusBottomRight = radiusBottomRight,
            radiusBottomLeft = radiusBottomLeft,
            rimWidthPx = spec.effectiveRimWidthDp * density,
            lightDirX = lightDirX,
            lightDirY = lightDirY,
            out = clamped,
            maxRimWidthPx = maxRimWidthPx,
        )
        if (clamped.isDegenerate) {
            lastRimWidthPx = 0f
            return
        }
        lastRimWidthPx = clamped.rimWidthPx
        if (!canvas.isHardwareAccelerated) {
            drawFallbackRim(canvas, clamped, spec, density, isLightTheme)
            return
        }

        val rtShader = ExpressiveGlassShader.obtainSharedShader()
        if (rtShader == null) {
            drawFallbackRim(canvas, clamped, spec, density, isLightTheme)
            return
        }

        val resolvedTintAlpha = if (tintOverlayAlphaOverride >= 0f) {
            tintOverlayAlphaOverride
        } else {
            spec.effectiveTintFraction * 0.24f
        }
        val tintFrac = resolvedTintAlpha.coerceIn(0f, 0.72f)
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

        val safeDensity = if (density.isFinite()) density.coerceAtLeast(1f) else 1f
        val suppressInterior =
            if (tintOverlayAlphaOverride >= 0f && tintOverlayAlphaOverride <= 0.0001f) 1f else 0f
        val uniformsBound = runCatching {
            rtShader.setFloatUniform("uResolution", clamped.width, clamped.height)
            rtShader.setFloatUniform(
                "uRadii",
                clamped.radiusTopLeft,
                clamped.radiusTopRight,
                clamped.radiusBottomRight,
                clamped.radiusBottomLeft,
            )
            rtShader.setFloatUniform("uRimWidth", clamped.rimWidthPx)
            rtShader.setFloatUniform("uDensity", safeDensity)
            rtShader.setFloatUniform("uLightDir", clamped.lightDirX, clamped.lightDirY)
            rtShader.setFloatUniform("uRimLight", spec.effectiveRimLight)
            rtShader.setFloatUniform("uRefraction", spec.effectiveRefraction)
            rtShader.setFloatUniform("uDispersion", spec.effectiveDispersion)
            rtShader.setFloatUniform("uTintAlpha", tintFrac)
            rtShader.setFloatUniform("uTintColor", tintR, tintG, tintB, 1f)
            rtShader.setFloatUniform("uTouchPos", safeTouchX, safeTouchY)
            rtShader.setFloatUniform("uTouchAlpha", safeTouchAlpha)
            rtShader.setFloatUniform("uIsLightTheme", if (isLightTheme) 1f else 0f)
            rtShader.setFloatUniform("uSuppressInteriorTint", suppressInterior)
        }.isSuccess
        if (!uniformsBound) {
            ExpressiveGlassShader.markShaderFailed()
            paint.shader = null
            drawFallbackRim(canvas, clamped, spec, density, isLightTheme)
            return
        }

        paint.shader = rtShader
        canvas.drawRect(0f, 0f, clamped.width, clamped.height, paint)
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
        fallbackRectF.set(inset, inset, c.width - inset, c.height - inset)
        canvas.drawRoundRect(fallbackRectF, r, r, fallbackStrokePaint)
    }

    companion object {
        const val DEFAULT_TINT_ALPHA_OVERRIDE = -1f
    }
}
