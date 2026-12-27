/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.volume

import android.media.AudioManager
import android.os.UserHandle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.cos.VolumePanelLook
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.res.R
import com.android.systemui.volume.StyledVolumePanelLook
import com.android.systemui.volume.StyledVolumePanelLooks
import com.android.systemui.volume.VolumePanelStyle
import com.android.systemui.volume.dialog.appvolume.ui.binder.VolumeDialogAppVolumeButtonViewBinder
import com.android.systemui.volume.dialog.appvolume.ui.viewmodel.VolumeDialogAppVolumeButtonViewModel
import com.android.systemui.volume.dialog.domain.interactor.ExpandedAudioTileDetailsFeatureInteractor
import com.android.systemui.volume.dialog.domain.interactor.VolumeDialogExpansionInteractor
import com.android.systemui.volume.dialog.ui.viewmodel.VolumeDialogViewModel
import com.google.common.truth.Truth.assertThat
import java.util.Optional
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
class VolumePanelStyleTest : SysuiTestCase() {

    @JvmField @Rule val watchdog = EosSameThreadWatchdogRule()

    @After
    fun tearDown() {
        Settings.Secure.putStringForUser(
            mContext.contentResolver,
            VolumePanelStyle.SETTING_NAME,
            null,
            UserHandle.USER_CURRENT,
        )
    }

    @Test
    fun appVolumeButtonBinder_missingIconOnHorizontalDialog_doesNotCrash() {
        val appVolumeViewModel = mock<VolumeDialogAppVolumeButtonViewModel>()
        whenever(appVolumeViewModel.isVisible).thenReturn(MutableStateFlow(true))
        val dialogViewModel = mock<VolumeDialogViewModel>()
        val expansionInteractor = mock<VolumeDialogExpansionInteractor>()
        whenever(expansionInteractor.look).thenReturn(null)

        val binder =
            VolumeDialogAppVolumeButtonViewBinder(
                viewModel = appVolumeViewModel,
                dialogViewModel = dialogViewModel,
                expansionInteractor = expansionInteractor,
            )

        // Horizontal dialog root has no R.id.app_volume_icon; bind() must return cleanly.
        val horizontalRoot = FrameLayout(mContext)
        val horizontalJob = SupervisorJob()
        val horizontalScope = CoroutineScope(horizontalJob + Dispatchers.Unconfined)
        try {
            with(binder) { horizontalScope.bind(horizontalRoot) }
        } finally {
            horizontalJob.cancel()
        }

        // Vertical / card dialog root with R.id.app_volume_icon still binds visibility & click.
        whenever(expansionInteractor.look)
            .thenReturn(StyledVolumePanelLook(VolumePanelStyle.EXPANDABLE))
        val verticalRoot = FrameLayout(mContext)
        val iconButton =
            ImageButton(mContext).apply {
                id = R.id.app_volume_icon
                visibility = View.GONE
            }
        verticalRoot.addView(iconButton)

        val verticalJob = SupervisorJob()
        val verticalScope = CoroutineScope(verticalJob + Dispatchers.Unconfined)
        try {
            with(binder) { verticalScope.bind(verticalRoot) }
            assertThat(iconButton.visibility).isEqualTo(View.VISIBLE)
            iconButton.performClick()
            verify(appVolumeViewModel).onButtonClicked()
        } finally {
            verticalJob.cancel()
        }
    }

    @Test
    fun volumePanelStyle_resolvesAllFiveValuesAndFallsBackToDefault() {
        assertThat(VolumePanelStyle.fromValue(0)).isEqualTo(VolumePanelStyle.DEFAULT)
        assertThat(VolumePanelStyle.fromValue(1)).isEqualTo(VolumePanelStyle.EXPANDABLE)
        assertThat(VolumePanelStyle.fromValue(2)).isEqualTo(VolumePanelStyle.ONE_UI)
        assertThat(VolumePanelStyle.fromValue(3)).isEqualTo(VolumePanelStyle.MYUI)
        assertThat(VolumePanelStyle.fromValue(4)).isEqualTo(VolumePanelStyle.COLOR_OS)

        assertThat(VolumePanelStyle.fromValue(-1)).isEqualTo(VolumePanelStyle.DEFAULT)
        assertThat(VolumePanelStyle.fromValue(5)).isEqualTo(VolumePanelStyle.DEFAULT)
        assertThat(VolumePanelStyle.fromValue(99)).isEqualTo(VolumePanelStyle.DEFAULT)
        assertThat(VolumePanelStyle.fromValue(Int.MIN_VALUE)).isEqualTo(VolumePanelStyle.DEFAULT)

        val resolver = mContext.contentResolver
        val looks = StyledVolumePanelLooks()

        // Unset -> DEFAULT (null custom look)
        Settings.Secure.putStringForUser(
            resolver,
            VolumePanelStyle.SETTING_NAME,
            null,
            UserHandle.USER_CURRENT,
        )
        assertThat(VolumePanelStyle.current(mContext)).isEqualTo(VolumePanelStyle.DEFAULT)
        assertThat(looks.current(mContext)).isNull()

        // Valid 0..4 values, including 4 -> COLOR_OS directly from volume_panel_style
        for (expected in VolumePanelStyle.entries) {
            Settings.Secure.putIntForUser(
                resolver,
                VolumePanelStyle.SETTING_NAME,
                expected.value,
                UserHandle.USER_CURRENT,
            )
            assertThat(VolumePanelStyle.current(mContext)).isEqualTo(expected)
            if (expected == VolumePanelStyle.DEFAULT) {
                assertThat(looks.current(mContext)).isNull()
            } else {
                assertThat(looks.current(mContext)).isNotNull()
            }
        }

        // Out-of-range persisted values fall back cleanly to DEFAULT
        for (corrupted in listOf(-1, 99)) {
            Settings.Secure.putIntForUser(
                resolver,
                VolumePanelStyle.SETTING_NAME,
                corrupted,
                UserHandle.USER_CURRENT,
            )
            assertThat(VolumePanelStyle.current(mContext)).isEqualTo(VolumePanelStyle.DEFAULT)
            assertThat(looks.current(mContext)).isNull()
        }
    }

    @Test
    fun styledVolumePanelLook_includesNotificationStreamInEveryStyle() {
        val customStyles =
            listOf(
                VolumePanelStyle.EXPANDABLE,
                VolumePanelStyle.ONE_UI,
                VolumePanelStyle.MYUI,
                VolumePanelStyle.COLOR_OS,
            )

        for (style in customStyles) {
            val look = StyledVolumePanelLook(style)
            assertThat(look.streams)
                .containsAtLeast(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.STREAM_RING,
                    AudioManager.STREAM_NOTIFICATION,
                    AudioManager.STREAM_ALARM,
                    AudioManager.STREAM_VOICE_CALL,
                )
        }

        assertThat(StyledVolumePanelLook(VolumePanelStyle.EXPANDABLE).cardLayout).isNull()
        assertThat(StyledVolumePanelLook(VolumePanelStyle.COLOR_OS).cardLayout).isNull()
        assertThat(StyledVolumePanelLook(VolumePanelStyle.ONE_UI).cardLayout)
            .isEqualTo(R.layout.volume_dialog_oneui)
        assertThat(StyledVolumePanelLook(VolumePanelStyle.MYUI).cardLayout)
            .isEqualTo(R.layout.volume_dialog_myui)
    }

    @Test
    fun expansionInteractor_horizontalDialogDisablesCustomLook() {
        Settings.Secure.putIntForUser(
            mContext.contentResolver,
            VolumePanelStyle.SETTING_NAME,
            VolumePanelStyle.ONE_UI.value,
            UserHandle.USER_CURRENT,
        )
        val looks = Optional.of<com.android.systemui.cos.VolumePanelLooks>(StyledVolumePanelLooks())

        val horizontalFeature = mock<ExpandedAudioTileDetailsFeatureInteractor>()
        whenever(horizontalFeature.isEnabled()).thenReturn(true)
        val horizontalInteractor =
            VolumeDialogExpansionInteractor(mContext, horizontalFeature, looks)
        assertThat(horizontalInteractor.look).isNull()
        assertThat(horizontalInteractor.isExpanded.value).isFalse()
        horizontalInteractor.toggle()
        assertThat(horizontalInteractor.isExpanded.value).isFalse()

        val verticalFeature = mock<ExpandedAudioTileDetailsFeatureInteractor>()
        whenever(verticalFeature.isEnabled()).thenReturn(false)
        val verticalInteractor = VolumeDialogExpansionInteractor(mContext, verticalFeature, looks)
        assertThat(verticalInteractor.look).isNotNull()
        assertThat(verticalInteractor.isExpanded.value).isFalse()
        verticalInteractor.toggle()
        assertThat(verticalInteractor.isExpanded.value).isTrue()
        verticalInteractor.toggle()
        assertThat(verticalInteractor.isExpanded.value).isFalse()
    }

    @Test
    fun cardStyles_detachedBindWithBlurEnabled_doesNotThrowNullViewRoot() {
        for (style in listOf(VolumePanelStyle.ONE_UI, VolumePanelStyle.MYUI)) {
            val look = StyledVolumePanelLook(style)
            val layoutId = checkNotNull(look.cardLayout)
            val root = LayoutInflater.from(mContext).inflate(layoutId, null)
            assertThat(root.viewRootImpl).isNull()

            val expanded = MutableStateFlow(false)
            val blurSupported = MutableStateFlow(true)
            val host =
                object : VolumePanelLook.PanelHost {
                    override val mainSliderContainer: View =
                        root.requireViewById(R.id.volume_dialog_main_slider_container)
                    override val floatingSlidersContainer: ViewGroup =
                        root.requireViewById(R.id.volume_dialog_floating_sliders_container)
                    override val showBlur: Boolean = true
                    override val isBlurSupported = blurSupported
                    override val isExpanded = expanded

                    override fun toggleExpanded() {
                        expanded.value = !expanded.value
                    }

                    override fun addTouchableBounds(vararg views: View) = Unit
                }

            val job = SupervisorJob()
            try {
                with(look) { CoroutineScope(job + Dispatchers.Unconfined).bindPanel(root, host) }
                host.toggleExpanded()
                assertThat(expanded.value).isTrue()
            } finally {
                job.cancel()
            }
        }
    }
}
