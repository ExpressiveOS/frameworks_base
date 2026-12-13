/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.geometry.Offset
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import java.util.function.Consumer

/**
 * Attaches a zero-allocation AGSL glass rim overlay drawable (rim-only, `tint = 0` over content)
 * and optional intra-window [View.setBackdropRenderEffect] to any Android [View] surface without
 * altering existing background drawable types or click/touch routing.
 */
class ViewGlassBinder private constructor(
    private val targetView: View,
    private val surface: GlassSurface,
    private val cornerRadiiProvider: () -> FloatArray,
    private val contentInsetsProvider: (() -> Rect?)?,
    private val applyIntraWindowBackdropBlur: Boolean,
    private val baseIntraBlurRadiusPx: Int,
    private val onSpecChangedCallback: ((ExpressiveGlassSpec) -> Unit)?,
) {
    private val repository: ExpressiveGlassRepository? = ExpressiveGlassRepository.getOrNull()
    private val tiltTracker: GlassLightTiltTracker? = GlassLightTiltTracker.getOrNull()
    private val tiltToken = Any()
    private val rimDrawable = GlassRimOverlayDrawable()

    private var currentSpec: ExpressiveGlassSpec = repository?.spec?.value ?: ExpressiveGlassSpec()
    private var currentLightDir: Offset = ExpressiveGlassShader.DEFAULT_LIGHT_DIR
    private var isDetached = false
    private var isOverlayAdded = false
    private var listenersRegistered = false

    @VisibleForTesting
    internal val rimBoundsForTest: Rect
        get() = Rect(rimDrawable.bounds)

    @VisibleForTesting
    internal var lastRimWidthPxForTest: Float = 0f
        private set

    private val specListener = Consumer<ExpressiveGlassSpec> { next ->
        currentSpec = next
        refresh()
    }

    private val tiltListener = Consumer<Offset> { next ->
        currentLightDir = next
        if (currentSpec.isSurfaceActive(surface)) {
            rimDrawable.invalidateSelf()
        }
    }

    private val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
        updateRimBounds((r - l).coerceAtLeast(0), (b - t).coerceAtLeast(0))
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            if (!isDetached) {
                registerListenersAndRefresh()
            }
        }

        override fun onViewDetachedFromWindow(v: View) {
            unregisterListeners()
        }
    }

    fun start() {
        targetView.addOnAttachStateChangeListener(attachListener)
        targetView.addOnLayoutChangeListener(layoutListener)
        updateRimBounds(targetView.width.coerceAtLeast(0), targetView.height.coerceAtLeast(0))
        if (targetView.isAttachedToWindow) {
            registerListenersAndRefresh()
        }
    }

    fun detach() {
        if (isDetached) return
        isDetached = true
        targetView.removeOnAttachStateChangeListener(attachListener)
        targetView.removeOnLayoutChangeListener(layoutListener)
        unregisterListeners()
        if (isOverlayAdded) {
            runCatching { targetView.overlay.remove(rimDrawable) }
            isOverlayAdded = false
        }
        if (applyIntraWindowBackdropBlur) {
            runCatching { targetView.setBackdropRenderEffect(null) }
        }
    }

    fun invalidateGeometry() {
        updateRimBounds(targetView.width.coerceAtLeast(0), targetView.height.coerceAtLeast(0))
        if (currentSpec.isSurfaceActive(surface)) {
            rimDrawable.invalidateSelf()
        }
    }

    private fun updateRimBounds(viewWidth: Int, viewHeight: Int) {
        val insets = contentInsetsProvider?.invoke()
        val left = (insets?.left ?: 0).coerceAtLeast(0)
        val top = (insets?.top ?: 0).coerceAtLeast(0)
        val right = (viewWidth - (insets?.right ?: 0).coerceAtLeast(0)).coerceAtLeast(left)
        val bottom = (viewHeight - (insets?.bottom ?: 0).coerceAtLeast(0)).coerceAtLeast(top)
        rimDrawable.setBounds(left, top, right, bottom)
    }

    private fun registerListenersAndRefresh() {
        if (listenersRegistered) return
        listenersRegistered = true
        repository?.let { repo ->
            currentSpec = repo.spec.value
            repo.addSpecListener(specListener, notifyImmediately = false)
        }
        tiltTracker?.addTiltListener(tiltListener)
        if (repository != null) {
            refresh()
        }
    }

    private fun unregisterListeners() {
        if (!listenersRegistered) return
        listenersRegistered = false
        repository?.removeSpecListener(specListener)
        tiltTracker?.removeTiltListener(tiltListener)
        tiltTracker?.onSurfaceHidden(tiltToken)
    }

    private fun refresh() {
        val active = currentSpec.isSurfaceActive(surface)
        if (active && currentSpec.tiltEnabled) {
            tiltTracker?.onSurfaceShown(tiltToken)
        } else {
            tiltTracker?.onSurfaceHidden(tiltToken)
        }

        if (active && !isOverlayAdded) {
            runCatching {
                targetView.overlay.add(rimDrawable)
                isOverlayAdded = true
            }
        } else if (!active && isOverlayAdded) {
            runCatching { targetView.overlay.remove(rimDrawable) }
            isOverlayAdded = false
        }

        if (applyIntraWindowBackdropBlur) {
            val radius = currentSpec.scaledBlurRadiusPx(baseIntraBlurRadiusPx).toFloat()
            val effect = if (active && radius > 0f) {
                ExpressiveGlassShader.createBackdropEffect(radius)
            } else {
                null
            }
            runCatching { targetView.setBackdropRenderEffect(effect) }
        }

        onSpecChangedCallback?.invoke(currentSpec)
        if (active) {
            rimDrawable.invalidateSelf()
        }
    }

    private inner class GlassRimOverlayDrawable : Drawable() {
        private val renderer = GlassShaderRenderer()

        override fun draw(canvas: Canvas) {
            if (!currentSpec.isSurfaceActive(surface)) return
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 1f || h <= 1f) return
            val radii = cornerRadiiProvider()
            val rTL = radii.getOrElse(0) { 0f }
            val rTR = radii.getOrElse(1) { rTL }
            val rBR = radii.getOrElse(2) { rTL }
            val rBL = radii.getOrElse(3) { rTL }
            val lightTheme = repository?.isLightTheme ?: false
            val density = targetView.resources.displayMetrics.density
            val maxOverlayRimPx = (MAX_OVERLAY_RIM_DP * density).coerceAtLeast(1f)

            val save = canvas.save()
            canvas.translate(b.left.toFloat(), b.top.toFloat())
            renderer.draw(
                canvas = canvas,
                width = w,
                height = h,
                radiusTopLeft = rTL,
                radiusTopRight = rTR,
                radiusBottomRight = rBR,
                radiusBottomLeft = rBL,
                spec = currentSpec,
                density = density,
                lightDir = currentLightDir,
                touchX = w * 0.5f,
                touchY = h * 0.5f,
                touchAlpha = 0f,
                isLightTheme = lightTheme,
                tintOverlayAlphaOverride = 0f,
                maxRimWidthPx = maxOverlayRimPx,
            )
            lastRimWidthPxForTest = renderer.lastRimWidthPx
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val MAX_OVERLAY_RIM_DP = 4.0f

        @JvmStatic
        @JvmOverloads
        fun attach(
            targetView: View,
            surface: GlassSurface,
            cornerRadiusPx: Float,
            applyIntraWindowBackdropBlur: Boolean = false,
            baseIntraBlurRadiusPx: Int = 0,
            contentInsetsProvider: (() -> Rect?)? = null,
            onSpecChanged: ((ExpressiveGlassSpec) -> Unit)? = null,
        ): ViewGlassBinder {
            val fixedRadii = floatArrayOf(
                cornerRadiusPx,
                cornerRadiusPx,
                cornerRadiusPx,
                cornerRadiusPx,
            )
            return attach(
                targetView = targetView,
                surface = surface,
                cornerRadiiProvider = { fixedRadii },
                applyIntraWindowBackdropBlur = applyIntraWindowBackdropBlur,
                baseIntraBlurRadiusPx = baseIntraBlurRadiusPx,
                contentInsetsProvider = contentInsetsProvider,
                onSpecChanged = onSpecChanged,
            )
        }

        @JvmStatic
        @JvmOverloads
        fun attach(
            targetView: View,
            surface: GlassSurface,
            cornerRadiiProvider: () -> FloatArray,
            applyIntraWindowBackdropBlur: Boolean = false,
            baseIntraBlurRadiusPx: Int = 0,
            contentInsetsProvider: (() -> Rect?)? = null,
            onSpecChanged: ((ExpressiveGlassSpec) -> Unit)? = null,
        ): ViewGlassBinder {
            return ViewGlassBinder(
                targetView = targetView,
                surface = surface,
                cornerRadiiProvider = cornerRadiiProvider,
                contentInsetsProvider = contentInsetsProvider,
                applyIntraWindowBackdropBlur = applyIntraWindowBackdropBlur,
                baseIntraBlurRadiusPx = baseIntraBlurRadiusPx,
                onSpecChangedCallback = onSpecChanged,
            ).also { it.start() }
        }
    }
}
