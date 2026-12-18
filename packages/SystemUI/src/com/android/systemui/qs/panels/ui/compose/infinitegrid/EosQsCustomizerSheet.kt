/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.ui.compose.infinitegrid

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement.spacedBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.ui.LocalExpressiveGlassRepository
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.EosQsThemeCodec
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.qs.panels.shared.model.SavedQsTheme
import com.android.systemui.qs.panels.shared.model.TileSpan
import com.android.systemui.qs.panels.ui.compose.LocalEosQsThemeRepository
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.res.R
import kotlin.math.roundToInt

private enum class EosQsCustomizerTab(val labelRes: Int) {
    PRESET(R.string.eos_qs_tab_preset),
    GRID(R.string.eos_qs_tab_grid),
    TILES(R.string.eos_qs_tab_tiles),
    SLIDERS(R.string.eos_qs_tab_sliders),
}

private data class ShapeOption(val key: String, val labelRes: Int)

private val SHEET_ICON_SHAPES = listOf(
    ShapeOption("circle", R.string.eos_qs_shape_circle),
    ShapeOption("squircle", R.string.eos_qs_shape_squircle),
    ShapeOption("four_sided_cookie", R.string.eos_qs_shape_cookie4),
    ShapeOption("seven_sided_cookie", R.string.eos_qs_shape_cookie7),
    ShapeOption("cloudy", R.string.eos_qs_shape_cloudy),
    ShapeOption("arch", R.string.eos_qs_shape_arch),
)

/**
 * In-place Expressive QS Studio bottom customizer sheet hosted directly inside Edit Mode.
 * Supports Preset, Grid, Tiles, and Sliders customization without soft-IME focus traps.
 */
@Composable
fun EosQsCustomizerSheet(
    selectedTileSpec: TileSpec?,
    onResizeTile: (TileSpec, Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    selectedTileIsLarge: Boolean? = null,
    gridColumns: Int? = null,
    onPreserveSpanResize: ((TileSpec, Boolean) -> Unit)? = null,
) {
    val repo = LocalEosQsThemeRepository.current ?: EosQsThemeRepository.getOrNull()
    val themeSpec = if (repo != null) {
        repo.themeSpec.collectAsState().value
    } else {
        EosQsThemeSpec()
    }
    val savedThemes = if (repo != null) {
        repo.savedThemes.collectAsState().value
    } else {
        emptyList()
    }
    var activeTab by rememberSaveable { mutableStateOf(EosQsCustomizerTab.PRESET) }

    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("eos_qs_customizer_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.eos_qs_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                val closeDesc = stringResource(R.string.eos_qs_customize_close_desc)
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            role = Role.Button
                            contentDescription = closeDesc
                        },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Row(
                horizontalArrangement = spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .horizontalScroll(rememberScrollState()),
            ) {
                EosQsCustomizerTab.entries.forEach { tab ->
                    val isSelectedTab = activeTab == tab
                    FilterChip(
                        selected = isSelectedTab,
                        onClick = { activeTab = tab },
                        label = { Text(stringResource(tab.labelRes)) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics {
                                role = Role.Tab
                                selected = isSelectedTab
                            },
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            Column(
                verticalArrangement = spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                when (activeTab) {
                    EosQsCustomizerTab.PRESET -> PresetTabContent(
                        spec = themeSpec,
                        savedThemes = savedThemes,
                        repo = repo,
                    )
                    EosQsCustomizerTab.GRID -> GridTabContent(
                        spec = themeSpec,
                        selectedTileSpec = selectedTileSpec,
                        selectedTileIsLarge = selectedTileIsLarge,
                        gridColumns = gridColumns,
                        onResizeTile = onResizeTile,
                        onPreserveSpanResize = onPreserveSpanResize,
                        repo = repo,
                    )
                    EosQsCustomizerTab.TILES -> TilesTabContent(
                        spec = themeSpec,
                        repo = repo,
                    )
                    EosQsCustomizerTab.SLIDERS -> SlidersTabContent(
                        spec = themeSpec,
                        repo = repo,
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetTabContent(
    spec: EosQsThemeSpec,
    savedThemes: List<SavedQsTheme>,
    repo: EosQsThemeRepository?,
) {
    val resources = LocalResources.current
    var feedbackText by remember { mutableStateOf<String?>(null) }

    Row(
        horizontalArrangement = spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        EosQsPreset.entries.forEach { preset ->
            FilterChip(
                selected = spec.preset == preset,
                onClick = {
                    repo?.selectPreset(preset)
                    feedbackText = null
                },
                label = { Text(stringResource(presetLabelRes(preset))) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    val copiedMsg = stringResource(R.string.eos_qs_feedback_copied)
    val appliedMsg = stringResource(R.string.eos_qs_feedback_applied)
    val invalidMsg = stringResource(R.string.eos_qs_feedback_invalid)
    val resetMsg = stringResource(R.string.eos_qs_feedback_reset)
    val savedMsg = stringResource(R.string.eos_qs_feedback_saved)
    val limitMsg = stringResource(R.string.eos_qs_feedback_save_limit)
    val basePresetLabel = stringResource(presetLabelRes(spec.preset))

    Row(
        horizontalArrangement = spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        FilledTonalButton(
            onClick = {
                val ok = repo?.copyShareCodeToClipboard() == true
                feedbackText = if (ok) copiedMsg else invalidMsg
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(
                Icons.Rounded.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.eos_qs_action_copy_code))
        }
        OutlinedButton(
            onClick = {
                val res = repo?.pasteShareCodeFromClipboard()
                feedbackText = if (res == EosQsThemeRepository.PasteResult.APPLIED) {
                    appliedMsg
                } else {
                    invalidMsg
                }
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(
                Icons.Rounded.ContentPaste,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.eos_qs_action_paste_code))
        }
        OutlinedButton(
            onClick = {
                repo?.resetCurrentPreset()
                feedbackText = resetMsg
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(
                Icons.Rounded.RestartAlt,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.eos_qs_action_reset))
        }
    }

    if (feedbackText != null) {
        Text(
            text = feedbackText!!,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }

    Text(
        text = stringResource(R.string.eos_qs_saved_looks_title),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    FilledTonalButton(
        onClick = {
            if (savedThemes.size >= EosQsThemeCodec.MAX_SAVED_THEMES) {
                feedbackText = limitMsg
            } else {
                val existingLower = savedThemes.mapTo(HashSet()) { it.name.lowercase() }
                var candidate = ""
                for (index in 1..(EosQsThemeCodec.MAX_SAVED_THEMES + 1)) {
                    val attempt = resources.getString(
                        R.string.eos_qs_auto_look_name,
                        basePresetLabel,
                        index,
                    )
                    if (attempt.lowercase() !in existingLower) {
                        candidate = attempt
                        break
                    }
                }
                val clean = EosQsThemeCodec.sanitizeThemeName(candidate)
                if (clean != null && repo?.saveCurrentTheme(clean) == true) {
                    feedbackText = savedMsg
                }
            }
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(
            Icons.Rounded.BookmarkAdd,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.eos_qs_action_save_current_look))
    }

    if (savedThemes.isNotEmpty()) {
        Row(
            horizontalArrangement = spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            savedThemes.forEach { saved ->
                SavedLookChip(
                    theme = saved,
                    onApply = {
                        repo?.applySavedTheme(saved)
                        feedbackText = appliedMsg
                    },
                    onDelete = { repo?.deleteSavedTheme(saved.name) },
                )
            }
        }
    }
}

@Composable
private fun SavedLookChip(
    theme: SavedQsTheme,
    onApply: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, end = 2.dp),
        ) {
            FilledTonalButton(
                onClick = onApply,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(theme.name)
            }
            val deleteDesc = stringResource(R.string.eos_qs_delete_look_desc, theme.name)
            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = deleteDesc },
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun GridTabContent(
    spec: EosQsThemeSpec,
    selectedTileSpec: TileSpec?,
    selectedTileIsLarge: Boolean?,
    gridColumns: Int?,
    onResizeTile: (TileSpec, Boolean) -> Unit,
    onPreserveSpanResize: ((TileSpec, Boolean) -> Unit)?,
    repo: EosQsThemeRepository?,
) {
    Text(
        text = stringResource(R.string.eos_qs_columns_label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        horizontalArrangement = spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        FilterChip(
            selected = spec.columnsOverride == null,
            onClick = { repo?.clearColumnsOverride() },
            label = { Text(stringResource(R.string.eos_qs_columns_auto)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        (EosQsThemeSpec.MIN_COLUMNS..EosQsThemeSpec.MAX_COLUMNS).forEach { cols ->
            FilterChip(
                selected = spec.columnsOverride == cols,
                onClick = {
                    repo?.updateSpecNow(markCustomChrome = false) {
                        it.copy(columnsOverride = cols)
                    }
                },
                label = { Text(cols.toString()) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.eos_qs_tile_height_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(R.string.eos_qs_dp_value, spec.tileHeightDp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    val tileHeightLabel = stringResource(R.string.eos_qs_tile_height_label)
    val tileHeightValue = stringResource(R.string.eos_qs_dp_value, spec.tileHeightDp)
    Slider(
        value = spec.tileHeightDp.toFloat(),
        onValueChange = { raw ->
            val rounded = raw.roundToInt()
            repo?.updateSpec { it.copy(tileHeightDp = rounded) }
        },
        valueRange = EosQsThemeSpec.MIN_TILE_HEIGHT_DP.toFloat()..
            EosQsThemeSpec.MAX_TILE_HEIGHT_DP.toFloat(),
        modifier = Modifier.semantics {
            contentDescription = tileHeightLabel
            stateDescription = tileHeightValue
        },
    )

    Text(
        text = stringResource(R.string.eos_qs_tile_span_label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (selectedTileSpec == null) {
        Text(
            text = stringResource(R.string.eos_qs_tile_span_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        val curCols = spec.columnsOverride ?: gridColumns ?: EosQsThemeSpec.DEFAULT_COLUMNS
        val curSpan = spec.spanFor(selectedTileSpec.spec, curCols)
        val is2x2 = curSpan?.height == 2
        val is2x1 = !is2x2 &&
            (curSpan?.width == 2 || (curSpan == null && selectedTileIsLarge == true))
        val is1x1 = !is2x2 && !is2x1
        Row(horizontalArrangement = spacedBy(8.dp)) {
            FilterChip(
                selected = is1x1,
                onClick = {
                    repo?.clearTileSpan(selectedTileSpec.spec)
                    onResizeTile(selectedTileSpec, true)
                },
                label = { Text(stringResource(R.string.eos_qs_span_1x1)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = is2x1,
                onClick = {
                    repo?.clearTileSpan(selectedTileSpec.spec)
                    onResizeTile(selectedTileSpec, false)
                },
                label = { Text(stringResource(R.string.eos_qs_span_2x1)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
            FilterChip(
                selected = is2x2,
                onClick = {
                    val clamped = TileSpan(2, 2).clamped(curCols)
                    repo?.updateSpecNow(markCustomChrome = false) { cur ->
                        val updated = LinkedHashMap(cur.tileSpans)
                        updated[selectedTileSpec.spec] = clamped
                        cur.copy(tileSpans = updated)
                    }
                    (onPreserveSpanResize ?: onResizeTile).invoke(selectedTileSpec, false)
                },
                label = { Text(stringResource(R.string.eos_qs_span_2x2)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    SwitchSettingRow(
        label = stringResource(R.string.eos_qs_volume_slider_switch),
        checked = spec.showVolumeSlider,
        onCheckedChange = { checked ->
            repo?.updateSpecNow(markCustomChrome = false) {
                it.copy(showVolumeSlider = checked)
            }
        },
    )
}

@Composable
private fun TilesTabContent(
    spec: EosQsThemeSpec,
    repo: EosQsThemeRepository?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.eos_qs_active_corner_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(R.string.eos_qs_percent_value, spec.activeCornerPercent),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    val activeCornerLabel = stringResource(R.string.eos_qs_active_corner_label)
    val activeCornerValue = stringResource(R.string.eos_qs_percent_value, spec.activeCornerPercent)
    Slider(
        value = spec.activeCornerPercent.toFloat(),
        onValueChange = { raw ->
            val rounded = raw.roundToInt()
            repo?.updateSpec { it.copy(activeCornerPercent = rounded) }
        },
        valueRange = 0f..EosQsThemeSpec.MAX_CORNER_PERCENT.toFloat(),
        modifier = Modifier.semantics {
            contentDescription = activeCornerLabel
            stateDescription = activeCornerValue
        },
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.eos_qs_inactive_corner_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(R.string.eos_qs_percent_value, spec.inactiveCornerPercent),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    val inactiveCornerLabel = stringResource(R.string.eos_qs_inactive_corner_label)
    val inactiveCornerValue = stringResource(
        R.string.eos_qs_percent_value,
        spec.inactiveCornerPercent,
    )
    Slider(
        value = spec.inactiveCornerPercent.toFloat(),
        onValueChange = { raw ->
            val rounded = raw.roundToInt()
            repo?.updateSpec { it.copy(inactiveCornerPercent = rounded) }
        },
        valueRange = 0f..EosQsThemeSpec.MAX_CORNER_PERCENT.toFloat(),
        modifier = Modifier.semantics {
            contentDescription = inactiveCornerLabel
            stateDescription = inactiveCornerValue
        },
    )

    Text(
        text = stringResource(R.string.eos_qs_fill_style_label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        horizontalArrangement = spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        val fills = listOf(
            QsFillStyle.SOLID_ACCENT to R.string.eos_qs_fill_solid,
            QsFillStyle.TONAL_CONTAINER to R.string.eos_qs_fill_tonal,
            QsFillStyle.OUTLINE to R.string.eos_qs_fill_outline,
            QsFillStyle.GLASS to R.string.eos_qs_fill_glass,
        )
        fills.forEach { (style, labelRes) ->
            FilterChip(
                selected = spec.fillStyle == style,
                onClick = { repo?.updateSpecNow { it.copy(fillStyle = style) } },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    if (spec.fillStyle == QsFillStyle.GLASS) {
        val glassRepo =
            LocalExpressiveGlassRepository.current ?: ExpressiveGlassRepository.getOrNull()
        val glassSpec = if (glassRepo != null) {
            glassRepo.spec.collectAsState().value
        } else {
            null
        }
        val blurBlocked = glassSpec == null ||
            !glassSpec.windowBlurAllowed ||
            glassSpec.batterySaverActive ||
            glassSpec.pureBlackDarkActive ||
            glassSpec.highContrastActive
        if (blurBlocked) {
            Text(
                text = stringResource(R.string.eos_qs_glass_fallback_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    Text(
        text = stringResource(R.string.eos_qs_icon_shape_label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        horizontalArrangement = spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        SHEET_ICON_SHAPES.forEach { option ->
            FilterChip(
                selected = spec.iconShapeKey == option.key,
                onClick = { repo?.updateSpecNow { it.copy(iconShapeKey = option.key) } },
                leadingIcon = { IconShapeGlyph(option.key) },
                label = { Text(stringResource(option.labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }

    Text(
        text = stringResource(R.string.eos_qs_label_mode_label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        horizontalArrangement = spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        val labels = listOf(
            QsLabelMode.INSIDE to R.string.eos_qs_label_inside,
            QsLabelMode.BELOW to R.string.eos_qs_label_below,
            QsLabelMode.HIDDEN to R.string.eos_qs_label_hidden,
        )
        labels.forEach { (mode, labelRes) ->
            FilterChip(
                selected = spec.labelMode == mode,
                onClick = { repo?.updateSpecNow { it.copy(labelMode = mode) } },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
private fun SlidersTabContent(
    spec: EosQsThemeSpec,
    repo: EosQsThemeRepository?,
) {
    Text(
        text = stringResource(R.string.eos_qs_brightness_position_label),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = spacedBy(8.dp)) {
        FilterChip(
            selected = spec.brightnessSliderAtTop,
            onClick = {
                repo?.updateSpecNow(markCustomChrome = false) {
                    it.copy(brightnessSliderAtTop = true)
                }
            },
            label = { Text(stringResource(R.string.eos_qs_position_top)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        FilterChip(
            selected = !spec.brightnessSliderAtTop,
            onClick = {
                repo?.updateSpecNow(markCustomChrome = false) {
                    it.copy(brightnessSliderAtTop = false)
                }
            },
            label = { Text(stringResource(R.string.eos_qs_position_bottom)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
    }

    SwitchSettingRow(
        label = stringResource(R.string.eos_qs_volume_slider_switch),
        checked = spec.showVolumeSlider,
        onCheckedChange = { checked ->
            repo?.updateSpecNow(markCustomChrome = false) {
                it.copy(showVolumeSlider = checked)
            }
        },
    )
}

@Composable
private fun SwitchSettingRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun IconShapeGlyph(shapeKey: String) {
    val tint = MaterialTheme.colorScheme.onSurface
    val pathData = QSTileIconShapes.pathForKey(shapeKey)
    val basePath = remember(pathData) {
        PathParser().parsePathString(pathData).toPath()
    }
    val scaledPath = remember(basePath) { androidx.compose.ui.graphics.Path() }
    val matrix = remember { Matrix() }
    Canvas(modifier = Modifier.size(18.dp)) {
        matrix.reset()
        matrix.scale(size.width / 100f, size.height / 100f)
        scaledPath.reset()
        scaledPath.addPath(basePath)
        scaledPath.transform(matrix)
        drawPath(path = scaledPath, color = tint)
    }
}

private fun presetLabelRes(preset: EosQsPreset): Int =
    when (preset) {
        EosQsPreset.EXPRESSIVE -> R.string.eos_qs_preset_expressive
        EosQsPreset.CLASSIC -> R.string.eos_qs_preset_classic
        EosQsPreset.LIQUID_GLASS -> R.string.eos_qs_preset_liquid_glass
        EosQsPreset.BENTO -> R.string.eos_qs_preset_bento
        EosQsPreset.BLUEPRINT -> R.string.eos_qs_preset_blueprint
        EosQsPreset.SOFT_TONAL -> R.string.eos_qs_preset_soft_tonal
    }
