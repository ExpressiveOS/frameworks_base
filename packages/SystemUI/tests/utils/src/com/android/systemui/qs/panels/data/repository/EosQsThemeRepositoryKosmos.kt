/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.data.repository

import android.content.applicationContext
import com.android.systemui.concurrency.fakeExecutor
import com.android.systemui.kosmos.Kosmos
import com.android.systemui.kosmos.Kosmos.Fixture
import com.android.systemui.settings.userFileManager
import com.android.systemui.settings.userTracker
import com.android.systemui.util.settings.fakeSettings

val Kosmos.eosQsThemeRepository: EosQsThemeRepository by Fixture {
    EosQsThemeRepository(
        context = applicationContext,
        mainExecutor = fakeExecutor,
        backgroundExecutor = fakeExecutor,
        systemSettings = fakeSettings,
        secureSettings = fakeSettings,
        userTracker = userTracker,
        userFileManager = userFileManager,
    )
}
