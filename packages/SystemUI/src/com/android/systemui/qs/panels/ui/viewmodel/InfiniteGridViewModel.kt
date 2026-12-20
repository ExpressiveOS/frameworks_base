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

package com.android.systemui.qs.panels.ui.viewmodel

import androidx.compose.runtime.getValue
import com.android.systemui.lifecycle.ExclusiveActivatable
import com.android.systemui.lifecycle.Hydrator
import com.android.systemui.media.controls.ui.controller.MediaHierarchyManager.Companion.LOCATION_QS
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.domain.interactor.QsShadeComponentsInteractor
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.qs.panels.shared.model.SizedTileImpl
import com.android.systemui.qs.panels.shared.model.TileSpan
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EditModeLayoutTab
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EditModeTabs
import com.android.systemui.qs.panels.ui.dialog.QSResetDialogDelegate
import com.android.systemui.qs.panels.ui.viewmodel.PaginatableViewModel.Companion.splitInRows
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.qs.ui.viewmodel.QuickSettingsContainerViewModel
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class InfiniteGridViewModel
@AssistedInject
constructor(
    dynamicIconTilesViewModelFactory: DynamicIconTilesViewModel.Factory,
    val columnsWithMediaViewModelFactory: QSColumnsViewModel.Factory,
    val squishinessViewModel: TileSquishinessViewModel,
    val snapshotViewModelFactory: InfiniteGridSnapshotViewModel.Factory,
    val resetDialogDelegateFactory: QSResetDialogDelegate.Factory,
    val editTopBarActionsViewModelFactory: EditTopBarActionsViewModel.Factory,
    val editModeLayoutTabViewModelFactory: EditModeLayoutTabViewModel.Factory,
    val editModeLayoutTabComposer: EditModeLayoutTab,
    val editModeTabsComposer: EditModeTabs,
    qsShadeComponentsInteractor: QsShadeComponentsInteractor,
    val eosQsThemeRepository: EosQsThemeRepository,
) : ExclusiveActivatable(), PaginatableViewModel {
    private val hydrator = Hydrator("InfiniteGridViewModel.hydrator")

    val isLayoutModeEnabled: Boolean by
        hydrator.hydratedStateOf(
            initialValue = false,
            source = qsShadeComponentsInteractor.isLayoutModeEnabled,
        )

    val themeSpec: EosQsThemeSpec by
        hydrator.hydratedStateOf(
            initialValue = eosQsThemeRepository.themeSpec.value,
            source = eosQsThemeRepository.themeSpec,
        )

    val iconTilesViewModel = dynamicIconTilesViewModelFactory.create()
    val columnsWithMediaViewModel =
        columnsWithMediaViewModelFactory.create(
            LOCATION_QS,
            QuickSettingsContainerViewModel.mediaUiBehavior,
        )

    override val pageKeys: Array<Any>
        get() =
            arrayOf(
                columnsWithMediaViewModel.columns,
                columnsWithMediaViewModel.largeSpan,
                iconTilesViewModel.largeTilesState.value,
                themeSpec.preset,
                themeSpec.labelMode,
                themeSpec.tileSpans,
            )

    override fun splitIntoPages(tiles: List<TileViewModel>, rows: Int): List<List<TileViewModel>> {
        val largeTilesSpan = columnsWithMediaViewModel.largeSpan
        val largeTiles by iconTilesViewModel.largeTilesState

        val spec = eosQsThemeRepository.themeSpec.value
        val safeCols = columnsWithMediaViewModel.columns.coerceAtLeast(1)
        val classic = spec.preset == EosQsPreset.CLASSIC || spec.labelMode == QsLabelMode.BELOW
        val hasTwoRowTile = !classic &&
            tiles.any { (spec.spanFor(it.spec.spec, safeCols)?.height ?: 1) > 1 }
        if (hasTwoRowTile) {
            return splitIntoPages2D(tiles = tiles, columns = safeCols, maxRowsPerPage = rows) { i ->
                val t = tiles[i]
                spec.spanFor(t.spec.spec, safeCols)
                    ?: TileSpan(
                        (if (largeTiles.contains(t.spec)) largeTilesSpan else 1)
                            .coerceIn(1, safeCols),
                        1,
                    )
            }
        }
        return splitInRows(
                tiles.map {
                    val customW = if (classic) {
                        null
                    } else {
                        spec.spanFor(it.spec.spec, safeCols)?.width?.coerceIn(1, safeCols)
                    }
                    val w = (customW ?: if (largeTiles.contains(it.spec)) largeTilesSpan else 1)
                        .coerceIn(1, safeCols)
                    SizedTileImpl(it, w)
                },
                safeCols,
            )
            .chunked(rows.coerceAtLeast(1))
            .map { it.flatten().map { it.tile } }
    }

    private fun widthOf(spec: TileSpec): Int {
        return if (iconTilesViewModel.largeTilesState.value.contains(spec))
            columnsWithMediaViewModel.largeSpan
        else 1
    }

    override suspend fun onActivated(): Nothing {
        coroutineScope {
            launch { iconTilesViewModel.activate() }
            launch { columnsWithMediaViewModel.activate() }
            launch { hydrator.activate() }
            awaitCancellation()
        }
    }

    @AssistedFactory
    interface Factory : PaginatableViewModel.Factory {
        override fun create(): InfiniteGridViewModel
    }

    companion object {
        /**
         * Splits 2D-spanned tiles into pages guaranteeing no page exceeds [maxRowsPerPage] occupied
         * rows and clamping tall tiles when landscape/foldable pages only have 1 row.
         */
        fun splitIntoPages2D(
            tiles: List<TileViewModel>,
            columns: Int,
            maxRowsPerPage: Int,
            spanAt: (Int) -> TileSpan,
        ): List<List<TileViewModel>> {
            val safeCols = columns.coerceAtLeast(1)
            val safeMaxRows = maxRowsPerPage.coerceAtLeast(1)
            if (tiles.isEmpty()) return emptyList()

            val pages = ArrayList<List<TileViewModel>>()
            var pageTiles = ArrayList<TileViewModel>()
            val occupied = ArrayList<BooleanArray>()
            var cursorRow = 0

            fun ensureRows(needed: Int) {
                while (occupied.size < needed) {
                    occupied.add(BooleanArray(safeCols))
                }
            }

            fun canPlace(r: Int, c: Int, w: Int, h: Int): Boolean {
                if (c + w > safeCols) return false
                if (r + h > safeMaxRows) return false
                ensureRows(r + h)
                for (dr in 0 until h) {
                    for (dc in 0 until w) {
                        if (occupied[r + dr][c + dc]) return false
                    }
                }
                return true
            }

            fun resetPage() {
                pageTiles = ArrayList()
                occupied.clear()
                cursorRow = 0
            }

            val rowLimit = safeMaxRows.coerceAtMost(EosQsThemeSpec.MAX_TILE_HEIGHT_SPAN)
            for (i in tiles.indices) {
                val raw = spanAt(i)
                val w = raw.width.coerceIn(1, safeCols)
                val h = raw.height.coerceIn(1, rowLimit)
                var placed = false
                while (!placed) {
                    var r = cursorRow
                    while (r + h <= safeMaxRows && !placed) {
                        for (c in 0..(safeCols - w)) {
                            if (canPlace(r, c, w, h)) {
                                for (dr in 0 until h) {
                                    for (dc in 0 until w) {
                                        occupied[r + dr][c + dc] = true
                                    }
                                }
                                pageTiles.add(tiles[i])
                                cursorRow = r
                                placed = true
                                break
                            }
                        }
                        r++
                    }
                    if (!placed) {
                        if (pageTiles.isNotEmpty()) {
                            pages.add(pageTiles)
                            resetPage()
                        } else {
                            pageTiles.add(tiles[i])
                            placed = true
                        }
                    }
                }
            }
            if (pageTiles.isNotEmpty()) {
                pages.add(pageTiles)
            }
            return pages
        }
    }
}
