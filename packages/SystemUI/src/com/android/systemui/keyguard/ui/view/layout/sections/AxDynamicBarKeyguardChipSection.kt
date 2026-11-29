package com.android.systemui.keyguard.ui.view.layout.sections

import android.content.Context
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import com.android.axion.compose.host.AxComposeView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.compose.theme.PlatformTheme
import com.android.systemui.axdynamicbar.model.IslandEvent
import com.android.systemui.axdynamicbar.ui.AxDynamicBarChipViewModel
import com.android.systemui.axdynamicbar.ui.compose.AxDynamicBarKeyguardChip
import com.android.systemui.keyguard.domain.interactor.KeyguardClockInteractor
import com.android.systemui.keyguard.shared.model.ClockSize
import com.android.systemui.keyguard.shared.model.KeyguardSection
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds
import com.android.systemui.res.R
import com.android.systemui.media.MediaViewController
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.statusbar.KeyguardIndicationController
import com.android.systemui.util.ScrimUtils
import com.android.systemui.util.WallpaperDepthUtils
import javax.inject.Inject
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val CHIP_ABOVE_LOCK_MARGIN_DP = 12f
private const val EXPANDED_BOTTOM_PROTECTION_DP = 16f
private const val UNSET = -1

private fun extraBottomMarginPx(context: Context): Int =
    context.resources.getDimensionPixelSize(R.dimen.ax_dynamic_bar_keyguard_chip_extra_bottom_margin)

private val HIDDEN_VIEW_IDS = listOf(
    R.id.shared_notification_container,
    R.id.notificationShelf,
    R.id.bc_smartspace_view,
    R.id.smartspace_card_pager,
    R.id.smartspace_page_indicator,
    R.id.keyguard_slice_view,
    R.id.keyguard_weather_area,
)

private fun Float.dpToPx(context: Context): Int =
    (this * context.resources.displayMetrics.density + 0.5f).toInt()

class AxDynamicBarKeyguardChipSection
@Inject
constructor(
    @ShadeDisplayAware private val context: Context,
    private val viewModel: AxDynamicBarChipViewModel,
    private val indicationController: KeyguardIndicationController,
    private val clockInteractor: KeyguardClockInteractor,
) : KeyguardSection() {

    private val chipViewId = R.id.ax_dynamic_bar_keyguard_chip
    private var bindHandle: DisposableHandle? = null
    private var expansionHandle: DisposableHandle? = null
    private var enforceAction: Runnable? = null
    private var cachedHiddenTargets: List<View> = emptyList()
    private var cachedTargetsRoot: View? = null
    private var viewsCurrentlyHidden = false

    override fun addViews(constraintLayout: ConstraintLayout) {
        cachedHiddenTargets = emptyList()
        cachedTargetsRoot = null
        val composeView = AxComposeView(context).apply { id = chipViewId }
        constraintLayout.addView(composeView)
    }

    override fun bindData(constraintLayout: ConstraintLayout) {
        // Dispose any prior binding handles before re-binding to prevent duplicate collectors.
        bindHandle?.dispose()
        bindHandle = null
        expansionHandle?.dispose()
        expansionHandle = null
        cachedHiddenTargets = emptyList()
        cachedTargetsRoot = null

        val composeView: AxComposeView = constraintLayout.requireViewById(chipViewId)

        if (viewModel.isEnabled.value && viewModel.isKeyguardEnabled.value && viewModel.isOnKeyguard.value) {
            indicationController.setSuppressIndication(true)
        }

        composeView.setContent {
            PlatformTheme {
                AxDynamicBarKeyguardChip(viewModel = viewModel)
            }
        }

        bindHandle = composeView.repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                combine(viewModel.isOnKeyguard, viewModel.isEnabled, viewModel.isKeyguardEnabled) { onKg, enabled, kgEnabled ->
                    onKg && enabled && kgEnabled
                }.collect { active ->
                    indicationController.setSuppressIndication(active)
                    if (!active) {
                        restoreAllLockscreenViews(constraintLayout, composeView)
                    }
                }
            }
        }

        expansionHandle = composeView.repeatWhenAttached {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                val scope = this
                var collapseFallbackJob: Job? = null
                scope.launch {
                    viewModel.keyguardExpansion.collapseSettled.collect {
                        if (!viewModel.keyguardExpansion.isExpanded.value) {
                            collapseFallbackJob?.cancel()
                            collapseFallbackJob = null
                            restoreAllLockscreenViews(constraintLayout, composeView)
                        }
                    }
                }
                scope.launch {
                    viewModel.isKeyguardExpanded.collectLatest { expanded ->
                        if (expanded) {
                            clockInteractor.clockSize.collect { size ->
                                if (size != ClockSize.SMALL) {
                                    clockInteractor.setClockSize(ClockSize.SMALL)
                                }
                            }
                        }
                    }
                }
                scope.launch {
                    combine(viewModel.isKeyguardExpanded, viewModel.chipState) { expanded, chipState ->
                        expanded && chipState?.event is IslandEvent.Media
                    }.distinctUntilChanged().collect { expandedMusicOpen ->
                        com.android.systemui.media.MediaViewController.getOrNull()
                            ?.setExpandedMusicOpen(expandedMusicOpen)
                    }
                }
                combine(viewModel.isKeyguardExpanded, viewModel.isLowUdfps) { expanded, lowUdfps ->
                    expanded to lowUdfps
                }.collect { (expanded, lowUdfps) ->
                    collapseFallbackJob?.cancel()
                    collapseFallbackJob = null
                    onExpandedStateChanged(constraintLayout, composeView, expanded, lowUdfps)
                    if (!expanded && viewsCurrentlyHidden) {
                        if (!viewModel.isOnKeyguard.value || !viewModel.isEnabled.value) {
                            restoreAllLockscreenViews(constraintLayout, composeView)
                        } else {
                            // Safety fallback in case unlock/recomposition interrupts collapseSettled.
                            collapseFallbackJob =
                                scope.launch {
                                    delay(600L)
                                    if (!viewModel.keyguardExpansion.isExpanded.value && viewsCurrentlyHidden) {
                                        restoreAllLockscreenViews(constraintLayout, composeView)
                                    }
                                }
                        }
                    }
                }
            }
        }
    }

    private fun restoreAllLockscreenViews(constraintLayout: ConstraintLayout, composeView: View?) {
        rebindPreDrawAction(constraintLayout, expanded = false)
        WallpaperDepthUtils.get()?.setDynamicBarExpanded(false)
        composeView?.let { applyCollapsedLp(it, viewModel.isLowUdfps.value) }
        setHiddenViewsVisibility(constraintLayout, View.VISIBLE)
        viewsCurrentlyHidden = false
    }

    private fun onExpandedStateChanged(
        constraintLayout: ConstraintLayout,
        composeView: View,
        expanded: Boolean,
        lowUdfps: Boolean,
    ) {
        WallpaperDepthUtils.get()?.setDynamicBarExpanded(expanded)
        rebindPreDrawAction(constraintLayout, expanded)
        TransitionManager.endTransitions(constraintLayout)
        if (expanded) {
            viewsCurrentlyHidden = true
            setHiddenViewsVisibility(constraintLayout, View.INVISIBLE)
            applyExpandedLp(composeView)
        }
    }

    private fun rebindPreDrawAction(constraintLayout: ConstraintLayout, expanded: Boolean) {
        enforceAction?.let { ScrimUtils.get().removeKeyguardPreDrawAction(it) }
        enforceAction = if (expanded) {
            Runnable { enforceHidden(constraintLayout) }.also {
                ScrimUtils.get().addKeyguardPreDrawAction(it)
            }
        } else null
    }

    private fun hiddenTargets(constraintLayout: ConstraintLayout): List<View> {
        val root = constraintLayout.rootView
        if (cachedTargetsRoot === root &&
            cachedHiddenTargets.isNotEmpty() &&
            cachedHiddenTargets.all { it.isAttachedToWindow }
        ) {
            return cachedHiddenTargets
        }
        val resolved = HIDDEN_VIEW_IDS.mapNotNull { root.findViewById<View>(it) }
        cachedTargetsRoot = root
        cachedHiddenTargets = resolved
        return resolved
    }

    private fun setHiddenViewsVisibility(constraintLayout: ConstraintLayout, visibility: Int) {
        hiddenTargets(constraintLayout).forEach { v ->
            v.alpha = 1f
            if (v.visibility != visibility) v.visibility = visibility
        }
        WallpaperDepthUtils.get()?.let {
            if (visibility == View.INVISIBLE) it.hideDepthWallpaper()
            else it.updateDepthWallpaperVisibility()
        }
    }

    private fun enforceHidden(constraintLayout: ConstraintLayout) {
        hiddenTargets(constraintLayout).forEach { v ->
            if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE
        }
    }

    override fun applyConstraints(constraintSet: ConstraintSet) {
        val expanded = viewModel.isKeyguardExpanded.value
        val lowUdfps = viewModel.isLowUdfps.value
        val bottomProtectionPx = EXPANDED_BOTTOM_PROTECTION_DP.dpToPx(context)
        val chipAboveLockPx = CHIP_ABOVE_LOCK_MARGIN_DP.dpToPx(context)
        val extraBottomPx = extraBottomMarginPx(context)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        constraintSet.apply {
            when {
                expanded -> {
                    constrainWidth(chipViewId, ConstraintSet.MATCH_CONSTRAINT)
                    constrainHeight(chipViewId, ConstraintSet.MATCH_CONSTRAINT)
                    connect(chipViewId, ConstraintSet.TOP, ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL, ConstraintSet.BOTTOM)
                    connect(chipViewId, ConstraintSet.BOTTOM, R.id.device_entry_icon_view, ConstraintSet.TOP, bottomProtectionPx)
                    connect(chipViewId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
                    connect(chipViewId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                }
                lowUdfps -> {
                    constrainWidth(chipViewId, wrap)
                    constrainHeight(chipViewId, wrap)
                    connect(chipViewId, ConstraintSet.BOTTOM, R.id.device_entry_icon_view, ConstraintSet.TOP, chipAboveLockPx + extraBottomPx)
                    connect(chipViewId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
                    connect(chipViewId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
                }
                else -> {
                    constrainWidth(chipViewId, wrap)
                    constrainHeight(chipViewId, wrap)
                    connect(chipViewId, ConstraintSet.BOTTOM, R.id.start_button, ConstraintSet.BOTTOM, extraBottomPx)
                    connect(chipViewId, ConstraintSet.START, R.id.start_button, ConstraintSet.END)
                    connect(chipViewId, ConstraintSet.END, R.id.end_button, ConstraintSet.START)
                }
            }
        }
    }

    private fun applyExpandedLp(composeView: View) {
        val lp = composeView.layoutParams as ConstraintLayout.LayoutParams
        val bottomProtectionPx = EXPANDED_BOTTOM_PROTECTION_DP.dpToPx(context)
        lp.width = ConstraintLayout.LayoutParams.MATCH_PARENT
        lp.height = 0
        lp.topToBottom = ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL
        lp.bottomToTop = R.id.device_entry_icon_view
        lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        lp.topMargin = 0
        lp.bottomMargin = bottomProtectionPx
        lp.topToTop = UNSET
        lp.bottomToBottom = UNSET
        lp.startToEnd = UNSET
        lp.endToStart = UNSET
        composeView.layoutParams = lp
    }

    private fun applyCollapsedLp(composeView: View, lowUdfps: Boolean) {
        val lp = composeView.layoutParams as ConstraintLayout.LayoutParams
        val extraBottomPx = extraBottomMarginPx(context)
        lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
        lp.topMargin = 0
        lp.topToTop = UNSET
        lp.topToBottom = UNSET
        if (lowUdfps) {
            lp.bottomToTop = R.id.device_entry_icon_view
            lp.bottomToBottom = UNSET
            lp.bottomMargin = CHIP_ABOVE_LOCK_MARGIN_DP.dpToPx(context) + extraBottomPx
            lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            lp.startToEnd = UNSET
            lp.endToStart = UNSET
        } else {
            lp.bottomToBottom = R.id.start_button
            lp.bottomToTop = UNSET
            lp.bottomMargin = extraBottomPx
            lp.startToEnd = R.id.start_button
            lp.endToStart = R.id.end_button
            lp.startToStart = UNSET
            lp.endToEnd = UNSET
        }
        composeView.layoutParams = lp
    }

    override fun removeViews(constraintLayout: ConstraintLayout) {
        TransitionManager.endTransitions(constraintLayout)
        enforceAction?.let { ScrimUtils.get().removeKeyguardPreDrawAction(it) }
        enforceAction = null
        setHiddenViewsVisibility(constraintLayout, View.VISIBLE)
        viewsCurrentlyHidden = false
        WallpaperDepthUtils.get()?.setDynamicBarExpanded(false)
        MediaViewController.getOrNull()?.setExpandedMusicOpen(false)
        expansionHandle?.dispose()
        expansionHandle = null
        bindHandle?.dispose()
        bindHandle = null
        cachedHiddenTargets = emptyList()
        cachedTargetsRoot = null
        indicationController.setSuppressIndication(false)
        constraintLayout.removeView(chipViewId)
    }
}
