/*
 * Copyright (C) 2024 The Android Open Source Project
 * SPDX-FileCopyrightText: ExpressiveOS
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

package com.android.systemui.qs.panels.ui.compose

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.android.compose.modifiers.sliderPercentage
import com.android.compose.modifiers.thenIf
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.systemui.brightness.ui.compose.BrightnessSliderDimensions
import com.android.systemui.common.shared.colors.SystemUISliderColors
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.expressiveGlass
import com.android.systemui.gradient.GradientColors
import com.android.systemui.gradient.diagonal
import com.android.systemui.gradient.horizontal
import com.android.systemui.gradient.toPath
import com.android.systemui.haptics.slider.SeekableSliderTrackerConfig
import com.android.systemui.haptics.slider.SliderHapticFeedbackConfig
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.res.R
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Serialized background worker and handler for QS volume AudioService binder operations. */
object EosQsAudioDispatch {
    private const val NO_PENDING_VALUE = Int.MIN_VALUE

    private val thread: HandlerThread by lazy {
        HandlerThread("EosQsAudioDispatch", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    }

    val bgHandler: Handler by lazy { Handler(thread.looper) }

    val ioExecutor: Executor by lazy { Executor { runnable -> bgHandler.post(runnable) } }

    private val mainHandler = Handler(Looper.getMainLooper())

    val mainExecutor: Executor = Executor { runnable ->
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
        } else {
            mainHandler.post(runnable)
        }
    }

    internal class CoalescedVolumeWriter(
        private val ioExecutor: Executor,
        private val audioManager: AudioManager?,
        private val streamType: Int,
    ) {
        private val pendingVolume = AtomicInteger(NO_PENDING_VALUE)
        private val scheduled = AtomicBoolean(false)

        fun enqueue(volume: Int) {
            pendingVolume.set(volume)
            if (scheduled.compareAndSet(false, true)) {
                ioExecutor.execute {
                    scheduled.set(false)
                    val target = pendingVolume.getAndSet(NO_PENDING_VALUE)
                    if (target != NO_PENDING_VALUE) {
                        runCatching { audioManager?.setStreamVolume(streamType, target, 0) }
                    }
                }
            }
        }
    }
}

/**
 * Interactive Quick Settings horizontal media volume slider paired with an optional ringer mode
 * quick-tap button. Dispatches all [AudioManager] binder writes off the UI thread and coalesces
 * rapid drag steps to preserve 120Hz shade smoothness.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EosQsVolumeSliderBar(
    modifier: Modifier = Modifier,
    audioManager: AudioManager? = null,
    ioExecutor: Executor = EosQsAudioDispatch.ioExecutor,
    mainExecutor: Executor = EosQsAudioDispatch.mainExecutor,
    bgHandler: Handler = EosQsAudioDispatch.bgHandler,
    hapticsEnabled: Boolean = true,
    showRingerOverride: Boolean? = null,
    trackCornerDp: Dp = 20.dp,
    glassSpec: ExpressiveGlassSpec? = null,
    outlineBorderColor: Color? = null,
    dimensions: BrightnessSliderDimensions = BrightnessSliderDimensions.Default,
    hapticsViewModelFactory: SliderHapticsViewModel.Factory? = null,
    gradientColors: GradientColors? = null,
    sliderTestTag: String = "",
    ringerButtonTestTag: String = "",
) {
    val context = LocalContext.current
    val view = LocalView.current
    val streamType = AudioManager.STREAM_MUSIC
    val resolvedAudioManager = remember(context, audioManager) {
        audioManager ?: context.getSystemService(AudioManager::class.java)
    }

    var minVolume by remember(resolvedAudioManager) { mutableIntStateOf(0) }
    var maxVolume by remember(resolvedAudioManager) { mutableIntStateOf(15) }
    var systemVolume by remember(resolvedAudioManager) { mutableIntStateOf(6) }
    var value by remember(resolvedAudioManager) { mutableIntStateOf(systemVolume) }
    var ringerMode by remember(resolvedAudioManager) {
        mutableIntStateOf(AudioManager.RINGER_MODE_NORMAL)
    }
    var initialized by remember(resolvedAudioManager) { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }

    val safeMax = if (maxVolume > minVolume) maxVolume else minVolume + 1
    val currentMinVolume by rememberUpdatedState(minVolume)
    val currentSafeMax by rememberUpdatedState(safeMax)
    val floatValueRange = minVolume.toFloat()..safeMax.toFloat()

    val writer = remember(ioExecutor, resolvedAudioManager) {
        EosQsAudioDispatch.CoalescedVolumeWriter(ioExecutor, resolvedAudioManager, streamType)
    }

    LaunchedEffect(resolvedAudioManager, ioExecutor) {
        val am = resolvedAudioManager ?: run {
            initialized = true
            return@LaunchedEffect
        }
        ioExecutor.execute {
            val minV = runCatching { am.getStreamMinVolume(streamType) }.getOrDefault(0)
            val maxV = runCatching { am.getStreamMaxVolume(streamType) }.getOrDefault(15)
            val curV = runCatching { am.getStreamVolume(streamType) }.getOrDefault(minV)
            val ringer = runCatching { am.ringerModeInternal }
                .getOrDefault(AudioManager.RINGER_MODE_NORMAL)
            mainExecutor.execute {
                val safeMaxV = if (maxV > minV) maxV else minV + 1
                minVolume = minV
                maxVolume = safeMaxV
                val clampedCur = curV.coerceIn(minV, safeMaxV)
                systemVolume = clampedCur
                if (!dragging) {
                    value = clampedCur
                }
                ringerMode = ringer
                initialized = true
            }
        }
    }

    LaunchedEffect(systemVolume) {
        if (!dragging) {
            value = systemVolume.coerceIn(minVolume, safeMax)
        }
    }

    DisposableEffect(context, resolvedAudioManager, bgHandler, ioExecutor, mainExecutor) {
        val disposed = AtomicBoolean(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (disposed.get() || intent == null) return
                when (intent.action) {
                    AudioManager.VOLUME_CHANGED_ACTION -> {
                        val type = intent.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, -1)
                        if (type == streamType) {
                            val newVol = intent.getIntExtra(
                                AudioManager.EXTRA_VOLUME_STREAM_VALUE,
                                systemVolume,
                            )
                            mainExecutor.execute {
                                if (!disposed.get()) {
                                    systemVolume = newVol.coerceIn(
                                        currentMinVolume,
                                        currentSafeMax,
                                    )
                                }
                            }
                        }
                    }
                    AudioManager.RINGER_MODE_CHANGED_ACTION,
                    AudioManager.INTERNAL_RINGER_MODE_CHANGED_ACTION -> {
                        val am = resolvedAudioManager
                        val extraMode = intent.getIntExtra(
                            AudioManager.EXTRA_RINGER_MODE,
                            Int.MIN_VALUE,
                        )
                        if (am != null) {
                            ioExecutor.execute {
                                if (disposed.get()) return@execute
                                val polled = runCatching { am.ringerModeInternal }.getOrNull()
                                    ?: extraMode.takeIf { it != Int.MIN_VALUE }
                                    ?: AudioManager.RINGER_MODE_NORMAL
                                mainExecutor.execute {
                                    if (!disposed.get()) ringerMode = polled
                                }
                            }
                        } else if (extraMode != Int.MIN_VALUE) {
                            mainExecutor.execute {
                                if (!disposed.get()) ringerMode = extraMode
                            }
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(AudioManager.VOLUME_CHANGED_ACTION)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(AudioManager.INTERNAL_RINGER_MODE_CHANGED_ACTION)
        }
        context.registerReceiver(receiver, filter, null, bgHandler, Context.RECEIVER_NOT_EXPORTED)
        onDispose {
            disposed.set(true)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()
    val animatedValue by animateFloatAsState(
        targetValue = value.toFloat(),
        animationSpec = if (initialized && animatorsEnabled) spring() else snap(),
        label = "EosQsVolumeSliderAnimatedValue",
    )

    val hasRichPrimitives = remember(context) {
        runCatching {
            val vibrator = context.getSystemService(Vibrator::class.java)
            vibrator != null && vibrator.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                VibrationEffect.Composition.PRIMITIVE_TICK,
            )
        }.getOrDefault(false)
    }

    val interactionSource = remember { MutableInteractionSource() }
    val hapticsViewModel: SliderHapticsViewModel? =
        if (hapticsEnabled && hapticsViewModelFactory != null) {
            rememberViewModel(traceName = "EosQsVolumeSliderHaptics") {
                hapticsViewModelFactory.create(
                    interactionSource,
                    floatValueRange,
                    Orientation.Horizontal,
                    SliderHapticFeedbackConfig(
                        lowerBookendScale = 0.25f,
                        upperBookendScale = 1.0f,
                        maxVelocityToScale = 1f,
                    ),
                    SeekableSliderTrackerConfig(
                        lowerBookendThreshold = 0.01f,
                        upperBookendThreshold = 0.99f,
                    ),
                )
            }
        } else {
            null
        }

    val baseColors = SystemUISliderColors.Defaults
    val colors = if (gradientColors != null) {
        baseColors.copy(activeTrackColor = Color.Transparent)
    } else {
        baseColors
    }
    val thumbColors = if (gradientColors != null) {
        colors.copy(thumbColor = gradientColors.startColor)
    } else {
        colors
    }

    val iconRes = if (value <= minVolume) {
        R.drawable.ic_volume_media_mute
    } else {
        R.drawable.ic_volume_media
    }
    val painter = painterResource(iconRes)
    val currentPainter by rememberUpdatedState(painter)
    val iconSize = dimensions.iconSize
    val iconPadding = 6.dp
    val thumbGap = 6.dp
    val trackIcon: DrawScope.(Offset, Color, Float) -> Unit = remember(iconSize) {
        { offset, color, alpha ->
            val rtl = layoutDirection == LayoutDirection.Rtl
            scale(if (rtl) -1f else 1f, 1f) {
                translate(offset.x - iconPadding.toPx() - iconSize.toSize().width, offset.y) {
                    with(currentPainter) {
                        draw(
                            iconSize.toSize(),
                            colorFilter = ColorFilter.tint(color),
                            alpha = alpha,
                        )
                    }
                }
            }
        }
    }

    val sliderDesc = stringResource(R.string.eos_qs_volume_slider_desc)
    val mutedLabel = stringResource(R.string.eos_qs_volume_muted_desc)
    val span = (safeMax - minVolume).coerceAtLeast(1)
    val percent = ((value - minVolume) * 100f / span).roundToInt().coerceIn(0, 100)
    val sliderStateDesc = if (value <= minVolume) mutedLabel else "$percent%"

    val showRinger = showRingerOverride ?: true
    val effectiveGlass = glassSpec?.takeIf { it.isSurfaceActive(GlassSurface.QS_TILES) }
    val isLightTheme = !isSystemInDarkTheme()
    val trackShape = remember(trackCornerDp) { RoundedCornerShape(trackCornerDp) }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Slider(
            value = animatedValue,
            valueRange = floatValueRange,
            steps = 0,
            enabled = true,
            colors = colors,
            onValueChange = { rawVal ->
                dragging = true
                hapticsViewModel?.onValueChange(rawVal)
                val nextVal = rawVal.roundToInt().coerceIn(minVolume, safeMax)
                if (nextVal != value) {
                    if (hapticsEnabled && !hasRichPrimitives) {
                        val haptic = if (nextVal <= minVolume || nextVal >= safeMax) {
                            HapticFeedbackConstants.CLOCK_TICK
                        } else {
                            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                        }
                        view.performHapticFeedback(haptic)
                    }
                    value = nextVal
                    writer.enqueue(nextVal)
                }
            },
            onValueChangeFinished = {
                hapticsViewModel?.onValueChangeEnded()
                writer.enqueue(value)
                dragging = false
            },
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .thenIf(sliderTestTag.isNotEmpty()) { Modifier.testTag(sliderTestTag) }
                .sysuiResTag("volume_slider")
                .semantics(mergeDescendants = true) {
                    contentDescription = sliderDesc
                    stateDescription = sliderStateDesc
                }
                .sliderPercentage {
                    (value - minVolume).toFloat() / span.toFloat()
                },
            interactionSource = interactionSource,
            thumb = {
                SliderDefaults.Thumb(
                    interactionSource = interactionSource,
                    enabled = true,
                    thumbSize = DpSize(dimensions.thumbWidth, dimensions.thumbHeight),
                    colors = thumbColors,
                )
            },
            track = { sliderState ->
                var showIconActive by remember { mutableStateOf(true) }
                val iconActiveAlpha = remember { Animatable(1f, Float.VectorConverter) }
                val iconInactiveAlpha = remember { Animatable(0f, Float.VectorConverter) }

                LaunchedEffect(iconActiveAlpha, iconInactiveAlpha, showIconActive) {
                    if (showIconActive) {
                        launch { animateIconAlpha(iconActiveAlpha, 1f, 100, 33, animatorsEnabled) }
                        launch {
                            animateIconAlpha(iconInactiveAlpha, 0f, 50, 0, animatorsEnabled)
                        }
                    } else {
                        launch { animateIconAlpha(iconActiveAlpha, 0f, 50, 0, animatorsEnabled) }
                        launch {
                            animateIconAlpha(iconInactiveAlpha, 1f, 100, 33, animatorsEnabled)
                        }
                    }
                }

                val trackGlassMod = if (effectiveGlass != null) {
                    Modifier.expressiveGlass(
                        surface = GlassSurface.QS_TILES,
                        shape = trackShape,
                        isLightTheme = isLightTheme,
                        specOverride = effectiveGlass,
                    )
                } else {
                    Modifier
                }

                SliderDefaults.Track(
                    sliderState = sliderState,
                    modifier = Modifier
                        .height(dimensions.trackHeight)
                        .then(trackGlassMod)
                        .thenIf(outlineBorderColor != null) {
                            Modifier.border(1.5.dp, outlineBorderColor!!, trackShape)
                        }
                        .drawWithCache {
                            val trackPath = trackShape
                                .createOutline(size, layoutDirection, this)
                                .toPath()
                            val isRtl = layoutDirection == LayoutDirection.Rtl
                            val gradientBrush: Brush? = gradientColors?.horizontal(reversed = isRtl)
                            onDrawWithContent {
                                drawContent()
                                if (gradientBrush != null) {
                                    val gapPx = thumbGap.toPx()
                                    val activeWidth = (
                                        size.width * sliderState.coercedValueAsFraction - gapPx
                                    ).coerceIn(0f, size.width)
                                    if (activeWidth > 0f) {
                                        clipPath(trackPath) {
                                            drawRect(
                                                brush = gradientBrush,
                                                topLeft = if (isRtl) {
                                                    Offset(size.width - activeWidth, 0f)
                                                } else {
                                                    Offset.Zero
                                                },
                                                size = Size(activeWidth, size.height),
                                            )
                                        }
                                    }
                                }
                                val yOffset = size.height / 2 - iconSize.toSize().height / 2
                                val gap = thumbGap.toPx()
                                val frac = sliderState.coercedValueAsFraction
                                val activeEnd = size.width * frac - gap
                                val inactiveStart = activeEnd + gap * 2f
                                val inactiveWidth = size.width - inactiveStart
                                val iconW = iconSize.toSize().width
                                if (iconW < inactiveWidth - iconPadding.toPx() * 2f) {
                                    showIconActive = false
                                    trackIcon(
                                        Offset(size.width, yOffset),
                                        colors.inactiveTickColor,
                                        iconInactiveAlpha.value,
                                    )
                                } else if (iconW < activeEnd - iconPadding.toPx() * 2f) {
                                    showIconActive = true
                                    trackIcon(
                                        Offset(activeEnd, yOffset),
                                        colors.activeTickColor,
                                        iconActiveAlpha.value,
                                    )
                                }
                            }
                        },
                    trackCornerSize = trackCornerDp,
                    trackInsideCornerSize = 4.dp,
                    drawStopIndicator = null,
                    thumbTrackGapSize = thumbGap,
                    colors = colors,
                )
            },
        )

        if (showRinger) {
            Spacer(modifier = Modifier.width(dimensionResource(R.dimen.qs_tile_margin_horizontal)))
            EosQsRingerButton(
                audioManager = resolvedAudioManager,
                ioExecutor = ioExecutor,
                mainExecutor = mainExecutor,
                ringerMode = ringerMode,
                onRingerModeUpdated = { ringerMode = it },
                hapticsEnabled = hapticsEnabled,
                gradientColors = gradientColors,
                buttonSize = dimensions.thumbHeight.coerceAtLeast(48.dp),
                trackCornerDp = trackCornerDp,
                glassSpec = effectiveGlass,
                outlineBorderColor = outlineBorderColor,
                testTag = ringerButtonTestTag,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EosQsRingerButton(
    audioManager: AudioManager?,
    ioExecutor: Executor,
    mainExecutor: Executor,
    ringerMode: Int,
    onRingerModeUpdated: (Int) -> Unit,
    hapticsEnabled: Boolean,
    gradientColors: GradientColors?,
    buttonSize: Dp,
    trackCornerDp: Dp,
    glassSpec: ExpressiveGlassSpec?,
    outlineBorderColor: Color?,
    testTag: String,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val hasVibrator = remember(context) {
        runCatching { context.getSystemService(Vibrator::class.java)?.hasVibrator() }
            .getOrNull() == true
    }

    val isOn = ringerMode != AudioManager.RINGER_MODE_SILENT
    val ringerBrush: Brush? = if (isOn) gradientColors?.diagonal() else null
    val motionScheme = MaterialTheme.motionScheme
    val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()

    val backgroundColor by animateColorAsState(
        targetValue = if (isOn) {
            MaterialTheme.colorScheme.primary
        } else {
            LocalAndroidColorScheme.current.surfaceEffect1
        },
        animationSpec = if (animatorsEnabled) motionScheme.defaultEffectsSpec() else snap(),
        label = "EosQsRingerBg",
    )
    val iconTint by animateColorAsState(
        targetValue = if (isOn) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = if (animatorsEnabled) motionScheme.defaultEffectsSpec() else snap(),
        label = "EosQsRingerTint",
    )
    val animatedCornerState = animateDpAsState(
        targetValue = if (isOn) trackCornerDp else buttonSize / 2f,
        animationSpec = if (animatorsEnabled) motionScheme.defaultSpatialSpec() else snap(),
        label = "EosQsRingerCorner",
    )
    val ringerShape = remember(animatedCornerState) {
        RoundedCornerShape(
            object : CornerSize {
                override fun toPx(shapeSize: Size, density: Density): Float =
                    with(density) { animatedCornerState.value.toPx() }
            }
        )
    }

    val painterRes = when (ringerMode) {
        AudioManager.RINGER_MODE_VIBRATE -> R.drawable.ic_volume_ringer_vibrate
        AudioManager.RINGER_MODE_SILENT -> R.drawable.ic_speaker_mute
        else -> R.drawable.ic_speaker_on
    }
    val modeDesc = when (ringerMode) {
        AudioManager.RINGER_MODE_VIBRATE -> stringResource(R.string.accessibility_ringer_vibrate)
        AudioManager.RINGER_MODE_SILENT -> stringResource(R.string.accessibility_ringer_silent)
        else -> stringResource(R.string.stream_ring)
    }
    val ringToggleLabel = stringResource(R.string.stream_ring)
    val isLightTheme = !isSystemInDarkTheme()
    val ringerGlassMod = if (glassSpec != null) {
        Modifier.expressiveGlass(
            surface = GlassSurface.QS_TILES,
            shape = ringerShape,
            isLightTheme = isLightTheme,
            specOverride = glassSpec,
        )
    } else {
        Modifier
    }

    IconButton(
        onClick = {
            if (hapticsEnabled) {
                val haptic = if (isOn) {
                    HapticFeedbackConstants.TOGGLE_ON
                } else {
                    HapticFeedbackConstants.TOGGLE_OFF
                }
                view.performHapticFeedback(haptic)
            }
            val next = nextRingerMode(ringerMode, hasVibrator)
            onRingerModeUpdated(next)
            ioExecutor.execute {
                runCatching { audioManager?.ringerModeInternal = next }
                val actual = runCatching { audioManager?.ringerModeInternal }.getOrNull()
                if (actual != null && actual != next) {
                    mainExecutor.execute { onRingerModeUpdated(actual) }
                }
            }
        },
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .size(buttonSize)
            .thenIf(testTag.isNotEmpty()) { Modifier.testTag(testTag) }
            .clip(ringerShape)
            .background(backgroundColor)
            .thenIf(ringerBrush != null) { Modifier.background(ringerBrush!!) }
            .then(ringerGlassMod)
            .thenIf(outlineBorderColor != null) {
                Modifier.border(1.5.dp, outlineBorderColor!!, ringerShape)
            }
            .semantics {
                role = Role.Button
                contentDescription = ringToggleLabel
                stateDescription = modeDesc
            },
    ) {
        Icon(
            painter = painterResource(painterRes),
            contentDescription = null,
            tint = iconTint,
        )
    }
}

private suspend fun animateIconAlpha(
    anim: Animatable<Float, AnimationVector1D>,
    target: Float,
    durationMs: Int,
    delayMs: Int,
    animatorsEnabled: Boolean,
) {
    if (animatorsEnabled) {
        anim.animateTo(target, tween(durationMillis = durationMs, delayMillis = delayMs))
    } else {
        anim.snapTo(target)
    }
}

private fun nextRingerMode(current: Int, hasVibrator: Boolean): Int =
    if (hasVibrator) {
        when (current) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
            AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_NORMAL
        }
    } else {
        when (current) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_NORMAL
        }
    }
