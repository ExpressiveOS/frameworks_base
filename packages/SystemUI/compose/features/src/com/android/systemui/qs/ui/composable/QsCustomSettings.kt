/*
 * Copyright (C) 2026 ExpressiveOS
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

package com.android.systemui.qs.ui.composable

import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.systemui.android.header.StatusBarHeaderMachine
import com.bosphere.fadingedgelayout.FadingEdgeLayout
import kotlin.math.roundToInt

data class QsBrightnessSettings(
    val sliderAtTop: Boolean,
    val showSlider: Int,
    val volumeMode: Int = 3,
    val showRinger: Boolean = true,
    val hasExplicitVolumeSetting: Boolean = false,
)

@Composable
fun rememberQsBrightnessSettings(): QsBrightnessSettings {
    val context = LocalContext.current
    val cr = remember(context) { context.contentResolver }

    fun readCurrent(): QsBrightnessSettings {
        val position =
            runCatching {
                    Settings.Secure.getIntForUser(
                        cr,
                        Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                        0,
                        UserHandle.USER_CURRENT,
                    )
                }
                .getOrDefault(0)

        val showSliderValue =
            runCatching {
                    Settings.Secure.getIntForUser(
                        cr,
                        Settings.Secure.QS_SHOW_BRIGHTNESS_SLIDER,
                        1,
                        UserHandle.USER_CURRENT,
                    )
                }
                .getOrDefault(1)

        val volumeMode =
            runCatching {
                    Settings.System.getIntForUser(
                        cr,
                        Settings.System.QS_SHOW_VOLUME_SLIDER,
                        3,
                        UserHandle.USER_CURRENT,
                    )
                }
                .getOrDefault(3)

        val showRinger =
            runCatching {
                    Settings.System.getIntForUser(
                        cr,
                        Settings.System.QS_SHOW_RINGER_MODE,
                        1,
                        UserHandle.USER_CURRENT,
                    )
                }
                .getOrDefault(1) != 0

        val hasExplicitVolumeSetting =
            runCatching {
                    Settings.System.getStringForUser(
                        cr,
                        Settings.System.QS_SHOW_VOLUME_SLIDER,
                        UserHandle.USER_CURRENT,
                    ) != null ||
                        Settings.System.getStringForUser(
                            cr,
                            Settings.System.EOS_QS_THEME_SPEC,
                            UserHandle.USER_CURRENT,
                        ) != null ||
                        Settings.System.getStringForUser(
                            cr,
                            Settings.System.EOS_QS_PRESET,
                            UserHandle.USER_CURRENT,
                        ) != null
                }
                .getOrDefault(false)

        return QsBrightnessSettings(
            sliderAtTop = position == 0,
            showSlider = showSliderValue,
            volumeMode = volumeMode,
            showRinger = showRinger,
            hasExplicitVolumeSetting = hasExplicitVolumeSetting,
        )
    }

    var state by remember(context) { mutableStateOf(readCurrent()) }

    DisposableEffect(context) {
        val observer =
            object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    context.mainExecutor.execute { state = readCurrent() }
                }
            }

        cr.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.QS_SHOW_BRIGHTNESS_SLIDER),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.System.getUriFor(Settings.System.QS_SHOW_VOLUME_SLIDER),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.System.getUriFor(Settings.System.QS_SHOW_RINGER_MODE),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.System.getUriFor(Settings.System.EOS_QS_THEME_SPEC),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.System.getUriFor(Settings.System.EOS_QS_PRESET),
            false,
            observer,
            UserHandle.USER_ALL,
        )

        onDispose { cr.unregisterContentObserver(observer) }
    }

    return state
}

private data class QsHeaderImageConfig(
    val enabled: Boolean,
    val heightDp: Int,
    val shadow: Int,
)

private data class AppliedHeaderDrawableKey(
    val source: Drawable,
    val tick: Int,
)

private object SharedStatusBarHeaderMachine {
    @Volatile private var instance: StatusBarHeaderMachine? = null

    fun get(context: Context): StatusBarHeaderMachine {
        return instance
            ?: synchronized(this) {
                instance
                    ?: StatusBarHeaderMachine(context.applicationContext).also { instance = it }
            }
    }
}

@Composable
fun QsCustomHeaderImage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val cr = remember(context) { context.contentResolver }

    fun readConfig(): QsHeaderImageConfig {
        val enabled =
            runCatching {
                    Settings.System.getIntForUser(
                        cr,
                        Settings.System.STATUS_BAR_CUSTOM_HEADER,
                        0,
                        UserHandle.USER_CURRENT,
                    ) != 0
                }
                .getOrDefault(false)
        val heightDp =
            runCatching {
                    Settings.System.getIntForUser(
                        cr,
                        "status_bar_custom_header_height",
                        142,
                        UserHandle.USER_CURRENT,
                    )
                }
                .getOrDefault(142)
                .coerceIn(60, 320)
        val shadow =
            runCatching {
                    Settings.System.getIntForUser(
                        cr,
                        Settings.System.STATUS_BAR_CUSTOM_HEADER_SHADOW,
                        0,
                        UserHandle.USER_CURRENT,
                    )
                }
                .getOrDefault(0)
                .coerceIn(0, 255)
        return QsHeaderImageConfig(enabled = enabled, heightDp = heightDp, shadow = shadow)
    }

    var config by remember(context) { mutableStateOf(readConfig()) }
    var headerDrawable by remember { mutableStateOf<Drawable?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    DisposableEffect(context) {
        val observer =
            object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    context.mainExecutor.execute { config = readConfig() }
                }
            }
        cr.registerContentObserver(
            Settings.System.getUriFor(Settings.System.STATUS_BAR_CUSTOM_HEADER),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.System.getUriFor("status_bar_custom_header_height"),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        cr.registerContentObserver(
            Settings.System.getUriFor(Settings.System.STATUS_BAR_CUSTOM_HEADER_SHADOW),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        onDispose { cr.unregisterContentObserver(observer) }
    }

    DisposableEffect(context, config.enabled) {
        val machine = SharedStatusBarHeaderMachine.get(context)
        if (!config.enabled) {
            headerDrawable = null
            machine.updateEnablement()
            onDispose {}
        } else {
            val machineObserver =
                object : StatusBarHeaderMachine.IStatusBarHeaderMachineObserver {
                    override fun updateHeader(headerImage: Drawable?, force: Boolean) {
                        context.mainExecutor.execute {
                            headerDrawable = headerImage
                            if (force) refreshTick++
                        }
                    }

                    override fun disableHeader() {
                        context.mainExecutor.execute { headerDrawable = null }
                    }

                    override fun refreshHeader() {
                        context.mainExecutor.execute { refreshTick++ }
                    }
                }
            machine.addObserver(machineObserver)
            machine.updateEnablement()
            machine.requestRefreshIfNeeded()
            onDispose { machine.removeObserver(machineObserver) }
        }
    }

    val nightMask = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    LaunchedEffect(config.enabled, nightMask) {
        if (config.enabled) {
            SharedStatusBarHeaderMachine.get(context).updateEnablement()
        }
    }

    if (
        !config.enabled ||
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            headerDrawable == null
    ) {
        return
    }

    val drawable = headerDrawable ?: return
    val heightDp = config.heightDp
    val imageAlpha = (255 - config.shadow).coerceIn(0, 255)
    val bottomFadeDp = (heightDp * 0.555f).roundToInt()

    AndroidView(
        modifier = modifier.fillMaxWidth().height(heightDp.dp),
        factory = { ctx ->
            FadingEdgeLayout(ctx).apply {
                (parent as? ViewGroup)?.removeView(this)
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setFadeEdges(false, false, true, false)
                val imageView =
                    ImageView(ctx).apply {
                        id = com.android.systemui.res.R.id.qs_header_image_view
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams =
                            ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                    }
                addView(imageView)
            }
        },
        update = { fadingLayout ->
            val fadePx =
                TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_DIP,
                        bottomFadeDp.toFloat(),
                        fadingLayout.resources.displayMetrics,
                    )
                    .roundToInt()
            fadingLayout.setFadeSizes(0, 0, fadePx, 0)
            val imageView = fadingLayout.getChildAt(0) as? ImageView ?: return@AndroidView
            val desiredKey = AppliedHeaderDrawableKey(drawable, refreshTick)
            val appliedKey = imageView.tag as? AppliedHeaderDrawableKey
            if (appliedKey != desiredKey || imageView.drawable == null) {
                val previous = imageView.drawable
                if (previous is Animatable && previous.isRunning) {
                    previous.stop()
                }
                val cloned = drawable.constantState?.newDrawable(fadingLayout.resources) ?: drawable
                imageView.setImageDrawable(cloned)
                imageView.tag = desiredKey
                cloned.setVisible(true, true)
                if (cloned is Animatable && !cloned.isRunning) {
                    cloned.start()
                }
            }
            imageView.imageAlpha = imageAlpha
        },
        onRelease = { fadingLayout ->
            val imageView = fadingLayout.getChildAt(0) as? ImageView
            val current = imageView?.drawable
            if (current is Animatable && current.isRunning) {
                current.stop()
            }
            imageView?.tag = null
            imageView?.setImageDrawable(null)
        },
    )
}
