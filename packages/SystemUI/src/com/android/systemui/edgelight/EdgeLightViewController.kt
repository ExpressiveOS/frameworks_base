/*
 * Copyright (C) 2025 The AxionAOSP Project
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
package com.android.systemui.edgelight

import android.app.Notification
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Color
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import android.widget.FrameLayout

import com.android.internal.util.ContrastColorUtil
import com.android.settingslib.Utils
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.statusbar.NotificationListener
import com.android.systemui.util.ScrimUtils

import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@SysUISingleton
class EdgeLightViewController
@Inject
constructor(
    private val context: Context,
    private val listener: NotificationListener,
) : NotificationListener.NotificationHandler,
    ScrimUtils.ScrimEventListener {

    private val edgeLightView = EdgeLightView(context)
    private val settingsRepo = EdgeLightSettingsRepository(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val wallpaperManager = context.getSystemService(WallpaperManager::class.java)

    private var currentSettings = settingsRepo.currentSettings()

    private var settingsJob: Job? = null

    private var isDozing = false
    private var isKeyguardShowing = false
    private var isNotifHandlerRegistered = false

    private var lastNotificationKey: String? = null
    private var lastNotificationText: CharSequence? = null
    private var lastNotificationTime: Long = 0L
    private val deduplicationWindowMs = 3000L
    private var lastNotifColor: Int = Utils.getColorAccentDefaultColor(context)

    init {
        INSTANCE = this

        ScrimUtils.get().addListener(this)
        observeSettings()
    }

    fun getEdgeLightView(): FrameLayout = edgeLightView

    private fun getColor(): Int =
        when (currentSettings.colorMode) {
            COLOR_MODE_ACCENT -> Utils.getColorAccentDefaultColor(context)
            COLOR_MODE_CUSTOM -> currentSettings.customColor
            COLOR_MODE_WALLPAPER -> wallpaperManager
                ?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?.primaryColor?.toArgb() ?: Utils.getColorAccentDefaultColor(context)
            COLOR_MODE_NOTIFICATION -> lastNotifColor
            COLOR_MODE_RAINBOW -> EdgeLightView.COLOR_RAINBOW
            else -> Utils.getColorAccentDefaultColor(context)
        }

    private fun observeSettings() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            settingsRepo.settingsFlow.collect { settings ->
                currentSettings = settings
                applyCurrentSettings()
            }
        }
    }

    private fun applyCurrentSettings() {
        if (!currentSettings.isEnabled) {
            edgeLightView.pulseRunning = false
            edgeLightView.visible = false
            updateNotificationHandlerRegistration()
            return
        }
        edgeLightView.paintColor = getColor()
        edgeLightView.userPulseCount = currentSettings.pulseCount
        edgeLightView.userStrokeWidth = currentSettings.strokeWidth
        edgeLightView.edgeStyle = currentSettings.edgeStyle
        edgeLightView.animationEffect = currentSettings.animationEffect
        edgeLightView.userSpread = currentSettings.spread
        edgeLightView.userIntensity = currentSettings.intensity
        updateNotificationHandlerRegistration()
    }

    private fun updateNotificationHandlerRegistration() {
        val shouldRegister = currentSettings.isEnabled && isKeyguardShowing
        if (shouldRegister && !isNotifHandlerRegistered) {
            listener.addNotificationHandler(this)
            isNotifHandlerRegistered = true
        } else if (!shouldRegister && isNotifHandlerRegistered) {
            listener.removeNotificationHandler(this)
            isNotifHandlerRegistered = false
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) {
        if (!currentSettings.isEnabled || !isDozing
                || currentSettings.colorMode != COLOR_MODE_NOTIFICATION) return

        val currentKey = sbn.key
        val currentText = sbn.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)
        val now = System.currentTimeMillis()

        if (currentKey == lastNotificationKey &&
            currentText == lastNotificationText &&
            (now - lastNotificationTime <= deduplicationWindowMs)) {
            return
        }

        lastNotificationKey = currentKey
        lastNotificationText = currentText
        lastNotificationTime = now

        val notifColor = sbn.notification?.color ?: Color.TRANSPARENT
        val accent = Utils.getColorAccentDefaultColor(context)

        lastNotifColor = when {
            notifColor == Color.TRANSPARENT || notifColor == 0 -> accent
            ContrastColorUtil.isColorDark(notifColor) -> accent
            else -> notifColor
        }
        edgeLightView.paintColor = lastNotifColor
    }

    override fun onDozingChanged(dozing: Boolean) {
        isDozing = dozing
        if (!currentSettings.isEnabled || !isDozing) {
            edgeLightView.pulseRunning = false
            edgeLightView.visible = false
        }
    }

    override fun onKeyguardShowingChanged(showing: Boolean) {
        isKeyguardShowing = showing
        if (!showing || !currentSettings.isEnabled) {
            edgeLightView.pulseRunning = false
            edgeLightView.visible = false
            updateNotificationHandlerRegistration()
        } else {
            updateNotificationHandlerRegistration()
            edgeLightView.paintColor = getColor()
        }
    }

    override fun onUserChanged() {
        currentSettings = settingsRepo.currentSettings()
        applyCurrentSettings()
    }

    override fun onKeyguardFadingAwayChanged(fadingAway: Boolean) {
        if (fadingAway) {
            edgeLightView.pulseRunning = false
            edgeLightView.visible = false
        }
    }

    override fun onKeyguardGoingAwayChanged(goingAway: Boolean) {
        if (goingAway) {
            edgeLightView.pulseRunning = false
            edgeLightView.visible = false
        }
    }

    override fun setPulsing(pulsing: Boolean) {
        if (!currentSettings.isEnabled) return
        if (!pulsing) {
            edgeLightView.pulseRunning = false
            edgeLightView.visible = false
            return
        }
        if (!isDozing) return
        edgeLightView.apply {
            paintColor = getColor()
            visible = true
            pulseRunning = true
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap) {}
    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {}
    override fun onNotificationsInitialized() {}
    override fun onNotificationRankingUpdate(rankingMap: RankingMap) {}

    companion object {
        private const val COLOR_MODE_ACCENT = "accent"
        private const val COLOR_MODE_NOTIFICATION = "notification"
        private const val COLOR_MODE_WALLPAPER = "wallpaper"
        private const val COLOR_MODE_CUSTOM = "custom"
        private const val COLOR_MODE_RAINBOW = "rainbow"

        @Volatile
        private var INSTANCE: EdgeLightViewController? = null

        @JvmStatic
        fun get(context: Context): EdgeLightViewController {
            return INSTANCE ?: throw IllegalStateException(
                "EdgeLightViewController not initialized"
            )
        }
    }
}
