/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.volume.dialog.sliders.ui

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.LayoutRes
import androidx.compose.ui.util.fastForEachIndexed
import com.android.app.tracing.coroutines.launchInTraced
import com.android.app.tracing.coroutines.launchTraced
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.common.shared.colors.BlurPanelColors.panelWithSE0
import com.android.systemui.cos.VolumePanelLook
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.ViewGlassBinder
import com.android.systemui.res.R
import com.android.systemui.util.children
import com.android.systemui.volume.dialog.dagger.scope.VolumeDialogScope
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogExpansionInteractor
import com.android.systemui.volume.dialog.sliders.dagger.VolumeDialogSliderComponent
import com.android.systemui.volume.dialog.sliders.ui.viewmodel.VolumeDialogSliderUiModel
import com.android.systemui.volume.dialog.sliders.ui.viewmodel.VolumeDialogSlidersViewModel
import com.android.systemui.volume.dialog.ui.binder.ViewBinder
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import com.android.systemui.window.domain.interactor.WindowRootViewBlurInteractor
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach

@VolumeDialogScope
class VolumeDialogSlidersViewBinder
@Inject
constructor(
    private val viewModel: VolumeDialogSlidersViewModel,
    private val dialogViewModel: VolumeDialogViewModel,
    private val expansionInteractor: VolumeDialogExpansionInteractor,
    private val windowRootViewBlurInteractor: WindowRootViewBlurInteractor,
) : ViewBinder {

    override fun CoroutineScope.bind(view: View) {

        val floatingSlidersContainer: ViewGroup =
            view.requireViewById(R.id.volume_dialog_floating_sliders_container)
        val mainSliderContainer: View =
            view.requireViewById(R.id.volume_dialog_main_slider_container)
        val background: View = view.requireViewById(R.id.volume_dialog_background)
        val bottomSection: View = view.requireViewById(R.id.volume_dialog_bottom_section_container)
        val topSection: View = view.requireViewById(R.id.volume_dialog_top_section_container)
        val sliderGlassBinders = HashMap<View, ViewGlassBinder>()
        val modifiedBlurViews = HashSet<View>()
        val glassRepo = ExpressiveGlassRepository.getOrNull()
        val baseBlurRadiusPx = if (viewModel.showBlur) {
            view.context.resources.getDimensionPixelSize(
                R.dimen.volume_dialog_background_surface_blur_radius
            )
        } else {
            0
        }

        launchTraced("VDSVB#expressiveGlassCleanup") {
            try {
                awaitCancellation()
            } finally {
                for (binder in sliderGlassBinders.values) {
                    binder.detach()
                }
                sliderGlassBinders.clear()
                modifiedBlurViews.clear()
            }
        }

        launchTraced("VDSVB#addTouchableBounds") {
            dialogViewModel.addTouchableBounds(mainSliderContainer, floatingSlidersContainer)
        }

        val look = expansionInteractor.look
        if (look != null) {
            val host =
                object : VolumePanelLook.PanelHost {
                    override val mainSliderContainer = mainSliderContainer
                    override val floatingSlidersContainer = floatingSlidersContainer
                    override val showBlur = viewModel.showBlur
                    override val isBlurSupported =
                        windowRootViewBlurInteractor.isBlurCurrentlySupported
                    override val isExpanded = expansionInteractor.isExpanded

                    override fun toggleExpanded() {
                        expansionInteractor.toggle()
                        dialogViewModel.resetDialogTimeout()
                    }

                    override fun addTouchableBounds(vararg views: View) {
                        launchTraced("VDSVB#lookTouchableBounds") {
                            dialogViewModel.addTouchableBounds(*views)
                        }
                    }
                }
            with(look) { bindPanel(view, host) }
        }

        val overscrollEnabled = look?.overscrollEnabled ?: true
        // Each emission rebinds every slider. Run the bindings in a job of their own and cancel it
        // on the next emission, or the previous overscroll binders keep driving the translation of
        // the same views alongside the new ones.
        var slidersJob: Job? = null
        viewModel.sliders
            .onEach { uiModel ->
                slidersJob?.cancel()
                slidersJob =
                    launchTraced("VDSVB#bindSliders") {
                        bindSliders(
                            uiModel = uiModel,
                            look = look,
                            overscrollEnabled = overscrollEnabled,
                            floatingSlidersContainer = floatingSlidersContainer,
                            mainSliderContainer = mainSliderContainer,
                            mainViewsToAnimate =
                                arrayOf(mainSliderContainer, background, bottomSection, topSection),
                            sliderGlassBinders = sliderGlassBinders,
                            baseBlurRadiusPx = baseBlurRadiusPx,
                            glassRepo = glassRepo,
                            modifiedBlurViews = modifiedBlurViews,
                        )
                    }
            }
            .launchInTraced("VDSVB#sliders", this)

        if (viewModel.showBlur && look == null) {
            val glassSpecFlow = glassRepo?.spec ?: flowOf(ExpressiveGlassSpec())
            launchTraced("VDSVB#isBlurCurrentlySupported") {
                combine(
                    windowRootViewBlurInteractor.isBlurCurrentlySupported,
                    glassSpecFlow,
                ) { supported, spec ->
                    supported to spec
                }.collect { (supported, spec) ->
                    for (child in floatingSlidersContainer.children) {
                        child.setIsBlurSupported(supported)
                        child.applySliderGlassBlur(
                            supported = supported,
                            spec = spec,
                            baseBlurRadiusPx = baseBlurRadiusPx,
                            modifiedViews = modifiedBlurViews,
                        )
                    }
                }
            }
        }
    }

    private fun CoroutineScope.bindSliders(
        uiModel: VolumeDialogSliderUiModel,
        look: VolumePanelLook?,
        overscrollEnabled: Boolean,
        floatingSlidersContainer: ViewGroup,
        mainSliderContainer: View,
        mainViewsToAnimate: Array<View>,
        sliderGlassBinders: MutableMap<View, ViewGlassBinder>,
        baseBlurRadiusPx: Int,
        glassRepo: ExpressiveGlassRepository?,
        modifiedBlurViews: MutableSet<View>,
    ) {
        bindSlider(
            uiModel.sliderComponent,
            mainSliderContainer,
            if (overscrollEnabled) mainViewsToAnimate else emptyArray(),
        )

        val floatingSliderViewBinders = uiModel.floatingSliderComponent
        val floatingSliderViewLayoutId =
            when {
                !viewModel.isVolumeDialogVertical ->
                    R.layout.volume_dialog_slider_floating_horizontal
                look != null -> look.floatingSliderLayout
                else -> R.layout.volume_dialog_slider_floating
            }
        floatingSlidersContainer.ensureChildCount(
            viewLayoutId = floatingSliderViewLayoutId,
            count = floatingSliderViewBinders.size,
        )
        if (look == null) {
            val currentChildren = floatingSlidersContainer.children.toSet()
            val staleChildren = sliderGlassBinders.keys - currentChildren
            for (stale in staleChildren) {
                sliderGlassBinders.remove(stale)?.detach()
                modifiedBlurViews.remove(stale)
            }
        }
        floatingSliderViewBinders.fastForEachIndexed { index, sliderComponent ->
            val sliderContainer = floatingSlidersContainer.getChildAt(index)
            if (look != null) {
                look.onFloatingSliderAdded(sliderContainer)
            } else if (viewModel.showBlur) {
                sliderContainer.updateBackground(
                    sliderGlassBinders = sliderGlassBinders,
                    baseBlurRadiusPx = baseBlurRadiusPx,
                    glassRepo = glassRepo,
                    modifiedBlurViews = modifiedBlurViews,
                )
            }
            bindSlider(
                sliderComponent,
                sliderContainer,
                if (overscrollEnabled) arrayOf(sliderContainer) else emptyArray(),
            )
        }
    }

    private fun View.updateBackground(
        sliderGlassBinders: MutableMap<View, ViewGlassBinder>,
        baseBlurRadiusPx: Int,
        glassRepo: ExpressiveGlassRepository?,
        modifiedBlurViews: MutableSet<View>,
    ) {
        if (background is LayerDrawable) {
            return
        }
        val surfaceEffect = background as GradientDrawable
        val blurDrawable =
            viewRootImpl.createBackgroundBlurDrawable().apply {
                setCornerRadius(
                    context.resources.getDimension(
                        R.dimen.volume_dialog_floating_slider_background_corner_radius
                    )
                )
                setBlurRadius(
                    context.resources.getDimensionPixelSize(
                        R.dimen.volume_dialog_background_surface_blur_radius
                    )
                )
                setVisible(false, false)
            }
        background = LayerDrawable(arrayOf<Drawable>(blurDrawable, surfaceEffect))
        val cornerRadiusPx = context.resources.getDimension(
            R.dimen.volume_dialog_floating_slider_background_corner_radius
        )
        sliderGlassBinders.remove(this)?.detach()
        sliderGlassBinders[this] = ViewGlassBinder.attach(
            targetView = this,
            surface = GlassSurface.VOLUME_PANEL,
            cornerRadiusPx = cornerRadiusPx,
        )
        val blurSupported = windowRootViewBlurInteractor.isBlurCurrentlySupported.value
        setIsBlurSupported(blurSupported)
        applySliderGlassBlur(
            supported = blurSupported,
            spec = glassRepo?.spec?.value ?: ExpressiveGlassSpec(),
            baseBlurRadiusPx = baseBlurRadiusPx,
            modifiedViews = modifiedBlurViews,
        )
    }

    private fun View.setIsBlurSupported(supported: Boolean) {
        val layers = (background as LayerDrawable)
        (layers.getDrawable(0) as BackgroundBlurDrawable).setVisible(supported, false)
        (layers.getDrawable(1) as GradientDrawable).setColor(panelWithSE0(context, supported))
    }

    private fun View.applySliderGlassBlur(
        supported: Boolean,
        spec: ExpressiveGlassSpec,
        baseBlurRadiusPx: Int,
        modifiedViews: MutableSet<View>,
    ) {
        val layers = background as? LayerDrawable ?: return
        val bd = layers.getDrawable(0) as? BackgroundBlurDrawable ?: return
        if (supported && spec.isSurfaceActive(GlassSurface.VOLUME_PANEL)) {
            bd.setBlurRadius(spec.scaledBlurRadiusPx(baseBlurRadiusPx))
            modifiedViews.add(this)
        } else if (modifiedViews.remove(this)) {
            bd.setBlurRadius(baseBlurRadiusPx)
        }
    }

    private fun CoroutineScope.bindSlider(
        component: VolumeDialogSliderComponent,
        sliderContainer: View,
        viewsToAnimate: Array<View>,
    ) {
        with(component.sliderViewBinder()) { bind(sliderContainer) }
        with(component.overscrollViewBinder()) { bind(sliderContainer, viewsToAnimate) }
    }
}

private fun ViewGroup.ensureChildCount(@LayoutRes viewLayoutId: Int, count: Int) {
    val childCountDelta = childCount - count
    when {
        childCountDelta > 0 -> {
            removeViews(0, childCountDelta)
        }
        childCountDelta < 0 -> {
            val inflater = LayoutInflater.from(context)
            repeat(-childCountDelta) { inflater.inflate(viewLayoutId, this, true) }
        }
    }
}
