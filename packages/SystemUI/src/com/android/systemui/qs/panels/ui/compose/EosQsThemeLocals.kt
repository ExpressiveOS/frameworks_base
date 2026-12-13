/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec

/** CompositionLocal providing the active [EosQsThemeRepository] to QS Compose subtrees. */
val LocalEosQsThemeRepository = staticCompositionLocalOf<EosQsThemeRepository?> {
    EosQsThemeRepository.getOrNull()
}

@Composable
fun rememberEosQsThemeSpec(): EosQsThemeSpec {
    val repo = LocalEosQsThemeRepository.current ?: EosQsThemeRepository.getOrNull()
    if (repo == null) return EosQsThemeSpec()
    val spec by repo.themeSpec.collectAsState()
    return spec
}
