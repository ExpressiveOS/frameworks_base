package com.android.systemui.axdynamicbar.ui.compose

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.PointerInputChange
import com.android.systemui.axdynamicbar.shared.LocalBlurAlpha

/**
 * A child (e.g. media seekbar) can set this to `true` to prevent
 * [MagneticSwipeToDismiss] from claiming horizontal drags.
 * Set it on ACTION_DOWN so the lock is active before slop detection.
 */
val LocalDismissSwipeLock = compositionLocalOf<MutableState<Boolean>> { mutableStateOf(false) }

private val DETACH_THRESHOLD = 72.dp
private const val MAGNETIC_PULL = 0.5f
private val DISMISS_VELOCITY = 500.dp
private const val SNAP_STIFFNESS = 550f
private const val SNAP_DAMPING = 0.6f
private const val FLING_STIFFNESS = 300f
private const val VELOCITY_SMOOTHING = 0.4f

@Composable
internal fun MagneticSwipeToDismiss(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    allowUpDismiss: Boolean = false,
    resetKey: Any? = Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val viewConfig = LocalViewConfiguration.current
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    val detachPx = with(density) { DETACH_THRESHOLD.toPx() }
    val dismissVelPx = with(density) { DISMISS_VELOCITY.toPx() }

    val offsetX = remember(resetKey) { Animatable(0f) }
    val offsetY = remember(resetKey) { Animatable(0f) }
    var detached by remember(resetKey) { mutableStateOf(false) }
    var dismissed by remember(resetKey) { mutableStateOf(false) }
    var dismissing by remember(resetKey) { mutableStateOf(false) }
    val animJobHolder = remember(resetKey) { object { var job: Job? = null } }

    val swipeLock = remember(resetKey) { mutableStateOf(false) }

    if (dismissed) return

    val absOff = maxOf(abs(offsetX.value), abs(offsetY.value))
    val progress = (absOff / (detachPx * 4f)).coerceIn(0f, 1f)
    val contentAlpha = 1f - progress * 0.5f

    // The frosted backdrop is a platform View that the graphicsLayer alpha below does not reach,
    // so the swipe fade is forwarded to it explicitly — multiplied into whatever fade the
    // container (expanded panel, alert overlay) is already applying.
    val blurAlpha = LocalBlurAlpha.current * contentAlpha

    CompositionLocalProvider(
        LocalDismissSwipeLock provides swipeLock,
        LocalBlurAlpha provides blurAlpha,
    ) {
        Box(
            modifier =
                modifier
                    .graphicsLayer {
                        translationX = offsetX.value
                        translationY = offsetY.value
                        alpha = contentAlpha
                        scaleX = 1f - progress * 0.04f
                        scaleY = 1f - progress * 0.04f
                        rotationZ = (offsetX.value / detachPx).coerceIn(-1f, 1f) * 2f
                    }
                    .pointerInput(allowUpDismiss, resetKey) {
                        val touchSlop = viewConfig.touchSlop

                        awaitEachGesture {
                            val down: PointerInputChange
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val d = event.changes.firstOrNull {
                                    it.changedToDownIgnoreConsumed()
                                }
                                if (d != null) { down = d; break }
                            }
                            if (dismissing || dismissed) return@awaitEachGesture

                            // Cancel any in-flight snap-back animation before tracking the new touch.
                            animJobHolder.job?.cancel()
                            animJobHolder.job = null

                            var axis = 0
                            var velocity = 0f
                            var prevTime = 0L
                            var trackOffset = 0f
                            detached = false

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull() ?: break

                                if (!change.pressed) {
                                    if (axis != 0) change.consume()
                                    if (axis == 0) {
                                        // Recover if the user tapped while a previous snap-back was in flight.
                                        if (offsetX.value != 0f || offsetY.value != 0f) {
                                            animJobHolder.job?.cancel()
                                            animJobHolder.job = scope.launch {
                                                if (ValueAnimator.areAnimatorsEnabled()) {
                                                    if (offsetX.value != 0f) offsetX.animateTo(0f, spring(SNAP_DAMPING, SNAP_STIFFNESS))
                                                    if (offsetY.value != 0f) offsetY.animateTo(0f, spring(SNAP_DAMPING, SNAP_STIFFNESS))
                                                } else {
                                                    offsetX.snapTo(0f)
                                                    offsetY.snapTo(0f)
                                                }
                                                detached = false
                                            }
                                        }
                                        break
                                    }

                                    val offset = if (axis == 2) offsetY else offsetX
                                    val vel = velocity
                                    val off = trackOffset
                                    val capturedAxis = axis
                                    val wasDetached = detached
                                    val shouldDismiss =
                                        abs(vel) >= dismissVelPx ||
                                            (wasDetached && abs(off) > detachPx * 0.5f)
                                    if (shouldDismiss) dismissing = true
                                    animJobHolder.job?.cancel()
                                    animJobHolder.job = scope.launch {
                                        if (shouldDismiss) {
                                            val target = when (capturedAxis) {
                                                2 -> -size.height.coerceAtLeast(1) * 1.5f
                                                else -> {
                                                    val dir = when {
                                                        abs(vel) > 100f -> sign(vel)
                                                        off != 0f -> sign(off)
                                                        else -> 1f
                                                    }
                                                    dir * size.width.coerceAtLeast(1) * 1.5f
                                                }
                                            }
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            if (ValueAnimator.areAnimatorsEnabled()) {
                                                offset.animateTo(
                                                    target,
                                                    spring(dampingRatio = 1f, stiffness = FLING_STIFFNESS),
                                                )
                                            } else {
                                                offset.snapTo(target)
                                            }
                                            dismissed = true
                                            currentOnDismiss()
                                        } else {
                                            if (wasDetached) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            }
                                            if (ValueAnimator.areAnimatorsEnabled()) {
                                                offset.animateTo(0f, spring(SNAP_DAMPING, SNAP_STIFFNESS))
                                            } else {
                                                offset.snapTo(0f)
                                            }
                                            detached = false
                                        }
                                    }
                                    break
                                }

                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y

                                if (axis == 0) {
                                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                                        val wouldBeHorizontal = abs(dx) >= abs(dy)
                                        // If a child (seekbar) has locked horizontal swipe, skip.
                                        if (wouldBeHorizontal && swipeLock.value) {
                                            break
                                        }
                                        axis = if (wouldBeHorizontal) {
                                            1
                                        } else if (allowUpDismiss && dy < 0) {
                                            2
                                        } else {
                                            break
                                        }
                                        trackOffset = if (axis == 2) offsetY.value else offsetX.value
                                    } else {
                                        continue
                                    }
                                }

                                change.consume()

                                val delta = change.position - change.previousPosition
                                val dragAmount = if (axis == 2) delta.y else delta.x
                                val offset = if (axis == 2) offsetY else offsetX

                                val now = change.uptimeMillis
                                if (prevTime > 0L) {
                                    val dt = (now - prevTime).coerceAtLeast(1) / 1000f
                                    val instantVel = dragAmount / dt
                                    velocity =
                                        velocity * (1f - VELOCITY_SMOOTHING) +
                                            instantVel * VELOCITY_SMOOTHING
                                }
                                prevTime = now

                                if (!detached) {
                                    val target = trackOffset + dragAmount * MAGNETIC_PULL
                                    if (abs(target) >= detachPx) {
                                        detached = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        trackOffset += dragAmount
                                    } else {
                                        trackOffset = target
                                    }
                                } else {
                                    trackOffset += dragAmount
                                }
                                val snapTarget = trackOffset
                                animJobHolder.job?.cancel()
                                animJobHolder.job = scope.launch { offset.snapTo(snapTarget) }
                            }
                        }
                    }
        ) {
            content()
        }
    }
}
