/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.ui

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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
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
 * Applies clean-room Expressive Liquid Glass AGSL specular rim, refraction highlights, optional
 * chromatic prism dispersion, gravity-tilt reactive lighting, and non-consuming pointer touch glow.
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

    val lightDir = if (tiltTracker != null && spec.tiltEnabled) {
        tiltTracker.lightDirection.collectAsState().value
    } else {
        ExpressiveGlassShader.DEFAULT_LIGHT_DIR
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
            drawContent()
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
                    lightDir = lightDir,
                    touchX = touchX,
                    touchY = touchY,
                    touchAlpha = touchAlpha,
                    isLightTheme = isLightTheme,
                )
            }
        }
}

