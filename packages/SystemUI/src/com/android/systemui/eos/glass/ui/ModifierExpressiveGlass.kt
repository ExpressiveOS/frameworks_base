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
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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
    val safeArgb = ExpressiveGlassSpec.resolveContrastSafeFillForThreeInks(
        baseTintRgb = baseColor.toArgb(),
        ink1 = labelColor.toArgb(),
        minRatio1 = spec.inkContrastRatio(4.5),
        ink2 = secondaryLabelColor.toArgb(),
        minRatio2 = spec.inkContrastRatio(4.5),
        ink3 = iconColor.toArgb(),
        minRatio3 = if (includeIconContrast) spec.inkContrastRatio(3.0) else 0.0,
        tintPercent = spec.tint,
        minAlpha = spec.surfaceMinAlpha(0x8C),
    )
    val resolvedAlpha = ((safeArgb ushr 24) / 255f).coerceIn(0f, 1f)
    return baseColor.copy(alpha = resolvedAlpha)
}

internal const val MAX_COMPOSE_RIM_DP = 3.0f

/**
 * Per-node mutable cache of resolved shape corner radii and Android clip [android.graphics.Path]
 * so steady-state 30Hz tilt updates and touch-glow frames perform zero [Outline], [RoundRect], or
 * [Path] allocations while still tracking animated [RoundedCornerShape] corner states.
 */
internal class GlassShapeClipCache {
    val radii: FloatArray = FloatArray(4)
    var clipPath: android.graphics.Path? = null
        private set

    internal var resolveCountForTest: Int = 0
        private set

    private val scratchComposePath: Path = Path()
    private var hasEntry: Boolean = false
    private var cachedIsRoundedCorner: Boolean = false
    private var cachedShape: Shape? = null
    private var cachedWidth: Float = Float.NaN
    private var cachedHeight: Float = Float.NaN
    private var cachedLayoutDirection: LayoutDirection? = null
    private var cachedDensity: Float = Float.NaN
    private var cachedFontScale: Float = Float.NaN
    private var cachedFallbackPx: Float = Float.NaN
    private var cachedRTL: Float = Float.NaN
    private var cachedRTR: Float = Float.NaN
    private var cachedRBR: Float = Float.NaN
    private var cachedRBL: Float = Float.NaN

    fun resolve(
        shape: Shape,
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
        cornerRadiusFallbackPx: Float,
    ): android.graphics.Path? {
        if (shape is RoundedCornerShape) {
            val topStart = shape.topStart.toPx(size, density)
            val topEnd = shape.topEnd.toPx(size, density)
            val bottomEnd = shape.bottomEnd.toPx(size, density)
            val bottomStart = shape.bottomStart.toPx(size, density)
            val rTL = if (layoutDirection == LayoutDirection.Ltr) topStart else topEnd
            val rTR = if (layoutDirection == LayoutDirection.Ltr) topEnd else topStart
            val rBR = if (layoutDirection == LayoutDirection.Ltr) bottomEnd else bottomStart
            val rBL = if (layoutDirection == LayoutDirection.Ltr) bottomStart else bottomEnd
            if (
                hasEntry &&
                cachedIsRoundedCorner &&
                cachedShape === shape &&
                cachedWidth == size.width &&
                cachedHeight == size.height &&
                cachedRTL == rTL &&
                cachedRTR == rTR &&
                cachedRBR == rBR &&
                cachedRBL == rBL
            ) {
                return clipPath
            }
            resolveCountForTest++
            val resolved = buildRoundedCornerClipPath(
                width = size.width,
                height = size.height,
                rTL = rTL,
                rTR = rTR,
                rBR = rBR,
                rBL = rBL,
                outRadii = radii,
                scratchComposePath = scratchComposePath,
            )
            hasEntry = true
            cachedIsRoundedCorner = true
            cachedShape = shape
            cachedWidth = size.width
            cachedHeight = size.height
            cachedLayoutDirection = layoutDirection
            cachedDensity = density.density
            cachedFontScale = density.fontScale
            cachedFallbackPx = cornerRadiusFallbackPx
            cachedRTL = rTL
            cachedRTR = rTR
            cachedRBR = rBR
            cachedRBL = rBL
            clipPath = resolved
            return resolved
        }

        if (
            hasEntry &&
            !cachedIsRoundedCorner &&
            cachedShape == shape &&
            cachedWidth == size.width &&
            cachedHeight == size.height &&
            cachedLayoutDirection == layoutDirection &&
            cachedDensity == density.density &&
            cachedFontScale == density.fontScale &&
            cachedFallbackPx == cornerRadiusFallbackPx
        ) {
            return clipPath
        }

        resolveCountForTest++
        val resolved = resolveOutlineClipPath(
            shape = shape,
            size = size,
            layoutDirection = layoutDirection,
            density = density,
            cornerRadiusFallbackPx = cornerRadiusFallbackPx,
            outRadii = radii,
            scratchComposePath = scratchComposePath,
        )
        hasEntry = true
        cachedIsRoundedCorner = false
        cachedShape = shape
        cachedWidth = size.width
        cachedHeight = size.height
        cachedLayoutDirection = layoutDirection
        cachedDensity = density.density
        cachedFontScale = density.fontScale
        cachedFallbackPx = cornerRadiusFallbackPx
        cachedRTL = radii[0]
        cachedRTR = radii[1]
        cachedRBR = radii[2]
        cachedRBL = radii[3]
        clipPath = resolved
        return resolved
    }
}

private fun buildRoundedCornerClipPath(
    width: Float,
    height: Float,
    rTL: Float,
    rTR: Float,
    rBR: Float,
    rBL: Float,
    outRadii: FloatArray,
    scratchComposePath: Path,
): android.graphics.Path {
    outRadii[0] = rTL
    outRadii[1] = rTR
    outRadii[2] = rBR
    outRadii[3] = rBL
    scratchComposePath.reset()
    scratchComposePath.addRoundRect(
        RoundRect(
            left = 0f,
            top = 0f,
            right = width,
            bottom = height,
            topLeftCornerRadius = CornerRadius(rTL, rTL),
            topRightCornerRadius = CornerRadius(rTR, rTR),
            bottomRightCornerRadius = CornerRadius(rBR, rBR),
            bottomLeftCornerRadius = CornerRadius(rBL, rBL),
        )
    )
    return scratchComposePath.asAndroidPath()
}

private fun resolveOutlineClipPath(
    shape: Shape,
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
    cornerRadiusFallbackPx: Float,
    outRadii: FloatArray,
    scratchComposePath: Path,
): android.graphics.Path? =
    when (val outline = shape.createOutline(size, layoutDirection, density)) {
        is Outline.Rounded -> {
            outRadii[0] = outline.roundRect.topLeftCornerRadius.x
            outRadii[1] = outline.roundRect.topRightCornerRadius.x
            outRadii[2] = outline.roundRect.bottomRightCornerRadius.x
            outRadii[3] = outline.roundRect.bottomLeftCornerRadius.x
            scratchComposePath.reset()
            scratchComposePath.addRoundRect(outline.roundRect)
            scratchComposePath.asAndroidPath()
        }
        is Outline.Rectangle -> {
            outRadii[0] = 0f
            outRadii[1] = 0f
            outRadii[2] = 0f
            outRadii[3] = 0f
            if (outline.rect.left == 0f &&
                outline.rect.top == 0f &&
                outline.rect.right == size.width &&
                outline.rect.bottom == size.height
            ) {
                null
            } else {
                scratchComposePath.reset()
                scratchComposePath.addRect(outline.rect)
                scratchComposePath.asAndroidPath()
            }
        }
        is Outline.Generic -> {
            val b = outline.path.getBounds()
            val minor = minOf(b.width, b.height).coerceAtLeast(0f)
            val autoR = when {
                cornerRadiusFallbackPx > 0f -> cornerRadiusFallbackPx
                shape is CutCornerShape -> minOf(2f * density.density, minor * 0.1f)
                else -> minor * 0.5f
            }
            outRadii[0] = autoR
            outRadii[1] = autoR
            outRadii[2] = autoR
            outRadii[3] = autoR
            scratchComposePath.reset()
            scratchComposePath.addPath(outline.path)
            scratchComposePath.asAndroidPath()
        }
    }

internal fun resolveShapeRadiiAndClipPath(
    shape: Shape,
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
    cornerRadiusFallbackPx: Float,
    outRadii: FloatArray,
    scratchComposePath: Path,
): android.graphics.Path? {
    if (shape is RoundedCornerShape) {
        val topStart = shape.topStart.toPx(size, density)
        val topEnd = shape.topEnd.toPx(size, density)
        val bottomEnd = shape.bottomEnd.toPx(size, density)
        val bottomStart = shape.bottomStart.toPx(size, density)
        val rTL = if (layoutDirection == LayoutDirection.Ltr) topStart else topEnd
        val rTR = if (layoutDirection == LayoutDirection.Ltr) topEnd else topStart
        val rBR = if (layoutDirection == LayoutDirection.Ltr) bottomEnd else bottomStart
        val rBL = if (layoutDirection == LayoutDirection.Ltr) bottomStart else bottomEnd
        return buildRoundedCornerClipPath(
            width = size.width,
            height = size.height,
            rTL = rTL,
            rTR = rTR,
            rBR = rBR,
            rBL = rBL,
            outRadii = outRadii,
            scratchComposePath = scratchComposePath,
        )
    }
    return resolveOutlineClipPath(
        shape = shape,
        size = size,
        layoutDirection = layoutDirection,
        density = density,
        cornerRadiusFallbackPx = cornerRadiusFallbackPx,
        outRadii = outRadii,
        scratchComposePath = scratchComposePath,
    )
}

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
    cornerRadiusFallbackProvider: (() -> Float)? = null,
): Modifier {
    if (repository == null && specOverride == null) return this
    val repoSpec = repository?.spec?.collectAsState()?.value
    val spec = specOverride ?: repoSpec ?: return this
    val active = spec.isSurfaceActive(surface)

    val ownsTiltToken =
        surface != GlassSurface.QS_TILES && surface != GlassSurface.SHADE_NOTIFICATIONS
    val token = remember { Any() }
    DisposableEffect(tiltTracker, active, spec.tiltEnabled, ownsTiltToken) {
        if (ownsTiltToken && active && spec.tiltEnabled && tiltTracker != null) {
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
    val shapeClipCache = remember { GlassShapeClipCache() }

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
            if (!active) {
                drawContent()
                return@drawWithContent
            }
            val effectiveFallbackPx = if (
                shape !is RoundedCornerShape && cornerRadiusFallbackProvider != null
            ) {
                cornerRadiusFallbackProvider()
            } else {
                cornerRadiusFallbackPx
            }
            val clipPath = shapeClipCache.resolve(
                shape = shape,
                size = size,
                layoutDirection = layoutDirection,
                density = this,
                cornerRadiusFallbackPx = effectiveFallbackPx,
            )
            val radii = shapeClipCache.radii

            val lightDir = lightDirState?.value ?: ExpressiveGlassShader.DEFAULT_LIGHT_DIR
            val currentTouchAlpha = if (spec.touchGlowEnabled) touchAlphaAnim.value else 0f
            drawIntoCanvas { canvas ->
                val nativeCanvas = canvas.nativeCanvas
                val save = nativeCanvas.save()
                if (clipPath != null) {
                    nativeCanvas.clipPath(clipPath)
                }
                try {
                    drawComposeGlassBackdrop(
                        canvas = nativeCanvas,
                        width = size.width,
                        height = size.height,
                        radiusTopLeft = radii[0],
                        radiusTopRight = radii[1],
                        radiusBottomRight = radii[2],
                        radiusBottomLeft = radii[3],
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
                } finally {
                    nativeCanvas.restoreToCount(save)
                }
            }

            drawContent()
        }
}
