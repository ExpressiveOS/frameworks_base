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
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.CrossWindowBlurListeners
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.annotation.VisibleForTesting
import androidx.core.graphics.ColorUtils
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.res.R
import java.util.Date
import java.util.EnumMap
import java.util.function.Consumer
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders the dual-ring semicircular Pie overlay with Material 3 Expressive visual styles
 * ([PieVisualStyle.CLASSIC], [PieVisualStyle.FROSTED_GLASS], [PieVisualStyle.NEON]), pre-allocated
 * draw geometry (zero allocations or drawable mutations in [onDraw]), cross-window
 * [BackgroundBlurDrawable] behind Frosted Glass, Pure Black OLED suspension, and an optional
 * non-overlapping status header pill.
 */
class ExpressivePieView(context: Context) : FrameLayout(context) {

    private class SliceSlot(val path: Path = Path()) {
        var action: PieActionId = PieActionId.BACK
        var iconCenterX: Float = 0f
        var iconCenterY: Float = 0f
        var active: Boolean = false
    }

    private val density = context.resources.displayMetrics.density
    private val cappedFontScale = context.resources.configuration.fontScale.coerceIn(0.85f, 1.3f)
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
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            HEADER_TEXT_SP,
            context.resources.displayMetrics,
        ) * cappedFontScale
        isFakeBoldText = true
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
    private var currentRadii: PieRingRadii = PieConfig.computeRadii(density, 1f)
    private var pivotX: Float = 0f
    private var pivotY: Float = 0f
    private var onRightEdge: Boolean = false
    private var batteryLevel: Int = 100
    private var powerSaveFromController: Boolean = false
    private var pureBlackActive: Boolean = false
    private var disableWindowBlurs: Boolean = false
    private var userContext: Context = context
    private var statusLabel: String = ""
    private var headerCenterX: Float = 0f
    private var headerCenterY: Float = 0f
    private var openProgress: Float = 1f
    private var openAnimator: ValueAnimator? = null
    private var backgroundBlurDrawable: BackgroundBlurDrawable? = null
    private var crossWindowBlurEnabled: Boolean = false
    private var isBlurListenerRegistered: Boolean = false

    private val blurEnabledListener = Consumer<Boolean> { enabled ->
        crossWindowBlurEnabled = enabled
        resolveColors()
        updateBackdropBlur()
        canvasView.invalidate()
    }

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

    @VisibleForTesting
    internal var hardwareBlurAvailableOverrideForTest: Boolean? = null

    @VisibleForTesting
    internal val headerBoundsForTest: RectF
        get() = RectF(headerPillRect)

    @VisibleForTesting
    internal val outerRadiusPxForTest: Float
        get() = currentRadii.outerMaxPx

    @VisibleForTesting
    internal val isBlurActiveForTest: Boolean
        get() = config.style == PieVisualStyle.FROSTED_GLASS && isBackdropBlurAllowed()

    @VisibleForTesting
    internal val idleFillColorForTest: Int
        get() = idleFillColor

    @VisibleForTesting
    internal val activeFillColorForTest: Int
        get() = activeFillColor

    @VisibleForTesting
    internal val idleIconTintForTest: Int
        get() = idleIconTint

    @VisibleForTesting
    internal val activeIconTintForTest: Int
        get() = activeIconTint

    @VisibleForTesting
    internal val headerBgColorForTest: Int
        get() = headerBgColor

    @VisibleForTesting
    internal val headerTextColorForTest: Int
        get() = headerTextColor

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

    fun innerMinPx(scale: Float): Float = PieConfig.computeRadii(density, scale).innerMinPx
    fun innerMaxPx(scale: Float): Float = PieConfig.computeRadii(density, scale).innerMaxPx
    fun outerMinPx(scale: Float): Float = PieConfig.computeRadii(density, scale).outerMinPx
    fun outerMaxPx(scale: Float): Float = PieConfig.computeRadii(density, scale).outerMaxPx

    fun show(
        config: PieConfig,
        pivotX: Float,
        pivotY: Float,
        onRightEdge: Boolean,
        viewportWidth: Int,
        viewportHeight: Int,
        batteryPercent: Int,
        powerSaveMode: Boolean,
        pureBlackActive: Boolean = false,
        disableWindowBlurs: Boolean = false,
        userContext: Context = context,
    ) {
        this.config = config
        this.currentRadii = PieConfig.computeRadii(density, config.scaleFactor)
        this.pivotX = pivotX
        this.pivotY = pivotY
        this.onRightEdge = onRightEdge
        this.batteryLevel = batteryPercent.coerceIn(0, 100)
        this.powerSaveFromController = powerSaveMode
        this.pureBlackActive = pureBlackActive
        this.disableWindowBlurs = disableWindowBlurs
        this.userContext = if (userContext.resources != null) userContext else context
        this.selectedAction = null
        refreshCrossWindowBlurEnabled()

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
        applyIconTints()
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isBlurListenerRegistered) {
            isBlurListenerRegistered = runCatching {
                CrossWindowBlurListeners.getInstance()
                    .addListener(context.mainExecutor, blurEnabledListener)
                true
            }.getOrDefault(false)
        }
        refreshCrossWindowBlurEnabled()
        resolveColors()
        updateBackdropBlur()
        canvasView.invalidate()
    }

    override fun onDetachedFromWindow() {
        if (isBlurListenerRegistered) {
            runCatching {
                CrossWindowBlurListeners.getInstance().removeListener(blurEnabledListener)
            }
            isBlurListenerRegistered = false
        }
        openAnimator?.cancel()
        openAnimator = null
        clearBackdropBlur()
        backgroundBlurDrawable = null
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        canvasView.layout(0, 0, w, h)
        if (backdropView.visibility == VISIBLE) {
            val r3 = currentRadii.outerMaxPx
            val l = (pivotX - r3).roundToInt()
            val t = (pivotY - r3).roundToInt()
            val r = (pivotX + r3).roundToInt()
            val b = (pivotY + r3).roundToInt()
            backdropView.layout(l, t, r, b)
            backdropView.pivotX = (r - l) * 0.5f
            backdropView.pivotY = (b - t) * 0.5f
            backdropView.scaleX = openProgress
            backdropView.scaleY = openProgress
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
        val primary = context.getColor(com.android.internal.R.color.materialColorPrimary)
        val surfaceHigh = context.getColor(com.android.internal.R.color.materialColorSurfaceContainerHigh)
        val onSurface = context.getColor(com.android.internal.R.color.materialColorOnSurface)
        val onPrimary = context.getColor(com.android.internal.R.color.materialColorOnPrimary)
        val outline = context.getColor(com.android.internal.R.color.materialColorOutlineVariant)
        val nightMode =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        val darkInk = 0xFF1A1C1E.toInt()

        when (config.style) {
            PieVisualStyle.CLASSIC -> {
                idleFillColor = ColorUtils.setAlphaComponent(surfaceHigh, 0xF0)
                activeFillColor = primary
                idleStrokeColor = ColorUtils.setAlphaComponent(outline, 0x80)
                activeStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 0x60)
                idleIconTint = pickWorstCaseContrastTint(idleFillColor, Color.WHITE, onSurface, 3.0)
                activeIconTint = pickWorstCaseContrastTint(activeFillColor, onPrimary, darkInk, 3.0)
                neonGlowColor = accent
                strokePx = dp(1f)
                headerBgColor = ColorUtils.setAlphaComponent(surfaceHigh, 0xF0)
                headerStrokeColor = idleStrokeColor
                headerTextColor = pickWorstCaseContrastTint(headerBgColor, Color.WHITE, onSurface, 4.5)
            }

            PieVisualStyle.FROSTED_GLASS -> {
                if (pureBlackActive) {
                    idleFillColor = 0xFF000000.toInt()
                    activeFillColor = primary
                    idleStrokeColor = ColorUtils.setAlphaComponent(outline, 0xCC)
                    activeStrokeColor = Color.WHITE
                    idleIconTint = Color.WHITE
                    activeIconTint = pickWorstCaseContrastTint(activeFillColor, onPrimary, Color.WHITE, 3.0)
                    neonGlowColor = accent
                    strokePx = dp(1.25f)
                    headerBgColor = 0xFF000000.toInt()
                    headerStrokeColor = idleStrokeColor
                    headerTextColor = Color.WHITE
                } else {
                    val blurActive = isBackdropBlurAllowed()
                    val frostBase = if (nightMode) 0xFF1F2430.toInt() else 0xFFF4F7FC.toInt()
                    val idleAlpha = if (blurActive) 0x8C else 0xEA
                    val activeAlpha = if (blurActive) 0xD9 else 0xF2
                    val headerAlpha = if (blurActive) 0x99 else 0xEC
                    idleFillColor = ColorUtils.setAlphaComponent(frostBase, idleAlpha)
                    activeFillColor = ColorUtils.setAlphaComponent(accent, activeAlpha)
                    idleStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, if (nightMode) 0x66 else 0xCC)
                    activeStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 0xE6)
                    idleIconTint = pickWorstCaseContrastTint(idleFillColor, Color.WHITE, darkInk, 3.0)
                    activeIconTint = pickWorstCaseContrastTint(activeFillColor, Color.WHITE, darkInk, 3.0)
                    neonGlowColor = accent
                    strokePx = dp(1.25f)
                    headerBgColor = ColorUtils.setAlphaComponent(frostBase, headerAlpha)
                    headerStrokeColor = idleStrokeColor
                    headerTextColor = pickWorstCaseContrastTint(headerBgColor, Color.WHITE, darkInk, 4.5)
                }
            }

            PieVisualStyle.NEON -> {
                idleFillColor = 0xE00D1017.toInt()
                activeFillColor = ColorUtils.compositeColors(
                    ColorUtils.setAlphaComponent(accent, 0x55),
                    0xE60D1017.toInt(),
                )
                idleStrokeColor = ColorUtils.setAlphaComponent(accent, 0x8A)
                activeStrokeColor = accent
                idleIconTint = pickWorstCaseContrastTint(idleFillColor, Color.WHITE, darkInk, 3.0)
                activeIconTint = pickWorstCaseContrastTint(activeFillColor, Color.WHITE, darkInk, 3.0)
                neonGlowColor = ColorUtils.setAlphaComponent(accent, 0xCC)
                strokePx = dp(1.75f)
                headerBgColor = 0xE80D1017.toInt()
                headerStrokeColor = accent
                headerTextColor = pickWorstCaseContrastTint(headerBgColor, Color.WHITE, darkInk, 4.5)
            }
        }
        glowPaint.color = neonGlowColor
        strokePaint.strokeWidth = strokePx
    }

    private fun pickWorstCaseContrastTint(
        fillColor: Int,
        preferredLight: Int,
        preferredDark: Int,
        minRatio: Double,
    ): Int {
        val alpha = Color.alpha(fillColor)
        if (alpha >= 0xF8) {
            val opaque = ColorUtils.setAlphaComponent(fillColor, 0xFF)
            val cLight = ColorUtils.calculateContrast(preferredLight, opaque)
            val cDark = ColorUtils.calculateContrast(preferredDark, opaque)
            return if (cLight >= cDark) preferredLight else preferredDark
        }
        val overBlack = ColorUtils.compositeColors(fillColor, Color.BLACK)
        val overWhite = ColorUtils.compositeColors(fillColor, Color.WHITE)
        val lightWorst = minOf(
            ColorUtils.calculateContrast(preferredLight, overBlack),
            ColorUtils.calculateContrast(preferredLight, overWhite),
        )
        val darkWorst = minOf(
            ColorUtils.calculateContrast(preferredDark, overBlack),
            ColorUtils.calculateContrast(preferredDark, overWhite),
        )
        val candidate = if (lightWorst >= darkWorst) preferredLight else preferredDark
        val bestWorst = maxOf(lightWorst, darkWorst)
        if (bestWorst >= minRatio) return candidate

        val pureWhiteWorst = minOf(
            ColorUtils.calculateContrast(Color.WHITE, overBlack),
            ColorUtils.calculateContrast(Color.WHITE, overWhite),
        )
        val pureDarkWorst = minOf(
            ColorUtils.calculateContrast(0xFF111318.toInt(), overBlack),
            ColorUtils.calculateContrast(0xFF111318.toInt(), overWhite),
        )
        return if (pureWhiteWorst >= pureDarkWorst) Color.WHITE else 0xFF111318.toInt()
    }

    private fun rebuildGeometry(viewportWidth: Int, viewportHeight: Int) {
        val r0 = currentRadii.innerMinPx
        val r1 = currentRadii.innerMaxPx
        val r2 = currentRadii.outerMinPx
        val r3 = currentRadii.outerMaxPx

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

        val iconHalfPx = (dp(ICON_SIZE_DP) * 0.5f).roundToInt()
        for (i in 0 until activeSliceCount) {
            val slot = sliceSlots[i]
            val cx = slot.iconCenterX.roundToInt()
            val cy = slot.iconCenterY.roundToInt()
            iconCache[slot.action]?.setBounds(
                cx - iconHalfPx,
                cy - iconHalfPx,
                cx + iconHalfPx,
                cy + iconHalfPx,
            )
        }
        applyIconTints()

        if (config.showStatus) {
            val timeStr = DateFormat.getTimeFormat(userContext).format(Date(System.currentTimeMillis()))
            statusLabel = "$timeStr · ${batteryLevel}%"
            val minTopY = dp(HEADER_VERTICAL_MARGIN_DP)
            val maxBottomY = (viewportHeight.toFloat() - minTopY).coerceAtLeast(minTopY + dp(28f))
            val pillHalfW = (headerTextPaint.measureText(statusLabel) * 0.5f) + dp(14f)
            val pillHalfH = dp(14f)
            val gap = dp(HEADER_RING_GAP_DP)
            val minHeaderX = dp(12f) + pillHalfW
            val maxHeaderX = (viewportWidth.toFloat() - minHeaderX).coerceAtLeast(minHeaderX)
            val inwardCenterX = (if (onRightEdge) pivotX - (r3 * 0.56f) else pivotX + (r3 * 0.56f))
                .coerceIn(minHeaderX, maxHeaderX)

            val aboveCenterY = pivotY - r3 - gap - pillHalfH
            val belowCenterY = pivotY + r3 + gap + pillHalfH

            when {
                aboveCenterY - pillHalfH >= minTopY &&
                    aboveCenterY + pillHalfH <= maxBottomY -> {
                    headerCenterX = inwardCenterX
                    headerCenterY = aboveCenterY
                }
                belowCenterY - pillHalfH >= minTopY &&
                    belowCenterY + pillHalfH <= maxBottomY -> {
                    headerCenterX = inwardCenterX
                    headerCenterY = belowCenterY
                }
                else -> {
                    val pastRingX = if (onRightEdge) {
                        pivotX - r3 - gap - pillHalfW
                    } else {
                        pivotX + r3 + gap + pillHalfW
                    }
                    headerCenterX = pastRingX.coerceIn(minHeaderX, maxHeaderX)
                    headerCenterY = pivotY.coerceIn(
                        minTopY + pillHalfH,
                        (maxBottomY - pillHalfH).coerceAtLeast(minTopY + pillHalfH),
                    )
                }
            }

            headerPillRect.set(
                headerCenterX - pillHalfW,
                headerCenterY - pillHalfH,
                headerCenterX + pillHalfW,
                headerCenterY + pillHalfH,
            )
        } else {
            statusLabel = ""
            headerPillRect.setEmpty()
        }
    }

    private fun applyIconTints() {
        for (i in 0 until activeSliceCount) {
            val slot = sliceSlots[i]
            iconCache[slot.action]?.setTint(if (slot.active) activeIconTint else idleIconTint)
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

    private fun refreshCrossWindowBlurEnabled() {
        crossWindowBlurEnabled = runCatching {
            CrossWindowBlurListeners.CROSS_WINDOW_BLUR_SUPPORTED &&
                CrossWindowBlurListeners.getInstance().isCrossWindowBlurEnabled
        }.getOrDefault(false)
    }

    private fun isBackdropBlurAllowed(): Boolean {
        if (pureBlackActive || disableWindowBlurs) return false
        if (powerSaveFromController || powerManager?.isPowerSaveMode == true) return false
        return hardwareBlurAvailableOverrideForTest ?: crossWindowBlurEnabled
    }

    private fun updateBackdropBlur() {
        if (config.style == PieVisualStyle.FROSTED_GLASS && isBackdropBlurAllowed()) {
            backdropView.visibility = VISIBLE
            val blurDrawable = backgroundBlurDrawable ?: runCatching {
                viewRootImpl?.createBackgroundBlurDrawable()
            }.getOrNull()?.also { backgroundBlurDrawable = it }
            if (blurDrawable != null) {
                blurDrawable.setBlurRadius(dp(BLUR_RADIUS_DP).roundToInt())
                blurDrawable.setCornerRadius(currentRadii.outerMaxPx)
                blurDrawable.setColor(Color.TRANSPARENT)
                blurDrawable.setAlpha(255)
                blurDrawable.setVisible(true, false)
                if (backdropView.background !== blurDrawable) {
                    backdropView.background = blurDrawable
                }
            }
            backdropView.scaleX = openProgress
            backdropView.scaleY = openProgress
            requestLayout()
        } else {
            clearBackdropBlur()
        }
    }

    private fun clearBackdropBlur() {
        backgroundBlurDrawable?.let {
            it.setBlurRadius(0)
            it.setVisible(false, false)
        }
        backdropView.background = null
        backdropView.visibility = GONE
    }

    private fun startOpenAnimation() {
        openAnimator?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            openProgress = 1f
            alpha = 1f
            if (backdropView.visibility == VISIBLE) {
                backdropView.scaleX = 1f
                backdropView.scaleY = 1f
            }
            return
        }
        openProgress = 0.84f
        alpha = 0f
        if (backdropView.visibility == VISIBLE) {
            backdropView.scaleX = openProgress
            backdropView.scaleY = openProgress
        }
        openAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = OPEN_ANIM_DURATION_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                openProgress = 0.84f + (0.16f * f)
                alpha = f
                if (backdropView.visibility == VISIBLE) {
                    backdropView.scaleX = openProgress
                    backdropView.scaleY = openProgress
                }
                canvasView.invalidate()
            }
            start()
        }
    }

    private fun dp(value: Float): Float = value * density

    private inner class PieCanvasView(context: Context) : View(context) {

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

                iconCache[slot.action]?.draw(canvas)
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
        private const val SLICE_GAP_DEG = 1.5f
        private const val ICON_SIZE_DP = 22f
        private const val HEADER_TEXT_SP = 13f
        private const val HEADER_VERTICAL_MARGIN_DP = 48f
        private const val HEADER_RING_GAP_DP = 12f
        private const val BLUR_RADIUS_DP = 24f
        private const val OPEN_ANIM_DURATION_MS = 140L
    }
}
