/*
 * SPDX-FileCopyrightText: 2026 The ExpressiveOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.ui.viewmodel

import android.os.UserHandle
import android.testing.TestableLooper.RunWithLooper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.compose.animation.scene.Edge
import com.android.compose.animation.scene.Swipe
import com.android.compose.animation.scene.UserActionResult.ShowOverlay
import com.android.internal.telephony.gsm.SmsMessage
import com.android.systemui.SysuiTestCase
import com.android.systemui.authentication.data.repository.fakeAuthenticationRepository
import com.android.systemui.authentication.shared.model.AuthenticationMethodModel
import com.android.systemui.deviceentry.data.repository.fakeDeviceEntryRepository
import com.android.systemui.deviceentry.shared.model.DeviceUnlockStatus
import com.android.systemui.flags.EnableSceneContainer
import com.android.systemui.keyguard.data.repository.fakeKeyguardRepository
import com.android.systemui.keyguard.ui.viewmodel.LockscreenUserActionsViewModel.Companion.KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS
import com.android.systemui.kosmos.collectLastValue
import com.android.systemui.kosmos.runTest
import com.android.systemui.kosmos.testScope
import com.android.systemui.kosmos.useUnconfinedTestDispatcher
import com.android.systemui.lifecycle.activateIn
import com.android.systemui.occluded.ui.viewmodel.occludedUserActionsViewModel
import com.android.systemui.power.data.repository.fakePowerRepository
import com.android.systemui.power.shared.model.WakefulnessState
import com.android.systemui.scene.domain.interactor.sceneInteractor
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.shade.domain.interactor.disableDualShade
import com.android.systemui.shade.domain.interactor.enableSingleShade
import com.android.systemui.testKosmos
import com.android.systemui.util.settings.fakeSettings
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
@RunWithLooper
@EnableSceneContainer
class LockscreenUserActionsSecurityTest : SysuiTestCase() {

    private val kosmos = testKosmos().useUnconfinedTestDispatcher()

    @Test
    fun lockscreenQsDisabled_whenLocked_blocksShadeAndQsSwipes_keepsBouncerSwipeUp() =
        kosmos.runTest {
            disableDualShade()
            enableSingleShade()
            fakeKeyguardRepository.setKeyguardEnabledPerKeyguardService(true)
            fakeAuthenticationRepository.setAuthenticationMethod(AuthenticationMethodModel.Pin)
            fakeDeviceEntryRepository.deviceUnlockStatus.value =
                DeviceUnlockStatus(isUnlocked = false, deviceUnlockSource = null)
            fakePowerRepository.updateWakefulness(rawState = WakefulnessState.AWAKE)
            sceneInteractor.changeScene(Scenes.Lockscreen, "test")

            fakeSettings.putIntForUser(
                KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS,
                0,
                UserHandle.USER_CURRENT,
            )

            lockscreenUserActionsViewModel.activateIn(testScope)
            val actions by collectLastValue(lockscreenUserActionsViewModel.actions)

            assertThat(actions?.get(Swipe.Down)).isNull()
            assertThat(actions?.get(Swipe.Down(fromSource = Edge.Top))).isNull()
            assertThat(actions?.get(Swipe.Down(pointerCount = 2))).isNull()
            assertThat(actions?.get(Swipe.Up)).isEqualTo(ShowOverlay(Overlays.Bouncer))

            fakeSettings.putIntForUser(
                KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS,
                1,
                UserHandle.USER_CURRENT,
            )
            assertThat(actions?.get(Swipe.Down)).isNotNull()
            assertThat(actions?.get(Swipe.Down(fromSource = Edge.Top))).isNotNull()
        }

    @Test
    fun lockscreenQsDisabled_whenUnlocked_allowsShadeAndQsSwipes() =
        kosmos.runTest {
            disableDualShade()
            enableSingleShade()
            fakeKeyguardRepository.setKeyguardEnabledPerKeyguardService(true)
            fakeAuthenticationRepository.setAuthenticationMethod(AuthenticationMethodModel.Pin)
            fakeDeviceEntryRepository.deviceUnlockStatus.value =
                DeviceUnlockStatus(isUnlocked = true, deviceUnlockSource = null)
            fakePowerRepository.updateWakefulness(rawState = WakefulnessState.AWAKE)
            sceneInteractor.changeScene(Scenes.Lockscreen, "test")

            fakeSettings.putIntForUser(
                KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS,
                0,
                UserHandle.USER_CURRENT,
            )

            lockscreenUserActionsViewModel.activateIn(testScope)
            val actions by collectLastValue(lockscreenUserActionsViewModel.actions)

            assertThat(actions?.get(Swipe.Down)).isNotNull()
            assertThat(actions?.get(Swipe.Down(fromSource = Edge.Top))).isNotNull()
        }

    @Test
    fun occludedQsDisabled_whenLocked_blocksSwipes_andRestoresWhenEnabled() =
        kosmos.runTest {
            disableDualShade()
            enableSingleShade()
            fakeAuthenticationRepository.setAuthenticationMethod(AuthenticationMethodModel.Pin)
            fakeDeviceEntryRepository.deviceUnlockStatus.value =
                DeviceUnlockStatus(isUnlocked = false, deviceUnlockSource = null)

            fakeSettings.putIntForUser(
                KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS,
                0,
                UserHandle.USER_CURRENT,
            )

            occludedUserActionsViewModel.activateIn(testScope)
            val actions by collectLastValue(occludedUserActionsViewModel.actions)

            assertThat(actions).isEmpty()

            fakeSettings.putIntForUser(
                KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS,
                1,
                UserHandle.USER_CURRENT,
            )
            assertThat(actions).isNotEmpty()
        }

    @Test
    fun normalizeClass0SmsDeliverPdu_rewritesClass0DcsToClass1_preservesOtherPdus() {
        // SC len=0 (0x00), MTI=0x04 (SMS-DELIVER), OA=4 digits (0x04, 0x91, 0x21, 0x43),
        // TP-PID=0x00, TP-DCS=0x10 (General Data Coding + Class 0), SCTS=7 bytes, UDL=0
        val class0General =
            byteArrayOf(
                0x00,
                0x04,
                0x04,
                0x91.toByte(),
                0x21,
                0x43,
                0x00,
                0x10,
                0, 0, 0, 0, 0, 0, 0,
                0x00,
            )
        val normalizedGeneral = SmsMessage.normalizeClass0SmsDeliverPdu(class0General)
        assertThat(class0General[7]).isEqualTo(0x10.toByte()) // input array not mutated
        assertThat(normalizedGeneral[7]).isEqualTo(0x11.toByte())

        // Group 1111xxxx Class 0 (0xF0 -> 0xF1)
        val class0F0 = class0General.clone().also { it[7] = 0xF0.toByte() }
        val normalizedF0 = SmsMessage.normalizeClass0SmsDeliverPdu(class0F0)
        assertThat(normalizedF0[7]).isEqualTo(0xF1.toByte())

        // SMS-SUBMIT (MTI=1) must remain untouched even if byte at offset looks like 0x10
        val smsSubmit = class0General.clone().also { it[1] = 0x01 }
        assertThat(SmsMessage.normalizeClass0SmsDeliverPdu(smsSubmit)).isSameInstanceAs(smsSubmit)
    }
}
