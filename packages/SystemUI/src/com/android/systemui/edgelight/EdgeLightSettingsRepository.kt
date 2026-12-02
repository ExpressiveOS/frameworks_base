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

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.flow.combine

const val EDGE_LIGHT_DEFAULT_SPREAD = 0.00f
const val EDGE_LIGHT_DEFAULT_INTENSITY = 0.00f

data class EdgeLightSettings(
    val isEnabled: Boolean,
    val colorMode: String,
    val customColor: Int,
    val pulseCount: Int,
    val strokeWidth: Int,
    val edgeStyle: String,
    val animationEffect: String,
    val spread: Float = EDGE_LIGHT_DEFAULT_SPREAD,
    val intensity: Float = EDGE_LIGHT_DEFAULT_INTENSITY,
)

class EdgeLightSettingsRepository(context: Context) {

    private val resolver: ContentResolver = context.contentResolver

    private val DEFAULT_CUSTOM_COLOR = Color.WHITE

    private fun buildSettings(
        enabled: Int,
        mode: String,
        color: Int,
        pulses: Int,
        width: Int,
        style: String,
        effect: String,
        spreadRaw: Int,
        intensityRaw: Int,
    ): EdgeLightSettings = EdgeLightSettings(
        isEnabled = enabled == 1,
        colorMode = mode,
        customColor = color,
        pulseCount = pulses.coerceIn(1, 5),
        strokeWidth = width.coerceIn(2, 32),
        edgeStyle = style,
        animationEffect = effect,
        spread = (spreadRaw / 100f).coerceIn(0.05f, 1f),
        intensity = (intensityRaw / 100f).coerceIn(0f, 1f),
    )

    val settingsFlow: Flow<EdgeLightSettings> = combine(
        observeSettingInt(SETTING_ENABLED, 0),
        observeSettingString(SETTING_COLOR_MODE, "accent"),
        observeSettingInt(SETTING_CUSTOM_COLOR, DEFAULT_CUSTOM_COLOR),
        observeSettingInt(SETTING_PULSE_COUNT, 3),
        observeSettingInt(SETTING_STROKE_WIDTH, 8),
        observeSettingString(SETTING_EDGE_STYLE, "default"),
        observeSettingString(SETTING_ANIMATION_EFFECT, "none"),
        observeSettingInt(SETTING_SPREAD, (EDGE_LIGHT_DEFAULT_SPREAD * 100).toInt()),
        observeSettingInt(SETTING_INTENSITY, (EDGE_LIGHT_DEFAULT_INTENSITY * 100).toInt()),
    ) { flows: Array<Any?> ->
        buildSettings(
            enabled = flows[0] as Int,
            mode = flows[1] as String,
            color = flows[2] as Int,
            pulses = flows[3] as Int,
            width = flows[4] as Int,
            style = flows[5] as String,
            effect = flows[6] as String,
            spreadRaw = flows[7] as Int,
            intensityRaw = flows[8] as Int,
        )
    }.distinctUntilChanged()

    fun currentSettings(): EdgeLightSettings = buildSettings(
        enabled = Settings.System.getIntForUser(resolver, SETTING_ENABLED, 0, UserHandle.USER_CURRENT),
        mode = Settings.System.getStringForUser(resolver, SETTING_COLOR_MODE, UserHandle.USER_CURRENT) ?: "accent",
        color = Settings.System.getIntForUser(resolver, SETTING_CUSTOM_COLOR, DEFAULT_CUSTOM_COLOR, UserHandle.USER_CURRENT),
        pulses = Settings.System.getIntForUser(resolver, SETTING_PULSE_COUNT, 3, UserHandle.USER_CURRENT),
        width = Settings.System.getIntForUser(resolver, SETTING_STROKE_WIDTH, 8, UserHandle.USER_CURRENT),
        style = Settings.System.getStringForUser(resolver, SETTING_EDGE_STYLE, UserHandle.USER_CURRENT) ?: "default",
        effect = Settings.System.getStringForUser(resolver, SETTING_ANIMATION_EFFECT, UserHandle.USER_CURRENT) ?: "none",
        spreadRaw = Settings.System.getIntForUser(resolver, SETTING_SPREAD, (EDGE_LIGHT_DEFAULT_SPREAD * 100).toInt(), UserHandle.USER_CURRENT),
        intensityRaw = Settings.System.getIntForUser(resolver, SETTING_INTENSITY, (EDGE_LIGHT_DEFAULT_INTENSITY * 100).toInt(), UserHandle.USER_CURRENT),
    )

    private fun observeSettingInt(key: String, default: Int): Flow<Int> = callbackFlow {
        val uri = Settings.System.getUriFor(key)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                trySend(Settings.System.getIntForUser(resolver, key, default, UserHandle.USER_CURRENT))
            }
        }
        resolver.registerContentObserver(uri, false, observer, UserHandle.USER_ALL)
        trySend(Settings.System.getIntForUser(resolver, key, default, UserHandle.USER_CURRENT))
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.distinctUntilChanged()

    private fun observeSettingString(key: String, default: String): Flow<String> = callbackFlow {
        val uri = Settings.System.getUriFor(key)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                trySend(Settings.System.getStringForUser(resolver, key, UserHandle.USER_CURRENT) ?: default)
            }
        }
        resolver.registerContentObserver(uri, false, observer, UserHandle.USER_ALL)
        trySend(Settings.System.getStringForUser(resolver, key, UserHandle.USER_CURRENT) ?: default)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.distinctUntilChanged()

    companion object {
        private const val SETTING_ENABLED = Settings.System.EDGE_LIGHT_ENABLED
        private const val SETTING_COLOR_MODE = Settings.System.EDGE_LIGHT_COLOR_MODE
        private const val SETTING_CUSTOM_COLOR = Settings.System.EDGE_LIGHT_CUSTOM_COLOR
        private const val SETTING_PULSE_COUNT = Settings.System.EDGE_LIGHT_PULSE_COUNT
        private const val SETTING_STROKE_WIDTH = Settings.System.EDGE_LIGHT_STROKE_WIDTH
        private const val SETTING_EDGE_STYLE = Settings.System.EDGE_LIGHT_STYLE
        private const val SETTING_ANIMATION_EFFECT = Settings.System.EDGE_LIGHT_ANIMATION_EFFECT
        private const val SETTING_SPREAD = Settings.System.EDGE_LIGHT_SPREAD
        private const val SETTING_INTENSITY = Settings.System.EDGE_LIGHT_INTENSITY
    }
}
