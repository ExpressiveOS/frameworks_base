/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.shared.model

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import com.android.systemui.eos.glass.model.GlassSurface

/** Theme color inputs needed to compute WCAG-safe tile palettes across all QS Studio presets. */
data class EosQsPaletteSpec(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val surfaceBackdrop: Int,
    val surfaceEffect1: Int,
    val surfaceEffect2: Int,
    val surfaceContainerLow: Int,
    val surfaceContainerHigh: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val outlineVariant: Int,
    val isLightTheme: Boolean,
    val pureBlackDark: Boolean,
)

/** Resolved ARGB tile colors and optional architectural outline border. */
data class EosQsResolvedArgb(
    val background: Int,
    val iconBackground: Int,
    val label: Int,
    val secondaryLabel: Int,
    val icon: Int,
    val outline: Int,
    val classicLabel: Int,
    val classicSecondaryLabel: Int,
    val border: Int? = null,
    val borderWidthDp: Float = 0f,
    val iconBadgeBackground: Int = background,
)

/** Pure deterministic WCAG AA contrast solver and Liquid Glass floor resolver for QS presets. */
object EosQsColorTokens {
    const val MIN_TEXT_CONTRAST = 4.5
    const val MIN_ICON_CONTRAST = 3.0
    const val MIN_STROKE_CONTRAST = 3.0
    const val BLUEPRINT_BORDER_DP = 1.5f

    /**
     * Resolves an effective [ExpressiveGlassSpec] for QS tiles.
     * Precedence rule: non-glass fills (`wantsTileGlass == false`) honor global
     * `EOS_GLASS_SURFACES` opt-out cleanly; explicit QS Studio `GLASS` selection
     * (`wantsTileGlass == true`) upgrades `SOLID` to `LIQUID` and activates `QS_TILES`
     * while strictly honoring runtime blur, Battery Saver, Pure Black, and contrast floors.
     */
    fun resolveEffectiveTileGlassSpec(
        repoSpec: ExpressiveGlassSpec,
        wantsTileGlass: Boolean,
    ): ExpressiveGlassSpec {
        if (!wantsTileGlass) return repoSpec
        val withMaterial = if (repoSpec.material != GlassMaterial.SOLID) {
            repoSpec
        } else {
            repoSpec.copy(material = GlassMaterial.LIQUID)
        }
        return withMaterial.copy(
            enabledSurfaces = withMaterial.enabledSurfaces + GlassSurface.QS_TILES,
        )
    }

    fun effectiveBackdropForContrast(bgArgb: Int, panelBackdropArgb: Int): Int {
        val opaquePanel = ColorUtils.setAlphaComponent(panelBackdropArgb, 0xFF)
        return if (Color.alpha(bgArgb) >= 0xFE) {
            ColorUtils.setAlphaComponent(bgArgb, 0xFF)
        } else {
            ColorUtils.compositeColors(bgArgb, opaquePanel)
        }
    }

    fun resolveArgb(
        palette: EosQsPaletteSpec,
        spec: EosQsThemeSpec,
        isActive: Boolean,
        isUnavailable: Boolean,
        isDualTarget: Boolean,
        iconOnly: Boolean,
        isGlassShaderActive: Boolean = true,
    ): EosQsResolvedArgb {
        val opaquePanelBackdrop = ColorUtils.setAlphaComponent(palette.surfaceBackdrop, 0xFF)
        val classicLabel = ensureMultiBackdropContrast(
            preferred = palette.onSurface,
            fallback = palette.onSurface,
            minRatio = MIN_TEXT_CONTRAST,
            backdrops = intArrayOf(opaquePanelBackdrop),
        )
        val classicSecLabel = ensureMultiBackdropContrast(
            preferred = palette.onSurfaceVariant,
            fallback = palette.onSurface,
            minRatio = MIN_TEXT_CONTRAST,
            backdrops = intArrayOf(opaquePanelBackdrop),
        )

        if (isUnavailable) {
            return resolveUnavailable(
                palette = palette,
                spec = spec,
                classicLabel = classicLabel,
                classicSecLabel = classicSecLabel,
            )
        }

        return when (spec.fillStyle) {
            QsFillStyle.OUTLINE -> resolveOutline(
                palette = palette,
                isActive = isActive,
                isDualTarget = isDualTarget,
                iconOnly = iconOnly,
                classicLabel = classicLabel,
                classicSecLabel = classicSecLabel,
            )
            QsFillStyle.TONAL_CONTAINER -> resolveTonal(
                palette = palette,
                preset = spec.preset,
                isActive = isActive,
                isDualTarget = isDualTarget,
                iconOnly = iconOnly,
                classicLabel = classicLabel,
                classicSecLabel = classicSecLabel,
            )
            QsFillStyle.GLASS -> {
                if (!isGlassShaderActive && !palette.pureBlackDark) {
                    resolveGlassTranslucentFallback(
                        palette = palette,
                        isActive = isActive,
                        isDualTarget = isDualTarget,
                        iconOnly = iconOnly,
                        classicLabel = classicLabel,
                        classicSecLabel = classicSecLabel,
                    )
                } else {
                    resolveSolidOrGlassBase(
                        palette = palette,
                        isActive = isActive,
                        isDualTarget = isDualTarget,
                        iconOnly = iconOnly,
                        classicLabel = classicLabel,
                        classicSecLabel = classicSecLabel,
                    )
                }
            }
            QsFillStyle.SOLID_ACCENT -> resolveSolidOrGlassBase(
                palette = palette,
                isActive = isActive,
                isDualTarget = isDualTarget,
                iconOnly = iconOnly,
                classicLabel = classicLabel,
                classicSecLabel = classicSecLabel,
            )
        }
    }

    private fun resolveUnavailable(
        palette: EosQsPaletteSpec,
        spec: EosQsThemeSpec,
        classicLabel: Int,
        classicSecLabel: Int,
    ): EosQsResolvedArgb {
        val baseSurface = if (palette.isLightTheme) {
            palette.surfaceContainerHigh
        } else {
            ColorUtils.blendARGB(palette.surfaceContainerHigh, palette.surfaceBackdrop, 0.4f)
        }
        val (bg, text, sec, icon) = solveTranslucentSurfaceAndInks(
            baseFillRgb = baseSurface,
            initialAlpha = 148,
            preferredText = palette.onSurface,
            preferredSec = palette.onSurfaceVariant,
            preferredIcon = palette.onSurface,
            panelBackdrop = palette.surfaceBackdrop,
            requireDualOpaqueEdges = !palette.pureBlackDark,
        )
        val border = if (spec.fillStyle == QsFillStyle.OUTLINE) {
            ensureStrokeContrast(
                preferred = palette.outlineVariant,
                backdrop = palette.surfaceBackdrop,
                minRatio = MIN_STROKE_CONTRAST,
                fallback = palette.outline,
            )
        } else {
            null
        }
        return EosQsResolvedArgb(
            background = bg,
            iconBackground = bg,
            label = text,
            secondaryLabel = sec,
            icon = icon,
            outline = border ?: palette.outline,
            classicLabel = classicLabel,
            classicSecondaryLabel = classicSecLabel,
            border = border,
            borderWidthDp = if (border != null) BLUEPRINT_BORDER_DP else 0f,
            iconBadgeBackground = bg,
        )
    }

    private fun resolveSolidOrGlassBase(
        palette: EosQsPaletteSpec,
        isActive: Boolean,
        isDualTarget: Boolean,
        iconOnly: Boolean,
        classicLabel: Int,
        classicSecLabel: Int,
    ): EosQsResolvedArgb {
        val bg = when {
            isActive && isDualTarget && !iconOnly -> palette.surfaceEffect1
            isActive -> palette.primary
            else -> palette.surfaceEffect1
        }
        val iconBg = when {
            isActive && isDualTarget && !iconOnly -> palette.primary
            isActive -> palette.primary
            isDualTarget && !iconOnly -> palette.surfaceEffect2
            else -> bg
        }
        val effectiveBg = effectiveBackdropForContrast(bg, palette.surfaceBackdrop)
        val effectiveIconBg = effectiveBackdropForContrast(iconBg, palette.surfaceBackdrop)

        val preferredLabel = if (isActive && (!isDualTarget || iconOnly)) {
            palette.onPrimary
        } else {
            palette.onSurface
        }
        val preferredIcon = if (isActive) palette.onPrimary else palette.onSurface

        val label = ensureMultiBackdropContrast(
            preferredLabel, palette.onSurface, MIN_TEXT_CONTRAST, intArrayOf(effectiveBg),
        )
        val sec = ensureMultiBackdropContrast(
            preferredLabel, palette.onSurface, MIN_TEXT_CONTRAST, intArrayOf(effectiveBg),
        )
        val icon = ensureMultiBackdropContrast(
            preferredIcon, label, MIN_ICON_CONTRAST, intArrayOf(effectiveIconBg),
        )
        val badge = computeDistinctIconBadge(
            tileBg = effectiveBg,
            dualBg = iconBg,
            isDualTarget = isDualTarget,
            iconOnly = iconOnly,
            iconColor = icon,
            palette = palette,
        )

        return EosQsResolvedArgb(
            background = bg,
            iconBackground = iconBg,
            label = label,
            secondaryLabel = sec,
            icon = icon,
            outline = if (isActive) palette.primary else palette.onSurface,
            classicLabel = classicLabel,
            classicSecondaryLabel = classicSecLabel,
            iconBadgeBackground = badge,
        )
    }

    private fun resolveGlassTranslucentFallback(
        palette: EosQsPaletteSpec,
        isActive: Boolean,
        isDualTarget: Boolean,
        iconOnly: Boolean,
        classicLabel: Int,
        classicSecLabel: Int,
    ): EosQsResolvedArgb {
        val baseRgb = when {
            isActive && isDualTarget && !iconOnly -> palette.surfaceContainerHigh
            isActive -> palette.primaryContainer
            else -> palette.surfaceContainerHigh
        }
        val prefInk = if (isActive && (!isDualTarget || iconOnly)) {
            palette.onPrimaryContainer
        } else {
            palette.onSurface
        }
        val (bg, label, sec, rawIcon) = solveTranslucentSurfaceAndInks(
            baseFillRgb = baseRgb,
            initialAlpha = 204,
            preferredText = prefInk,
            preferredSec = prefInk,
            preferredIcon = if (isActive && isDualTarget && !iconOnly) {
                palette.onPrimary
            } else {
                prefInk
            },
            panelBackdrop = palette.surfaceBackdrop,
            requireDualOpaqueEdges = true,
            includeIconOnFill = !(isActive && isDualTarget && !iconOnly),
        )
        val iconBg = when {
            isActive && isDualTarget && !iconOnly -> palette.primary
            isDualTarget && !iconOnly -> palette.surfaceEffect2
            else -> bg
        }
        val effectiveIconBg = effectiveBackdropForContrast(iconBg, palette.surfaceBackdrop)
        val icon = if (isDualTarget && !iconOnly) {
            ensureMultiBackdropContrast(
                preferred = if (isActive) palette.onPrimary else palette.onSurface,
                fallback = label,
                minRatio = MIN_ICON_CONTRAST,
                backdrops = intArrayOf(effectiveIconBg),
            )
        } else {
            rawIcon
        }
        val badge = computeDistinctIconBadge(
            tileBg = effectiveBackdropForContrast(bg, palette.surfaceBackdrop),
            dualBg = iconBg,
            isDualTarget = isDualTarget,
            iconOnly = iconOnly,
            iconColor = icon,
            palette = palette,
        )
        return EosQsResolvedArgb(
            background = bg,
            iconBackground = iconBg,
            label = label,
            secondaryLabel = sec,
            icon = icon,
            outline = if (isActive) palette.primary else palette.onSurface,
            classicLabel = classicLabel,
            classicSecondaryLabel = classicSecLabel,
            iconBadgeBackground = badge,
        )
    }

    private fun resolveTonal(
        palette: EosQsPaletteSpec,
        preset: EosQsPreset,
        isActive: Boolean,
        isDualTarget: Boolean,
        iconOnly: Boolean,
        classicLabel: Int,
        classicSecLabel: Int,
    ): EosQsResolvedArgb {
        val useSoftTonal = preset == EosQsPreset.SOFT_TONAL
        val inactiveBg = if (palette.pureBlackDark) {
            palette.surfaceContainerHigh
        } else if (useSoftTonal) {
            palette.surfaceContainerLow
        } else {
            palette.surfaceContainerHigh
        }
        val activeSurface = if (useSoftTonal) {
            palette.secondaryContainer
        } else {
            palette.primaryContainer
        }
        val activeInk = if (useSoftTonal) {
            palette.onSecondaryContainer
        } else {
            palette.onPrimaryContainer
        }

        val bg = when {
            isActive && isDualTarget && !iconOnly -> inactiveBg
            isActive -> activeSurface
            else -> inactiveBg
        }
        val iconBg = when {
            isActive && isDualTarget && !iconOnly -> palette.primary
            isActive -> activeSurface
            isDualTarget && !iconOnly -> palette.surfaceEffect2
            else -> bg
        }

        val effectiveBg = effectiveBackdropForContrast(bg, palette.surfaceBackdrop)
        val effectiveIconBg = effectiveBackdropForContrast(iconBg, palette.surfaceBackdrop)

        val prefLabel = if (isActive && (!isDualTarget || iconOnly)) {
            activeInk
        } else {
            palette.onSurface
        }
        val prefSec = if (isActive && (!isDualTarget || iconOnly)) {
            activeInk
        } else {
            palette.onSurfaceVariant
        }
        val prefIcon = if (isActive && isDualTarget && !iconOnly) {
            palette.onPrimary
        } else if (isActive) {
            activeInk
        } else {
            palette.onSurface
        }

        val label = ensureMultiBackdropContrast(
            prefLabel, palette.onSurface, MIN_TEXT_CONTRAST, intArrayOf(effectiveBg),
        )
        val sec = ensureMultiBackdropContrast(
            prefSec, palette.onSurface, MIN_TEXT_CONTRAST, intArrayOf(effectiveBg),
        )
        val icon = ensureMultiBackdropContrast(
            prefIcon, label, MIN_ICON_CONTRAST, intArrayOf(effectiveIconBg),
        )
        val badge = computeDistinctIconBadge(
            tileBg = effectiveBg,
            dualBg = iconBg,
            isDualTarget = isDualTarget,
            iconOnly = iconOnly,
            iconColor = icon,
            palette = palette,
        )

        return EosQsResolvedArgb(
            background = bg,
            iconBackground = iconBg,
            label = label,
            secondaryLabel = sec,
            icon = icon,
            outline = if (isActive) palette.primary else palette.onSurface,
            classicLabel = classicLabel,
            classicSecondaryLabel = classicSecLabel,
            iconBadgeBackground = badge,
        )
    }

    private fun resolveOutline(
        palette: EosQsPaletteSpec,
        isActive: Boolean,
        isDualTarget: Boolean,
        iconOnly: Boolean,
        classicLabel: Int,
        classicSecLabel: Int,
    ): EosQsResolvedArgb {
        val baseRgb = if (isActive) {
            ColorUtils.blendARGB(palette.surfaceBackdrop, palette.primary, 0.18f)
        } else {
            ColorUtils.blendARGB(palette.surfaceBackdrop, palette.surfaceContainerLow, 0.7f)
        }
        val (bg, label, sec, rawIcon) = solveTranslucentSurfaceAndInks(
            baseFillRgb = baseRgb,
            initialAlpha = 160,
            preferredText = palette.onSurface,
            preferredSec = palette.onSurfaceVariant,
            preferredIcon = if (isActive) palette.primary else palette.onSurface,
            panelBackdrop = palette.surfaceBackdrop,
            requireDualOpaqueEdges = !palette.pureBlackDark,
        )
        val iconBg = if (isActive && isDualTarget && !iconOnly) {
            ColorUtils.blendARGB(palette.surfaceBackdrop, palette.primary, 0.28f).let {
                ColorUtils.setAlphaComponent(it, Color.alpha(bg).coerceAtLeast(176))
            }
        } else {
            bg
        }
        val icon = if (isActive && isDualTarget && !iconOnly) {
            val iconBackdrops = if (palette.pureBlackDark) {
                intArrayOf(effectiveBackdropForContrast(iconBg, palette.surfaceBackdrop))
            } else {
                intArrayOf(
                    effectiveBackdropForContrast(iconBg, palette.surfaceBackdrop),
                    ColorUtils.compositeColors(iconBg, Color.BLACK),
                    ColorUtils.compositeColors(iconBg, Color.WHITE),
                )
            }
            ensureMultiBackdropContrast(
                preferred = palette.primary,
                fallback = label,
                minRatio = MIN_ICON_CONTRAST,
                backdrops = iconBackdrops,
            )
        } else {
            rawIcon
        }

        val border = if (isActive) {
            ensureStrokeContrast(
                preferred = palette.primary,
                backdrop = palette.surfaceBackdrop,
                minRatio = MIN_STROKE_CONTRAST,
                fallback = palette.onSurface,
            )
        } else {
            ensureStrokeContrast(
                preferred = palette.outlineVariant,
                backdrop = palette.surfaceBackdrop,
                minRatio = MIN_STROKE_CONTRAST,
                fallback = palette.outline,
            )
        }
        val badge = computeDistinctIconBadge(
            tileBg = effectiveBackdropForContrast(bg, palette.surfaceBackdrop),
            dualBg = iconBg,
            isDualTarget = isDualTarget,
            iconOnly = iconOnly,
            iconColor = icon,
            palette = palette,
        )

        return EosQsResolvedArgb(
            background = bg,
            iconBackground = iconBg,
            label = label,
            secondaryLabel = sec,
            icon = icon,
            outline = border,
            classicLabel = classicLabel,
            classicSecondaryLabel = classicSecLabel,
            border = border,
            borderWidthDp = BLUEPRINT_BORDER_DP,
            iconBadgeBackground = badge,
        )
    }

    private data class TranslucentTuple(
        val fill: Int,
        val label: Int,
        val secondaryLabel: Int,
        val icon: Int,
    )

    /**
     * Resolves a translucent ARGB fill (`alpha < 0xFF` when possible) while increasing fill opacity
     * until primary label, secondary label, and icon pass WCAG contrast against the panel backdrop
     * as well as worst-case black (`#000000`) and white (`#FFFFFF`) underlying wallpapers.
     */
    private fun solveTranslucentSurfaceAndInks(
        baseFillRgb: Int,
        initialAlpha: Int,
        preferredText: Int,
        preferredSec: Int,
        preferredIcon: Int,
        panelBackdrop: Int,
        requireDualOpaqueEdges: Boolean,
        includeIconOnFill: Boolean = true,
    ): TranslucentTuple {
        val opaqueRgb = ColorUtils.setAlphaComponent(baseFillRgb, 0xFF)
        var alpha = if (requireDualOpaqueEdges) initialAlpha.coerceIn(120, 255) else 255
        while (alpha <= 255) {
            val candidateFill = ColorUtils.setAlphaComponent(opaqueRgb, alpha)
            val panelComposite = effectiveBackdropForContrast(candidateFill, panelBackdrop)
            val backdrops = if (requireDualOpaqueEdges && alpha < 0xFE) {
                intArrayOf(
                    panelComposite,
                    ColorUtils.compositeColors(candidateFill, Color.BLACK),
                    ColorUtils.compositeColors(candidateFill, Color.WHITE),
                )
            } else {
                intArrayOf(panelComposite)
            }
            val label = bestMultiBackdropInkOrNull(
                preferred = preferredText,
                fallback = preferredText,
                minRatio = MIN_TEXT_CONTRAST,
                backdrops = backdrops,
            )
            val sec = bestMultiBackdropInkOrNull(
                preferred = preferredSec,
                fallback = preferredText,
                minRatio = MIN_TEXT_CONTRAST,
                backdrops = backdrops,
            )
            val icon = if (includeIconOnFill) {
                bestMultiBackdropInkOrNull(
                    preferred = preferredIcon,
                    fallback = label ?: preferredText,
                    minRatio = MIN_ICON_CONTRAST,
                    backdrops = backdrops,
                )
            } else {
                preferredIcon
            }
            if (label != null && sec != null && icon != null) {
                return TranslucentTuple(candidateFill, label, sec, icon)
            }
            if (alpha >= 255) break
            alpha = (alpha + 8).coerceAtMost(255)
        }
        val opaquePanel = effectiveBackdropForContrast(opaqueRgb, panelBackdrop)
        val label = ensureMultiBackdropContrast(
            preferredText, preferredText, MIN_TEXT_CONTRAST, intArrayOf(opaquePanel),
        )
        val sec = ensureMultiBackdropContrast(
            preferredSec, label, MIN_TEXT_CONTRAST, intArrayOf(opaquePanel),
        )
        val icon = ensureMultiBackdropContrast(
            preferredIcon, label, MIN_ICON_CONTRAST, intArrayOf(opaquePanel),
        )
        return TranslucentTuple(opaqueRgb, label, sec, icon)
    }

    private fun bestMultiBackdropInkOrNull(
        preferred: Int,
        fallback: Int,
        minRatio: Double,
        backdrops: IntArray,
    ): Int? {
        val candidates = intArrayOf(preferred, fallback, Color.WHITE, Color.BLACK)
        for (c in candidates) {
            if (backdrops.all { compositeContrast(c, it) >= minRatio }) {
                return c
            }
        }
        return null
    }

    private fun ensureMultiBackdropContrast(
        preferred: Int,
        fallback: Int,
        minRatio: Double,
        backdrops: IntArray,
    ): Int {
        bestMultiBackdropInkOrNull(preferred, fallback, minRatio, backdrops)?.let { return it }
        var best = Color.WHITE
        var bestMin = -1.0
        for (c in intArrayOf(preferred, fallback, Color.WHITE, Color.BLACK)) {
            val minC = backdrops.minOf { compositeContrast(c, it) }
            if (minC > bestMin) {
                bestMin = minC
                best = c
            }
        }
        return best
    }

    private fun computeDistinctIconBadge(
        tileBg: Int,
        dualBg: Int,
        isDualTarget: Boolean,
        iconOnly: Boolean,
        iconColor: Int,
        palette: EosQsPaletteSpec,
    ): Int {
        if (isDualTarget && !iconOnly) return dualBg
        val target = if (ColorUtils.calculateLuminance(tileBg) > 0.45) {
            Color.BLACK
        } else {
            Color.WHITE
        }
        val subtle = ColorUtils.blendARGB(tileBg, target, 0.14f)
        val opaqueSubtle = ColorUtils.setAlphaComponent(subtle, 0xFF)
        return if (ColorUtils.calculateContrast(iconColor, opaqueSubtle) >= MIN_ICON_CONTRAST) {
            opaqueSubtle
        } else {
            val opaquePanel = ColorUtils.setAlphaComponent(palette.surfaceBackdrop, 0xFF)
            val alt = ColorUtils.setAlphaComponent(
                ColorUtils.blendARGB(tileBg, opaquePanel, 0.2f),
                0xFF,
            )
            if (ColorUtils.calculateContrast(iconColor, alt) >= MIN_ICON_CONTRAST) alt else tileBg
        }
    }

    private fun ensureStrokeContrast(
        preferred: Int,
        backdrop: Int,
        minRatio: Double,
        fallback: Int,
    ): Int {
        val opaqueBg = ColorUtils.setAlphaComponent(backdrop, 0xFF)
        val opaquePref = ColorUtils.setAlphaComponent(preferred, 0xFF)
        if (ColorUtils.calculateContrast(opaquePref, opaqueBg) >= minRatio) return opaquePref
        val opaqueFallback = ColorUtils.setAlphaComponent(fallback, 0xFF)
        if (ColorUtils.calculateContrast(opaqueFallback, opaqueBg) >= minRatio) {
            return opaqueFallback
        }
        val target = if (
            ColorUtils.calculateContrast(Color.WHITE, opaqueBg) >=
            ColorUtils.calculateContrast(Color.BLACK, opaqueBg)
        ) {
            Color.WHITE
        } else {
            Color.BLACK
        }
        for (step in 1..10) {
            val blended = ColorUtils.blendARGB(opaqueFallback, target, step / 10f)
            if (ColorUtils.calculateContrast(blended, opaqueBg) >= minRatio) return blended
        }
        return target
    }

    private fun compositeContrast(fg: Int, opaqueBg: Int): Double {
        val safeOpaqueBg = ColorUtils.setAlphaComponent(opaqueBg, 0xFF)
        val resolvedFg = if (Color.alpha(fg) >= 0xFE) {
            ColorUtils.setAlphaComponent(fg, 0xFF)
        } else {
            ColorUtils.compositeColors(fg, safeOpaqueBg)
        }
        return ColorUtils.calculateContrast(resolvedFg, safeOpaqueBg)
    }
}
