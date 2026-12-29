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
import androidx.compose.ui.geometry.Offset
import androidx.core.graphics.ColorUtils
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.eos.glass.ui.GlassShaderRenderer
import com.android.systemui.res.R
import java.text.NumberFormat
import java.util.Date
import java.util.EnumMap
import java.util.function.Consumer
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renders the dual-ring semicircular Pie overlay with Material 3 Expressive visual styles
 * ([PieVisualStyle.CLASSIC], [PieVisualStyle.FROSTED_GLASS], [PieVisualStyle.NEON]), pre-allocated
 * draw geometry (zero allocations or drawable mutations in [onDraw]), cross-window
 * [BackgroundBlurDrawable] behind Frosted Glass, Pure Black OLED and Battery Saver power
 * optimizations, WCAG-verified fills/inks, and an optional non-overlapping status header pill.
 */
class ExpressivePieView(context: Context) : FrameLayout(context) {

    private class SliceSlot(val path: Path = Path()) {
        var action: PieActionId = PieActionId.BACK
        var iconCenterX: Float = 0f
        var iconCenterY: Float = 0f
        var active: Boolean = false
    }

    private var density: Float = context.resources.displayMetrics.density
    private var cappedFontScale: Float =
        context.resources.configuration.fontScale.coerceIn(0.85f, 1.3f)
    private val powerManager = context.getSystemService(PowerManager::class.java)

    private val iconCache = EnumMap<PieActionId, Drawable>(PieActionId::class.java)
    private val sliceSlots = List(PieConfig.MAX_ACTIONS) { SliceSlot() }
    private var activeSliceCount = 0

    private val innerRect = RectF()
    private val outerRect = RectF()
    private val filletScratchRect = RectF()
    private val platterRect = RectF()
    private val headerPillRect = RectF()
    private val combinedRingClipPath = Path()
    private val platterPath = Path()
    private var sliceCornerRadiusPx: Float = dp(SLICE_CORNER_RADIUS_DP)

    private val platterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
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
    internal var currentRadii: PieRingRadii = PieConfig.computeRadii(density, 1f)
        private set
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
    private var glassSpec: ExpressiveGlassSpec = ExpressiveGlassSpec()
    private var glassLightDir: Offset = ExpressiveGlassShader.DEFAULT_LIGHT_DIR
    private val glassRenderer = GlassShaderRenderer()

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

    private var isPowerSaveActive: Boolean = false

    @VisibleForTesting
    internal var hardwareBlurAvailableOverrideForTest: Boolean? = null

    @VisibleForTesting
    internal var lastHeaderRimWidthPxForTest: Float = 0f
        private set

    @VisibleForTesting
    internal val headerBoundsForTest: RectF
        get() = RectF(headerPillRect)

    @VisibleForTesting
    internal val outerRadiusPxForTest: Float
        get() = currentRadii.outerMaxPx

    @VisibleForTesting
    internal val isBlurActiveForTest: Boolean
        get() = (config.style == PieVisualStyle.FROSTED_GLASS ||
            glassSpec.isSurfaceActive(GlassSurface.PIE)) && isBackdropBlurAllowed()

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

    @VisibleForTesting
    internal val hasSlicePathEffectForTest: Boolean
        get() =
            fillPaint.pathEffect != null ||
                strokePaint.pathEffect != null ||
                glowPaint.pathEffect != null

    init {
        isClickable = false
        isFocusable = false
        layoutDirection = LAYOUT_DIRECTION_LTR
        accessibilityPaneTitle = context.getString(R.string.eos_pie_overlay_title)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        addView(backdropView)
        addView(
            canvasView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        preloadIcons()
    }

    override fun hasOverlappingRendering(): Boolean = false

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
        glassSpec: ExpressiveGlassSpec = ExpressiveGlassSpec(),
        glassLightDir: Offset = ExpressiveGlassShader.DEFAULT_LIGHT_DIR,
    ) {
        refreshMetricsFromResources()
        this.config = config
        this.currentRadii = PieConfig.computeRadii(density, config.scaleFactor)
        this.pivotX = pivotX
        this.pivotY = pivotY
        this.onRightEdge = onRightEdge
        this.batteryLevel = batteryPercent.coerceIn(0, 100)
        this.powerSaveFromController = powerSaveMode
        this.isPowerSaveActive = powerSaveMode || (powerManager?.isPowerSaveMode == true)
        this.pureBlackActive = pureBlackActive
        this.disableWindowBlurs = disableWindowBlurs
        this.userContext = if (userContext.resources != null) userContext else context
        this.glassSpec = glassSpec
        this.glassLightDir = glassLightDir
        this.selectedAction = null
        this.contentDescription = null
        refreshCrossWindowBlurEnabled()

        resolveColors()
        rebuildGeometry(viewportWidth, viewportHeight)
        updateBackdropBlur()
        startOpenAnimation()
        canvasView.invalidate()
    }

    fun updateGlassLightDirection(direction: Offset) {
        if (glassLightDir == direction) return
        glassLightDir = direction
        if (glassSpec.isSurfaceActive(GlassSurface.PIE)) {
            canvasView.invalidate()
        }
    }

    fun updateGlassSpec(nextSpec: ExpressiveGlassSpec) {
        if (glassSpec == nextSpec) return
        glassSpec = nextSpec
        resolveColors()
        updateBackdropBlur()
        canvasView.invalidate()
    }

    fun updateSelection(action: PieActionId?, accessibleLabel: CharSequence? = null) {
        if (selectedAction == action) return
        selectedAction = action
        for (i in 0 until activeSliceCount) {
            sliceSlots[i].active = sliceSlots[i].action == action
        }
        applyIconTints()
        contentDescription = if (action != null) accessibleLabel else null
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
        contentDescription = null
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshMetricsFromResources()
        currentRadii = PieConfig.computeRadii(density, config.scaleFactor)
        resolveColors()
        if (activeSliceCount > 0 && width > 0 && height > 0) {
            rebuildGeometry(width, height)
        }
        updateBackdropBlur()
        canvasView.invalidate()
    }

    private fun refreshMetricsFromResources() {
        density = resources.displayMetrics.density
        cappedFontScale = resources.configuration.fontScale.coerceIn(0.85f, 1.3f)
        sliceCornerRadiusPx = dp(SLICE_CORNER_RADIUS_DP)
        pillStrokePaint.strokeWidth = dp(1f)
        headerTextPaint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            HEADER_TEXT_SP,
            resources.displayMetrics,
        ) * cappedFontScale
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
                val (idleBg, idleInk) = resolveContrastPair(
                    ColorUtils.setAlphaComponent(surfaceHigh, 0xF0),
                    Color.WHITE,
                    onSurface,
                    3.0,
                )
                val (activeBg, activeInk) = resolveContrastPair(
                    primary,
                    onPrimary,
                    darkInk,
                    3.0,
                )
                val (hdrBg, hdrInk) = resolveContrastPair(
                    ColorUtils.setAlphaComponent(surfaceHigh, 0xF0),
                    Color.WHITE,
                    onSurface,
                    4.5,
                )
                idleFillColor = idleBg
                idleIconTint = idleInk
                activeFillColor = activeBg
                activeIconTint = activeInk
                idleStrokeColor = ColorUtils.setAlphaComponent(outline, 0x80)
                activeStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 0x60)
                neonGlowColor = accent
                strokePx = dp(1f)
                headerBgColor = hdrBg
                headerStrokeColor = idleStrokeColor
                headerTextColor = hdrInk
            }

            PieVisualStyle.FROSTED_GLASS -> {
                if (pureBlackActive) {
                    val (activeBg, activeInk) = resolveContrastPair(
                        primary,
                        onPrimary,
                        Color.WHITE,
                        3.0,
                    )
                    idleFillColor = 0xFF000000.toInt()
                    activeFillColor = activeBg
                    idleStrokeColor = ColorUtils.setAlphaComponent(outline, 0xCC)
                    activeStrokeColor = Color.WHITE
                    idleIconTint = Color.WHITE
                    activeIconTint = activeInk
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
                    val headerAlpha = when {
                        !blurActive -> 0xEC
                        nightMode -> 0xB8
                        else -> 0x99
                    }
                    val (idleBg, idleInk) = resolveContrastPair(
                        ColorUtils.setAlphaComponent(frostBase, idleAlpha),
                        Color.WHITE,
                        darkInk,
                        3.0,
                    )
                    val (activeBg, activeInk) = resolveContrastPair(
                        ColorUtils.setAlphaComponent(accent, activeAlpha),
                        Color.WHITE,
                        darkInk,
                        3.0,
                    )
                    val (hdrBg, hdrInk) = if (glassSpec.isSurfaceActive(GlassSurface.PIE)) {
                        ExpressiveGlassSpec.resolveContrastSafeFill(
                            baseTintRgb = frostBase,
                            preferredLightInk = Color.WHITE,
                            preferredDarkInk = darkInk,
                            tintPercent = glassSpec.tint,
                            minRatio = glassSpec.inkContrastRatio(4.5),
                        )
                    } else {
                        resolveContrastPair(
                            ColorUtils.setAlphaComponent(frostBase, headerAlpha),
                            Color.WHITE,
                            darkInk,
                            4.5,
                        )
                    }
                    idleFillColor = idleBg
                    idleIconTint = idleInk
                    activeFillColor = activeBg
                    activeIconTint = activeInk
                    idleStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, if (nightMode) 0x66 else 0xCC)
                    activeStrokeColor = ColorUtils.setAlphaComponent(Color.WHITE, 0xE6)
                    neonGlowColor = accent
                    strokePx = dp(1.25f)
                    headerBgColor = hdrBg
                    headerStrokeColor = idleStrokeColor
                    headerTextColor = hdrInk
                }
            }

            PieVisualStyle.NEON -> {
                val activeBase = ColorUtils.compositeColors(
                    ColorUtils.setAlphaComponent(accent, 0x55),
                    0xE60D1017.toInt(),
                )
                val (idleBg, idleInk) = resolveContrastPair(0xE00D1017.toInt(), Color.WHITE, darkInk, 3.0)
                val (activeBg, activeInk) = resolveContrastPair(activeBase, Color.WHITE, darkInk, 3.0)
                val (hdrBg, hdrInk) = resolveContrastPair(0xE80D1017.toInt(), Color.WHITE, darkInk, 4.5)
                idleFillColor = idleBg
                idleIconTint = idleInk
                activeFillColor = activeBg
                activeIconTint = activeInk
                idleStrokeColor = ColorUtils.setAlphaComponent(accent, 0x8A)
                activeStrokeColor = accent
                neonGlowColor = ColorUtils.setAlphaComponent(accent, 0xCC)
                strokePx = dp(1.75f)
                headerBgColor = hdrBg
                headerStrokeColor = accent
                headerTextColor = hdrInk
            }
        }
        glowPaint.color = neonGlowColor
        strokePaint.strokeWidth = strokePx
    }

    /**
     * Ensures worst-case contrast across both black and white backdrops strictly meets [minRatio].
     * If translucent alpha causes both preferred inks to drop below [minRatio], steps fill alpha
     * upward (up to 0xFF) until contrast clears [minRatio].
     */
    private fun resolveContrastPair(
        baseFillColor: Int,
        preferredLight: Int,
        preferredDark: Int,
        minRatio: Double,
    ): Pair<Int, Int> {
        var alpha = Color.alpha(baseFillColor).coerceIn(0, 0xFF)
        while (true) {
            val candidateFill = ColorUtils.setAlphaComponent(baseFillColor, alpha)
            val ink = bestWorstCaseInkOrNull(candidateFill, preferredLight, preferredDark, minRatio)
                ?: bestWorstCaseInkOrNull(candidateFill, Color.WHITE, Color.BLACK, minRatio)
            if (ink != null) {
                return candidateFill to ink
            }
            if (alpha >= 0xFF) break
            alpha = minOf(0xFF, alpha + 8)
        }
        val opaque = ColorUtils.setAlphaComponent(baseFillColor, 0xFF)
        val whiteContrast = ColorUtils.calculateContrast(Color.WHITE, opaque)
        val blackContrast = ColorUtils.calculateContrast(Color.BLACK, opaque)
        return opaque to if (whiteContrast >= blackContrast) Color.WHITE else Color.BLACK
    }

    private fun bestWorstCaseInkOrNull(
        fillColor: Int,
        lightInk: Int,
        darkInk: Int,
        minRatio: Double,
    ): Int? {
        val alpha = Color.alpha(fillColor)
        val lightWorst: Double
        val darkWorst: Double
        if (alpha >= 0xFE) {
            val opaque = ColorUtils.setAlphaComponent(fillColor, 0xFF)
            lightWorst = ColorUtils.calculateContrast(lightInk, opaque)
            darkWorst = ColorUtils.calculateContrast(darkInk, opaque)
        } else {
            val overBlack = ColorUtils.compositeColors(fillColor, Color.BLACK)
            val overWhite = ColorUtils.compositeColors(fillColor, Color.WHITE)
            lightWorst = minOf(
                ColorUtils.calculateContrast(lightInk, overBlack),
                ColorUtils.calculateContrast(lightInk, overWhite),
            )
            darkWorst = minOf(
                ColorUtils.calculateContrast(darkInk, overBlack),
                ColorUtils.calculateContrast(darkInk, overWhite),
            )
        }
        val bestWorst = maxOf(lightWorst, darkWorst)
        if (bestWorst < minRatio) return null
        return if (lightWorst >= darkWorst) lightInk else darkInk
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
        platterRect.set(pivotX - r3, pivotY - r3, pivotX + r3, pivotY + r3)
        platterPath.reset()
        platterPath.moveTo(pivotX, pivotY)
        platterPath.arcTo(platterRect, startAngle, 180f, false)
        platterPath.close()
        combinedRingClipPath.reset()
        for (i in 0 until activeSliceCount) {
            combinedRingClipPath.addPath(sliceSlots[i].path)
        }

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
            val batteryStr = NumberFormat.getPercentInstance().format(batteryLevel / 100.0)
            statusLabel = context.getString(R.string.eos_pie_status_header, timeStr, batteryStr)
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

            buildFilletedAnnularSectorPath(
                out = slot.path,
                cx = pivotX,
                cy = pivotY,
                innerR = rIn,
                outerR = rOut,
                startDeg = sliceStart,
                sweepDeg = sliceSweep,
                cornerRadiusPx = sliceCornerRadiusPx,
                scratchRect = filletScratchRect,
            )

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
        if (pureBlackActive || disableWindowBlurs || isPowerSaveActive) return false
        return hardwareBlurAvailableOverrideForTest ?: crossWindowBlurEnabled
    }

    private fun updateBackdropBlur() {
        val pieGlassActive = glassSpec.isSurfaceActive(GlassSurface.PIE)
        if ((config.style == PieVisualStyle.FROSTED_GLASS || pieGlassActive) &&
            isBackdropBlurAllowed()
        ) {
            backdropView.visibility = VISIBLE
            val blurDrawable = backgroundBlurDrawable ?: runCatching {
                viewRootImpl?.createBackgroundBlurDrawable()
            }.getOrNull()?.also { backgroundBlurDrawable = it }
            if (blurDrawable != null) {
                val baseRadius = dp(BLUR_RADIUS_DP).roundToInt()
                val blurRadius = if (pieGlassActive) {
                    glassSpec.scaledBlurRadiusPx(baseRadius).takeIf { it > 0 } ?: baseRadius
                } else {
                    baseRadius
                }
                blurDrawable.setBlurRadius(blurRadius)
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
        // In Battery Saver (or when animators are disabled), skip open animation to save GPU/frame power.
        if (!ValueAnimator.areAnimatorsEnabled() || isPowerSaveActive) {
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

    private fun isLightPieTheme(): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES

    private fun dp(value: Float): Float = value * density

    private inner class PieCanvasView(context: Context) : View(context) {

        override fun hasOverlappingRendering(): Boolean = false

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (activeSliceCount <= 0) return

            canvas.save()
            canvas.scale(openProgress, openProgress, pivotX, pivotY)

            val drawFrostedPlatter =
                (config.style == PieVisualStyle.FROSTED_GLASS ||
                    glassSpec.isSurfaceActive(GlassSurface.PIE)) &&
                    isBackdropBlurAllowed()
            if (drawFrostedPlatter) {
                platterPaint.color =
                    if (isLightPieTheme()) PLATTER_TINT_LIGHT else PLATTER_TINT_DARK
                canvas.drawPath(platterPath, platterPaint)
            }

            val isNeon = config.style == PieVisualStyle.NEON
            // Skip BlurMaskFilter glow while animating or in Battery Saver to avoid per-frame blur rasterization.
            val drawNeonGlow = isNeon && !isPowerSaveActive && openProgress >= 0.999f
            for (i in 0 until activeSliceCount) {
                val slot = sliceSlots[i]
                if (drawNeonGlow && slot.active) {
                    canvas.drawPath(slot.path, glowPaint)
                }
                fillPaint.color = if (slot.active) activeFillColor else idleFillColor
                canvas.drawPath(slot.path, fillPaint)

                strokePaint.color = if (slot.active) activeStrokeColor else idleStrokeColor
                if (Color.alpha(strokePaint.color) > 0) {
                    canvas.drawPath(slot.path, strokePaint)
                }
            }

            if (glassSpec.isSurfaceActive(GlassSurface.PIE) && activeSliceCount > 0) {
                val outerR = currentRadii.outerMaxPx
                val originX = pivotX - outerR
                val originY = pivotY - outerR
                val lightTheme = isLightPieTheme()
                val saveRing = canvas.save()
                canvas.clipPath(combinedRingClipPath)
                canvas.translate(originX, originY)
                glassRenderer.draw(
                    canvas = canvas,
                    width = outerR * 2f,
                    height = outerR * 2f,
                    radiusTopLeft = outerR,
                    radiusTopRight = outerR,
                    radiusBottomRight = outerR,
                    radiusBottomLeft = outerR,
                    spec = glassSpec,
                    density = density,
                    lightDir = glassLightDir,
                    touchX = outerR,
                    touchY = outerR,
                    touchAlpha = 0f,
                    isLightTheme = lightTheme,
                    tintOverlayAlphaOverride = 0f,
                )
                canvas.restoreToCount(saveRing)

                if (openProgress >= 0.999f) {
                    for (i in 0 until activeSliceCount) {
                        val activeSlot = sliceSlots[i]
                        if (activeSlot.active) {
                            val saveActive = canvas.save()
                            canvas.clipPath(activeSlot.path)
                            canvas.translate(originX, originY)
                            glassRenderer.draw(
                                canvas = canvas,
                                width = outerR * 2f,
                                height = outerR * 2f,
                                radiusTopLeft = outerR,
                                radiusTopRight = outerR,
                                radiusBottomRight = outerR,
                                radiusBottomLeft = outerR,
                                spec = glassSpec,
                                density = density,
                                lightDir = glassLightDir,
                                touchX = activeSlot.iconCenterX - originX,
                                touchY = activeSlot.iconCenterY - originY,
                                touchAlpha = 0.45f,
                                isLightTheme = lightTheme,
                                tintOverlayAlphaOverride = 0f,
                            )
                            canvas.restoreToCount(saveActive)
                            break
                        }
                    }
                }
            }

            for (i in 0 until activeSliceCount) {
                iconCache[sliceSlots[i].action]?.draw(canvas)
            }

            if (config.showStatus && statusLabel.isNotEmpty()) {
                val corner = dp(14f)
                pillPaint.color = headerBgColor
                canvas.drawRoundRect(headerPillRect, corner, corner, pillPaint)
                if (Color.alpha(headerStrokeColor) > 0) {
                    pillStrokePaint.color = headerStrokeColor
                    canvas.drawRoundRect(headerPillRect, corner, corner, pillStrokePaint)
                }
                if (glassSpec.isSurfaceActive(GlassSurface.PIE)) {
                    val savePill = canvas.save()
                    canvas.translate(headerPillRect.left, headerPillRect.top)
                    glassRenderer.draw(
                        canvas = canvas,
                        width = headerPillRect.width(),
                        height = headerPillRect.height(),
                        radiusTopLeft = corner,
                        radiusTopRight = corner,
                        radiusBottomRight = corner,
                        radiusBottomLeft = corner,
                        spec = glassSpec,
                        density = density,
                        lightDir = glassLightDir,
                        touchX = headerPillRect.width() * 0.5f,
                        touchY = headerPillRect.height() * 0.5f,
                        touchAlpha = 0f,
                        isLightTheme = isLightPieTheme(),
                        tintOverlayAlphaOverride = 0f,
                        maxRimWidthPx = dp(HEADER_PILL_MAX_RIM_DP),
                    )
                    lastHeaderRimWidthPxForTest = glassRenderer.lastRimWidthPx
                    canvas.restoreToCount(savePill)
                }
                headerTextPaint.color = headerTextColor
                val textY = headerCenterY - ((headerTextPaint.descent() + headerTextPaint.ascent()) * 0.5f)
                canvas.drawText(statusLabel, headerCenterX, textY, headerTextPaint)
            }

            canvas.restore()
        }
    }

    companion object {
        internal const val SLICE_CORNER_RADIUS_DP = 9f
        internal const val PLATTER_TINT_DARK = 0x18FFFFFF
        internal const val PLATTER_TINT_LIGHT = 0x22FFFFFF
        private const val SLICE_GAP_DEG = 2.4f
        private const val ICON_SIZE_DP = 22f
        private const val HEADER_TEXT_SP = 13f
        private const val HEADER_VERTICAL_MARGIN_DP = 48f
        private const val HEADER_RING_GAP_DP = 12f
        private const val BLUR_RADIUS_DP = 24f
        private const val HEADER_PILL_MAX_RIM_DP = 4f
        private const val OPEN_ANIM_DURATION_MS = 140L
    }
}

/**
 * Builds an annular sector [Path] with true `C^1`-tangent circular corner fillets at all four
 * radial-to-arc intersections (avoiding `CornerPathEffect`, which Skia skips on conic `arcTo`
 * joins). Clamps outer and inner fillet radii safely against radial depth and angular span while
 * guaranteeing `tIn <= tOut` along both radial edges.
 */
internal fun buildFilletedAnnularSectorPath(
    out: Path,
    cx: Float,
    cy: Float,
    innerR: Float,
    outerR: Float,
    startDeg: Float,
    sweepDeg: Float,
    cornerRadiusPx: Float,
) {
    buildFilletedAnnularSectorPath(
        out = out,
        cx = cx,
        cy = cy,
        innerR = innerR,
        outerR = outerR,
        startDeg = startDeg,
        sweepDeg = sweepDeg,
        cornerRadiusPx = cornerRadiusPx,
        scratchRect = RectF(),
    )
}

internal fun buildFilletedAnnularSectorPath(
    out: Path,
    cx: Float,
    cy: Float,
    innerR: Float,
    outerR: Float,
    startDeg: Float,
    sweepDeg: Float,
    cornerRadiusPx: Float,
    scratchRect: RectF,
) {
    out.reset()
    val radialDepth = outerR - innerR
    if (radialDepth <= 1e-3f || outerR <= 1e-3f || sweepDeg <= 1e-3f) {
        return
    }
    val safeInnerR = innerR.coerceAtLeast(0f)
    val endDeg = startDeg + sweepDeg
    val startRad = Math.toRadians(startDeg.toDouble())
    val endRad = Math.toRadians(endDeg.toDouble())

    if (cornerRadiusPx <= 1e-3f || safeInnerR <= 1e-3f || sweepDeg >= 359.9f) {
        out.moveTo(
            cx + (safeInnerR * cos(startRad)).toFloat(),
            cy + (safeInnerR * sin(startRad)).toFloat(),
        )
        out.lineTo(
            cx + (outerR * cos(startRad)).toFloat(),
            cy + (outerR * sin(startRad)).toFloat(),
        )
        scratchRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        out.arcTo(scratchRect, startDeg, sweepDeg, false)
        out.lineTo(
            cx + (safeInnerR * cos(endRad)).toFloat(),
            cy + (safeInnerR * sin(endRad)).toFloat(),
        )
        if (safeInnerR > 1e-3f) {
            scratchRect.set(cx - safeInnerR, cy - safeInnerR, cx + safeInnerR, cy + safeInnerR)
            out.arcTo(scratchRect, endDeg, -sweepDeg, false)
        }
        out.close()
        return
    }

    val sweepRad = Math.toRadians(sweepDeg.toDouble())
    val s = sin(min(sweepRad * 0.42, Math.PI / 3.0)).toFloat()
    val maxRadialFillet = 0.42f * radialDepth

    val rOut = minOf(cornerRadiusPx, maxRadialFillet, outerR * s / (1f + s)).coerceAtLeast(0f)
    val dOut = outerR - rOut
    val alphaOutRad = if (rOut > 1e-4f && dOut > 1e-4f) {
        asin((rOut / dOut).coerceIn(0f, 0.9999f).toDouble())
    } else {
        0.0
    }
    val alphaOutDeg = Math.toDegrees(alphaOutRad).toFloat()
    val tOut = sqrt(max(0f, dOut * dOut - rOut * rOut))

    val maxRInForOrder =
        max(0f, (tOut * tOut - safeInnerR * safeInnerR) / max(1e-3f, 2f * safeInnerR))
    val rIn = minOf(
        cornerRadiusPx,
        maxRadialFillet,
        safeInnerR * s / max(1e-3f, 1f - s),
        maxRInForOrder,
    ).coerceAtLeast(0f)
    val dIn = safeInnerR + rIn
    val alphaInRad = if (rIn > 1e-4f && dIn > 1e-4f) {
        asin((rIn / dIn).coerceIn(0f, 0.9999f).toDouble())
    } else {
        0.0
    }
    val alphaInDeg = Math.toDegrees(alphaInRad).toFloat()
    val tIn = sqrt(max(0f, dIn * dIn - rIn * rIn))

    out.moveTo(
        cx + (tOut * cos(startRad)).toFloat(),
        cy + (tOut * sin(startRad)).toFloat(),
    )

    if (rOut > 1e-4f) {
        val cOsAngle = startRad + alphaOutRad
        val cOsX = cx + (dOut * cos(cOsAngle)).toFloat()
        val cOsY = cy + (dOut * sin(cOsAngle)).toFloat()
        scratchRect.set(cOsX - rOut, cOsY - rOut, cOsX + rOut, cOsY + rOut)
        out.arcTo(scratchRect, startDeg - 90f, 90f + alphaOutDeg, false)
    }

    val outerSweep = (sweepDeg - 2f * alphaOutDeg).coerceAtLeast(0f)
    if (outerSweep > 1e-4f) {
        scratchRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        out.arcTo(scratchRect, startDeg + alphaOutDeg, outerSweep, false)
    }

    if (rOut > 1e-4f) {
        val cOeAngle = endRad - alphaOutRad
        val cOeX = cx + (dOut * cos(cOeAngle)).toFloat()
        val cOeY = cy + (dOut * sin(cOeAngle)).toFloat()
        scratchRect.set(cOeX - rOut, cOeY - rOut, cOeX + rOut, cOeY + rOut)
        out.arcTo(scratchRect, endDeg - alphaOutDeg, 90f + alphaOutDeg, false)
    }

    out.lineTo(
        cx + (tIn * cos(endRad)).toFloat(),
        cy + (tIn * sin(endRad)).toFloat(),
    )

    if (rIn > 1e-4f) {
        val cIeAngle = endRad - alphaInRad
        val cIeX = cx + (dIn * cos(cIeAngle)).toFloat()
        val cIeY = cy + (dIn * sin(cIeAngle)).toFloat()
        scratchRect.set(cIeX - rIn, cIeY - rIn, cIeX + rIn, cIeY + rIn)
        out.arcTo(scratchRect, endDeg + 90f, 90f - alphaInDeg, false)
    }

    val innerSweep = (sweepDeg - 2f * alphaInDeg).coerceAtLeast(0f)
    if (innerSweep > 1e-4f) {
        scratchRect.set(cx - safeInnerR, cy - safeInnerR, cx + safeInnerR, cy + safeInnerR)
        out.arcTo(scratchRect, endDeg - alphaInDeg, -innerSweep, false)
    }

    if (rIn > 1e-4f) {
        val cIsAngle = startRad + alphaInRad
        val cIsX = cx + (dIn * cos(cIsAngle)).toFloat()
        val cIsY = cy + (dIn * sin(cIsAngle)).toFloat()
        scratchRect.set(cIsX - rIn, cIsY - rIn, cIsX + rIn, cIsY + rIn)
        out.arcTo(scratchRect, startDeg + alphaInDeg - 180f, 90f - alphaInDeg, false)
    }

    out.close()
}
