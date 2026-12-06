/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.systemui.common.shared.colors

import android.content.Context
import android.content.res.Configuration
import android.os.UserHandle
import android.provider.Settings
import com.android.internal.graphics.ColorUtils

object BlurPanelColors {
    private const val BLACK_PANEL_SE0_BLUR = 0xF218181B.toInt()
    private const val BLACK_PANEL_SE0_FALLBACK = 0xFF18181B.toInt()
    private const val BLACK_PANEL_BLUR = 0xF2101012.toInt()
    private const val BLACK_PANEL_FALLBACK = 0xFF101012.toInt()
    private const val SETTING_BERRY_BLACK_THEME = "berry_black_theme"

    private fun isBlackTheme(context: Context): Boolean {
        val isNight =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        if (!isNight) return false
        val cr = context.contentResolver
        return Settings.Secure.getIntForUser(
            cr,
            Settings.Secure.EOS_BLACK_THEME,
            0,
            UserHandle.USER_CURRENT,
        ) == 1 ||
            Settings.Secure.getIntForUser(
                cr,
                SETTING_BERRY_BLACK_THEME,
                0,
                UserHandle.USER_CURRENT,
            ) == 1
    }

    @JvmStatic
    fun panelWithSE0(context: Context, blurSupported: Boolean): Int {
        if (isBlackTheme(context)) {
            return if (blurSupported) BLACK_PANEL_SE0_BLUR else BLACK_PANEL_SE0_FALLBACK
        }
        return if (blurSupported) {
            ColorUtils.compositeColors(
                SurfaceEffectColors.surfaceEffect0(context),
                panelColor(context, true),
            )
        } else {
            panelColor(context, false)
        }
    }

    @JvmStatic
    fun panelColor(context: Context, blurSupported: Boolean): Int {
        if (isBlackTheme(context)) {
            return if (blurSupported) BLACK_PANEL_BLUR else BLACK_PANEL_FALLBACK
        }
        return if (blurSupported) {
            panelStandard(context)
        } else {
            panelFallback(context)
        }
    }

    @JvmStatic
    private fun panelStandard(context: Context): Int {
        val layerAbove = context.getColor(com.android.internal.R.color.shade_panel_fg)
        val layerBelow = context.getColor(com.android.internal.R.color.shade_panel_bg)
        return ColorUtils.compositeColors(layerAbove, layerBelow)
    }

    @JvmStatic
    private fun panelFallback(context: Context): Int {
        return context.getColor(com.android.internal.R.color.shade_panel_fallback)
    }
}
