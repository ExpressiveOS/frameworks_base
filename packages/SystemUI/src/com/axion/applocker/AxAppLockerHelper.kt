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
package com.axion.applocker

import android.app.AxSandboxManager
import android.app.AxSandboxManager.AppLockState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import com.android.internal.app.IAppLockStateListener
import com.android.internal.app.IAppSessionListener
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.shade.QuickSettingsControllerImpl
import com.android.systemui.shade.ShadeController
import com.android.systemui.statusbar.policy.KeyguardStateController
import dagger.Lazy
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import javax.inject.Inject

@SysUISingleton
class AxAppLockerHelper @Inject constructor(
    private val qsController: Lazy<QuickSettingsControllerImpl>,
    private val shadeController: Lazy<ShadeController>,
    private val keyguardStateController: KeyguardStateController,
    private val sandboxManager: AxSandboxManager?,
    @Main private val mainExecutor: Executor,
) : CoreStartable {

    companion object {
        private const val TAG = "AxAppLockerHelper"
        private const val PENDING_EXPIRY_MS = 15_000L
        private fun sessionKey(userId: Int, packageName: String): String = "$userId:$packageName"
    }

    @Volatile private var listenersRegistered = false
    // userId -> (package -> has an App Lock). Keyed without building a string, because the
    // notification rows ask on every layout pass.
    private val hasLockCache = ConcurrentHashMap<Int, ConcurrentHashMap<String, Boolean>>()
    private val sessionAuthCache = ConcurrentHashMap<String, Boolean>()
    private val refreshListeners = CopyOnWriteArrayList<Runnable>()
    private val notifUnlocks = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val pendingNotifOnly = ConcurrentHashMap<String, Long>()

    private val keyguardCallback = object : KeyguardStateController.Callback {
        override fun onKeyguardShowingChanged() {
            if (keyguardStateController.isShowing) {
                notifUnlocks.clear()
                pendingNotifOnly.clear()
                sessionAuthCache.clear()
                mainExecutor.execute { refreshState() }
            }
        }
    }

    private val lockStateListener = object : IAppLockStateListener.Stub() {
        override fun onAppLockStateChanged(packageName: String, locked: Boolean) {
            if (packageName.isBlank()) return
            // Drop every user's cached entry so the next hasAppLock() asks system_server again.
            hasLockCache.values.forEach { it.remove(packageName) }
            clearSessionCacheFor(packageName)
            if (!locked) {
                val suffix = ":$packageName"
                notifUnlocks.removeAll { it.endsWith(suffix) }
                pendingNotifOnly.keys.removeAll { it.endsWith(suffix) }
            }
            mainExecutor.execute {
                if (!SceneContainerFlag.isEnabled) {
                    qsController.get().onAppLockerUpdated(packageName)
                }
                refreshState()
            }
        }
    }

    private val sessionListener = object : IAppSessionListener.Stub() {
        override fun onAppUnlocked(packageName: String, userId: Int) {
            if (packageName.isBlank()) return
            val key = sessionKey(userId, packageName)
            sessionAuthCache[key] = false
            val pendingTs = pendingNotifOnly.remove(key)
            val now = SystemClock.elapsedRealtime()
            val notifOnly = pendingTs != null && now - pendingTs < PENDING_EXPIRY_MS
            if (notifOnly) notifUnlocks.add(key)
            mainExecutor.execute {
                if (notifOnly) {
                    shadeController.get().animateExpandShade()
                }
                if (!SceneContainerFlag.isEnabled) {
                    qsController.get().onAppLockerUpdated(packageName)
                }
                refreshState()
            }
        }

        override fun onAppLocked(packageName: String, userId: Int) {
            if (packageName.isBlank()) return
            val key = sessionKey(userId, packageName)
            pendingNotifOnly.remove(key)
            if (!notifUnlocks.contains(key)) {
                sessionAuthCache[key] = true
            }
            mainExecutor.execute {
                if (!SceneContainerFlag.isEnabled) {
                    qsController.get().onAppLockerUpdated(packageName)
                }
                refreshState()
            }
        }
    }

    fun addRefreshListener(listener: Runnable) {
        refreshListeners.addIfAbsent(listener)
    }

    fun removeRefreshListener(listener: Runnable) {
        refreshListeners.remove(listener)
    }

    private fun refreshState() {
        refreshListeners.forEach { it.run() }
    }

    private fun clearSessionCacheFor(packageName: String) {
        sessionAuthCache.keys.removeAll { it.endsWith(":$packageName") }
    }

    private val retryHandler = Handler(Looper.getMainLooper())
    private var registerRetryAttempt = 0
    private val retryRegisterRunnable = Runnable { registerListeners() }

    private fun scheduleListenerRetry() {
        if (listenersRegistered || registerRetryAttempt >= 6) return
        val delayMs = (1000L shl registerRetryAttempt.coerceAtMost(5)).coerceAtMost(30_000L)
        registerRetryAttempt++
        retryHandler.removeCallbacks(retryRegisterRunnable)
        retryHandler.postDelayed(retryRegisterRunnable, delayMs)
    }

    private fun registerListeners() {
        if (listenersRegistered) return
        val manager = sandboxManager ?: return
        try {
            manager.registerAppLockStateListener(lockStateListener)
            manager.registerAppSessionListener(sessionListener)
            listenersRegistered = true
            registerRetryAttempt = 0
            retryHandler.removeCallbacks(retryRegisterRunnable)
            // Clear any stale entries after reconnecting so fresh state is queried.
            hasLockCache.clear()
            sessionAuthCache.clear()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to register listeners (attempt $registerRetryAttempt)", e)
            scheduleListenerRetry()
        }
    }

    override fun start() {
        keyguardStateController.addCallback(keyguardCallback)
        registerListeners()
    }

    private fun queryStateOrNull(packageName: String, userId: Int): AppLockState? {
        if (packageName.isBlank()) return AppLockState.NONE
        val manager = sandboxManager ?: return null
        if (!listenersRegistered) {
            registerListeners()
        }
        return try {
            manager.getAppLockState(packageName, userId)
        } catch (e: RuntimeException) {
            Log.w(TAG, "getState failed for $packageName (user=$userId)", e)
            listenersRegistered = false
            scheduleListenerRetry()
            null
        }
    }

    fun getState(packageName: String): AppLockState = getState(packageName, UserHandle.USER_SYSTEM)

    fun getState(packageName: String, userId: Int): AppLockState {
        return queryStateOrNull(packageName, userId) ?: AppLockState.NONE
    }

    fun hasAppLock(packageName: String, userId: Int = UserHandle.USER_SYSTEM): Boolean {
        if (packageName.isBlank()) return false
        val userCache = hasLockCache.getOrPut(userId) { ConcurrentHashMap() }
        userCache[packageName]?.let { return it }
        // Never cache transient Binder failures as false (prevents permanent fail-open leak).
        val state = queryStateOrNull(packageName, userId) ?: return false
        val hasLock = state.hasAppLock()
        userCache[packageName] = hasLock
        return hasLock
    }

    fun needsAuth(packageName: String, userId: Int): Boolean {
        if (packageName.isBlank()) return false
        if (!hasAppLock(packageName, userId)) return false
        val key = sessionKey(userId, packageName)
        if (notifUnlocks.contains(key)) return false
        sessionAuthCache[key]?.let { return it }
        // App is known-locked; fail closed (true) without caching on transient Binder error.
        val state = queryStateOrNull(packageName, userId) ?: return true
        val needsAuth = state.needsAuth()
        sessionAuthCache[key] = needsAuth
        return needsAuth
    }

    fun promptUnlock(packageName: String, userId: Int) {
        val manager = sandboxManager ?: return
        val key = sessionKey(userId, packageName)
        pendingNotifOnly[key] = SystemClock.elapsedRealtime()
        shadeController.get().collapseShade()
        try {
            manager.promptUnlock(packageName, userId)
        } catch (e: RuntimeException) {
            pendingNotifOnly.remove(key)
            Log.e(TAG, "Failed to prompt unlock", e)
        }
    }
}
