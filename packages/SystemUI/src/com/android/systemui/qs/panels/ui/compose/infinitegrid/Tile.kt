/*
 * Copyright (C) 2024 The Android Open Source Project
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

@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3ExpressiveApi::class)

package com.android.systemui.qs.panels.ui.compose.infinitegrid

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Resources
import android.database.ContentObserver
import android.os.Trace
import android.os.UserHandle
import android.provider.Settings
import android.service.quicksettings.Tile.STATE_ACTIVE
import android.service.quicksettings.Tile.STATE_INACTIVE
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.trace
import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.compose.animation.Expandable
import com.android.compose.animation.bounceable
import com.android.compose.animation.rememberExpandableController
import com.android.compose.animation.scene.ContentScope
import com.android.compose.modifiers.thenIf
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.mechanics.compose.modifier.verticalFadeContentReveal
import com.android.mechanics.compose.modifier.verticalTactileSurfaceReveal
import com.android.mechanics.effects.VerticalTactileSurfaceRevealEffect
import com.android.systemui.Flags
import com.android.systemui.animation.Expandable
import com.android.systemui.animation.TransitionAnimator.Companion.dynamicTargetResolutionEnabled
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.common.ui.compose.gestures.handleMouseClick
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.LocalExpressiveGlassRepository
import com.android.systemui.eos.glass.ui.expressiveGlass
import com.android.systemui.eos.glass.ui.resolveQsTileGlassColor
import android.graphics.Color as AndroidColor
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import com.android.systemui.qs.panels.shared.model.EosQsColorTokens
import com.android.systemui.qs.panels.shared.model.EosQsPaletteSpec
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.qs.panels.ui.compose.rememberEosQsThemeSpec
import com.android.systemui.gradient.diagonal
import com.android.systemui.gradient.rememberGradientColors
import com.android.systemui.gradient.rememberGradientEnabled
import com.android.systemui.haptics.msdl.qs.TileHapticsViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.qs.flags.QsDetailedView
import com.android.systemui.qs.panels.ui.compose.BounceableInfo
import com.android.systemui.qs.panels.ui.compose.Tooltip
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.ActiveIconCornerRadius
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.ActiveTileCornerRadius
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.InactiveIconCornerRadius
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.InactiveTileCornerRadius
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.TileHeight
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.longPressLabelMoreDetails
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.longPressLabelSettings
import com.android.systemui.qs.panels.ui.viewmodel.AccessibilityUiState
import com.android.systemui.qs.panels.ui.viewmodel.DetailsViewModel
import com.android.systemui.qs.panels.ui.viewmodel.IconProvider
import com.android.systemui.qs.panels.ui.viewmodel.TileUiState
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.panels.ui.viewmodel.toIconProvider
import com.android.systemui.qs.panels.ui.viewmodel.toUiState
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.qs.tunable.qsTileRevealTunableAsState
import com.android.systemui.res.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import platform.test.motion.compose.values.MotionTestValueKey
import platform.test.motion.compose.values.motionTestValues
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private val TileViewModel.traceName
    get() = spec.toString().takeLast(Trace.MAX_SECTION_NAME_LEN)

/**
 * This composable function is responsible for rendering a tile based on the provided
 * [TileViewModel]. It handles different states of the tile (e.g., available, unavailable),
 * interactions (click, long click), and visual styles (icon only or large tile).
 *
 * @param tile The [TileViewModel] containing the data and logic for the tile.
 * @param iconOnly A boolean indicating whether to display only the icon of the tile or the full
 *   tile content (false for large tiles).
 * @param squishiness The float value representing the current squishiness factor of the tile, used
 *   for animations.
 * @param coroutineScope The [CoroutineScope] to launch coroutines for animations.
 * @param tileHapticsViewModelFactory A factory for creating a [TileHapticsViewModel] instance, used
 *   for haptic feedback.
 * @param modifier An optional [Modifier] to be applied to the root composable of the tile.
 * @param isVisible Whether the tile is currently visible. Defaults to true.
 * @param requestToggleTextFeedback A lambda function that is invoked when a toggleable icon only
 *   tile is clicked, used to request the feedback text.
 * @param detailsViewModel An optional [DetailsViewModel] used to handle navigation to a detailed
 *   view when a tile is clicked, if applicable.
 * @param enableRevealEffect If `true`, the tiles will animate using the reveal animation.
 */
private data class TileColorBundle(
    val colors: TileColors,
    val borderColor: Color?,
    val borderWidth: Dp,
    val iconBadgeColor: Color?,
)

@VisibleForTesting
@Composable
internal fun rememberEosAnimatedTileShape(
    targetCorner: Dp,
    animatorsEnabled: Boolean,
): Pair<Shape, State<Dp>> {
    val motionScheme = MaterialTheme.motionScheme
    val cornerState = animateDpAsState(
        targetValue = targetCorner,
        animationSpec = if (animatorsEnabled) motionScheme.defaultSpatialSpec() else snap(),
        label = "EosQsTileCorner",
    )
    val shape = remember(cornerState) {
        val corner = object : CornerSize {
            override fun toPx(shapeSize: Size, density: Density): Float =
                with(density) { cornerState.value.toPx() }
        }
        RoundedCornerShape(corner)
    }
    return shape to cornerState
}

@Composable
fun ContentScope.Tile(
    tile: TileViewModel,
    iconOnly: Boolean,
    squishiness: () -> Float,
    coroutineScope: CoroutineScope,
    bounceableInfo: BounceableInfo,
    tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
    modifier: Modifier = Modifier,
    isVisible: () -> Boolean = { true },
    requestToggleTextFeedback: (TileSpec) -> Unit = {},
    detailsViewModel: DetailsViewModel?,
    enableRevealEffect: Boolean = false,
    heightSpan: Int = 1,
    themeSpecOverride: EosQsThemeSpec? = null,
    glassSpecOverride: ExpressiveGlassSpec? = null,
    glassRepoOverride: ExpressiveGlassRepository? = null,
) {
    trace(tile.traceName) {
        val currentBounceableInfo by rememberUpdatedState(bounceableInfo)
        val resources = resources()

        /*
         * Use produce state because [QSTile.State] doesn't have well defined equals (due to
         * inheritance). This way, even if tile.state changes, uiState may not change and lead to
         * recomposition.
         */
        val uiState by
            produceState(tile.currentState.toUiState(resources), tile, resources) {
                tile.state.collect { value = it.toUiState(resources) }
            }
        val isClickable = uiState.handlesMainClick

        val icon by
            produceState(tile.currentState.toIconProvider(), tile) {
                tile.state.collect { value = it.toIconProvider() }
            }

        val themeSpec = themeSpecOverride ?: rememberEosQsThemeSpec()
        val legacyClassicStyle = rememberQSPanelStyle()
        val legacyLabelHide = rememberQSTileLabelHide()
        val legacyIconShapeKey = rememberQSTileIconShapeKey()
        val shapeMode = rememberTileShapeMode()
        val isStockMode = themeSpec.isStockTileAppearance() && !legacyClassicStyle

        val classicStyle = legacyClassicStyle ||
            themeSpec.preset == EosQsPreset.CLASSIC ||
            themeSpec.labelMode == QsLabelMode.BELOW
        val labelHide = (classicStyle && legacyLabelHide) ||
            (!isStockMode && themeSpec.labelMode == QsLabelMode.HIDDEN)
        val iconShapeKey = if (!isStockMode ||
            themeSpec.iconShapeKey != QSTileIconShapes.DEFAULT_KEY
        ) {
            themeSpec.iconShapeKey
        } else {
            legacyIconShapeKey
        }

        val glassRepo = glassRepoOverride ?: LocalExpressiveGlassRepository.current
            ?: ExpressiveGlassRepository.getOrNull()
        val repoGlassSpec = glassSpecOverride ?: if (glassRepo != null) {
            glassRepo.spec.collectAsState().value
        } else {
            null
        }
        val effectiveGlassSpec = repoGlassSpec?.let { spec ->
            EosQsColorTokens.resolveEffectiveTileGlassSpec(
                repoSpec = spec,
                wantsTileGlass = !isStockMode && themeSpec.fillStyle == QsFillStyle.GLASS,
            )
        }
        val glassTilesActive = effectiveGlassSpec?.isSurfaceActive(GlassSurface.QS_TILES) == true
        val isLightTheme = !isSystemInDarkTheme()

        val tileGradient = rememberQSTileGradient()
        val isDualTarget = uiState.handlesToggleClick
        val isTallCard = heightSpan > 1 && !iconOnly && !classicStyle
        val stockColors = TileDefaults.getColorForState(uiState, iconOnly, tileGradient)

        val colors: TileColors
        val borderColor: Color?
        val borderWidth: Dp
        val iconBadgeColor: Color?
        if (isStockMode) {
            colors = stockColors
            borderColor = null
            borderWidth = 0.dp
            iconBadgeColor = null
        } else {
            val cs = MaterialTheme.colorScheme
            val acs = LocalAndroidColorScheme.current
            val pureBlack = repoGlassSpec?.pureBlackDarkActive == true
            val palette = remember(cs, acs, isLightTheme, pureBlack) {
                EosQsPaletteSpec(
                    primary = cs.primary.toArgb(),
                    onPrimary = cs.onPrimary.toArgb(),
                    primaryContainer = cs.primaryContainer.toArgb(),
                    onPrimaryContainer = cs.onPrimaryContainer.toArgb(),
                    secondaryContainer = cs.secondaryContainer.toArgb(),
                    onSecondaryContainer = cs.onSecondaryContainer.toArgb(),
                    surfaceBackdrop = if (pureBlack) {
                        AndroidColor.BLACK
                    } else {
                        cs.surface.toArgb()
                    },
                    surfaceEffect1 = acs.surfaceEffect1.toArgb(),
                    surfaceEffect2 = acs.surfaceEffect2.toArgb(),
                    surfaceContainerLow = cs.surfaceContainerLow.toArgb(),
                    surfaceContainerHigh = cs.surfaceContainerHigh.toArgb(),
                    onSurface = cs.onSurface.toArgb(),
                    onSurfaceVariant = cs.onSurfaceVariant.toArgb(),
                    outline = cs.outline.toArgb(),
                    outlineVariant = cs.outlineVariant.toArgb(),
                    isLightTheme = isLightTheme,
                    pureBlackDark = pureBlack,
                )
            }
            val isActive = uiState.visualState == STATE_ACTIVE
            val isUnavailable = uiState.visualState != STATE_ACTIVE &&
                uiState.visualState != STATE_INACTIVE
            val isGlassShaderActive = glassTilesActive
            val resolvedBundle = remember(
                palette,
                themeSpec.preset,
                themeSpec.fillStyle,
                isActive,
                isUnavailable,
                isDualTarget,
                iconOnly,
                isGlassShaderActive,
                tileGradient,
            ) {
                val resolved = EosQsColorTokens.resolveArgb(
                    palette = palette,
                    spec = themeSpec,
                    isActive = isActive,
                    isUnavailable = isUnavailable,
                    isDualTarget = isDualTarget,
                    iconOnly = iconOnly,
                    isGlassShaderActive = isGlassShaderActive,
                )
                val useGrad = tileGradient != null &&
                    themeSpec.fillStyle == QsFillStyle.SOLID_ACCENT &&
                    isActive
                val tc = TileColors(
                    background = Color(resolved.background),
                    iconBackground = Color(resolved.iconBackground),
                    label = Color(resolved.label),
                    secondaryLabel = Color(resolved.secondaryLabel),
                    icon = Color(resolved.icon),
                    outline = Color(resolved.outline),
                    classicLabel = Color(resolved.classicLabel),
                    classicSecondaryLabel = Color(resolved.classicSecondaryLabel),
                    backgroundGradient = if (useGrad) tileGradient else null,
                )
                TileColorBundle(
                    colors = tc,
                    borderColor = resolved.border?.let { Color(it) },
                    borderWidth = resolved.borderWidthDp.dp,
                    iconBadgeColor = Color(resolved.iconBadgeBackground),
                )
            }
            colors = resolvedBundle.colors
            borderColor = resolvedBundle.borderColor
            borderWidth = resolvedBundle.borderWidth
            iconBadgeColor = resolvedBundle.iconBadgeColor
        }

        val hapticsViewModel: TileHapticsViewModel? =
            if (rememberTileHaptic()) {
                rememberViewModel(traceName = "TileHapticsViewModel") {
                    tileHapticsViewModelFactory.create(tile)
                }
            } else {
                null
            }

        val rowSpacing = dimensionResource(R.dimen.qs_tile_margin_vertical)
        val baseTileHeight = if (isStockMode) {
            CommonTileDefaults.TileHeight
        } else {
            themeSpec.tileHeightDp.dp
        }
        val tileHeight = when {
            classicStyle && !labelHide -> baseTileHeight + 32.dp
            classicStyle -> baseTileHeight
            heightSpan > 1 -> (baseTileHeight * heightSpan) + (rowSpacing * (heightSpan - 1))
            else -> baseTileHeight
        }

        val animationStyle = rememberQSTileAnimationStyle()
        val wantCircle = isStockMode && shapeMode == 4 && iconOnly
        val motionScheme = MaterialTheme.motionScheme
        val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()
        val eosCornerState: State<Dp>?
        val tileShape: Shape
        if (isStockMode) {
            eosCornerState = null
            tileShape = if (wantCircle && !classicStyle) {
                CircleShape
            } else {
                TileDefaults.animateTileShapeAsState(uiState, shapeMode).value
            }
        } else {
            val pct = if (uiState.visualState == STATE_ACTIVE) {
                themeSpec.activeCornerPercent
            } else {
                themeSpec.inactiveCornerPercent
            }
            val targetCorner = (baseTileHeight * (pct / 100f)).coerceIn(0.dp, baseTileHeight / 2f)
            val (animatedShape, cornerState) = rememberEosAnimatedTileShape(
                targetCorner = targetCorner,
                animatorsEnabled = animatorsEnabled,
            )
            eosCornerState = cornerState
            tileShape = animatedShape
        }
        val animatedColorState =
            animateColorAsState(
                targetValue = colors.background,
                animationSpec =
                    if (animatorsEnabled) motionScheme.defaultEffectsSpec() else snap(),
                label = "QSTileBackgroundColor",
            )
        val animatedBorderState =
            animateColorAsState(
                targetValue = borderColor ?: Color.Transparent,
                animationSpec =
                    if (animatorsEnabled) motionScheme.defaultEffectsSpec() else snap(),
                label = "EosQsTileBorderColor",
            )
        val interactionSource = remember { MutableInteractionSource() }

        // Bounce the tile's container if it is toggleable and is not a large
        // dual target tile. These don't toggle on main click.
        val bounceContainer = uiState.isToggleable && (iconOnly || !isDualTarget)

        val surfaceRevealModifier: Modifier
        val contentRevealModifier: Modifier
        if (enableRevealEffect) {
            val animatedCornerRadius by
                animateDpAsState(
                    targetValue = TileDefaults.tileRadius(uiState),
                    animationSpec =
                        if (animatorsEnabled) motionScheme.defaultSpatialSpec() else snap(),
                    label = "QSTileRevealCornerRadius",
                )

            val tunable by qsTileRevealTunableAsState()
            surfaceRevealModifier =
                Modifier.verticalTactileSurfaceReveal(
                    effectSpec =
                        remember(tunable) {
                            VerticalTactileSurfaceRevealEffect(
                                maxCornerSize = { animatedCornerRadius },
                                guaranteeDistance = tunable.guaranteeDistanceDp.dp,
                                phase1HeightMin = tunable.phase1HeightMinDp.dp,
                                phase1MarginX = tunable.phase1MarginXDp.dp,
                                phase1FractionalInput = tunable.phase1FractionalInput,
                                phase2HeightPercentStart = tunable.phase2HeightPercentStart,
                                phase2FractionalInput = tunable.phase2FractionalInput,
                            )
                        },
                    label = tile.traceName,
                )

            contentRevealModifier = Modifier.verticalFadeContentReveal(label = tile.traceName)
        } else {
            surfaceRevealModifier = Modifier
            contentRevealModifier = Modifier
        }

        val outerShape = if (wantCircle && !classicStyle) RoundedCornerShape(0.dp) else tileShape
        val includeIconContrast = !(isDualTarget && !iconOnly)
        val steadyGlassColor = remember(
            colors.background,
            colors.label,
            colors.secondaryLabel,
            colors.icon,
            glassTilesActive,
            effectiveGlassSpec,
            includeIconContrast,
        ) {
            if (glassTilesActive && effectiveGlassSpec != null) {
                resolveQsTileGlassColor(
                    baseColor = colors.background,
                    labelColor = colors.label,
                    secondaryLabelColor = colors.secondaryLabel,
                    iconColor = colors.icon,
                    spec = effectiveGlassSpec,
                    includeIconContrast = includeIconContrast,
                )
            } else {
                colors.background
            }
        }
        val outerColor: () -> Color =
            if (wantCircle || classicStyle) {
                { Color.Transparent }
            } else {
                {
                    val curColor = animatedColorState.value
                    if (curColor == colors.background) {
                        steadyGlassColor
                    } else if (glassTilesActive && effectiveGlassSpec != null) {
                        resolveQsTileGlassColor(
                            baseColor = curColor,
                            labelColor = colors.label,
                            secondaryLabelColor = colors.secondaryLabel,
                            iconColor = colors.icon,
                            spec = effectiveGlassSpec,
                            includeIconContrast = includeIconContrast,
                        )
                    } else {
                        curColor
                    }
                }
            }
        val outlineStrokeModifier = if (borderColor != null && borderWidth > 0.dp) {
            Modifier.drawWithCache {
                val strokePx = borderWidth.toPx()
                val halfStroke = strokePx / 2f
                val stroke = Stroke(width = strokePx)
                val topLeft = Offset(halfStroke, halfStroke)
                val insetSize = Size(
                    (size.width - strokePx).coerceAtLeast(0f),
                    (size.height - strokePx).coerceAtLeast(0f),
                )
                onDrawWithContent {
                    drawContent()
                    val rawCornerPx = eosCornerState?.value?.toPx() ?: (size.height / 2f)
                    val maxRadius = (minOf(size.width, size.height) / 2f - halfStroke)
                        .coerceAtLeast(0f)
                    val radius = (rawCornerPx - halfStroke).coerceIn(0f, maxRadius)
                    drawRoundRect(
                        color = animatedBorderState.value,
                        topLeft = topLeft,
                        size = insetSize,
                        cornerRadius = CornerRadius(radius, radius),
                        style = stroke,
                    )
                }
            }
        } else {
            Modifier
        }
        val focusBorderColor = MaterialTheme.colorScheme.secondary

        val expandable =
            if (dynamicTargetResolutionEnabled()) tile.expandable
            else remember { Expandable.empty() }
        Tooltip(
            text = uiState.label,
            modifier = modifier,
            enabled = Flags.enableQsTileTooltips(),
        ) { modifier ->
            TileExpandable(
                expandable = expandable,
                color = outerColor,
                shape = outerShape,
                squishiness = squishiness,
                hapticsViewModel = hapticsViewModel,
                classicStyle = classicStyle,
                modifier =
                    modifier
                        .then(surfaceRevealModifier)
                        .thenIf(!wantCircle) {
                            Modifier.indication(
                                interactionSource = interactionSource,
                                indication =
                                    ripple(
                                        focusRingShape = outerShape,
                                        enablePressIndication = false,
                                        enableHoverIndication = false,
                                        enableDragIndication = false,
                                    ),
                            )
                        }
                        .sysuiResTag("tile_expandable")
                        .fillMaxWidth()
                        .thenIf(classicStyle && !labelHide) { Modifier.heightIn(min = tileHeight) }
                        .thenIf(!classicStyle || labelHide) { Modifier.height(tileHeight) }
                        .tileToggleAnimation(animationStyle, uiState.visualState)
                        .bounceable(
                            currentBounceableInfo.bounceable,
                            currentBounceableInfo.previousTile,
                            currentBounceableInfo.nextTile,
                            orientation = Orientation.Horizontal,
                            bounceEnd = currentBounceableInfo.bounceEnd,
                            interactionSource = interactionSource.takeIf { bounceContainer },
                        ),
            ) { expandable ->
                // Use main click on long press for small, available dual target tiles.
                // Open settings otherwise.
                val useLongClickToSettings = !(iconOnly && isDualTarget && isClickable)
                val longClick: (() -> Unit)? =
                    {
                            hapticsViewModel?.setTileInteractionState(
                                TileHapticsViewModel.TileInteractionState.LONG_CLICKED
                            )

                            if (useLongClickToSettings) {
                                tile.settingsClick(expandable)
                            } else {
                                val hasDetails =
                                    QsDetailedView.isEnabled &&
                                        detailsViewModel?.onTileClicked(tile.spec) == true
                                if (!hasDetails) {
                                    tile.mainClick(expandable)
                                }
                            }
                        }
                        .takeIf { !useLongClickToSettings || uiState.handlesSettingsClick }

                val isTileEnabled = isClickable || longClick != null
                // Bounce the tile's container if it is toggleable and is not a large
                // dual target tile. These don't toggle on main click.
                val bounceContainer = uiState.isToggleable && (iconOnly || !isDualTarget)
                val click: (() -> Unit)? =
                    onClick@{
                            if (!isClickable) return@onClick

                            if (iconOnly && isDualTarget) {
                                tile.toggleClick()
                            } else {
                                val hasDetails =
                                    QsDetailedView.isEnabled &&
                                        detailsViewModel?.onTileClicked(tile.spec) == true
                                if (hasDetails) return@onClick

                                // For those tile's who doesn't have a detailed view, process with
                                // their `onClick` behavior.
                                tile.mainClick(expandable)
                            }

                            // Side effects of the click
                            hapticsViewModel?.setTileInteractionState(
                                TileHapticsViewModel.TileInteractionState.CLICKED
                            )

                            coroutineScope.launch {
                                // Bounce the content of the tile if we're not animating the
                                // container.
                                if (!bounceContainer) {
                                    currentBounceableInfo.bounceable.animateContentBounce(iconOnly)
                                }
                            }
                            if (uiState.isToggleable && iconOnly) {
                                // And show footer text feedback for icons
                                requestToggleTextFeedback(tile.spec)
                            }
                    }
                if (wantCircle || classicStyle) {
                    val classicIconShape = remember(iconShapeKey) {
                        QSTileIconShapes.shapeForKey(iconShapeKey)
                    }
                    val classicGlassMod = if (classicStyle && glassTilesActive) {
                        Modifier.expressiveGlass(
                            surface = GlassSurface.QS_TILES,
                            shape = classicIconShape,
                            repository = glassRepo,
                            isLightTheme = isLightTheme,
                            cornerRadiusFallbackPx = with(LocalDensity.current) {
                                (baseTileHeight * 0.35f).toPx()
                            },
                            specOverride = effectiveGlassSpec,
                        )
                    } else {
                        Modifier
                    }
                    Box(if (classicStyle) Modifier.fillMaxWidth() else Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .thenIf(classicStyle) {
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = tileHeight)
                                        .align(Alignment.TopCenter)
                                        .clip(RoundedCornerShape(16.dp))
                                }
                                .thenIf(!classicStyle) {
                                    Modifier
                                        .size(tileHeight)
                                        .align(Alignment.Center)
                                        .clip(CircleShape)
                                        .then(
                                            colors.backgroundGradient?.let {
                                                Modifier.background(it)
                                            } ?: Modifier.drawBehind {
                                                val cur = animatedColorState.value
                                                val fill = if (glassTilesActive &&
                                                    effectiveGlassSpec != null
                                                ) {
                                                    resolveQsTileGlassColor(
                                                        baseColor = cur,
                                                        labelColor = colors.label,
                                                        secondaryLabelColor =
                                                            colors.secondaryLabel,
                                                        iconColor = colors.icon,
                                                        spec = effectiveGlassSpec,
                                                        includeIconContrast = true,
                                                    )
                                                } else {
                                                    cur
                                                }
                                                drawRect(color = fill)
                                            }
                                        )
                                }
                                .then(
                                    if (!classicStyle && glassTilesActive) {
                                        Modifier.expressiveGlass(
                                            surface = GlassSurface.QS_TILES,
                                            shape = CircleShape,
                                            repository = glassRepo,
                                            isLightTheme = isLightTheme,
                                            cornerRadiusFallbackPx = with(LocalDensity.current) {
                                                (baseTileHeight * 0.5f).toPx()
                                            },
                                            specOverride = effectiveGlassSpec,
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .tileCombinedClickable(
                                    onClick = { click?.invoke() ?: Unit },
                                    onLongClick = { longClick?.invoke() },
                                    accessibilityUiState = uiState.accessibilityUiState,
                                    interactionSource = interactionSource.takeIf { bounceContainer },
                                    iconOnly = true,
                                    isDualTarget = isDualTarget,
                                )
                                .tileTestTag(iconOnly),
                        ) {
                            val iconProvider: Context.() -> Icon = { getTileIcon(icon = icon) }
                            if (!classicStyle) {
                                SmallTileContent(
                                    iconProvider = iconProvider,
                                    color = colors.icon,
                                    modifier =
                                        Modifier.align(Alignment.Center).bounceScale {
                                            currentBounceableInfo.bounceable.iconBounceScale
                                        },
                                )
                            } else {
                                ClassicTileContent(
                                    label = uiState.label,
                                    secondaryLabel = uiState.secondaryLabel,
                                    iconProvider = iconProvider,
                                    iconShapeKey = iconShapeKey,
                                    colors = colors,
                                    labelHide = labelHide,
                                    iconBoxSize = baseTileHeight,
                                    fillColorProvider = if (glassTilesActive &&
                                        effectiveGlassSpec != null
                                    ) {
                                        { c ->
                                            resolveQsTileGlassColor(
                                                baseColor = c,
                                                labelColor = colors.label,
                                                secondaryLabelColor = colors.secondaryLabel,
                                                iconColor = colors.icon,
                                                spec = effectiveGlassSpec,
                                                includeIconContrast = true,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    borderColor = borderColor,
                                    borderWidth = borderWidth,
                                    glassOverlayModifier = classicGlassMod,
                                    modifier =
                                        Modifier.align(Alignment.TopCenter).bounceScale {
                                            currentBounceableInfo.bounceable.iconBounceScale
                                        },
                                )
                            }
                        }
                    }
                } else {
                    val tileGlassModifier = if (glassTilesActive) {
                        val localDensity = LocalDensity.current
                        val defaultFallbackPx = with(localDensity) {
                            (baseTileHeight * 0.5f).toPx()
                        }
                        val fallbackProvider = eosCornerState?.let { state ->
                            { with(localDensity) { state.value.toPx() } }
                        }
                        Modifier.expressiveGlass(
                            surface = GlassSurface.QS_TILES,
                            shape = tileShape,
                            repository = glassRepo,
                            isLightTheme = isLightTheme,
                            cornerRadiusFallbackPx = defaultFallbackPx,
                            specOverride = effectiveGlassSpec,
                            cornerRadiusFallbackProvider = fallbackProvider,
                        )
                    } else {
                        Modifier
                    }
                    TileContainer(
                        interactionSource = interactionSource.takeIf { bounceContainer },
                        onClick = click,
                        onLongClick = longClick,
                        accessibilityUiState = uiState.accessibilityUiState,
                        iconOnly = iconOnly,
                        isDualTarget = isDualTarget,
                        modifier = contentRevealModifier.then(outlineStrokeModifier),
                        enabled = isTileEnabled,
                        gradient = colors.backgroundGradient,
                        glassOverlayModifier = tileGlassModifier,
                        tileHeight = tileHeight,
                        hideLabels = labelHide,
                    ) {
                        val iconProvider: Context.() -> Icon = { getTileIcon(icon = icon) }
                        val customIconBacking = !isStockMode &&
                            iconShapeKey !in QSTileIconShapes.NO_BACKGROUND_KEYS &&
                            (
                                iconShapeKey != QSTileIconShapes.DEFAULT_KEY ||
                                    themeSpec.preset == EosQsPreset.BENTO ||
                                    themeSpec.preset == EosQsPreset.SOFT_TONAL
                                )
                        val customBadgeShape = if (customIconBacking ||
                            (
                                !isStockMode &&
                                    iconShapeKey != QSTileIconShapes.DEFAULT_KEY &&
                                    iconShapeKey !in QSTileIconShapes.NO_BACKGROUND_KEYS
                                )
                        ) {
                            remember(iconShapeKey) {
                                QSTileIconShapes.shapeForKey(iconShapeKey)
                            }
                        } else {
                            null
                        }
                        if (iconOnly) {
                            if (customIconBacking &&
                                customBadgeShape != null &&
                                iconBadgeColor != null
                            ) {
                                val animatedSmallBadge by animateColorAsState(
                                    targetValue = iconBadgeColor,
                                    animationSpec = if (animatorsEnabled) {
                                        motionScheme.defaultEffectsSpec()
                                    } else {
                                        snap()
                                    },
                                    label = "EosQsSmallIconBadge",
                                )
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .bounceScale {
                                            currentBounceableInfo.bounceable.iconBounceScale
                                        }
                                        .size(CommonTileDefaults.ToggleTargetSize)
                                        .clip(customBadgeShape)
                                        .drawBehind { drawRect(animatedSmallBadge) },
                                ) {
                                    SmallTileContent(
                                        iconProvider = iconProvider,
                                        color = colors.icon,
                                    )
                                }
                            } else {
                                SmallTileContent(
                                    iconProvider = iconProvider,
                                    color = colors.icon,
                                    modifier =
                                        Modifier.align(Alignment.Center).bounceScale {
                                            currentBounceableInfo.bounceable.iconBounceScale
                                        },
                                )
                            }
                        } else {
                            val iconShape by TileDefaults.animateIconShapeAsState(uiState, shapeMode)
                            val customIconShape = customBadgeShape ?: iconShape
                            val secondaryClick: (() -> Unit)? =
                                {
                                        hapticsViewModel?.setTileInteractionState(
                                            TileHapticsViewModel.TileInteractionState.CLICKED
                                        )
                                        tile.toggleClick()
                                    }
                                    .takeIf { isDualTarget }
                            LargeTileContent(
                                label = uiState.label,
                                secondaryLabel = uiState.secondaryLabel,
                                iconProvider = iconProvider,
                                sideDrawable = uiState.sideDrawable,
                                colors = colors,
                                iconShape = iconShape,
                                iconBackingShape = customIconShape,
                                hasCustomIconShape = customIconBacking,
                                iconBadgeColor = iconBadgeColor,
                                hideLabels = labelHide,
                                isTallCard = isTallCard,
                                toggleClick = secondaryClick,
                                onLongClick = longClick,
                                accessibilityUiState = uiState.accessibilityUiState,
                                squishiness = squishiness,
                                isVisible = isVisible,
                                textScale = { currentBounceableInfo.bounceable.textBounceScale },
                                modifier =
                                    Modifier.largeTilePadding(
                                        isDualTarget = uiState.handlesSettingsClick,
                                        isTallCard = isTallCard,
                                        hasCustomIconShape = customIconBacking,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TileExpandable(
    expandable: Expandable,
    color: () -> Color,
    shape: Shape,
    squishiness: () -> Float,
    hapticsViewModel: TileHapticsViewModel?,
    classicStyle: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (Expandable) -> Unit,
) {
    Expandable(
        expandable = expandable,
        controller = rememberExpandableController(color = color, shape = shape),
        modifier =
            modifier
                .motionTestValues { squishiness() exportAs TileMotionTestKeys.Squishness }
                .verticalSquish(squishiness)
                .thenIf(!classicStyle) {
                    Modifier
                        .clip(shape)
                },
        useModifierBasedImplementation = true,
    ) {
        content(hapticsViewModel?.createStateAwareExpandable(it) ?: it)
    }
}

@Composable
fun TileContainer(
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    accessibilityUiState: AccessibilityUiState,
    iconOnly: Boolean,
    isDualTarget: Boolean,
    interactionSource: MutableInteractionSource?,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.Center,
    enabled: Boolean = true,
    gradient: Brush? = null,
    glassOverlayModifier: Modifier = Modifier,
    tileHeight: Dp = TileHeight,
    hideLabels: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier =
            modifier
                .height(tileHeight)
                .fillMaxWidth()
                .thenIf(gradient != null && (!isDualTarget || iconOnly)) {
                    Modifier.drawBehind { drawRect(brush = gradient!!) }
                }
                .then(glassOverlayModifier)
                .tileCombinedClickable(
                    onClick = onClick ?: {},
                    onLongClick = onLongClick,
                    accessibilityUiState = accessibilityUiState,
                    iconOnly = iconOnly,
                    isDualTarget = isDualTarget,
                    interactionSource = interactionSource,
                    enabled = enabled,
                    hideLabels = hideLabels,
                )
                .tileTestTag(iconOnly),
        contentAlignment = contentAlignment,
        content = content,
    )
}

@Composable
fun SmallStaticTile(
    uiState: TileUiState,
    iconProvider: IconProvider,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
) {
    val shapeMode = rememberTileShapeMode()

    val colors =
        TileDefaults.getColorForState(
            uiState = uiState,
            iconOnly = true,
            gradient = rememberQSTileGradient(),
        )

    Box(
        modifier
            .clip(TileDefaults.animateTileShapeAsState(uiState, shapeMode).value)
            .then(
                colors.backgroundGradient?.let { Modifier.background(it) }
                    ?: Modifier.background(colors.background)
            )
            .size(TileHeight)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SmallTileContent(
            iconProvider = { getTileIcon(icon = iconProvider) },
            color = colors.icon,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

@Composable
fun LargeStaticTile(
    uiState: TileUiState,
    iconProvider: IconProvider,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
) {
    val shapeMode = rememberTileShapeMode()

    val colors =
        TileDefaults.getColorForState(
            uiState = uiState,
            iconOnly = false,
            gradient = rememberQSTileGradient(),
        )

    Box(
        modifier
            .clip(TileDefaults.animateTileShapeAsState(uiState, shapeMode).value)
            .then(
                colors.backgroundGradient?.let { Modifier.background(it) }
                    ?: Modifier.background(colors.background)
            )
            .height(TileHeight)
            .clickable(onClick = onClick)
            .largeTilePadding(),
        contentAlignment = Alignment.Center,
    ) {
        LargeTileContent(
            label = uiState.label,
            secondaryLabel = "",
            iconProvider = { getTileIcon(icon = iconProvider) },
            sideDrawable = null,
            colors = colors,
            squishiness = { 1f },
        )
    }
}

private fun Context.getTileIcon(icon: IconProvider): Icon {
    return icon.icon?.let {
        when (it) {
            is QSTileImpl.ResourceIcon -> Icon.Resource(it.resId, null)
            is QSTileImpl.DrawableIconWithRes ->
                Icon.Loaded(it.getDrawable(this), null, it.resourceId.takeIf { id -> id != 0 })
            else -> Icon.Loaded(it.getDrawable(this), null)
        }
    } ?: Icon.Resource(R.drawable.ic_error_outline, null)
}

fun tileHorizontalArrangement(): Arrangement.Horizontal {
    return spacedBy(space = CommonTileDefaults.TileArrangementPadding, alignment = Alignment.Start)
}

@Composable
fun Modifier.tileCombinedClickable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    accessibilityUiState: AccessibilityUiState,
    interactionSource: MutableInteractionSource?,
    iconOnly: Boolean,
    isDualTarget: Boolean,
    enabled: Boolean = true,
    hideLabels: Boolean = false,
): Modifier {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val currentEnabled by rememberUpdatedState(enabled)
    val longPressLabel =
        if (iconOnly && isDualTarget) longPressLabelMoreDetails() else longPressLabelSettings()

    return this.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick,
            onClickLabel = accessibilityUiState.clickLabel,
            onLongClickLabel = longPressLabel,
            hapticFeedbackEnabled = false, // Haptics handled separately
            interactionSource = interactionSource,
            enabled = enabled,
        )
        .thenIf(Flags.qsInterceptMouseClicks()) {
            Modifier.pointerInput(Unit) {
                handleMouseClick(
                    onPrimaryClick = {
                        if (currentEnabled) {
                            currentOnClick()
                        }
                    },
                    onSecondaryClick = {
                        if (currentEnabled) {
                            currentOnLongClick?.invoke()
                        }
                    },
                )
            }
        }
        .semantics {
            val accessibilityRole =
                if (iconOnly && isDualTarget) {
                    Role.Switch
                } else {
                    accessibilityUiState.accessibilityRole
                }
            if (accessibilityRole == Role.Switch) {
                accessibilityUiState.toggleableState?.let { toggleableState = it }
            }
            role = accessibilityRole
            stateDescription = accessibilityUiState.stateDescription
        }
        .thenIf(iconOnly || hideLabels) {
            Modifier.semantics { contentDescription = accessibilityUiState.contentDescription }
        }
}

internal object QsTileSettingsStore {
    private val lock = Any()
    @Volatile private var initialized = false
    private lateinit var appContext: Context
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _shapeMode = MutableStateFlow(0)
    private val _tileHaptic = MutableStateFlow(true)
    private val _classicStyle = MutableStateFlow(false)
    private val _labelHide = MutableStateFlow(false)
    private val _iconShapeKey = MutableStateFlow("circle")
    private val _animationStyle = MutableStateFlow(0)

    private fun readInt(key: String, default: Int): Int =
        try {
            Settings.System.getIntForUser(
                appContext.contentResolver,
                key,
                default,
                UserHandle.USER_CURRENT,
            )
        } catch (_: Throwable) {
            default
        }

    private fun readString(key: String, default: String): String =
        try {
            Settings.System.getStringForUser(
                appContext.contentResolver,
                key,
                UserHandle.USER_CURRENT,
            ) ?: default
        } catch (_: Throwable) {
            default
        }

    private fun refreshAll() {
        _shapeMode.value = readInt(Settings.System.QS_TILE_SHAPE, 0)
        _tileHaptic.value = readInt(Settings.System.QS_TILE_HAPTIC, 1) != 0
        _classicStyle.value = readInt(Settings.System.QS_PANEL_STYLE, 0) != 0
        _labelHide.value = readInt(Settings.System.QS_TILE_LABEL_HIDE, 0) != 0
        _iconShapeKey.value = readString(Settings.System.QS_TILE_ICON_SHAPE, "circle")
        _animationStyle.value = readInt(Settings.System.QS_TILE_ANIMATION_STYLE, 0)
    }

    private fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            appContext = context.applicationContext ?: context
            refreshAll()
            val observer =
                object : ContentObserver(mainHandler) {
                    override fun onChange(selfChange: Boolean, uri: android.net.Uri?) {
                        when (uri?.lastPathSegment) {
                            Settings.System.QS_TILE_SHAPE ->
                                _shapeMode.value = readInt(Settings.System.QS_TILE_SHAPE, 0)
                            Settings.System.QS_TILE_HAPTIC ->
                                _tileHaptic.value = readInt(Settings.System.QS_TILE_HAPTIC, 1) != 0
                            Settings.System.QS_PANEL_STYLE ->
                                _classicStyle.value =
                                    readInt(Settings.System.QS_PANEL_STYLE, 0) != 0
                            Settings.System.QS_TILE_LABEL_HIDE ->
                                _labelHide.value =
                                    readInt(Settings.System.QS_TILE_LABEL_HIDE, 0) != 0
                            Settings.System.QS_TILE_ICON_SHAPE ->
                                _iconShapeKey.value =
                                    readString(Settings.System.QS_TILE_ICON_SHAPE, "circle")
                            Settings.System.QS_TILE_ANIMATION_STYLE ->
                                _animationStyle.value =
                                    readInt(Settings.System.QS_TILE_ANIMATION_STYLE, 0)
                            else -> refreshAll()
                        }
                    }
                }
            val resolver = appContext.contentResolver
            listOf(
                    Settings.System.QS_TILE_SHAPE,
                    Settings.System.QS_TILE_HAPTIC,
                    Settings.System.QS_PANEL_STYLE,
                    Settings.System.QS_TILE_LABEL_HIDE,
                    Settings.System.QS_TILE_ICON_SHAPE,
                    Settings.System.QS_TILE_ANIMATION_STYLE,
                )
                .forEach { key ->
                    runCatching {
                        resolver.registerContentObserver(
                            Settings.System.getUriFor(key),
                            false,
                            observer,
                            UserHandle.USER_ALL,
                        )
                    }
                }
            runCatching {
                appContext.registerReceiver(
                    object : BroadcastReceiver() {
                        override fun onReceive(c: Context?, intent: Intent?) {
                            refreshAll()
                        }
                    },
                    IntentFilter(Intent.ACTION_USER_SWITCHED),
                    Context.RECEIVER_NOT_EXPORTED,
                )
            }
            initialized = true
        }
    }

    fun shapeMode(context: Context): StateFlow<Int> {
        ensureInitialized(context)
        return _shapeMode.asStateFlow()
    }

    fun tileHaptic(context: Context): StateFlow<Boolean> {
        ensureInitialized(context)
        return _tileHaptic.asStateFlow()
    }

    fun classicStyle(context: Context): StateFlow<Boolean> {
        ensureInitialized(context)
        return _classicStyle.asStateFlow()
    }

    fun labelHide(context: Context): StateFlow<Boolean> {
        ensureInitialized(context)
        return _labelHide.asStateFlow()
    }

    fun iconShapeKey(context: Context): StateFlow<String> {
        ensureInitialized(context)
        return _iconShapeKey.asStateFlow()
    }

    fun animationStyle(context: Context): StateFlow<Int> {
        ensureInitialized(context)
        return _animationStyle.asStateFlow()
    }
}

@Composable
fun rememberTileShapeMode(): Int {
    val context = LocalContext.current
    val value by remember { QsTileSettingsStore.shapeMode(context) }.collectAsState()
    return value
}

@Composable
fun rememberTileHaptic(): Boolean {
    val context = LocalContext.current
    val value by remember { QsTileSettingsStore.tileHaptic(context) }.collectAsState()
    return value
}

@Composable
fun rememberQSTileGradient(): Brush? {
    val enabled = rememberGradientEnabled(Settings.System.QS_TILE_GRADIENT)
    val gradientColors = rememberGradientColors()
    return remember(enabled, gradientColors) {
        if (enabled) gradientColors.diagonal() else null
    }
}

@Composable
fun rememberQSPanelStyle(): Boolean {
    val context = LocalContext.current
    val value by remember { QsTileSettingsStore.classicStyle(context) }.collectAsState()
    return value
}

@Composable
fun rememberQSTileLabelHide(): Boolean {
    val context = LocalContext.current
    val value by remember { QsTileSettingsStore.labelHide(context) }.collectAsState()
    return value
}

@Composable
fun rememberQSTileIconShapeKey(): String {
    val context = LocalContext.current
    val value by remember { QsTileSettingsStore.iconShapeKey(context) }.collectAsState()
    return value
}

data class TileColors(
    val background: Color,
    val iconBackground: Color,
    val label: Color,
    val secondaryLabel: Color,
    val icon: Color,
    val outline: Color,
    val classicLabel: Color,
    val classicSecondaryLabel: Color,
    val backgroundGradient: Brush? = null,
)

@VisibleForTesting
object TileMotionTestKeys {
    val Squishness = MotionTestValueKey<Float>("tile_squishiness")
}

private object TileDefaults {
    /** An active tile uses the active color as background */
    @Composable
    @ReadOnlyComposable
    fun activeTileColors(gradient: Brush?): TileColors =
        TileColors(
            background = MaterialTheme.colorScheme.primary,
            iconBackground = MaterialTheme.colorScheme.primary,
            label = MaterialTheme.colorScheme.onPrimary,
            secondaryLabel = MaterialTheme.colorScheme.onPrimary,
            icon = MaterialTheme.colorScheme.onPrimary,
            outline = MaterialTheme.colorScheme.primary,
            classicLabel = MaterialTheme.colorScheme.onSurface,
            classicSecondaryLabel = MaterialTheme.colorScheme.onSurface,
            backgroundGradient = gradient,
        )

    /** An active tile with dual target only show the active color on the icon */
    @Composable
    @ReadOnlyComposable
    fun activeDualTargetTileColors(gradient: Brush?): TileColors =
        TileColors(
            background = LocalAndroidColorScheme.current.surfaceEffect1,
            iconBackground = MaterialTheme.colorScheme.primary,
            label = MaterialTheme.colorScheme.onSurface,
            secondaryLabel = MaterialTheme.colorScheme.onSurface,
            icon = MaterialTheme.colorScheme.onPrimary,
            outline = MaterialTheme.colorScheme.primary,
            classicLabel = MaterialTheme.colorScheme.onSurface.copy(alpha = .9f),
            classicSecondaryLabel = MaterialTheme.colorScheme.onSurface.copy(alpha = .8f),
            backgroundGradient = gradient,
        )

    @Composable
    @ReadOnlyComposable
    fun inactiveDualTargetTileColors(): TileColors =
        TileColors(
            background = LocalAndroidColorScheme.current.surfaceEffect1,
            iconBackground = LocalAndroidColorScheme.current.surfaceEffect2,
            label = MaterialTheme.colorScheme.onSurface,
            secondaryLabel = MaterialTheme.colorScheme.onSurface,
            icon = MaterialTheme.colorScheme.onSurface,
            outline = MaterialTheme.colorScheme.onSurface,
            classicLabel = MaterialTheme.colorScheme.onSurface.copy(alpha = .9f),
            classicSecondaryLabel = MaterialTheme.colorScheme.onSurface.copy(alpha = .8f),
        )

    @Composable
    @ReadOnlyComposable
    fun inactiveTileColors(): TileColors =
        TileColors(
            background = LocalAndroidColorScheme.current.surfaceEffect1,
            iconBackground = Color.Transparent,
            label = MaterialTheme.colorScheme.onSurface,
            secondaryLabel = MaterialTheme.colorScheme.onSurface,
            icon = MaterialTheme.colorScheme.onSurface,
            outline = MaterialTheme.colorScheme.onSurface,
            classicLabel = MaterialTheme.colorScheme.onSurface.copy(alpha = .9f),
            classicSecondaryLabel = MaterialTheme.colorScheme.onSurface.copy(alpha = .8f),
        )

    @Composable
    @ReadOnlyComposable
    fun unavailableTileColors(): TileColors {
        val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .42f)
        val primaryContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .65f)
        val secondaryContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f)
        return TileColors(
            background = surfaceColor,
            iconBackground = surfaceColor,
            label = primaryContentColor,
            secondaryLabel = secondaryContentColor,
            icon = primaryContentColor,
            outline = primaryContentColor,
            classicLabel = primaryContentColor,
            classicSecondaryLabel = secondaryContentColor,
        )
    }

    @Composable
    @ReadOnlyComposable
    fun getColorForState(
        uiState: TileUiState,
        iconOnly: Boolean,
        gradient: Brush? = null,
    ): TileColors {
        return when (uiState.visualState) {
            STATE_ACTIVE -> {
                if (uiState.handlesToggleClick && !iconOnly) {
                    activeDualTargetTileColors(gradient)
                } else {
                    activeTileColors(gradient)
                }
            }

            STATE_INACTIVE -> {
                if (uiState.handlesToggleClick && !iconOnly) {
                    inactiveDualTargetTileColors()
                } else {
                    inactiveTileColors()
                }
            }

            else -> unavailableTileColors()
        }
    }

    @Composable
    fun iconRadius(uiState: TileUiState): Dp {
        return when (uiState.visualState) {
            STATE_ACTIVE -> ActiveIconCornerRadius
            STATE_INACTIVE -> InactiveIconCornerRadius
            else -> InactiveIconCornerRadius
        }
    }

    @Composable
    fun tileRadius(uiState: TileUiState): Dp {
        return when (uiState.visualState) {
            STATE_ACTIVE -> ActiveTileCornerRadius
            STATE_INACTIVE -> InactiveTileCornerRadius
            else -> InactiveTileCornerRadius
        }
    }

    @Composable
    fun animateIconShapeAsState(uiState: TileUiState, shapeMode: Int): State<RoundedCornerShape> {
        return animateShapeAsState(
            targetValue = iconRadius(uiState),
            label = "QSTileIconCornerRadius",
            shapeMode = shapeMode,
        )
    }

    @Composable
    fun animateTileShapeAsState(uiState: TileUiState, shapeMode: Int): State<RoundedCornerShape> {
        return animateShapeAsState(
            targetValue = tileRadius(uiState),
            label = "QSTileCornerRadius",
            shapeMode = shapeMode,
        )
    }

    @Composable
    fun animateShapeAsState(targetValue: Dp, label: String, shapeMode: Int): State<RoundedCornerShape> {
        val motionScheme = MaterialTheme.motionScheme
        val animatedCornerRadius by animateDpAsState(
            targetValue = when (shapeMode) {
                    1 -> InactiveTileCornerRadius /* Circle-ish */
                    2 -> ActiveTileCornerRadius /* Rounded Square */
                    3 -> 0.dp /* Square */
                    4 -> InactiveTileCornerRadius /* Circle */
                    else -> targetValue
                 },
            animationSpec =
                if (ValueAnimator.areAnimatorsEnabled()) {
                    motionScheme.defaultSpatialSpec()
                } else {
                    snap()
                },
            label = label
        )

        return remember {
            val corner =
                object : CornerSize {
                    override fun toPx(shapeSize: Size, density: Density): Float {
                        return with(density) { animatedCornerRadius.toPx() }
                    }
                }
            mutableStateOf(RoundedCornerShape(corner))
        }
    }
}

/**
 * A composable function that returns the [Resources]. It will be recomposed when [Configuration]
 * gets updated.
 */
@Composable
@ReadOnlyComposable
private fun resources(): Resources {
    LocalConfiguration.current
    return LocalResources.current
}
