/*
 * Copyright (C) 2025-2026 AxionOS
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

package com.android.systemui.display

import android.content.Context
import android.database.ContentObserver
import android.os.UserHandle
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.settings.UserTracker
import com.android.systemui.util.settings.SecureSettings
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@SysUISingleton
class VehicleMotionCuesSettings @Inject constructor(
    private val secureSettings: SecureSettings,
    @Main private val mainExecutor: Executor,
    private val userTracker: UserTracker,
) {
    companion object {
        const val KEY_ENABLED = "vehicle_motion_cues"
        const val KEY_DOT_SIZE = "vehicle_motion_cues_dot_size"
        const val KEY_SENSITIVITY = "vehicle_motion_cues_sensitivity"
        const val KEY_DOT_COUNT = "vehicle_motion_cues_dot_count"

        const val DEFAULT_DOT_SIZE = 10f
        const val DEFAULT_SENSITIVITY = 15f
        const val DEFAULT_DOT_COUNT = 14
    }

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _dotSize = MutableStateFlow(DEFAULT_DOT_SIZE)
    val _sensitivity = MutableStateFlow(DEFAULT_SENSITIVITY)
    private val _dotCount = MutableStateFlow(DEFAULT_DOT_COUNT)

    val dotSize: StateFlow<Float> = _dotSize.asStateFlow()
    val sensitivity: StateFlow<Float> = _sensitivity.asStateFlow()
    val dotCount: StateFlow<Int> = _dotCount.asStateFlow()

    private val settingsObserver =
        object : ContentObserver(mainExecutor, 0) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }

    private val userChangedCallback =
        object : UserTracker.Callback {
            override fun onUserChanged(newUser: Int, userContext: Context) {
                refresh()
            }
        }

    private var initialized = false

    fun init() {
        if (initialized) return
        initialized = true
        refresh()
        secureSettings.registerContentObserverForUserSync(
            KEY_ENABLED, false, settingsObserver, UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_DOT_SIZE, false, settingsObserver, UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_SENSITIVITY, false, settingsObserver, UserHandle.USER_ALL,
        )
        secureSettings.registerContentObserverForUserSync(
            KEY_DOT_COUNT, false, settingsObserver, UserHandle.USER_ALL,
        )
        userTracker.addCallback(userChangedCallback, mainExecutor)
    }

    fun setEnabled(enabled: Boolean) {
        secureSettings.putIntForUser(KEY_ENABLED, if (enabled) 1 else 0, userTracker.userId)
    }

    fun setDotSize(value: Float) {
        secureSettings.putFloatForUser(KEY_DOT_SIZE, value, userTracker.userId)
    }

    fun setSensitivity(value: Float) {
        secureSettings.putFloatForUser(KEY_SENSITIVITY, value, userTracker.userId)
    }

    fun setDotCount(value: Int) {
        secureSettings.putIntForUser(KEY_DOT_COUNT, value, userTracker.userId)
    }

    private fun refresh() {
        val userId = userTracker.userId
        _isEnabled.value =
            secureSettings.getIntForUser(KEY_ENABLED, 0, userId) == 1
        _dotSize.value =
            secureSettings.getFloatForUser(KEY_DOT_SIZE, DEFAULT_DOT_SIZE, userId)
        _sensitivity.value =
            secureSettings.getFloatForUser(KEY_SENSITIVITY, DEFAULT_SENSITIVITY, userId)
        _dotCount.value =
            secureSettings.getIntForUser(KEY_DOT_COUNT, DEFAULT_DOT_COUNT, userId)
    }
}
