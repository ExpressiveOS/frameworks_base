@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.android.systemui.axdynamicbar.ui.compose

import android.animation.ValueAnimator
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.compose.animation.scene.ElementKey
import com.android.compose.animation.scene.SceneKey
import com.android.compose.animation.scene.SceneTransitionLayout
import com.android.compose.animation.scene.rememberMutableSceneTransitionLayoutState
import com.android.compose.animation.scene.transitions
import com.android.systemui.axdynamicbar.shared.IslandActions
import com.android.systemui.axdynamicbar.model.IslandEvent
import com.android.systemui.axdynamicbar.shared.AlphaGlass
import com.android.systemui.axdynamicbar.shared.AlphaIconBg
import com.android.systemui.axdynamicbar.shared.AlphaSubtle
import com.android.systemui.axdynamicbar.shared.islandBlur
import com.android.systemui.axdynamicbar.shared.CardBg
import com.android.systemui.axdynamicbar.shared.DarkCard
import com.android.systemui.axdynamicbar.shared.InputWellBg
import com.android.systemui.axdynamicbar.shared.IslandTone
import com.android.systemui.axdynamicbar.shared.OnCardText
import com.android.systemui.axdynamicbar.shared.RadiusCard
import com.android.systemui.axdynamicbar.shared.ShapeCard
import com.android.systemui.axdynamicbar.shared.ShapeChip
import com.android.systemui.axdynamicbar.shared.ShapeIconMedium
import com.android.systemui.axdynamicbar.shared.ShapeSm
import com.android.systemui.axdynamicbar.shared.SizeActionHeight
import com.android.systemui.axdynamicbar.shared.SizeCompactIcon
import com.android.systemui.axdynamicbar.shared.SizeIconSm
import com.android.systemui.axdynamicbar.shared.SpaceLg
import com.android.systemui.axdynamicbar.shared.SpaceMd
import com.android.systemui.axdynamicbar.shared.SpaceSm
import com.android.systemui.axdynamicbar.shared.SpaceXs
import com.android.systemui.axdynamicbar.shared.SpaceXxl
import com.android.systemui.axdynamicbar.shared.SubtleGray
import com.android.systemui.axdynamicbar.shared.onTint
import com.android.systemui.axdynamicbar.shared.sendWithBal
import com.android.systemui.axdynamicbar.shared.tint
import com.android.systemui.axdynamicbar.shared.toneFor
import com.android.systemui.axdynamicbar.shared.toScaledBitmap
import com.android.systemui.res.R

private const val MAX_COLLAPSED_ACTIONS = 2
private const val MAX_EXPANDED_ACTIONS = 3
private val ThumbnailSize = 44.dp

private object AlertCardScenes {
    val Compact = SceneKey("AlertCompact")
    val Collapsed = SceneKey("AlertCollapsed")
    val Expanded = SceneKey("AlertExpanded")
}

private object AlertCardElements {
    val AppIcon = ElementKey("AlertAppIcon")
    val CompactLabel = ElementKey("AlertCompactLabel")
    val CompactExpand = ElementKey("AlertCompactExpand")
    val Avatar = ElementKey("AlertAvatar")
    val SenderName = ElementKey("AlertSenderName")
    val CardContent = ElementKey("AlertCardContent")
    val CardExpand = ElementKey("AlertCardExpand")
}

private val ExpressiveAlertMotionScheme = MotionScheme.expressive()

private fun alertCardSpatialSpec(animatorsEnabled: Boolean): FiniteAnimationSpec<Float> =
    if (animatorsEnabled) {
        ExpressiveAlertMotionScheme.defaultSpatialSpec()
    } else {
        snap()
    }

private fun buildAlertCardTransitions(animatorsEnabled: Boolean) = transitions {
    from(AlertCardScenes.Compact, to = AlertCardScenes.Expanded) {
        spec = alertCardSpatialSpec(animatorsEnabled)
        sharedElement(AlertCardElements.AppIcon)
        fade(AlertCardElements.CompactLabel)
        fade(AlertCardElements.CompactExpand)
        fade(AlertCardElements.CardContent)
        fade(AlertCardElements.CardExpand)
    }
    from(AlertCardScenes.Compact, to = AlertCardScenes.Collapsed) {
        spec = alertCardSpatialSpec(animatorsEnabled)
        sharedElement(AlertCardElements.AppIcon)
        fade(AlertCardElements.CompactLabel)
        fade(AlertCardElements.CompactExpand)
        fade(AlertCardElements.CardContent)
        fade(AlertCardElements.CardExpand)
    }
    from(AlertCardScenes.Collapsed, to = AlertCardScenes.Expanded) {
        spec = alertCardSpatialSpec(animatorsEnabled)
        sharedElement(AlertCardElements.AppIcon)
        sharedElement(AlertCardElements.Avatar)
        sharedElement(AlertCardElements.SenderName)
        sharedElement(AlertCardElements.CardExpand)
    }
}

private suspend fun PointerInputScope.detectInteractionGesture(
    onStart: () -> Unit,
    onEnd: () -> Unit,
) {
    awaitEachGesture {
        var ev: PointerEvent
        do {
            ev = awaitPointerEvent(PointerEventPass.Final)
        } while (!ev.changes.any { it.changedToDownIgnoreConsumed() })
        onStart()
        do {
            ev = awaitPointerEvent(PointerEventPass.Final)
        } while (ev.changes.any { it.pressed })
        onEnd()
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NotificationAlertCard(
    notification: IslandEvent.Notification,
    interactor: IslandActions,
    onDismiss: () -> Unit,
    initiallyCompact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val extras = notification.sbn.notification?.extras
    val isCall = extras?.let {
        it.containsKey(Notification.EXTRA_ANSWER_INTENT) ||
            it.containsKey(Notification.EXTRA_DECLINE_INTENT) ||
            it.containsKey(Notification.EXTRA_HANG_UP_INTENT)
    } ?: false
    val title = notification.title
    val body = notification.text
    val hasTitleAndBody = title != null && title != notification.senderName && !body.isNullOrEmpty()
    val buttonCount = notification.actions.size + if (notification.replyAction != null) 1 else 0
    val hasExtraActions = buttonCount > MAX_COLLAPSED_ACTIONS
    val hasExpandableContent = !isCall && (hasTitleAndBody || hasExtraActions)
    // The card is a surface, so text and washes take the saturated tint. The chip's container
    // role (chipAccentColorFor) is a pale fill and would be near-invisible as text on the card.
    val tone = toneFor(notification)
    val accent = tone.tint
    val onAccent = tone.onTint
    var showReply by remember(notification.sbn.key) { mutableStateOf(false) }
    var gesturePressed by remember { mutableStateOf(false) }
    var replyFocused by remember(notification.sbn.key) { mutableStateOf(false) }
    val currentInteractor by rememberUpdatedState(interactor)

    // Card is held while a finger is down OR the reply field has focus.
    val holding = gesturePressed || replyFocused
    val lastHolding = remember { booleanArrayOf(false) }
    LaunchedEffect(holding) {
        if (holding == lastHolding[0]) return@LaunchedEffect
        lastHolding[0] = holding
        if (holding) currentInteractor.onNotificationAlertInteractionStart()
        else currentInteractor.onNotificationAlertInteractionEnd()
    }
    val scope = rememberCoroutineScope()

    val initialScene = if (initiallyCompact && !isCall) AlertCardScenes.Compact
        else AlertCardScenes.Expanded
    val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()
    val cardTransitions = remember(animatorsEnabled) {
        buildAlertCardTransitions(animatorsEnabled)
    }
    val stlState = rememberMutableSceneTransitionLayoutState(
        initialScene = initialScene,
        transitions = cardTransitions,
    )

    DisposableEffect(Unit) {
        onDispose {
            currentInteractor.onFocusableRequested?.invoke(false)
            currentInteractor.onAlertReplyActiveChanged(false)
            currentInteractor.onNotificationAlertInteractionEnd()
        }
    }

    MagneticSwipeToDismiss(
        onDismiss = {
            if (showReply) currentInteractor.onFocusableRequested?.invoke(false)
            onDismiss()
        },
        modifier = modifier,
        allowUpDismiss = true,
        resetKey = "${notification.sbn.key}:${notification.sbn.postTime}",
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .pointerInput(Unit) {
                    detectInteractionGesture(
                        onStart = { gesturePressed = true },
                        onEnd = { gesturePressed = false },
                    )
                }
                .clip(ShapeCard)
                // Frosted surface; falls back to the opaque card colour where blur is unavailable.
                .islandBlur(RadiusCard, CardBg, allowBlur = true),
        ) {
          Box {
            SceneTransitionLayout(state = stlState) {
                scene(AlertCardScenes.Compact) {
                    CompactScene(
                        notification = notification,
                        accent = accent,
                        onExpand = {
                            stlState.setTargetScene(AlertCardScenes.Expanded, scope)
                        },
                    )
                }
                scene(AlertCardScenes.Collapsed) {
                    CardScene(
                        notification = notification,
                        accent = accent,
                        onAccent = onAccent,
                        expanded = false,
                        isCall = isCall,
                        initiallyCompact = initiallyCompact,
                        hasExpandableContent = hasExpandableContent,
                        hasTitleAndBody = hasTitleAndBody,
                        showReply = false,
                        interactor = interactor,
                        onDismiss = onDismiss,
                        onExpandToggle = {
                            stlState.setTargetScene(AlertCardScenes.Expanded, scope)
                        },
                        onCollapseToCompact = {
                            stlState.setTargetScene(AlertCardScenes.Compact, scope)
                        },
                        onShowReply = {
                            showReply = true
                            stlState.setTargetScene(AlertCardScenes.Expanded, scope)
                        },
                        onSentReply = { showReply = false; onDismiss() },
                        onReplyFocusChange = { replyFocused = it },
                    )
                }
                scene(AlertCardScenes.Expanded) {
                    CardScene(
                        notification = notification,
                        accent = accent,
                        onAccent = onAccent,
                        expanded = true,
                        isCall = isCall,
                        initiallyCompact = initiallyCompact,
                        hasExpandableContent = hasExpandableContent,
                        hasTitleAndBody = hasTitleAndBody,
                        showReply = showReply,
                        interactor = interactor,
                        onDismiss = onDismiss,
                        onExpandToggle = {
                            val target = if (initiallyCompact) AlertCardScenes.Compact
                                else AlertCardScenes.Collapsed
                            stlState.setTargetScene(target, scope)
                        },
                        onCollapseToCompact = {
                            stlState.setTargetScene(AlertCardScenes.Compact, scope)
                        },
                        onShowReply = { showReply = true },
                        onSentReply = { showReply = false; onDismiss() },
                        onReplyFocusChange = { replyFocused = it },
                    )
                }
            }
          }
        }
    }
}

@Composable
private fun ContentScope.CompactScene(
    notification: IslandEvent.Notification,
    accent: Color,
    onExpand: () -> Unit,
) {
    Surface(
        onClick = onExpand,
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = SpaceXxl, vertical = SpaceMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpaceSm),
        ) {
            notification.appIcon?.let { icon ->
                Image(
                    bitmap = icon.toScaledBitmap(SizeIconSm),
                    contentDescription = null,
                    modifier = Modifier
                        .element(AlertCardElements.AppIcon)
                        .size(SizeIconSm)
                        .clip(ShapeSm),
                )
            }
            Row(
                modifier = Modifier
                    .element(AlertCardElements.CompactLabel)
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(SpaceSm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val label = notification.senderName
                    ?: notification.title
                    ?: notification.appName
                Text(
                    label,
                    color = OnCardText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val preview = notification.text ?: notification.title ?: ""
                if (preview.isNotEmpty() && preview != label) {
                    Text(
                        "· $preview",
                        color = SubtleGray,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
            ExpandChip(
                Icons.Filled.ExpandMore,
                accent,
                onExpand,
                Modifier.element(AlertCardElements.CompactExpand),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ContentScope.CardScene(
    notification: IslandEvent.Notification,
    accent: Color,
    onAccent: Color,
    expanded: Boolean,
    isCall: Boolean,
    initiallyCompact: Boolean,
    hasExpandableContent: Boolean,
    hasTitleAndBody: Boolean,
    showReply: Boolean,
    interactor: IslandActions,
    onDismiss: () -> Unit,
    onExpandToggle: () -> Unit,
    onCollapseToCompact: () -> Unit,
    onShowReply: () -> Unit,
    onSentReply: () -> Unit,
    onReplyFocusChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val title = notification.title
    val body = notification.text

    Column(modifier = Modifier.element(AlertCardElements.CardContent).fillMaxWidth()) {
        Surface(
            onClick = {
                try { notification.sbn.notification?.contentIntent?.sendWithBal(context) }
                catch (_: PendingIntent.CanceledException) {}
                if (showReply) interactor.onFocusableRequested?.invoke(false)
                if (!isCall) onDismiss()
            },
            color = Color.Transparent,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(SpaceXxl),
                verticalArrangement = Arrangement.spacedBy(SpaceLg),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SpaceSm),
                ) {
                    notification.appIcon?.let { icon ->
                        Image(
                            bitmap = icon.toScaledBitmap(SizeIconSm),
                            contentDescription = null,
                            modifier = Modifier
                                .element(AlertCardElements.AppIcon)
                                .size(SizeIconSm)
                                .clip(ShapeSm),
                        )
                    }
                    Text(
                        if (notification.isGroupConversation && notification.conversationTitle != null)
                            "${notification.appName} · ${notification.conversationTitle}"
                        else
                            notification.appName.ifEmpty { notification.senderName ?: "" },
                        color = accent,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (isCall) {
                        CallActions(notification, interactor, onDismiss)
                    }
                    if (!showReply && !isCall) {
                        val expandMod = Modifier.element(AlertCardElements.CardExpand)
                        if (initiallyCompact) {
                            ExpandChip(Icons.Filled.ExpandLess, accent, onCollapseToCompact, expandMod)
                        } else if (hasExpandableContent) {
                            ExpandChip(
                                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                accent,
                                onExpandToggle,
                                expandMod,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(SpaceLg),
                ) {
                    NotifAvatar(
                        notification,
                        accent,
                        SizeCompactIcon,
                        Modifier.element(AlertCardElements.Avatar),
                    )

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(SpaceXs),
                    ) {
                        val sender = notification.senderName ?: notification.appName
                        Text(
                            sender,
                            color = OnCardText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.element(AlertCardElements.SenderName),
                        )

                        if (expanded) {
                            if (hasTitleAndBody) {
                                Text(
                                    title!!,
                                    color = OnCardText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    body!!,
                                    color = SubtleGray,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 8,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                val preview = body ?: title ?: ""
                                if (preview.isNotEmpty()) {
                                    Text(
                                        preview,
                                        color = SubtleGray,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 10,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        } else {
                            val preview = body ?: title ?: ""
                            if (preview.isNotEmpty()) {
                                Text(
                                    preview,
                                    color = SubtleGray,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    notification.notificationImage?.let { img ->
                        Image(
                            bitmap = img.toScaledBitmap(ThumbnailSize),
                            contentDescription = null,
                            modifier = Modifier.size(ThumbnailSize).clip(ShapeSm),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }

        val hasReply = notification.replyAction != null
        val hasActions = notification.actions.isNotEmpty() || hasReply
        if (!isCall && !showReply && hasActions) {
            Box(
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = SpaceXxl)
                    .padding(bottom = SpaceXxl),
            ) {
                AlertActions(
                    notification = notification,
                    accent = accent,
                    onAccent = onAccent,
                    maxButtons = if (expanded) MAX_EXPANDED_ACTIONS else MAX_COLLAPSED_ACTIONS,
                    onDismiss = onDismiss,
                    onReplyClick = onShowReply,
                )
            }
        }

        if (showReply && notification.replyAction != null) {
            ReplyField(
                reply = notification.replyAction!!,
                accent = accent,
                onAccent = onAccent,
                interactor = interactor,
                onSent = onSentReply,
                onFocusChange = onReplyFocusChange,
            )
        }
    }
}

@Composable
private fun NotifAvatar(
    notification: IslandEvent.Notification,
    accent: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val icon = notification.senderIcon ?: notification.appIcon
    val isRound = notification.isConversation && notification.senderIcon != null

    if (notification.isConversation && notification.senderIcon != null && notification.appIcon != null) {
        Box(modifier = modifier) {
            BadgedContactIcon(icon!!, notification.appIcon!!, size, (size.value * 0.44f).dp, true)
        }
    } else if (icon != null) {
        Box(
            modifier = modifier.size(size).clip(if (isRound) CircleShape else ShapeIconMedium),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = icon.toScaledBitmap(size),
                contentDescription = null,
                modifier = Modifier.size(size),
                contentScale = ContentScale.Crop,
            )
        }
    } else {
        Box(
            modifier = modifier.size(size).clip(ShapeIconMedium).background(accent.copy(alpha = AlphaSubtle)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Notifications, null, tint = accent, modifier = Modifier.size(SizeIconSm))
        }
    }
}

@Composable
private fun AlertActions(
    notification: IslandEvent.Notification,
    accent: Color,
    onAccent: Color,
    maxButtons: Int,
    onDismiss: () -> Unit,
    onReplyClick: () -> Unit,
) {
    val context = LocalContext.current
    val reply = notification.replyAction
    val appActions = notification.actions.take(maxButtons - if (reply != null) 1 else 0)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(SpaceMd),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (reply != null) {
            AlertActionPill(
                label = reply.label.toString(),
                icon = Icons.AutoMirrored.Filled.Reply,
                contentColor = onAccent,
                backgroundColor = accent,
                modifier = Modifier.weight(1f),
                onClick = onReplyClick,
            )
        }
        appActions.forEach { action ->
            AlertActionPill(
                label = action.label.toString(),
                contentColor = accent,
                backgroundColor = accent.copy(alpha = AlphaIconBg),
                modifier = Modifier.weight(1f),
                onClick = {
                    try { action.action.actionIntent?.sendWithBal(context) }
                    catch (_: PendingIntent.CanceledException) {}
                    onDismiss()
                },
            )
        }
        Surface(
            onClick = onDismiss,
            shape = CircleShape,
            color = accent.copy(alpha = AlphaIconBg),
            modifier = Modifier.size(SizeActionHeight),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(SizeActionHeight)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.ax_dynamic_bar_dismiss),
                    tint = accent,
                    modifier = Modifier.size(SizeIconSm),
                )
            }
        }
    }
}

@Composable
private fun AlertActionPill(
    label: String,
    contentColor: Color,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = ShapeChip,
        color = backgroundColor,
        modifier = modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Row(
            modifier = Modifier.heightIn(min = SizeActionHeight).padding(horizontal = SpaceLg, vertical = SpaceXs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SpaceSm, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                Icon(icon, null, tint = contentColor, modifier = Modifier.size(SizeIconSm))
            }
            Text(
                label,
                color = contentColor,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CallActions(
    notification: IslandEvent.Notification,
    interactor: IslandActions,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val declineBg = IslandTone.ALERT.tint
    val declineFg = IslandTone.ALERT.onTint
    val answerBg = IslandTone.POSITIVE.tint
    val answerFg = IslandTone.POSITIVE.onTint
    val extras = notification.sbn.notification?.extras
    val isIncoming = extras?.containsKey(Notification.EXTRA_ANSWER_INTENT) == true
    val answerPi = extras?.getParcelable(Notification.EXTRA_ANSWER_INTENT, PendingIntent::class.java)
    val declinePi = extras?.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)
    val hangUpPi = extras?.getParcelable(Notification.EXTRA_HANG_UP_INTENT, PendingIntent::class.java)

    Row(horizontalArrangement = Arrangement.spacedBy(SpaceMd)) {
        if (isIncoming) {
            val answerAction = notification.actions.firstOrNull { a ->
                answerPi != null && a.action.actionIntent == answerPi
            }
            val declineAction = notification.actions.firstOrNull { a ->
                val pi = a.action.actionIntent
                (declinePi != null && pi == declinePi) || (hangUpPi != null && pi == hangUpPi)
            }
            declineAction?.let { action ->
                ActionCircle(Icons.Filled.CallEnd, declineBg, declineFg) {
                    try { action.action.actionIntent?.sendWithBal(context) }
                    catch (_: PendingIntent.CanceledException) {}
                    onDismiss()
                }
            }
            answerAction?.let { action ->
                ActionCircle(Icons.Filled.Call, answerBg, answerFg) {
                    try { action.action.actionIntent?.sendWithBal(context) }
                    catch (_: PendingIntent.CanceledException) {}
                    onDismiss()
                }
            }
        } else {
            val endAction = if (hangUpPi != null) {
                notification.actions.firstOrNull { it.action.actionIntent == hangUpPi }
            } else {
                notification.actions.firstOrNull { a ->
                    val semantic = a.action.semanticAction
                    semantic != Notification.Action.SEMANTIC_ACTION_MUTE &&
                        semantic != Notification.Action.SEMANTIC_ACTION_UNMUTE
                }
            }
            endAction?.let { action ->
                val drawable = remember(action.action, context) {
                    runCatching { action.action.getIcon()?.loadDrawable(context) }.getOrNull()
                }
                if (drawable != null) {
                    DrawableActionCircle(drawable, declineBg, declineFg) {
                        try { action.action.actionIntent?.sendWithBal(context) }
                        catch (_: PendingIntent.CanceledException) {}
                        onDismiss()
                    }
                } else {
                    ActionCircle(Icons.Filled.CallEnd, declineBg, declineFg) {
                        try { action.action.actionIntent?.sendWithBal(context) }
                        catch (_: PendingIntent.CanceledException) {}
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionCircle(
    icon: ImageVector,
    bg: Color,
    tint: Color,
    onClick: () -> Unit,
) {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                },
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(bg, CircleShape)
                .indication(interactionSource, LocalIndication.current),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun ExpandChip(
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                },
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = AlphaIconBg), CircleShape)
                .indication(interactionSource, LocalIndication.current),
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DrawableActionCircle(
    drawable: Drawable,
    bg: Color,
    tint: Color,
    onClick: () -> Unit,
) {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                },
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(bg, CircleShape)
                .indication(interactionSource, LocalIndication.current),
        ) {
            Image(
                bitmap = drawable.toScaledBitmap(18.dp),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                colorFilter = ColorFilter.tint(tint),
            )
        }
    }
}

@Composable
private fun ReplyField(
    reply: IslandEvent.ReplyAction,
    accent: Color,
    onAccent: Color,
    interactor: IslandActions,
    onSent: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
) {
    var replyText by remember { mutableStateOf("") }
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val currentOnFocusChange by rememberUpdatedState(onFocusChange)
    val currentInteractor by rememberUpdatedState(interactor)

    LaunchedEffect(Unit) {
        currentInteractor.onAlertReplyActiveChanged(true)
        currentInteractor.onFocusableRequested?.invoke(true)
        runCatching { focusRequester.requestFocus() }
    }

    DisposableEffect(Unit) {
        onDispose {
            currentOnFocusChange(false)
            currentInteractor.onFocusableRequested?.invoke(false)
            currentInteractor.onAlertReplyActiveChanged(false)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = SpaceLg, vertical = SpaceMd)
            .heightIn(min = 48.dp)
            .clip(ShapeChip)
            .background(InputWellBg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = replyText,
            onValueChange = { replyText = it },
            modifier = Modifier.weight(1f)
                .padding(horizontal = SpaceLg)
                .focusRequester(focusRequester)
                .onFocusChanged {
                    interactor.onFocusableRequested?.invoke(it.isFocused)
                    onFocusChange(it.isFocused)
                },
            textStyle = MaterialTheme.typography.bodySmall.copy(color = OnCardText),
            singleLine = true,
            cursorBrush = SolidColor(accent),
            decorationBox = { inner ->
                if (replyText.isEmpty()) {
                    Text(reply.label.toString(), color = SubtleGray, style = MaterialTheme.typography.bodySmall)
                }
                inner()
            },
        )
        if (replyText.isNotEmpty()) {
            val sendView = LocalView.current
            val sendInteraction = remember { MutableInteractionSource() }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clickable(
                        interactionSource = sendInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            sendView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            val intent = Intent().apply {
                                val results = Bundle().apply {
                                    putCharSequence(reply.remoteInput.resultKey, replyText)
                                }
                                RemoteInput.addResultsToIntent(arrayOf(reply.remoteInput), this, results)
                            }
                            try { reply.action.actionIntent?.sendWithBal(context, intent) }
                            catch (e: Exception) { Log.w("NotificationReply", "Failed to send reply", e) }
                            replyText = ""
                            interactor.onFocusableRequested?.invoke(false)
                            onSent()
                        },
                    ),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(accent, CircleShape)
                        .indication(sendInteraction, LocalIndication.current),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, tint = onAccent, modifier = Modifier.size(14.dp))
                }
            }
            Spacer(Modifier.width(SpaceXs))
        }
    }
}
