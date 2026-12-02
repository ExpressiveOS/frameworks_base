/*
 * Copyright (C) 2026 The ExpressiveOS Project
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

package com.android.systemui

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.settings.UserTracker
import java.util.concurrent.Executor
import javax.inject.Inject

/**
 * Observes SHOW_CPU_OVERLAY and SHOW_FPS_OVERLAY for the active user and starts/stops
 * CPUInfoService and FPSInfoService cleanly using applicationContext.
 */
@SysUISingleton
class OverlayServicesStartable @Inject constructor(
    @Application private val context: Context,
    @Main private val mainHandler: Handler,
    @Main private val mainExecutor: Executor,
    private val userTracker: UserTracker,
) : CoreStartable {

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            updateServices()
        }
    }

    private val userChangedCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            updateServices()
        }
    }

    override fun start() {
        val cr = context.contentResolver
        cr.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.SHOW_CPU_OVERLAY),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.SHOW_FPS_OVERLAY),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        userTracker.addCallback(userChangedCallback, mainExecutor)
        updateServices()
    }

    private fun updateServices() {
        val userId = userTracker.userId
        val cr = context.contentResolver
        val showCpu = Settings.Secure.getIntForUser(
            cr, Settings.Secure.SHOW_CPU_OVERLAY, 0, userId
        ) != 0
        val showFps = Settings.Secure.getIntForUser(
            cr, Settings.Secure.SHOW_FPS_OVERLAY, 0, userId
        ) != 0

        val cpuIntent = Intent(context, CPUInfoService::class.java)
        val fpsIntent = Intent(context, FPSInfoService::class.java)
        runCatching {
            if (showCpu) context.startService(cpuIntent) else context.stopService(cpuIntent)
        }.onFailure { Log.e(TAG, "Failed to update CPUInfoService", it) }
        runCatching {
            if (showFps) context.startService(fpsIntent) else context.stopService(fpsIntent)
        }.onFailure { Log.e(TAG, "Failed to update FPSInfoService", it) }
    }

    companion object {
        private const val TAG = "OverlayServicesStartable"
    }
}
