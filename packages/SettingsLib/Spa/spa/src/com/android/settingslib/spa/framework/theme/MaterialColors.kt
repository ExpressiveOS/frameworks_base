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

package com.android.settingslib.spa.framework.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

private const val SETTING_EOS_BLACK_THEME = "eos_black_theme"
private const val SETTING_BERRY_BLACK_THEME = "berry_black_theme"

private fun isPureBlackEnabled(context: Context): Boolean {
    val cr = context.contentResolver
    return Settings.Secure.getInt(cr, SETTING_EOS_BLACK_THEME, 0) == 1 ||
        Settings.Secure.getInt(cr, SETTING_BERRY_BLACK_THEME, 0) == 1
}

@Composable
private fun rememberPureBlackEnabled(context: Context): Boolean {
    var enabled by remember(context) { mutableStateOf(isPureBlackEnabled(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    enabled = isPureBlackEnabled(context)
                }
            }
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(SETTING_EOS_BLACK_THEME),
            false,
            observer,
        )
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(SETTING_BERRY_BLACK_THEME),
            false,
            observer,
        )
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

private fun ColorScheme.withPureBlackRamp(): ColorScheme =
    copy(
        background = Color(0xFF000000),
        onBackground = Color(0xFFE6E6E9),
        surface = Color(0xFF000000),
        onSurface = Color(0xFFE6E6E9),
        surfaceDim = Color(0xFF000000),
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = Color(0xFF101012),
        surfaceContainer = Color(0xFF141416),
        surfaceContainerHigh = Color(0xFF18181B),
        surfaceVariant = Color(0xFF18181B),
        onSurfaceVariant = Color(0xFFC5C6CE),
        surfaceContainerHighest = Color(0xFF1C1C1F),
        surfaceBright = Color(0xFF222226),
        outline = Color(0xFF8E9099),
        outlineVariant = Color(0xFF34343A),
        surfaceTint = Color.Transparent,
    )

@Composable
internal fun materialColorScheme(isDarkTheme: Boolean): ColorScheme {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isPureBlack = rememberPureBlackEnabled(context)
    return remember(context, isDarkTheme, configuration, isPureBlack) {
        val base =
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (isDarkTheme) dynamicDarkColorScheme(context)
                    else dynamicLightColorScheme(context)
                }
                isDarkTheme -> darkColorScheme()
                else -> lightColorScheme()
            }
        if (isDarkTheme && isPureBlack) base.withPureBlackRamp() else base
    }
}

val ColorScheme.divider: Color
    get() = onSurface.copy(SettingsOpacity.Divider)

val ColorScheme.surfaceTone: Color
    get() = primary.copy(SettingsOpacity.SurfaceTone)

/** The overall background color in Settings. */
val ColorScheme.settingsBackground: Color
    get() = if (surface.luminance() < 0.5f) surface else surfaceContainer

/** The elevated card surface color in Settings. */
val ColorScheme.settingsCardBackground: Color
    get() = if (surface.luminance() < 0.5f) surfaceContainerHigh else surfaceBright
