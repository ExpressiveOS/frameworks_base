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

package com.android.systemui.keyguard.ui.composable

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.systemui.media.MediaViewController
import java.util.Locale
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Floating 1:1 album artwork and translucent glass media player controls displayed in the safe
 * zone between the lockscreen clock and the UDFPS / lock icon when floating cover mode is active.
 *
 * Keeps UDFPS and bottom shortcuts unobstructed and interactive. Tapping the album artwork card
 * collapses back to the normal lockscreen wallpaper.
 */
@Composable
fun LockscreenFloatingMediaCoverOverlay(
    visible: Boolean,
    artwork: Bitmap?,
    playerState: MediaViewController.FloatingPlayerState?,
    topInsetPx: Int,
    bottomInsetPx: Int,
    onDismiss: () -> Unit,
    onPlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeBitmap =
        remember(artwork) { artwork?.takeUnless { it.isRecycled }?.asImageBitmap() }
    val shouldShow = visible && safeBitmap != null
    var lastBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var lastPlayerState by remember { mutableStateOf<MediaViewController.FloatingPlayerState?>(null) }
    if (safeBitmap != null) {
        lastBitmap = safeBitmap
    }
    if (playerState != null) {
        lastPlayerState = playerState
    }

    // Motion M2 — Playful Elastic Cascade (Material 3 Expressive Fast Spatial springs):
    // Expand: Header 0ms -> Cover +55ms (ζ=0.60, k=460) -> Controls Card +115ms (ζ=0.62, k=420)
    // Expand: Underlying Smartspace/Media/Notifications fade out 0..85ms ->
    //         Cover +85ms (ζ=0.60, k=460) -> Controls Card +140ms (ζ=0.62, k=420)
    //         -> Transport Row +175ms (ζ=0.64, k=480). Opacity uses critically damped Effects.
    // Collapse: Reverse stagger (Controls 0..85ms -> Cover 20..110ms) clears completely before
    //           underlying lockscreen cards fade back in at +115ms.
    val coverSpatial = remember { Animatable(if (shouldShow) 1f else 0f) }
    val coverAlpha = remember { Animatable(if (shouldShow) 1f else 0f) }
    val cardSpatial = remember { Animatable(if (shouldShow) 1f else 0f) }
    val cardAlpha = remember { Animatable(if (shouldShow) 1f else 0f) }
    val controlsSpatial = remember { Animatable(if (shouldShow) 1f else 0f) }
    var isMounted by remember { mutableStateOf(shouldShow) }

    LaunchedEffect(shouldShow) {
        if (shouldShow) {
            isMounted = true
            coroutineScope {
                launch {
                    delay(85L)
                    launch {
                        coverSpatial.animateTo(
                            1f,
                            animationSpec = spring(dampingRatio = 0.60f, stiffness = 460f),
                        )
                    }
                    launch {
                        coverAlpha.animateTo(
                            1f,
                            animationSpec = spring(dampingRatio = 1.0f, stiffness = 1600f),
                        )
                    }
                }
                launch {
                    delay(140L)
                    launch {
                        cardSpatial.animateTo(
                            1f,
                            animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
                        )
                    }
                    launch {
                        cardAlpha.animateTo(
                            1f,
                            animationSpec = spring(dampingRatio = 1.0f, stiffness = 1600f),
                        )
                    }
                }
                launch {
                    delay(175L)
                    controlsSpatial.animateTo(
                        1f,
                        animationSpec = spring(dampingRatio = 0.64f, stiffness = 480f),
                    )
                }
            }
        } else if (isMounted) {
            coroutineScope {
                launch {
                    controlsSpatial.animateTo(0f, animationSpec = tween(durationMillis = 75))
                }
                launch {
                    cardSpatial.animateTo(
                        0f,
                        animationSpec = spring(dampingRatio = 0.90f, stiffness = 700f),
                    )
                }
                launch {
                    cardAlpha.animateTo(0f, animationSpec = tween(durationMillis = 85))
                }
                launch {
                    delay(20L)
                    launch {
                        coverSpatial.animateTo(
                            0f,
                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 680f),
                        )
                    }
                    launch {
                        coverAlpha.animateTo(0f, animationSpec = tween(durationMillis = 90))
                    }
                }
            }
            isMounted = false
            lastBitmap = null
        }
    }

    val renderBitmap = safeBitmap ?: lastBitmap
    val renderPlayerState = playerState ?: lastPlayerState
    if (!isMounted || renderBitmap == null) return

    val coverShape = remember { RoundedCornerShape(24.dp) }
    val cardShape = remember { RoundedCornerShape(26.dp) }
    val density = LocalDensity.current
    val topPadding =
        remember(topInsetPx, density) {
            val measuredDp = with(density) { topInsetPx.toDp() }
            if (topInsetPx > 0) (measuredDp + 28.dp).coerceAtLeast(164.dp) else 164.dp
        }
    val bottomPadding =
        remember(bottomInsetPx, density) {
            val measuredDp = with(density) { bottomInsetPx.toDp() }
            if (bottomInsetPx > 0) (measuredDp + 12.dp).coerceAtLeast(112.dp) else 120.dp
        }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = topPadding,
                    bottom = bottomPadding,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            // Measure the unweighted controls card first so transport circles always retain
            // their full height regardless of display density, font scale, or metadata lines;
            // size the 1:1 album cover from the exact leftover vertical space.
            BoxWithConstraints(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
            ) {
                val coverSize =
                    minOf(maxHeight, (maxWidth - 24.dp).coerceAtLeast(0.dp))
                        .coerceIn(0.dp, 260.dp)
                if (coverSize >= 64.dp) {
                    val coverInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier =
                            Modifier.size(coverSize)
                                .graphicsLayer {
                                    val p = coverSpatial.value
                                    val s = 0.82f + 0.18f * p
                                    scaleX = s
                                    scaleY = s
                                    translationY = (1f - p) * 36.dp.toPx()
                                    alpha = coverAlpha.value.coerceIn(0f, 1f)
                                }
                                .shadow(elevation = 24.dp, shape = coverShape, clip = false)
                                .clip(coverShape)
                                .border(
                                    width = 1.dp,
                                    color = Color.White.copy(alpha = 0.22f),
                                    shape = coverShape,
                                )
                                .clickable(
                                    interactionSource = coverInteraction,
                                    indication = null,
                                    role = Role.Button,
                                    onClick = onDismiss,
                                )
                                .semantics {
                                    contentDescription =
                                        "Expanded album cover. Tap to collapse."
                                }
                    ) {
                        Image(
                            bitmap = renderBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            if (renderPlayerState != null) {
                Spacer(modifier = Modifier.height(14.dp))
                FloatingMediaControlsCard(
                    state = renderPlayerState,
                    shape = cardShape,
                    cardSpatialProgress = cardSpatial.value,
                    cardAlphaProgress = cardAlpha.value,
                    controlsSpatialProgress = controlsSpatial.value,
                    onPlayPause = onPlayPause,
                    onSkipPrevious = onSkipPrevious,
                    onSkipNext = onSkipNext,
                    onSeek = onSeek,
                )
            }
        }
    }
}

internal fun floatingGlassBackgroundColor(accentColor: Int?): Color {
    val base = Color(0xFF14141A)
    val tinted = accentColor?.let { lerp(base, Color(it), 0.14f) } ?: base
    return tinted.copy(alpha = 0.62f)
}

@Composable
private fun FloatingMediaControlsCard(
    state: MediaViewController.FloatingPlayerState,
    shape: RoundedCornerShape,
    cardSpatialProgress: Float,
    cardAlphaProgress: Float,
    controlsSpatialProgress: Float,
    onPlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    val accent =
        remember(state.accentColor) {
            state.accentColor?.let { lerp(Color(it), Color.White, 0.35f) } ?: Color.White
        }
    val cardBackground =
        remember(state.accentColor) { floatingGlassBackgroundColor(state.accentColor) }
    val consumeTap = remember { MutableInteractionSource() }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier.widthIn(max = 340.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    val s = 0.92f + 0.08f * cardSpatialProgress
                    scaleX = s
                    scaleY = s
                    translationY = (1f - cardSpatialProgress) * 48.dp.toPx()
                    alpha = cardAlphaProgress.coerceIn(0f, 1f)
                }
                // Omit Modifier.shadow() on this translucent glass card: Android RenderThread
                // renders elevation spot shadows underneath semi-transparent fills, creating a
                // visible darker inner rectangle behind the text. Rely on the specular rim border
                // to match EditorialGlassPillContainer cleanly.
                .clip(shape)
                .background(cardBackground)
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.16f),
                    shape = shape,
                )
                .clickable(
                    interactionSource = consumeTap,
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        val deviceName =
            state.deviceName?.takeIf { name ->
                name.isNotBlank() &&
                    !name.equals(state.artist, ignoreCase = true) &&
                    !name.equals(state.title, ignoreCase = true)
            }
        if (deviceName != null) {
            Text(
                text = deviceName,
                color = Color.White.copy(alpha = 0.64f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(2.dp))
        }

        if (state.title.isNotBlank()) {
            Text(
                text = state.title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (state.artist.isNotBlank()) {
            Text(
                text = state.artist,
                color = Color.White.copy(alpha = 0.74f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
            )
        }

        if (state.canShowSeekbar && state.durationMs > 0L) {
            var isDragging by remember { mutableStateOf(false) }
            var dragFraction by remember { mutableFloatStateOf(0f) }
            var livePositionMs by remember(state.positionMs, state.durationMs) {
                mutableLongStateOf(state.positionMs.coerceIn(0L, state.durationMs))
            }
            LaunchedEffect(state.isPlaying, state.positionMs, state.durationMs) {
                val basePos = state.positionMs.coerceIn(0L, state.durationMs)
                livePositionMs = basePos
                if (!state.isPlaying) return@LaunchedEffect
                val startedAt = SystemClock.elapsedRealtime()
                while (true) {
                    delay(500L)
                    val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                    livePositionMs = (basePos + elapsed).coerceIn(0L, state.durationMs)
                    if (livePositionMs >= state.durationMs) break
                }
            }
            val currentFraction =
                (livePositionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
            val displayFraction = if (isDragging) dragFraction else currentFraction
            val displayPosMs =
                if (isDragging) (dragFraction * state.durationMs).toLong() else livePositionMs

            Slider(
                value = displayFraction,
                onValueChange = { fraction ->
                    if (state.canSeek) {
                        isDragging = true
                        dragFraction = fraction.coerceIn(0f, 1f)
                    }
                },
                onValueChangeFinished = {
                    if (isDragging && state.canSeek) {
                        val targetMs = (dragFraction * state.durationMs).toLong()
                        livePositionMs = targetMs
                        onSeek(targetMs)
                    }
                    isDragging = false
                },
                enabled = state.canSeek,
                colors =
                    SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = accent,
                        inactiveTrackColor = Color.White.copy(alpha = 0.24f),
                        disabledThumbColor = Color.White.copy(alpha = 0.75f),
                        disabledActiveTrackColor = accent.copy(alpha = 0.80f),
                        disabledInactiveTrackColor = Color.White.copy(alpha = 0.20f),
                    ),
                modifier = Modifier.fillMaxWidth().height(28.dp).padding(top = 4.dp),
            )

            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            ) {
                Text(
                    text = formatMediaTime(displayPosMs),
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 11.sp,
                )
                Text(
                    text = formatMediaTime(state.durationMs),
                    color = Color.White.copy(alpha = 0.68f),
                    fontSize = 11.sp,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier.graphicsLayer {
                    val s = 0.86f + 0.14f * controlsSpatialProgress
                    scaleX = s
                    scaleY = s
                    translationY = (1f - controlsSpatialProgress) * 12.dp.toPx()
                },
        ) {
            TransportCircleButton(
                icon = FloatingMediaIcons.SkipPrevious,
                contentDescription = "Previous track",
                sizeDp = 44,
                iconSizeDp = 22,
                backgroundColor = Color.White.copy(alpha = 0.12f),
                enabled = state.canSkipPrevious,
                onClick = onSkipPrevious,
            )

            TransportCircleButton(
                icon = if (state.isPlaying) FloatingMediaIcons.Pause else FloatingMediaIcons.Play,
                contentDescription = if (state.isPlaying) "Pause" else "Play",
                sizeDp = 54,
                iconSizeDp = 28,
                backgroundColor = Color.White.copy(alpha = 0.22f),
                borderColor = Color.White.copy(alpha = 0.22f),
                enabled = true,
                onClick = onPlayPause,
            )

            TransportCircleButton(
                icon = FloatingMediaIcons.SkipNext,
                contentDescription = "Next track",
                sizeDp = 44,
                iconSizeDp = 22,
                backgroundColor = Color.White.copy(alpha = 0.12f),
                enabled = state.canSkipNext,
                onClick = onSkipNext,
            )
        }
    }
}

@Composable
private fun TransportCircleButton(
    icon: ImageVector,
    contentDescription: String,
    sizeDp: Int,
    iconSizeDp: Int,
    backgroundColor: Color,
    borderColor: Color? = null,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val modifier =
        Modifier.requiredSize(sizeDp.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(CircleShape)
            .background(backgroundColor)
            .let { base ->
                if (borderColor != null) {
                    base.border(width = 1.dp, color = borderColor, shape = CircleShape)
                } else {
                    base
                }
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }

    Box(contentAlignment = Alignment.Center, modifier = modifier) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.requiredSize(iconSizeDp.dp),
        )
    }
}

/**
 * Static Compose [ImageVector] glyphs for lockscreen floating media controls.
 *
 * SystemUI's `ic_media_play` and `ic_media_pause` XML resources are `<animated-vector>` drawables,
 * which Compose `painterResource()` rejects at runtime with `IllegalArgumentException`. Defining
 * pure static [ImageVector] paths avoids any AnimatedVectorDrawable crash on hardware.
 */
internal object FloatingMediaIcons {
    val SkipPrevious: ImageVector by lazy {
        ImageVector.Builder(
                name = "FloatingMediaSkipPrevious",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            .apply {
                path(fill = SolidColor(Color.White)) {
                    // Left vertical bar
                    moveTo(6f, 6f)
                    horizontalLineTo(8f)
                    verticalLineTo(18f)
                    horizontalLineTo(6f)
                    close()
                    // Left-pointing skip triangle
                    moveTo(9.5f, 12f)
                    lineTo(18f, 18f)
                    verticalLineTo(6f)
                    close()
                }
            }
            .build()
    }

    val Play: ImageVector by lazy {
        ImageVector.Builder(
                name = "FloatingMediaPlay",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            .apply {
                path(fill = SolidColor(Color.White)) {
                    moveTo(8f, 5.14f)
                    verticalLineTo(18.86f)
                    lineTo(19f, 12f)
                    close()
                }
            }
            .build()
    }

    val Pause: ImageVector by lazy {
        ImageVector.Builder(
                name = "FloatingMediaPause",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            .apply {
                path(fill = SolidColor(Color.White)) {
                    // Left pause bar
                    moveTo(6.5f, 5f)
                    horizontalLineTo(10f)
                    verticalLineTo(19f)
                    horizontalLineTo(6.5f)
                    close()
                    // Right pause bar
                    moveTo(14f, 5f)
                    horizontalLineTo(17.5f)
                    verticalLineTo(19f)
                    horizontalLineTo(14f)
                    close()
                }
            }
            .build()
    }

    val SkipNext: ImageVector by lazy {
        ImageVector.Builder(
                name = "FloatingMediaSkipNext",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            .apply {
                path(fill = SolidColor(Color.White)) {
                    // Right-pointing skip triangle
                    moveTo(6f, 18f)
                    lineTo(14.5f, 12f)
                    lineTo(6f, 6f)
                    close()
                    // Right vertical bar
                    moveTo(16f, 6f)
                    horizontalLineTo(18f)
                    verticalLineTo(18f)
                    horizontalLineTo(16f)
                    close()
                }
            }
            .build()
    }

    val NotificationBadge: ImageVector by lazy {
        ImageVector.Builder(
                name = "FloatingMediaNotificationBadge",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            )
            .apply {
                path(fill = SolidColor(Color.White)) {
                    // Clean Material bell silhouette
                    moveTo(12f, 22f)
                    curveTo(13.1f, 22f, 14f, 21.1f, 14f, 20f)
                    horizontalLineTo(10f)
                    curveTo(10f, 21.1f, 10.9f, 22f, 12f, 22f)
                    close()
                    moveTo(18f, 16f)
                    verticalLineTo(11f)
                    curveTo(18f, 7.93f, 16.37f, 5.36f, 13.5f, 4.68f)
                    verticalLineTo(4f)
                    curveTo(13.5f, 3.17f, 12.83f, 2.5f, 12f, 2.5f)
                    curveTo(11.17f, 2.5f, 10.5f, 3.17f, 10.5f, 4f)
                    verticalLineTo(4.68f)
                    curveTo(7.64f, 5.36f, 6f, 7.92f, 6f, 11f)
                    verticalLineTo(16f)
                    lineTo(4f, 18f)
                    verticalLineTo(19f)
                    horizontalLineTo(20f)
                    verticalLineTo(18f)
                    lineTo(18f, 16f)
                    close()
                }
            }
            .build()
    }
}

private fun formatMediaTime(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}
