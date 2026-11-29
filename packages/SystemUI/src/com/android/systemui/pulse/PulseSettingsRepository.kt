/*
 * Copyright (C) 2025 The AxionAOSP Project
 *           (C) 2025 crDroid Android Project
 *           (C) 2024-2026 Lunaris AOSP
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
package com.android.systemui.pulse

import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.settings.UserTracker
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executor
import javax.inject.Inject

@SysUISingleton
class PulseSettingsRepository @Inject constructor(
    private val context: Context,
    private val userTracker: UserTracker,
    @Main private val mainExecutor: Executor,
) {

    companion object {
        private const val PULSE_ENABLED = Settings.Secure.LOCKSCREEN_PULSE_ENABLED
        private const val PULSE_BAR_COUNT = Settings.Secure.PULSE_BAR_COUNT
        private const val PULSE_ROUNDED_BARS = Settings.Secure.PULSE_ROUNDED_BARS
        private const val PULSE_COLOR = Settings.Secure.PULSE_COLOR
        private const val PULSE_CUSTOM_COLOR = Settings.Secure.PULSE_CUSTOM_COLOR
        private const val PULSE_RENDERER = Settings.Secure.PULSE_RENDERER
        private const val PULSE_SHOW_ON_AMBIENT = Settings.Secure.PULSE_SHOW_ON_AMBIENT
        private const val PULSE_SHOW_ON_MEDIA_PLAYER = Settings.Secure.PULSE_SHOW_ON_MEDIA_PLAYER
        private const val PULSE_HEIGHT_MULTIPLIER = Settings.Secure.PULSE_HEIGHT_MULTIPLIER
        private const val PULSE_BASS_HAPTICS = Settings.Secure.PULSE_BASS_HAPTICS
        private const val PULSE_CAPTURE_MODE = Settings.Secure.PULSE_CAPTURE_MODE

        private const val DEFAULT_ENABLED = false
        private const val DEFAULT_BAR_COUNT = 32
        private const val DEFAULT_ROUNDED_BARS = false
        private const val DEFAULT_COLOR = "lavalamp"
        private const val DEFAULT_CUSTOM_COLOR = Color.WHITE
        private const val DEFAULT_RENDERER = "solid"
        private const val DEFAULT_SHOW_ON_AMBIENT = false
        private const val DEFAULT_SHOW_ON_MEDIA_PLAYER = false
        private const val DEFAULT_HEIGHT_MULTIPLIER = 100
        private const val DEFAULT_HAPTICS_MODE = 0
        private const val DEFAULT_CAPTURE_MODE = 0
    }

    private val handler = Handler(Looper.getMainLooper())
    private var settingsObserver: SettingsObserver? = null
    private var userTrackerRegistered = false
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    private val userChangedCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            invalidateCache()
        }
    }

    @Volatile private var cachedEnabled: Boolean? = null
    @Volatile private var cachedBarCount: Int? = null
    @Volatile private var cachedRoundedBars: Boolean? = null
    @Volatile private var cachedColorMode: String? = null
    @Volatile private var cachedCustomColor: Int? = null
    @Volatile private var cachedRenderer: String? = null
    @Volatile private var cachedShowOnAmbient: Boolean? = null
    @Volatile private var cachedShowOnMediaPlayer: Boolean? = null
    @Volatile private var cachedHeightMultiplier: Float? = null
    @Volatile private var cachedHapticsMode: Int? = null
    @Volatile private var cachedCaptureMode: PulseAudioDataProcessor.CaptureMode? = null

    fun startObserving() {
        if (!userTrackerRegistered) {
            userTracker.addCallback(userChangedCallback, mainExecutor)
            userTrackerRegistered = true
        }
        if (settingsObserver != null) return

        settingsObserver = SettingsObserver(handler) { invalidateCache() }

        listOf(
            Settings.Secure.getUriFor(PULSE_ENABLED),
            Settings.Secure.getUriFor(PULSE_BAR_COUNT),
            Settings.Secure.getUriFor(PULSE_ROUNDED_BARS),
            Settings.Secure.getUriFor(PULSE_COLOR),
            Settings.Secure.getUriFor(PULSE_CUSTOM_COLOR),
            Settings.Secure.getUriFor(PULSE_RENDERER),
            Settings.Secure.getUriFor(PULSE_SHOW_ON_AMBIENT),
            Settings.Secure.getUriFor(PULSE_SHOW_ON_MEDIA_PLAYER),
            Settings.Secure.getUriFor(PULSE_HEIGHT_MULTIPLIER),
            Settings.Secure.getUriFor(PULSE_BASS_HAPTICS),
            Settings.Secure.getUriFor(PULSE_CAPTURE_MODE)
        ).forEach { uri ->
            context.contentResolver.registerContentObserver(
                uri, false, settingsObserver!!, UserHandle.USER_ALL
            )
        }
    }

    fun stopObserving() {
        if (listeners.isNotEmpty()) return
        settingsObserver?.let {
            context.contentResolver.unregisterContentObserver(it)
            settingsObserver = null
        }
        if (userTrackerRegistered) {
            userTracker.removeCallback(userChangedCallback)
            userTrackerRegistered = false
        }
    }

    fun setOnSettingsChangedListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeOnSettingsChangedListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun isPulseEnabled(): Boolean {
        cachedEnabled?.let { return it }
        return getSecureSetting(PULSE_ENABLED, DEFAULT_ENABLED).also { cachedEnabled = it }
    }

    fun getBarCount(): Int {
        cachedBarCount?.let { return it }
        return getSecureSetting(PULSE_BAR_COUNT, DEFAULT_BAR_COUNT)
            .coerceIn(8, 64).also { cachedBarCount = it }
    }

    fun isRoundedBarsEnabled(): Boolean {
        cachedRoundedBars?.let { return it }
        return getSecureSetting(PULSE_ROUNDED_BARS, DEFAULT_ROUNDED_BARS).also { cachedRoundedBars = it }
    }

    fun getColorMode(): String {
        cachedColorMode?.let { return it }
        return getSecureStringSetting(PULSE_COLOR, DEFAULT_COLOR).also { cachedColorMode = it }
    }

    fun getCustomColor(): Int {
        cachedCustomColor?.let { return it }
        return getSecureSetting(PULSE_CUSTOM_COLOR, DEFAULT_CUSTOM_COLOR).also { cachedCustomColor = it }
    }

    fun isPulseShowOnAmbient(): Boolean {
        cachedShowOnAmbient?.let { return it }
        return getSecureSetting(PULSE_SHOW_ON_AMBIENT, DEFAULT_SHOW_ON_AMBIENT).also { cachedShowOnAmbient = it }
    }

    fun isPulseMediaEnabled(): Boolean {
        cachedShowOnMediaPlayer?.let { return it }
        return getSecureSetting(PULSE_SHOW_ON_MEDIA_PLAYER, DEFAULT_SHOW_ON_MEDIA_PLAYER)
            .also { cachedShowOnMediaPlayer = it }
    }

    fun getStyleMode(): String {
        cachedRenderer?.let { return it }
        val raw = getSecureStringSetting(PULSE_RENDERER, DEFAULT_RENDERER)
        val valid = when (raw) {
            "solid", "fading", "neon", "retro", "minimal",
            "sparkle", "matrix", "particle", "waveform", "dotwave" -> raw
            else -> DEFAULT_RENDERER
        }
        cachedRenderer = valid
        return valid
    }

    fun getHeightMultiplier(): Float {
        cachedHeightMultiplier?.let { return it }
        val value = getSecureSetting(PULSE_HEIGHT_MULTIPLIER, DEFAULT_HEIGHT_MULTIPLIER)
        return (value.coerceIn(25, 200) / 100f).also { cachedHeightMultiplier = it }
    }

    fun getPulseHapticsMode(): Int {
        cachedHapticsMode?.let { return it }
        return getSecureSetting(PULSE_BASS_HAPTICS, DEFAULT_HAPTICS_MODE).also { cachedHapticsMode = it }
    }

    fun getCaptureMode(): PulseAudioDataProcessor.CaptureMode {
        cachedCaptureMode?.let { return it }
        val raw = getSecureSetting(PULSE_CAPTURE_MODE, DEFAULT_CAPTURE_MODE)
        return PulseAudioDataProcessor.CaptureMode.fromInt(raw).also { cachedCaptureMode = it }
    }

    fun invalidateCache() {
        cachedEnabled = null
        cachedBarCount = null
        cachedRoundedBars = null
        cachedColorMode = null
        cachedCustomColor = null
        cachedRenderer = null
        cachedShowOnAmbient = null
        cachedHeightMultiplier = null
        cachedHapticsMode = null
        cachedCaptureMode = null
        cachedShowOnMediaPlayer = null
        listeners.forEach { it.invoke() }
    }

    private fun getSecureSetting(key: String, defaultValue: Boolean): Boolean {
        return Settings.Secure.getIntForUser(
            context.contentResolver, key, if (defaultValue) 1 else 0, userTracker.userId
        ) == 1
    }

    private fun getSecureSetting(key: String, defaultValue: Int): Int {
        return Settings.Secure.getIntForUser(
            context.contentResolver, key, defaultValue, userTracker.userId
        )
    }

    private fun getSecureStringSetting(key: String, defaultValue: String): String {
        return Settings.Secure.getStringForUser(
            context.contentResolver, key, userTracker.userId
        ) ?: defaultValue
    }

    private inner class SettingsObserver(
        handler: Handler,
        private val onChange: () -> Unit
    ) : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            super.onChange(selfChange, uri)
            onChange()
        }
    }

    fun getBarGapPx(): Float = 2f * context.resources.displayMetrics.density
    fun getDivisions(): Int = 16
    fun getBlockStrokePx(): Float = 4f * context.resources.displayMetrics.density
    fun getFilledBlockSizePx(): Float = 4f * context.resources.displayMetrics.density
    fun getEmptyBlockSizePx(): Float = 1f * context.resources.displayMetrics.density
    fun displayDensity(): Float = context.resources.displayMetrics.density
}
