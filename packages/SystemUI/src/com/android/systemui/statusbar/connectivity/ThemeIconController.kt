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

package com.android.systemui.statusbar.connectivity

import android.content.Context
import android.content.res.ThemeEngine
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.res.R
import com.android.systemui.statusbar.core.NewStatusBarIcons
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object ThemeIconController {

    private val SIGNAL_4BAR_NAMES = arrayOf(
        "ic_signal_cellular_0_4_bar",
        "ic_signal_cellular_1_4_bar",
        "ic_signal_cellular_2_4_bar",
        "ic_signal_cellular_3_4_bar",
        "ic_signal_cellular_4_4_bar",
    )

    private val SIGNAL_5BAR_NAMES = arrayOf(
        "ic_signal_cellular_0_5_bar",
        "ic_signal_cellular_1_5_bar",
        "ic_signal_cellular_2_5_bar",
        "ic_signal_cellular_3_5_bar",
        "ic_signal_cellular_4_5_bar",
        "ic_signal_cellular_5_5_bar",
    )

    private val WIFI_ICON_NAMES = arrayOf(
        "ic_wifi_signal_0",
        "ic_wifi_signal_1",
        "ic_wifi_signal_2",
        "ic_wifi_signal_3",
        "ic_wifi_signal_4",
    )

    private val _themeVersion = MutableStateFlow(0L)
    val themeVersion: StateFlow<Long> = _themeVersion.asStateFlow()

    private const val MAX_CACHE_ENTRIES = 64

    private const val CAT_ICON_PACK_ANDROID = "android.theme.customization.icon_pack.android"
    private const val CAT_ICON_PACK_SYSTEMUI = "android.theme.customization.icon_pack.systemui"
    private const val CAT_WIFI_ICON = "android.theme.customization.wifi_icon"

    private data class QsIconCandidate(val overlayCategory: String, val drawableName: String)

    data class ThemedQsIcon(
        val drawable: Drawable,
        val packageName: String,
        val resId: Int,
    )

    private val QS_ICON_MAP: Map<String, List<QsIconCandidate>> = mapOf(
        "qs_airplane_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_airplane")),
        "qs_airplane_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_airplane")),
        "qs_auto_rotate_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_auto_rotate")),
        "qs_auto_rotate_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_auto_rotate")),
        "qs_battery_saver_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_battery_saver")),
        "qs_battery_saver_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_battery_saver")),
        "qs_bluetooth_icon_on" to listOf(
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_bluetooth_on"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_bluetooth"),
        ),
        "qs_bluetooth_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_bluetooth")),
        "qs_bluetooth_icon_disconnected" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_bluetooth")),
        "qs_bluetooth_icon_search" to listOf(
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_bluetooth_connecting"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_bluetooth"),
        ),
        "qs_dnd_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_dnd")),
        "qs_dnd_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_dnd")),
        "qs_flashlight_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_flashlight")),
        "qs_flashlight_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_flashlight")),
        "qs_nightlight_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_night_display_on")),
        "qs_nightlight_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_night_display_on")),
        "qs_light_dark_theme_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_ui_mode_night")),
        "qs_light_dark_theme_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_ui_mode_night")),
        "qs_data_saver_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_data_saver")),
        "qs_data_saver_icon_off" to listOf(
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_data_saver_off"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_data_saver"),
        ),
        "qs_hotspot_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_hotspot")),
        "qs_hotspot_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_hotspot")),
        "qs_hotspot_icon_search" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_hotspot")),
        "qs_location_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_location")),
        "qs_location_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_location")),
        "qs_invert_colors_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_invert_colors")),
        "qs_invert_colors_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_invert_colors")),
        "qs_screen_record_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_screenrecord")),
        "qs_screen_record_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_screenrecord")),
        "qs_screen_record_icon" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_screenrecord")),
        "qs_camera_access_icon_on" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_camera")),
        "qs_camera_access_icon_off" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_camera")),
        "ic_wifi_0" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_0"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_0"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_0"),
        ),
        "ic_wifi_1" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_1"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_1"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_1"),
        ),
        "ic_wifi_2" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_2"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_2"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_2"),
        ),
        "ic_wifi_3" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_4"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_4"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_4"),
        ),
        "ic_wifi_0_error" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_0"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_0"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_0"),
        ),
        "ic_wifi_1_error" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_1"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_1"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_1"),
        ),
        "ic_wifi_2_error" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_2"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_2"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_2"),
        ),
        "ic_wifi_3_error" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_4"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_4"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_4"),
        ),
        "vd_wifi" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_4"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_4"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_4"),
        ),
        "ic_wifi_off" to listOf(
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_disconnected"),
        ),
        "ic_wifi_4" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_4"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_4"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_4"),
        ),
        "ic_wifi_signal_0" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_0"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_0"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_0"),
        ),
        "ic_wifi_signal_1" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_1"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_1"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_1"),
        ),
        "ic_wifi_signal_2" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_2"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_2"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_2"),
        ),
        "ic_wifi_signal_3" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_3"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_3"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_3"),
        ),
        "ic_wifi_signal_4" to listOf(
            QsIconCandidate(CAT_WIFI_ICON, "ic_wifi_signal_4"),
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_4"),
            QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_wifi_signal_4"),
        ),
        "ic_qs_no_internet_unavailable" to listOf(
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_disconnected"),
        ),
        "ic_qs_no_internet_available" to listOf(
            QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_qs_wifi_disconnected"),
        ),
        "ic_cast" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_cast")),
        "ic_cast_connected" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_cast_connected")),
        "ic_alarm" to listOf(QsIconCandidate(CAT_ICON_PACK_SYSTEMUI, "ic_alarm")),
        "ic_zen_priority_modes" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_dnd")),
        "ic_cell_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_signal_cellular_4_4_bar")),
        "ic_cell_off" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_signal_cellular_0_4_bar")),
        "ic_qs_airplane" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_airplane")),
        "ic_qs_auto_rotate" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_auto_rotate")),
        "ic_qs_battery_saver" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_battery_saver")),
        "ic_qs_bluetooth" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_bluetooth")),
        "ic_qs_dnd" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_dnd")),
        "ic_qs_flashlight" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_flashlight")),
        "ic_qs_night_display_on" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_night_display_on")),
        "ic_qs_ui_mode_night" to listOf(QsIconCandidate(CAT_ICON_PACK_ANDROID, "ic_qs_ui_mode_night")),
    )

    private val refreshCallbacks = CopyOnWriteArrayList<Runnable>()
    private val scaledBitmapCache = ConcurrentHashMap<String, Bitmap>()
    private val qsDrawableCache = ConcurrentHashMap<String, Pair<Int, Drawable.ConstantState>>()
    private val overlayResourcesCache = ConcurrentHashMap<String, android.content.res.Resources>()
    @Volatile private var wifiResIds: IntArray? = null
    @Volatile private var qsPackagesLoaded: Boolean = false
    @Volatile private var cachedAndroidIconPack: String? = null
    @Volatile private var cachedSystemUiIconPack: String? = null
    @Volatile private var cachedWifiIconPack: String? = null

    @JvmStatic
    fun registerRefreshCallback(callback: Runnable) {
        refreshCallbacks.add(callback)
    }

    @JvmStatic
    fun unregisterRefreshCallback(callback: Runnable) {
        refreshCallbacks.remove(callback)
    }

    @JvmStatic
    fun onThemeChanged(tiles: Collection<com.android.systemui.plugins.qs.QSTile>) {
        scaledBitmapCache.clear()
        qsDrawableCache.clear()
        overlayResourcesCache.clear()
        qsPackagesLoaded = false
        cachedAndroidIconPack = null
        cachedSystemUiIconPack = null
        cachedWifiIconPack = null
        wifiResIds = null
        QSTileImpl.ResourceIcon.clearCache()
        for (tile in tiles) {
            tile.refreshState()
        }

        _themeVersion.value++

        for (cb in refreshCallbacks) {
            cb.run()
        }
    }

    @JvmStatic
    fun getThemedSignalIcon(context: Context, level: Int, numLevels: Int): Drawable? {
        val engine = ThemeEngine.getInstance(context) ?: return null
        val names = if (numLevels > 5) SIGNAL_5BAR_NAMES else SIGNAL_4BAR_NAMES
        if (level < 0 || level >= names.size) return null
        return getOrScaleIcon(context, engine, names[level], getSignalIconSize(context))
    }

    @JvmStatic
    fun hasThemedSignalIcons(context: Context): Boolean {
        val engine = ThemeEngine.getInstance(context) ?: return false
        return engine.isTargetedResource(SIGNAL_4BAR_NAMES[0])
    }

    @JvmStatic
    fun getThemedWifiIcon(context: Context, resId: Int): Drawable? {
        val level = mapWifiResIdToLevel(context, resId)
        if (level < 0 || level >= WIFI_ICON_NAMES.size) return null
        val engine = ThemeEngine.getInstance(context) ?: return null
        return getOrScaleIcon(context, engine, WIFI_ICON_NAMES[level], getWifiIconSize(context))
    }

    private fun ensureQsOverlayPackagesLoaded(context: Context) {
        if (qsPackagesLoaded) return
        val engine = ThemeEngine.getInstance(context) ?: return
        cachedAndroidIconPack = engine.getEnabledPackage(CAT_ICON_PACK_ANDROID)
        cachedSystemUiIconPack = engine.getEnabledPackage(CAT_ICON_PACK_SYSTEMUI)
        cachedWifiIconPack = engine.getEnabledPackage(CAT_WIFI_ICON)
            ?: engine.getEnabledPackage(ThemeEngine.CATEGORY_STATUSBAR_WIFI)
        qsPackagesLoaded = true
    }

    private fun getCachedOverlayResources(
        context: Context,
        overlayPackage: String,
    ): android.content.res.Resources? {
        overlayResourcesCache[overlayPackage]?.let { return it }
        return try {
            val res = context.packageManager.getResourcesForApplication(overlayPackage)
            overlayResourcesCache[overlayPackage] = res
            res
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun getThemedQsIcon(context: Context, resId: Int): ThemedQsIcon? {
        if (resId == 0) return null
        ensureQsOverlayPackagesLoaded(context)
        val androidPkg = cachedAndroidIconPack
        val systemUiPkg = cachedSystemUiIconPack
        val wifiPkg = cachedWifiIconPack
        if (androidPkg.isNullOrEmpty() && systemUiPkg.isNullOrEmpty() && wifiPkg.isNullOrEmpty()) {
            return null
        }

        val entryName = try {
            context.resources.getResourceEntryName(resId)
        } catch (_: Exception) {
            return null
        }
        val candidates = QS_ICON_MAP[entryName] ?: return null
        for (candidate in candidates) {
            val targetPkg = when (candidate.overlayCategory) {
                CAT_ICON_PACK_ANDROID -> androidPkg
                CAT_ICON_PACK_SYSTEMUI -> systemUiPkg
                CAT_WIFI_ICON -> wifiPkg
                else -> null
            } ?: continue
            if (targetPkg.isEmpty()) continue
            val resolved = loadOverlayVectorDrawable(context, targetPkg, candidate.drawableName)
            if (resolved != null) return resolved
        }
        return null
    }

    private fun loadOverlayVectorDrawable(
        context: Context,
        overlayPackage: String,
        drawableName: String,
    ): ThemedQsIcon? {
        val targetRes = getCachedOverlayResources(context, overlayPackage) ?: return null
        val cacheKey = "$overlayPackage:$drawableName"
        qsDrawableCache[cacheKey]?.let { (targetResId, state) ->
            return try {
                val drawable = state.newDrawable(targetRes).mutate()
                drawable.setTintList(null)
                ThemedQsIcon(drawable, overlayPackage, targetResId)
            } catch (_: Exception) {
                qsDrawableCache.remove(cacheKey)
                null
            }
        }
        return try {
            val targetResId = targetRes.getIdentifier(drawableName, "drawable", overlayPackage)
            if (targetResId == 0) return null
            val drawable = targetRes.getDrawable(targetResId, context.theme)?.mutate() ?: return null
            drawable.setTintList(null)
            drawable.constantState?.let { state ->
                if (qsDrawableCache.size >= MAX_CACHE_ENTRIES) {
                    qsDrawableCache.clear()
                }
                qsDrawableCache[cacheKey] = targetResId to state
            }
            ThemedQsIcon(drawable, overlayPackage, targetResId)
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrScaleIcon(
        context: Context,
        engine: ThemeEngine,
        iconName: String,
        size: IconSize,
    ): Drawable? {
        val key = "$iconName:${size.width}x${size.height}"
        scaledBitmapCache[key]?.let { cached ->
            return BitmapDrawable(context.resources, cached)
        }
        val d = engine.getSystemThemeIconDrawable(iconName) ?: return null
        val bitmap = renderAndTrimBitmap(d, size)
        if (scaledBitmapCache.size >= MAX_CACHE_ENTRIES) {
            scaledBitmapCache.clear()
        }
        scaledBitmapCache[key] = bitmap
        return BitmapDrawable(context.resources, bitmap)
    }

    @JvmStatic
    fun applyThemedSignalIcon(
        context: Context, iconView: ImageView, parentGroup: android.view.ViewGroup,
        level: Int, numLevels: Int, fallback: Runnable
    ) {
        val themed = getThemedSignalIcon(context, level, numLevels)
        if (themed != null) {
            iconView.setImageDrawable(themed)
        } else {
            fallback.run()
        }
        parentGroup.invalidate()
    }

    private fun mapWifiResIdToLevel(context: Context, resId: Int): Int {
        if (resId == 0) return -1
        if (resId == com.android.internal.R.drawable.ic_wifi_signal_0) return 0
        if (resId == com.android.internal.R.drawable.ic_wifi_signal_1) return 1
        if (resId == com.android.internal.R.drawable.ic_wifi_signal_2) return 2
        if (resId == com.android.internal.R.drawable.ic_wifi_signal_3) return 3
        if (resId == com.android.internal.R.drawable.ic_wifi_signal_4) return 4

        if (wifiResIds == null) {
            val res = context.resources
            val pkg = context.packageName
            wifiResIds = intArrayOf(
                res.getIdentifier("ic_wifi_0", "drawable", pkg),
                res.getIdentifier("ic_wifi_1", "drawable", pkg),
                res.getIdentifier("ic_wifi_2", "drawable", pkg),
                res.getIdentifier("ic_wifi_3", "drawable", pkg),
            )
        }
        val ids = wifiResIds ?: return -1
        for (i in ids.indices) {
            if (ids[i] != 0 && ids[i] == resId) return i
        }
        return -1
    }

    private fun getSignalIconSize(context: Context): IconSize {
        if (NewStatusBarIcons.isEnabled) {
            return getIconSize(
                context,
                R.dimen.status_bar_signal_overlay_width,
                R.dimen.status_bar_signal_overlay_height,
            )
        }
        val size = context.resources.getDimensionPixelSize(R.dimen.status_bar_mobile_signal_size)
        return IconSize(size, size)
    }

    private fun getWifiIconSize(context: Context): IconSize {
        if (NewStatusBarIcons.isEnabled) {
            return getIconSize(
                context,
                R.dimen.status_bar_wifi_overlay_width,
                R.dimen.status_bar_wifi_overlay_height,
            )
        }
        val size = context.resources.getDimensionPixelSize(R.dimen.status_bar_wifi_signal_size)
        return IconSize(size, size)
    }

    private fun getIconSize(context: Context, widthRes: Int, heightRes: Int): IconSize =
        IconSize(
            context.resources.getDimensionPixelSize(widthRes),
            context.resources.getDimensionPixelSize(heightRes),
        )

    private fun renderAndTrimBitmap(d: Drawable, size: IconSize): Bitmap {
        val width = size.width.coerceAtLeast(1)
        val height = size.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val intrinsicWidth = if (d.intrinsicWidth > 0) d.intrinsicWidth else width
        val intrinsicHeight = if (d.intrinsicHeight > 0) d.intrinsicHeight else height
        val scale = min(width.toFloat() / intrinsicWidth, height.toFloat() / intrinsicHeight)
        val scaledWidth = (intrinsicWidth * scale).roundToInt().coerceIn(1, width)
        val scaledHeight = (intrinsicHeight * scale).roundToInt().coerceIn(1, height)
        val left = (width - scaledWidth) / 2
        val top = (height - scaledHeight) / 2
        val oldBounds = Rect(d.bounds)
        d.setBounds(left, top, left + scaledWidth, top + scaledHeight)
        d.draw(canvas)
        d.setBounds(oldBounds)
        return bitmap.trimTransparentPadding()
    }

    private fun Bitmap.trimTransparentPadding(): Bitmap {
        val bounds = findOpaqueBounds() ?: return this
        if (
            bounds.left == 0 &&
                bounds.top == 0 &&
                bounds.right == width &&
                bounds.bottom == height
        ) {
            return this
        }
        val trimmed = Bitmap.createBitmap(
            this,
            bounds.left,
            bounds.top,
            bounds.width(),
            bounds.height(),
        )
        recycle()
        return trimmed
    }

    private fun Bitmap.findOpaqueBounds(): Rect? {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        val pixels = IntArray(width)
        for (y in 0 until height) {
            getPixels(pixels, 0, width, 0, y, width, 1)
            for (x in 0 until width) {
                if ((pixels[x] ushr 24) == 0) {
                    continue
                }
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        if (right < left || bottom < top) {
            return null
        }
        return Rect(left, top, right + 1, bottom + 1)
    }

    private data class IconSize(val width: Int, val height: Int)
}
