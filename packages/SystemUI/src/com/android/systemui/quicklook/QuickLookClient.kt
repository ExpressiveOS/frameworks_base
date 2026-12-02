/*
 * Copyright (C) 2025 AxionOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the
 * License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package com.android.systemui.quicklook

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import com.android.axion.quicklook.IAxQuickLookService
import com.android.axion.quicklook.IQuickLookCallback
import com.android.axion.quicklook.QuickLookTarget
import com.android.axion.quicklook.SportsData
import com.android.axion.quicklook.nowPlayingData
import com.android.axion.quicklook.sportsData
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.util.WeakListenerManager
import javax.inject.Inject

@SysUISingleton
class QuickLookClient @Inject constructor(
    private val context: Context
) {

    interface Callback {
        fun onNowPlayingUpdate(nowPlayingText: String, tapAction: PendingIntent?) {}
        fun onNowPlayingUpdate(title: String, artist: String?, tapAction: PendingIntent?) {
            val combined = if (!artist.isNullOrBlank()) "$title - $artist" else title
            onNowPlayingUpdate(combined, tapAction)
        }
        fun onSportsUpdate(sports: List<SportsData>) {}
    }

    private val handler = Handler(Looper.getMainLooper())
    private var service: IAxQuickLookService? = null
    private var shouldBeBound = false
    private var isBound = false
    private var rebindAttempts = 0

    private var cachedNowPlayingTitle: String = ""
    private var cachedNowPlayingArtist: String? = null
    private var cachedNowPlayingAction: PendingIntent? = null
    private var cachedSports: List<SportsData> = emptyList()

    private val callbacks = WeakListenerManager<Callback>()

    private val quickLookCallback = object : IQuickLookCallback.Stub() {
        override fun onTargetsUpdated(targets: MutableList<QuickLookTarget>?) {
            val safeTargets = targets?.toList() ?: emptyList()
            handler.post { processTargets(safeTargets) }
        }
    }

    private val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IAxQuickLookService.Stub.asInterface(binder)
            rebindAttempts = 0
            try {
                // registerCallback pushes current targets asynchronously; avoid duplicate
                // synchronous getCurrentTargets() Binder IPC on the main thread.
                service?.registerCallback(quickLookCallback)
            } catch (e: RemoteException) {
                Log.e(TAG, "Failed to register callback", e)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            isBound = false
            scheduleRebind()
        }

        override fun onBindingDied(name: ComponentName?) {
            service = null
            if (isBound) {
                runCatching { context.unbindService(serviceConnection) }
                isBound = false
            }
            scheduleRebind()
        }
    }

    fun addCallback(callback: Callback) {
        callbacks.addListener(callback)
        shouldBeBound = true
        if (!isBound) {
            bindService()
        }
        deliverCachedData(callback)
    }

    fun removeCallback(callback: Callback) {
        callbacks.removeListener(callback)
        if (callbacks.isEmpty()) {
            unbindService()
        }
    }

    private fun deliverCachedData(callback: Callback) {
        if (cachedNowPlayingTitle.isNotEmpty()) {
            callback.onNowPlayingUpdate(
                cachedNowPlayingTitle,
                cachedNowPlayingArtist,
                cachedNowPlayingAction,
            )
        }
        if (cachedSports.isNotEmpty()) {
            callback.onSportsUpdate(cachedSports)
        }
    }

    private fun processTargets(targets: List<QuickLookTarget>) {
        if (callbacks.isEmpty()) {
            unbindService()
            return
        }
        var hasNowPlaying = false
        val sportsTargets = mutableListOf<SportsData>()

        for (target in targets) {
            when (target.targetType) {
                QuickLookTarget.TYPE_NOW_PLAYING -> {
                    hasNowPlaying = true
                    val np = target.nowPlayingData ?: continue
                    val npAction = target.primaryAction?.pendingIntent
                    if (np.title != cachedNowPlayingTitle ||
                        np.artist != cachedNowPlayingArtist ||
                        npAction != cachedNowPlayingAction
                    ) {
                        cachedNowPlayingTitle = np.title
                        cachedNowPlayingArtist = np.artist
                        cachedNowPlayingAction = npAction
                        callbacks.notify {
                            it.onNowPlayingUpdate(np.title, np.artist, npAction)
                        }
                    }
                }
                QuickLookTarget.TYPE_SPORTS -> {
                    val s = target.sportsData ?: continue
                    sportsTargets.add(s)
                }
            }
        }

        if (sportsTargets != cachedSports) {
            cachedSports = sportsTargets
            callbacks.notify { it.onSportsUpdate(sportsTargets) }
        }

        if (!hasNowPlaying && cachedNowPlayingTitle.isNotEmpty()) {
            cachedNowPlayingTitle = ""
            cachedNowPlayingArtist = null
            cachedNowPlayingAction = null
            callbacks.notify { it.onNowPlayingUpdate("", null, null) }
        }
    }

    private fun bindService() {
        if (!shouldBeBound || isBound) return
        // Only bind a platform-signed AxQuickLook.
        if (context.packageManager.checkSignatures("android", SERVICE_PACKAGE) !=
                PackageManager.SIGNATURE_MATCH) {
            return
        }
        val intent = Intent(SERVICE_ACTION).apply {
            setPackage(SERVICE_PACKAGE)
        }
        try {
            isBound = context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (e: SecurityException) {
            Log.e(TAG, "Failed to bind to AxQuickLook service", e)
        }
    }

    private fun unbindService() {
        shouldBeBound = false
        handler.removeCallbacksAndMessages(null)
        rebindAttempts = 0
        if (isBound) {
            try {
                service?.unregisterCallback(quickLookCallback)
            } catch (e: RemoteException) {
                Log.e(TAG, "Failed to unregister callback", e)
            }
            try {
                context.unbindService(serviceConnection)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Service not registered", e)
            }
            isBound = false
        }
        service = null
    }

    private fun scheduleRebind() {
        if (!shouldBeBound || callbacks.isEmpty()) return
        rebindAttempts++
        val delay = (REBIND_DELAY_MS * rebindAttempts).coerceAtMost(MAX_REBIND_DELAY_MS)
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ bindService() }, delay)
    }

    companion object {
        private const val TAG = "QuickLookClient"
        private const val SERVICE_ACTION = "com.android.axion.quicklook.SERVICE"
        private const val SERVICE_PACKAGE = "com.android.axion.quicklook"
        private const val REBIND_DELAY_MS = 5000L
        private const val MAX_REBIND_DELAY_MS = 30000L
    }
}
