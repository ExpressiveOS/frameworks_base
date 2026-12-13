/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.ui

import android.graphics.Paint
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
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
import com.android.systemui.eos.glass.model.GlassSurface

val LocalExpressiveGlassRepository = staticCompositionLocalOf<ExpressiveGlassRepository?> {
    ExpressiveGlassRepository.getOrNull()
}

val LocalGlassLightTiltTracker = staticCompositionLocalOf<GlassLightTiltTracker?> {
    GlassLightTiltTracker.getOrNull()
}

/**
 * Applies clean-room Expressive Liquid Glass optics to a Compose surface:
 * - reads [GlassLightTiltTracker.lightDirection] strictly inside [drawWithContent] (zero 30Hz
 *   recomposition across QS tiles),
 * - paints translucent surface tint behind content so labels/icons preserve legibility, and
 * - renders AGSL bevel specular rim, dispersion, and passive pointer touch glow over content.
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
): Modifier {
    if (repository == null) return this

    val spec by repository.spec.collectAsState()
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

    var touchX by remember { mutableFloatStateOf(0f) }
    var touchY by remember { mutableFloatStateOf(0f) }
    var touchTargetAlpha by remember { mutableFloatStateOf(0f) }
    val touchAlpha by animateFloatAsState(
        targetValue = if (spec.touchGlowEnabled) touchTargetAlpha else 0f,
        animationSpec = if (spec.animationsEnabled) tween(durationMillis = 180) else snap(),
        label = "ExpressiveGlassTouchGlow",
    )

    val renderer = remember { GlassShaderRenderer() }
    val backdropTintPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }

    val touchModifier = if (spec.touchGlowEnabled) {
        Modifier.pointerInput(surface) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val first = event.changes.firstOrNull()
                    if (first != null) {
                        when (event.type) {
                            PointerEventType.Press, PointerEventType.Move -> {
                                touchX = first.position.x
                                touchY = first.position.y
                                touchTargetAlpha = if (first.pressed) 1f else 0f
                            }
                            PointerEventType.Release, PointerEventType.Exit -> {
                                touchTargetAlpha = 0f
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

            // Paint surface tint behind child content so foreground icons/text stay high-contrast.
            val backTintAlpha = (spec.effectiveTintFraction * 0.14f).coerceIn(0f, 0.24f)
            if (backTintAlpha > 0.002f) {
                val baseColor = if (isLightTheme) {
                    Color(0.96f, 0.98f, 1.0f, backTintAlpha)
                } else {
                    Color(0.14f, 0.16f, 0.22f, backTintAlpha)
                }
                backdropTintPaint.color = baseColor.toArgb()
                val avgR = ((rTL + rTR + rBR + rBL) * 0.25f)
                    .coerceIn(0f, 0.5f * minOf(size.width, size.height))
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawRoundRect(
                        0f,
                        0f,
                        size.width,
                        size.height,
                        avgR,
                        avgR,
                        backdropTintPaint,
                    )
                }
            }

            drawContent()

            val lightDir = lightDirState?.value ?: ExpressiveGlassShader.DEFAULT_LIGHT_DIR
            drawIntoCanvas { canvas ->
                renderer.draw(
                    canvas = canvas.nativeCanvas,
                    width = size.width,
                    height = size.height,
                    radiusTopLeft = rTL,
                    radiusTopRight = rTR,
                    radiusBottomRight = rBR,
                    radiusBottomLeft = rBL,
                    spec = spec,
                    density = density,
                    lightDirX = lightDir.x,
                    lightDirY = lightDir.y,
                    touchX = touchX,
                    touchY = touchY,
                    touchAlpha = touchAlpha,
                    isLightTheme = isLightTheme,
                    tintOverlayAlphaOverride = 0f,
                )
            }
        }
}
