/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

val LocalExpressiveGlassRepository = staticCompositionLocalOf<ExpressiveGlassRepository?> {
    ExpressiveGlassRepository.getOrNull()
}

val LocalGlassLightTiltTracker = staticCompositionLocalOf<GlassLightTiltTracker?> {
    GlassLightTiltTracker.getOrNull()
}

private class GlassTouchState {
    var x: Float by mutableFloatStateOf(0f)
    var y: Float by mutableFloatStateOf(0f)
}

private fun launchTouchAlpha(
    scope: CoroutineScope,
    anim: Animatable<Float, AnimationVector1D>,
    target: Float,
    animate: Boolean,
    durationMs: Int,
) {
    if (anim.targetValue == target) return
    scope.launch {
        if (animate) {
            anim.animateTo(target, tween(durationMillis = durationMs))
        } else {
            anim.snapTo(target)
        }
    }
}

/**
 * Adjusts a QS tile background fill color cleanly under active Liquid/Frosted Glass while
 * guaranteeing strict WCAG AA (`>= 4.5:1`) for [labelColor] and [secondaryLabelColor] plus
 * `>= 3.0:1` for [iconColor] (when drawn on the tile surface) over light and dark backdrops,
 * leaving `SOLID` and near-transparent animating states untouched.
 */
fun resolveQsTileGlassColor(
    baseColor: Color,
    labelColor: Color,
    secondaryLabelColor: Color = labelColor,
    iconColor: Color = labelColor,
    spec: ExpressiveGlassSpec,
    includeIconContrast: Boolean = true,
): Color {
    if (!spec.isSurfaceActive(GlassSurface.QS_TILES) || baseColor.alpha < 0.05f) {
        return baseColor
    }
    val inks = if (includeIconContrast) {
        intArrayOf(labelColor.toArgb(), secondaryLabelColor.toArgb(), iconColor.toArgb())
    } else {
        intArrayOf(labelColor.toArgb(), secondaryLabelColor.toArgb())
    }
    val ratios = if (includeIconContrast) {
        doubleArrayOf(4.5, 4.5, 3.0)
    } else {
        doubleArrayOf(4.5, 4.5)
    }
    val safeArgb = ExpressiveGlassSpec.resolveContrastSafeFillForFixedInks(
        baseTintRgb = baseColor.toArgb(),
        fixedInks = inks,
        minRatios = ratios,
        tintPercent = spec.tint,
        minAlpha = 0x8C,
    )
    val resolvedAlpha = (Color(safeArgb).alpha * baseColor.alpha).coerceIn(0f, 1f)
    return baseColor.copy(alpha = resolvedAlpha)
}

internal const val MAX_COMPOSE_RIM_DP = 10f

internal fun resolveComposeGlassBackTintAlpha(
    surface: GlassSurface,
    spec: ExpressiveGlassSpec,
    applyBackdropTint: Boolean = surface != GlassSurface.QS_TILES,
): Float {
    if (!applyBackdropTint) return 0f
    return (spec.effectiveTintFraction * 0.14f).coerceIn(0f, 0.24f)
}

internal fun drawComposeGlassBackdrop(
    canvas: Canvas,
    width: Float,
    height: Float,
    radiusTopLeft: Float,
    radiusTopRight: Float,
    radiusBottomRight: Float,
    radiusBottomLeft: Float,
    surface: GlassSurface,
    spec: ExpressiveGlassSpec,
    density: Float,
    lightDir: Offset,
    touchX: Float,
    touchY: Float,
    touchAlpha: Float,
    isLightTheme: Boolean,
    applyBackdropTint: Boolean,
    renderer: GlassShaderRenderer,
    backdropTintPaint: Paint,
    backdropRectF: RectF,
) {
    val backTintAlpha = resolveComposeGlassBackTintAlpha(surface, spec, applyBackdropTint)
    if (backTintAlpha > 0.002f) {
        val baseColor = if (isLightTheme) {
            Color(0.96f, 0.98f, 1.0f, backTintAlpha)
        } else {
            Color(0.14f, 0.16f, 0.22f, backTintAlpha)
        }
        backdropTintPaint.color = baseColor.toArgb()
        val avgR = ((radiusTopLeft + radiusTopRight + radiusBottomRight + radiusBottomLeft) * 0.25f)
            .coerceIn(0f, 0.5f * minOf(width, height))
        backdropRectF.set(0f, 0f, width, height)
        canvas.drawRoundRect(backdropRectF, avgR, avgR, backdropTintPaint)
    }

    val maxComposeRimPx = (MAX_COMPOSE_RIM_DP * density).coerceAtLeast(1f)
    renderer.draw(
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
        tintOverlayAlphaOverride = 0f,
        maxRimWidthPx = maxComposeRimPx,
    )
}

/**
 * Applies clean-room Expressive Liquid Glass optics to a Compose surface:
 * - reads tilt direction and animated touch glow strictly inside [drawWithContent] (zero Compose
 *   recomposition during 30Hz sensor tilt or pointer press/release),
 * - draws AGSL bevel specular rim (clamped to `<= 10dp`) and optional surface tint strictly
 *   behind child [drawContent] so foreground icons and labels preserve razor-sharp contrast
 *   (with [GlassSurface.QS_TILES] skipping redundant back tint over `resolveQsTileGlassColor`).
 */
@Composable
fun Modifier.expressiveGlass(
    surface: GlassSurface,
    shape: Shape,
    repository: ExpressiveGlassRepository? =
        LocalExpressiveGlassRepository.current ?: ExpressiveGlassRepository.getOrNull(),
    tiltTracker: GlassLightTiltTracker? =
        LocalGlassLightTiltTracker.current ?: GlassLightTiltTracker.getOrNull(),
    isLightTheme: Boolean = !isSystemInDarkTheme(),
    cornerRadiusFallbackPx: Float = 0f,
    applyBackdropTint: Boolean = surface != GlassSurface.QS_TILES,
    specOverride: ExpressiveGlassSpec? = null,
): Modifier {
    if (repository == null && specOverride == null) return this
    val repoSpec = repository?.spec?.collectAsState()?.value
    val spec = specOverride ?: repoSpec ?: return this
    val active = spec.isSurfaceActive(surface)

    val token = remember { Any() }
    DisposableEffect(tiltTracker, active, spec.tiltEnabled) {
        if (active && spec.tiltEnabled && tiltTracker != null) {
            tiltTracker.onSurfaceShown(token)
        } else {
            tiltTracker?.onSurfaceHidden(token)
        }
        onDispose {
            tiltTracker?.onSurfaceHidden(token)
        }
    }

    if (!active) return this

    val lightDirState = if (tiltTracker != null && spec.tiltEnabled) {
        tiltTracker.lightDirection.collectAsState()
    } else {
        null
    }

    val touchScope = rememberCoroutineScope()
    val touchState = remember { GlassTouchState() }
    val touchAlphaAnim = remember { Animatable(0f) }

    val renderer = remember { GlassShaderRenderer() }
    val backdropTintPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val backdropRectF = remember { RectF() }

    val touchModifier = if (spec.touchGlowEnabled) {
        Modifier.pointerInput(surface, spec.animationsEnabled) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val first = event.changes.firstOrNull()
                    if (first != null) {
                        when (event.type) {
                            PointerEventType.Press, PointerEventType.Move -> {
                                touchState.x = first.position.x
                                touchState.y = first.position.y
                                launchTouchAlpha(
                                    scope = touchScope,
                                    anim = touchAlphaAnim,
                                    target = if (first.pressed) 1f else 0f,
                                    animate = spec.animationsEnabled,
                                    durationMs = if (first.pressed) 90 else 180,
                                )
                            }
                            PointerEventType.Release, PointerEventType.Exit -> {
                                launchTouchAlpha(
                                    scope = touchScope,
                                    anim = touchAlphaAnim,
                                    target = 0f,
                                    animate = spec.animationsEnabled,
                                    durationMs = 180,
                                )
                            }
                        }
                    }
                }
            }
        }
    } else {
        Modifier
    }

    return this
        .then(touchModifier)
        .drawWithContent {
            val rTL: Float
            val rTR: Float
            val rBR: Float
            val rBL: Float
            if (shape is CornerBasedShape) {
                rTL = shape.topStart.toPx(size, this)
                rTR = shape.topEnd.toPx(size, this)
                rBR = shape.bottomEnd.toPx(size, this)
                rBL = shape.bottomStart.toPx(size, this)
            } else {
                when (val outline = shape.createOutline(size, layoutDirection, this)) {
                    is Outline.Rounded -> {
                        rTL = outline.roundRect.topLeftCornerRadius.x
                        rTR = outline.roundRect.topRightCornerRadius.x
                        rBR = outline.roundRect.bottomRightCornerRadius.x
                        rBL = outline.roundRect.bottomLeftCornerRadius.x
                    }
                    is Outline.Rectangle -> {
                        rTL = 0f
                        rTR = 0f
                        rBR = 0f
                        rBL = 0f
                    }
                    is Outline.Generic -> {
                        rTL = cornerRadiusFallbackPx
                        rTR = cornerRadiusFallbackPx
                        rBR = cornerRadiusFallbackPx
                        rBL = cornerRadiusFallbackPx
                    }
                }
            }

            val lightDir = lightDirState?.value ?: ExpressiveGlassShader.DEFAULT_LIGHT_DIR
            val currentTouchAlpha = if (spec.touchGlowEnabled) touchAlphaAnim.value else 0f
            drawIntoCanvas { canvas ->
                drawComposeGlassBackdrop(
                    canvas = canvas.nativeCanvas,
                    width = size.width,
                    height = size.height,
                    radiusTopLeft = rTL,
                    radiusTopRight = rTR,
                    radiusBottomRight = rBR,
                    radiusBottomLeft = rBL,
                    surface = surface,
                    spec = spec,
                    density = density,
                    lightDir = lightDir,
                    touchX = touchState.x,
                    touchY = touchState.y,
                    touchAlpha = currentTouchAlpha,
                    isLightTheme = isLightTheme,
                    applyBackdropTint = applyBackdropTint,
                    renderer = renderer,
                    backdropTintPaint = backdropTintPaint,
                    backdropRectF = backdropRectF,
                )
            }

            drawContent()
        }
}
