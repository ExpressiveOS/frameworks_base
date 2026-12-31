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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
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
import kotlinx.coroutines.delay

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
    val coverShape = remember { RoundedCornerShape(24.dp) }
    val cardShape = remember { RoundedCornerShape(26.dp) }
    val density = LocalDensity.current
    val topPadding =
        remember(topInsetPx, density) {
            val measuredDp = with(density) { topInsetPx.toDp() }
            if (topInsetPx > 0) (measuredDp + 8.dp).coerceAtLeast(136.dp) else 156.dp
        }
    val bottomPadding =
        remember(bottomInsetPx, density) {
            val measuredDp = with(density) { bottomInsetPx.toDp() }
            if (bottomInsetPx > 0) (measuredDp + 12.dp).coerceAtLeast(112.dp) else 120.dp
        }

    AnimatedVisibility(
        visible = visible && safeBitmap != null,
        enter =
            fadeIn(animationSpec = tween(durationMillis = 220)) +
                scaleIn(
                    initialScale = 0.90f,
                    animationSpec = spring(dampingRatio = 0.80f, stiffness = 360f),
                ),
        exit =
            fadeOut(animationSpec = tween(durationMillis = 180)) +
                scaleOut(
                    targetScale = 0.92f,
                    animationSpec = tween(durationMillis = 180),
                ),
        modifier = modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(
            modifier =
                Modifier.fillMaxSize()
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = topPadding,
                        bottom = bottomPadding,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            val hasControls = playerState != null
            val controlsReserve =
                if (hasControls) {
                    if (playerState?.canShowSeekbar == true) 168.dp else 124.dp
                } else {
                    0.dp
                }
            val coverSize =
                (maxHeight - controlsReserve - 16.dp)
                    .coerceAtMost(maxWidth - 24.dp)
                    .coerceIn(168.dp, 260.dp)

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth(),
            ) {
                safeBitmap?.let { imageBitmap ->
                    val coverInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier =
                            Modifier.size(coverSize)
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
                            bitmap = imageBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                if (playerState != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    FloatingMediaControlsCard(
                        state = playerState,
                        shape = cardShape,
                        onPlayPause = onPlayPause,
                        onSkipPrevious = onSkipPrevious,
                        onSkipNext = onSkipNext,
                        onSeek = onSeek,
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingMediaControlsCard(
    state: MediaViewController.FloatingPlayerState,
    shape: RoundedCornerShape,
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
        remember(state.accentColor) {
            val base = Color(0xFF14141A)
            val tinted =
                state.accentColor?.let { lerp(base, Color(it), 0.14f) } ?: base
            tinted.copy(alpha = 0.62f)
        }
    val consumeTap = remember { MutableInteractionSource() }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier.widthIn(max = 340.dp)
                .fillMaxWidth()
                .shadow(elevation = 16.dp, shape = shape, clip = false)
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
        if (!state.deviceName.isNullOrBlank()) {
            Text(
                text = state.deviceName,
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
        Modifier.size(sizeDp.dp)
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
            modifier = Modifier.size(iconSizeDp.dp),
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
