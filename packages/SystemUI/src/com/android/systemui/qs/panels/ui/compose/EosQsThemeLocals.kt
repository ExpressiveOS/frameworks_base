/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec

/** Optional CompositionLocal supplying the singleton [EosQsThemeRepository] into Compose. */
val LocalEosQsThemeRepository = staticCompositionLocalOf<EosQsThemeRepository?> { null }

/** Maximum tile row span permitted by the active container (1 for single-row landscape pages). */
val LocalEosQsMaxTileRowSpan = staticCompositionLocalOf { EosQsThemeSpec.MAX_TILE_HEIGHT_SPAN }

@Composable
fun rememberEosQsThemeSpec(): EosQsThemeSpec {
    val repo = LocalEosQsThemeRepository.current ?: EosQsThemeRepository.getOrNull()
    return if (repo != null) {
        repo.themeSpec.collectAsState().value
    } else {
        EosQsThemeSpec()
    }
}
