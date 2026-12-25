/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.biometrics

import android.graphics.Rect
import android.hardware.biometrics.BiometricManager
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.accessibility.domain.interactor.AccessibilityInteractor
import com.android.systemui.auth.biometrics.fingerprint.udfps.interactor.DeviceEntryUdfpsInteractor
import com.android.systemui.biometrics.UdfpsUtils
import com.android.systemui.biometrics.domain.interactor.BiometricPromptView
import com.android.systemui.biometrics.domain.interactor.BiometricStatusInteractor
import com.android.systemui.biometrics.domain.interactor.PromptSelectorInteractor
import com.android.systemui.biometrics.domain.interactor.UdfpsOverlayInteractor
import com.android.systemui.biometrics.domain.model.BiometricPromptRequest
import com.android.systemui.biometrics.shared.model.BiometricModalities
import com.android.systemui.biometrics.shared.model.BiometricModality
import com.android.systemui.biometrics.shared.model.CredentialKind
import com.android.systemui.biometrics.shared.model.FaceSensorInfo
import com.android.systemui.biometrics.shared.model.FingerprintSensorInfo
import com.android.systemui.biometrics.shared.model.FingerprintSensorType
import com.android.systemui.biometrics.shared.model.PromptKind
import com.android.systemui.biometrics.shared.model.SensorStrength
import com.android.systemui.biometrics.shared.model.UdfpsOverlayParams
import com.android.systemui.biometrics.ui.BiometricPromptLogoProvider
import com.android.systemui.biometrics.ui.PromptSize
import com.android.systemui.biometrics.ui.viewmodel.BiometricAuthIconViewModel
import com.android.systemui.biometrics.ui.viewmodel.PromptFallbackViewModel
import com.android.systemui.biometrics.ui.viewmodel.PromptIconViewModel
import com.android.systemui.biometrics.ui.viewmodel.PromptViewModel
import com.android.systemui.display.domain.interactor.DisplayStateInteractor
import com.android.systemui.display.shared.model.DisplayRotation
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.keyguard.shared.model.FingerprintAuthenticationStatus
import com.android.systemui.keyguard.shared.model.HelpFingerprintAuthenticationStatus
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito

@SmallTest
@RunWith(AndroidJUnit4::class)
class PromptViewModelConfirmationTest : SysuiTestCase() {

    @JvmField @Rule val watchdog = EosSameThreadWatchdogRule()

    private fun <T> anyNonNull(): T {
        Mockito.any<T>()
        @Suppress("UNCHECKED_CAST")
        return null as T
    }

    private fun createViewModel(initialConfirmationRequired: Boolean): PromptViewModel {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        val displayStateInteractor = Mockito.mock(DisplayStateInteractor::class.java)
        Mockito.`when`(displayStateInteractor.isLargeScreen).thenReturn(MutableStateFlow(false))
        Mockito.`when`(displayStateInteractor.isExtraLargeScreen)
            .thenReturn(MutableStateFlow(false))
        Mockito.`when`(displayStateInteractor.currentRotation)
            .thenReturn(MutableStateFlow(DisplayRotation.ROTATION_0))

        val fpInfo =
            FingerprintSensorInfo(FingerprintSensorType.UDFPS_OPTICAL, SensorStrength.STRONG)
        val faceInfo = FaceSensorInfo(0, SensorStrength.STRONG)
        val modalities = BiometricModalities(fpInfo, faceInfo)

        val promptSelectorInteractor = Mockito.mock(PromptSelectorInteractor::class.java)
        Mockito.`when`(promptSelectorInteractor.modalities).thenReturn(MutableStateFlow(modalities))
        Mockito.`when`(promptSelectorInteractor.authenticationPurpose)
            .thenReturn(MutableStateFlow(BiometricManager.AUTHENTICATION_PURPOSE_UNKNOWN))
        Mockito.`when`(promptSelectorInteractor.credentialKind)
            .thenReturn(MutableStateFlow(CredentialKind.None))
        Mockito.`when`(promptSelectorInteractor.currentView)
            .thenReturn(MutableStateFlow(BiometricPromptView.BIOMETRIC))
        Mockito.`when`(promptSelectorInteractor.promptKind)
            .thenReturn(
                MutableStateFlow(
                    PromptKind.Biometric(
                        modalities,
                        PromptKind.Biometric.PaneType.ONE_PANE_PORTRAIT,
                    )
                )
            )
        Mockito.`when`(promptSelectorInteractor.isEmbeddedPrompt)
            .thenReturn(MutableStateFlow(false))
        Mockito.`when`(promptSelectorInteractor.opPackageName)
            .thenReturn(MutableStateFlow("com.example.app"))
        Mockito.`when`(promptSelectorInteractor.isConfirmationRequired)
            .thenReturn(MutableStateFlow(initialConfirmationRequired))
        Mockito.`when`(promptSelectorInteractor.prompt)
            .thenReturn(MutableStateFlow<BiometricPromptRequest.Biometric?>(null))
        Mockito.`when`(promptSelectorInteractor.isCredentialAllowed)
            .thenReturn(MutableStateFlow(false))
        Mockito.`when`(promptSelectorInteractor.isIdentityCheckActive)
            .thenReturn(MutableStateFlow(false))
        Mockito.`when`(promptSelectorInteractor.clearIdentityCheckFallback)
            .thenReturn(MutableStateFlow(false))
        Mockito.`when`(promptSelectorInteractor.fingerprintSensorType)
            .thenReturn(MutableStateFlow(FingerprintSensorType.UDFPS_OPTICAL))

        val deviceEntryUdfpsInteractor = Mockito.mock(DeviceEntryUdfpsInteractor::class.java)
        Mockito.`when`(deviceEntryUdfpsInteractor.isListeningForUdfps)
            .thenReturn(MutableStateFlow(false))

        val udfpsOverlayInteractor = Mockito.mock(UdfpsOverlayInteractor::class.java)
        Mockito.`when`(udfpsOverlayInteractor.udfpsOverlayParams)
            .thenReturn(MutableStateFlow(UdfpsOverlayParams()))

        val biometricStatusInteractor = Mockito.mock(BiometricStatusInteractor::class.java)
        Mockito.`when`(biometricStatusInteractor.fingerprintAcquiredStatus)
            .thenReturn(
                MutableStateFlow<FingerprintAuthenticationStatus>(
                    HelpFingerprintAuthenticationStatus(0, null)
                )
            )

        val udfpsUtils = Mockito.mock(UdfpsUtils::class.java)
        val accessibilityInteractor = Mockito.mock(AccessibilityInteractor::class.java)
        Mockito.`when`(accessibilityInteractor.isEnabled).thenReturn(MutableStateFlow(false))
        Mockito.`when`(accessibilityInteractor.isTouchExplorationEnabled)
            .thenReturn(MutableStateFlow(false))

        val accessibilityManager = context.getSystemService(AccessibilityManager::class.java)!!
        val fallbackFactory = Mockito.mock(PromptFallbackViewModel.Factory::class.java)
        Mockito.`when`(fallbackFactory.create())
            .thenReturn(Mockito.mock(PromptFallbackViewModel::class.java))
        val shadeInteractor = Mockito.mock(ShadeInteractor::class.java)
        Mockito.`when`(shadeInteractor.isUserInteracting).thenReturn(MutableStateFlow(false))

        val iconViewModel = Mockito.mock(PromptIconViewModel::class.java)
        Mockito.`when`(iconViewModel.iconPosition)
            .thenReturn(MutableStateFlow(Mockito.mock(Rect::class.java)))
        val iconFactory = Mockito.mock(PromptIconViewModel.Factory::class.java)
        Mockito.`when`(iconFactory.create(anyNonNull(), anyNonNull())).thenReturn(iconViewModel)

        val authIconFactory = Mockito.mock(BiometricAuthIconViewModel.Factory::class.java)
        Mockito.`when`(authIconFactory.create(anyNonNull(), anyNonNull()))
            .thenReturn(Mockito.mock(BiometricAuthIconViewModel::class.java))

        val logoProvider = Mockito.mock(BiometricPromptLogoProvider::class.java)

        return PromptViewModel(
            scope,
            displayStateInteractor,
            promptSelectorInteractor,
            context,
            deviceEntryUdfpsInteractor,
            udfpsOverlayInteractor,
            biometricStatusInteractor,
            udfpsUtils,
            accessibilityInteractor,
            accessibilityManager,
            fallbackFactory,
            shadeInteractor,
            iconFactory,
            authIconFactory,
            logoProvider,
        )
    }

    @Test
    fun autoConfirmsCoexFaceAuthWhenUdfpsOverlayTouched() = runBlocking {
        withTimeout(5_000L) {
            val vm = createViewModel(initialConfirmationRequired = true)
            val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 0f, 0f, 0)
            vm.onOverlayTouch(down)
            down.recycle()

            assertThat(vm.isConfirmationRequired.first()).isFalse()
            vm.showAuthenticated(BiometricModality.Face, 0)
            assertThat(vm.isAuthenticated.first().isAuthenticatedAndConfirmed).isTrue()
        }
    }

    @Test
    fun requiresConfirmationWhenSizeBecomesMediumAfterError() = runBlocking {
        withTimeout(5_000L) {
            val vm = createViewModel(initialConfirmationRequired = false)
            assertThat(vm.size.first()).isEqualTo(PromptSize.SMALL)
            assertThat(vm.isConfirmationRequired.first()).isFalse()

            vm.ensureFingerprintHasStarted(isDelayed = false)
            assertThat(vm.size.first()).isEqualTo(PromptSize.MEDIUM)
            assertThat(vm.isConfirmationRequired.first()).isTrue()

            vm.showAuthenticated(BiometricModality.Face, 0)
            assertThat(vm.isAuthenticated.first().needsUserConfirmation).isTrue()
        }
    }

    @Test
    fun doesNotRequireConfirmationInImplicitSmallCoexFlow() = runBlocking {
        withTimeout(5_000L) {
            val vm = createViewModel(initialConfirmationRequired = false)
            assertThat(vm.size.first()).isEqualTo(PromptSize.SMALL)
            assertThat(vm.isConfirmationRequired.first()).isFalse()

            vm.showAuthenticated(BiometricModality.Face, 0)
            assertThat(vm.isAuthenticated.first().isAuthenticatedAndConfirmed).isTrue()
        }
    }
}
