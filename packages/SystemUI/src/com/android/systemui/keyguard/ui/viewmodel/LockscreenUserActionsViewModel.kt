/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.systemui.keyguard.ui.viewmodel

import android.os.UserHandle
import android.provider.Settings
import com.android.compose.animation.scene.Swipe
import com.android.compose.animation.scene.UserAction
import com.android.compose.animation.scene.UserActionResult
import com.android.systemui.communal.domain.interactor.CommunalInteractor
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryInteractor
import com.android.systemui.scene.shared.model.Overlays
import com.android.systemui.scene.shared.model.Scenes
import com.android.systemui.scene.ui.viewmodel.UserActionsViewModel
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.shade.domain.interactor.ShadeModeInteractor
import com.android.systemui.shade.shared.model.ShadeMode
import com.android.systemui.shade.ui.viewmodel.dualShadeActions
import com.android.systemui.shade.ui.viewmodel.singleShadeActions
import com.android.systemui.shade.ui.viewmodel.splitShadeActions
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SettingsProxyExt.observerFlow
import com.android.systemui.util.settings.SystemSettings
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Models UI state and handles user input for the lockscreen scene. */
@OptIn(ExperimentalCoroutinesApi::class)
class LockscreenUserActionsViewModel
private constructor(
    private val deviceEntryInteractor: DeviceEntryInteractor,
    private val communalInteractor: CommunalInteractor,
    private val shadeInteractor: ShadeInteractor,
    private val shadeModeInteractor: ShadeModeInteractor,
    private val secureSettings: SecureSettings?,
    private val systemSettings: SystemSettings?,
    @Suppress("UNUSED_PARAMETER") privateMarker: Boolean,
) : UserActionsViewModel() {

    @AssistedInject
    constructor(
        deviceEntryInteractor: DeviceEntryInteractor,
        communalInteractor: CommunalInteractor,
        shadeInteractor: ShadeInteractor,
        shadeModeInteractor: ShadeModeInteractor,
        secureSettings: SecureSettings,
        systemSettings: SystemSettings,
    ) : this(
        deviceEntryInteractor,
        communalInteractor,
        shadeInteractor,
        shadeModeInteractor,
        secureSettings,
        systemSettings,
        true,
    )

    constructor(
        deviceEntryInteractor: DeviceEntryInteractor,
        communalInteractor: CommunalInteractor,
        shadeInteractor: ShadeInteractor,
        shadeModeInteractor: ShadeModeInteractor,
    ) : this(
        deviceEntryInteractor,
        communalInteractor,
        shadeInteractor,
        shadeModeInteractor,
        null,
        null,
        true,
    )

    override suspend fun hydrateActions(setActions: (Map<UserAction, UserActionResult>) -> Unit) {
        val secSettings = secureSettings
        val lockscreenQsEnabledFlow =
            if (secSettings != null) {
                secSettings
                    .observerFlow(UserHandle.USER_ALL, KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS)
                    .onStart { emit(Unit) }
                    .map {
                        secSettings.getIntForUser(
                            KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS,
                            1,
                            UserHandle.USER_CURRENT,
                        ) != 0
                    }
                    .distinctUntilChanged()
            } else {
                flowOf(true)
            }

        val sysSettings = systemSettings
        val quickPulldownFlow =
            if (sysSettings != null) {
                sysSettings
                    .observerFlow(UserHandle.USER_ALL, Settings.System.STATUS_BAR_QUICK_QS_PULLDOWN)
                    .onStart { emit(Unit) }
                    .map {
                        sysSettings.getIntForUser(
                            Settings.System.STATUS_BAR_QUICK_QS_PULLDOWN,
                            0,
                            UserHandle.USER_CURRENT,
                        )
                    }
                    .distinctUntilChanged()
            } else {
                flowOf(0)
            }

        shadeInteractor.isShadeTouchable
            .flatMapLatest { isShadeTouchable ->
                if (!isShadeTouchable) {
                    return@flatMapLatest flowOf(emptyMap())
                }

                combine(
                    deviceEntryInteractor.isUnlocked,
                    communalInteractor.isCommunalAvailable,
                    shadeModeInteractor.shadeModeFlow,
                    lockscreenQsEnabledFlow,
                    quickPulldownFlow,
                ) {
                    isDeviceUnlocked,
                    isCommunalAvailable,
                    shadeMode,
                    isLockscreenQsEnabled,
                    quickPulldown ->
                    buildList {
                            if (isCommunalAvailable) {
                                add(Swipe.End to Scenes.Communal)
                            }

                            if (isDeviceUnlocked) {
                                add(Swipe.Up to Scenes.Gone)
                            } else {
                                add(Swipe.Up to Overlays.Bouncer)
                            }

                            if (isDeviceUnlocked || isLockscreenQsEnabled) {
                                addAll(
                                    when (shadeMode) {
                                        ShadeMode.Single ->
                                            singleShadeActions(quickPulldown = quickPulldown)
                                        ShadeMode.Split -> splitShadeActions()
                                        ShadeMode.Dual ->
                                            dualShadeActions(quickPulldown = quickPulldown)
                                    }
                                )
                            }
                        }
                        .associate { it }
                }
            }
            .collect { setActions(it) }
    }

    companion object {
        const val KEY_ENABLE_LOCKSCREEN_QUICK_SETTINGS = "enable_lockscreen_quick_settings"
    }

    @AssistedFactory
    interface Factory {
        fun create(): LockscreenUserActionsViewModel
    }
}
