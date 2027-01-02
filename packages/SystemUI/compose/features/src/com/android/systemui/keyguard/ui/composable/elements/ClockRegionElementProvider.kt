/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.systemui.keyguard.ui.composable.elements

import android.content.Context
import android.database.ContentObserver
import android.os.UserHandle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.animation.scene.ElementContentScope
import com.android.systemui.Flags
import com.android.systemui.clocks.ClockStyle
import com.android.systemui.customization.clocks.R as clocksR
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.deviceentry.domain.interactor.DeviceEntryInteractor
import com.android.systemui.keyguard.ui.composable.FloatingMediaIcons
import com.android.systemui.keyguard.ui.composable.floatingGlassBackgroundColor
import com.android.systemui.keyguard.ui.viewmodel.KeyguardClockViewModel
import com.android.systemui.keyguard.ui.viewmodel.KeyguardSmartspaceViewModel
import com.android.systemui.media.MediaViewController
import com.android.systemui.plugins.keyguard.VRectF
import com.android.systemui.plugins.keyguard.ui.composable.elements.BaseLockscreenElement.ElementSource
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElement
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys.Clock
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementKeys.Smartspace
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenElementProvider
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenScope
import com.android.systemui.plugins.keyguard.ui.composable.elements.LockscreenScope.Companion.LockscreenElement
import com.android.systemui.res.R
import com.android.systemui.shade.ShadeDisplayAware
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.weather.WeatherImageView
import com.android.systemui.weather.WeatherTextView
import dagger.Lazy
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.roundToInt

@SysUISingleton
/** Provides default clock regions, if not overridden by the clock itself */
class ClockRegionElementProvider
@Inject
constructor(
    @param:ShadeDisplayAware private val context: Context,
    private val keyguardClockViewModel: KeyguardClockViewModel,
    private val keyguardSmartspaceViewModel: KeyguardSmartspaceViewModel,
    private val deviceEntryInteractor: Lazy<DeviceEntryInteractor>,
    private val activeNotificationsInteractor: ActiveNotificationsInteractor,
) : LockscreenElementProvider {
    override val elements: List<LockscreenElement> by lazy {
        listOf(SmallClockRegionElement(), LargeClockRegionElement())
    }

    private inner class SmallClockRegionElement : LockscreenElement {
        override val key = LockscreenElementKeys.Region.Clock.Small
        override val context = this@ClockRegionElementProvider.context
        override val source = ElementSource.STANDARD

        @Composable
        override fun LockscreenScope<ElementContentScope>.LockscreenElement() {
            val shouldDateWeatherBeBelowSmallClock: Boolean by
                keyguardClockViewModel.shouldDateWeatherBeBelowSmallClock
                    .collectAsStateWithLifecycle()
            val clockBounds: VRectF by
                keyguardClockViewModel.clockEventController.smallClockBounds
                    .collectAsStateWithLifecycle()
            val customClockStyle = rememberCustomLockscreenClockStyle()

            val clockXPadding = dimensionResource(clocksR.dimen.small_clock_horizontal_padding)
            val smartspaceXPadding = dimensionResource(R.dimen.smartspace_padding_horizontal)
            val clockTopPadding = dimensionResource(R.dimen.keyguard_clock_top_margin)

            val mediaViewController = MediaViewController.getOrNull()
            val floatingExpanded =
                mediaViewController?.floatingCoverExpanded?.collectAsState()?.value ?: false
            val floatingPlayerState =
                mediaViewController?.floatingPlayerState?.collectAsState()?.value
            val notifCount by
                activeNotificationsInteractor.allNotificationsCount.collectAsStateWithLifecycle(
                    initialValue = activeNotificationsInteractor.allNotificationsCountValue
                )

            // Layout B + M2 Playful Elastic spring for Editorial Split header choreography.
            val splitProgress by
                animateFloatAsState(
                    targetValue = if (floatingExpanded) 1f else 0f,
                    animationSpec = spring(dampingRatio = 0.66f, stiffness = 520f),
                    label = "editorialSplitProgress",
                )
            // Critically damped Effects/layout springs so opacity and padding can never overshoot negative.
            val pillAlpha by
                animateFloatAsState(
                    targetValue = if (floatingExpanded) 1f else 0f,
                    animationSpec = spring(dampingRatio = 1.0f, stiffness = 1600f),
                    label = "editorialGlassPillAlpha",
                )
            val pillPadH by
                animateDpAsState(
                    targetValue = if (floatingExpanded) 14.dp else 0.dp,
                    animationSpec = spring(dampingRatio = 1.0f, stiffness = 500f),
                    label = "editorialGlassPillPadH",
                )
            val pillPadV by
                animateDpAsState(
                    targetValue = if (floatingExpanded) 8.dp else 0.dp,
                    animationSpec = spring(dampingRatio = 1.0f, stiffness = 500f),
                    label = "editorialGlassPillPadV",
                )
            val glassTint =
                remember(floatingPlayerState?.accentColor) {
                    floatingGlassBackgroundColor(floatingPlayerState?.accentColor)
                }
            val hasSmartspaceDwa = keyguardSmartspaceViewModel.isSmartspaceEnabled

            Column(modifier = Modifier.fillMaxWidth()) {
                ExpressiveAodStyleRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = smartspaceXPadding)
                )

                if (customClockStyle != 0) {
                    ExpressiveCustomClockView(
                        customClockStyle = customClockStyle,
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(top = clockTopPadding)
                                .graphicsLayer {
                                    val p = splitProgress
                                    scaleX = 1f - 0.04f * p
                                    scaleY = 1f - 0.04f * p
                                    translationY = -4.dp.toPx() * p
                                },
                    )
                    if (hasSmartspaceDwa || (floatingExpanded && notifCount > 0)) {
                        Row(
                            horizontalArrangement =
                                if (floatingExpanded) Arrangement.End else Arrangement.Start,
                            modifier =
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = smartspaceXPadding),
                        ) {
                            EditorialGlassPillContainer(
                                pillAlpha = pillAlpha,
                                pillPadH = pillPadH,
                                pillPadV = pillPadV,
                                glassTint = glassTint,
                                floatingExpanded = floatingExpanded,
                                notifCount = notifCount,
                                hasPrimaryContent = hasSmartspaceDwa,
                            ) {
                                if (hasSmartspaceDwa) {
                                    LockscreenElement(Smartspace.DWA.SmallClock.Row)
                                }
                            }
                        }
                    }
                } else {
                    EditorialSplitHeaderLayout(
                        splitProgress = splitProgress,
                        modifier =
                            Modifier.fillMaxWidth()
                                .padding(top = clockTopPadding)
                                .padding(end = if (floatingExpanded) 4.dp else 0.dp),
                        clock = {
                            with(LocalDensity.current) {
                                LockscreenElement(
                                    Clock.Small,
                                    Modifier.padding(horizontal = clockXPadding)
                                        .widthIn(min = clockBounds.width.toDp())
                                        .heightIn(
                                            min = clockBounds.height.toDp(),
                                            max =
                                                dimensionResource(clocksR.dimen.small_clock_height),
                                        )
                                        .graphicsLayer {
                                            val p = splitProgress
                                            scaleX = 1f - 0.04f * p
                                            scaleY = 1f - 0.04f * p
                                            translationY = -4.dp.toPx() * p
                                        },
                                )
                            }
                        },
                        pill = {
                            if (!shouldDateWeatherBeBelowSmallClock && hasSmartspaceDwa) {
                                EditorialGlassPillContainer(
                                    pillAlpha = pillAlpha,
                                    pillPadH = pillPadH,
                                    pillPadV = pillPadV,
                                    glassTint = glassTint,
                                    floatingExpanded = floatingExpanded,
                                    notifCount = notifCount,
                                    hasPrimaryContent = true,
                                    modifier =
                                        Modifier.padding(
                                            horizontal =
                                                if (floatingExpanded) 0.dp else smartspaceXPadding
                                        ),
                                ) {
                                    LockscreenElement(Smartspace.DWA.SmallClock.Column)
                                }
                            } else if (floatingExpanded && notifCount > 0) {
                                EditorialGlassPillContainer(
                                    pillAlpha = pillAlpha,
                                    pillPadH = pillPadH,
                                    pillPadV = pillPadV,
                                    glassTint = glassTint,
                                    floatingExpanded = true,
                                    notifCount = notifCount,
                                    hasPrimaryContent = false,
                                ) {}
                            }
                        },
                    )

                    if (shouldDateWeatherBeBelowSmallClock && hasSmartspaceDwa) {
                        Row(
                            horizontalArrangement =
                                if (floatingExpanded) Arrangement.End else Arrangement.Start,
                            modifier =
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = smartspaceXPadding),
                        ) {
                            EditorialGlassPillContainer(
                                pillAlpha = pillAlpha,
                                pillPadH = pillPadH,
                                pillPadV = pillPadV,
                                glassTint = glassTint,
                                floatingExpanded = floatingExpanded,
                                notifCount = 0,
                                hasPrimaryContent = true,
                            ) {
                                LockscreenElement(Smartspace.DWA.SmallClock.Row)
                            }
                        }
                    }
                }
                if (keyguardSmartspaceViewModel.isSmartspaceEnabled) {
                    LockscreenElement(Smartspace.Cards)
                } else if (Flags.flexiglassAospSliceView()) {
                    LockscreenElement(Smartspace.SliceView)
                }

                if (!floatingExpanded) {
                    ExpressiveLockscreenExtras(
                        horizontalPaddingModifier =
                            Modifier.padding(horizontal = smartspaceXPadding)
                    )
                }
            }
        }
    }

    private inner class LargeClockRegionElement : LockscreenElement {
        override val key = LockscreenElementKeys.Region.Clock.Large
        override val context = this@ClockRegionElementProvider.context
        override val source = ElementSource.STANDARD

        @Composable
        override fun LockscreenScope<ElementContentScope>.LockscreenElement() {
            val shouldDateWeatherBeBelowLargeClock: Boolean by
                keyguardClockViewModel.shouldDateWeatherBeBelowLargeClock
                    .collectAsStateWithLifecycle()
            val clockBounds: VRectF by
                keyguardClockViewModel.clockEventController.largeClockBounds
                    .collectAsStateWithLifecycle()
            val customClockStyle = rememberCustomLockscreenClockStyle()
            val smartspaceXPadding = dimensionResource(R.dimen.smartspace_padding_horizontal)

            Column(
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.Top,
                modifier =
                    Modifier.fillMaxSize()
                        .padding(top = dimensionResource(R.dimen.keyguard_clock_top_margin)),
            ) {
                ExpressiveAodStyleRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = smartspaceXPadding)
                )

                if (customClockStyle != 0) {
                    ExpressiveCustomClockView(
                        customClockStyle = customClockStyle,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!shouldDateWeatherBeBelowLargeClock) {
                        LockscreenElement(Smartspace.DWA.LargeClock.Above)
                    }
                    if (keyguardSmartspaceViewModel.isSmartspaceEnabled) {
                        LockscreenElement(Smartspace.Cards)
                    } else if (Flags.flexiglassAospSliceView()) {
                        LockscreenElement(Smartspace.SliceView)
                    }
                    if (shouldDateWeatherBeBelowLargeClock) {
                        LockscreenElement(Smartspace.DWA.LargeClock.Below)
                    }
                    ExpressiveLockscreenExtras(
                        horizontalPaddingModifier =
                            Modifier.padding(horizontal = smartspaceXPadding)
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.Start,
                        verticalArrangement = Arrangement.Top,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (!shouldDateWeatherBeBelowLargeClock) {
                            LockscreenElement(Smartspace.DWA.LargeClock.Above)
                        }

                        if (keyguardSmartspaceViewModel.isSmartspaceEnabled) {
                            LockscreenElement(
                                Smartspace.Cards,
                                // Always reserve space for smartspace cards, even if they're not
                                // visible. This keeps the clock position stable when smartspace
                                // enters/exits.
                                Modifier.heightIn(
                                    min =
                                        dimensionResource(clocksR.dimen.enhanced_smartspace_height)
                                ),
                            )
                        } else if (Flags.flexiglassAospSliceView()) {
                            LockscreenElement(Smartspace.SliceView)
                        }

                        ExpressiveLockscreenExtras(
                            horizontalPaddingModifier =
                                Modifier.padding(horizontal = smartspaceXPadding)
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    ) {
                        with(LocalDensity.current) {
                            LockscreenElement(
                                Clock.Large,
                                Modifier.widthIn(min = clockBounds.width.toDp())
                                    .heightIn(min = clockBounds.height.toDp())
                                    .pointerInput(deviceEntryInteractor) {
                                        awaitEachGesture {
                                            val down =
                                                awaitFirstDown(pass = PointerEventPass.Initial)
                                            if (down.type == PointerType.Mouse) {
                                                val up =
                                                    waitForUpOrCancellation(
                                                        pass = PointerEventPass.Initial
                                                    )
                                                if (
                                                    up != null &&
                                                        (up.position - down.position)
                                                            .getDistance() <
                                                            viewConfiguration.touchSlop
                                                ) {
                                                    up.consume()
                                                    deviceEntryInteractor
                                                        .get()
                                                        .attemptDeviceEntry("Clock clicked")
                                                }
                                            }
                                        }
                                    },
                            )
                        }
                        if (shouldDateWeatherBeBelowLargeClock) {
                            LockscreenElement(Smartspace.DWA.LargeClock.Below)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorialSplitHeaderLayout(
    splitProgress: Float,
    clock: @Composable () -> Unit,
    pill: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        content = {
            clock()
            pill()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val clockMeasurable = measurables[0]
        val pillMeasurable = measurables.getOrNull(1)
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val clockPlaceable = clockMeasurable.measure(loose)
        val pillMaxWidth = (constraints.maxWidth - clockPlaceable.width).coerceAtLeast(0)
        val pillPlaceable =
            pillMeasurable?.measure(loose.copy(maxWidth = pillMaxWidth))
        val rowHeight = max(clockPlaceable.height, pillPlaceable?.height ?: 0)
        val restingPillX = clockPlaceable.width
        val splitPillX =
            (constraints.maxWidth - (pillPlaceable?.width ?: 0)).coerceAtLeast(restingPillX)
        // Smoothly interpolate the Date/Weather glass pill from its resting left-adjacent position
        // to the top-right edge along the M2 elastic spring while clamping inside viewport bounds.
        val rawPillX =
            (restingPillX + (splitPillX - restingPillX) * splitProgress).roundToInt()
        val maxPillX = (constraints.maxWidth - (pillPlaceable?.width ?: 0)).coerceAtLeast(0)
        val pillX = rawPillX.coerceIn(restingPillX.coerceAtMost(maxPillX), maxPillX)

        layout(constraints.maxWidth, rowHeight) {
            clockPlaceable.placeRelative(0, (rowHeight - clockPlaceable.height) / 2)
            pillPlaceable?.placeRelative(pillX, (rowHeight - pillPlaceable.height) / 2)
        }
    }
}

@Composable
private fun EditorialGlassPillContainer(
    pillAlpha: Float,
    pillPadH: androidx.compose.ui.unit.Dp,
    pillPadV: androidx.compose.ui.unit.Dp,
    glassTint: Color,
    floatingExpanded: Boolean,
    notifCount: Int,
    hasPrimaryContent: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val safeAlpha = pillAlpha.coerceIn(0f, 1f)
    // Scale corner radius with pillAlpha and skip clipping completely when collapsed so the
    // left edge of date/weather glyphs (e.g. "Thu, Dec 31") is never clipped at 0dp padding.
    val animatedShape = RoundedCornerShape((20f * safeAlpha).dp)
    val pillModifier =
        if (safeAlpha > 0.01f) {
            modifier
                .clip(animatedShape)
                .background(glassTint.copy(alpha = glassTint.alpha * safeAlpha))
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.16f * safeAlpha),
                    shape = animatedShape,
                )
        } else {
            modifier
        }
    Column(
        horizontalAlignment = if (floatingExpanded) Alignment.End else Alignment.Start,
        modifier =
            pillModifier.padding(
                horizontal = pillPadH.coerceAtLeast(0.dp),
                vertical = pillPadV.coerceAtLeast(0.dp),
            ),
    ) {
        content()
        AnimatedVisibility(
            visible = floatingExpanded && notifCount > 0,
            enter =
                fadeIn(animationSpec = spring(dampingRatio = 1.0f, stiffness = 1600f)) +
                    expandVertically(
                        animationSpec = spring(dampingRatio = 1.0f, stiffness = 500f)
                    ),
            exit =
                fadeOut(animationSpec = spring(dampingRatio = 1.0f, stiffness = 1600f)) +
                    shrinkVertically(
                        animationSpec = spring(dampingRatio = 1.0f, stiffness = 520f)
                    ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = if (hasPrimaryContent) 4.dp else 0.dp),
            ) {
                Icon(
                    imageVector = FloatingMediaIcons.NotificationBadge,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.82f),
                    modifier = Modifier.size(12.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text =
                        if (notifCount == 1) "1 notification" else "$notifCount notifications",
                    color = Color.White.copy(alpha = 0.86f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun rememberCustomLockscreenClockStyle(): Int {
    val context = LocalContext.current
    val cr = remember(context) { context.contentResolver }
    fun readStyle(): Int =
        runCatching {
                Settings.Secure.getIntForUser(
                    cr,
                    Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_STYLE,
                    0,
                    UserHandle.USER_CURRENT,
                )
            }
            .getOrDefault(0)

    var style by remember(context) { mutableStateOf(readStyle()) }
    DisposableEffect(context) {
        val observer =
            object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    context.mainExecutor.execute { style = readStyle() }
                }
            }
        cr.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_STYLE),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        onDispose { cr.unregisterContentObserver(observer) }
    }
    return style
}

private fun <T : View> T.detachedFromParent(): T = apply {
    (parent as? ViewGroup)?.removeView(this)
}

@Composable
private fun ExpressiveAodStyleRow(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            LayoutInflater.from(ctx)
                .inflate(R.layout.keyguard_aod_style, null, false)
                .detachedFromParent()
                .apply {
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                }
        },
    )
}

@Composable
private fun ExpressiveCustomClockView(customClockStyle: Int, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.keyguard_clock_style, null, false)
                    as ClockStyle)
                .detachedFromParent()
                .apply {
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    visibility = View.VISIBLE
                }
        },
        update = { clockView ->
            if (customClockStyle != 0) {
                clockView.onTimeChanged()
                clockView.requestLayout()
            }
        },
    )
}

@Composable
private fun ExpressiveLockscreenExtras(horizontalPaddingModifier: Modifier = Modifier) {
    // 1. Standalone Lockscreen Weather row (auto-hides to GONE when disabled or when custom clock
    //    renders its own embedded weather)
    AndroidView(
        modifier = Modifier.fillMaxWidth().then(horizontalPaddingModifier),
        factory = { ctx ->
            LinearLayout(ctx).detachedFromParent().apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams =
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                val icon =
                    WeatherImageView(ctx, isCustomClock = false).apply {
                        layoutParams =
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                        visibility = View.GONE
                    }
                val gapPx =
                    TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_DIP,
                            10f,
                            ctx.resources.displayMetrics,
                        )
                        .roundToInt()
                val text =
                    WeatherTextView(ctx, isCustomClock = false).apply {
                        layoutParams =
                            LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                )
                                .apply { marginStart = gapPx }
                        setTextColor(ctx.getColor(android.R.color.white))
                        textSize = 16f
                        visibility = View.GONE
                    }
                addView(icon)
                addView(text)
            }
        },
    )

    // 2. Lockscreen Info Widgets (circular progress gauges)
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { ctx ->
            LayoutInflater.from(ctx)
                .inflate(R.layout.keyguard_info_widgets, null, false)
                .detachedFromParent()
                .apply {
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                }
        },
    )

    // 3. Lockscreen Quick Action Widgets
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { ctx ->
            LayoutInflater.from(ctx)
                .inflate(R.layout.keyguard_clock_widgets, null, false)
                .detachedFromParent()
                .apply {
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                }
        },
    )
}
