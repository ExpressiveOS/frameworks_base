/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.pie

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.text.format.DateFormat
import android.view.CrossWindowBlurListeners
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import com.android.systemui.res.R
import java.util.Date
import java.util.EnumMap
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders the dual-ring semicircular Pie overlay with Material 3 Expressive visual styles
 * ([PieVisualStyle.CLASSIC], [PieVisualStyle.FROSTED_GLASS], [PieVisualStyle.NEON]), pre-allocated
 * draw geometry (zero allocations in [onDraw]), vector icons, and an optional clamped status header.
 */
class ExpressivePieView(context: Context) : FrameLayout(context) {

    private class SliceSlot(val path: Path = Path()) {
        var action: PieActionId = PieActionId.BACK
        var iconCenterX: Float = 0f
        var iconCenterY: Float = 0f
        var active: Boolean = false
    }

    private val density = context.resources.displayMetrics.density
    private val powerManager = context.getSystemService(PowerManager::class.java)

    private val iconCache = EnumMap<PieActionId, Drawable>(PieActionId::class.java)
    private val sliceSlots = List(PieConfig.MAX_ACTIONS) { SliceSlot() }
    private var activeSliceCount = 0

    private val innerRect = RectF()
    private val outerRect = RectF()
    private val headerPillRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(dp(12f), BlurMaskFilter.Blur.OUTER)
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val headerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp(13f)
        isFakeBoldText = true
    }

    private val backdropBlurEffect: RenderEffect? by lazy {
        runCatching {
            RenderEffect.createBlurEffect(dp(24f), dp(24f), Shader.TileMode.CLAMP)
        }.getOrNull()
    }

    private val backdropView: View = View(context).apply {
        visibility = GONE
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
    }

    private val canvasView: PieCanvasView = PieCanvasView(context)

    private var config: PieConfig = PieConfig()
    private var pivotX: Float = 0f
    private var pivotY: Float = 0f
    private var onRightEdge: Boolean = false
    private var batteryLevel: Int = 100
    private var powerSaveFromController: Boolean = false
    private var statusLabel: String = ""
    private var headerCenterX: Float = 0f
    private var headerCenterY: Float = 0f
    private var openProgress: Float = 1f
    private var openAnimator: ValueAnimator? = null

    private var idleFillColor: Int = Color.DKGRAY
    private var activeFillColor: Int = Color.BLUE
    private var idleStrokeColor: Int = Color.TRANSPARENT
    private var activeStrokeColor: Int = Color.WHITE
    private var idleIconTint: Int = Color.WHITE
    private var activeIconTint: Int = Color.WHITE
    private var neonGlowColor: Int = Color.BLUE
    private var headerBgColor: Int = Color.DKGRAY
    private var headerStrokeColor: Int = Color.TRANSPARENT
    private var headerTextColor: Int = Color.WHITE
    private var strokePx: Float = dp(1f)

    var selectedAction: PieActionId? = null
        private set

    init {
        isClickable = false
        isFocusable = false
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(backdropView)
        addView(
            canvasView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        preloadIcons()
    }

    fun innerMinPx(scale: Float): Float = dp(INNER_MIN_DP) * scale
    fun innerMaxPx(scale: Float): Float = dp(INNER_MAX_DP) * scale
    fun outerMinPx(scale: Float): Float = dp(OUTER_MIN_DP) * scale
    fun outerMaxPx(scale: Float): Float = dp(OUTER_MAX_DP) * scale

    fun show(
        config: PieConfig,
        pivotX: Float,
        pivotY: Float,
        onRightEdge: Boolean,
        viewportWidth: Int,
        viewportHeight: Int,
        batteryPercent: Int,
        powerSaveMode: Boolean,
    ) {
        this.config = config
        this.pivotX = pivotX
        this.pivotY = pivotY
        this.onRightEdge = onRightEdge
        this.batteryLevel = batteryPercent.coerceIn(0, 100)
        this.powerSaveFromController = powerSaveMode
        this.selectedAction = null

        resolveColors()
        rebuildGeometry(viewportWidth, viewportHeight)
        updateBackdropBlur()
        startOpenAnimation()
        canvasView.invalidate()
    }

    fun updateSelection(action: PieActionId?) {
        if (selectedAction == action) return
        selectedAction = action
        for (i in 0 until activeSliceCount) {
            sliceSlots[i].active = sliceSlots[i].action == action
        }
        if (action != null) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        canvasView.invalidate()
    }

    fun performTriggerHaptic() {
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun dismissImmediate() {
        openAnimator?.cancel()
        openAnimator = null
        clearBackdropBlur()
        selectedAction = null
    }

    override fun onDetachedFromWindow() {
        openAnimator?.cancel()
        openAnimator = null
        clearBackdropBlur()
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        canvasView.layout(0, 0, w, h)
        if (backdropView.visibility == VISIBLE) {
            val r3 = outerMaxPx(config.scaleFactor)
            val l = (pivotX - r3).roundToInt()
            val t = (pivotY - r3).roundToInt()
            val r = (pivotX + r3).roundToInt()
            val b = (pivotY + r3).roundToInt()
            backdropView.layout(l, t, r, b)
        }
    }

    private fun preloadIcons() {
        for (action in PieActionId.entries) {
            iconCache[action] = context.getDrawable(iconResFor(action))?.mutate()
        }
    }

    private fun iconResFor(action: PieActionId): Int = when (action) {
        PieActionId.BACK -> R.drawable.ic_eos_pie_back
        PieActionId.HOME -> R.drawable.ic_eos_pie_home
        PieActionId.RECENTS -> R.drawable.ic_eos_pie_recents
        PieActionId.NOTIFICATIONS -> R.drawable.ic_eos_pie_notifications
        PieActionId.QS -> R.drawable.ic_eos_pie_qs
        PieActionId.FLASHLIGHT -> R.drawable.ic_eos_pie_flashlight
        PieActionId.SCREENSHOT -> R.drawable.ic_eos_pie_screenshot
        PieActionId.POWER_MENU -> R.drawable.ic_eos_pie_power
        PieActionId.ASSISTANT -> R.drawable.ic_eos_pie_assistant
        PieActionId.CAMERA -> R.drawable.ic_eos_pie_camera
    }

    private fun resolveColors() {
        val accent = context.getColor(android.R.color.system_accent1_400)
        val surfaceHigh = context.getColor(com.android.internal.R.color.materialColorSurfaceContainerHigh)
        val onSurface = context.getColor(com.android.internal.R.color.materialColorOnSurface)
        val onPrimary = context.getColor(com.android.internal.R.color.materialColorOnPrimary)
        val outline = context.getColor(com.android.internal.R.color.materialColorOutlineVariant)
        val nightMode =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

        when (config.style) {
            PieVisualStyle.CLASSIC -> {
                idleFillColor = ColorUtils.setAlphaComponent(surfaceHigh, 0xEE)
                activeFillColor = accent
                idleStrokeColor = ColorUtils.setAlphaComponent(outline, 0x80)
                activeStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 0x60)
                idleIconTint = onSurface
                activeIconTint = onPrimary
                neonGlowColor = accent
                strokePx = dp(1f)
                headerBgColor = ColorUtils.setAlphaComponent(surfaceHigh, 0xE8)
                headerStrokeColor = idleStrokeColor
                headerTextColor = onSurface
            }

            PieVisualStyle.FROSTED_GLASS -> {
                val frostBase = if (nightMode) 0xFF1F2430.toInt() else 0xFFF4F7FC.toInt()
                idleFillColor = ColorUtils.setAlphaComponent(frostBase, 0x8C)
                activeFillColor = ColorUtils.setAlphaComponent(accent, 0xCC)
                idleStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, if (nightMode) 0x55 else 0xCC)
                activeStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 0xE6)
                idleIconTint = if (nightMode) Color.WHITE else 0xFF1A1C1E.toInt()
                activeIconTint = Color.WHITE
                neonGlowColor = accent
                strokePx = dp(1.25f)
                headerBgColor = ColorUtils.setAlphaComponent(frostBase, 0x99)
                headerStrokeColor = idleStrokeColor
                headerTextColor = idleIconTint
            }

            PieVisualStyle.NEON -> {
                idleFillColor = 0xCC0D1017.toInt()
                activeFillColor = ColorUtils.setAlphaComponent(accent, 0x44)
                idleStrokeColor = ColorUtils.setAlphaComponent(accent, 0x7A)
                activeStrokeColor = accent
                idleIconTint = ColorUtils.setAlphaComponent(Color.WHITE, 0xDC)
                activeIconTint = Color.WHITE
                neonGlowColor = ColorUtils.setAlphaComponent(accent, 0xCC)
                strokePx = dp(1.75f)
                headerBgColor = 0xD80D1017.toInt()
                headerStrokeColor = accent
                headerTextColor = Color.WHITE
            }
        }
        glowPaint.color = neonGlowColor
        strokePaint.strokeWidth = strokePx
    }

    private fun rebuildGeometry(viewportWidth: Int, viewportHeight: Int) {
        val scale = config.scaleFactor
        val r0 = innerMinPx(scale)
        val r1 = innerMaxPx(scale)
        val r2 = outerMinPx(scale)
        val r3 = outerMaxPx(scale)

        val startAngle = PieConfig.semicircleStartAngle(onRightEdge)
        var slotIdx = 0

        val inner = config.innerActions
        if (inner.isNotEmpty()) {
            slotIdx = buildRingSlots(
                actions = inner,
                startIndex = slotIdx,
                rIn = r0,
                rOut = r1,
                startAngle = startAngle,
            )
        }
        val outer = config.outerActions
        if (outer.isNotEmpty()) {
            slotIdx = buildRingSlots(
                actions = outer,
                startIndex = slotIdx,
                rIn = r2,
                rOut = r3,
                startAngle = startAngle,
            )
        }
        activeSliceCount = slotIdx

        if (config.showStatus) {
            val timeStr = DateFormat.getTimeFormat(context).format(Date(System.currentTimeMillis()))
            statusLabel = "$timeStr · ${batteryLevel}%"
            val minHeaderY = dp(HEADER_VERTICAL_MARGIN_DP)
            val maxHeaderY = (viewportHeight.toFloat() - minHeaderY).coerceAtLeast(minHeaderY)
            val rawHeaderY = pivotY - r3 - dp(22f)
            headerCenterY = rawHeaderY.coerceIn(minHeaderY, maxHeaderY)

            val pillHalfW = (headerTextPaint.measureText(statusLabel) * 0.5f) + dp(14f)
            val pillHalfH = dp(14f)
            val inwardOffset = if (rawHeaderY < minHeaderY) r3 * 0.88f else r3 * 0.56f
            val rawHeaderX = if (onRightEdge) pivotX - inwardOffset else pivotX + inwardOffset
            val minHeaderX = dp(12f) + pillHalfW
            val maxHeaderX = (viewportWidth.toFloat() - minHeaderX).coerceAtLeast(minHeaderX)
            headerCenterX = rawHeaderX.coerceIn(minHeaderX, maxHeaderX)

            headerPillRect.set(
                headerCenterX - pillHalfW,
                headerCenterY - pillHalfH,
                headerCenterX + pillHalfW,
                headerCenterY + pillHalfH,
            )
        } else {
            statusLabel = ""
        }
    }

    private fun buildRingSlots(
        actions: List<PieActionId>,
        startIndex: Int,
        rIn: Float,
        rOut: Float,
        startAngle: Float,
    ): Int {
        var idx = startIndex
        val count = actions.size
        val step = 180f / count
        val gap = if (count > 1) SLICE_GAP_DEG else 0f
        val midR = (rIn + rOut) * 0.5f

        innerRect.set(pivotX - rIn, pivotY - rIn, pivotX + rIn, pivotY + rIn)
        outerRect.set(pivotX - rOut, pivotY - rOut, pivotX + rOut, pivotY + rOut)

        for (i in 0 until count) {
            if (idx >= sliceSlots.size) break
            val sliceStart = startAngle + (i * step) + (gap * 0.5f)
            val sliceSweep = (step - gap).coerceAtLeast(1f)
            val slot = sliceSlots[idx++]
            slot.action = actions[i]
            slot.active = false

            val p = slot.path
            p.reset()
            val startRad = Math.toRadians(sliceStart.toDouble())
            val endRad = Math.toRadians((sliceStart + sliceSweep).toDouble())
            p.moveTo(
                pivotX + (rIn * cos(startRad)).toFloat(),
                pivotY + (rIn * sin(startRad)).toFloat(),
            )
            p.lineTo(
                pivotX + (rOut * cos(startRad)).toFloat(),
                pivotY + (rOut * sin(startRad)).toFloat(),
            )
            p.arcTo(outerRect, sliceStart, sliceSweep, false)
            p.lineTo(
                pivotX + (rIn * cos(endRad)).toFloat(),
                pivotY + (rIn * sin(endRad)).toFloat(),
            )
            p.arcTo(innerRect, sliceStart + sliceSweep, -sliceSweep, false)
            p.close()

            val midRad = Math.toRadians((sliceStart + sliceSweep * 0.5f).toDouble())
            slot.iconCenterX = pivotX + (midR * cos(midRad)).toFloat()
            slot.iconCenterY = pivotY + (midR * sin(midRad)).toFloat()
        }
        return idx
    }

    private fun isBackdropBlurAllowed(): Boolean {
        if (powerSaveFromController || powerManager?.isPowerSaveMode == true) return false
        val crossWindowBlur = runCatching {
            CrossWindowBlurListeners.CROSS_WINDOW_BLUR_SUPPORTED &&
                CrossWindowBlurListeners.getInstance().isCrossWindowBlurEnabled
        }.getOrDefault(false)
        return crossWindowBlur && backdropBlurEffect != null
    }

    private fun updateBackdropBlur() {
        if (config.style == PieVisualStyle.FROSTED_GLASS && isBackdropBlurAllowed()) {
            backdropView.visibility = VISIBLE
            backdropBlurEffect?.let { effect -> runCatching { backdropView.setBackdropRenderEffect(effect) } }
            requestLayout()
        } else {
            clearBackdropBlur()
        }
    }

    private fun clearBackdropBlur() {
        runCatching { backdropView.setBackdropRenderEffect(null) }
        backdropView.visibility = GONE
    }

    private fun startOpenAnimation() {
        openAnimator?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            openProgress = 1f
            alpha = 1f
            return
        }
        openProgress = 0.84f
        alpha = 0f
        openAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = OPEN_ANIM_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                openProgress = 0.84f + (0.16f * f)
                alpha = f
                canvasView.invalidate()
            }
            start()
        }
    }

    private fun dp(value: Float): Float = value * density

    private inner class PieCanvasView(context: Context) : View(context) {
        private val iconHalfPx = (dp(ICON_SIZE_DP) * 0.5f).roundToInt()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (activeSliceCount <= 0) return

            canvas.save()
            canvas.scale(openProgress, openProgress, pivotX, pivotY)

            val isNeon = config.style == PieVisualStyle.NEON
            for (i in 0 until activeSliceCount) {
                val slot = sliceSlots[i]
                if (isNeon && slot.active) {
                    canvas.drawPath(slot.path, glowPaint)
                }
                fillPaint.color = if (slot.active) activeFillColor else idleFillColor
                canvas.drawPath(slot.path, fillPaint)

                strokePaint.color = if (slot.active) activeStrokeColor else idleStrokeColor
                if (Color.alpha(strokePaint.color) > 0) {
                    canvas.drawPath(slot.path, strokePaint)
                }

                val drawable = iconCache[slot.action] ?: continue
                val cx = slot.iconCenterX.roundToInt()
                val cy = slot.iconCenterY.roundToInt()
                drawable.setBounds(
                    cx - iconHalfPx,
                    cy - iconHalfPx,
                    cx + iconHalfPx,
                    cy + iconHalfPx,
                )
                drawable.setTint(if (slot.active) activeIconTint else idleIconTint)
                drawable.draw(canvas)
            }

            if (config.showStatus && statusLabel.isNotEmpty()) {
                val corner = dp(14f)
                pillPaint.color = headerBgColor
                canvas.drawRoundRect(headerPillRect, corner, corner, pillPaint)
                if (Color.alpha(headerStrokeColor) > 0) {
                    pillStrokePaint.color = headerStrokeColor
                    canvas.drawRoundRect(headerPillRect, corner, corner, pillStrokePaint)
                }
                headerTextPaint.color = headerTextColor
                val textY = headerCenterY - ((headerTextPaint.descent() + headerTextPaint.ascent()) * 0.5f)
                canvas.drawText(statusLabel, headerCenterX, textY, headerTextPaint)
            }

            canvas.restore()
        }
    }

    companion object {
        private const val INNER_MIN_DP = 36f
        private const val INNER_MAX_DP = 84f
        private const val OUTER_MIN_DP = 88f
        private const val OUTER_MAX_DP = 140f
        private const val SLICE_GAP_DEG = 1.5f
        private const val ICON_SIZE_DP = 22f
        private const val HEADER_VERTICAL_MARGIN_DP = 48f
        private const val OPEN_ANIM_DURATION_MS = 140L
    }
}
