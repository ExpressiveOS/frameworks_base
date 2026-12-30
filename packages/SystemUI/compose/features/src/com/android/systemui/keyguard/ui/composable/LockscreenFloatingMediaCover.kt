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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Floating 1:1 album artwork card displayed over the lockscreen when the user taps the
 * lockscreen media cover in floating-cover mode. Tapping the card or the surrounding scrim
 * collapses it smoothly back to the compact lockscreen state.
 */
@Composable
fun LockscreenFloatingMediaCoverOverlay(
    visible: Boolean,
    artwork: Bitmap?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeBitmap = remember(artwork) {
        artwork?.takeUnless { it.isRecycled }?.asImageBitmap()
    }
    val shape = remember { RoundedCornerShape(24.dp) }

    AnimatedVisibility(
        visible = visible && safeBitmap != null,
        enter =
            fadeIn(animationSpec = tween(durationMillis = 220)) +
                scaleIn(
                    initialScale = 0.86f,
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f),
                ),
        exit =
            fadeOut(animationSpec = tween(durationMillis = 180)) +
                scaleOut(
                    targetScale = 0.88f,
                    animationSpec = tween(durationMillis = 180),
                ),
        modifier = modifier.fillMaxSize(),
    ) {
        val dismissInteraction = remember { MutableInteractionSource() }
        Box(
            modifier =
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f))
                    .clickable(
                        interactionSource = dismissInteraction,
                        indication = null,
                        onClick = onDismiss,
                    )
                    .padding(start = 32.dp, end = 32.dp, top = 72.dp, bottom = 48.dp),
            contentAlignment = Alignment.Center,
        ) {
            safeBitmap?.let { imageBitmap ->
                val cardInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier =
                        Modifier.widthIn(max = 300.dp)
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .shadow(elevation = 24.dp, shape = shape, clip = false)
                            .clip(shape)
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.18f),
                                shape = shape,
                            )
                            .clickable(
                                interactionSource = cardInteraction,
                                indication = null,
                                role = Role.Button,
                                onClick = onDismiss,
                            )
                            .semantics {
                                contentDescription = "Expanded album cover. Tap to collapse."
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
        }
    }
}
