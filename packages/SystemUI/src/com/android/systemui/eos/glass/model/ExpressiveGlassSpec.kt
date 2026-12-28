/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.model

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import java.util.Locale
import kotlin.math.roundToInt

/** Visual material style for Expressive Liquid Glass surfaces. */
enum class GlassMaterial(val id: Int) {
    SOLID(0),
    FROSTED(1),
    LIQUID(2);

    companion object {
        fun fromId(id: Int): GlassMaterial = entries.firstOrNull { it.id == id } ?: SOLID
    }
}

/** Supported SystemUI surfaces optable into Expressive Liquid Glass rendering. */
enum class GlassSurface(val key: String) {
    QS_TILES("qs_tiles"),
    SHADE_NOTIFICATIONS("shade_notifications"),
    VOLUME_PANEL("volume_panel"),
    POWER_MENU("power_menu"),
    DIALOGS("dialogs"),
    PIE("pie");

    companion object {
        private val BY_KEY: Map<String, GlassSurface> = entries.associateBy { it.key }

        fun fromKey(key: String): GlassSurface? = BY_KEY[key.trim().lowercase(Locale.ROOT)]
    }
}

/**
 * Immutable snapshot of Expressive Liquid Glass user tuning and runtime power/accessibility
 * gates, plus pure deterministic math helpers for blur scaling and WCAG-safe tinting.
 */
data class ExpressiveGlassSpec(
    val material: GlassMaterial = GlassMaterial.SOLID,
    val blurStrength: Int = DEFAULT_BLUR_STRENGTH,
    val refraction: Int = DEFAULT_REFRACTION,
    val rimLight: Int = DEFAULT_RIM_LIGHT,
    val rimWidthDp: Int = DEFAULT_RIM_WIDTH_DP,
    val dispersion: Int = DEFAULT_DISPERSION,
    val tint: Int = DEFAULT_TINT,
    val tiltEnabled: Boolean = true,
    val touchGlowEnabled: Boolean = true,
    val enabledSurfaces: Set<GlassSurface> = GlassSurface.entries.toSet(),
    val windowBlurAllowed: Boolean = true,
    val batterySaverActive: Boolean = false,
    val pureBlackDarkActive: Boolean = false,
    val animationsEnabled: Boolean = true,
    val highContrastActive: Boolean = false,
    /**
     * Keep glass fills opaque enough for text and icons to stay readable over any backdrop
     * (WCAG AA over both black and white). Off: the tint slider alone sets how see-through glass
     * is, down to [SEE_THROUGH_MIN_ALPHA].
     */
    val readabilityFirst: Boolean = true,
) {
    /** [standard] when [readabilityFirst], otherwise 0: no contrast requirement. */
    fun inkContrastRatio(standard: Double): Double = if (readabilityFirst) standard else 0.0

    /** [standard] when [readabilityFirst], otherwise the lowest fill alpha glass allows. */
    fun surfaceMinAlpha(standard: Int): Int =
        if (readabilityFirst) standard else SEE_THROUGH_MIN_ALPHA

    val isEffectiveActive: Boolean
        get() = material != GlassMaterial.SOLID &&
            windowBlurAllowed &&
            !batterySaverActive &&
            !pureBlackDarkActive &&
            !highContrastActive

    val blurScale: Float
        get() = computeBlurScale(blurStrength)

    val effectiveRefraction: Float
        get() = if (material == GlassMaterial.LIQUID && isEffectiveActive) {
            refraction.coerceIn(0, 100) / 100f
        } else {
            0f
        }

    val effectiveDispersion: Float
        get() = if (material == GlassMaterial.LIQUID && isEffectiveActive) {
            dispersion.coerceIn(0, 100) / 100f
        } else {
            0f
        }

    val effectiveRimLight: Float
        get() = if (isEffectiveActive) rimLight.coerceIn(0, 100) / 100f else 0f

    val effectiveRimWidthDp: Float
        get() = rimWidthDp.coerceIn(MIN_RIM_WIDTH_DP, MAX_RIM_WIDTH_DP).toFloat()

    val effectiveTintFraction: Float
        get() = if (isEffectiveActive) tint.coerceIn(0, 100) / 100f else 0f

    fun isSurfaceActive(surface: GlassSurface): Boolean =
        isEffectiveActive && surface in enabledSurfaces

    fun scaledBlurRadiusPx(baseRadiusPx: Int): Int {
        if (!isEffectiveActive || baseRadiusPx <= 0) return 0
        return (baseRadiusPx * blurScale).roundToInt().coerceIn(1, MAX_BLUR_RADIUS_PX)
    }

    fun normalized(): ExpressiveGlassSpec = copy(
        blurStrength = blurStrength.coerceIn(0, 100),
        refraction = refraction.coerceIn(0, 100),
        rimLight = rimLight.coerceIn(0, 100),
        rimWidthDp = rimWidthDp.coerceIn(MIN_RIM_WIDTH_DP, MAX_RIM_WIDTH_DP),
        dispersion = dispersion.coerceIn(0, 100),
        tint = tint.coerceIn(0, 100),
    )

    companion object {
        const val DEFAULT_BLUR_STRENGTH = 65
        const val DEFAULT_REFRACTION = 45
        const val DEFAULT_RIM_LIGHT = 55
        const val DEFAULT_RIM_WIDTH_DP = 2
        const val MIN_RIM_WIDTH_DP = 1
        const val MAX_RIM_WIDTH_DP = 6
        const val DEFAULT_DISPERSION = 25
        const val DEFAULT_TINT = 20
        /** Lowest fill alpha when readability is not prioritised (the solvers' own floor). */
        const val SEE_THROUGH_MIN_ALPHA = 0x38
        const val MAX_BLUR_RADIUS_PX = 160
        const val DEFAULT_SURFACES_RAW =
            "qs_tiles,shade_notifications,volume_panel,power_menu,dialogs,pie"

        /**
         * Maps blur strength (`0..100`) smoothly and monotonically across:
         * `0 -> 0.15f`, `50 -> 1.0f`, `100 -> 2.5f` via `0.15 + 0.0105*s + 0.00013*s^2`.
         */
        fun computeBlurScale(strengthPercent: Int): Float {
            val s = strengthPercent.coerceIn(0, 100).toFloat()
            val scale = 0.15f + (0.0105f * s) + (0.00013f * s * s)
            return scale.coerceIn(0.15f, 2.5f)
        }

        /**
         * Parses comma-separated surface keys:
         * - `null` -> all [GlassSurface.entries]
         * - empty/blank -> `emptySet()`
         * - otherwise -> known lowercased trimmed keys preserving enum membership
         */
        fun parseSurfaces(raw: String?): Set<GlassSurface> {
            if (raw == null) return GlassSurface.entries.toSet()
            if (raw.isBlank()) return emptySet()
            val out = LinkedHashSet<GlassSurface>(GlassSurface.entries.size)
            for (token in raw.split(',')) {
                val parsed = GlassSurface.fromKey(token)
                if (parsed != null) {
                    out.add(parsed)
                }
            }
            return out
        }

        /**
         * Computes a surface fill color + contrasting ink color guaranteed to satisfy [minRatio]
         * worst-case over both `#000000` and `#FFFFFF` backdrops, stepping fill alpha upward if
         * user [tintPercent] alone is too translucent for legible foreground text/icons.
         */
        fun resolveContrastSafeFill(
            baseTintRgb: Int,
            preferredLightInk: Int,
            preferredDarkInk: Int,
            tintPercent: Int,
            minRatio: Double = 4.5,
        ): Pair<Int, Int> {
            val clampedPct = tintPercent.coerceIn(0, 100) / 100f
            var alpha = (0x38 + (clampedPct * (0xDC - 0x38))).roundToInt().coerceIn(0x38, 0xFF)
            while (true) {
                val fill = ColorUtils.setAlphaComponent(baseTintRgb, alpha)
                val ink = pickBestInk(fill, preferredLightInk, preferredDarkInk, minRatio)
                    ?: pickBestInk(fill, Color.WHITE, Color.BLACK, minRatio)
                if (ink != null) {
                    return fill to ink
                }
                if (alpha >= 0xFF) break
                alpha = minOf(0xFF, alpha + 8)
            }
            val opaque = ColorUtils.setAlphaComponent(baseTintRgb, 0xFF)
            val whiteC = ColorUtils.calculateContrast(Color.WHITE, opaque)
            val blackC = ColorUtils.calculateContrast(Color.BLACK, opaque)
            return opaque to if (whiteC >= blackC) Color.WHITE else Color.BLACK
        }

        /**
         * Resolves a contrast-safe background fill color for surfaces whose child text ink
         * is theme-fixed (such as AlertDialog views), stepping fill alpha upward from [minAlpha]
         * until worst-case contrast over `#000000` and `#FFFFFF` meets [minRatio].
         */
        @JvmStatic
        @JvmOverloads
        fun resolveContrastSafeFillForFixedInk(
            baseTintRgb: Int,
            fixedInk: Int,
            tintPercent: Int,
            minRatio: Double = 4.5,
            minAlpha: Int = 0x38,
        ): Int = resolveContrastSafeFillForThreeInks(
            baseTintRgb = baseTintRgb,
            ink1 = fixedInk,
            minRatio1 = minRatio,
            tintPercent = tintPercent,
            minAlpha = minAlpha,
        )

        /** Zero-allocation primitive solver for up to 3 ink contrast constraints. */
        @JvmStatic
        @JvmOverloads
        fun resolveContrastSafeFillForThreeInks(
            baseTintRgb: Int,
            ink1: Int,
            minRatio1: Double,
            ink2: Int = 0,
            minRatio2: Double = 0.0,
            ink3: Int = 0,
            minRatio3: Double = 0.0,
            tintPercent: Int,
            minAlpha: Int = 0x38,
        ): Int {
            val floorAlpha = minAlpha.coerceIn(0x38, 0xFF)
            val clampedPct = tintPercent.coerceIn(0, 100) / 100f
            var alpha = (floorAlpha + (clampedPct * (0xEA - floorAlpha)))
                .roundToInt()
                .coerceIn(floorAlpha, 0xFF)
            while (true) {
                val fill = ColorUtils.setAlphaComponent(baseTintRgb, alpha)
                val ok1 = minRatio1 <= 0.0 || worstCaseContrast(fill, ink1) >= minRatio1
                val ok2 = ok1 &&
                    (minRatio2 <= 0.0 || worstCaseContrast(fill, ink2) >= minRatio2)
                val ok3 = ok2 &&
                    (minRatio3 <= 0.0 || worstCaseContrast(fill, ink3) >= minRatio3)
                if (ok3) {
                    return fill
                }
                if (alpha >= 0xFF) break
                alpha = minOf(0xFF, alpha + 8)
            }
            return ColorUtils.setAlphaComponent(baseTintRgb, 0xFF)
        }

        /**
         * Resolves a contrast-safe fill color satisfying all [fixedInks]/[minRatios] thresholds
         * simultaneously (e.g. primary label, secondary label, and icon) over `#000000` and
         * `#FFFFFF` backdrops, taking the highest required opacity across all inks.
         */
        @JvmStatic
        @JvmOverloads
        fun resolveContrastSafeFillForFixedInks(
            baseTintRgb: Int,
            fixedInks: IntArray,
            minRatios: DoubleArray,
            tintPercent: Int,
            minAlpha: Int = 0x38,
        ): Int {
            val count = minOf(fixedInks.size, minRatios.size)
            val floorAlpha = minAlpha.coerceIn(0x38, 0xFF)
            val clampedPct = tintPercent.coerceIn(0, 100) / 100f
            var alpha = (floorAlpha + (clampedPct * (0xEA - floorAlpha)))
                .roundToInt()
                .coerceIn(floorAlpha, 0xFF)
            while (true) {
                val fill = ColorUtils.setAlphaComponent(baseTintRgb, alpha)
                var allPass = true
                for (i in 0 until count) {
                    if (worstCaseContrast(fill, fixedInks[i]) < minRatios[i]) {
                        allPass = false
                        break
                    }
                }
                if (allPass) {
                    return fill
                }
                if (alpha >= 0xFF) break
                alpha = minOf(0xFF, alpha + 8)
            }
            return ColorUtils.setAlphaComponent(baseTintRgb, 0xFF)
        }

        private fun worstCaseContrast(fillColor: Int, rawInk: Int): Double {
            val fillAlpha = Color.alpha(fillColor)
            val inkAlpha = Color.alpha(rawInk)
            if (fillAlpha >= 0xFE) {
                val opaqueBg = ColorUtils.setAlphaComponent(fillColor, 0xFF)
                val resolvedInk = if (inkAlpha >= 0xFE) {
                    ColorUtils.setAlphaComponent(rawInk, 0xFF)
                } else {
                    ColorUtils.compositeColors(rawInk, opaqueBg)
                }
                return ColorUtils.calculateContrast(resolvedInk, opaqueBg)
            }
            val overBlack = ColorUtils.compositeColors(fillColor, Color.BLACK)
            val overWhite = ColorUtils.compositeColors(fillColor, Color.WHITE)
            val inkOverBlack = if (inkAlpha >= 0xFE) {
                ColorUtils.setAlphaComponent(rawInk, 0xFF)
            } else {
                ColorUtils.compositeColors(rawInk, overBlack)
            }
            val inkOverWhite = if (inkAlpha >= 0xFE) {
                ColorUtils.setAlphaComponent(rawInk, 0xFF)
            } else {
                ColorUtils.compositeColors(rawInk, overWhite)
            }
            return minOf(
                ColorUtils.calculateContrast(inkOverBlack, overBlack),
                ColorUtils.calculateContrast(inkOverWhite, overWhite),
            )
        }

        private fun pickBestInk(
            fillColor: Int,
            lightInk: Int,
            darkInk: Int,
            minRatio: Double,
        ): Int? {
            val lightWorst = worstCaseContrast(fillColor, lightInk)
            val darkWorst = worstCaseContrast(fillColor, darkInk)
            return when {
                lightWorst >= minRatio && darkWorst >= minRatio ->
                    if (lightWorst >= darkWorst) lightInk else darkInk
                lightWorst >= minRatio -> lightInk
                darkWorst >= minRatio -> darkInk
                else -> null
            }
        }
    }
}
