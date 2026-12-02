/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.systemui.privacy

import android.content.Context
import android.database.ContentObserver
import android.location.flags.Flags.locationIndicatorsEnabled
import android.location.flags.Flags.locationIndicatorsOutline
import android.os.Handler
import android.os.UserHandle
import android.provider.DeviceConfig
import android.provider.Settings
import com.android.internal.annotations.VisibleForTesting
import com.android.internal.annotations.WeaklyReferencedCallback
import com.android.systemui.Dumpable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.dump.DumpManager
import com.android.systemui.dump.util.asIndenting
import com.android.systemui.dump.util.withIncreasedIndent
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.SecureSettings
import java.io.PrintWriter
import java.lang.ref.WeakReference
import javax.inject.Inject

@SysUISingleton
class PrivacyConfig
@Inject
constructor(
    private val context: Context,
    @Main private val uiExecutor: DelayableExecutor,
    private val secureSettings: SecureSettings,
    @Main handler: Handler,
    dumpManager: DumpManager,
    private val userTracker: UserTracker,
) : Dumpable {

    @VisibleForTesting
    companion object {
        const val TAG = "PrivacyConfig"

        fun isLocationIndicatorEnabled(context: Context): Boolean {
            return Settings.Secure.getIntForUser(
                context.contentResolver,
                Settings.Secure.ENABLE_LOCATION_PRIVACY_INDICATOR,
                1,
                UserHandle.USER_CURRENT,
            ) == 1 && context.resources.getBoolean(R.bool.config_isLocationIndicatorEnabled)
        }

        fun getPrivacyColor(context: Context, locationOnly: Boolean): Int {
            if (isLocationIndicatorEnabled(context) && locationOnly) {
                return R.color.privacy_chip_location_only_background
            }
            return R.color.privacy_chip_background
        }

        fun getPrivacyOutlineColor(context: Context, locationOnly: Boolean): Int {
            if (
                isLocationIndicatorEnabled(context) && locationIndicatorsOutline() && locationOnly
            ) {
                return R.color.privacy_chip_location_only_outline
            }
            return R.color.transparent
        }

        fun getPrivacyOutlineStroke(context: Context, locationOnly: Boolean): Int {
            if (
                isLocationIndicatorEnabled(context) && locationIndicatorsOutline() && locationOnly
            ) {
                return 1
            }
            return 0
        }

        fun privacyItemsAreLocationOnly(privacyItems: List<PrivacyItem>): Boolean {
            return privacyItems.isNotEmpty() &&
                privacyItems.all { it.privacyType == PrivacyType.TYPE_LOCATION }
        }
    }

    private val callbacks = mutableListOf<WeakReference<Callback>>()

    var micCameraAvailable = isMicCameraEnabled()
        private set

    var locationAvailable = isLocationEnabled()
        private set

    var mediaProjectionAvailable = isMediaProjectionEnabled()
        private set

    private fun refreshAndNotify() {
        val newMicCamera = isMicCameraEnabled()
        val newLocation = isLocationEnabled()
        val newMediaProjection = isMediaProjectionEnabled()
        if (micCameraAvailable != newMicCamera) {
            micCameraAvailable = newMicCamera
            callbacks.forEach { it.get()?.onFlagMicCameraChanged(micCameraAvailable) }
        }
        if (locationAvailable != newLocation) {
            locationAvailable = newLocation
            callbacks.forEach { it.get()?.onFlagLocationChanged(locationAvailable) }
        }
        if (mediaProjectionAvailable != newMediaProjection) {
            mediaProjectionAvailable = newMediaProjection
            callbacks.forEach { it.get()?.onFlagMediaProjectionChanged(mediaProjectionAvailable) }
        }
    }

    private val settingsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            refreshAndNotify()
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            refreshAndNotify()
        }
    }

    init {
        dumpManager.registerNormalDumpable(TAG, this)
        secureSettings.registerContentObserverForUserSync(
            Settings.Secure.ENABLE_LOCATION_PRIVACY_INDICATOR,
            settingsObserver, UserHandle.USER_ALL
        )
        secureSettings.registerContentObserverForUserSync(
            Settings.Secure.ENABLE_CAMERA_PRIVACY_INDICATOR,
            settingsObserver, UserHandle.USER_ALL
        )
        secureSettings.registerContentObserverForUserSync(
            Settings.Secure.ENABLE_PROJECTION_PRIVACY_INDICATOR,
            settingsObserver, UserHandle.USER_ALL
        )
        userTracker.addCallback(userTrackerCallback, uiExecutor)
    }

    private fun isMicCameraEnabled(): Boolean {
        return  secureSettings.getIntForUser(
            Settings.Secure.ENABLE_CAMERA_PRIVACY_INDICATOR, 1, UserHandle.USER_CURRENT) == 1
    }

    private fun isLocationEnabled(): Boolean {
        return secureSettings.getIntForUser(
            Settings.Secure.ENABLE_LOCATION_PRIVACY_INDICATOR, 1, UserHandle.USER_CURRENT) == 1
    }

    private fun isMediaProjectionEnabled(): Boolean {
        return secureSettings.getIntForUser(
            Settings.Secure.ENABLE_PROJECTION_PRIVACY_INDICATOR, 1, UserHandle.USER_CURRENT) == 1
    }

    fun addCallback(callback: Callback) {
        addCallback(WeakReference(callback))
    }

    fun removeCallback(callback: Callback) {
        removeCallback(WeakReference(callback))
    }

    private fun addCallback(callback: WeakReference<Callback>) {
        uiExecutor.execute { callbacks.add(callback) }
    }

    private fun removeCallback(callback: WeakReference<Callback>) {
        uiExecutor.execute {
            // Removes also if the callback is null
            callbacks.removeIf { it.get()?.equals(callback.get()) ?: true }
        }
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        val ipw = pw.asIndenting()
        ipw.println("PrivacyConfig state:")
        ipw.withIncreasedIndent {
            ipw.println("micCameraAvailable: $micCameraAvailable")
            ipw.println("locationAvailable: $locationAvailable")
            ipw.println("mediaProjectionAvailable: $mediaProjectionAvailable")
            ipw.println("Callbacks:")
            ipw.withIncreasedIndent {
                callbacks.forEach { callback -> callback.get()?.let { ipw.println(it) } }
            }
        }
        ipw.flush()
    }

    @WeaklyReferencedCallback
    interface Callback {
        fun onFlagMicCameraChanged(flag: Boolean) {}

        fun onFlagLocationChanged(flag: Boolean) {}

        fun onFlagMediaProjectionChanged(flag: Boolean) {}
    }
}
