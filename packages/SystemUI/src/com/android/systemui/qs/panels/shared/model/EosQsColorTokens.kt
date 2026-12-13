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
)

/** Pure deterministic WCAG AA contrast solver and Liquid Glass floor resolver for QS presets. */
object EosQsColorTokens {
    const val MIN_TEXT_CONTRAST = 4.5
    const val MIN_ICON_CONTRAST = 3.0
    const val MIN_STROKE_CONTRAST = 3.0
    const val BLUEPRINT_BORDER_DP = 1.5f

    /**
     * Resolves an effective [ExpressiveGlassSpec] for QS tiles. When QS Studio selects
     * `LIQUID_GLASS` or [QsFillStyle.GLASS], upgrades `SOLID` to `LIQUID` while strictly
     * preserving power, blur, Pure Black OLED, and high-contrast runtime gates.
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
    ): EosQsResolvedArgb {
        val classicLabel = ensureContrast(
            preferred = palette.onSurface,
            backdrop = palette.surfaceBackdrop,
            minRatio = MIN_TEXT_CONTRAST,
            fallback = palette.onSurface,
        )
        val classicSecLabel = ensureContrast(
            preferred = palette.onSurfaceVariant,
            backdrop = palette.surfaceBackdrop,
            minRatio = MIN_TEXT_CONTRAST,
            fallback = palette.onSurface,
        )

        if (isUnavailable) {
            val bg = ColorUtils.setAlphaComponent(palette.surfaceContainerHigh, 107)
            val effectiveBg = effectiveBackdropForContrast(bg, palette.surfaceBackdrop)
            val dimmedInk = ColorUtils.compositeColors(
                ColorUtils.setAlphaComponent(palette.onSurface, 180),
                effectiveBg,
            )
            val text = ensureContrast(
                preferred = dimmedInk,
                backdrop = effectiveBg,
                minRatio = MIN_TEXT_CONTRAST,
                fallback = palette.onSurface,
            )
            val icon = ensureContrast(
                preferred = dimmedInk,
                backdrop = effectiveBg,
                minRatio = MIN_ICON_CONTRAST,
                fallback = palette.onSurface,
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
                secondaryLabel = text,
                icon = icon,
                outline = border ?: icon,
                classicLabel = classicLabel,
                classicSecondaryLabel = classicSecLabel,
                border = border,
                borderWidthDp = if (border != null) BLUEPRINT_BORDER_DP else 0f,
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
            QsFillStyle.SOLID_ACCENT, QsFillStyle.GLASS -> resolveSolidOrGlassBase(
                palette = palette,
                isActive = isActive,
                isDualTarget = isDualTarget,
                iconOnly = iconOnly,
                classicLabel = classicLabel,
                classicSecLabel = classicSecLabel,
            )
        }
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

        val label = ensureContrast(
            preferredLabel, effectiveBg, MIN_TEXT_CONTRAST, palette.onSurface,
        )
        val sec = ensureContrast(
            preferredLabel, effectiveBg, MIN_TEXT_CONTRAST, palette.onSurface,
        )
        val icon = ensureContrast(preferredIcon, effectiveIconBg, MIN_ICON_CONTRAST, label)

        return EosQsResolvedArgb(
            background = bg,
            iconBackground = iconBg,
            label = label,
            secondaryLabel = sec,
            icon = icon,
            outline = if (isActive) palette.primary else palette.onSurface,
            classicLabel = classicLabel,
            classicSecondaryLabel = classicSecLabel,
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

        val label = ensureContrast(
            prefLabel, effectiveBg, MIN_TEXT_CONTRAST, palette.onSurface,
        )
        val sec = ensureContrast(prefSec, effectiveBg, MIN_TEXT_CONTRAST, palette.onSurface)
        val icon = ensureContrast(prefIcon, effectiveIconBg, MIN_ICON_CONTRAST, label)

        return EosQsResolvedArgb(
            background = bg,
            iconBackground = iconBg,
            label = label,
            secondaryLabel = sec,
            icon = icon,
            outline = if (isActive) palette.primary else palette.onSurface,
            classicLabel = classicLabel,
            classicSecondaryLabel = classicSecLabel,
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
        val bg = if (isActive) {
            ColorUtils.setAlphaComponent(palette.primary, 36)
        } else {
            ColorUtils.setAlphaComponent(palette.surfaceContainerLow, 90)
        }
        val iconBg = if (isActive && isDualTarget && !iconOnly) {
            ColorUtils.setAlphaComponent(palette.primary, 72)
        } else {
            bg
        }
        val effectiveBg = effectiveBackdropForContrast(bg, palette.surfaceBackdrop)
        val effectiveIconBg = effectiveBackdropForContrast(iconBg, palette.surfaceBackdrop)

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

        val label = ensureContrast(palette.onSurface, effectiveBg, MIN_TEXT_CONTRAST, Color.WHITE)
        val sec = ensureContrast(
            palette.onSurfaceVariant,
            effectiveBg,
            MIN_TEXT_CONTRAST,
            palette.onSurface,
        )
        val prefIcon = if (isActive) palette.primary else palette.onSurface
        val icon = ensureContrast(prefIcon, effectiveIconBg, MIN_ICON_CONTRAST, label)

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
        )
    }

    private fun ensureContrast(
        preferred: Int,
        backdrop: Int,
        minRatio: Double,
        fallback: Int,
    ): Int {
        val opaqueBg = ColorUtils.setAlphaComponent(backdrop, 0xFF)
        if (compositeContrast(preferred, opaqueBg) >= minRatio) return preferred
        if (compositeContrast(fallback, opaqueBg) >= minRatio) return fallback
        val whiteC = ColorUtils.calculateContrast(Color.WHITE, opaqueBg)
        val blackC = ColorUtils.calculateContrast(Color.BLACK, opaqueBg)
        return if (whiteC >= blackC) Color.WHITE else Color.BLACK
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
        val resolvedFg = if (Color.alpha(fg) >= 0xFE) {
            ColorUtils.setAlphaComponent(fg, 0xFF)
        } else {
            ColorUtils.compositeColors(fg, opaqueBg)
        }
        return ColorUtils.calculateContrast(resolvedFg, opaqueBg)
    }
}
