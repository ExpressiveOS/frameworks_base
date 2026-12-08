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

package com.android.systemui.scene.ui.viewmodel

import android.content.res.Resources
import android.os.UserHandle
import android.provider.Settings
import com.android.compose.animation.scene.UserAction
import com.android.compose.animation.scene.UserActionResult
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.shade.domain.interactor.ShadeModeInteractor
import com.android.systemui.shade.shared.model.ShadeMode
import com.android.systemui.shade.ui.viewmodel.dualShadeActions
import com.android.systemui.shade.ui.viewmodel.singleShadeActions
import com.android.systemui.shade.ui.viewmodel.splitShadeActions
import com.android.systemui.util.settings.SettingsProxyExt.observerFlow
import com.android.systemui.util.settings.SystemSettings
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

class GoneUserActionsViewModel
private constructor(
    private val shadeModeInteractor: ShadeModeInteractor,
    private val resources: Resources,
    private val systemSettings: SystemSettings?,
    @Suppress("UNUSED_PARAMETER") privateMarker: Boolean,
) : UserActionsViewModel() {

    @AssistedInject
    constructor(
        shadeModeInteractor: ShadeModeInteractor,
        @ShadeDisplayAware resources: Resources,
        systemSettings: SystemSettings,
    ) : this(shadeModeInteractor, resources, systemSettings, true)

    constructor(
        shadeModeInteractor: ShadeModeInteractor,
        resources: Resources,
    ) : this(shadeModeInteractor, resources, null, true)

    override suspend fun hydrateActions(setActions: (Map<UserAction, UserActionResult>) -> Unit) {
        val twoFingerSwipeEnabled =
            resources.getBoolean(R.bool.config_enableTwoFingerSwipeDownShade)
        val settings = systemSettings
        val quickPulldownFlow =
            if (settings != null) {
                settings
                    .observerFlow(UserHandle.USER_ALL, Settings.System.STATUS_BAR_QUICK_QS_PULLDOWN)
                    .onStart { emit(Unit) }
                    .map {
                        settings.getIntForUser(
                            Settings.System.STATUS_BAR_QUICK_QS_PULLDOWN,
                            0,
                            UserHandle.USER_CURRENT,
                        )
                    }
                    .distinctUntilChanged()
            } else {
                flowOf(0)
            }

        combine(shadeModeInteractor.shadeModeFlow, quickPulldownFlow) { shadeMode, quickPulldown ->
                when (shadeMode) {
                    ShadeMode.Single ->
                        singleShadeActions(
                            requireTwoPointersForTopEdgeForQs = true,
                            quickPulldown = quickPulldown,
                        )
                    ShadeMode.Split -> splitShadeActions()
                    ShadeMode.Dual ->
                        dualShadeActions(
                            twoFingerSwipeEnabled = twoFingerSwipeEnabled,
                            quickPulldown = quickPulldown,
                        )
                }.associate { it }
            }
            .collect { setActions(it) }
    }

    @AssistedFactory
    interface Factory {
        fun create(): GoneUserActionsViewModel
    }
}
